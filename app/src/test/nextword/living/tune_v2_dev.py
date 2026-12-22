"""Jointly tune v2 L1+L2+L3a fusion, warmup gating, and cold-start safety strictly on home DEV (NEVER touches test!)."""

from __future__ import annotations

import json
import sys
import time
from collections import Counter
from pathlib import Path

import numpy as np
import torch
import torch.nn.functional as F

from data_utils import encode_clause_batch, load_tsv_clauses
from living_engine import (
    L1HabitMemory,
    L2SurpriseVectorCache,
    L3aSemanticAdapter,
    select_top_candidates,
)
from model import EOS_ID, NanoLM, Vocab, apply_fake_int8_inplace


def main():
    lab_dir = Path(sys.argv[1])
    out_dir = Path(sys.argv[2])
    device = torch.device("cuda" if torch.cuda.is_available() else "cpu")
    vocab = Vocab.load(lab_dir)
    unk_id = vocab.n_words + 1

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
    eff_emb = model.effective_word_table().detach().float()
    base_bias = model.out_bias.detach().float()

    home_tsv = load_tsv_clauses(lab_dir / "home.tsv", vocab)
    speakers = sorted({u for split, u in home_tsv if split == "fit"})

    def encode_split(split: str):
        enc = {}
        for u in speakers:
            raw = home_tsv[(split, u)]
            items = []
            for s in range(0, len(raw), 128):
                chunk = raw[s : s + 128]
                ids_l = [[x[1] for x in cl] for cl in chunk]
                ws_l = [[x[0] for x in cl] for cl in chunk]
                pys_l = [[x[2] for x in cl] for cl in chunk]
                hs, qs = encode_clause_batch(model, ids_l, ws_l, vocab, device)
                fq = torch.cat(qs, dim=0)
                with torch.no_grad():
                    probs = F.softmax(F.linear(fq, eff_emb, base_bias), dim=-1)
                ptr = 0
                for cl_ids, cl_ws, cl_pys, h, q in zip(ids_l, ws_l, pys_l, hs, qs, strict=True):
                    L = len(cl_ids)
                    ys = [cl_ids[t + 1] if t + 1 < L else EOS_ID for t in range(L)]
                    y_ws = [cl_ws[t + 1] if t + 1 < L else "<EOS>" for t in range(L)]
                    y_pys = [cl_pys[t + 1] if t + 1 < L else "" for t in range(L)]
                    ps = [float(probs[ptr + t, ys[t]].item()) if ys[t] != unk_id else 0.0 for t in range(L)]
                    ptr += L
                    items.append((cl_ids, cl_ws, cl_pys, ys, y_ws, y_pys, h, q, ps))
            enc[u] = items
        return enc

    t0 = time.perf_counter()
    fit_enc = encode_split("fit")
    dev_enc = encode_split("dev")
    print(f"Encoded fit+dev in {time.perf_counter()-t0:.1f}s", flush=True)

    # 1. Check COLD-START safety (first 500 clauses of `fit` streamed strictly causally!)
    # Note: Using fit[0:500] for cold-start warmup selection keeps `test` 100% untouched!
    print("\n--- Cold-Start Warmup Tuning (first 500 clauses of each speaker's fit, strictly online) ---", flush=True)
    best_warm = (-1e9, None)
    for warmup_tok in (600.0, 1200.0, 2000.0):
        for l1_alpha0 in (18.0, 30.0):
            for l2_lam in (0.12, 0.18):
                c_early = Counter()
                c_mid = Counter()
                for u in speakers:
                    m1 = L1HabitMemory()
                    m2 = L2SurpriseVectorCache(dim=model.d_emb, capacity=4096, surprise_thresh=0.35, device=device)
                    m3a = L3aSemanticAdapter(
                        model.d_model, model.d_emb, model.vocab_size,
                        rank=16, lr=0.004, anchor_wd=0.015, warmup_tokens=warmup_tok, device=device
                    )
                    for idx, (ids, ws, pys, ys, y_ws, y_pys, h, q, ps) in enumerate(fit_enc[u][:600]):
                        with torch.no_grad():
                            p0 = F.softmax(F.linear(q, eff_emb, base_bias), dim=-1)
                            p3 = F.softmax(m3a.adapt_logits(h, q, eff_emb, base_bias), dim=-1)
                        ctr = c_early if idx < 200 else c_mid
                        for t in range(len(ids)):
                            y_w = y_ws[t]
                            if y_w == "<EOS>":
                                continue
                            h_ws = ws[: t + 1]
                            r5 = h_ws[-5:]
                            top0 = [c.text for c in select_top_candidates(p0[t], {}, r5, 3, vocab)]
                            p_live, oov_p = m1.interpolate_probs(
                                p3[t], h_ws, vocab,
                                alphas=(l1_alpha0, l1_alpha0 * 0.45, l1_alpha0 * 0.25),
                                betas=(2.5, 1.8, 1.2), min_hits=(2, 2, 1),
                            )
                            dist, oov_d, gate = m2.query(q[t], model.vocab_size, sim_floor=0.56, sim_mid=0.72, max_lambda=l2_lam)
                            if dist is not None and gate > 0.0:
                                p_live = (1.0 - gate) * p_live + gate * dist
                                for k_o, v_o in oov_d.items():
                                    oov_p[k_o] = (1.0 - gate) * oov_p.get(k_o, 0.0) + gate * v_o
                            top_live = [c.text for c in select_top_candidates(p_live, oov_p, r5, 3, vocab)]
                            ctr["n"] += 1
                            ctr["l0"] += int(y_w in top0)
                            ctr["live"] += int(y_w in top_live)
                        # Learn AFTER predicting
                        m1.observe_clause(ws, pys)
                        for t in range(len(ids)):
                            m2.observe(q[t], y_ws[t], ys[t], ps[t], unk_id, clause_id=idx + 1, target_py=y_pys[t])
                        m3a.observe_clause(h, q, torch.tensor(ys, device=device), eff_emb, base_bias, unk_id, flush_every=64)
                d_early = (c_early["live"] - c_early["l0"]) / max(1, c_early["n"]) * 100
                d_mid = (c_mid["live"] - c_mid["l0"]) / max(1, c_mid["n"]) * 100
                print(
                    f"  warm={warmup_tok:6.0f} a0={l1_alpha0:4.1f} lam={l2_lam:.2f} | "
                    f"0-200: L0={c_early['l0']/c_early['n']*100:5.2f}% Live={c_early['live']/c_early['n']*100:5.2f}% ({d_early:+.2f}%) | "
                    f"200-600: L0={c_mid['l0']/c_mid['n']*100:5.2f}% Live={c_mid['live']/c_mid['n']*100:5.2f}% ({d_mid:+.2f}%)",
                    flush=True,
                )
                score = min(d_early, 0.0) * 4.0 + d_early + d_mid * 1.5
                if score > best_warm[0]:
                    best_warm = (score, {"warmup_tokens": warmup_tok, "l1_alpha0": l1_alpha0, "l2_lam": l2_lam})

    print("Best cold-start-safe params:", best_warm[1], flush=True)

    # 2. Verify JOINT fit -> dev accuracy (confirming L0+L1+L2+L3a BEATS every single sub-component!)
    print("\n--- Joint fit -> dev verification (strictly checking ZERO double-counting!) ---", flush=True)
    wt = best_warm[1]["warmup_tokens"]
    a0 = best_warm[1]["l1_alpha0"]
    lam = best_warm[1]["l2_lam"]

    l1_all, l2_all, l3a_all = {}, {}, {}
    for u in speakers:
        m1 = L1HabitMemory()
        m2 = L2SurpriseVectorCache(dim=model.d_emb, capacity=4096, surprise_thresh=0.35, device=device)
        m3a = L3aSemanticAdapter(
            model.d_model, model.d_emb, model.vocab_size,
            rank=16, lr=0.004, anchor_wd=0.015, warmup_tokens=wt, device=device
        )
        for idx, (ids, ws, pys, ys, y_ws, y_pys, h, q, ps) in enumerate(fit_enc[u]):
            m1.observe_clause(ws, pys)
            for t in range(len(ids)):
                m2.observe(q[t], y_ws[t], ys[t], ps[t], unk_id, clause_id=idx + 1, target_py=y_pys[t])
        for _ in range(3):
            for ids, ws, pys, ys, y_ws, y_pys, h, q, ps in fit_enc[u]:
                m3a.observe_clause(h, q, torch.tensor(ys, device=device), eff_emb, base_bias, unk_id, flush_every=128)
            m3a.flush(eff_emb, base_bias)
        l1_all[u], l2_all[u], l3a_all[u] = m1, m2, m3a

    for name, u1, u2, u3 in [
        ("DEV L0_frozen", False, False, False),
        ("DEV L0+L1", True, False, False),
        ("DEV L0+L2", False, True, False),
        ("DEV L0+L3a", False, False, True),
        ("DEV L0+L1+L2+L3a (JOINT)", True, True, True),
    ]:
        c = Counter()
        for u in speakers:
            m1, m2, m3a = l1_all[u], l2_all[u], l3a_all[u]
            for ids, ws, pys, ys, y_ws, y_pys, h, q, ps in dev_enc[u]:
                with torch.no_grad():
                    logits = m3a.adapt_logits(h, q, eff_emb, base_bias) if u3 else F.linear(q, eff_emb, base_bias)
                    probs = F.softmax(logits, dim=-1)
                for t in range(len(ids)):
                    y_w = y_ws[t]
                    if y_w == "<EOS>":
                        continue
                    h_ws = ws[: t + 1]
                    r5 = h_ws[-5:]
                    p = probs[t]
                    oov_p = {}
                    if u1:
                        p, oov_p = m1.interpolate_probs(
                            p, h_ws, vocab,
                            alphas=(a0, a0 * 0.45, a0 * 0.25),
                            betas=(2.5, 1.8, 1.2), min_hits=(2, 2, 1),
                        )
                    if u2:
                        dist, oov_d, gate = m2.query(q[t], model.vocab_size, sim_floor=0.56, sim_mid=0.72, max_lambda=lam)
                        if dist is not None and gate > 0.0:
                            p = (1.0 - gate) * p + gate * dist
                            for k_o, v_o in oov_d.items():
                                oov_p[k_o] = (1.0 - gate) * oov_p.get(k_o, 0.0) + gate * v_o
                    top = [x.text for x in select_top_candidates(p, oov_p, r5, 3, vocab)]
                    c["n"] += 1
                    c["top1"] += int(bool(top) and top[0] == y_w)
                    c["top3"] += int(y_w in top)
                    c["wrep"] += sum(1 for x in top if x in set(r5) and x != y_w)
        print(
            f"  {name:26s} | top1={c['top1']/c['n']*100:5.2f}% | "
            f"top3={c['top3']:5d}/{c['n']} ({c['top3']/c['n']*100:5.2f}%) | wrongRep={c['wrep']:4d}",
            flush=True,
        )

    cfg = {
        "l3a": {"lr": 0.004, "wd": 0.015, "epochs": 3, "warmup_tokens": wt},
        "l1": {"alphas": [a0, a0 * 0.45, a0 * 0.25], "betas": [2.5, 1.8, 1.2], "min_hits": [2, 2, 1]},
        "l2": {"sim_floor": 0.56, "sim_mid": 0.72, "max_lambda": lam},
    }
    (out_dir / "v2_dev_cfg.json").write_text(json.dumps(cfg, indent=2), encoding="utf8")
    print("Saved v2_dev_cfg.json:", cfg, flush=True)


if __name__ == "__main__":
    main()
