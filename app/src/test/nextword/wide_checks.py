"""Run from the project root after the wide replay."""

import subprocess
import sys
import unittest
from pathlib import Path

import numpy as np

base = Path("build/nextword-lab")


class WideChecks(unittest.TestCase):
    def test_probe(self):
        cmd = [
            sys.executable,
            "-X",
            "utf8",
            str(Path(__file__).with_name("try_memory.py")),
            "--wide",
        ]
        a, b, c, d, e = subprocess.check_output(
            cmd
            + [
                "这个游戏我还没",
                "这件衣服我还没",
                "今天的作业我还没",
                "这个游戏我昨天晚上回家以后一直都还没",
                "这个游戏我还没",
            ],
            encoding="utf8",
        ).splitlines()
        self.assertEqual(a, e)
        for line, word in zip([a, b, c, d], ["玩", "洗", "写", "玩"], strict=True):
            self.assertIn(word, line.split(" | ")[3].split()[1:])

    def test_android(self):
        path = base / "android-wide-dev.txt"
        if not path.exists():
            self.skipTest("no Android replay")
        self.assertEqual((base / "wide-dev.txt").read_bytes(), path.read_bytes())

    def test_models(self):
        trained = np.fromfile(base / "wide-rank.bin", dtype="<f4").reshape(3, 2769)
        self.assertTrue(np.isfinite(trained).all())
        self.assertFalse(np.array_equal(trained[0], trained[1]))
        control = np.fromfile(base / "wide-local.bin", dtype="<f4")
        self.assertFalse(control[:1920].reshape(48, 40)[:, 24:].any())

    def test_index(self):
        with (base / "wide.bin").open("rb") as f:

            def read(dtype):
                return np.fromfile(f, dtype, count=int(np.fromfile(f, "<u4", 1)[0]))

            freq = read("<u4")
            self.assertEqual(len(freq), 26241)
            for _ in range(6):
                rows = read([("keys", "<u8"), ("total", "<u4"), ("addr", "<u4")])
                values = read([("id", "<u4"), ("count", "<u4")])
                self.assertTrue((rows["keys"][1:] > rows["keys"][:-1]).all())
                self.assertTrue(
                    ((rows["addr"] % 2**25) + (rows["addr"] >> 25) <= len(values)).all()
                )
                self.assertTrue((values["id"] < len(freq)).all())
                self.assertTrue((values["count"] > 0).all())
            self.assertEqual(f.read(1), b"")


if __name__ == "__main__":
    unittest.main()
