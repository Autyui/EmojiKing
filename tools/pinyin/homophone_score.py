"""Score missing-letter candidates using the competing words' dictionary frequencies."""
import argparse
import csv
from collections import defaultdict
from itertools import groupby
import math
from pathlib import Path


def contexts(left, right):
    return (left[-1:] + right[:1], left[-2:] + "|" + right[:2])


def local_counts(meta):
    tables = [defaultdict(lambda: [0] * 27) for _ in range(2)]
    prior = [1] * 27
    with meta.open(encoding="utf8", newline="") as src:
        readings = {row["reading"] for row in csv.DictReader(src, delimiter="\t")}
    for reading in sorted(readings):
        for i in range(len(reading) + 1):
            left = "^" + reading[:i]
            events = [(reading[i:] + "$", 26)]
            if i < len(reading):
                events.append((reading[i+1:] + "$", ord(reading[i]) - ord("a")))
            for right, label in events:
                prior[label] += 1
                for table, key in zip(tables, contexts(left, right)):
                    table[key][label] += 1
    total = sum(prior)
    return tables, [n / total for n in prior]


def gap_lifts(raw, counts):
    tables, prior = counts
    odds = []
    for i in range(len(raw) + 1):
        probs = prior
        for table, key, mass in zip(tables, contexts("^" + raw[:i], raw[i:] + "$"), (12, 6)):
            observed = table.get(key)
            if observed:
                norm = sum(observed) + mass
                probs = [(n + mass*p) / norm for n, p in zip(observed, probs)]
        odds.append([p / probs[-1] for p in probs[:-1]])
    mean = sum(map(sum, odds)) / ((len(raw)+1) * 26)
    return [[max(-6, min(6, math.log(p / mean))) for p in gap] for gap in odds]


def scored(rows, rank_cost, head_discount, count_model=None, gap_weight=0.):
    for _, group in groupby(rows, key=lambda row: row[0]):
        edits = [r for r in group if r[13] == "1.0" and not r[2].startswith(r[1])]
        if not edits:
            continue
        frequencies = defaultdict(list)
        for r in edits:
            frequencies[r[2]].append(float(r[7]) * 12)
        heads = {k: max(group) for k, group in frequencies.items()}
        mean_head = sum(heads.values()) / len(heads)
        raw = edits[0][1]
        lifts = gap_lifts(raw, count_model) if count_model else None
        for r in edits:
            row, _, reading, word, _, score = r[:6]
            log_freq = float(r[7]) * 12
            above = sum(x > log_freq for x in frequencies[reading])
            delta = -rank_cost * math.log1p(above) - head_discount * (heads[reading] - mean_head)
            if lifts:
                likelihood = max(lifts[i][ord(c) - ord("a")] for i, c in enumerate(reading)
                                 if reading[:i] + reading[i+1:] == raw)
                delta += gap_weight * likelihood
            # Calibrate order among eligible words without crossing the existing abstention threshold.
            base = float(score)
            adjusted = max(0., base + delta) if base >= 0 else min(-1e-8, base + delta)
            yield row, reading, word, 0, format(adjusted, ".12g")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("hits", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--rank-cost", type=float, required=True)
    parser.add_argument("--head-discount", type=float, required=True)
    parser.add_argument("--training-meta", type=Path)
    parser.add_argument("--gap-weight", type=float, default=0.)
    args = parser.parse_args()
    count_model = local_counts(args.training_meta) if args.training_meta else None
    with args.hits.open(encoding="utf8", newline="") as src, args.output.open("w", encoding="utf8", newline="") as dest:
        writer = csv.writer(dest, delimiter="\t", lineterminator="\n")
        writer.writerows(scored(csv.reader(src, delimiter="\t"), args.rank_cost, args.head_discount,
                                count_model, args.gap_weight))
