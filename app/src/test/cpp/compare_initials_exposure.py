import csv
import sys
from collections import Counter, defaultdict
from contextlib import ExitStack

# Compare letters for the same term in one speaker's trace.
with ExitStack() as stack:
    files = [csv.reader(stack.enter_context(open(path, encoding="utf8")), delimiter="\t")
             for path in sys.argv[1:]]
    seen = Counter()
    counts = defaultdict(Counter)
    for query in zip(*files, strict=True):
        a = query[0]
        if any(x[:6] != a[:6] for x in query):
            raise ValueError("Unpaired query")
        if a[3] != "J":
            continue
        key = a[0], a[5]
        level = min(2, seen[key])
        seen[key] += 1
        for i, row in enumerate(query):
            c = counts[level, i]
            c["N"] += 1
            before, after = (0 < int(q[6]) <= 3 for q in (a, row))
            c["top3"] += after
            c["top1"] += int(row[6]) == 1
            c["net"] += after - before
            c["won"] += after and not before
            c["lost"] += before and not after
    for (level, i), stats in sorted(counts.items()):
        print(["new", "once", "repeat"][level], sys.argv[i+1], dict(stats))
