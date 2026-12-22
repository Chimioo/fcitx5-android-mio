"""Exact full-span recall by number of earlier occurrences in the same user trace."""
import csv
import sys
from collections import Counter, defaultdict


def analyze(left, right):
    history = Counter()
    results = defaultdict(Counter)
    terms = defaultdict(Counter)
    with open(left, encoding="utf8") as a, open(right, encoding="utf8") as b:
        for x, y in zip(csv.reader(a, delimiter="\t"), csv.reader(b, delimiter="\t"), strict=True):
            if len(x) != 8 or len(y) != 8 or x[:6] != y[:6]:
                raise ValueError(f"Different queries: {x} vs {y}")
            key = x[0], x[3], x[5]
            repeated = history[key] >= 2
            history[key] += 1
            before, after = int(x[6]), int(y[6])
            for scope in ("all", "seen_twice" if repeated else "cold", x[0]):
                out = results[x[3], scope]
                out["total"] += 1
                for label, rank in [("before", before), ("after", after)]:
                    out[label + "_present"] += rank > 0
                    out[label + "_top1"] += rank == 1
                    out[label + "_top3"] += 0 < rank <= 3
                out["added_top3"] += (0 < after <= 3) and not (0 < before <= 3)
                out["lost_top3"] += (0 < before <= 3) and not (0 < after <= 3)
            if (0 < after <= 3) != (0 < before <= 3):
                terms[x[3], "won" if 0 < after <= 3 else "lost"][x[4], x[5]] += 1
    for name, c in sorted(results.items()):
        print(name, dict(c))
    for name, c in sorted(terms.items()):
        print(name, c.most_common(10))


if __name__ == "__main__":
    analyze(*sys.argv[1:])
