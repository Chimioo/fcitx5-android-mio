"""Score cold transitions separately from memorized continuations."""

import json
import sys
from collections import Counter, defaultdict
from itertools import pairwise
from pathlib import Path

import numpy as np
from replay import rows
from zero import Backoff, blend, guarded

base = Path(sys.argv[1])
phase = sys.argv[2]
vocab = {i: w for w, i in json.loads((base / "tiny.json").read_text())[1].items()}
vocab[0] = ""
models = defaultdict(Backoff)
pairs = set()
for name in ["chat", "home"]:
    for u, part, toks in rows(base / f"{name}.tsv"):
        if part == "fit":
            seq = tuple(w for w, _ in toks)
            pairs.update(pairwise(seq))
            models[u].add(seq)
for m in models.values():
    m.freeze()


def knn():
    # Compare only with earlier clauses from this speaker, never the query or later text.
    def labels(split):
        who = []
        labels = []
        for u, part, toks in rows(base / "home.tsv"):
            if part == split:
                who.extend([u] * len(toks))
                labels.extend([w for w, _ in toks[1:]] + [""])
        return np.array(who), np.array(labels)

    def states(split):
        x = np.load(base / f"home-{split}-states.npy")
        return x / np.maximum(np.linalg.norm(x, axis=1, keepdims=True), 1e-8)

    train = states("fit")
    test = states(phase)
    owners, words = labels("fit")
    target, _ = labels(phase)
    results = [{} for _ in target]
    for u in sorted(set(target)):
        mask = np.flatnonzero(owners == u)[-4096:]
        src = train[mask].T.copy()
        labels_u = words[mask].tolist()
        dest = np.flatnonzero(target == u)
        for start in range(0, len(dest), 512):
            batch = dest[start : start + 512]
            sims = test[batch] @ src
            ids = np.argpartition(-sims, 23, axis=1)[:, :24]
            weights = np.exp(12 * (np.take_along_axis(sims, ids, axis=1) - 1))
            weights /= weights.sum(axis=1, keepdims=True) + 0.18
            for j, ix, ws in zip(batch, ids.tolist(), weights.tolist()):
                dist = Counter()
                hits = Counter()
                for i, w in zip(ix, ws):
                    dist[labels_u[i]] += w
                    hits[labels_u[i]] += 1
                results[j] = {w: score for w, score in dist.items() if hits[w] >= 2}
    return results


def rank(neural, prior, static, h, scale, cache=None):
    scores = Counter(neural)
    for w, p in prior.items():
        scores[w] += scale * p
    if cache:
        for w, p in cache.items():
            scores[w] += 0.55 * p
    for w, v in zip(static, (0.013, 0.008, 0.005)):
        scores[w] += v
    end = scores.pop("", 0)
    for w in list(scores):
        if w in h:
            threshold = 0.15 if len(w) > 1 else (0.045 if h[-1] == w else 0.08)
            # Similar examples cannot authorize copying from the recent text.
            evidence = max(prior.get(w, 0), neural.get(w, 0))
            if evidence < threshold:
                del scores[w]
            else:
                scores[w] *= 0.85
    return [w for w, v in scores.most_common(3) if v >= 0.009 * (1 + 2 * end)]


def selective(neural, prior, static, h, gate, scale, allow):
    scores = Counter(neural)
    for w, p in prior.items():
        scores[w] += scale * p
    end = max(neural.get("", 0), prior.get("", 0))
    scores.pop("", None)
    for w, v in zip(static, (0.028, 0.016, 0.01)):
        scores[w] += v if len(w) == 1 else v * 1.45
    for w in list(scores):
        if w in h:
            if w not in allow:
                del scores[w]
                continue
            scores[w] *= 0.84
        if len(w) > 1:
            scores[w] *= 1.27
    if gate is None:
        if not allow and end > 0.38:
            return []
        if end > 0.45 and max(scores.values(), default=0) < 0.12:
            return []
        gate = 0.012
    floor = gate * (1 + 3 * end)
    return [w for w, v in scores.most_common(3) if v >= floor]


def calibrate():
    # Compare actual and predicted word counts only when the model proposed that word.
    # Learn a bounded per-speaker residual independent of literal suffix matches.
    train = np.load(base / "home-fit.npz")
    expect = defaultdict(Counter)
    observed = defaultdict(Counter)
    actual = [
        (u, word)
        for u, split, seq in rows(base / "home.tsv")
        if split == "fit"
        for word in [*(w for w, p in seq[1:]), ""]
    ]
    assert len(actual) == len(train["ids"])
    for (u, truth), ids, probs in zip(
        actual, train["ids"].tolist(), train["probs"].tolist()
    ):
        for i, p in zip(ids, probs):
            if i < 2:
                continue
            w = vocab[i]
            expect[u][w] += p
            observed[u][w] += truth == w
    return {
        u: {
            w: max(0.4, min(2.5, ((observed[u][w] + 5) / (e + 5)) ** 0.8))
            for w, e in counts.items()
        }
        for u, counts in expect.items()
    }


def evaluate(name):
    data = np.load(base / f"{name}-{phase}.npz")
    ids = data["ids"].tolist()
    ps = data["probs"].tolist()
    export = "--export" in sys.argv
    cache = (
        knn() if name == "home" and "--style" not in sys.argv and not export else None
    )
    predictions = []
    style = calibrate() if name == "home" else {}
    pos = 0
    shuffled = np.random.default_rng(374).permutation(len(ids))
    isolated = json.loads((base / f"{name}-{phase}-last.json").read_text())
    stats = defaultdict(Counter)
    with (base / f"{name}.ref").open(encoding="utf8") as f:
        for u, part, toks in rows(base / f"{name}.tsv"):
            if part == "fit":
                continue
            seq = tuple(w for w, _ in toks)
            for i in range(1, len(seq) + 1):
                line = next(f)
                if part != phase:
                    continue
                h = seq[max(0, i - 5) : i]
                static = line.split("\t")[0].split()
                neural = {vocab[j]: v for j, v in zip(ids[pos], ps[pos]) if j != 1}
                levels = []
                for k in range(1, min(3, i) + 1):
                    if name == "home":
                        levels.append(models["pool"].small.get(h[-k:]))
                    levels.append(models[u].small.get(h[-k:]))
                prior = blend(levels)
                old = guarded(prior, static, h, 0.024, "selective")
                if export:
                    predictions.append(
                        " ".join(selective(neural, prior, static, h, None, 0.85, old))
                    )
                    pos += 1
                    continue
                variants = {
                    "previous": old,
                    "gru": rank(neural, {}, [], h, 0),
                    "hybrid": rank(neural, prior, static, h, 0.55),
                    "strong": rank(neural, prior, static, h, 1.25),
                }
                if cache is not None:
                    variants["memory"] = rank(
                        neural, prior, static, h, 0.55, cache[pos]
                    )
                for gate in (0.012, 0.019, 0.025):
                    variants["limit" + str(gate)] = selective(
                        neural, prior, static, h, gate, 0.85, old
                    )
                chosen = selective(neural, prior, static, h, None, 0.85, old)
                variants["chosen"] = chosen
                if style:
                    other = list(style)[(list(style).index(u) + 1) % len(style)]
                    for tag, owner in (("speaker", u), ("wrongSpeaker", other)):
                        modified = {
                            w: v * style[owner].get(w, 1.0) for w, v in neural.items()
                        }
                        variants[tag] = selective(
                            modified, prior, static, h, None, 0.85, old
                        )
                alt = shuffled[pos]
                for tag, (cls, score) in (
                    ("shuffle", (ids[alt], ps[alt])),
                    ("last", isolated[h[-1]]),
                ):
                    masked = {vocab[j]: v for j, v in zip(cls, score) if j != 1}
                    variants[tag] = selective(masked, prior, static, h, None, 0.85, old)
                variants["noNet"] = selective({}, prior, static, h, None, 0.85, old)
                n = min(len(old), len(chosen))
                variants["oldMatched"] = old[:n]
                variants["newMatched"] = chosen[:n]
                if name == "home":
                    p = blend(levels[::2])
                    variants["noPersonal"] = selective(
                        neural,
                        p,
                        static,
                        h,
                        None,
                        0.85,
                        guarded(p, static, h, 0.024, "selective"),
                    )
                if "--style" in sys.argv:
                    variants = {
                        tag: variants[tag]
                        for tag in ("chosen", "speaker", "wrongSpeaker")
                    }
                pos += 1
                actual = "".join(seq[i:])
                novel = bool(actual) and (seq[i - 1], seq[i]) not in pairs
                for tag, cands in variants.items():
                    s = stats[tag]
                    if not actual:
                        s["endShow"] += bool(cands)
                        continue
                    match = [w for w in cands if actual.startswith(w)]
                    s["n"] += 1
                    s["top"] += bool(cands) and actual.startswith(cands[0])
                    s["hit"] += bool(match)
                    s["exact"] += seq[i] in cands
                    s["chars"] += max(map(len, match), default=0)
                    s["multi"] += any(len(w) >= 2 for w in match)
                    s["slots"] += len(cands)
                    s["wrong"] += sum(w in h and w not in match for w in cands)
                    s["wrongMulti"] += sum(
                        len(w) > 1 and w in h and w not in match for w in cands
                    )
                    s["repeat"] += sum(w in h for w in match)
                    if novel:
                        s["cold"] += 1
                        s["novelHit"] += bool(match)
                        s["novelExact"] += seq[i] in cands
                        s["novelMulti"] += len(seq[i]) >= 2 and seq[i] in cands
    assert pos == len(ids)
    if export:
        (base / f"{name}-{phase}.chosen").write_text(
            "\n".join(predictions) + "\n", encoding="utf8"
        )
    for k, v in stats.items():
        print(phase, name, k, dict(v), flush=True)


for corpus in ("home",) if "--style" in sys.argv else ("home", "chat"):
    evaluate(corpus)
