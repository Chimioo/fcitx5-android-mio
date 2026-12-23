"""Fit small candidate scorers on four out of five development clauses."""

import sys
from pathlib import Path

import numpy as np
import torch
from torch import nn


def fit(base):
    torch.set_num_threads(4)
    torch.manual_seed(374)
    data = np.memmap(base / "fit.raw", dtype="float32", mode="r").reshape(-1, 34)
    assert np.isfinite(data).all()
    # Keep every positive and a deterministic sample of negatives. Restore
    # their original mass in the loss so the zero-key gate can use the logits.
    keep = (data[:, 32] == 1) | (np.random.default_rng(374).random(len(data)) < 0.2)
    batch = torch.from_numpy(data[keep])
    print("examples", len(data), "sample", len(batch), flush=True)
    for name, sources in [("full", 7), ("light", 5), ("basic", 3), ("linear", 7)]:
        rows = batch[(batch[:, 33].long() & sources) != 0]
        x = rows[:, :32].contiguous()
        y = rows[:, 32]
        if name == "linear":
            model = nn.Linear(32, 1, bias=False)
        else:
            model = nn.Sequential(nn.Linear(32, 16), nn.ReLU(), nn.Linear(16, 1))
        first = model if name == "linear" else model[0]
        if name == "light":
            x[:, 25:] = 0
            first.weight.data[:, 25:] = 0
        elif name == "basic":
            x[:, 20:25] = 0
            first.weight.data[:, 20:25] = 0
        opt = torch.optim.AdamW(model.parameters(), lr=0.03, weight_decay=0.0005)
        loss = nn.BCEWithLogitsLoss(reduction="none")
        for epoch in range(12):
            if epoch in (7, 10):
                opt.param_groups[0]["lr"] *= 0.3
            total = 0
            for ix in torch.randperm(len(x)).split(8192):
                t = y[ix]
                err = (loss(model(x[ix]).flatten(), t) * (5 - 4 * t)).mean()
                opt.zero_grad(set_to_none=True)
                err.backward()
                opt.step()
                total += err.item() * len(ix)
            if epoch in (0, 6, 11):
                print(name, epoch + 1, total / len(x), flush=True)
        with (base / f"{name}.bin").open("wb") as f:
            for p in model.parameters():
                p.detach().numpy().tofile(f)


if __name__ == "__main__":
    fit(Path(sys.argv[1]))
