"""Calibrate missing-letter scores with the relative frequencies of homophones."""
import argparse
from collections import defaultdict
from itertools import groupby
import math
from pathlib import Path

import numpy as np

from gap_model import LEXICON, rows


def word_priors():
    frequencies = defaultdict(dict)
    for word, sound, freq in rows(LEXICON):
        group = frequencies[sound.replace(" ", "")]
        group[word] = max(group.get(word, 0), int(freq))
    priors = {}
    for reading, group in frequencies.items():
        total = sum(group.values())
        for word, freq in group.items():
            priors[reading, word] = math.log(freq / total)
    return priors


def fit(args, priors):
    samples = list(rows(args.samples))
    if any(row[0] != "train" for row in samples):
        raise ValueError("Word prior fitting requires a training fold")
    scores = {(i, key, word): float(score) for i, key, word, _, score in rows(args.scores)}
    vectors, scoresets, labels = [], [], []
    for i, hits in groupby(rows(args.hits), key=lambda row: row[0]):
        target = samples[int(i)][3]
        # The export is in statistical priority order. C16 keeps one entry per surface.
        pool = {}
        for _, raw, key, word, _, stat, *fields in hits:
            editable = float(fields[7]) == 1 and not key.startswith(raw)
            if editable:
                value = scores.pop((i, key, word)), priors[key, word], True
            else:
                value = float(stat), 0., False
            pool.setdefault(word, value)
        words = list(pool)[:16]
        if target and target not in words:
            continue
        n = 16 - len(words)
        values = [pool[word] for word in words]
        if not any(editable for _, _, editable in values):
            continue
        vectors.append([0.] + [x[1] for x in values] + [0.]*n)
        scoresets.append([0.] + [x[0] for x in values] + [-1e4]*n)
        labels.append(1 + words.index(target) if target else 0)
    if scores:
        raise ValueError("Gap predictions include a candidate outside the training export")
    x, base = np.array(vectors), np.array(scoresets)
    target_mean = x[np.arange(len(labels)), labels].mean()
    weight = 0.
    # Newton steps on the regularized conditional softmax loss (including abstention).
    for _ in range(32):
        z = base + x * weight
        p = np.exp(z - z.max(axis=1, keepdims=True))
        p /= p.sum(axis=1, keepdims=True)
        mean = (p * x).sum(axis=1)
        variance = (p * (x - mean[:, None])**2).sum(axis=1).mean()
        step = (mean.mean() - target_mean + .01 * weight) / (variance + .01)
        weight -= np.clip(step, -1, 1)
        if abs(step) < 1e-8:
            break
    args.output.write_bytes(f"{weight:.8g}\n".encode("ascii"))
    print(len(labels), "training pools; log frequency share coefficient", weight)


def score(args, priors):
    coefficient = float(args.weights.read_text(encoding="ascii"))
    with args.output.open("w", encoding="utf-8", newline="\n") as out:
        for i, reading, word, bonus, old in rows(args.scores):
            base = float(old)
            updated = base + coefficient * priors[reading, word]
            # Only reorder candidates on the same side of the existing show threshold.
            updated = max(0., updated) if base >= 0 else min(-1e-8, updated)
            out.write(f"{i}\t{reading}\t{word}\t{bonus}\t{updated:.9g}\n")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    actions = parser.add_subparsers(dest="action", required=True)
    for name, flags in (("train", ("samples", "hits")), ("score", ("weights",))):
        sub = actions.add_parser(name)
        for flag in (*flags, "scores", "output"):
            sub.add_argument("--" + flag, type=Path, required=True)
    args = parser.parse_args()
    (fit if args.action == "train" else score)(args, word_priors())
