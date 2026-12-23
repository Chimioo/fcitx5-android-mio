"""Zero-key exact hits, paired gains/losses and independent topic substitution tests."""

import sys
from collections import Counter
from pathlib import Path

import numpy as np

names = (
    "previous",
    "half",
    "learned",
    "strong",
    "gap",
    "semantic",
    "loose",
    "combined",
    "strict",
    "swap",
    "last5",
    "focused",
)


def evaluate(base, phase):
    tags = {
        w: t
        for _, w, t in map(
            str.split, (base / "tags.txt").read_text(encoding="utf8").splitlines()
        )
    }
    stats = {n: Counter() for n in names}
    by_clause = {}
    slots = ends = 0
    for line in (base / f"memory-{phase}.txt").read_text(encoding="utf8").splitlines():
        group, pos, w, y, cold, user, *args = line.split("\t")
        if int(pos) == 0:
            history = []
        assert len(history) == int(pos)
        history.append(w)
        choices = [
            tuple(w for w in args[j : j + 3] if w != "-")
            for j in range(0, len(args), 3)
        ]
        cue = "".join(history[-2:]).endswith(
            (
                "还没",
                "还没有",
                "一直没",
                "准备",
                "打算",
                "正在",
                "一直想",
                "还想",
                "想要",
                "必须",
                "还得",
                "还要",
                "需要",
            )
        )
        expected = choices[7] if cue else choices[2]
        assert choices[11] == expected
        assert len(choices) == len(names)
        assert all(len(c) == len(set(c)) == len(choices[0]) for c in choices)
        if y == "-":
            ends += bool(choices[0])
            continue
        slots += len(choices[0])
        baseline = y in choices[0]
        noun_before = any(tags.get(token) == "n" for token in history[-12:-2])
        verb_after = tags.get(y) in ("v", "vg", "vn")
        diff = by_clause.setdefault(group, [0] * len(names))
        for j, (name, c) in enumerate(zip(names, choices, strict=True)):
            s = stats[name]
            hit = y in c
            s["n"] += 1
            s["top"] += int(bool(c) and c[0] == y)
            s["hit"] += hit
            s["multi"] += hit and len(y) > 1
            s["coldMulti"] += hit and len(y) > 1 and cold == "1"
            s["wrong"] += sum(t in history[-5:] and t != y for t in c)
            s["repeat"] += hit and y in history[-5:]
            s["gain"] += hit and not baseline
            s["loss"] += baseline and not hit
            s["home" if user != "0" else "chat"] += hit
            if noun_before and verb_after:
                s["nounVerbN"] += 1
                s["nounVerb"] += hit
                s["nounVerbFirst"] += bool(c) and c[0] == y
            if choices[11] != choices[2]:
                s["actionN"] += 1
                s["action"] += hit
                s["actionFirst"] += bool(c) and c[0] == y
            if len(history) >= 6:
                s["farN"] += 1
                s["far"] += hit
                s["farMulti"] += hit and len(y) > 1
            diff[j] += int(hit) - int(baseline)
    print("slots, endShows", slots, ends)
    for n, s in stats.items():
        print(n, dict(s))
    deltas = np.asarray(list(by_clause.values()))
    rng = np.random.default_rng(374)
    for j in (2, 7, 9, 11):
        arr = deltas[:, j]
        ci = np.percentile(
            [rng.choice(arr, len(arr)).sum() for _ in range(1000)], [2.5, 97.5]
        )
        print(names[j], arr.sum(), "paired clause 95%", ci)
    for j in (2, 9, 10):
        arr = deltas[:, 11] - deltas[:, j]
        ci = np.percentile(
            [rng.choice(arr, len(arr)).sum() for _ in range(1000)], [2.5, 97.5]
        )
        print("focused minus", names[j], arr.sum(), "paired clause 95%", ci)
    # Stress test constructed from held-out verb/noun adjacencies. Not natural accuracy.
    stats = [Counter() for _ in range(3)]
    for line in (
        (base / f"result-topics-{phase}.txt").read_text(encoding="utf8").splitlines()
    ):
        k, _noun, y, cold, *args = line.split("\t")
        s = stats[int(k)]
        s["n"] += 1
        s["novel"] += int(cold)
        for j, name in enumerate(("previous", "learned", "focused", "swap")):
            c = args[3 * j : 3 * j + 3]
            s[name] += y in c
            s[name + "First"] += c[0] == y
            s[name + "Novel"] += int(y in c and cold == "1")
    for j, s in enumerate(stats):
        print("topic", j, dict(s))


if __name__ == "__main__":
    evaluate(Path(sys.argv[1]), sys.argv[2])
