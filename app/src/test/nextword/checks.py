"""Offline regression tests. No downloads, private profiles, or Android build required."""

import unittest

from replay import Index, choose, score_candidates
from zero import Backoff, blend, guarded


class PredictionChecks(unittest.TestCase):
    def test_branch_and_end_evidence(self):
        m = Index()
        m.learn((("晚上", "wanshang"), ("打", "da"), ("游戏", "youxi"), ("吗", "ma")))
        m.learn((("晚上", "wanshang"), ("打", "da"), ("游戏", "youxi"), ("吧", "ba")))
        m.learn((("晚上", "wanshang"),))
        m.finalize()
        for raw in ["", "da", "day", "dayo"]:
            item = choose(list(score_candidates(m, ["晚上"], raw)))["mix"]
            self.assertEqual(item[0], "打游戏")
            self.assertEqual(item[2:], (2, 2 if raw else 3, 2))
        self.assertFalse(list(score_candidates(m, ["晚上"], "dac")))
        self.assertFalse(list(score_candidates(m, ["上"], "")))

    def test_repeat_cost(self):
        recent = ("内核", "哈哈")
        self.assertNotIn("内核", guarded({}, ("内核",), recent, 0.024, "selective"))
        self.assertIn("哈哈", guarded({"哈哈": 0.6}, (), recent, 0.024, "selective"))
        self.assertIn("啊", guarded({"啊": 0.06}, (), ("啊",), 0.024, "selective"))
        self.assertFalse(guarded({"": 0.9}, ("我",), recent, 0.024, "selective"))

    def test_sparse_context(self):
        m = Backoff()
        for i in range(3):
            m.add(("周一", "一起", "去", "开会"))
            m.add(("周末", "一起", "去", "爬山"))
        m.add(("一起", "去", "火星"))
        m.freeze()
        for day, target in [("周一", "开会"), ("周末", "爬山")]:
            probs = blend(
                [
                    m.small[("去",)],
                    m.small[("一起", "去")],
                    m.small[(day, "一起", "去")],
                ]
            )
            self.assertEqual(max(probs, key=probs.get), target)
            self.assertNotIn("火星", probs)


if __name__ == "__main__":
    unittest.main()
