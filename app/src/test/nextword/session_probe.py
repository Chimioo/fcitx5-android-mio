"""Two-letter multi-character completions. Input is public session_trace.cpp output."""

import argparse
from collections import Counter, defaultdict, deque
from contextlib import ExitStack
from itertools import groupby


def aligned_rows(files, path, filtered):
    def read(name):
        trace = files.enter_context(open(name, encoding="utf-8"))
        return (line.rstrip().split("\t") for line in trace)

    if not filtered:
        yield from read(path)
        return
    for raw, shown in zip(read(path), read(filtered), strict=True):
        if raw[:5] != shown[:5]:
            raise ValueError("Trace mismatch")
        # When Living abstains, compare two ways to fill ONE hypothetical slot.
        yield raw[:5] if len(shown) > 5 else raw[:6]


def replay(path, phase, window, lag=0, frequent=False, ceiling=1.0, min_hits=1,
           guard=False, max_share=1.0, filtered=None):
    # Each deque holds completed clauses of one speaker, never the current one.
    history = defaultdict(lambda: deque(maxlen=window + lag))
    counts = defaultdict(Counter)
    prefixes = defaultdict(Counter)
    totals = Counter()
    stats = Counter()
    users = Counter()
    with ExitStack() as files:
        rows = aligned_rows(files, path, filtered)
        for _, group in groupby(rows, key=lambda row: row[0]):
            clause = list(group)
            _, user, split, *_ = clause[0]
            if phase == "dev" and split == "test":
                break
            if phase == split:
                cache = defaultdict(Counter)
                for past in list(history[user])[lag:]:
                    for prefix, word in past:
                        cache[prefix][word] += 1
                for _, _, _, y, py, *pairs in clause[1:]:
                    if len(py) < 2:
                        continue
                    prefix = py[:2]
                    base = {w: float(p) for w, p in (s.split(":") for s in pairs)}
                    stats["queries"] += 1
                    if not filtered:
                        stats["slots"] += len(base)
                        stats["base"] += y in base
                    if guard and (len(base) < 3 or next(reversed(base)) in cache[prefix]):
                        continue
                    if prefixes[user][prefix] > max_share * totals[user]:
                        continue
                    if not base or list(base.values())[-1] > ceiling:
                        continue
                    pool = counts[user, prefix] if frequent else cache[prefix]
                    # Counter ties follow insertion order (most recent clause first).
                    guess = next((w for w, n in pool.most_common()
                                  if n >= min_hits and (filtered or w not in base)), None)
                    if guess is None:
                        continue
                    if filtered:
                        stats["slots"] += 1
                        stats["base"] += y in base
                    removed = next(reversed(base))
                    delta = int(guess == y) - int(removed == y)
                    stats["changed"] += guess != removed
                    stats["won"] += delta > 0
                    stats["lost"] += delta < 0
                    stats["net"] += delta
                    stats["keys"] += delta * max(0, len(py) - 3)
                    users[user] += delta
            # One vote per distinct word per completed clause, including openers.
            items = dict.fromkeys((py[:2], w) for _, _, _, w, py, *_ in clause
                                  if len(py) >= 4 and len(w) >= 2)
            history[user].appendleft(items)
            for _, _, _, _, py, *_ in clause:
                if len(py) >= 2:
                    prefixes[user][py[:2]] += 1
                    totals[user] += 1
            for prefix, word in items:
                counts[user, prefix][word] += 1
    stats["new"] = stats["base"] + stats["net"]
    return dict(stats), dict(users)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("trace")
    parser.add_argument("phase", choices=["dev", "test"])
    parser.add_argument("--window", type=int, default=12)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--guard", action="store_true")
    mode.add_argument("--abstentions", metavar="FILTERED_TRACE")
    parser.add_argument("--max-share", type=float, default=1.0)
    parser.add_argument("--ceiling", type=float, default=1.0)
    parser.add_argument("--min-hits", type=int, default=1)
    args = parser.parse_args()
    for label, options in [("recent", {}), ("lag32", {"lag": 32}),
                           ("frequency", {"frequent": True})]:
        print(label, *replay(args.trace, args.phase, args.window, **options,
                             ceiling=args.ceiling, min_hits=args.min_hits,
                             guard=args.guard, max_share=args.max_share,
                             filtered=args.abstentions))
