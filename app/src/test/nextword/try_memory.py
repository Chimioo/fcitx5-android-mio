"""Interactive zero-key comparison. Press Enter with a blank line to leave."""

import argparse
import logging
import os
import subprocess
import sys
from pathlib import Path

import jieba

base = Path("build/nextword-lab")


def segment(line, vocab, verbs):
    if " " in line:
        return line.split()
    # Offline convenience only. Do not change committed IME word boundaries.
    words = []
    for word in jieba.lcut(line, HMM=False):
        if word.endswith("没") and all(c in "都也还没又并" for c in word):
            words.extend(word)
            continue
        if word.startswith("没") and word[1:] in verbs:
            words.extend(("没", word[1:]))
            continue
        while word:
            k = len(word)
            while k > 1 and word[:k] not in vocab:
                k -= 1
            words.append(word[:k])
            word = word[k:]
    return words


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument(
        "--wide", action="store_true", help="使用扩大语料后的排序与对象联想"
    )
    parser.add_argument("queries", nargs="*")
    args = parser.parse_args()
    jieba.setLogLevel(logging.WARNING)
    with (base / "context.tsv").open(encoding="utf8") as f:
        nc, nw = map(int, next(f).split())
        for _ in range(nc):
            next(f)
        entries = [next(f).split()[0] for _ in range(nw)]
        vocab = set(entries)
    with (base / "memory.tsv").open(encoding="ascii") as f:
        roles = next(f).split()[2:]
        verbs = {w for w, r in zip(entries, roles, strict=True) if r == "5"}
    env = os.environ.copy()
    env["PATH"] = "C:/msys64/ucrt64/bin;" + env["PATH"]
    cmd = [
        str(base / ("wide.exe" if args.wide else "memory.exe")),
        str(base),
        "app/src/main/assets/usr/share/libime/zh_CN.lm",
        "probe",
    ]
    if not args.queries:
        print("输入一句汉字，或用空格指定分词。每行独立，空行退出。")
    with subprocess.Popen(
        cmd, stdin=subprocess.PIPE, stdout=subprocess.PIPE, env=env, encoding="utf8"
    ) as engine:
        try:
            for query in args.queries or sys.stdin:
                line = query.strip()
                if not line:
                    break
                if any(c != " " and not "一" <= c <= "龥" for c in line):
                    print("试用程序仅支持汉字和空格")
                    continue
                print(*segment(line, vocab, verbs), file=engine.stdin, flush=True)
                reply = engine.stdout.readline()
                if not reply:
                    raise RuntimeError("memory probe closed")
                print(reply.rstrip().replace("\t", " "), flush=True)
        finally:
            engine.stdin.close()
        if engine.wait():
            raise RuntimeError("probe failed")


if __name__ == "__main__":
    main()
