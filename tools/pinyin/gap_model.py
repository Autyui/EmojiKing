"""Train and score a single-deletion model against public dictionary candidates on the desktop."""
import argparse
from collections import Counter, defaultdict
import copy
import hashlib
from itertools import groupby, islice
from pathlib import Path
import struct
from tempfile import TemporaryDirectory

import numpy as np
import torch
from torch import nn
from torch.nn import functional as F


LEXICON = Path("app/src/main/assets/pinyin.tsv")
SEED = 9419
MAX_LEN = 16
BATCH = 192


def rows(path):
    with path.open(encoding="utf-8") as src:
        for line in src:
            yield line.rstrip("\n").split("\t")


def spellings():
    boundaries = {}
    readings = defaultdict(set)
    for word, spelling, _ in rows(LEXICON):
        key = spelling.replace(" ", "")
        readings[word].add(key)
        lengths = [len(p) for p in spelling.split()]
        boundaries[key, word] = set(np.cumsum(lengths)[:-1])
    return readings, boundaries


def encode(keys):
    result = np.zeros((len(keys), MAX_LEN + 2), dtype=np.int64)
    for i, key in enumerate(keys):
        result[i, :len(key) + 2] = [27, *(ord(c) - 96 for c in key), 28]
    return result


class GapNet(nn.Module):
    def __init__(self):
        super().__init__()
        self.emb = nn.Embedding(29, 24, padding_idx=0)
        self.c1 = nn.Conv1d(24, 64, 3, padding=1)
        self.c2 = nn.Conv1d(64, 64, 3, padding=1)
        self.gap = nn.Linear(128, 26)
        self.hidden = nn.Linear(9, 16)
        self.out = nn.Linear(16, 1)

    def letters(self, ids):
        h = F.relu(self.c1(self.emb(ids).transpose(1, 2)))
        h = F.relu(self.c2(h)).transpose(1, 2)
        return self.gap(torch.cat((h[:, :-1], h[:, 1:]), -1))

    def residual(self, features):
        return self.out(F.relu(self.hidden(features))).squeeze(-1)


def deletion_data(path, split, readings):
    keys = set()
    for fold, _, _, word, _ in rows(path):
        if fold != split:
            raise ValueError(f"{path} contains a row outside {split}")
        if word:
            (key,) = readings[word]
            keys.add(key)
    examples = []
    for key in sorted(keys):
        if not 4 <= len(key) - 1 <= MAX_LEN:
            continue
        variants = defaultdict(list)
        for pos, c in enumerate(key):
            raw = key[:pos] + key[pos + 1:]
            variants[raw].append(pos * 26 + ord(c) - 97)
        for raw, positions in variants.items():
            examples.append((raw, positions))
    ids = torch.tensor(encode([key for key, _ in examples]).tolist())
    correct = torch.zeros(len(ids), (MAX_LEN + 1) * 26, dtype=torch.bool)
    for i, (_, positions) in enumerate(examples):
        correct[i, positions] = True
    return ids, correct


def gap_loss(net, inputs, labels):
    logits = net.letters(inputs).masked_fill((inputs[:, 1:] == 0).unsqueeze(-1), -1e4).flatten(1)
    # Adjacent equal letters can give the same observed deletion in multiple positions.
    return (logits.logsumexp(1) - logits.masked_fill(~labels, -1e4).logsumexp(1)).mean()


def train_gaps(args):
    readings, _ = spellings()
    train = deletion_data(args.train, "train", readings)
    val = deletion_data(args.val, "val", readings)
    net = GapNet()
    opt = torch.optim.AdamW(net.parameters(), lr=.002)
    best = float("inf")
    for epoch in range(12):
        for ix in torch.randperm(len(train[0])).split(BATCH):
            loss = gap_loss(net, train[0][ix], train[1][ix])
            opt.zero_grad()
            loss.backward()
            opt.step()
        with torch.no_grad():
            loss = sum(gap_loss(net, x, y).item() * len(x)
                       for x, y in zip(val[0].split(BATCH), val[1].split(BATCH))) / len(val[0])
        if loss < best:
            best = loss
            torch.save(net.state_dict(), args.checkpoint)
        print(f"gap epoch {epoch + 1}: validation NLL {loss:.5f}", flush=True)
    print(f"train/val deletion groups {len(train[0])}/{len(val[0])}, best NLL {best:.5f}")


def quantize(net):
    result = {}
    for name, value in net.state_dict().items():
        x = np.asarray(value.tolist(), dtype=np.float32)
        scale = np.float32(max(float(np.abs(x).max()) / 127, 1e-9))
        result[name] = (np.round(x / scale).clip(-127, 127).astype(np.int8), scale)
    return result


def save(path, params, cutoff):
    with path.open("wb") as out:
        out.write(b"PGM1" + struct.pack("<f", cutoff))
        for weight, scale in params.values():
            out.write(struct.pack("<f", scale))
            out.write(weight.tobytes())


def load(path):
    data = path.read_bytes()
    if data[:4] != b"PGM1":
        raise ValueError("Invalid gap model header")
    offset = 8
    result = {}
    for key, param in GapNet().state_dict().items():
        scale, = struct.unpack_from("<f", data, offset)
        value = np.frombuffer(data, dtype=np.int8, count=param.numel(), offset=offset + 4)
        result[key] = value.reshape(param.shape), np.float32(scale)
        offset += 4 + param.numel()
    if offset != len(data):
        raise ValueError("Invalid gap model size")
    return result, struct.unpack_from("<f", data, 4)[0]


def affine(x, params, name, convolution=False):
    weight, scale = params[name + ".weight"]
    bias, bias_scale = params[name + ".bias"]
    # Per-example symmetric activation quantization keeps a score independent of its batch.
    dynamic = np.maximum(np.max(np.abs(x), axis=tuple(range(1, x.ndim)), keepdims=True) / 127, 1e-9)
    q = np.round(x / dynamic).clip(-127, 127).astype(np.int32)
    if convolution:
        padded = np.pad(q, ((0, 0), (1, 1), (0, 0)))
        total = sum(padded[:, i:i+q.shape[1]] @ weight[:, :, i].T for i in range(3))
    else:
        total = q @ weight.T
    return total.astype(np.float32) * (dynamic * scale) + bias * bias_scale


def quant_letters(ids, params):
    embedding, scale = params["emb.weight"]
    h = np.maximum(affine(embedding[ids] * scale, params, "c1", True), 0)
    h = np.maximum(affine(h, params, "c2", True), 0)
    return affine(np.concatenate((h[:, :-1], h[:, 1:]), axis=2), params, "gap")


def quant_residual(features, params):
    return affine(np.maximum(affine(features, params, "hidden"), 0), params, "out")[:, 0]


def candidates(path, params, boundaries, agreement=None, float_net=None):
    """The JVM exports all eligible spellings before any width limit or word deduplication."""
    grouped = groupby(rows(path), key=lambda row: int(row[0]))
    while True:
        groups = [(index, list(items)) for index, items in islice(grouped, BATCH)]
        if not groups:
            return
        keys = list(dict.fromkeys(items[0][1] for _, items in groups))
        ids = encode(keys)
        scores = quant_letters(ids, params) if params is not None else None
        if float_net is not None:
            with torch.no_grad():
                reference = np.asarray(float_net.letters(torch.tensor(ids.tolist())).tolist(), dtype=np.float32)
            if scores is None:
                scores = reference
            else:
                for i, key in enumerate(keys):
                    end = len(key) + 1
                    agreement["queries"] += 1
                    agreement["same_gap"] += int(reference[i, :end].argmax() == scores[i, :end].argmax())
        lifts = {}
        for key, matrix in zip(keys, scores):
            logits = matrix[:len(key) + 1]
            shifted = logits - logits.max()
            lifts[key] = np.clip(shifted - np.log(np.exp(shifted).mean()), -6, 6)
        for index, items in groups:
            hits = []
            for _, raw, reading, word, priority, stat, *fields in items:
                bonus, features = 0., None
                if float(fields[7]) == 1 and not reading.startswith(raw):
                    choices = [(lifts[raw][p, ord(c)-97], p) for p, c in enumerate(reading)
                               if reading[:p] + reading[p+1:] == raw]
                    # Equal adjacent insertions represent the same spelling.
                    bonus, pos = max(choices, key=lambda pair: pair[0])
                    breaks = boundaries[reading, word]
                    repeat = (pos > 0 and reading[pos-1] == reading[pos]
                              or pos < len(raw) and reading[pos+1] == reading[pos])
                    features = [bonus/6, pos/len(raw), len(raw)/16, float(fields[1]), float(fields[4]),
                                int(pos in breaks), int(pos+1 in breaks), int(pos in (0, len(raw))), int(repeat)]
                hits.append((word, reading, float(priority), float(stat), float(bonus), features))
            yield index, hits


def rank_data(samples, path, params, boundaries, net=None):
    labels = [(kind, target) for _, kind, _, target, _ in rows(samples)]
    vectors, base, editable, labels_out, types = [], [], [], [], []
    audit = Counter()
    for index, hits in candidates(path, params, boundaries, audit, net):
        kind, target = labels[index]
        if not any(h[-1] is not None for h in hits):
            continue
        if target and all(h[0] != target for h in hits):
            audit["target_absent_before_shortlist"] += 1
            continue
        # Expose the ranker to both pools using the same label and abstention class.
        for search_model in (False, True):
            by_word = {}
            for hit in sorted(hits, key=lambda h: (-(h[2] + (h[4] if search_model else 0.)), h[0], h[1])):
                by_word.setdefault(hit[0], hit)
            pool = list(by_word.values())[:16]
            label = next((i+1 for i, h in enumerate(pool) if h[0] == target), 0)
            if target and not label:
                audit["target_absent_after_shortlist"] += 1
                continue
            count = len(pool)
            vectors.append([h[-1] if h[-1] is not None else [0.]*9 for h in pool] + [[0.]*9]*(16-count))
            base.append([h[3] for h in pool] + [-1e4]*(16-count))
            editable.append([h[-1] is not None for h in pool] + [False]*(16-count))
            labels_out.append(label)
            types.append(kind)
    print(samples.name, "rank pools", len(labels_out), dict(audit), flush=True)
    return (torch.tensor(vectors, dtype=torch.float32), torch.tensor(base), torch.tensor(editable),
            torch.tensor(labels_out), types)


def rank_logits(model, data, ix):
    f, base, editable, labels, _ = data
    scores = base[ix] + model.residual(f[ix]) * editable[ix]
    return torch.cat([torch.zeros((len(ix), 1)), scores], 1), labels[ix]


def fit_rank(args):
    net = GapNet()
    net.load_state_dict(torch.load(args.checkpoint, map_location="cpu", weights_only=True))
    _, boundaries = spellings()
    params = quantize(net)
    train = rank_data(args.train, args.train_hits, params, boundaries)
    val = rank_data(args.val, args.val_hits, params, boundaries, net)
    opt = torch.optim.AdamW([*net.hidden.parameters(), *net.out.parameters()], lr=.008)
    best_loss, best_state = float("inf"), None
    all_val = torch.arange(len(val[3]))
    for _ in range(32):
        for ix in torch.randperm(len(train[3])).split(BATCH):
            scores, y = rank_logits(net, train, ix)
            opt.zero_grad()
            F.cross_entropy(scores, y).backward()
            opt.step()
        with torch.no_grad():
            scores, y = rank_logits(net, val, all_val)
            loss = F.cross_entropy(scores, y).item()
            if loss < best_loss:
                best_loss, best_state = loss, copy.deepcopy(net.state_dict())
    net.load_state_dict(best_state)
    params = quantize(net)
    f, base, editable, y, kinds = val
    x = np.asarray(f.tolist(), dtype=np.float32).reshape(-1, 9)
    delta = quant_residual(x, params).reshape(base.shape)
    mask = np.array(editable.tolist())
    q_scores = np.array(base.tolist()) + delta * mask
    # Select the missing-only intercept on development pools. Actual visible ranking is replayed by Java.
    normal = np.array(y.tolist()) == 0
    missing = np.array(kinds) == "missing"
    expected = np.array(y.tolist()) - 1
    max_normal = np.count_nonzero(normal & (np.max(base.tolist(), axis=1) >= 0))
    choices = []
    for cutoff in np.arange(-4., 8.01, .25):
        s = q_scores - cutoff * mask
        visible = np.argsort(-s, axis=1, kind="stable")[:, :2]
        correct = ((visible == expected[:, None]) & (np.take_along_axis(s, visible, axis=1) >= 0)).any(1)
        shown = np.count_nonzero(normal & (s.max(1) >= 0))
        choices.append(((max(0, shown-max_normal), -sum(correct & missing), -sum(correct), abs(cutoff)), cutoff))
    cutoff = float(min(choices)[1])
    with torch.no_grad():
        float_scores = np.asarray(rank_logits(net, val, all_val)[0][:, 1:].tolist()) - cutoff * mask
    q_scores -= cutoff * mask
    reference = np.column_stack((np.zeros(len(y)), float_scores)).argmax(1)
    quant = np.column_stack((np.zeros(len(y)), q_scores)).argmax(1)
    print(f"dev rank NLL {best_loss:.5f}, missing intercept {cutoff:.2f}, "
          f"float/int8 same first incl. abstain {(reference == quant).sum()}/{len(y)}")
    save(args.model, params, cutoff)
    print("model", args.model.stat().st_size, "bytes, sha256", hashlib.sha256(args.model.read_bytes()).hexdigest())
    if args.float_val:
        score_file(args.val_hits, boundaries, None, cutoff, args.float_val, net)


def score_file(path, boundaries, params, cutoff, output, float_net=None):
    with output.open("w", encoding="utf-8", newline="\n") as out:
        for index, hits in candidates(path, params, boundaries, float_net=float_net):
            edits = [hit for hit in hits if hit[-1] is not None]
            if not edits:
                continue
            f = np.array([h[-1] for h in edits], dtype=np.float32)
            if float_net is None:
                residual = quant_residual(f, params)
            else:
                with torch.no_grad():
                    residual = float_net.residual(torch.tensor(f.tolist())).tolist()
            for (word, reading, _, stat, bonus, _), delta in zip(edits, residual):
                out.write(f"{index}\t{reading}\t{word}\t{bonus:.8g}\t{stat+delta-cutoff:.8g}\n")


def predict(args):
    params, cutoff = load(args.model)
    _, boundaries = spellings()
    score_file(args.hits, boundaries, params, cutoff, args.output)


def train_model(args):
    with TemporaryDirectory(dir=args.model.parent) as tmp:
        args.checkpoint = Path(tmp) / "gap.pt"
        train_gaps(args)
        torch.manual_seed(SEED)
        fit_rank(args)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="action", required=True)
    for command in ("gap", "rank", "train", "score"):
        sub = commands.add_parser(command)
        flags = {"gap": ("train", "val", "checkpoint"),
                 "rank": ("train", "val", "train-hits", "val-hits", "checkpoint", "model"),
                 "train": ("train", "val", "train-hits", "val-hits", "model"),
                 "score": ("hits", "model", "output")}[command]
        for flag in flags:
            sub.add_argument("--" + flag, type=Path, required=True)
        if command in {"rank", "train"}:
            sub.add_argument("--float-val", type=Path, help="Export development scores for float vs INT8 JVM replay.")
    args = parser.parse_args()
    torch.manual_seed(SEED)
    torch.set_num_threads(2)
    torch.use_deterministic_algorithms(True)
    {"gap": train_gaps, "rank": fit_rank, "train": train_model, "score": predict}[args.action](args)


if __name__ == "__main__":
    main()
