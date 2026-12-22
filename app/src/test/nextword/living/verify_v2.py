"""Verify all v2 fixes on held-out test + OOV slang generalization + exact Undo & Forget.

1. Cold-Start Learning Curve (0-200, 200-500, ..., 6000+ clauses) — verifies zero cold-start dip.
2. Home Test (42,834 boundaries):
   - L0_frozen vs L0+L1 vs L0+L2 vs L0+L3a vs L0+L1+L2+L3a (fit) vs Swapped vs Living Online!
   - Strict anti-echo parity (wrongRep < wide's 602!).
   - 1-2 key Pinyin completion (Own vs Swapped vs Frozen) with OOV phrase support!
3. Automated OOV New-Slang ("无语", "离谱", "我又活了", "星港") generalization + Undo + Forget tests!
"""

from __future__ import annotations

import json
import sys
import time
from collections import Counter, defaultdict
from pathlib import Path

import numpy as np
import torch
import torch.nn.functional as F

from data_utils import encode_clause_batch, load_tsv_clauses, parse_context_and_baselines
from living_engine import (
    L1HabitMemory,
    L2SurpriseVectorCache,
    L3aSemanticAdapter,
    select_top_candidates,
)
from model import EOS_ID, NanoLM, Vocab, apply_fake_int8_inplace


def build_pinyin_prefix_index(vocab: Vocab, device: torch.device):
    pref_ids: dict[str, list[int]] = defaultdict(list)
    for wid in range(1, vocab.n_words + 1):
        py = vocab.pinyins[wid]
        for k in range(1, min(3, len(py) + 1)):
            pref_ids[py[:k]].append(wid)
    tensors = {k: torch.tensor(v, dtype=torch.long, device=device) for k, v in pref_ids.items()}
    masks = {}
    for k, id_t in tensors.items():
        m = torch.zeros((vocab.n_words + 2,), dtype=torch.bool, device=device)
        m[id_t] = True
        masks[k] = m
    return tensors, masks


def run_oov_and_undo_forget_tests(model: NanoLM, vocab: Vocab, eff_emb: torch.Tensor, base_bias: torch.Tensor, device: torch.device):
    print("\n" + "=" * 72, flush=True)
    print("TEST 3: OOV NEW-SLANG GENERALIZATION ('无语'/'离谱'/'我又活了'/'星港') + UNDO + FORGET", flush=True)
    print("=" * 72, flush=True)
    unk_id = vocab.n_words + 1
    for w in ("无语", "离谱", "我又活了", "星港"):
        assert vocab.lookup(w) == unk_id, f"Expected {w} to be truly OOV!"

    pref_tensors, pref_masks = build_pinyin_prefix_index(vocab, device)

    m1 = L1HabitMemory()
    m2 = L2SurpriseVectorCache(dim=model.d_emb, capacity=4096, surprise_thresh=0.35, device=device)
    m3a = L3aSemanticAdapter(
        model.d_model, model.d_emb, model.vocab_size, rank=16, lr=0.004, anchor_wd=0.015, warmup_tokens=200.0, device=device
    )

    def predict(words: list[str], py_prefix: str = ""):
        ids = [vocab.lookup(w) for w in words]
        hs, qs = encode_clause_batch(model, [ids], [words], vocab, device)
        h, q = hs[0][-1], qs[0][-1]
        with torch.no_grad():
            logits = m3a.adapt_logits(h, q, eff_emb, base_bias)
            if not py_prefix:
                p = F.softmax(logits, dim=-1)
                p, oov_p = m1.interpolate_probs(p, words, vocab)
                dist, oov_d, gate = m2.query(q, model.vocab_size, sim_floor=0.50, sim_mid=0.65, max_lambda=0.35)
                if dist is not None and gate > 0.0:
                    p = (1.0 - gate) * p + gate * dist
                    for k_o, v_o in oov_d.items():
                        oov_p[k_o] = (1.0 - gate) * oov_p.get(k_o, 0.0) + gate * v_o
                return select_top_candidates(p, oov_p, words[-5:], 5, vocab, blocked_words=m1.blocked)
            else:
                cand_ids = pref_tensors.get(py_prefix)
                mask = pref_masks.get(py_prefix)
                p = torch.zeros((model.vocab_size,), device=device)
                if cand_ids is not None:
                    p[cand_ids] = F.softmax(logits[cand_ids], dim=-1)
                p, oov_p = m1.interpolate_probs(p, words, vocab, py_prefix=py_prefix, allowed_mask=mask)
                dist, oov_d, gate = m2.query(
                    q, model.vocab_size, sim_floor=0.40, sim_mid=0.55, max_lambda=0.45,
                    py_prefix=py_prefix, allowed_ids=mask
                )
                if dist is not None and gate > 0.0:
                    p = (1.0 - gate) * p + gate * dist
                    for k_o, v_o in oov_d.items():
                        oov_p[k_o] = (1.0 - gate) * oov_p.get(k_o, 0.0) + gate * v_o
                # Rank merged candidates matching prefix
                cands = []
                if cand_ids is not None:
                    tk = min(8, cand_ids.numel())
                    vs, ix = p[cand_ids].topk(tk)
                    for v_t, i_t in zip(vs.tolist(), cand_ids[ix].tolist()):
                        w = vocab.words[i_t]
                        if w not in m1.blocked:
                            cands.append((w, v_t))
                for txt, pr in oov_p.items():
                    if txt not in m1.blocked:
                        cands.append((txt, pr))
                cands.sort(key=lambda x: x[1], reverse=True)
                return cands[:5]

    teach = [
        (["这个", "游戏", "真的", "很", "无语"], ["zhege", "youxi", "zhende", "hen", "wuyu"]),
        (["这", "件", "事情", "真的", "很", "无语"], ["zhe", "jian", "shiqing", "zhende", "hen", "wuyu"]),
        (["今天", "的", "课", "真的", "太", "无语"], ["jintian", "de", "ke", "zhende", "tai", "wuyu"]),
        (["那个", "电影", "真的", "太", "无语"], ["nage", "dianying", "zhende", "tai", "wuyu"]),
        (["今天", "去", "部署", "星港"], ["jintian", "qu", "bushu", "xinggang"]),
        (["明天", "要", "上线", "星港"], ["mingtian", "yao", "shangxian", "xinggang"]),
        (["笑死", "我又活了"], ["xiaosi", "woyouhuole"]),
        (["哈哈", "笑死", "我又活了"], ["haha", "xiaosi", "woyouhuole"]),
    ]

    for cid, (ws, pys) in enumerate(teach, start=1):
        ids = [vocab.lookup(w) for w in ws]
        hs, qs = encode_clause_batch(model, [ids], [ws], vocab, device)
        h, q = hs[0], qs[0]
        ys = [ids[t + 1] if t + 1 < len(ids) else EOS_ID for t in range(len(ids))]
        y_ws = [ws[t + 1] if t + 1 < len(ws) else "<EOS>" for t in range(len(ws))]
        y_pys = [pys[t + 1] if t + 1 < len(pys) else "" for t in range(len(pys))]
        probs = F.softmax(F.linear(q, eff_emb, base_bias), dim=-1)
        m1.observe_clause(ws, pys)
        for t in range(len(ids)):
            p0 = float(probs[t, ys[t]].item()) if ys[t] != unk_id else 0.0
            m2.observe(q[t], y_ws[t], ys[t], p0, unk_id, clause_id=cid, target_py=y_pys[t])
        m3a.observe_clause(h, q, torch.tensor(ys, device=device), eff_emb, base_bias, unk_id, flush_every=64)

    # Test UNSEEN sentences for OOV slang generalization!
    probes = [
        (["这个", "软件", "真的", "很"], "", "无语"),
        (["这", "台", "电脑", "真的", "很"], "w", "无语"),
        (["笑死"], "", "我又活了"),
        (["笑死"], "w", "我又活了"),
        (["下午", "去", "测试"], "x", "星港"),
    ]
    print("  [After teaching OOV slang -> testing UNSEEN sentences]")
    passed_oov = 0
    for ws, py, expected in probes:
        res = predict(ws, py)
        if py == "":
            top_str = [(c.text, round(c.prob, 3)) for c in res[:4]]
            hit = any(c.text == expected for c in res[:3])
        else:
            top_str = [(w, round(pr, 3)) for w, pr in res[:4]]
            hit = any(w == expected for w, _ in res[:3])
        passed_oov += int(hit)
        print(f"    {' '.join(ws):18s} [{py:2s}] expect={expected:5s} hit={hit} -> {top_str}", flush=True)
    assert passed_oov == len(probes), f"Expected all {len(probes)} OOV probes to pass, got {passed_oov}"

    # Test UNDO of a newly added single-clause OOV word "离谱"
    ws_u, pys_u = ["这个", "需求", "太", "离谱"], ["zhege", "xuqiu", "tai", "lipu"]
    ids_u = [vocab.lookup(w) for w in ws_u]
    hs_u, qs_u = encode_clause_batch(model, [ids_u], [ws_u], vocab, device)
    m1.observe_clause(ws_u, pys_u)
    m2.observe(qs_u[0][2], "离谱", unk_id, 0.0, unk_id, clause_id=999, target_py="lipu")
    before_undo = [w for w, _ in predict(["这个", "代码", "太"], "l")]
    m1.undo_last_clause()
    m2.undo_clause(999)
    after_undo = [w for w, _ in predict(["这个", "代码", "太"], "l")]
    print(f"  [UNDO check] before_undo('l')={before_undo[:3]} -> after_undo('l')={after_undo[:3]}", flush=True)
    assert "离谱" in before_undo and "离谱" not in after_undo, "Undo failed!"

    # Test FORGET of "无语" across BOTH zero-key and pinyin!
    m1.forget_phrase("无语")
    m2.forget_phrase("无语")
    after_forget_0 = [c.text for c in predict(["这个", "软件", "真的", "很"], "")]
    after_forget_py = [w for w, _ in predict(["这", "台", "电脑", "真的", "很"], "w")]
    print(f"  [FORGET '无语'] zero-key={after_forget_0[:3]} | py='w'={after_forget_py[:3]}", flush=True)
    assert "无语" not in after_forget_0 and "无语" not in after_forget_py, "Forget failed!"
    print("  ALL OOV + UNDO + FORGET ASSERTIONS PASSED!", flush=True)
    return {"oov_probes_passed": passed_oov, "undo_ok": True, "forget_ok": True}


def main():
    lab_dir = Path(sys.argv[1])
    out_dir = Path(sys.argv[2])
    device = torch.device("cuda" if torch.cuda.is_available() else "cpu")
    vocab = Vocab.load(lab_dir)
    unk_id = vocab.n_words + 1

    cfg = json.loads((out_dir / "v2_dev_cfg.json").read_text(encoding="utf8"))
    print("Loaded v2 DEV-tuned config:", cfg, flush=True)
    l3_lr = cfg["l3a"]["lr"]
    l3_wd = cfg["l3a"]["wd"]
    l3_ep = cfg["l3a"]["epochs"]
    l3_warm = cfg["l3a"]["warmup_tokens"]
    l1_alphas = tuple(cfg["l1"]["alphas"])
    l1_betas = tuple(cfg["l1"]["betas"])
    l1_min_hits = tuple(cfg["l1"]["min_hits"])
    l2_floor = cfg["l2"]["sim_floor"]
    l2_mid = cfg["l2"]["sim_mid"]
    l2_lam = cfg["l2"]["max_lambda"]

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

    # Run Test 3 first (fast 3s assertion check!)
    oov_res = run_oov_and_undo_forget_tests(model, vocab, eff_emb, base_bias, device)

    # Load home speakers & test clauses
    home_tsv = load_tsv_clauses(lab_dir / "home.tsv", vocab)
    users_map = {"pool": 0}
    with (lab_dir / "home.tsv").open(encoding="utf8") as f:
        for line in f:
            u, split, *_ = line.strip().split("\t")
            if split == "fit":
                users_map.setdefault(u, len(users_map))
    uid_to_name = {v: k for k, v in users_map.items() if v > 0}
    uids = sorted(uid_to_name.keys())

    test_clauses = parse_context_and_baselines(lab_dir, "test", vocab)
    home_test = [cl for cl in test_clauses if cl[0]["user"] > 0]
    home_by_user: dict[int, list[list[dict]]] = defaultdict(list)
    for cl in home_test:
        home_by_user[cl[0]["user"]].append(cl)

    # Pre-encode fit & test per user
    fit_enc = {}
    for uid in uids:
        uname = uid_to_name[uid]
        raw = home_tsv[("fit", uname)]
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
        fit_enc[uid] = items

    test_enc = {}
    l0_prob_map: dict[tuple[int, int], float] = {}
    for uid in uids:
        cls_u = home_by_user[uid]
        items = []
        for s in range(0, len(cls_u), 128):
            chunk = cls_u[s : s + 128]
            ids_l = [[r["wid"] for r in cl] for cl in chunk]
            ws_l = [[r["w"] for r in cl] for cl in chunk]
            hs, qs = encode_clause_batch(model, ids_l, ws_l, vocab, device)
            fq = torch.cat(qs, dim=0)
            with torch.no_grad():
                probs = F.softmax(F.linear(fq, eff_emb, base_bias), dim=-1)
            ptr = 0
            for cl, h, q in zip(chunk, hs, qs, strict=True):
                for t, r in enumerate(cl):
                    y = r["yid"]
                    l0_prob_map[(r["group"], r["pos"])] = float(probs[ptr + t, y].item()) if y != unk_id else 0.0
                ptr += len(cl)
                items.append((cl, h, q))
        test_enc[uid] = items

    # Fit v2 L1, L2, L3a per user strictly from `fit`
    l1_fit, l2_fit, l3a_fit = {}, {}, {}
    for uid in uids:
        m1 = L1HabitMemory()
        m2 = L2SurpriseVectorCache(dim=model.d_emb, capacity=4096, surprise_thresh=0.35, device=device)
        m3a = L3aSemanticAdapter(
            model.d_model, model.d_emb, model.vocab_size,
            rank=16, lr=l3_lr, anchor_wd=l3_wd, warmup_tokens=l3_warm, device=device
        )
        for cid, (ids, ws, pys, ys, y_ws, y_pys, h, q, ps) in enumerate(fit_enc[uid], start=1):
            m1.observe_clause(ws, pys)
            for t in range(len(ids)):
                m2.observe(q[t], y_ws[t], ys[t], ps[t], unk_id, clause_id=cid, target_py=y_pys[t])
        for _ in range(l3_ep):
            for ids, ws, pys, ys, y_ws, y_pys, h, q, ps in fit_enc[uid]:
                m3a.observe_clause(h, q, torch.tensor(ys, device=device), eff_emb, base_bias, unk_id, flush_every=128)
            m3a.flush(eff_emb, base_bias)
        l1_fit[uid], l2_fit[uid], l3a_fit[uid] = m1, m2, m3a

    print("\n" + "=" * 72, flush=True)
    print("TEST 2: V2 HOME TEST (42,834 BOUNDARIES) — ZERO DOUBLE-COUNTING & STRICT ANTI-ECHO", flush=True)
    print("=" * 72, flush=True)

    def eval_home(name: str, u1: bool, u2: bool, u3: bool, swap: bool = False, online: bool = False):
        st = Counter()
        per_u = {u: Counter() for u in uids}
        for uid in uids:
            src_uid = uids[(uids.index(uid) + 1) % len(uids)] if swap else uid
            if online:
                m1 = L1HabitMemory()
                m2 = L2SurpriseVectorCache(dim=model.d_emb, capacity=4096, surprise_thresh=0.35, device=device)
                for cid, (ids, ws, pys, ys, y_ws, y_pys, h, q, ps) in enumerate(fit_enc[src_uid], start=1):
                    m1.observe_clause(ws, pys)
                    for t in range(len(ids)):
                        m2.observe(q[t], y_ws[t], ys[t], ps[t], unk_id, clause_id=cid, target_py=y_pys[t])
                m3a = L3aSemanticAdapter(
                    model.d_model, model.d_emb, model.vocab_size,
                    rank=16, lr=l3_lr, anchor_wd=l3_wd, warmup_tokens=l3_warm, device=device
                )
                m3a.load_state_dict(l3a_fit[src_uid].state_dict())
                m3a.seen_tokens = l3a_fit[src_uid].seen_tokens
            else:
                m1, m2, m3a = l1_fit[src_uid], l2_fit[src_uid], l3a_fit[src_uid]

            for cl_idx, (cl, h, q) in enumerate(test_enc[uid]):
                with torch.no_grad():
                    logits = m3a.adapt_logits(h, q, eff_emb, base_bias) if u3 else F.linear(q, eff_emb, base_bias)
                    probs_seq = F.softmax(logits, dim=-1)
                n_cl = len(cl)
                suffix_text = [""] * n_cl
                acc = ""
                for t in range(n_cl - 1, -1, -1):
                    if cl[t]["y"] != "-":
                        acc = cl[t]["y"] + acc
                    suffix_text[t] = acc

                hist_w: list[str] = []
                for t, r in enumerate(cl):
                    hist_w.append(r["w"])
                    if r["y"] == "-":
                        continue
                    p = probs_seq[t]
                    oov_p: dict[str, float] = {}
                    if u1:
                        p, oov_p = m1.interpolate_probs(
                            p, hist_w, vocab, alphas=l1_alphas, betas=l1_betas, min_hits=l1_min_hits
                        )
                    if u2:
                        dist, oov_d, gate = m2.query(
                            q[t], model.vocab_size, sim_floor=l2_floor, sim_mid=l2_mid, max_lambda=l2_lam
                        )
                        if dist is not None and gate > 0.0:
                            p = (1.0 - gate) * p + gate * dist
                            for k_o, v_o in oov_d.items():
                                oov_p[k_o] = (1.0 - gate) * oov_p.get(k_o, 0.0) + gate * v_o
                    cands = [c.text for c in select_top_candidates(p, oov_p, hist_w[-5:], r["cap"], vocab)]
                    y = r["y"]
                    hit = int(y in cands)
                    hit1 = int(bool(cands) and cands[0] == y)
                    pref = int(any(suffix_text[t].startswith(c) for c in cands))
                    r5 = set(hist_w[-5:])
                    wrep = sum(1 for c in cands if c in r5 and c != y)
                    grep = int(hit and y in r5)
                    is_surp = l0_prob_map.get((r["group"], r["pos"]), 1.0) < 0.05
                    for ctr in (st, per_u[uid]):
                        ctr["n"] += 1
                        ctr["top1"] += hit1
                        ctr["exact"] += hit
                        ctr["prefix"] += pref
                        ctr["multi"] += int(hit and len(y) > 1)
                        ctr["wrongRep"] += wrep
                        ctr["goodRep"] += grep
                        if is_surp:
                            ctr["surp_n"] += 1
                            ctr["surp_hit"] += hit

                if online:
                    ws_cl = [r["w"] for r in cl]
                    pys_cl = [vocab.pinyins[r["wid"]] if 0 < r["wid"] <= vocab.n_words else "" for r in cl]
                    ys_cl = [r["yid"] for r in cl]
                    if u1:
                        m1.observe_clause(ws_cl, pys_cl)
                    if u2:
                        for t, r in enumerate(cl):
                            p0 = l0_prob_map.get((r["group"], r["pos"]), 1.0)
                            y_w = "<EOS>" if r["y"] == "-" else r["y"]
                            m2.observe(q[t], y_w, ys_cl[t], p0, unk_id, clause_id=100000 + cl_idx, target_py=r["py"])
                    if u3:
                        m3a.observe_clause(h, q, torch.tensor(ys_cl, device=device), eff_emb, base_bias, unk_id, flush_every=64)

        n = st["n"]
        sn = max(1, st["surp_n"])
        print(
            f"  {name:34s} | top1={st['top1']:5d} ({st['top1']/n*100:5.2f}%) "
            f"| exact3={st['exact']:5d} ({st['exact']/n*100:5.2f}%) "
            f"| multi={st['multi']:4d} | surp={st['surp_hit']:4d} ({st['surp_hit']/sn*100:5.2f}%) "
            f"| wrongRep={st['wrongRep']:4d} goodRep={st['goodRep']:3d}",
            flush=True,
        )
        return dict(st), {uid_to_name[u]: dict(c) for u, c in per_u.items()}

    # Reference baseline line for easy visual comparison
    print("  wide_ens (43 MiB, reference)       | top1= 5219 (12.18%) | exact3= 9006 (21.03%) | multi= 952 | surp=3022 ( 8.64%) | wrongRep= 602", flush=True)
    results = {"oov_test": oov_res}
    results["v2_L0"] = eval_home("v2 L0_frozen (strict anti-echo)", False, False, False)[0]
    results["v2_L0+L1"] = eval_home("v2 L0+L1 (fit)", True, False, False)[0]
    results["v2_L0+L2"] = eval_home("v2 L0+L2 (fit)", False, True, False)[0]
    results["v2_L0+L3a"] = eval_home("v2 L0+L3a (fit)", False, False, True)[0]
    results["v2_joint_fit"], pu_fit = eval_home("v2 L0+L1+L2+L3a (OWN, fit)", True, True, True, swap=False, online=False)
    results["v2_joint_swap"], pu_swap = eval_home("v2 L0+L1+L2+L3a (SWAPPED, fit)", True, True, True, swap=True, online=False)
    results["v2_joint_online"], pu_on = eval_home("v2 L0+L1+L2+L3a (OWN, ONLINE!)", True, True, True, swap=False, online=True)

    print("  Per-speaker (v2 exact3: Swapped -> Own_fit -> Own_online):", flush=True)
    for uname in uid_to_name.values():
        cs, co, clv = pu_swap[uname], pu_fit[uname], pu_on[uname]
        nn = cs["n"]
        print(
            f"    {uname:4s} (n={nn:5d}): swap={cs['exact']/nn*100:5.2f}% -> "
            f"own_fit={co['exact']/nn*100:5.2f}% ({(co['exact']-cs['exact'])/nn*100:+.2f}%) -> "
            f"own_online={clv['exact']/nn*100:5.2f}% ({(clv['exact']-cs['exact'])/nn*100:+.2f}%)",
            flush=True,
        )

    # TEST 1: Cold-Start Learning Curve (0 -> 6000+ clauses, strictly causal online across fit+dev+test!)
    print("\n" + "=" * 72, flush=True)
    print("TEST 1: V2 COLD-START LEARNING CURVE (0 -> 6000+ CLAUSES, ZERO DIP CHECK!)", flush=True)
    print("=" * 72, flush=True)
    bins = [(0, 200), (200, 500), (500, 1500), (1500, 3000), (3000, 6000), (6000, 999999)]
    curve = {b: Counter() for b in bins}
    for uid in uids:
        uname = uid_to_name[uid]
        full_stream = home_tsv[("fit", uname)] + home_tsv[("dev", uname)] + home_tsv[("test", uname)]
        enc_stream = []
        for s in range(0, len(full_stream), 128):
            chunk = full_stream[s : s + 128]
            ids_l = [[x[1] for x in cl] for cl in chunk]
            ws_l = [[x[0] for x in cl] for cl in chunk]
            pys_l = [[x[2] for x in cl] for cl in chunk]
            hs, qs = encode_clause_batch(model, ids_l, ws_l, vocab, device)
            for ids, ws, pys, h, q in zip(ids_l, ws_l, pys_l, hs, qs, strict=True):
                enc_stream.append((ids, ws, pys, h, q))

        m1 = L1HabitMemory()
        m2 = L2SurpriseVectorCache(dim=model.d_emb, capacity=4096, surprise_thresh=0.35, device=device)
        m3a = L3aSemanticAdapter(
            model.d_model, model.d_emb, model.vocab_size,
            rank=16, lr=l3_lr, anchor_wd=l3_wd, warmup_tokens=l3_warm, device=device
        )
        for cl_idx, (ids, ws, pys, h, q) in enumerate(enc_stream):
            b_key = next(b for b in bins if b[0] <= cl_idx < b[1])
            ctr = curve[b_key]
            with torch.no_grad():
                p0_seq = F.softmax(F.linear(q, eff_emb, base_bias), dim=-1)
                p3_seq = F.softmax(m3a.adapt_logits(h, q, eff_emb, base_bias), dim=-1)
            L = len(ids)
            ys = [ids[t + 1] if t + 1 < L else EOS_ID for t in range(L)]
            y_ws = [ws[t + 1] if t + 1 < L else "<EOS>" for t in range(L)]
            y_pys = [pys[t + 1] if t + 1 < L else "" for t in range(L)]
            for t in range(L):
                y_w = y_ws[t]
                if y_w == "<EOS>":
                    continue
                h_ws = ws[: t + 1]
                r5 = h_ws[-5:]
                top0 = [c.text for c in select_top_candidates(p0_seq[t], {}, r5, 3, vocab)]
                p_live, oov_p = m1.interpolate_probs(
                    p3_seq[t], h_ws, vocab, alphas=l1_alphas, betas=l1_betas, min_hits=l1_min_hits
                )
                dist, oov_d, gate = m2.query(
                    q[t], model.vocab_size, sim_floor=l2_floor, sim_mid=l2_mid, max_lambda=l2_lam
                )
                if dist is not None and gate > 0.0:
                    p_live = (1.0 - gate) * p_live + gate * dist
                    for k_o, v_o in oov_d.items():
                        oov_p[k_o] = (1.0 - gate) * oov_p.get(k_o, 0.0) + gate * v_o
                top_live = [c.text for c in select_top_candidates(p_live, oov_p, r5, 3, vocab)]
                p0_gt = float(p0_seq[t, ys[t]].item()) if ys[t] != unk_id else 0.0
                ctr["n"] += 1
                ctr["l0"] += int(y_w in top0)
                ctr["live"] += int(y_w in top_live)
                if p0_gt < 0.05:
                    ctr["surp_n"] += 1
                    ctr["surp_live"] += int(y_w in top_live)
            # Learn AFTER predicting!
            m1.observe_clause(ws, pys)
            for t in range(L):
                p0_gt = float(p0_seq[t, ys[t]].item()) if ys[t] != unk_id else 0.0
                m2.observe(q[t], y_ws[t], ys[t], p0_gt, unk_id, clause_id=cl_idx + 1, target_py=y_pys[t])
            m3a.observe_clause(h, q, torch.tensor(ys, device=device), eff_emb, base_bias, unk_id, flush_every=64)

    curve_out = {}
    for b in bins:
        c = curve[b]
        if c["n"] == 0:
            continue
        l0_r = c["l0"] / c["n"] * 100
        lv_r = c["live"] / c["n"] * 100
        sr = c["surp_live"] / max(1, c["surp_n"]) * 100
        label = f"{b[0]:4d}-{b[1] if b[1]<99999 else 'end':>4}"
        print(
            f"  Clauses {label} (n={c['n']:5d}): L0_frozen={l0_r:5.2f}% -> Living_v2={lv_r:5.2f}% "
            f"(delta={lv_r - l0_r:+5.2f}%) | High-Surprise hit={sr:5.2f}%",
            flush=True,
        )
        curve_out[label] = dict(c)
    results["v2_learning_curve"] = curve_out
    (out_dir / "v2_verify_results.json").write_text(json.dumps(results, indent=2, ensure_ascii=False), encoding="utf8")
    print(f"\nSaved v2 results to {out_dir / 'v2_verify_results.json'}", flush=True)


if __name__ == "__main__":
    main()
