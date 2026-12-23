"""Recompute novelty against the unpruned, additional word stream, not just the old fit table."""

import sys
from collections import Counter
from pathlib import Path

import numpy as np

base = Path(sys.argv[1])
with (base / "context.tsv").open(encoding="utf8") as lex:
    nc, n = map(int, next(lex).split())
    for _ in range(nc):
        next(lex)
    vocab = {next(lex).split()[0]: i for i in range(1, n + 1)}
words = np.memmap(base / "wide-tokens.bin", dtype="<u2", mode="r")
seen = np.zeros((n + 1, n + 1), dtype=bool)
for start in range(0, len(words) - 1, 2000000):
    seq = words[start : start + 2000001]
    a, b = seq[:-1], seq[1:]
    ok = (a > 0) & (b > 0) & (a <= n) & (b <= n)
    seen[a[ok], b[ok]] = True

s = Counter()
with (
    (base / "memory-test.txt").open(encoding="utf8") as old,
    (base / "wide-test.txt").open(encoding="utf8") as new,
):
    for before, after in zip(old, new, strict=True):
        group, _, w, y, cold, _, *prev = before.split()
        key, *curr = after.split()
        assert group == key
        if cold != "1" or len(y) < 2:
            continue
        a, b = vocab.get(w), vocab.get(y)
        if not a or not b:
            s["oov"] += 1
            continue
        arm = "seen" if seen[a, b] else "unseen"
        s[arm] += 1
        s[arm + "Base"] += y in prev[6:9]
        s[arm + "New"] += y in curr[9:12]
print("natural multiword, previously unseen", dict(s))
stats = [Counter() for _ in range(3)]
with (
    (base / "result-topics-test.txt").open(encoding="utf8") as old,
    (base / "wide-topics-test.txt").open(encoding="utf8") as new,
):
    for before, after in zip(old, new, strict=True):
        k, noun, y, cold, *prev = before.split()
        head = after.split()
        assert [k, noun, y, cold] == head[:4]
        if cold != "1" or seen[vocab[y], vocab[noun]]:
            continue
        s = stats[int(k)]
        s["n"] += 1
        s["focused"] += y in prev[6:9]
        s["ensemble"] += y in head[10:13]
        s["topic"] += y in head[13:16]
for i, s in enumerate(stats):
    print("probe", i, dict(s))
