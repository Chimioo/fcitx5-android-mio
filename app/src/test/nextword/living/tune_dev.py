"""Fast GPU-batched dev tuning for L1/L2/L3a (strictly on home DEV only, NEVER touches test!)."""

from __future__ import annotations

import json
import sys
import time
from collections import Counter
from pathlib import Path

import torch
import torch.nn.functional as F

from benchmark import encode_clause_batch, load_tsv_clauses
from living_engine import (
    L1HabitMemory,
    L2SurpriseVectorCache,
    L3aSemanticAdapter,
    select_top3_with_repeat_policy,
)
from model import EOS_ID, NanoLM, Vocab, apply_fake_int8_inplace


def eval_probs_fast(probs: torch.Tensor, ys: np.ndarray, hist5: np.ndarray, unk_id: int, word_lens: np.ndarray) -> tuple[int, int, int]:
    """Fast GPU top-16 extraction + exact anti-echo top-3 matching."""
    valid = (ys > 0) & (ys < unk_id)
    if not valid.any():
        return 0, 0, 0
    p = probs[valid]
    p[:, 0] = -1.0
    p[:, unk_id] = -1.0
    vals, idxs = torch.topk(p, 16, dim=-1)
    vals_np = vals.cpu().numpy()
    idxs_np = idxs.cpu().numpy()
    ys_v = ys[valid]
    h5_v = hist5[valid]
    top1 = 0
    top3 = 0
    for i in range(len(ys_v)):
        y = int(ys_v[i])
        r5 = set(int(x) for x in h5_v[i] if x > 0)
        sel = []
        for vv, wid in zip(vals_np[i], idxs_np[i]):
            wid = int(wid)
            if wid <= 0 or wid >= unk_id:
                continue
            if wid in r5:
                thr = 0.14 if word_lens[wid] >= 2 else 0.08
                if vv < thr:
                    continue
            sel.append(wid)
            if len(sel) == 3:
                break
        if len(sel) < 3:
            for wid in idxs_np[i]:
                wid = int(wid)
                if wid > 0 and wid < unk_id and wid not in sel:
                    sel.append(wid)
                    if len(sel) == 3:
                        break
        if sel and sel[0] == y:
            top1 += 1
        if y in sel:
            top3 += 1
    return int(valid.sum()), top1, top3


import numpy as np


def main():
    lab_dir = Path(sys.argv[1])
    out_dir = Path(sys.argv[2])
    device = torch.device("cuda" if torch.cuda.is_available() else "cpu")
    vocab = Vocab.load(lab_dir)
    unk_id = vocab.n_words + 1
    word_lens = vocab.word_char_len

    model = NanoLM(
        vocab_size=vocab.n_words + 2,
        n_chars=vocab.n_chars,
        word_chars=vocab.word_chars,
        word_char_len=vocab.word_char_len,
        d_emb=128,
        d_model=192,
        n_layers=4,
        n_heads=4,
        ffn_dim=384,
        max_len=64,
    ).to(device)
    model.load_state_dict(torch.load(out_dir / "nano_backbone.pt", map_location=device, weights_only=True))
    apply_fake_int8_inplace(model)
    model._int8_baked = True
    eff_emb = model.effective_word_table().float()
    base_bias = model.out_bias.float()

    home_tsv = load_tsv_clauses(lab_dir / "home.tsv", vocab)
    speakers = sorted({u for split, u in home_tsv if split == "fit"})

    def encode_split(split: str):
        enc = {}
        for u in speakers:
            raw = home_tsv[(split, u)]
            hs_all, qs_all, ys_all, h5_all, cl_list = [], [], [], [], []
            for s in range(0, len(raw), 128):
                chunk = raw[s : s + 128]
                ids_l = [[x[1] for x in cl] for cl in chunk]
                ws_l = [[x[0] for x in cl] for cl in chunk]
                hs, qs = encode_clause_batch(model, ids_l, ws_l, vocab, device)
                for ids, h, q in zip(ids_l, hs, qs, strict=True):
                    L = len(ids)
                    ys = [ids[t + 1] if t + 1 < L else EOS_ID for t in range(L)]
                    cl_list.append((ids, ys))
                    hs_all.append(h)
                    qs_all.append(q)
                    ys_all.extend(ys)
                    for t in range(L):
                        r5 = ids[max(0, t - 4) : t + 1]
                        h5_all.append([0] * (5 - len(r5)) + r5)
            H = torch.cat(hs_all, dim=0)
            Q = torch.cat(qs_all, dim=0)
            Y = torch.tensor(ys_all, dtype=torch.long, device=device)
            p0_list = []
            with torch.no_grad():
                for s in range(0, len(Q), 1024):
                    p_chunk = F.softmax(F.linear(Q[s : s + 1024], eff_emb, base_bias), dim=-1)
                    y_chunk = Y[s : s + 1024].clamp(max=model.vocab_size - 1)
                    p0_list.append(p_chunk.gather(1, y_chunk.unsqueeze(1)).squeeze(1))
            p0_gt = torch.cat(p0_list, dim=0)
            enc[u] = {
                "H": H, "Q": Q, "Y": Y, "Y_np": np.array(ys_all, dtype=np.int32),
                "H5_np": np.array(h5_all, dtype=np.int32), "p0_gt": p0_gt, "clauses": cl_list
            }
        return enc

    t0 = time.perf_counter()
    fit_enc = encode_split("fit")
    dev_enc = encode_split("dev")
    print(f"Encoded fit+dev in {time.perf_counter()-t0:.1f}s", flush=True)

    # Helper to chunked-eval probabilities without holding full (N, V) in VRAM
    def eval_user_chunks(Q, H, Y_np, H5_np, m3a=None, m2=None, l2_params=None):
        tot_n = tot_1 = tot_3 = 0
        with torch.no_grad():
            for s in range(0, len(Q), 1024):
                qc = Q[s : s + 1024]
                hc = H[s : s + 1024]
                if m3a is not None:
                    probs = F.softmax(m3a.adapt_logits(hc, qc, eff_emb, base_bias), dim=-1)
                else:
                    probs = F.softmax(F.linear(qc, eff_emb, base_bias), dim=-1)
                if m2 is not None and l2_params is not None:
                    sim_floor, sim_mid, max_lam = l2_params
                    Q_norm = F.normalize(qc.float(), dim=-1)
                    K = m2.keys_f[: m2.size]
                    sims = Q_norm @ K.T
                    top_s, top_i = torch.topk(sims, min(32, m2.size), dim=-1)
                    max_s = top_s[:, 0]
                    gate = max_lam / (1.0 + torch.exp(-12.0 * (max_s - sim_mid)))
                    gate = torch.where(max_s >= sim_floor, gate, torch.zeros_like(gate))
                    masked_s = torch.where(top_s >= sim_floor, top_s * 14.0, torch.full_like(top_s, -1e9))
                    attn = F.softmax(masked_s, dim=-1)
                    targs = m2.targets[top_i]
                    dist = torch.zeros_like(probs)
                    dist.scatter_add_(1, targs, attn)
                    probs = (1.0 - gate.unsqueeze(1)) * probs + gate.unsqueeze(1) * dist
                n, a, b = eval_probs_fast(probs, Y_np[s : s + 1024], H5_np[s : s + 1024], unk_id, word_lens)
                tot_n += n; tot_1 += a; tot_3 += b
        return tot_n, tot_1, tot_3

    # Baseline L0 on dev
    n0 = t1_0 = t3_0 = 0
    for u in speakers:
        d = dev_enc[u]
        n, a, b = eval_user_chunks(d["Q"], d["H"], d["Y_np"], d["H5_np"])
        n0 += n; t1_0 += a; t3_0 += b
    print(f"DEV L0_frozen: top1={t1_0}/{n0} ({t1_0/n0*100:.2f}%), top3={t3_0}/{n0} ({t3_0/n0*100:.2f}%)", flush=True)

    # Fast batched sweep for L3a (lr, wd, epochs)
    best_l3a = (-1, None)
    for lr in (0.003, 0.005, 0.01, 0.015):
        for wd in (0.005, 0.02):
            for epochs in (1, 2, 3):
                tot_n = tot_1 = tot_3 = 0
                for u in speakers:
                    f = fit_enc[u]
                    d = dev_enc[u]
                    m3a = L3aSemanticAdapter(model.d_model, model.d_emb, model.vocab_size, rank=16, lr=lr, anchor_wd=wd, device=device)
                    valid = f["Y"] != unk_id
                    Hv, Qv, Yv = f["H"][valid], f["Q"][valid], f["Y"][valid]
                    for _ in range(epochs):
                        for s in range(0, len(Yv), 128):
                            m3a.opt.zero_grad(set_to_none=True)
                            dq = F.linear(F.linear(Hv[s:s+128], m3a.A), m3a.B) + m3a.d
                            logits = F.linear(Qv[s:s+128] + dq, eff_emb, base_bias + m3a.b_user)
                            loss = F.cross_entropy(logits, Yv[s:s+128])
                            loss.backward()
                            torch.nn.utils.clip_grad_norm_(m3a.parameters(), 1.0)
                            m3a.opt.step()
                    n, a, b = eval_user_chunks(d["Q"], d["H"], d["Y_np"], d["H5_np"], m3a=m3a)
                    tot_n += n; tot_1 += a; tot_3 += b
                print(f"  L3a lr={lr:<5} wd={wd:<5} ep={epochs} -> dev_top1={tot_1/tot_n*100:5.2f}% dev_top3={tot_3}/{tot_n} ({tot_3/tot_n*100:5.2f}%)", flush=True)
                if tot_3 > best_l3a[0]:
                    best_l3a = (tot_3, {"lr": lr, "wd": wd, "epochs": epochs})

    # Fast batched sweep for L2 (sim_floor, sim_mid, max_lambda)
    l2_cache = {}
    for u in speakers:
        f = fit_enc[u]
        m2 = L2SurpriseVectorCache(dim=model.d_emb, capacity=4096, surprise_thresh=0.35, device=device)
        p0_cpu = f["p0_gt"].cpu().numpy()
        y_cpu = f["Y_np"]
        for i in range(len(y_cpu)):
            m2.observe(f["Q"][i], int(y_cpu[i]), float(p0_cpu[i]), unk_id)
        l2_cache[u] = m2

    best_l2 = (-1, None)
    for sim_floor, sim_mid in ((0.45, 0.62), (0.52, 0.68), (0.58, 0.74)):
        for max_lam in (0.20, 0.35, 0.50):
            tot_n = tot_1 = tot_3 = 0
            for u in speakers:
                d = dev_enc[u]
                n, a, b = eval_user_chunks(d["Q"], d["H"], d["Y_np"], d["H5_np"], m2=l2_cache[u], l2_params=(sim_floor, sim_mid, max_lam))
                tot_n += n; tot_1 += a; tot_3 += b
            print(f"  L2 floor={sim_floor} mid={sim_mid} lam={max_lam} -> dev_top1={tot_1/tot_n*100:5.2f}% dev_top3={tot_3}/{tot_n} ({tot_3/tot_n*100:5.2f}%)", flush=True)
            if tot_3 > best_l2[0]:
                best_l2 = (tot_3, {"sim_floor": sim_floor, "sim_mid": sim_mid, "max_lambda": max_lam})

    cfg = {"l3a": best_l3a[1], "l2": best_l2[1]}
    (out_dir / "dev_tuned_cfg.json").write_text(json.dumps(cfg, indent=2), encoding="utf8")
    print("Best DEV config:", cfg, flush=True)


if __name__ == "__main__":
    main()
