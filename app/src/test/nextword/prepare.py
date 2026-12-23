"""Prepare public CRECIL and LCCC dialogue for offline prefix tests only."""

import gzip
import json
import re
import sys
from functools import lru_cache
from pathlib import Path

import jieba
from pypinyin import lazy_pinyin

base = Path(sys.argv[1])
han = re.compile(r"[一-龥]+")


@lru_cache(None)
def code(word):
    return "'".join(lazy_pinyin(word))


def write(out, user, part, words):
    clean = []
    for w in [*words, "！"]:
        if not w:
            continue
        if han.fullmatch(w):
            clean.append(w)
        else:
            if 1 <= len(clean) <= 40:
                print(
                    user, part, *[w + ":" + code(w) for w in clean], sep="\t", file=out
                )
            clean = []


with (base / "home.tsv").open("w", encoding="utf8") as out:
    for ep in json.loads((base / "home.json").read_text(encoding="utf8"))["episodes"]:
        number = int(ep["episode_id"][2:])
        for scene in ep["scenes"]:
            for u in scene["utterances"]:
                if u["speakers"] in ("和平", "傅老", "志国", "圆圆", "志新"):
                    write(
                        out,
                        u["speakers"],
                        "fit" if number <= 65 else "dev" if number <= 85 else "test",
                        u["tokens"],
                    )
with (base / "chat.tsv").open("w", encoding="utf8") as out:
    for name in ("valid", "test"):
        with gzip.open(base / (name + ".gz"), "rt", encoding="utf8") as lines:
            for i, line in enumerate(lines):
                part = "test" if name == "test" else ("fit" if i < 15000 else "dev")
                for sentence in json.loads(line):
                    for clause in han.findall(sentence.replace(" ", "")):
                        write(out, "pool", part, jieba.lcut(clause, HMM=False))
