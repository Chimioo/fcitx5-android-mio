"""Behavioral tests for the compiled zero-key predictor and its replay files."""

import os
import subprocess
import unittest
from pathlib import Path

base = Path("build/nextword-lab")


def ask(*lines):
    env = os.environ.copy()
    env["PATH"] = "C:/msys64/ucrt64/bin;" + env["PATH"]
    output = subprocess.check_output(
        [
            str(base / "memory.exe"),
            str(base),
            "app/src/main/assets/usr/share/libime/zh_CN.lm",
            "probe",
        ],
        input="\n".join(lines) + "\n",
        env=env,
        encoding="utf8",
    )
    replies = []
    for line in output.splitlines():
        _, old, learned, new, topic = line.split(" | ")
        assert len(learned.split()) == len(new.split()) == len(old.split())
        replies.append((old.split()[1:], new.split()[1:], topic.split()[1]))
    assert len(replies) == len(lines)
    return replies


class MemoryChecks(unittest.TestCase):
    def test_same_suffix(self):
        game, work, shirt, software = ask(
            "这个 游戏 我 还 没",
            "今天 的 作业 我 还 没",
            "这 件 衣服 我 还 没",
            "这个 软件 我 还 没",
        )
        self.assertEqual(game[0], work[0])
        self.assertEqual(game[1][0], "玩")
        self.assertEqual(work[1][0], "写")
        self.assertIn("洗", shirt[1])
        self.assertEqual(software[1][0], "下载")

    def test_nested_time_and_consumption(self):
        game, shirt, done = ask(
            "游戏 我 昨天 晚上 回家 以后 一直 都 还 没",
            "衣服 我 还 没 洗 以后 我 还 没",
            "游戏 我 还 没 玩",
        )
        self.assertEqual(game[2], "游戏")
        self.assertEqual(game[1][0], "玩")
        self.assertEqual(shirt[2], "-")
        self.assertEqual(done[2], "-")

    def test_timeout_boundary_and_reset(self):
        short = "我 还 没"
        before, active, after, stale, expired, new = ask(
            short,
            "衣服 我 还 没",
            short,
            "衣服 我 还 没 但是 我 还 没",
            "衣服 我 " + "一直 " * 9 + "还 没",
            "衣服 我 还 没 游戏 我 还 没",
        )
        self.assertEqual(before, after)
        self.assertEqual(active[2], "衣服")
        self.assertEqual(stale[2], "-")
        self.assertEqual(expired[2], "-")
        self.assertEqual(new[2], "游戏")
        self.assertEqual(new[1][0], "玩")

    def test_weak_cue(self):
        old, new, _ = ask("额 我 能")[0]
        self.assertEqual(old, new)

    def test_android_replay(self):
        if not (base / "android-memory-dev.txt").exists():
            self.skipTest("Android replay not available")
        self.assertTrue(
            (base / "memory-dev.txt").read_bytes()
            == (base / "android-memory-dev.txt").read_bytes()
        )

    def test_frozen_parameters(self):
        self.assertEqual((base / "memory.bin").stat().st_size, 48)
        self.assertLess((base / "memory.tsv").stat().st_size, 1024 * 1024)


if __name__ == "__main__":
    unittest.main()
