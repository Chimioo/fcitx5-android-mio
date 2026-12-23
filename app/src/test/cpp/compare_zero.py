"""Compare paired --zero or --split native replays. '+' marks dictionary suffixes."""
import sys
from collections import Counter, deque


def evaluate(path):
    counts, hits, times = Counter(), {}, []
    pairs = Counter()
    recent = deque(maxlen=12)
    with open(path, encoding="utf8") as stream:
        for line in stream:
            row = line.rstrip("\n").split("\t")
            speaker, clause, index = row[:3]
            if len(row) == 7:
                target = row[-1]
                stages = {"split": row[3:6]}
            elif len(row) == 15:
                target, us, prev = row[-3:]
                times.append(int(us))
                stages = {"pre": row[3:6], "final": row[6:9], "living": row[9:12]}
                if len(prev) >= 2:
                    recent.append((speaker, prev))
                key = speaker, prev, target
                group = "seen_pair" if pairs[key] else "new_pair"
                stages[group] = stages["final"]
                pairs[key] += 1
                if len(target) >= 2:
                    stages["multi"] = stages["final"]
            else:
                raise ValueError(line)
            for stage, words in stages.items():
                shown = [w.removeprefix("+") for w in words]
                counts[stage] += 1
                for k in (1, 3):
                    name = f"{stage}@{k}"
                    hits.setdefault(name, {})[speaker, clause, index, target] = target in shown[:k]
                if stage == "final":
                    counts["wrong_repeat"] += sum(
                        w != target and (speaker, w) in recent for w in shown
                    )
                    counts["model_only"] += target in words
    if times:
        times.sort()
        print(path, "p50/p95 us", times[len(times)//2], times[len(times)*95//100],
              "wrong_repeat", counts["wrong_repeat"], "model_only", counts["model_only"])
    return hits


def compare(before, after):
    old, new = evaluate(before), evaluate(after)
    if old.keys() != new.keys() or not old:
        raise ValueError("Mismatched or empty replays")
    for name, a in old.items():
        b = new[name]
        if a.keys() != b.keys():
            raise ValueError("Query mismatch")
        win = sum(b[q] and not a[q] for q in a)
        loss = sum(a[q] and not b[q] for q in a)
        print(name, len(a), sum(a.values()), sum(b.values()),
              f"{sum(a.values())/len(a):.2%} -> {sum(b.values())/len(b):.2%}",
              f"+{win} -{loss}")


if __name__ == "__main__":
    compare(*sys.argv[1:])
