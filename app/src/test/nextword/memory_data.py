"""Offline fit-only sparse links. Controlled probes are built separately from held-out clauses."""

import itertools
import math
import sys
from collections import Counter, defaultdict
from pathlib import Path

from replay import rows

base = Path(sys.argv[1])
with (base / "context.tsv").open(encoding="utf8") as f:
    nc, nw = map(int, next(f).split())
    for _ in range(nc):
        next(f)
    vocab = [""] + [next(f).split()[0] for _ in range(nw)]
ids = {w: i for i, w in enumerate(vocab)}
tags = {
    int(i): t
    for i, _, t in map(
        str.split, (base / "tags.txt").read_text(encoding="utf8").splitlines()
    )
}
pronouns = {"我", "你", "他", "她", "我们", "你们", "他们", "她们", "大家", "自己"}
modal = {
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
    "想要",
    "打算",
    "应该",
    "必须",
    "不用",
    "能不能",
    "该",
    "还要",
    "还得",
    "还想",
    "一定要",
    "赶紧",
    "还没有",
}
stop = {
    "但是",
    "但",
    "可是",
    "不过",
    "然而",
    "另外",
    "而且",
    "所以",
    "然后",
    "结果",
    "如果",
    "因为",
    "其实",
    "至于",
    "而是",
    "还是",
    "反正",
    "总之",
}
part = {"的", "地", "得", "过", "了", "吗", "呢", "啊", "吧", "嘛"}
verb_exclusions = (
    modal
    | stop
    | part
    | {
        "是",
        "有",
        "让",
        "来",
        "去",
        "都",
        "在",
        "不",
        "是不是",
        "好像",
        "觉得",
        "知道",
        "开始",
        "才",
        "就",
        "和",
        "说",
        "还",
        "好",
        "给",
        "到",
    }
)


def flag(i, w):
    if w in {"以前", "以后", "之后", "之前", "时候", "时", "期间", "以后再"}:
        return 6
    if w in stop:
        return 1
    if w in pronouns:
        return 2
    if w in modal:
        return 3
    if tags.get(i) == "n":
        return 4
    if tags.get(i) in ("v", "vg", "vn") and w not in verb_exclusions:
        return 5
    return 0


def corpus(phase):
    for name in ("home", "chat"):
        for _, split, seq in rows(base / f"{name}.tsv"):
            if split == phase:
                yield [ids.get(w, -1) for w, _ in seq]


def build():
    roles = [flag(i, w) for i, w in enumerate(vocab)]
    # Conditional skip trigrams grouped by number of intervening words.
    gaps = defaultdict(Counter)
    freq = Counter()
    distant = defaultdict(Counter)
    objects = defaultdict(Counter)
    for seq in corpus("fit"):
        freq.update(seq)
        for i, y in enumerate(seq):
            if i and roles[y] == 4 and roles[seq[i - 1]] == 5:
                objects[y][seq[i - 1]] += 1
            seen = set()
            for j in range(i - 2, max(-1, i - 13), -1):
                a = seq[j]
                if roles[a] == 1:
                    break
                if a in seen:
                    continue
                seen.add(a)
                distance = i - j
                if distance >= 3:
                    distant[a][y] += 1
                if distance <= 8:
                    gaps[a, seq[i - 1], min(distance, 4)][y] += 1
    links = defaultdict(dict)
    for line in (base / "links.txt").read_text().splitlines():
        a, v, s = line.split()
        a, v = int(a), int(v)
        if roles[a] != 4 or roles[v] != 5:
            continue
        links[a][v] = float(s)
    total = freq.total()
    with (base / "memory.tsv").open("w", encoding="ascii") as f:
        print(len(roles), *roles, file=f)

        def emit(a, b, d, pairs):
            if pairs:
                print(
                    a,
                    b,
                    d,
                    len(pairs),
                    *(val for y, s in pairs for val in (y, round(s, 4))),
                    file=f,
                )

        for (a, b, d), counts in gaps.items():
            n = counts.total()
            if n < 2:
                continue
            pairs = [(y, c / (n + 6)) for y, c in counts.most_common(6) if c >= 2]
            emit(a, b, d, pairs)
        for a, counts in distant.items():
            n = counts.total()
            pairs = []
            for y, c in counts.items():
                if c < 3 or a == y:
                    continue
                expected = n * freq[y] / total
                value = math.log((c + 1) / (expected + 1)) * c / (c + 3)
                if value > 0.32:
                    pairs.append((y, value))
            emit(a, 0, 0, sorted(pairs, key=lambda p: -p[1])[:16])
        for a in sorted(links.keys() | objects.keys()):
            pairs = []
            for v in sorted(links[a].keys() | objects[a].keys()):
                c = objects[a][v]
                strength = links[a].get(v, 0)
                if strength < 0.22 and c < 2:
                    continue
                if c == 0 and freq[v] < 3:
                    continue
                # Mere adjacency can be accidental, especially for common verbs.
                # Without independent LM support, shrink toward no association.
                s = strength + 0.24 * math.log(min(freq[v], 500)) + 0.24 * math.log1p(c)
                if strength < 0.22:
                    s *= c / (c + 3)
                if s >= 1.15:
                    pairs.append((v, s))
            emit(a, 0, 1, sorted(pairs, key=lambda p: -p[1])[:8])


def controlled(phase):
    # Every distinct adjacent V,N with both tokens in the fit vocabulary.
    # No requirement that there be a stored link for this object or action.
    seen = set()
    known = {(v, n) for seq in corpus("fit") for v, n in itertools.pairwise(seq)}
    with (base / f"topics-{phase}.txt").open("w", encoding="utf8") as f:
        for seq in corpus(phase):
            for v, n in itertools.pairwise(seq):
                if min(v, n) <= 0 or (v, n) in seen:
                    continue
                if flag(v, vocab[v]) != 5 or flag(n, vocab[n]) != 4:
                    continue
                seen.add((v, n))
                print(vocab[n], vocab[v], int((v, n) not in known), file=f)


if __name__ == "__main__":
    if len(sys.argv) > 2:
        controlled(sys.argv[2])
    else:
        build()
