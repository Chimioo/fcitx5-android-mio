"""Fit one local control and a three-seed ensemble. Never read the held-out partition."""

import sys
from pathlib import Path

import numpy as np
import torch
from torch import nn


def train(base):
    torch.set_num_threads(5)
    rows = torch.from_numpy(
        np.fromfile(base / "wide-fit.raw", dtype="<f4").reshape(-1, 41)
    )
    assert torch.isfinite(rows).all()
    x = rows[:, :40].contiguous()
    y = rows[:, 40]
    print("examples", len(y), "positives", y.sum().item(), flush=True)
    outputs = []
    for trial in range(4):
        torch.manual_seed(375 + trial)
        net = nn.Sequential(
            nn.Linear(40, 48), nn.ReLU(), nn.Linear(48, 16), nn.ReLU(), nn.Linear(16, 1)
        )
        # Same expanded pool for all models. Mask the additional long-range features.
        if trial == 0:
            features = x.clone()
            features[:, 24:] = 0
            with torch.no_grad():
                net[0].weight[:, 24:] = 0
        else:
            features = x
        opt = torch.optim.AdamW(net.parameters(), lr=0.013, weight_decay=0.002)
        loss = nn.BCEWithLogitsLoss(reduction="none")
        for epoch in range(10):
            if epoch in (6, 8):
                opt.param_groups[0]["lr"] *= 0.25
            total = 0
            for ix in torch.randperm(len(y)).split(8192):
                target = y[ix]
                err = (
                    loss(net(features[ix]).flatten(), target) * (5 - 4 * target)
                ).mean()
                opt.zero_grad(set_to_none=True)
                err.backward()
                opt.step()
                total += err.item() * len(ix)
            if epoch in (0, 9):
                print(trial, epoch + 1, total / len(y), flush=True)
        params = np.concatenate(
            [p.detach().numpy().flatten() for p in net.parameters()]
        )
        if trial == 0:
            params.tofile(base / "wide-local.bin")
        else:
            outputs.append(params)
    np.stack(outputs).tofile(base / "wide-rank.bin")


if __name__ == "__main__":
    train(Path(sys.argv[1]))
