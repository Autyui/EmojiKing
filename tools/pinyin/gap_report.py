"""Compare paired JVM replay results. Repeat --corpus to pool sealed, disjoint samples."""
import argparse
from collections import Counter, defaultdict
import csv
from itertools import combinations
from pathlib import Path

import numpy as np


def records(path):
    with path.open(encoding="utf-8-sig", newline="") as stream:
        yield from csv.DictReader(stream, delimiter="\t")


def read_corpus(samples, replay):
    rows = [line.split("\t") for line in samples.read_text(encoding="utf-8-sig").splitlines()
            if line and not line.startswith("#")]
    meta_path = samples.with_suffix(".meta.tsv")
    metadata = list(records(meta_path)) if meta_path.exists() else [{} for _ in rows]
    results = [dict() for _ in rows]
    for row in records(replay):
        variants = results[int(row["row"])]
        name = row["variant"]
        if name in variants:
            raise ValueError(f"Duplicate variant {name} for row {row['row']}")
        variants[name] = row
    for i, (sample, meta, variants) in enumerate(zip(rows, metadata, results, strict=True)):
        _, kind, raw, target, prev = sample
        if not variants or "A8" not in variants:
            raise ValueError(f"Missing reference for {samples}:{i}")
        yield samples.stem, i, kind, raw, target, prev, meta.get("register", ""), variants


def words(value):
    return value.split(",") if value else []


def outcomes(row):
    return words(row["top"]), words(row["base"]), words(row["pool"])


def paired_interval(groups):
    # Resample target words so two deletions or context conditions of one word stay together.
    totals = np.asarray(list(groups.values()), dtype=np.int32)
    delta = totals[:, 0].sum() / totals[:, 1].sum()
    rng = np.random.default_rng(91603)
    draws = []
    for _ in range(40):
        selected = totals[rng.integers(len(totals), size=(100, len(totals)))]
        sums = selected.sum(axis=1)
        draws.extend(sums[:, 0] / sums[:, 1])
    low, high = np.percentile(draws, (2.5, 97.5))
    return tuple(round(float(x) * 100, 3) for x in (delta, low, high))


def word_frequency_groups():
    by_reading = defaultdict(dict)
    for line in Path("app/src/main/assets/pinyin.tsv").read_text(encoding="utf8").splitlines():
        word, sound, freq = line.split("\t")
        group = by_reading[sound.replace(" ", "")]
        group[word] = max(group.get(word, 0), int(freq))
    classes = defaultdict(set)
    for entries in by_reading.values():
        maximum = max(entries.values())
        for word, freq in entries.items():
            label = ("unique-reading-word" if len(entries) == 1 else
                     "highest-frequency-homophone" if freq == maximum else "lower-frequency-homophone")
            classes[word].add(label)
    return {word: next(iter(labels)) for word, labels in classes.items() if len(labels) == 1}


def summarize(cases, changes, compare_all=False):
    counts, reasons, slices = defaultdict(Counter), defaultdict(Counter), defaultdict(Counter)
    paired, discordant = defaultdict(dict), defaultdict(Counter)
    names = tuple(cases[0][-1])
    controls = [(a, b) for a, b in (
        ("A8", "B16"), ("A8", "B24"), ("A8", "C16"), ("A8", "D16"),
        ("B16", "C16"), ("B16", "D16"), ("C16", "D16"),
        ("A8", "C24"), ("A8", "D24"), ("B24", "C24"), ("B24", "D24"),
        ("C24", "D24")) if a in names and b in names]
    if compare_all:
        controls = list(combinations(names, 2))
    frequency_groups = word_frequency_groups() if compare_all else {}
    if changes:
        changes.writerow(["corpus", "row", "kind", "raw", "target", "previous",
                          "reference", "variant", "change", "beforeTop3", "afterTop3"])
    for corpus, i, kind, raw, target, prev, register, variants in cases:
        if set(variants) != set(names):
            raise ValueError(f"Missing or extra comparison for {corpus}:{i}")
        successes = {}
        published = words(variants["A8"]["top"])
        for variant, row in variants.items():
            top, base, pool = outcomes(row)
            hit = bool(target) and target in top
            successes[variant] = int(hit)
            c = counts[variant]
            if row["base"] != variants["A8"]["base"] or len(top) > 3 or int(row["hints"]) > 2:
                raise ValueError(f"Decoder contract mismatch at {corpus}:{i} ({variant})")
            if target:
                c["error"] += 1
                c["errorTop3"] += hit
                c[kind + "TopCount"] += hit
                c["firstChangeError"] += bool(base) and top[:1] != base[:1]
                if kind == "missing":
                    c["missing"] += 1
                    c["pool"] += target in pool
                    c["missingTop3"] += hit
                    if not hit:
                        route = row["route"]
                        reason = ("in-pool" if target in pool else route
                                  if route in {"exact", "initials", "length"} else route + "-outside-pool")
                        reasons[variant][reason] += 1
                    for subgroup in (("previous" if prev else "no-previous"), register,
                                     frequency_groups.get(target)):
                        if subgroup:
                            slices[variant, subgroup]["hit"] += hit
                            slices[variant, subgroup]["total"] += 1
            else:
                c["normal"] += 1
                c["hints"] += int(row["hints"]) > 0
                c["firstChangeNormal"] += bool(base) and top[:1] != base[:1]
                c["normalWithoutFirst"] += not base
                c["lostSecond"] += len(base) >= 2 and base[1] not in top
                c["lostThird"] += len(base) >= 3 and base[2] not in top
                c["lostSecondVsA"] += len(published) >= 2 and published[1] not in top
                c["lostThirdVsA"] += len(published) >= 3 and published[2] not in top
        if kind == "missing" and target:
            for ref, name in controls:
                d = successes[name] - successes[ref]
                totals = paired[ref, name].setdefault(target, [0, 0])
                totals[0] += d
                totals[1] += 1
                discordant[ref, name][d] += 1
                if d and changes:
                    changes.writerow([corpus, i, kind, raw, target, prev, ref, name,
                                      "+" if d > 0 else "-", variants[ref]["top"], variants[name]["top"]])
    print("variant missing pool missingTop3 error errorTop3 normal hints firstChangeNormal "
          "firstChangeError normalWithoutFirst lostSecond lostThird lostSecondVsA lostThirdVsA swap sub extra")
    columns = ("missing", "pool", "missingTop3", "error", "errorTop3", "normal", "hints",
               "firstChangeNormal", "firstChangeError", "normalWithoutFirst", "lostSecond", "lostThird",
               "lostSecondVsA", "lostThirdVsA", "swapTopCount", "subTopCount", "extraTopCount")
    for name, c in counts.items():
        print(name, *(c[k] for k in columns))
    print("reference variant gained lost delta_pp low95 high95")
    for key, groups in paired.items():
        d = discordant[key]
        print(*key, d[1], d[-1], *paired_interval(groups))
    for name, breakdown in reasons.items():
        print("miss", name, dict(sorted(breakdown.items())))
    for (name, subgroup), c in sorted(slices.items()):
        print("slice", name, subgroup, c["hit"], c["total"])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--corpus", type=Path, nargs=2, metavar=("SAMPLES", "REPLAY"),
                        required=True, action="append")
    parser.add_argument("--changes", type=Path, help="Write each gained/lost missing-letter Top3 case.")
    parser.add_argument("--ranker", nargs="+", action="append", default=[], metavar="ARG",
                        help="Compare C16 from another replay. Supply a label, then one replay per --corpus.")
    args = parser.parse_args()
    cases = []
    for ranker in args.ranker:
        if len(ranker) != len(args.corpus) + 1:
            parser.error("--ranker takes a label and one replay file per corpus")
    for index, (samples, replay) in enumerate(args.corpus, 1):
        batch = list(read_corpus(samples, replay))
        if args.ranker:
            for row in batch:
                variants = row[-1]
                for name in tuple(variants):
                    if name not in ("A8", "B16", "C16"):
                        del variants[name]
            for name, *paths in args.ranker:
                for row, other in zip(batch, read_corpus(samples, Path(paths[index - 1])), strict=True):
                    variants, incoming = row[-1], other[-1]
                    if name in variants or incoming["A8"] != variants["A8"] or incoming["C16"]["pool"] != variants["B16"]["pool"]:
                        raise ValueError(f"Incompatible same-pool replay for {samples}:{row[1]} ({name})")
                    variants[name] = incoming["C16"]
        cases.extend(batch)
    if args.changes:
        with args.changes.open("w", encoding="utf-8", newline="") as out:
            summarize(cases, csv.writer(out, delimiter="\t", lineterminator="\n"), bool(args.ranker))
    else:
        summarize(cases, None, bool(args.ranker))


if __name__ == "__main__":
    main()
