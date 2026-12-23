"""Analyze completed Android runs. PixelCopy validates the marker in the drawn buffer."""

import sys
from pathlib import Path

import numpy as np


def summary(data):
    for i, name in enumerate(("worker", "main", "commit", "readback"), 2):
        times = data[:, i] / 1000
        print(
            name,
            len(times),
            np.round(np.percentile(times, [50, 95, 99, 100]), 3),
            "over50",
            int((times > 50).sum()),
        )


completed = []
all_samples = []
for line in Path(sys.argv[1]).read_text(encoding="utf8").splitlines():
    if line.startswith("load_us "):
        samples = []
        load = int(line.split()[1])
    if line.startswith("sample "):
        samples.append(list(map(int, line.split()[1:])))
    if line == "done":
        data = np.array(samples)
        assert len(data) == 650 and np.array_equal(data[:, 0], np.arange(650))
        print("load ms", load / 1000, "marker mismatch", int((data[:, 6] != 1).sum()))
        assert (data[:, 6] == 1).all()
        all_samples.append(data)
        print("all after warmup")
        data = data[50:]
        summary(data)
        print("nonempty")
        summary(data[data[:, 1] == 1])
        completed.append(data)
assert completed
if len(completed) > 1:
    print("pooled")
    summary(np.concatenate(completed))
print("including warmup after model load")
summary(np.concatenate(all_samples))
