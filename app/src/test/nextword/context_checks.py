"""Checks after building and replaying the offline prototype."""

import subprocess
import sys
import unittest
from pathlib import Path

import numpy as np
from context_eval import found, gate

base = Path("build/nextword-lab")


class ContextChecks(unittest.TestCase):
    def test_no_padding_match(self):
        c = np.array([[0, 0, 0], [1, 0, 0], [2, 1, 3]])
        self.assertEqual(found(c, np.array([0, 2, 1])).tolist(), [False, False, True])

    def test_weak_repeats_are_removed_without_losing_strong_repeats(self):
        h = np.array([[0, 0, 0, 1, 2]])
        ids = np.array([[1, 2, 3]])
        lengths = np.array([0, 1, 2, 1])
        for scores, expected in [
            ([-1.8, -1.8, -3.5], [1, 3, 0]),
            ([-1, -1, -5], [1, 2, 0]),
            ([-3, -3, -5], [0, 0, 0]),
        ]:
            out = gate(ids, np.array([scores]), h, lengths, -4.4, -2.0, 0)
            self.assertEqual(out.tolist(), [expected])

    def test_ablation(self):
        for name, removed in [("light", slice(25, 32)), ("basic", slice(20, 25))]:
            params = np.fromfile(base / f"{name}.bin", "f")
            self.assertEqual(len(params), 545)
            self.assertFalse(params[:512].reshape(16, 32)[:, removed].any())

    def test_reset_and_prefix(self):
        probe = Path(__file__).with_name("try_context.py")
        query = "今天 晚上 一起 去/ch"
        out = subprocess.check_output(
            [
                sys.executable,
                "-X",
                "utf8",
                str(probe),
                query,
                "这个 软件 怎么/xia",
                query,
                "你好/zzz",
            ],
            encoding="utf8",
        ).splitlines()
        self.assertEqual(out[1], out[3])
        self.assertTrue(out[4].endswith("[zzz]"))
        self.assertIn("吃", out[1])

    def test_android(self):
        if not (base / "android-dev.raw").exists():
            self.skipTest("Android replay not available")
        host, android = (
            np.fromfile(base / f"{name}.raw", "f").reshape(-1, 7, 3, 2)
            for name in ["dev", "android-dev"]
        )
        np.testing.assert_array_equal(host[..., 0], android[..., 0])
        np.testing.assert_allclose(host[..., 1], android[..., 1], atol=1e-5)


if __name__ == "__main__":
    unittest.main()
