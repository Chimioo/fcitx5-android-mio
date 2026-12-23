"""Offline character GRU with a fixed vocabulary of next words. Fits only the fit partitions."""

import json
import random
import sys
from collections import Counter
from pathlib import Path

import numpy as np
import torch
from replay import rows
from torch import nn

BASE = Path(sys.argv[1])
torch.set_num_threads(5)
torch.manual_seed(374)
random.seed(374)
CHARS, HIDDEN, WIDTH, LABELS = 4096, 96, 48, 1536
names = ("chat", "home")


def load(name, part):
    return [
        (u, tuple(w for w, p in seq))
        for u, label, seq in rows(BASE / (name + ".tsv"))
        if label == part
    ]


class Encoder(nn.Module):
    def __init__(self):
        super().__init__()
        self.letters = nn.Embedding(CHARS, WIDTH)
        self.gru = nn.GRU(WIDTH, HIDDEN, batch_first=True)
        self.classify = nn.Linear(HIDDEN, LABELS)
        self.drop = nn.Dropout(0.18)

    def forward(self, x, positions):
        y, _ = self.gru(self.drop(self.letters(x)))
        states = y.flatten(0, 1).index_select(0, positions)
        return self.classify(self.drop(states))


def batches(data):
    # Sort only for padding efficiency. Restore the original order for scoring.
    def encode(seq):
        string = "".join(seq)
        return [chars.get(c, 0) for c in string], np.cumsum([len(w) for w in seq]) - 1

    ordered = sorted(enumerate(data), key=lambda it: sum(map(len, it[1][1])))
    for i in range(0, len(ordered), 160):
        group = ordered[i : i + 160]
        width = sum(map(len, group[-1][1][1]))
        matrix = np.zeros((len(group), width), np.int64)
        pos = []
        labels = []
        ranges = []
        for j, (idx, (u, seq)) in enumerate(group):
            text, ends = encode(seq)
            matrix[j, : len(text)] = text
            pos.extend(ends + j * width)
            ranges.append((idx, len(labels), len(labels) + len(seq)))
            labels.extend(words.get(w, 1) for w in seq[1:])
            labels.append(0)
        yield torch.from_numpy(matrix), torch.tensor(pos), torch.tensor(labels), ranges


def train(net):
    trainset = list(batches(fit))
    dev = list(batches(load("home", "dev") + load("chat", "dev")))
    opt = torch.optim.AdamW(net.parameters(), lr=0.006)
    loss = nn.CrossEntropyLoss()
    best = 1.0e9
    print(sum(t.numel() for t in net.parameters()), "parameters", flush=True)
    for epoch in range(1, 9):
        net.train()
        random.shuffle(trainset)
        if epoch in (5, 7):
            opt.param_groups[0]["lr"] *= 0.5
        for x, p, y, _ in trainset:
            opt.zero_grad(set_to_none=True)
            cost = loss(net(x, p), y)
            cost.backward()
            nn.utils.clip_grad_norm_(net.parameters(), 1.0)
            opt.step()
        net.eval()
        with torch.no_grad():
            err = sum(loss(net(x, p), y).item() * len(y) for x, p, y, _ in dev) / sum(
                len(y) for x, p, y, _ in dev
            )
        print(epoch, err, flush=True)
        if err < best:
            best = err
            torch.save(net.state_dict(), BASE / "tiny.pt")
        elif err > best + 0.035:
            break


@torch.inference_mode()
def export(net, part):
    net.load_state_dict(
        torch.load(BASE / "tiny.pt", map_location="cpu", weights_only=True)
    )
    net.eval()
    with (BASE / "tiny.f32").open("wb") as f:
        for t in net.parameters():
            t.numpy().tofile(f)
    for name in names:
        data = load(name, part)
        if part != "fit":
            last = sorted({w for _, seq in data for w in seq})
            isolated = {}
            for x, p, _, ranges in batches([("", (w,)) for w in last]):
                scores, classes = net(x, p).softmax(1).topk(12)
                for idx, a, _ in ranges:
                    isolated[last[idx]] = [classes[a].tolist(), scores[a].tolist()]
            (BASE / f"{name}-{part}-last.json").write_text(json.dumps(isolated))
        out = [None] * len(data)
        for x, p, _, ranges in batches(data):
            states = net.gru(net.letters(x))[0].flatten(0, 1).index_select(0, p)
            values, indices = net.classify(states).softmax(1).topk(12)
            for idx, a, b in ranges:
                out[idx] = (
                    indices[a:b].numpy().astype("int16"),
                    values[a:b].numpy(),
                    states[a:b].numpy(),
                )
        ids, pr, states = zip(*out)
        if name == "home":
            np.save(BASE / f"{name}-{part}-states.npy", np.concatenate(states))
        np.savez(
            BASE / f"{name}-{part}.npz",
            ids=np.concatenate(ids),
            probs=np.concatenate(pr),
        )


def verify(net, path):
    net.load_state_dict(
        torch.load(BASE / "tiny.pt", map_location="cpu", weights_only=True)
    )
    net.eval()
    with torch.no_grad():
        result = net(torch.arange(1, 13).view(1, 12), torch.tensor([11])).softmax(1)
        values, indices = result[0].topk(12)
        row = path.read_text(encoding="utf8").splitlines()[0].split()
        assert [int(s.split(":")[0]) for s in row] == indices.tolist()
        delta = max(
            abs(x - float(s.split(":")[1])) for x, s in zip(values.tolist(), row)
        )
        print("Top-12 matched. Max probability difference", delta)
        assert delta < 1e-5


if sys.argv[2] == "verify":
    verify(Encoder(), BASE / "latency.txt")
elif sys.argv[2] == "probe":
    chars, words = json.loads((BASE / "tiny.json").read_text())
    labels = {j: w for w, j in words.items()}
    net = Encoder()
    net.load_state_dict(
        torch.load(BASE / "tiny.pt", map_location="cpu", weights_only=True)
    )
    net.eval()
    with torch.no_grad():
        for phrase in sys.argv[3:]:
            x = torch.tensor([[chars.get(c, 0) for c in phrase]])
            pred = net(x, torch.tensor([len(phrase) - 1])).softmax(1)[0]
            print(
                phrase,
                " ".join(
                    f"{labels[j]} {pred[j]:.3f}"
                    for j in pred[2:].topk(5).indices.add(2).tolist()
                ),
            )
elif sys.argv[2] == "train":
    fit = [example for name in names for example in load(name, "fit")]
    chars = {
        c: i + 1
        for i, (c, n) in enumerate(
            Counter(c for _, seq in fit for w in seq for c in w).most_common(CHARS - 1)
        )
    }
    words = {
        w: i + 2
        for i, (w, n) in enumerate(
            Counter(w for _, seq in fit for w in seq[1:]).most_common(LABELS - 2)
        )
    }
    (BASE / "tiny.json").write_text(json.dumps([chars, words]), encoding="utf8")
    net = Encoder()
    train(net)
    export(net, "dev")
else:
    chars, words = json.loads((BASE / "tiny.json").read_text())
    export(Encoder(), sys.argv[2])
