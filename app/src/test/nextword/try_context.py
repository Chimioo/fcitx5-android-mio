"""Interactive offline demo. The optional action column is experimental."""

import argparse
import os
import subprocess
import sys
from pathlib import Path


def action_data(base):
    with (base / "context.tsv").open(encoding="utf8") as f:
        nc, nw = map(int, next(f).split())
        for _ in range(nc):
            next(f)
        table = [("", "")] + [next(f).split()[:2] for _ in range(nw)]
    actions = {}
    triggers = set()
    for line in (base / "actions.txt").read_text().splitlines():
        obj, verb, _score = line.split()
        v, code = table[int(verb)]
        if obj == "0":
            triggers.add(v)
        else:
            actions.setdefault(table[int(obj)][0], []).append((v, code))
    return actions, triggers


def association(history, prefix, actions, triggers):
    history = history[-5:]
    if history[-1] not in triggers:
        return ""
    for i in range(len(history) - 2, -1, -1):
        if history[i] not in actions:
            continue
        if set(history[i + 1 : -1]).intersection(
            ["我", "你", "他", "她", "我们", "你们", "他们"]
        ):
            for word, py in actions[history[i]]:
                if py.startswith(prefix) and word not in history:
                    return word
        break
    return ""


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--base", type=Path, default=Path("build/nextword-lab"))
    parser.add_argument("--actions", action="store_true")
    parser.add_argument(
        "examples", nargs="*", help="前文各词用空格分隔，斜杠后输入拼音"
    )
    args = parser.parse_args()
    if args.actions:
        links = action_data(args.base)
    env = os.environ.copy()
    env["PATH"] = "C:/msys64/ucrt64/bin;" + env["PATH"]
    cmd = [
        str(args.base / "context.exe"),
        str(args.base),
        "app/src/main/assets/usr/share/libime/zh_CN.lm",
        "probe",
    ]
    with subprocess.Popen(
        cmd, stdin=subprocess.PIPE, stdout=subprocess.PIPE, encoding="utf8", env=env
    ) as engine:
        print(engine.stdout.readline().strip())
        if not args.examples:
            print("按词加空格，斜杠后可加 1 到 3 个拼音字母。例如 这个 游戏 我 还 没/w")
        try:
            for line in args.examples or sys.stdin:
                text, _, keys = line.strip().partition("/")
                tokens = text.split()
                keys = keys.strip().lower()
                if (
                    not tokens
                    or any(not ("一" <= c <= "龥") for c in "".join(tokens))
                    or len(keys) > 3
                    or any(c not in "abcdefghijklmnopqrstuvwxyz" for c in keys)
                ):
                    print("只接受已分词的汉字和最多三个拼音字母")
                    continue
                print(" ".join(tokens), keys, sep="\t", file=engine.stdin, flush=True)
                result = engine.stdout.readline().strip()
                if not result:
                    raise RuntimeError("engine closed")
                print(result, end="")
                if args.actions:
                    extra = association(tokens, keys, *links)
                    if extra:
                        print("   实验关联词", extra, end="")
                print()
        finally:
            engine.stdin.close()
        if engine.wait():
            raise RuntimeError("engine failed")


if __name__ == "__main__":
    main()
