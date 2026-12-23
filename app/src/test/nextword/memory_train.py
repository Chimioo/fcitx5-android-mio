"""Conditional log-linear correction with frozen base logits. Only development training clauses."""

import sys
from pathlib import Path

import numpy as np


def train(base):
    raw = np.fromfile(base / "memory-fit.raw", dtype="<f4")
    ix = 0
    starts = []
    blocks = []
    pos = 0
    while ix < len(raw):
        n = int(raw[ix : ix + 1].view("<i4")[0])
        assert 2 <= n < 1024
        ix += 1
        starts.append(pos)
        blocks.append(raw[ix : ix + n * 14].reshape(n, 14))
        pos += n
        ix += n * 14
    start = np.asarray(starts)
    rows = np.concatenate(blocks).astype(float)
    s = rows[:, 0]
    y = rows[:, 1]
    x = rows[:, 2:]
    assert np.all(np.add.reduceat(y, start) == 1)
    # Newton updates for grouped softmax. Ridge regularization matters on rare frames.
    w = np.zeros(x.shape[1])
    count = np.diff(np.append(start, len(x)))
    for epoch in range(8):
        logits = s + x @ w
        exp = np.exp(logits)
        sums = np.add.reduceat(exp, start)
        p = exp / np.repeat(sums, count)
        wx = x * p[:, None]
        means = np.add.reduceat(wx, start, axis=0)
        h = x.T @ wx - means.T @ means + np.eye(len(w)) * 15
        grad = x.T @ (p - y) + 15 * w
        print(
            epoch, len(start), round((np.log(sums).sum() - logits @ y) / len(start), 6)
        )
        w -= np.linalg.solve(h, grad)
        if np.linalg.norm(grad) < 1.0e-6:
            break
    print(w)
    w.astype("<f4").tofile(base / "memory.bin")


if __name__ == "__main__":
    train(Path(sys.argv[1]))
