"""Paired comparison at the same boundaries. No fitting or candidate generation."""

import sys
from pathlib import Path

import numpy as np

NAMES = ("frequency", "adjacent", "gru", "linear", "light", "full", "basic")


def load(base, phase, words=None):
    with (base / "context.tsv").open(encoding="utf8") as f:
        nc, nw = map(int, next(f).split())
        for _ in range(nc):
            next(f)
        vocab = [next(f).split()[:2] for _ in range(nw)]
    ids = {w: i for i, (w, _) in enumerate(vocab, 1)}
    codes = [""] + [p for _, p in vocab]
    data = np.fromfile(base / f"{phase}.raw", "f").reshape(-1, len(NAMES), 3, 2)
    ends = []
    for name in ("home", "chat"):
        with np.load(base / f"{name}-{phase}.npz") as pred:
            ends.extend(np.where(pred["ids"] == 0, pred["probs"], 0).sum(1))
    off = clause = 0
    meta = []
    stop = []
    for line, end in zip(
        (base / f"context-{phase}.txt").read_text(encoding="utf8").splitlines(),
        ends,
        strict=True,
    ):
        u, i, w, y, py, cold, _ref, chosen = line.split("\t")
        if i == "0":
            clause += 1
            history = [0] * 5
        if phase == "dev" and clause % 5 != 0:
            continue
        stop.append(end)

        def token(word):
            return ids.setdefault(word, len(ids) + 1)

        history = history[1:] + [token(w)]
        old = [] if chosen == "-" else list(map(token, chosen.split()))
        length = 0 if y == "-" else len(py)
        meta.append(
            [
                clause,
                int(u),
                off,
                int(cold),
                0 if not length else token(y),
                length,
                int(len(y) >= 2),
                *history,
                *(old + [0] * (3 - len(old))),
            ]
        )
        for k in range(1, min(4, length)):
            assert all(
                codes[int(i)].startswith(py[:k]) for i in data[off + k, 5, :, 0] if i
            )
        off += max(1, min(4, length))
    assert off == len(data)
    if words is not None:
        words.extend(["", *ids])
    return (
        np.array(meta, dtype=np.int32),
        data,
        np.array([0] + list(map(len, ids))),
        np.array(stop),
    )


def repeats(ids, hist):
    return (ids > 0) & (ids[:, :, None] == hist[:, None, :]).any(2)


def gate(ids, scores, history, lengths, floor, echo, boost):
    repeat = repeats(ids, history)
    multi = lengths[ids] >= 2
    adjusted = scores + multi * boost
    allow = (ids > 0) & (adjusted >= floor) & (~repeat | (scores >= echo + multi * 0.5))
    ix = np.argsort(-np.where(allow, adjusted, -np.inf), axis=1, kind="stable")
    return np.take_along_axis(ids * allow, ix, axis=1)


def found(ids, y):
    return (y > 0) & (ids == y[:, None]).any(1)


def report(base, phase):
    words = []
    meta, data, lengths, end = load(base, phase, words)
    clause, user, off, cold, y, size, multi = meta[:, :7].T
    history = meta[:, 7:12]
    old = meta[:, 12:]
    valid = y > 0
    unseen = (cold == 1) & (multi == 1)
    zero = data[off]
    print("boundaries, non-end, unseen multi", len(y), valid.sum(), unseen.sum())
    print(
        "ZERO top1 exact3 multi coldMulti wrongEcho goodEcho slots endShown matchedOld matchedNew"
    )

    def summary(name, ids):
        hit = found(ids, y)
        repeat = repeats(ids, history) & valid[:, None]
        common = (
            np.arange(3)[None, :]
            < np.minimum((ids > 0).sum(1), (old > 0).sum(1))[:, None]
        )
        print(
            name,
            found(ids[:, :1], y).sum(),
            hit.sum(),
            (hit & (multi == 1)).sum(),
            (hit & unseen).sum(),
            (repeat & (ids != y[:, None])).sum(),
            (repeat & (ids == y[:, None])).sum(),
            (ids[valid] > 0).sum(),
            ((~valid) & (ids[:, 0] > 0)).sum(),
            found(old * common, y).sum(),
            found(ids * common, y).sum(),
        )

    summary("chosen", old)
    for j, name in enumerate(NAMES):
        summary(name, zero[:, j, :, 0].astype(int))
    logits = zero[:, 5, :, 1]
    raw = zero[:, 5, :, 0].astype(int)
    if phase == "dev":
        for stop in (0.35, 0.40, 0.45, 0.5):
            for echo in (-2.1, -2.0, -1.9):
                for boost in (0, 0.4):
                    pred = gate(raw, logits, history, lengths, -4.4, echo, boost)
                    pred[end >= stop] = 0
                    summary((stop, echo, boost), pred)
    selected = gate(raw, logits, history, lengths, -4.4, -2.0, 0)
    selected[end >= 0.45] = 0
    summary("selected", selected)
    # Match the earlier experiment's more permissive prefix metric too.
    actual = [""] * len(y)
    for i in range(len(y) - 2, -1, -1):
        if valid[i]:
            actual[i] = words[y[i]] + actual[i + 1]
    for name, pred in [("chosen", old), ("selected", selected)]:
        matches = np.array(
            [
                [bool(w) and text.startswith(words[w]) for w in row]
                for text, row in zip(actual, pred, strict=True)
            ]
        )
        echo = repeats(pred, history) & valid[:, None]
        print(
            "prefix",
            name,
            "top1 top3 wrongEcho goodEcho",
            matches[:, 0].sum(),
            matches.any(1).sum(),
            (echo & ~matches).sum(),
            (echo & matches).sum(),
        )
    for mask in (user > 0, user == 0):
        print(
            "corpus non-end, zero chosen/selected",
            (mask & valid).sum(),
            (mask & found(old, y)).sum(),
            (mask & found(selected, y)).sum(),
        )
    for k in (1, 2, 3):
        mask = size >= max(3, k + 1)
        common = data[off[mask] + k, :, :, 0].astype(int)
        same = (common[:, 2] > 0) & (common[:, 5] > 0)
        print(
            "matched slots, GRU/full coldMulti",
            same.sum(),
            *(
                (found(common[:, j] * same, y[mask]) & unseen[mask]).sum()
                for j in (2, 5)
            ),
        )
        print(
            "KEY",
            k,
            "all multi coldMulti",
            mask.sum(),
            (mask & (multi == 1)).sum(),
            (mask & unseen).sum(),
        )
        for j, name in enumerate(NAMES):
            ids = data[off[mask] + k, j, :, 0].astype(int)
            hit = found(ids, y[mask])
            if k == 2 and name in ("full", "gru", "adjacent"):
                for personal in (True, False):
                    sub = unseen[mask] & ((user[mask] > 0) == personal)
                    print(
                        "home" if personal else "chat",
                        "coldMulti",
                        (hit & sub).sum(),
                        "/",
                        sub.sum(),
                    )
            print(
                name,
                hit.sum(),
                (hit & (multi[mask] == 1)).sum(),
                (hit & unseen[mask]).sum(),
                "top1",
                found(ids[:, :1], y[mask]).sum(),
                "slots",
                (ids > 0).sum(),
            )

    # Every word is counted once. Assume an ideal user accepts the earliest
    # exact match, otherwise types out the word. Charge one key per tap.
    print("NET typed letters, possible net savings, home, chat")
    savings = {}
    for name, start, j in [
        ("old+gru", old, 2),
        ("old+adjacent", old, 1),
        ("old+full", old, 5),
        ("selected", selected, 5),
    ]:
        saved = np.zeros_like(y)
        for k in range(4):
            mask = (size > k + 1) & (saved == 0)
            ids = start[mask] if not k else data[off[mask] + k, j, :, 0].astype(int)
            saved[mask] = found(ids, y[mask]) * (size[mask] - k - 1)
        savings[name] = saved
        print(
            name, size.sum(), saved.sum(), saved[user > 0].sum(), saved[user == 0].sum()
        )
    # Resample whole clauses, preserving paired observations within a clause.
    changes = (savings["selected"] - savings["old+adjacent"]).astype(float)
    total = np.bincount(clause, changes)[np.unique(clause)]
    rng = np.random.default_rng(374)
    samples = [rng.choice(total, len(total)).sum() for _ in range(1000)]
    print(
        "delta vs old+adjacent, clause bootstrap 95%",
        changes.sum(),
        np.percentile(samples, [2.5, 97.5]),
    )


if __name__ == "__main__":
    report(Path(sys.argv[1]), sys.argv[2])
