"""Use the existing segmenter's POS dictionary to select lexical pairs offline."""

import sys
from pathlib import Path

import jieba

base = Path(sys.argv[1])
tags = {}
for line in (
    Path(jieba.__file__).with_name("dict.txt").read_text(encoding="utf8").splitlines()
):
    w, _, tag = line.split()
    tags[w] = tag
with (
    (base / "context.tsv").open(encoding="utf8") as f,
    (base / "tags.txt").open("w", encoding="utf8") as out,
):
    nc, nw = map(int, next(f).split())
    for _ in range(nc):
        next(f)
    for i in range(1, nw + 1):
        w = next(f).split()[0]
        tag = tags.get(w)
        if tag in ("n", "v", "vn", "vg"):
            print(i, w, tag, file=out)
