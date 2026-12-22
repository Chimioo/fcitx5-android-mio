"""Break down Living initials misses and paired changes in a decoder trace."""
import csv
import sys
from collections import Counter, defaultdict
from contextlib import ExitStack


def trace(paths):
    outcomes = defaultdict(Counter)
    changes = defaultdict(Counter)
    with ExitStack() as stack:
        inputs = [csv.reader(stack.enter_context(open(p, encoding="utf8")), delimiter="\t")
                  for p in paths]
        for diag, base, recall, final in zip(*inputs, strict=True):
            if any(len(r) != 8 or r[:6] != diag[:6] for r in (diag, base, recall, final)):
                raise ValueError(f"Unaligned query {diag}")
            if diag[3] != "J":
                continue
            stage, rank = int(diag[7]), int(diag[6])
            if stage not in (0, 1, 3) or (rank and stage != 3):
                raise ValueError(f"Invalid decoder trace {diag}")
            reason = ("top3" if 0 < rank <= 3 else "tail" if rank else
                      {0: "missing", 1: "dedup", 3: "pruned"}[stage])
            a, b, c = (int(r[6]) for r in (base, recall, final))
            for group in ("all", "stage " + reason, "speaker " + diag[0],
                          "length " + str(len(diag[4]))):
                out = outcomes[group]
                out["n"] += 1
                for name, k in zip(("base", "recall", "final"), (a, b, c)):
                    out[name + "_present"] += k > 0
                    out[name + "_top3"] += 0 < k <= 3
            for name, x, y in (("overall", a, c), ("style", b, c)):
                hit1, hit2 = 0 < x <= 3, 0 < y <= 3
                if hit1 != hit2:
                    changes[name + (" won" if hit2 else " lost")][tuple(diag[4:6])] += 1
    if not outcomes:
        raise ValueError("No initials queries")
    for key, out in sorted(outcomes.items()):
        print(key, dict(out))
    for key, terms in sorted(changes.items()):
        print(key, terms.most_common(10))


if __name__ == "__main__":
    if len(sys.argv) != 5:
        sys.exit("diagnose_initials.py stage.tsv baseline.tsv recall.tsv final.tsv")
    trace(sys.argv[1:])
