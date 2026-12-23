"""Offline phrase replay. Keeps the fit partition frozen. All metrics are counts."""

import sys
from collections import Counter, defaultdict
from pathlib import Path


def rows(path):
    with path.open(encoding="utf8") as src:
        for line in src:
            user, part, *tokens = line.rstrip().split("\t")
            yield (
                user,
                part,
                tuple(
                    (t.split(":")[0], t.split(":")[1].replace("'", "")) for t in tokens
                ),
            )


def cuts(tokens):
    text = ""
    for i, (word, py) in enumerate(tokens):
        text = (text + word)[-8:]
        contexts = [word]
        if i:
            contexts.append(tokens[i - 1][0] + word)
        if len(text) > len(contexts[-1]):
            contexts.append(text)
        yield contexts, tokens[i + 1 :]


class Index:
    def __init__(self):
        self.seen = set()
        self.counts = defaultdict(Counter)
        self.total = Counter()

    def learn(self, tokens):
        self.seen.add("".join(w for w, _ in tokens))
        # One count per phrase and anchor per clause.
        added, denominators = set(), set()
        for contexts, future in cuts(tokens):
            text = py = ""
            for word, raw in future[:4]:
                text += word
                py += raw
                if len(text) > 6:
                    break
                if len(text) >= 2:
                    for h in contexts + [""]:
                        added.add((h, text, py))
            keys = "".join(p for w, p in future[:5])
            for h in contexts + [""]:
                for k in (0, 2, 3, 4, 5):
                    if len(keys) >= k:
                        denominators.add((h, keys[:k]))
        for h, w, p in sorted(added):
            self.counts[h][w, p] += 1
        self.total.update(denominators)

    def finalize(self):
        self.pool = defaultdict(list)
        for h, bucket in self.counts.items():
            for (w, p), n in bucket.items():
                if n < 2:
                    continue
                for k in (0, 2, 3, 4, 5):
                    if len(p) >= k + 2 and (h or k >= 3):
                        self.pool[h, p[:k]].append((w, p, n))
        self.counts.clear()
        # Only these two winners can affect any argmax for a given prefix.
        for (h, p), values in self.pool.items():
            winners = [
                max(values, key=lambda row: (row[2], len(row[1]))),
                max(
                    values,
                    key=lambda row: row[2] * min(9, len(row[1]) - len(p) - 1) ** 0.4,
                ),
            ]
            self.pool[h, p] = list(dict.fromkeys(winners))


def score_candidates(index, contexts, raw):
    k = len(raw)
    for h in contexts + ([""] if k >= 3 else []):
        denom = index.total[h, raw]
        for word, py, n in index.pool.get((h, raw), ()):
            if not py.startswith(raw):
                continue
            # Relative support vs all other outcomes, including end of clause at zero keys.
            yield word, len(py) - k - 1, n, denom, len(h)


def choose(options):
    if not options:
        return {}
    out = {}
    anchored = [r for r in options if r[4]]
    global_only = [r for r in options if not r[4]]
    for name, group in [
        ("common", global_only),
        ("context", anchored),
        ("mix", options),
    ]:
        if not group:
            continue
        if name != "mix":
            out[name + "-freq"] = max(group, key=lambda r: (r[2], r[1]))
        # Smoothed support. Favor shortcuts with a meaningful payoff.
        winner = max(
            group,
            key=lambda r: (
                r[2] / (r[3] + 3) * (1 + min(r[4], 4) * 0.06) * min(9, r[1]) ** 0.4
            ),
        )
        out[name] = winner
    return out


def report(path, split, remove_seen=False):
    models = defaultdict(Index)
    for u, part, toks in rows(path):
        if part == "fit":
            models[u].learn(toks)
    for index in models.values():
        index.finalize()
    print(path.name, split, "novel" if remove_seen else "all", flush=True)
    stats = defaultdict(Counter)
    attempts = Counter()
    first = defaultdict(Counter)
    for u, part, toks in rows(path):
        if part != split:
            continue
        model = models[u]
        if remove_seen and "".join(w for w, _ in toks) in model.seen:
            continue
        for contexts, future in cuts(toks):
            actual = "".join(w for w, _ in future)
            code = "".join(p for w, p in future)
            emitted = set()
            for k in (0, 2, 3, 4, 5):
                if len(code) < k:
                    continue
                attempts[k] += 1
                options = list(score_candidates(model, contexts, code[:k]))
                for name, (w, save, n, den, depth) in choose(options).items():
                    prob = n / (den + 3)
                    if k and name in ("context", "mix", "common"):
                        for gate in (0, 0.4, 0.6):
                            tag = (name, gate)
                            if prob < gate or tag in emitted:
                                continue
                            emitted.add(tag)
                            record = first[tag]
                            record["shown"] += 1
                            record["letters"] += k
                            if actual.startswith(w):
                                record["hits"] += 1
                                record["keys"] += save
                    for limit in [0] if name.endswith("freq") else [0, 0.2, 0.4, 0.6]:
                        if prob < limit:
                            continue
                        item = stats[k, name, limit]
                        item["shown"] += 1
                        if actual.startswith(w):
                            item["hit"] += 1
                            item["keys"] += save
                        if not actual:
                            item["end"] += 1
    for tag, item in first.items():
        print("progressive", tag, attempts[2], dict(item))
    print(
        "keys mode minScore opportunities shown hits wrong atEnd precision% savedIfAllUsed"
    )
    for (k, name, limit), c in sorted(stats.items()):
        print(
            k,
            name,
            limit,
            attempts[k],
            c["shown"],
            c["hit"],
            c["shown"] - c["hit"],
            c["end"],
            round(100 * c["hit"] / c["shown"], 1),
            c["keys"],
        )


if __name__ == "__main__":
    report(Path(sys.argv[1]), sys.argv[2], "--novel" in sys.argv)
