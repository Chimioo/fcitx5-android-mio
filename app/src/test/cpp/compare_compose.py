"""Compare paired outputs of living_compose_eval, reporting exact full-span ranks."""

import csv
import sys
from contextlib import ExitStack
from collections import defaultdict


def compare(paths):
    groups = defaultdict(list)
    with ExitStack() as stack:
        readers = [csv.reader(stack.enter_context(open(path, encoding="utf8")), delimiter="\t")
                   for path in paths]
        for rows in zip(*readers, strict=True):
            row = rows[0]
            if any(len(r) != 8 or r[:6] != row[:6] for r in rows):
                raise ValueError(f"Unaligned queries: {rows}")
            data = [(int(r[6]), int(r[7])) for r in rows]
            mode = row[3]
            groups[mode].append(data)
            groups[mode + ("-start" if row[2] == "0" else "-mid")].append(data)
            if mode == "F" and len(row[5]) > 1:
                groups["F-multi"].append(data)
    if not groups:
        raise ValueError("No data")
    for group, items in sorted(groups.items()):
        print(group, len(items))
        for i, name in enumerate(paths):
            times = sorted(r[i][1] for r in items)
            if group.startswith("N"):
                print(name, "next-token rank")
            else:
                print(name, "P50/P95 us", times[len(times)//2], times[len(times)*95//100])
            for k in (1, 3):
                hits = [0 < r[i][0] <= k for r in items]
                ref = [0 < r[0][0] <= k for r in items]
                won = sum(a and not b for a, b in zip(hits, ref))
                lost = sum(b and not a for a, b in zip(hits, ref))
                print(f"  top{k} {sum(hits)} ({sum(hits)/len(items):.3%}) "
                      f"won={won} lost={lost} net={won-lost} pp={(won-lost)*100/len(items):+.3f}")


if __name__ == "__main__":
    compare(sys.argv[1:])
