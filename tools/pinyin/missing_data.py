"""Build word/reading-disjoint development and blind samples from the packaged public lexicon.

Run from the repository root: python tools/pinyin/missing_data.py
Pass --with-reserve to seal an additional disjoint fold for a paired interval that includes zero.
"""
import argparse
from collections import Counter, defaultdict
import csv
import hashlib
import json
from pathlib import Path
import random

from train import ASSETS, FIXED, ROWS, SEED

FOLDS = ("train", "val", "blind", "extension")
SIZES = (6000, 750, 800, 800)
PROFESSIONAL_QUOTAS = (110, 40, 60, 60)
RESERVE_SIZE = 1200
# These register labels and previous words are authored test examples of conversation.
CASUAL = {
    "我": "明白 知道 同意 觉得 理解 相信 愿意 等等 也是 想想 猜猜 随便 马上 真的 当然 不急 确定 喜欢 过来 回来 懂得 乐意 保证 请客 先走 放心 算了 饱了 走了",
    "你": "吃饭 怎么 干嘛 慢点 放心 别急 小心 试试 看看 快点 记得 随意 慢慢 好啊 快来 说说 听听 醒醒 回头 回去 照顾 瞧瞧 在吗 好嘛",
    "太": "好了 抱歉 可惜 厉害 麻烦 离谱 可爱 辛苦 夸张 容易 激动 省事 过瘾 客气 烦人 好笑 有趣 难得 完美 遗憾",
    "真": "没想到 不错 好玩 好吃 舒服 奇怪 讨厌 开玩笑 可怜 搞笑 倒霉 有意思 漂亮 好看 可怕 可恶 无聊",
    "那就": "再见 明天 下次 晚安 随缘 这样 一起 拜拜 算了 出发 回家 开始 出门 行动 休息 收工 开饭",
    "先": "等等 等会 等待 别走 聊聊 联系 告诉 打听 出去 休息 试试 别动 帮忙 坐下 等一下 下班 赶紧",
}
PROFESSIONAL_TERMS = (
    "系统 数据 软件 网络 编程 算法 编码 芯片 处理器 存储器 计算机 数据库 源代码 服务器 "
    "电子 电路 电压 电流 电容 设备 工程 药理 病理 临床 医学 肿瘤 感染 生物化学 "
    "金融 证券 股权 利率 期货 资产 成本 审计 会计 核算 预算 负债 资本 供应链"
).split()


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def random_for(label):
    return random.Random(int.from_bytes(hashlib.sha256(("missing-v1/" + label).encode()).digest(), "big"))


def load_groups():
    by_key, word_readings = defaultdict(list), defaultdict(set)
    for line in (ASSETS / "pinyin.tsv").read_text(encoding="utf8").splitlines():
        word, sound, freq = line.split("\t")
        key = sound.replace(" ", "")
        word_readings[word].add(key)
        if 4 <= len(key) <= 15 and " " in sound:
            by_key[key].append((int(freq), word, sound))

    keys = sorted(by_key)
    random.Random(SEED).shuffle(keys)  # Match train.samples before its 6000-reading cutoff.
    legacy = set(keys[:6000]) | {reading for _, _, _, reading in FIXED}
    public_previous = defaultdict(list)
    for line in (ASSETS / "pinyin-pairs.tsv").read_text(encoding="utf8").splitlines():
        previous, *words = line.split("\t")
        for word in words:
            public_previous[word].append(previous)
    casual_previous = {word: prev for prev, words in CASUAL.items() for word in words.split()}
    buckets = defaultdict(list)
    for key in sorted(by_key.keys() - legacy):
        unique = {}
        for freq, word, sound in by_key[key]:
            if len(word_readings[word]) == 1 and (word not in unique or freq > unique[word][0]):
                unique[word] = (freq, word, sound)
        if not unique:
            continue
        choices = sorted(unique.values(), reverse=True)
        rng = random_for(key)
        comparable = [row for row in choices[1:] if row[0] * 8 >= choices[0][0]]
        _, word, sound = rng.choice(comparable) if comparable and rng.random() < .25 else choices[0]
        register = ("colloquial" if word in casual_previous or word in public_previous else
                    "professional" if any(term in word for term in PROFESSIONAL_TERMS) else "general")
        if word in public_previous:
            prev, source = rng.choice(public_previous[word]), "dictionary-pair"
        elif word in casual_previous:
            prev, source = casual_previous[word], "authored-pair"
        elif register == "professional" and rng.random() < .25:
            prev, source = "研究", "authored-pair"
        else:
            prev, source = "", "none"
        bucket = "dictionary-pair" if source == "dictionary-pair" else register
        buckets[bucket].append((key, word, sound.split(), register, prev, source, len(choices)))
    return buckets, legacy


def partition(buckets, with_reserve=False):
    result = {fold: [] for fold in FOLDS}
    if with_reserve:
        result["reserve"] = []
    for bucket in ("dictionary-pair", "colloquial", "professional", "general"):
        group = buckets[bucket]
        random_for(bucket).shuffle(group)
        if bucket in ("dictionary-pair", "colloquial"):
            for index, row in enumerate(group):
                result[FOLDS[index % len(FOLDS)]].append(row)
        else:
            start = 0
            for index, fold in enumerate(FOLDS):
                n = PROFESSIONAL_QUOTAS[index] if bucket == "professional" else SIZES[index] - len(result[fold])
                if len(group) - start < n:
                    raise ValueError("Insufficient " + bucket + " words for " + fold)
                result[fold].extend(group[start:start + n])
                start += n
            if with_reserve:
                # Established conversational pairs have all been allocated to the four folds.
                n = 90 if bucket == "professional" else RESERVE_SIZE - len(result["reserve"])
                result["reserve"].extend(group[start:start + n])
    return result


def make_cases(group):
    key, word, parts, register, previous, source, homophones = group
    rng = random_for("cases/" + key)
    mode = rng.randrange(6)
    boundaries = [sum(map(len, parts[:i])) for i in range(1, len(parts))]
    pos = (0 if mode == 0 else len(key) - 1 if mode == 1 else
           rng.choice(boundaries) if mode == 2 else rng.randrange(1, len(key) - 1))
    wrong = key[:pos] + key[pos + 1:]
    for prev in ([previous, ""] if previous else [""]):
        yield "missing", wrong, word, prev, (source if prev else "none"), pos
    normal = rng.choice(("clean", "prefix", "mixed"))
    ordinary = {"clean": key, "prefix": key[:-1], "mixed": parts[0] + "".join(p[0] for p in parts[1:])}
    yield normal, ordinary[normal], "", previous, source, ""
    if rng.randrange(4):
        return
    op = rng.choice(("swap", "sub", "extra"))
    i = rng.randrange(len(key))
    if op == "swap":
        i = rng.choice([i for i in range(len(key) - 1) if key[i] != key[i + 1]])
        raw = key[:i] + key[i + 1] + key[i] + key[i + 2:]
    elif op == "sub":
        coords = {c: (x + .4 * y, y) for y, row in enumerate(ROWS) for x, c in enumerate(row)}
        x, y = coords[key[i]]
        letter = rng.choice([c for c, (u, v) in coords.items() if c != key[i] and abs(x-u) <= 1.1 and abs(y-v) <= 1])
        raw = key[:i] + letter + key[i + 1:]
    else:
        raw = key[:i] + key[i] + key[i:]
    yield op, raw, word, previous, source, ""


def build(output, with_reserve=False):
    output.mkdir(parents=True, exist_ok=True)
    buckets, legacy = load_groups()
    folds = partition(buckets, with_reserve)
    seen_words, seen_keys = set(), set(legacy)
    manifest = {"sources": {name: sha(ASSETS / name) for name in ("pinyin.tsv", "pinyin-pairs.tsv")},
                "legacy_readings_excluded": len(legacy), "folds": {}}
    sizes = dict(zip(FOLDS, SIZES))
    if with_reserve:
        sizes["reserve"] = RESERVE_SIZE
    for fold, expected in sizes.items():
        groups = folds[fold]
        random_for("order/" + fold).shuffle(groups)
        keys, words = {g[0] for g in groups}, {g[1] for g in groups}
        if len(words) != expected or len(keys) != expected or seen_words & words or seen_keys & keys:
            raise ValueError("Fold has repeated or overlapping word/reading groups: " + fold)
        seen_keys.update(keys)
        seen_words.update(words)
        sample, meta = output / (fold + ".tsv"), output / (fold + ".meta.tsv")
        kinds, missing_register, missing_context = Counter(), Counter(), Counter()
        with sample.open("w", encoding="utf8", newline="") as stream, meta.open("w", encoding="utf8", newline="") as aux:
            writer, metadata = [csv.writer(f, delimiter="\t", lineterminator="\n") for f in (stream, aux)]
            metadata.writerow(("word", "reading", "register", "context", "gap_index", "syllables", "homophones"))
            for group in groups:
                key, word, parts, register, _, _, homophones = group
                for kind, raw, target, prev, context, pos in make_cases(group):
                    writer.writerow((fold, kind, raw, target, prev))
                    metadata.writerow((word, key, register, context, pos, " ".join(parts), homophones))
                    kinds[kind] += 1
                    if kind == "missing":
                        missing_register[register] += 1
                        missing_context[context] += 1
        manifest["folds"][fold] = {"groups": expected, "kinds": kinds, "missing_register": missing_register,
                                   "missing_context": missing_context, "sha256": sha(sample), "metadata_sha256": sha(meta)}
    (output / "manifest.json").write_bytes((json.dumps(manifest, indent=2, sort_keys=True) + "\n").encode())
    return manifest


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", type=Path, default=Path("build/round9/data"))
    parser.add_argument("--with-reserve", action="store_true")
    args = parser.parse_args()
    print(json.dumps(build(args.out, args.with_reserve), indent=2, sort_keys=True))
