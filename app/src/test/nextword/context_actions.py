"""Evaluate an optional third suggestion from verb-object associations."""

import math
import sys
from collections import Counter, defaultdict
from pathlib import Path

import numpy as np
from context_eval import gate, load


def build(base):
    with (base / "context.tsv").open(encoding="utf8") as f:
        nc, nw = map(int, next(f).split())
        for _ in range(nc):
            next(f)
        table = [["", "", 0]] + [next(f).split() for _ in range(nw)]
    link = defaultdict(list)
    for line in (base / "links.txt").read_text().splitlines():
        a, v, score = line.split()
        a, v = int(a), int(v)
        count = int(table[v][2])
        if float(score) < 0.25 or count < 3:
            continue
        value = float(score) + 0.24 * math.log(min(500, count))
        link[a].append((value, v))
    triggers = {
        "没",
        "还没",
        "没有",
        "要",
        "想",
        "得",
        "能",
        "会",
        "可以",
        "需要",
        "怎么",
        "去",
        "先",
        "再",
        "正在",
        "已经",
        "刚",
        "还在",
        "不想",
        "不会",
        "不能",
        "准备",
        "记得",
        "别",
        "忘了",
    }
    with (base / "actions.txt").open("w", encoding="utf8") as out:
        for i, row in enumerate(table):
            if row[0] in triggers:
                print(0, i, 0, file=out)
        for a, entries in link.items():
            for value, v in sorted(entries, reverse=True):
                if value >= 1.25:
                    print(a, v, round(value, 4), file=out)
    return table


def evaluate(base, phase):
    table = build(base)
    meta, data, lengths, end = load(base, phase)
    _clause, _user, off, cold, y, size, multi = meta[:, :7].T
    hist = meta[:, 7:12]
    actions = defaultdict(list)
    for line in (base / "actions.txt").read_text().splitlines():
        a, v, value = line.split()
        actions[int(a)].append((int(v), float(value)))
    triggers = {v for v, _ in actions[0]}
    del actions[0]
    requests = []
    for i in np.flatnonzero(np.isin(hist[:, -1], list(triggers))):
        context = hist[i].tolist()
        obj = next((w for w in reversed(context[:-1]) if w in actions), None)
        if obj:
            requests.append((i, obj, context))
    # Recover typed letters even for words outside the training vocabulary.
    codes = []
    group = 0
    for line in (base / f"context-{phase}.txt").read_text(encoding="utf8").splitlines():
        _, pos, _, _, py, *_ = line.split("\t")
        group += pos == "0"
        if phase == "test" or group % 5 == 0:
            codes.append(py)
    pronouns = {
        i
        for i, row in enumerate(table)
        if row[0] in ["我", "你", "他", "她", "我们", "你们", "他们"]
    }
    for k in range(4):
        r = data[off + np.minimum(k, np.maximum(size - 1, 0)), 5]
        ids = r[:, :, 0].astype(int)
        if not k:
            ids = gate(ids, r[:, :, 1], hist, lengths, -4.4, -2.0, 0)
            ids[end >= 0.45] = 0
        for cutoff, narrow in (
            [(1.25, False), (1.5, False), (1.75, False), (2.0, False)]
            if phase == "dev"
            else [(1.5, False)]
        ) + [(1.25, True)]:
            stats = Counter()
            for i, obj, context in requests:
                if narrow and not pronouns.intersection(
                    context[5 - context[::-1].index(obj) : -1]
                ):
                    continue
                if k and size[i] <= k:
                    continue
                if not ids[i, 0]:
                    continue
                for v, value in actions[obj]:
                    if value < cutoff:
                        break
                    if v in context or not table[v][1].startswith(codes[i][:k]):
                        continue
                    if v not in ids[i]:
                        stats["changes"] += 1
                        stats["gain"] += int(y[i] == v)
                        stats["loss"] += int(y[i] == ids[i, 2] and y[i] != 0)
                        stats["end"] += int(not y[i])
                        stats["coldMultiGain"] += int(
                            y[i] == v and cold[i] and multi[i]
                        )
                        stats["coldMultiLoss"] += int(
                            y[i] == ids[i, 2] and cold[i] and multi[i]
                        )
                    break
            print(phase, k, cutoff, "narrow" if narrow else "all", dict(stats))


if __name__ == "__main__":
    evaluate(Path(sys.argv[1]), sys.argv[2])
