"""Freeze the fit partitions, then attach reference predictions for scoring only."""

import json
import sys
from collections import Counter, defaultdict
from pathlib import Path

from replay import rows


def prepare(base):
    chars, head = json.loads((base / "tiny.json").read_text(encoding="utf8"))
    users = {"pool": 0}
    events = defaultdict(Counter)
    freq = Counter()
    spelling = {}
    corpora = ("home", "chat")
    for name in corpora:
        for user, part, seq in rows(base / (name + ".tsv")):
            if part != "fit":
                continue
            uid = users.setdefault(user, len(users))
            for i, (w, py) in enumerate(seq):
                if spelling.setdefault(w, py) != py:
                    raise ValueError("expected deterministic word pronunciation")
                freq[w] += 1
                if uid:
                    events[uid, "", ""][w] += 1
                y = seq[i + 1][0] if i + 1 < len(seq) else ""
                events[0, "", w][y] += 1
                if uid:
                    events[uid, "", w][y] += 1
                if i:
                    events[0, seq[i - 1][0], w][y] += 1
                if y:
                    for j in range(max(0, i - 4), i):
                        events[-1, "", seq[j][0]][y] += 1

    ids = {"": 0}
    with (base / "context.tsv").open("w", encoding="utf8") as f:
        print(len(chars), len(freq), file=f)
        for c, ix in chars.items():
            print(c, ix, file=f)
        for w, count in freq.most_common():
            ids[w] = len(ids)
            print(w, spelling[w], count, head.get(w, 1), file=f)
        for (owner, a, b), counts in events.items():
            minimum = 3 if owner == -1 else 1
            if a and counts.total() < 2:
                continue
            cap = 48 if owner == -1 else (128 if b else 2048)
            bucket = [(ids[y], n) for y, n in counts.most_common(cap) if n >= minimum]
            if bucket:
                print(
                    owner,
                    ids[a],
                    ids[b],
                    counts.total(),
                    len(bucket),
                    *(v for row in bucket for v in row),
                    file=f,
                )

    for phase in ("dev", "test"):
        with (base / f"context-{phase}.txt").open("w", encoding="utf8") as out:
            for name in corpora:
                with (
                    (base / f"{name}-{phase}.chosen").open(encoding="utf8") as pred,
                    (base / f"{name}.ref").open(encoding="utf8") as native,
                ):
                    for user, part, seq in rows(base / (name + ".tsv")):
                        if part == "fit":
                            continue
                        for i, (w, py) in enumerate(seq):
                            static = next(native).split("\t")[0].strip()
                            if part == phase:
                                truth = seq[i + 1] if i + 1 < len(seq) else ("-", "-")
                                cold = truth[0] not in events[0, "", w]
                                print(
                                    users[user],
                                    i,
                                    w,
                                    *truth,
                                    int(cold),
                                    static or "-",
                                    next(pred).strip() or "-",
                                    sep="\t",
                                    file=out,
                                )
                    assert next(pred, None) is None
                    assert next(native, None) is None


if __name__ == "__main__":
    prepare(Path(sys.argv[1]))
