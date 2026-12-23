"""Matched zero-key evaluation. All arms get exactly the previous visible slot count."""

import sys
from collections import Counter
from pathlib import Path

import numpy as np


def chunks(words):
    return [
        tuple(w for w in words[i : i + 3] if w != "-") for i in range(0, len(words), 3)
    ]


def evaluate(base, phase):
    names = ("memory", "focused", "local", "single", "ensemble", "topic")
    stats = [Counter() for _ in names]
    deltas = {}
    events = []
    with (
        (base / f"memory-{phase}.txt").open(encoding="utf8") as original,
        (base / f"wide-{phase}.txt").open(encoding="utf8") as wide,
    ):
        for before, after in zip(original, wide, strict=True):
            group, pos, w, y, cold, user, *old = before.rstrip().split("\t")
            check, *new = after.rstrip().split("\t")
            assert group == check
            prev = chunks(old)
            curr = chunks(new)
            assert curr[0] == prev[0], (group, prev[0], curr[0])
            options = [prev[2], prev[-1], *curr[1:]]
            if pos == "0":
                history = []
            history.append(w)
            events.append((y, options))
            assert all(len(t) == len(set(t)) == len(prev[0]) for t in options)
            if y == "-":
                continue
            row = deltas.setdefault(group, [0] * len(names))
            for i, c in enumerate(options):
                s = stats[i]
                hit = y in c
                s["n"] += 1
                s["first"] += int(bool(c) and c[0] == y)
                s["exact"] += hit
                s["multi"] += hit and len(y) > 1
                s["coldMulti"] += hit and len(y) > 1 and cold == "1"
                s["far"] += hit and len(history) >= 6
                s["home" if user != "0" else "chat"] += hit
                s["gain"] += hit and y not in options[0]
                s["loss"] += not hit and y in options[0]
                s["correctRepeat"] += hit and y in history[-5:]
                s["wrongRepeat"] += sum(t in history[-5:] and t != y for t in c)
                s["slots"] += len(c)
                row[i] += int(hit) - int(y in options[0])
    tail = ""
    for y, options in reversed(events):
        if y == "-":
            tail = ""
            continue
        tail = y + tail
        for s, c in zip(stats, options, strict=True):
            s["prefix"] += tail.startswith(c)
    for name, s in zip(names, stats, strict=True):
        print(name, dict(s))
    delta = np.array(list(deltas.values()))
    rng = np.random.default_rng(374)
    for a, b in ((4, 0), (4, 2), (4, 3), (5, 4)):
        diff = delta[:, a] - delta[:, b]
        bounds = np.percentile(
            [rng.choice(diff, len(diff)).sum() for _ in range(1000)], [2.5, 97.5]
        )
        print(names[a], "minus", names[b], diff.sum(), bounds)
    rows = [Counter() for _ in range(3)]
    with (
        (base / f"result-topics-{phase}.txt").open(encoding="utf8") as src,
        (base / f"wide-topics-{phase}.txt").open(encoding="utf8") as wide,
    ):
        for old, new in zip(src, wide, strict=True):
            a = old.rstrip().split("\t")
            b = new.rstrip().split("\t")
            assert a[:4] == b[:4]
            k, _noun, y, novel = a[:4]
            s = rows[int(k)]
            s["n"] += 1
            s["novel"] += int(novel)
            for name, c in zip(names, chunks(a[4:])[1:3] + chunks(b[4:]), strict=True):
                s[name] += y in c
                s[name + "Top"] += int(bool(c) and c[0] == y)
                s[name + "Novel"] += int(y in c and novel == "1")
    for k, s in enumerate(rows):
        print("topic", k, dict(s))


if __name__ == "__main__":
    evaluate(Path(sys.argv[1]), sys.argv[2])
