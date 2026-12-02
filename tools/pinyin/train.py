"""Train and compare correction rankers with CPU PyTorch and the application's Java decoder.

Run at the repository root: python tools/pinyin/train.py --jdk JDK_DIR --sdk SDK_DIR
"""
import argparse
from collections import Counter, defaultdict
import hashlib
from pathlib import Path
import random
import struct
import subprocess
import tempfile

import torch
from torch import nn

ASSETS = Path("app/src/main/assets")
SRC = Path("app/src/main/java/com/example/myapplication/ime")
ROWS = ("qwertyuiop", "asdfghjkl", "zxcvbnm")
FIXED = [("swap", "xieixe", "谢谢", "xiexie"), ("swap", "weixni", "微信", "weixin"),
         ("sub", "nihap", "你好", "nihao"), ("missing", "weixn", "微信", "weixin"),
         ("extra", "shanghaai", "上海", "shanghai")]
SEED = 6135


def samples(label_groups, holdout=False):
    rng = random.Random(SEED)
    words = defaultdict(list)
    readings = defaultdict(set)
    for line in (ASSETS / "pinyin.tsv").read_text(encoding="utf8").splitlines():
        text, sound, frequency = line.split("\t")
        key = sound.replace(" ", "")
        readings[text].add(key)
        if 4 <= len(key) <= 15 and " " in sound:
            words[key].append((int(frequency), text, sound.split()))
    prevs = defaultdict(list)
    for line in (ASSETS / "pinyin-pairs.tsv").read_text(encoding="utf8").splitlines():
        prev, *after = line.split("\t")
        for word in after:
            prevs[word].append(prev)
    keys = sorted(words)
    rng.shuffle(keys)
    reserved = {r for _, _, _, r in FIXED}
    locations = {c: (i + .4 * j, j) for j, row in enumerate(ROWS) for i, c in enumerate(row)}
    for index, key in enumerate(keys[:6000 if holdout else 5200]):
        if key in reserved:
            continue
        entries = [entry for entry in words[key] if len(readings[entry[1]]) == 1]
        if not entries:
            continue
        freq, word, parts = max(entries)
        group = int.from_bytes(hashlib.sha256(key.encode()).digest()[:4], "big") % 10
        split = "test" if index >= 4400 else "val" if group < 2 else "train"
        prev = rng.choice(prevs[word]) if prevs[word] else ""
        op = rng.choice(("swap", "sub", "missing", "extra"))
        i = rng.randrange(len(key))
        c = key[i]
        if op == "swap":
            possible = [j for j in range(len(key)-1) if key[j] != key[j+1]]
            if not possible:
                continue
            i = rng.choice(possible)
            wrong = key[:i] + key[i+1] + key[i] + key[i+2:]
        elif op == "sub":
            x, y = locations[c]
            other = rng.choice([a for a, (u,v) in locations.items()
                                if a != c and abs(x-u) <= 1.1 and abs(y-v) <= 1])
            wrong = key[:i] + other + key[i+1:]
        elif op == "missing":
            wrong = key[:i] + key[i+1:]
        else:
            extra = c if rng.random() < .55 else rng.choice("abcdefghijklmnopqrstuvwxyz")
            wrong = key[:i] + extra + key[i:]
        kind = rng.choice(("clean", "prefix", "mixed"))
        good = key if kind == "clean" else key[:-1] if kind == "prefix" else parts[0] + "".join(p[0] for p in parts[1:])
        # Generate the noise first: additional labels must not shift the frozen replay sequence.
        annotated_folds = {label_groups[k] for k in (key, word) if k in label_groups}
        if annotated_folds - {split}:
            if split == "test" or (split == "val" and "train" in annotated_folds):
                raise ValueError("Annotation would expose a held-out synthetic word or reading")
            continue
        if holdout and index < 5200:
            continue
        yield split, op, wrong, word, prev
        yield split, kind, good, "", prev
    if holdout:
        return
    for op, raw, target, _ in FIXED:
        yield "fixed", op, raw, target, ""


def export(jdk, sdk, samples_path, output, *models):
    import os
    jar = sdk / "platforms/android-32/android.jar"
    cls = output.parent / "classes"
    cls.mkdir(exist_ok=True)
    subprocess.run([jdk/"bin/javac", "-encoding", "UTF-8", "-cp", jar, "-d", cls,
                    SRC/"PinyinCorrection.java", SRC/"PinyinDictionary.java", SRC/"DomainLexicons.java",
                    SRC/"PinyinGapCorrection.java", SRC/"PinyinGapRanker.java",
                    Path("tools/pinyin/CorrectionStudy.java"),
                    Path("app/src/androidTest/java/com/example/myapplication/ime/QuantizedCorrection.java")],
                   check=True)
    subprocess.run([jdk/"bin/java", "-Xmx1g", "-cp", os.pathsep.join(map(str, [cls, jar])),
                    "com.example.myapplication.ime.CorrectionStudy", samples_path, output, *models], check=True)


def chars(s):
    return [ord(c)-96 for c in s[:16]] + [0] * (16-len(s[:16]))


def han(s):
    tokens = [1 + ord(c) % 255 for c in s[:8]]
    return tokens + [0] * (8-len(tokens))


class Ranker(nn.Module):
    def __init__(self):
        super().__init__()
        self.letters = nn.Embedding(27, 8, padding_idx=0)
        self.conv1 = nn.Conv1d(8, 8, 3, padding=1)
        self.conv2 = nn.Conv1d(8, 8, 3, padding=1)
        self.hanzi = nn.Embedding(256, 8, padding_idx=0)
        self.hidden = nn.Linear(42, 16)
        self.out = nn.Linear(16, 1)

    def encode(self, ids):
        a = self.letters(ids).transpose(1, 2)
        a = torch.relu(self.conv1(a))
        return torch.relu(self.conv2(a)).amax(dim=2)

    def forward(self, raw, reading, word, prev, features):
        a = self.encode(raw)
        b = self.encode(reading)
        x = torch.cat([a, b, self.hanzi(word).mean(1), self.hanzi(prev).mean(1), features], 1)
        return self.out(torch.relu(self.hidden(x))).squeeze(1) + 8 * features[:,1]


def load(path):
    items = []
    for line in path.read_text(encoding="utf8").splitlines():
        split, kind, raw, target, previous, orig, stat, neural, stat_count, neural_count, *candidates = line.split("\t")
        hits = [v.split("|") for v in candidates]
        items.append((split, kind, raw, target, previous, hits))
    return items


def pack(items, split):
    features, raw, reading, word, prev, labels, masks = [], [], [], [], [], [], []
    for fold, _, key, target, previous, hits in items:
        # One-letter prefix completions keep the dictionary order by frequency and context.
        # The error ranker only scores edits outside the ordinary completion path.
        if fold != split or not hits or hits[0][0].startswith(key):
            continue
        label = next((i+1 for i,h in enumerate(hits) if h[1] == target), 0)
        labels.append(label)
        masks.append([i < len(hits) for i in range(8)])
        for i in range(8):
            h = hits[i] if i < len(hits) else ["", ""] + [0]*10
            features.append(list(map(float,h[2:])))
            raw.append(chars(key)); reading.append(chars(h[0]))
            word.append(han(h[1])); prev.append(han(previous))
    return tuple(torch.tensor(v).reshape(len(labels),8,-1) for v in (raw, reading, word, prev, features)) + (
        torch.tensor(labels), torch.tensor(masks))


def logits(model, data, idx):
    raw, reading, word, prev, f, labels, mask = (v[idx] for v in data)
    if isinstance(model, nn.Linear):
        scores = model(f).squeeze(2)
    else:
        scores = model(*(v.flatten(0,1) for v in (raw, reading, word, prev, f))).reshape(-1,8)
    return torch.cat([torch.zeros((len(idx),1)), scores.masked_fill(~mask, -1e4)], 1), labels


def fit(model, train, val, epochs, lr):
    opt = torch.optim.Adam(model.parameters(), lr=lr)
    best, best_loss = None, float("inf")
    for _ in range(epochs):
        for idx in torch.randperm(len(train[-1])).split(96):
            scores, y = logits(model, train, idx)
            opt.zero_grad()
            nn.functional.cross_entropy(scores,y).backward()
            opt.step()
            if isinstance(model, nn.Linear):
                # Sampling distinct spellings uniformly does not estimate natural word frequency.
                with torch.no_grad():
                    model.weight[0,1].clamp_(6,18)
                    model.weight[0,2:4].clamp_(-1.5,1.5)
                    model.weight[0,4].clamp_(2,6)
        with torch.no_grad():
            scores, y = logits(model,val,torch.arange(len(val[-1])))
            loss = nn.functional.cross_entropy(scores,y).item()
            if loss < best_loss:
                best_loss = loss
                best = {k:v.detach().clone() for k,v in model.state_dict().items()}
    model.load_state_dict(best)
    # Tune abstention on validation only. Count a lost correction and a spurious suggestion equally.
    with torch.no_grad():
        scores, y = logits(model,val,torch.arange(len(val[-1])))
        score, pred = scores[:,1:].max(1)
        def utility(t):
            return int(((score >= t) & (pred+1 == y)).sum()) - int(((score >= t) & (y == 0)).sum())
        threshold = max((i / 4 for i in range(-12,16)), key=utility)
    return float(threshold)


def write_net(net, threshold, path):
    quant = Ranker()
    state = {}
    with path.open("wb") as out:
        out.write(b"PCR1")
        out.write(struct.pack(">f",threshold))
        for name, tensor in net.state_dict().items():
            scale = max(tensor.abs().max().item()/127, 1e-9)
            q = (tensor/scale).round().clamp(-127,127).to(torch.int8)
            out.write(struct.pack(">f",scale))
            out.write(bytes(v & 255 for v in q.flatten().tolist()))
            state[name] = q.float()*scale
    quant.load_state_dict(state)
    return quant


def annotated(path):
    """TSV: train/val/test, error type, typed, intended word, canonical spelling, previous word."""
    rows, groups = [], {}
    if path:
        for line in path.read_text(encoding="utf-8-sig").splitlines():
            fold, kind, raw, word, reading, prev = line.split("\t")
            if fold not in {"train", "val", "test"} or not (raw.isascii() and raw.isalpha() and raw.islower()):
                raise ValueError("Invalid annotation split or spelling")
            for key in (word, reading):
                if key and groups.setdefault(key, fold) != fold:
                    raise ValueError("Annotated word or reading crosses dataset splits")
            if fold != "test" and any(word == w or reading == r for _, _, w, r in FIXED):
                raise ValueError("Training or validation annotation overlaps a fixed acceptance case")
            rows.append(("real" if fold == "test" else fold, kind, raw, word, prev))
    return groups, rows


def report(path):
    groups = defaultdict(Counter)
    for line in path.read_text(encoding="utf8").splitlines():
        fold, kind, raw, target, prev, base, stat, neural, ss, ns, *hits = line.split("\t")
        if fold not in {"test", "real", "fixed"}:
            continue
        group = groups[fold, kind]
        group["samples"] += 1
        group["shortlist"] += any(hit.split("|")[1] == target for hit in hits)
        for model, words in (("original",base), ("stat",stat), ("neural",neural)):
            group[model] += bool(target) and target in words.split(",")
        if not target:
            group["statShown"] += int(ss) > 0
            group["neuralShown"] += int(ns) > 0
            group["statChangedFirst"] += bool(base) and base.split(",")[0] != stat.split(",")[0]
            group["neuralChangedFirst"] += bool(base) and base.split(",")[0] != neural.split(",")[0]
    for key, values in sorted(groups.items()):
        print(*key, dict(values))


def train_models(args, work):
    torch.manual_seed(SEED)
    torch.set_num_threads(2)
    reserved, labels = annotated(args.labels)
    dataset, shortlist = work/"samples.tsv", work/"shortlist.tsv"
    dataset.write_text("".join("\t".join(row)+"\n" for row in [*samples(reserved), *labels]), encoding="utf8")
    export(args.jdk,args.sdk,dataset,shortlist)
    items = load(shortlist)
    train, val, test = (pack(items,k) for k in ("train","val","test"))
    stat = nn.Linear(10,1,bias=False)
    cutoff = fit(stat,train,val,35,.025)
    coef = stat.weight.detach().flatten().tolist()
    coef[0] -= cutoff
    stat_path = args.output/"pinyin-correction.txt"
    net_path = args.output/"pinyin-ranker.bin"
    stat_path.write_text(" ".join(f"{v:.7g}" for v in [*coef,0])+"\n",encoding="ascii")
    net = Ranker()
    cutoff = fit(net,train,val,18,.003)
    quant = write_net(net,cutoff,net_path)
    with torch.no_grad():
        ids = torch.arange(len(test[-1]))
        fl, _ = logits(net,test,ids)
        q, _ = logits(quant,test,ids)
        fl[:,0] = q[:,0] = cutoff
        print("float/quant identical first choices including abstain:", int((fl.argmax(1)==q.argmax(1)).sum()), "/", len(ids))
    export(args.jdk,args.sdk,dataset,work/"ranked.tsv",stat_path,net_path)
    report(work/"ranked.tsv")
    print("Dataset counts:", Counter(row[0] for row in items))
    print("Model bytes:", stat_path.stat().st_size, net_path.stat().st_size)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jdk", type=Path, required=True)
    parser.add_argument("--sdk", type=Path, required=True)
    parser.add_argument("--labels", type=Path, help=annotated.__doc__)
    parser.add_argument("--replay", type=Path, help="Write the frozen synthetic TSV and evaluate packaged weights without training.")
    parser.add_argument("--holdout", action="store_true", help="Replay the next 800 disjoint readings after the frozen set.")
    parser.add_argument("--output", type=Path, default=Path("build/pinyin-models"))
    args = parser.parse_args()
    if args.holdout and not args.replay:
        parser.error("--holdout requires --replay")
    if args.replay:
        if args.labels:
            parser.error("--replay uses the frozen synthetic set; use --labels for training and real-case evaluation")
        args.replay.parent.mkdir(parents=True, exist_ok=True)
        with args.replay.open("w", encoding="utf8", newline="\n") as frozen:
            for row in samples({}, holdout=args.holdout):
                if row[0] == "test":
                    frozen.write("\t".join(row) + "\n")
        with tempfile.TemporaryDirectory() as directory:
            ranked = Path(directory)/"ranked.tsv"
            export(args.jdk, args.sdk, args.replay, ranked, ASSETS/"pinyin-correction.txt",
                   Path("app/src/androidTest/assets/pinyin-ranker.bin"))
            report(ranked)
        return
    args.output.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=args.output) as directory:
        train_models(args, Path(directory))


if __name__ == "__main__":
    main()
