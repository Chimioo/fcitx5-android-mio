"""Measure native references and short-context models on the same word boundaries."""

import sys
from collections import Counter, defaultdict
from functools import lru_cache
from pathlib import Path

from replay import rows


class Backoff:
    def __init__(self):
        self.events = defaultdict(Counter)
        self.seen = set()

    def add(self, words):
        self.seen.add("".join(words))
        for i in range(1, len(words) + 1):
            for d in range(1, min(i, 3) + 1):
                self.events[words[i - d : i]][words[i] if i < len(words) else ""] += 1

    def freeze(self):
        self.main = {}
        for h, c in self.events.items():
            self.main[h] = (c.total(), len(c), c.most_common(8))
        self.events.clear()
        self.small = {}
        self.medium = {}
        for h, (n, d, bucket) in sorted(self.main.items(), key=lambda e: -e[1][0]):
            kept = [(w, c) for w, c in bucket if c >= 2][:5]

            if kept:
                self.medium[h] = (n, d, kept)
            if len(self.medium) >= 12288:
                break
        self.small = dict(list(self.medium.items())[:4096])


def blend(layers):
    prob = {}
    for level in layers:
        if not level:
            continue
        n, distinct, counts = level
        prior = 4 + distinct * 1.5
        for w in prob:
            prob[w] *= prior / (n + prior)
        for w, c in counts:
            if c >= 2 or w in prob:
                prob[w] = prob.get(w, 0) + c / (n + prior)
    return prob


def rank(prob, static, weight=0.045, minimum=0):
    mix = prob.copy()
    end = mix.pop("", 0)
    for w, p in zip(static, (weight, weight * 0.55, weight * 0.35)):
        mix[w] = mix.get(w, 0) + p
    floor = minimum * (1 + end)
    return [w for w in sorted(mix, key=mix.get, reverse=True)[:3] if mix[w] >= floor]


def guarded(prob, static, recent, limit, adapt=False):
    mix = prob.copy()
    end = mix.pop("", 0)
    for w, p in zip(static, (0.045, 0.025, 0.016)):
        mix[w] = mix.get(w, 0) + p
    for w in mix:
        if w in recent:
            # Context evidence can still allow "哈哈" and other intended repeats.
            threshold = (0.045 if recent[-1] == w else 0.08) if adapt else 0.15
            if adapt == "selective" and len(w) > 1:
                threshold = 0.15
            mix[w] *= 0.18 if prob.get(w, 0) < threshold else 0.85
    floor = limit * (1 + end * 2)
    return [w for w in sorted(mix, key=mix.get, reverse=True) if mix[w] >= floor][:3]


def evaluate(base, name, split):
    models = defaultdict(Backoff)
    bg = Backoff()
    for u, part, tokens in rows(base / "chat.tsv"):
        if part == "fit":
            bg.add(tuple(w for w, p in tokens))
    bg.freeze()
    for u, part, tokens in rows(base / (name + ".tsv")):
        if part == "fit":
            models[u].add(tuple(w for w, p in tokens))
    for m in models.values():
        m.freeze()
    # Equal-size controls in addition to the full profiles. Compare with all four other speakers.
    balanced = defaultdict(Backoff)
    if name == "home":
        used = Counter()
        for u, part, tokens in rows(base / (name + ".tsv")):
            if part == "fit" and used[u] < 1500:
                balanced[u].add(tuple(w for w, p in tokens))
                used[u] += 1
        print("budget", used)
        for m in balanced.values():
            m.freeze()
    stats = defaultdict(Counter)
    speakers = defaultdict(Counter)

    @lru_cache(maxsize=50000)
    def predict(u, h, static):
        recent = h
        h = h[-3:]
        public, personal = [], []
        reduced = []
        medium = []
        other = []
        ids = list(models)
        swapped = ids[(ids.index(u) + 1) % len(ids)]
        for i in range(1, len(h) + 1):
            public.append(bg.main.get(h[-i:]))
            personal.append(models[u].main.get(h[-i:]))
            if name == "home":
                reduced.append(bg.small.get(h[-i:]))
                medium.append(bg.medium.get(h[-i:]))
                other.append(bg.small.get(h[-i:]))
            reduced.append(models[u].small.get(h[-i:]))
            medium.append(
                (models[u].small if name == "home" else models[u].medium).get(h[-i:])
            )
            other.append(models[swapped].small.get(h[-i:]))
        levels = (
            [v for pair in zip(public, personal) for v in pair]
            if name == "home"
            else personal
        )
        both = blend(levels)
        small = blend(reduced)
        return {
            "chat": rank(blend(public), static),
            "personal": rank(blend(personal), static),
            "guard": guarded(both, static, recent, 0.024),
            "repeat": guarded(small, static, recent, 0.024, True),
            "selective": guarded(small, static, recent, 0.024, "selective"),
            "control": guarded(blend(other), static, recent, 0.024, "selective"),
            "general": guarded(
                blend([bg.small.get(h[-i:]) for i in range(1, len(h) + 1)]),
                static,
                recent,
                0.024,
                "selective",
            ),
            "medium": guarded(blend(medium), static, recent, 0.024, True),
            "publicOnly": guarded(blend(public), static, recent, 0.024, True),
            "compact": guarded(small, static, recent, 0.024),
            "quiet": guarded(small, static, recent, 0.035),
            "swap": guarded(blend(other), static, recent, 0.024),
            "solo": guarded(blend(personal), static, recent, 0.024),
            "blend": rank(both, static),
            "cut": rank(both, static, 0.045, 0.025),
            "strict": rank(both, static, 0.045, 0.045),
            "only": rank(both, static, 0, 0.025),
        }

    @lru_cache(maxsize=50000)
    def equal_profile(user, recent, static):
        levels = []
        for i in range(1, min(3, len(recent)) + 1):
            levels.extend(
                [bg.small.get(recent[-i:]), balanced[user].small.get(recent[-i:])]
            )
        return guarded(blend(levels), static, recent, 0.024, "selective")

    with (base / (name + ".ref")).open(encoding="utf8") as f:
        for u, part, tokens in rows(base / (name + ".tsv")):
            if part == "fit":
                continue
            words = tuple(w for w, p in tokens)
            novel = (
                "".join(words) not in models[u].seen and "".join(words) not in bg.seen
            )
            for i in range(1, len(words) + 1):
                a, b = next(f).rstrip("\n").split("\t")
                if part != split:
                    continue
                actual = "".join(words[i:])
                static = tuple(a.split())
                preds = predict(u, words[max(0, i - 5) : i], static)
                budget = min(len(b.split()), len(preds["selective"]))
                if actual and balanced:
                    for alt in balanced:
                        offered = equal_profile(alt, words[max(0, i - 5) : i], static)
                        speakers[u]["own" if alt == u else "others"] += any(
                            actual.startswith(w) for w in offered
                        )
                comparators = [
                    ("native", b.split()),
                    ("base", static),
                    ("nativeEqual", b.split()[:budget]),
                    ("proposedEqual", preds["selective"][:budget]),
                ]
                for key, cands in [*comparators, *preds.items()]:
                    s = stats[key]
                    s["all"] += 1
                    if not actual:
                        s["end_show"] += bool(cands)
                        continue
                    s["n"] += 1
                    s["shown"] += bool(cands)
                    s["slots"] += len(cands)
                    lengths = [
                        len(w) if actual.startswith(w) else 0 for w in cands
                    ] or [0]
                    if key in ("native", "selective", "control"):
                        speakers[u]["n"] += key == "native"
                        speakers[u][key] += bool(max(lengths))
                    s["top"] += bool(lengths[0])
                    s["hit"] += bool(max(lengths))
                    s["char"] += max(lengths)
                    s["multi"] += max(lengths) >= 2
                    s["novel"] += novel
                    s["newHit"] += novel and bool(max(lengths))
                    s["goodMulti"] += sum(
                        len(w) > 1
                        and w in words[max(0, i - 5) : i]
                        and actual.startswith(w)
                        for w in cands
                    )
                    s["goodRepeat"] += sum(
                        w in words[max(0, i - 5) : i] and actual.startswith(w)
                        for w in cands
                    )
                    s["wrongMulti"] += sum(
                        len(w) > 1
                        and w in words[max(0, i - 5) : i]
                        and not actual.startswith(w)
                        for w in cands
                    )
                    s["echo"] += sum(
                        w in words[max(0, i - 5) : i] and not actual.startswith(w)
                        for w in cands
                    )
        assert not f.read()
    print(name, split)
    print("matched", dict(speakers))
    for k, v in stats.items():
        print(k, dict(v))


if __name__ == "__main__":
    for name in ["home", "chat"]:
        evaluate(Path(sys.argv[1]), name, sys.argv[2])
