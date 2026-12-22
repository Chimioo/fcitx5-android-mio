"""Build a two-speaker scene proxy, with one anonymous peer slot per partner."""
import json
import re
import sys
from collections import Counter, defaultdict
from pypinyin import lazy_pinyin


def main(path, output):
    with open(path, encoding="utf8") as f:
        data = json.load(f)
    main_cast = {"和平", "圆圆", "傅老", "志国", "志新"}
    rows = defaultdict(list)
    frequencies = defaultdict(Counter)
    for episode in data["episodes"]:
        for scene in episode["scenes"]:
            speakers = {u["speakers"] for u in scene["utterances"]}
            if len(speakers) != 2 or not all(re.fullmatch("[一-龥]{2,5}", p) for p in speakers):
                continue
            for u in scene["utterances"]:
                person = u["speakers"]
                if person not in main_cast:
                    continue
                peer, = speakers - {person}
                frequencies[person][peer] += 1
                clause = []
                for word in u["tokens"] + [""]:
                    if re.fullmatch("[一-龥]+", word):
                        clause.append(word + ":" + "'".join(lazy_pinyin(word)))
                    elif clause:
                        rows[person].append((peer, clause))
                        clause = []
    with open(output, "w", encoding="utf8") as f:
        for speaker, clauses in rows.items():
            slots = {name: i for i, (name, _) in enumerate(frequencies[speaker].most_common(6), 1)}
            for peer, tokens in clauses:
                if peer in slots:
                    print(f"{speaker}@{slots[peer]}", "test", *tokens, sep="\t", file=f)


if __name__ == "__main__":
    main(*sys.argv[1:])
