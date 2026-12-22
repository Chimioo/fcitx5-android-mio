"""Score native predictions against unseen, whole-token continuations."""
import csv
import sys
from collections import Counter
from itertools import groupby


def evaluate(path):
    stats = Counter()
    times = []
    with open(path, encoding="utf8") as data:
        for _, rows in groupby(csv.reader(data, delimiter="\t", quoting=csv.QUOTE_NONE),
                               lambda row: row[:2]):
            clause = list(rows)
            resume = {"before": 0, "after": 0}
            stats["clauses"] += 1
            for i, row in enumerate(clause):
                if len(row) != 16:
                    raise ValueError(f"Malformed prediction row: {row}")
                # If fewer than three words existed, one can be appended.
                old = [w for w in row[4:7] if w]
                new = [w for w in row[9:12] if w]
                if new[:len(old)] != old or (row[14] and row[14] not in row[9:14]):
                    raise ValueError(f"Changed top three or missing offer: {row}")
                stats["queries"] += 1
                stats["letters"] += len(row[3].replace("'", ""))
                times.append(int(row[15]))
                future = clause[i + 1:]
                stats["eligible"] += len(future) >= 2
                suffix, keys, valid = "", 0, {}
                for n, following in enumerate(future, 1):
                    suffix += following[2]
                    keys += len(following[3].replace("'", ""))
                    if n >= 2:
                        valid[suffix] = (n, keys)
                if row[14]:
                    stats["offers"] += 1
                    stats["correct"] += row[14] in valid
                    stats["at_end"] += not future
                    stats["whole"] += row[14] in valid and row[14] == suffix
                for label, words in (("before", row[4:9]), ("after", row[9:14])):
                    best = max((valid[w] for w in words if w in valid), default=(0, 0))
                    stats[label + "_phrase"] += best[0] > 0
                    stats[label + "_whole"] += best[0] > 0 and best[0] == len(future)
                    stats[label + "_next"] += bool(future and future[0][2] in words)
                    # Require another manual word after accepting a suggestion.
                    if best[0] and i >= resume[label]:
                        stats[label + "_taps"] += 1
                        stats[label + "_saved"] += best[1] - 1
                        resume[label] = i + best[0] + 1
    print(path, dict(sorted(stats.items())))
    for name in ("before", "after"):
        print(name, "phrase / eligible", f"{stats[name + '_phrase']/max(1, stats['eligible']):.4%}",
              "whole / eligible", f"{stats[name + '_whole']/max(1, stats['eligible']):.4%}")
    print("changed / queries", f"{stats['offers']/stats['queries']:.3%}",
          "correct / changed", f"{stats['correct']/max(1, stats['offers']):.3%}",
          "incremental letters less taps", stats["after_saved"] - stats["before_saved"],
          "median and P95 ns", *[sorted(times)[len(times)*p//100] for p in (50, 95)])


if __name__ == "__main__":
    for filename in sys.argv[1:]:
        evaluate(filename)
