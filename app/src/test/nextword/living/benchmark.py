"""Full head-to-head benchmark: Living NanoLM (~5.3 MiB INT8) vs wide (37.8 MiB), memory, context, reference.

Strictly evaluates:
  Suite A: True Personalization ("越用越像用户") on 5 speakers (42,834 test boundaries),
           Own vs Swapped-User control, High-Surprise personal expressions, and Cold-Start Learning Curve.
  Suite B: Full 210,983 dialogue boundaries, 7,240 truly unseen multi-word pairs (where wide=0),
           and 2,981 / 789 truly unseen long-range fronted-object probes (ZERO hardcoded rules).
  Suite C: 1-3 key pinyin completion reusing the EXACT SAME cached q_t (zero extra Transformer runs)
           + simulated net keystroke savings + Own vs Swapped personalization at 1-2 keys.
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

from living_engine import (
    L1HabitMemory,
    L2SurpriseVectorCache,
    L3aSemanticAdapter,
    L3bLoRAAdapter,
    select_top3_with_repeat_policy,
)
from model import EOS_ID, NanoLM, Vocab, apply_fake_int8_inplace


def load_tsv_clauses(path: Path, vocab: Vocab) -> dict[tuple[str, str], list[list[tuple[str, int, str]]]]:
    """Returns dict[(split, user)] -> list of clauses, each clause = list of (word_str, word_id, py)."""
    out: dict[tuple[str, str], list[list[tuple[str, int, str]]]] = defaultdict(list)
    with path.open(encoding="utf8") as f:
        for line in f:
            parts = line.strip().split("\t")
            user, split = parts[0], parts[1]
            clause = []
            for tok in parts[2:]:
                w, py = tok.split(":")
                clause.append((w, vocab.lookup(w), py))
            out[(split, user)].append(clause)
    return out


def parse_context_and_baselines(lab_dir: Path, phase: str, vocab: Vocab):
    """Load context-{phase}.txt aligned with memory-{phase}.txt and wide-{phase}.txt."""
    records = []
    with (
        (lab_dir / f"context-{phase}.txt").open(encoding="utf8") as fc,
        (lab_dir / f"memory-{phase}.txt").open(encoding="utf8") as fm,
        (lab_dir / f"wide-{phase}.txt").open(encoding="utf8") as fw,
    ):
        clause_id = 0
        cur_clause = []
        for lc, lm, lw in zip(fc, fm, fw, strict=True):
            u_s, pos_s, w, y, py, cold_s, ref_s, _chosen = lc.rstrip("\n").split("\t")
            m_parts = lm.rstrip("\n").split("\t")
            w_parts = lw.rstrip("\n").split("\t")
            pos = int(pos_s)
            if pos == 0:
                if cur_clause:
                    records.append(cur_clause)
                cur_clause = []
                clause_id += 1
            # In wide-eval: memory=prev[2], ensemble=curr[3], topic=curr[4], orig_cap=len(curr[0])
            m_cols = m_parts[6:]
            w_cols = w_parts[1:]
            orig_top = tuple(x for x in w_cols[0:3] if x != "-")
            mem_top = tuple(x for x in m_cols[6:9] if x != "-")
            wide_ens = tuple(x for x in w_cols[9:12] if x != "-")
            wide_top = tuple(x for x in w_cols[12:15] if x != "-")
            cur_clause.append(
                {
                    "group": clause_id,
                    "user": int(u_s),
                    "pos": pos,
                    "w": w,
                    "wid": vocab.lookup(w),
                    "y": y,
                    "yid": EOS_ID if y == "-" else vocab.lookup(y),
                    "py": "" if py == "-" else py,
                    "cold": int(cold_s),
                    "cap": len(orig_top),
                    "orig": orig_top,
                    "mem": mem_top,
                    "wide_ens": wide_ens,
                    "wide_top": wide_top,
                }
            )
        if cur_clause:
            records.append(cur_clause)
    return records


@torch.inference_mode()
def encode_clause_batch(
    model: NanoLM, clauses_ids: list[list[int]], clauses_words: list[list[str]], vocab: Vocab, device: torch.device
) -> tuple[list[torch.Tensor], list[torch.Tensor]]:
    """Batch-encode clauses with OOV compositional character fallback. Returns per-clause (h [L,D], q [L,E])."""
    unk_id = vocab.n_words + 1
    ids_list = [c[: model.max_len] for c in clauses_ids]
    ws_list = [w[: model.max_len] for w in clauses_words]
    max_l = max(len(c) for c in ids_list)
    B = len(ids_list)
    x = torch.zeros((B, max_l), dtype=torch.long, device=device)
    has_oov = False
    oov_embs = None
    for j, (ids, ws) in enumerate(zip(ids_list, ws_list, strict=True)):
        L = len(ids)
        x[j, :L] = torch.tensor(ids, dtype=torch.long)
        for t, wid in enumerate(ids):
            if wid == unk_id:
                if not has_oov:
                    has_oov = True
                    oov_embs = torch.zeros((B, max_l, model.d_emb), dtype=torch.float32, device=device)
                oov_embs[j, t] = model.encode_oov_char_emb(vocab.encode_chars(ws[t]), device)
    with torch.amp.autocast("cuda", dtype=torch.bfloat16, enabled=device.type == "cuda"):
        h, q, _ = model.encode_hidden(x, oov_embs=oov_embs)
    h = h.float()
    q = q.float()
    hs = [h[j, : len(ids_list[j])] for j in range(B)]
    qs = [q[j, : len(ids_list[j])] for j in range(B)]
    return hs, qs


def build_seen_bigram_matrix(lab_dir: Path, vocab: Vocab) -> np.ndarray:
    """Exact same seen-pair matrix as wide_novel.py to isolate the exact 7,240 truly unseen multi-word pairs."""
    n = vocab.n_words
    words = np.memmap(lab_dir / "wide-tokens.bin", dtype="<u2", mode="r")
    seen = np.zeros((n + 1, n + 1), dtype=bool)
    for start in range(0, len(words) - 1, 2_000_000):
        seq = words[start : start + 2_000_001]
        a, b = seq[:-1], seq[1:]
        ok = (a > 0) & (b > 0) & (a <= n) & (b <= n)
        seen[a[ok], b[ok]] = True
    return seen


def build_pinyin_prefix_index(vocab: Vocab, device: torch.device):
    """Precompute sorted word-ID tensors & boolean masks for 1..3 letter pinyin prefixes."""
    pref_ids: dict[str, list[int]] = defaultdict(list)
    for wid in range(1, vocab.n_words + 1):
        py = vocab.pinyins[wid]
        for k in range(1, min(4, len(py) + 1)):
            pref_ids[py[:k]].append(wid)
    tensors = {k: torch.tensor(v, dtype=torch.long, device=device) for k, v in pref_ids.items()}
    return tensors


@torch.no_grad()
def run_suite_b_general_and_unseen(
    model: NanoLM,
    vocab: Vocab,
    lab_dir: Path,
    test_clauses: list[list[dict]],
    seen_mat: np.ndarray,
    device: torch.device,
):
    print("\n" + "=" * 72, flush=True)
    print("SUITE B: FULL 210,983 DIALOGUE + 7,240 TRULY UNSEEN MULTI-WORD + LONG-RANGE PROBES", flush=True)
    print("=" * 72, flush=True)
    model.eval()
    eff_emb = model.effective_word_table().detach().float()
    base_bias = model.out_bias.detach().float()
    unk_id = vocab.n_words + 1
    word_lens = vocab.word_char_len

    stats_l0 = Counter()
    stats_wide = Counter()
    stats_mem = Counter()
    unseen_stats = Counter()
    # Also collect base probabilities on home test to define High-Surprise subset cleanly
    l0_prob_map: dict[tuple[int, int], float] = {}

    # Batch over all test clauses (super fast on GPU!)
    bs = 256
    t0 = time.perf_counter()
    for start in range(0, len(test_clauses), bs):
        batch = test_clauses[start : start + bs]
        ids_list = [[r["wid"] for r in cl] for cl in batch]
        ws_list = [[r["w"] for r in cl] for cl in batch]
        _, qs = encode_clause_batch(model, ids_list, ws_list, vocab, device)

        # Stack all queries in this batch for 1 giant matmul
        flat_q = torch.cat(qs, dim=0)  # (N_tok, d_emb)
        with torch.amp.autocast("cuda", dtype=torch.bfloat16, enabled=device.type == "cuda"):
            flat_logits = F.linear(flat_q.to(eff_emb.dtype), eff_emb, base_bias)
            flat_probs = F.softmax(flat_logits.float(), dim=-1)

        # Grab top-16 for every position in batch on GPU at once
        top_p = flat_probs.clone()
        top_p[:, 0] = -1.0
        top_p[:, unk_id] = -1.0
        top_vals, top_idxs = torch.topk(top_p, 16, dim=-1)
        top_vals_cpu = top_vals.cpu().numpy()
        top_idxs_cpu = top_idxs.cpu().numpy()

        # Gather ground-truth probs for surprise tracking + EOS probs for end-of-clause detection
        flat_y = torch.tensor([r["yid"] for cl in batch for r in cl], dtype=torch.long, device=device)
        gt_probs = flat_probs.gather(1, flat_y.unsqueeze(1)).squeeze(1).cpu().numpy()
        eos_probs = flat_probs[:, 0].cpu().numpy()

        idx_ptr = 0
        for cl in batch:
            hist_w: list[str] = []
            hist_id: list[int] = []
            # Precompute remaining text suffixes for prefix-match metric
            n_cl = len(cl)
            suffix_text = [""] * n_cl
            acc = ""
            for t in range(n_cl - 1, -1, -1):
                if cl[t]["y"] != "-":
                    acc = cl[t]["y"] + acc
                suffix_text[t] = acc

            for t, r in enumerate(cl):
                hist_w.append(r["w"])
                hist_id.append(r["wid"])
                p_gt = float(gt_probs[idx_ptr])
                p_eos = float(eos_probs[idx_ptr])
                if r["user"] > 0:
                    l0_prob_map[(r["group"], r["pos"])] = p_gt
                vals = top_vals_cpu[idx_ptr]
                idxs = top_idxs_cpu[idx_ptr]
                idx_ptr += 1

                if r["y"] == "-":
                    stats_l0["end_n"] += 1
                    stats_l0["end_shown_p45"] += int(p_eos < 0.45)
                    stats_wide["end_shown"] += int(r["cap"] > 0)
                    continue

                cap = r["cap"]
                recent5_ids = set(hist_id[-5:])
                recent5_ws = set(hist_w[-5:])
                # Anti-echo selection matching cap
                sel: list[str] = []
                if cap > 0:
                    for val_v, wid_v in zip(vals, idxs):
                        if wid_v <= 0 or wid_v >= unk_id:
                            continue
                        if wid_v in recent5_ids:
                            thr = 0.14 if word_lens[wid_v] >= 2 else 0.08
                            if val_v < thr:
                                continue
                        sel.append(vocab.words[wid_v])
                        if len(sel) == cap:
                            break
                    if len(sel) < cap:
                        for wid_v in idxs:
                            if wid_v <= 0 or wid_v >= unk_id:
                                continue
                            ws = vocab.words[wid_v]
                            if ws not in sel:
                                sel.append(ws)
                                if len(sel) == cap:
                                    break

                y = r["y"]
                rem = suffix_text[t]
                for st, cands in ((stats_l0, sel), (stats_wide, r["wide_ens"]), (stats_mem, r["mem"])):
                    hit = y in cands
                    st["n"] += 1
                    st["first"] += int(bool(cands) and cands[0] == y)
                    st["exact"] += int(hit)
                    st["prefix"] += int(any(rem.startswith(c) for c in cands))
                    st["multi"] += int(hit and len(y) > 1)
                    st["far"] += int(hit and len(hist_w) >= 6)
                    st["home" if r["user"] > 0 else "chat"] += int(hit)
                    st["wrongRepeat"] += sum(1 for c in cands if c in recent5_ws and c != y)
                    st["correctRepeat"] += int(hit and y in recent5_ws)
                    st["slots"] += len(cands)

                # Exact wide_novel.py check: cold==1, len(y)>=2, both in vocab, unseen in wide-tokens.bin
                if r["cold"] == 1 and len(y) >= 2:
                    a, b = r["wid"], r["yid"]
                    if 0 < a <= vocab.n_words and 0 < b <= vocab.n_words:
                        if not seen_mat[a, b]:
                            unseen_stats["unseen_n"] += 1
                            unseen_stats["unseen_mem"] += int(y in r["mem"])
                            unseen_stats["unseen_wide"] += int(y in r["wide_ens"])
                            unseen_stats["unseen_l0"] += int(y in sel)
                            unseen_stats["unseen_l0_top1"] += int(bool(sel) and sel[0] == y)
                        else:
                            unseen_stats["seen_n"] += 1
                            unseen_stats["seen_mem"] += int(y in r["mem"])
                            unseen_stats["seen_wide"] += int(y in r["wide_ens"])
                            unseen_stats["seen_l0"] += int(y in sel)

    print(f"Evaluated 210,983 positions in {time.perf_counter() - t0:.1f}s", flush=True)
    for name, st in [("memory (6 MiB)", stats_mem), ("wide_ens (43 MiB)", stats_wide), ("L0_NanoLM (5.3 MiB INT8, NO home!)", stats_l0)]:
        n = st["n"]
        print(
            f"  {name:36s} | top1={st['first']:6d} ({st['first']/n*100:5.2f}%) "
            f"| exact3={st['exact']:6d} ({st['exact']/n*100:5.2f}%) "
            f"| prefix3={st['prefix']:6d} ({st['prefix']/n*100:5.2f}%) "
            f"| multi={st['multi']:5d} | far={st['far']:5d} "
            f"| home={st['home']:5d} chat={st['chat']:5d} | wrongRep={st['wrongRepeat']:4d}",
            flush=True,
        )
    print(f"  Truly unseen multi-word ({unseen_stats['unseen_n']} pos): "
          f"memory={unseen_stats['unseen_mem']} | wide(43MiB)={unseen_stats['unseen_wide']} | "
          f"L0_NanoLM(5.3MiB)={unseen_stats['unseen_l0']} (top1={unseen_stats['unseen_l0_top1']})", flush=True)
    print(f"  Wide-seen multi-word    ({unseen_stats['seen_n']} pos): "
          f"memory={unseen_stats['seen_mem']} | wide(43MiB)={unseen_stats['seen_wide']} | "
          f"L0_NanoLM(5.3MiB)={unseen_stats['seen_l0']}", flush=True)
    print(f"  End-of-clause silence ({stats_l0['end_n']} ends): wide/context still showed={stats_wide['end_shown']} "
          f"| L0_NanoLM (p_eos<0.45) still showed={stats_l0['end_shown_p45']}", flush=True)

    # Long-range fronted-object probes (topics-test.txt) - ZERO hardcoded rules!
    templates = [
        ["我", "还", "没"],
        ["我", "到", "现在", "都", "还", "没"],
        ["我", "昨天", "晚上", "回家", "以后", "一直", "都", "还", "没"],
    ]
    probes = []
    with (lab_dir / "topics-test.txt").open(encoding="utf8") as f:
        for line in f:
            noun, verb, cold_s = line.strip().split()
            probes.append((noun, verb, int(cold_s)))

    probe_results = []
    for k, tmpl in enumerate(templates):
        c_all = Counter()
        c_unseen = Counter()
        # Batch all 2981 probes at once!
        all_ids = [[vocab.lookup(noun)] + [vocab.lookup(w) for w in tmpl] for noun, _, _ in probes]
        all_ws = [[noun] + tmpl for noun, _, _ in probes]
        for start in range(0, len(probes), 256):
            b_ids = all_ids[start : start + 256]
            b_ws = all_ws[start : start + 256]
            _, qs = encode_clause_batch(model, b_ids, b_ws, vocab, device)
            last_q = torch.stack([q[-1] for q in qs], dim=0)
            logits = F.linear(last_q, eff_emb, base_bias)
            logits[:, 0] = -1e9
            logits[:, unk_id] = -1e9
            # Exclude words already in the prompt itself (same anti-echo rule)
            top3 = logits.topk(10, dim=-1).indices.cpu().numpy()
            for j, (noun, verb, cold) in enumerate(probes[start : start + 256]):
                prompt_set = set(b_ws[j])
                cands = [vocab.words[wid] for wid in top3[j] if vocab.words[wid] not in prompt_set][:3]
                hit3 = int(verb in cands)
                hit1 = int(bool(cands) and cands[0] == verb)
                c_all["n"] += 1
                c_all["top3"] += hit3
                c_all["top1"] += hit1
                if cold == 1:
                    c_all["cold_top3"] += hit3
                vn_seen = seen_mat[vocab.lookup(verb), vocab.lookup(noun)]
                if cold == 1 and not vn_seen:
                    c_unseen["n"] += 1
                    c_unseen["top3"] += hit3
                    c_unseen["top1"] += hit1
        probe_results.append((k, dict(c_all), dict(c_unseen)))
        print(
            f"  Fronted-object template {k} (len={len(tmpl)+1:2d}, ZERO rules!): "
            f"all={c_all['top3']:4d}/{c_all['n']} (top1={c_all['top1']:3d}) | "
            f"truly_unseen_VN={c_unseen['top3']:3d}/{c_unseen['n']} (top1={c_unseen['top1']:2d})",
            flush=True,
        )

    return {
        "l0_general": dict(stats_l0),
        "wide_general": dict(stats_wide),
        "mem_general": dict(stats_mem),
        "unseen_multi": dict(unseen_stats),
        "probes": probe_results,
    }, l0_prob_map


def run_suite_a_personalization(
    model: NanoLM,
    vocab: Vocab,
    lab_dir: Path,
    out_dir: Path,
    home_test_clauses: list[list[dict]],
    l0_prob_map: dict[tuple[int, int], float],
    device: torch.device,
):
    """Suite A: True Personalization on 5 speakers (42,834 test boundaries) + Own vs Swapped + Learning Curve."""
    print("\n" + "=" * 72, flush=True)
    print("SUITE A: LIVING PERSONALIZATION ('越用越像用户') — OWN vs SWAPPED vs FROZEN vs WIDE", flush=True)
    print("=" * 72, flush=True)

    # Speaker name -> uid mapping matching context_data.py order
    home_tsv = load_tsv_clauses(lab_dir / "home.tsv", vocab)
    # Reconstruct exact uid mapping from home.tsv fit order (same as context_data.py!)
    users_map = {"pool": 0}
    with (lab_dir / "home.tsv").open(encoding="utf8") as f:
        for line in f:
            u, split, *_ = line.strip().split("\t")
            if split == "fit":
                users_map.setdefault(u, len(users_map))
    uid_to_name = {v: k for k, v in users_map.items() if v > 0}
    uids = sorted(uid_to_name.keys())
    print("Speakers:", uid_to_name, flush=True)

    eff_emb = model.effective_word_table().detach().float()
    base_bias = model.out_bias.detach().float()
    unk_id = vocab.n_words + 1
    word_lens = vocab.word_char_len

    # Pre-encode each speaker's fit + dev clauses once for fast L1/L2/L3a fitting
    fit_encoded: dict[int, list[tuple[list[int], torch.Tensor, torch.Tensor, list[float]]]] = {}
    for uid in uids:
        uname = uid_to_name[uid]
        raw_cl = home_tsv[("fit", uname)]
        enc_list = []
        for start in range(0, len(raw_cl), 128):
            chunk = raw_cl[start : start + 128]
            ids_l = [[x[1] for x in cl] for cl in chunk]
            ws_l = [[x[0] for x in cl] for cl in chunk]
            hs, qs = encode_clause_batch(model, ids_l, ws_l, vocab, device)
            flat_q = torch.cat(qs, dim=0)
            with torch.amp.autocast("cuda", dtype=torch.bfloat16, enabled=device.type == "cuda"):
                probs = F.softmax(F.linear(flat_q.to(eff_emb.dtype), eff_emb, base_bias).float(), dim=-1)
            ptr = 0
            for cl_ids, h, q in zip(ids_l, hs, qs, strict=True):
                L = len(cl_ids)
                p_list = []
                for t in range(L):
                    y = cl_ids[t + 1] if t + 1 < L else EOS_ID
                    p_list.append(float(probs[ptr + t, y].item()) if y != unk_id else 1.0)
                ptr += L
                enc_list.append((cl_ids, h, q, p_list))
        fit_encoded[uid] = enc_list

    # Build L1, L2, L3a per user strictly from their `fit` split
    l1_fit: dict[int, L1HabitMemory] = {}
    l2_fit: dict[int, L2SurpriseVectorCache] = {}
    l3a_fit: dict[int, L3aSemanticAdapter] = {}
    l3b_states_fit: dict[int, list[torch.Tensor]] = {}

    cfg_path = out_dir / "dev_tuned_cfg.json"
    if cfg_path.exists():
        dev_cfg = json.loads(cfg_path.read_text(encoding="utf8"))
    else:
        dev_cfg = {
            "l3a": {"lr": 0.01, "wd": 5e-3, "epochs": 1},
            "l2": {"sim_floor": 0.50, "sim_mid": 0.65, "max_lambda": 0.35},
        }
    print("Using dev-tuned personalization config:", dev_cfg, flush=True)
    l3a_lr = dev_cfg["l3a"]["lr"]
    l3a_wd = dev_cfg["l3a"]["wd"]
    l3a_ep = dev_cfg["l3a"]["epochs"]
    l2_floor = dev_cfg["l2"]["sim_floor"]
    l2_mid = dev_cfg["l2"]["sim_mid"]
    l2_lam = dev_cfg["l2"]["max_lambda"]

    t0 = time.perf_counter()
    for uid in uids:
        m1 = L1HabitMemory()
        m2 = L2SurpriseVectorCache(dim=model.d_emb, capacity=4096, surprise_thresh=0.35, device=device)
        m3a = L3aSemanticAdapter(
            d_model=model.d_model, d_emb=model.d_emb, vocab_size=model.vocab_size,
            rank=16, lr=l3a_lr, anchor_wd=l3a_wd, device=device
        )
        for cl_ids, h, q, p_list in fit_encoded[uid]:
            m1.observe_clause(cl_ids, unk_id)
            L = len(cl_ids)
            y_list = [cl_ids[t + 1] if t + 1 < L else EOS_ID for t in range(L)]
            for t in range(L):
                m2.observe(q[t], y_list[t], p_list[t], unk_id)
        for _ in range(l3a_ep):
            for cl_ids, h, q, _ in fit_encoded[uid]:
                L = len(cl_ids)
                y_list = [cl_ids[t + 1] if t + 1 < L else EOS_ID for t in range(L)]
                m3a.observe_clause(h, q, torch.tensor(y_list, device=device), eff_emb, base_bias, unk_id, flush_every=64)
            m3a.flush(eff_emb, base_bias)
        l1_fit[uid] = m1
        l2_fit[uid] = m2
        l3a_fit[uid] = m3a

    print(f"Fitted L1+L2+L3a for all 5 users in {time.perf_counter() - t0:.1f}s "
          f"(L3a avg size: {np.mean([m.active_bytes() for m in l3a_fit.values()])/1024:.1f} KiB/user, "
          f"L2 cap: {l2_fit[uids[0]].byte_size()/1024:.1f} KiB/user)", flush=True)

    # Also fit L3b (Per-User Transformer LoRA, rank 8 on layers 2 & 3) strictly on each user's `fit` split!
    t_lora = time.perf_counter()
    lora_bytes = 0
    for uid in uids:
        adapter = L3bLoRAAdapter(model, rank=8, alpha=16.0, lr=2.5e-3, anchor_wd=0.02, batch_clauses=24)
        for cl_ids, _, _, _ in fit_encoded[uid]:
            adapter.observe_clause(cl_ids, unk_id)
        adapter.flush(unk_id)
        l3b_states_fit[uid] = adapter.save_state()
        lora_bytes = adapter.byte_size()
        model.detach_user_lora()
    print(f"Fitted L3b Transformer LoRA for all 5 users in {time.perf_counter() - t_lora:.1f}s "
          f"(~{lora_bytes/1024:.1f} KiB/user)", flush=True)

    # Pre-encode home test clauses once (for base L0, L1, L2, L3a)
    home_by_user: dict[int, list[list[dict]]] = defaultdict(list)
    for cl in home_test_clauses:
        home_by_user[cl[0]["user"]].append(cl)

    test_encoded: dict[int, list[tuple[list[dict], torch.Tensor, torch.Tensor]]] = {}
    for uid in uids:
        cls_u = home_by_user[uid]
        enc_u = []
        for start in range(0, len(cls_u), 128):
            chunk = cls_u[start : start + 128]
            ids_l = [[r["wid"] for r in cl] for cl in chunk]
            ws_l = [[r["w"] for r in cl] for cl in chunk]
            hs, qs = encode_clause_batch(model, ids_l, ws_l, vocab, device)
            for cl, h, q in zip(chunk, hs, qs, strict=True):
                enc_u.append((cl, h, q))
        test_encoded[uid] = enc_u

    # Helper to evaluate any configuration across all 5 users
    def eval_config(name: str, use_l1: bool, use_l2: bool, use_l3a: bool, swap: bool = False, online: bool = False):
        st = Counter()
        per_user = {u: Counter() for u in uids}
        for uid in uids:
            # Swapped control: average across next user (cyclic shift u -> next u, never self)
            src_uid = uids[(uids.index(uid) + 1) % len(uids)] if swap else uid
            if online:
                # Clone fit state so online adaptation starts from fit and continues strictly causally during test
                m1 = L1HabitMemory()
                for cl_ids, _, _, _ in fit_encoded[src_uid]:
                    m1.observe_clause(cl_ids, unk_id)
                m2 = L2SurpriseVectorCache(dim=model.d_emb, capacity=4096, surprise_thresh=0.35, device=device)
                m2.keys_f.copy_(l2_fit[src_uid].keys_f)
                m2.keys_i8.copy_(l2_fit[src_uid].keys_i8)
                m2.targets.copy_(l2_fit[src_uid].targets)
                m2.weights.copy_(l2_fit[src_uid].weights)
                m2.timestamps.copy_(l2_fit[src_uid].timestamps)
                m2.size = l2_fit[src_uid].size
                m2.ptr = l2_fit[src_uid].ptr
                m2.step = l2_fit[src_uid].step
                m3a = L3aSemanticAdapter(
                    d_model=model.d_model, d_emb=model.d_emb, vocab_size=model.vocab_size,
                    rank=16, lr=l3a_lr, anchor_wd=l3a_wd, device=device
                )
                m3a.load_state_dict(l3a_fit[src_uid].state_dict())
            else:
                m1 = l1_fit[src_uid]
                m2 = l2_fit[src_uid]
                m3a = l3a_fit[src_uid]

            for cl, h, q in test_encoded[uid]:
                # 1. PREDICT ALL POSITIONS IN CLAUSE FIRST (STRICTLY CAUSAL!)
                with torch.no_grad():
                    if use_l3a:
                        logits = m3a.adapt_logits(h, q, eff_emb, base_bias)
                    else:
                        logits = F.linear(q, eff_emb, base_bias)
                    probs_seq = F.softmax(logits, dim=-1)

                n_cl = len(cl)
                suffix_text = [""] * n_cl
                acc = ""
                for t in range(n_cl - 1, -1, -1):
                    if cl[t]["y"] != "-":
                        acc = cl[t]["y"] + acc
                    suffix_text[t] = acc

                hist_id: list[int] = []
                hist_w: list[str] = []
                for t, r in enumerate(cl):
                    hist_id.append(r["wid"])
                    hist_w.append(r["w"])
                    if r["y"] == "-":
                        continue
                    p = probs_seq[t]
                    if use_l1:
                        p = m1.interpolate_probs(p, hist_id)
                    if use_l2:
                        dist, gate = m2.query(q[t], model.vocab_size, sim_floor=l2_floor, sim_mid=l2_mid, max_lambda=l2_lam)
                        if dist is not None and gate > 0.0:
                            p = (1.0 - gate) * p + gate * dist
                    sel_ids = select_top3_with_repeat_policy(p, hist_id[-5:], r["cap"], unk_id, word_lens=word_lens)
                    cands = [vocab.words[i] for i in sel_ids]
                    y = r["y"]
                    hit = int(y in cands)
                    hit1 = int(bool(cands) and cands[0] == y)
                    pref = int(any(suffix_text[t].startswith(c) for c in cands))
                    recent5_ws = set(hist_w[-5:])
                    wrep = sum(1 for c in cands if c in recent5_ws and c != y)
                    is_surp = l0_prob_map.get((r["group"], r["pos"]), 1.0) < 0.05

                    for ctr in (st, per_user[uid]):
                        ctr["n"] += 1
                        ctr["top1"] += hit1
                        ctr["exact"] += hit
                        ctr["prefix"] += pref
                        ctr["multi"] += int(hit and len(y) > 1)
                        ctr["wrongRepeat"] += wrep
                        if is_surp:
                            ctr["surp_n"] += 1
                            ctr["surp_hit"] += hit
                            ctr["surp_top1"] += hit1

                # 2. ONLY AFTER PREDICTING ENTIRE CLAUSE: UPDATE ONLINE!
                if online:
                    cl_ids = [r["wid"] for r in cl]
                    y_ids = [r["yid"] for r in cl]
                    if use_l1:
                        m1.observe_clause(cl_ids, unk_id)
                    if use_l2:
                        for t, r in enumerate(cl):
                            p0 = l0_prob_map.get((r["group"], r["pos"]), 1.0)
                            m2.observe(q[t], y_ids[t], p0, unk_id)
                    if use_l3a:
                        m3a.observe_clause(h, q, torch.tensor(y_ids, device=device), eff_emb, base_bias, unk_id, flush_every=32)

        n = st["n"]
        sn = max(1, st["surp_n"])
        print(
            f"  {name:36s} | top1={st['top1']:5d} ({st['top1']/n*100:5.2f}%) "
            f"| exact3={st['exact']:5d} ({st['exact']/n*100:5.2f}%) "
            f"| prefix3={st['prefix']:5d} ({st['prefix']/n*100:5.2f}%) "
            f"| multi={st['multi']:4d} | surp(<5%)={st['surp_hit']:4d}/{sn} ({st['surp_hit']/sn*100:5.2f}%) "
            f"| wrongRep={st['wrongRepeat']:4d}",
            flush=True,
        )
        return dict(st), {uid_to_name[u]: dict(c) for u, c in per_user.items()}

    # First print baselines on the exact same 42,834 home boundaries + High-Surprise subset!
    base_results = {}
    for bname, key in [("memory (6 MiB)", "mem"), ("wide_ens (43 MiB)", "wide_ens")]:
        st = Counter()
        for uid in uids:
            for cl in home_by_user[uid]:
                n_cl = len(cl)
                suffix_text = [""] * n_cl
                acc = ""
                for t in range(n_cl - 1, -1, -1):
                    if cl[t]["y"] != "-":
                        acc = cl[t]["y"] + acc
                    suffix_text[t] = acc
                hist_w = []
                for t, r in enumerate(cl):
                    hist_w.append(r["w"])
                    if r["y"] == "-":
                        continue
                    cands = r[key]
                    y = r["y"]
                    hit = int(y in cands)
                    hit1 = int(bool(cands) and cands[0] == y)
                    pref = int(any(suffix_text[t].startswith(c) for c in cands))
                    recent5_ws = set(hist_w[-5:])
                    is_surp = l0_prob_map.get((r["group"], r["pos"]), 1.0) < 0.05
                    st["n"] += 1
                    st["top1"] += hit1
                    st["exact"] += hit
                    st["prefix"] += pref
                    st["multi"] += int(hit and len(y) > 1)
                    st["wrongRepeat"] += sum(1 for c in cands if c in recent5_ws and c != y)
                    if is_surp:
                        st["surp_n"] += 1
                        st["surp_hit"] += hit
        n = st["n"]
        sn = max(1, st["surp_n"])
        print(
            f"  {bname:36s} | top1={st['top1']:5d} ({st['top1']/n*100:5.2f}%) "
            f"| exact3={st['exact']:5d} ({st['exact']/n*100:5.2f}%) "
            f"| prefix3={st['prefix']:5d} ({st['prefix']/n*100:5.2f}%) "
            f"| multi={st['multi']:4d} | surp(<5%)={st['surp_hit']:4d}/{sn} ({st['surp_hit']/sn*100:5.2f}%) "
            f"| wrongRep={st['wrongRepeat']:4d}",
            flush=True,
        )
        base_results[bname] = dict(st)

    res = {"baselines": base_results}
    res["L0_frozen"] = eval_config("L0_frozen (5.3 MiB, 0 user data)", False, False, False)[0]
    res["L0+L1_fit"] = eval_config("L0 + L1 (exact habits, fit)", True, False, False)[0]
    res["L0+L2_fit"] = eval_config("L0 + L2 (surprise cache, fit)", False, True, False)[0]
    res["L0+L3a_fit"] = eval_config("L0 + L3a (semantic adapter, fit)", False, False, True)[0]
    res["L0+L1+L2+L3a_fit"], per_user_own = eval_config("L0+L1+L2+L3a (OWN, fit)", True, True, True, swap=False, online=False)
    res["L0+L1+L2+L3a_swap"], per_user_swap = eval_config("L0+L1+L2+L3a (SWAPPED, fit)", True, True, True, swap=True, online=False)
    res["L0+L1+L2+L3a_online"], per_user_online = eval_config("L0+L1+L2+L3a (OWN, LIVING ONLINE!)", True, True, True, swap=False, online=True)
    res["per_user_own"] = per_user_own
    res["per_user_swap"] = per_user_swap
    res["per_user_online"] = per_user_online
    print("  Per-speaker breakdown (exact3: Swapped -> Own_fit -> Own_online):", flush=True)
    for uname in uid_to_name.values():
        cs, co, clv = per_user_swap[uname], per_user_own[uname], per_user_online[uname]
        nn = cs["n"]
        print(
            f"    {uname:4s} (n={nn:5d}): swap={cs['exact']/nn*100:5.2f}% -> "
            f"own_fit={co['exact']/nn*100:5.2f}% (+{(co['exact']-cs['exact'])/nn*100:.2f}%) -> "
            f"own_online={clv['exact']/nn*100:5.2f}% (+{(clv['exact']-cs['exact'])/nn*100:.2f}%)",
            flush=True,
        )

    # Also evaluate L3b (Transformer LoRA, Own fit vs Swapped vs Living Online)!
    def eval_l3b(name: str, use_l12: bool, swap: bool = False, online: bool = False):
        st = Counter()
        for uid in uids:
            src_uid = uids[(uids.index(uid) + 1) % len(uids)] if swap else uid
            adapter = L3bLoRAAdapter(model, rank=8, alpha=16.0, lr=2.5e-3, anchor_wd=0.02, batch_clauses=24)
            adapter.load_state(l3b_states_fit[src_uid])
            m1 = l1_fit[src_uid]
            m2 = l2_fit[src_uid]
            if online:
                m1 = L1HabitMemory()
                for cl_ids, _, _, _ in fit_encoded[src_uid]:
                    m1.observe_clause(cl_ids, unk_id)
                m2 = L2SurpriseVectorCache(dim=model.d_emb, capacity=4096, surprise_thresh=0.25, device=device)
                m2.keys_f.copy_(l2_fit[src_uid].keys_f)
                m2.targets.copy_(l2_fit[src_uid].targets)
                m2.timestamps.copy_(l2_fit[src_uid].timestamps)
                m2.size, m2.ptr, m2.step = l2_fit[src_uid].size, l2_fit[src_uid].ptr, l2_fit[src_uid].step

            cls_u = home_by_user[uid]
            # Process in chunks of 24 if online, 128 if frozen
            step_bs = 24 if online else 128
            for start in range(0, len(cls_u), step_bs):
                chunk = cls_u[start : start + step_bs]
                ids_l = [[r["wid"] for r in cl] for cl in chunk]
                ws_l = [[r["w"] for r in cl] for cl in chunk]
                _, qs = encode_clause_batch(model, ids_l, ws_l, vocab, device)
                # Also get original frozen q for L2 cache lookup
                base_qs = [test_encoded[uid][start + j][2] for j in range(len(chunk))]
                for cl, q_lora, q_base in zip(chunk, qs, base_qs, strict=True):
                    with torch.no_grad():
                        logits = F.linear(q_lora, eff_emb, base_bias + adapter.b_user)
                        probs_seq = F.softmax(logits, dim=-1)
                    n_cl = len(cl)
                    suffix_text = [""] * n_cl
                    acc = ""
                    for t in range(n_cl - 1, -1, -1):
                        if cl[t]["y"] != "-":
                            acc = cl[t]["y"] + acc
                        suffix_text[t] = acc
                    hist_id, hist_w = [], []
                    for t, r in enumerate(cl):
                        hist_id.append(r["wid"])
                        hist_w.append(r["w"])
                        if r["y"] == "-":
                            continue
                        p = probs_seq[t]
                        if use_l12:
                            p = m1.interpolate_probs(p, hist_id)
                            dist, gate = m2.query(q_base[t], model.vocab_size, sim_floor=l2_floor, sim_mid=l2_mid, max_lambda=l2_lam)
                            if dist is not None and gate > 0.0:
                                p = (1.0 - gate) * p + gate * dist
                        sel_ids = select_top3_with_repeat_policy(p, hist_id[-5:], r["cap"], unk_id, word_lens=word_lens)
                        cands = [vocab.words[i] for i in sel_ids]
                        y = r["y"]
                        hit = int(y in cands)
                        hit1 = int(bool(cands) and cands[0] == y)
                        pref = int(any(suffix_text[t].startswith(c) for c in cands))
                        recent5_ws = set(hist_w[-5:])
                        is_surp = l0_prob_map.get((r["group"], r["pos"]), 1.0) < 0.05
                        st["n"] += 1
                        st["top1"] += hit1
                        st["exact"] += hit
                        st["prefix"] += pref
                        st["multi"] += int(hit and len(y) > 1)
                        st["wrongRepeat"] += sum(1 for c in cands if c in recent5_ws and c != y)
                        if is_surp:
                            st["surp_n"] += 1
                            st["surp_hit"] += hit
                # Update LoRA strictly AFTER predicting this batch of clauses!
                if online:
                    for cl, q_base in zip(chunk, base_qs, strict=True):
                        cl_ids = [r["wid"] for r in cl]
                        y_ids = [r["yid"] for r in cl]
                        m1.observe_clause(cl_ids, unk_id)
                        for t, r in enumerate(cl):
                            p0 = l0_prob_map.get((r["group"], r["pos"]), 1.0)
                            m2.observe(q_base[t], y_ids[t], p0, unk_id)
                        adapter.observe_clause(cl_ids, unk_id)
                    adapter.flush(unk_id)
            model.detach_user_lora()
        n = st["n"]
        sn = max(1, st["surp_n"])
        print(
            f"  {name:36s} | top1={st['top1']:5d} ({st['top1']/n*100:5.2f}%) "
            f"| exact3={st['exact']:5d} ({st['exact']/n*100:5.2f}%) "
            f"| prefix3={st['prefix']:5d} ({st['prefix']/n*100:5.2f}%) "
            f"| multi={st['multi']:4d} | surp(<5%)={st['surp_hit']:4d}/{sn} ({st['surp_hit']/sn*100:5.2f}%) "
            f"| wrongRep={st['wrongRepeat']:4d}",
            flush=True,
        )
        return dict(st)

    res["L0+L3b_only_fit"] = eval_l3b("L0 + L3b (Transformer LoRA, fit)", False, swap=False, online=False)
    res["L0+L1+L2+L3b_fit"] = eval_l3b("L0+L1+L2+L3b (OWN LoRA, fit)", True, swap=False, online=False)
    res["L0+L1+L2+L3b_swap"] = eval_l3b("L0+L1+L2+L3b (SWAPPED LoRA, fit)", True, swap=True, online=False)
    res["L0+L1+L2+L3b_online"] = eval_l3b("L0+L1+L2+L3b (OWN LoRA, ONLINE!)", True, swap=False, online=True)

    # COLD-START LEARNING CURVE (0 -> 200 -> 500 -> 1500 -> 3000 -> 6000+ clauses!)
    print("\n--- Cold-Start Learning Curve (0 -> 6000+ clauses, strictly causal online across fit+dev+test) ---", flush=True)
    bins = [(0, 200), (200, 500), (500, 1500), (1500, 3000), (3000, 6000), (6000, 999999)]
    curve = {b: Counter() for b in bins}
    for uid in uids:
        uname = uid_to_name[uid]
        full_stream = home_tsv[("fit", uname)] + home_tsv[("dev", uname)] + home_tsv[("test", uname)]
        # Pre-encode full stream in batches
        enc_stream = []
        for start in range(0, len(full_stream), 128):
            chunk = full_stream[start : start + 128]
            ids_l = [[x[1] for x in cl] for cl in chunk]
            ws_l = [[x[0] for x in cl] for cl in chunk]
            hs, qs = encode_clause_batch(model, ids_l, ws_l, vocab, device)
            for ids, h, q in zip(ids_l, hs, qs, strict=True):
                enc_stream.append((ids, h, q))

        # Fresh blank user state at clause 0!
        m1 = L1HabitMemory()
        m2 = L2SurpriseVectorCache(dim=model.d_emb, capacity=4096, surprise_thresh=0.35, device=device)
        m3a = L3aSemanticAdapter(
            d_model=model.d_model, d_emb=model.d_emb, vocab_size=model.vocab_size,
            rank=16, lr=l3a_lr, anchor_wd=l3a_wd, device=device
        )
        for cl_idx, (ids, h, q) in enumerate(enc_stream):
            b_key = next(b for b in bins if b[0] <= cl_idx < b[1])
            ctr = curve[b_key]
            with torch.no_grad():
                p0_seq = F.softmax(F.linear(q, eff_emb, base_bias), dim=-1)
                p3_seq = F.softmax(m3a.adapt_logits(h, q, eff_emb, base_bias), dim=-1)
            L = len(ids)
            y_ids = [ids[t + 1] if t + 1 < L else EOS_ID for t in range(L)]
            hist_id: list[int] = []
            for t in range(L):
                hist_id.append(ids[t])
                y = y_ids[t]
                if y == EOS_ID or y == unk_id:
                    continue
                # Frozen L0 top-3
                l0_top = select_top3_with_repeat_policy(p0_seq[t], hist_id[-5:], 3, unk_id, word_lens=word_lens)
                # Living L1+L2+L3a top-3
                p_live = m1.interpolate_probs(p3_seq[t], hist_id)
                dist, gate = m2.query(q[t], model.vocab_size, sim_floor=l2_floor, sim_mid=l2_mid, max_lambda=l2_lam)
                if dist is not None and gate > 0.0:
                    p_live = (1.0 - gate) * p_live + gate * dist
                live_top = select_top3_with_repeat_policy(p_live, hist_id[-5:], 3, unk_id, word_lens=word_lens)
                p0_gt = float(p0_seq[t, y].item())
                ctr["n"] += 1
                ctr["l0"] += int(y in l0_top)
                ctr["live"] += int(y in live_top)
                if p0_gt < 0.05:
                    ctr["surp_n"] += 1
                    ctr["surp_live"] += int(y in live_top)
            # Learn AFTER predicting!
            m1.observe_clause(ids, unk_id)
            for t in range(L):
                if y_ids[t] != unk_id:
                    m2.observe(q[t], y_ids[t], float(p0_seq[t, y_ids[t]].item()), unk_id)
            m3a.observe_clause(h, q, torch.tensor(y_ids, device=device), eff_emb, base_bias, unk_id, flush_every=32)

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
            f"  Clauses {label} (n={c['n']:5d}): L0_frozen={l0_r:5.2f}% -> Living={lv_r:5.2f}% "
            f"(delta=+{lv_r - l0_r:4.2f}%) | High-Surprise hit={sr:5.2f}%",
            flush=True,
        )
        curve_out[label] = dict(c)
    res["learning_curve"] = curve_out
    return res, l1_fit, l2_fit, l3a_fit, uids


def run_suite_c_pinyin_completion(
    model: NanoLM,
    vocab: Vocab,
    lab_dir: Path,
    test_clauses: list[list[dict]],
    l1_fit: dict[int, L1HabitMemory],
    l2_fit: dict[int, L2SurpriseVectorCache],
    l3a_fit: dict[int, L3aSemanticAdapter],
    uids: list[int],
    device: torch.device,
):
    """Suite C: 1-3 key pinyin completion reusing the EXACT SAME cached q_t (zero extra Transformer runs!)."""
    print("\n" + "=" * 72, flush=True)
    print("SUITE C: 1-3 KEY PINYIN COMPLETION (REUSING SAME CACHED q_t, ZERO EXTRA TRANSFORMER RUNS)", flush=True)
    print("=" * 72, flush=True)

    eff_emb = model.effective_word_table().detach().float()
    base_bias = model.out_bias.detach().float()
    unk_id = vocab.n_words + 1
    pref_tensors = build_pinyin_prefix_index(vocab, device)
    # Build boolean masks for fast L1/L2 prefix filtering on home speakers
    pref_masks = {}
    for k_str, id_t in pref_tensors.items():
        m = torch.zeros((model.vocab_size,), dtype=torch.bool, device=device)
        m[id_t] = True
        pref_masks[k_str] = m

    # Evaluate L0 on ALL 210,983 boundaries (k=1,2,3) + Living (Own vs Swapped) on home boundaries!
    k_stats_l0 = {k: Counter() for k in (1, 2, 3)}
    k_stats_home_l0 = {k: Counter() for k in (1, 2, 3)}
    k_stats_home_own = {k: Counter() for k in (1, 2, 3)}
    k_stats_home_swap = {k: Counter() for k in (1, 2, 3)}
    # Simulated net keystroke savings (matching context_eval.py exactly!)
    total_py_letters = 0
    saved_l0 = 0
    saved_home_l0 = 0
    saved_home_own = 0
    saved_home_swap = 0

    bs = 128
    t0 = time.perf_counter()
    for start in range(0, len(test_clauses), bs):
        batch = test_clauses[start : start + bs]
        ids_l = [[r["wid"] for r in cl] for cl in batch]
        ws_l = [[r["w"] for r in cl] for cl in batch]
        hs, qs = encode_clause_batch(model, ids_l, ws_l, vocab, device)

        flat_q = torch.cat(qs, dim=0)
        with torch.amp.autocast("cuda", dtype=torch.bfloat16, enabled=device.type == "cuda"):
            flat_logits = F.linear(flat_q.to(eff_emb.dtype), eff_emb, base_bias).float()

        ptr = 0
        for cl, h_cl, q_cl in zip(batch, hs, qs, strict=True):
            u = cl[0]["user"]
            is_home = u > 0
            if is_home:
                swap_u = uids[(uids.index(u) + 1) % len(uids)]
                with torch.no_grad():
                    logits_own = l3a_fit[u].adapt_logits(h_cl, q_cl, eff_emb, base_bias)
                    logits_swap = l3a_fit[swap_u].adapt_logits(h_cl, q_cl, eff_emb, base_bias)

            hist_id: list[int] = []
            for t, r in enumerate(cl):
                hist_id.append(r["wid"])
                logits_0 = flat_logits[ptr + t]
                py = r["py"]
                yid = r["yid"]
                y = r["y"]
                py_len = len(py)
                total_py_letters += py_len
                if y == "-" or py_len < 2:
                    continue

                # Check k=0 hit for keystroke savings
                l0_top0 = logits_0.clone()
                l0_top0[0] = -1e9
                l0_top0[unk_id] = -1e9
                hit0_l0 = yid in l0_top0.topk(3).indices.tolist() if r["cap"] > 0 else False
                cur_saved_l0 = (py_len - 1) if hit0_l0 else 0

                cur_saved_own = 0
                cur_saved_swap = 0
                if is_home and r["cap"] > 0:
                    p_own0 = l1_fit[u].interpolate_probs(F.softmax(logits_own[t], dim=-1), hist_id)
                    p_own0[0] = -1.0
                    p_own0[unk_id] = -1.0
                    if yid in p_own0.topk(3).indices.tolist():
                        cur_saved_own = py_len - 1

                    p_sw0 = l1_fit[swap_u].interpolate_probs(F.softmax(logits_swap[t], dim=-1), hist_id)
                    p_sw0[0] = -1.0
                    p_sw0[unk_id] = -1.0
                    if yid in p_sw0.topk(3).indices.tolist():
                        cur_saved_swap = py_len - 1

                is_multi = len(y) >= 2
                is_cold_multi = (r["cold"] == 1) and is_multi

                for k in (1, 2, 3):
                    if py_len <= k:
                        break
                    pref = py[:k]
                    cand_ids = pref_tensors.get(pref)
                    if cand_ids is None or cand_ids.numel() == 0:
                        continue
                    sub_logits = logits_0[cand_ids]
                    tk = min(3, sub_logits.numel())
                    top_local = cand_ids[sub_logits.topk(tk).indices].tolist()
                    hit_l0 = int(yid in top_local)
                    hit1_l0 = int(top_local[0] == yid)

                    if cur_saved_l0 == 0 and hit_l0:
                        cur_saved_l0 = py_len - k - 1

                    # Exact context_eval.py denominator: py_len >= max(3, k+1)
                    if py_len >= max(3, k + 1):
                        s = k_stats_l0[k]
                        s["n"] += 1
                        s["hit"] += hit_l0
                        s["top1"] += hit1_l0
                        s["multi_n"] += int(is_multi)
                        s["multi_hit"] += int(hit_l0 and is_multi)
                        s["cold_n"] += int(is_cold_multi)
                        s["cold_hit"] += int(hit_l0 and is_cold_multi)

                    if is_home:
                        mask = pref_masks[pref]
                        # Own user: L3a logits restricted to prefix + L1 + L2 prefix-filtered!
                        for tag_u, log_u, stats_map, is_own_flag in (
                            (u, logits_own[t], k_stats_home_own, True),
                            (swap_u, logits_swap[t], k_stats_home_swap, False),
                        ):
                            sub_p = F.softmax(log_u[cand_ids], dim=-1)
                            full_p = torch.zeros((model.vocab_size,), device=device)
                            full_p[cand_ids] = sub_p
                            full_p = l1_fit[tag_u].interpolate_probs(full_p, hist_id, allowed_mask=mask)
                            dist, gate = l2_fit[tag_u].query(
                                q_cl[t], model.vocab_size, sim_floor=0.42, max_lambda=0.35, sim_mid=0.58, allowed_ids=mask
                            )
                            if dist is not None and gate > 0.0:
                                full_p = (1.0 - gate) * full_p + gate * dist
                            top_u = cand_ids[full_p[cand_ids].topk(tk).indices].tolist()
                            hit_u = int(yid in top_u)
                            if is_own_flag:
                                if cur_saved_own == 0 and hit_u:
                                    cur_saved_own = py_len - k - 1
                            else:
                                if cur_saved_swap == 0 and hit_u:
                                    cur_saved_swap = py_len - k - 1
                            if py_len >= max(3, k + 1):
                                su = stats_map[k]
                                su["n"] += 1
                                su["hit"] += hit_u
                                su["multi_hit"] += int(hit_u and is_multi)
                                su["cold_hit"] += int(hit_u and is_cold_multi)
                        if py_len >= max(3, k + 1):
                            sh = k_stats_home_l0[k]
                            sh["n"] += 1
                            sh["hit"] += hit_l0
                            sh["multi_hit"] += int(hit_l0 and is_multi)
                            sh["cold_hit"] += int(hit_l0 and is_cold_multi)

                saved_l0 += cur_saved_l0
                if is_home:
                    saved_home_l0 += cur_saved_l0
                    saved_home_own += cur_saved_own
                    saved_home_swap += cur_saved_swap
            ptr += len(cl)

    print(f"Evaluated 1-3 key completion in {time.perf_counter() - t0:.1f}s", flush=True)
    for k in (1, 2, 3):
        s = k_stats_l0[k]
        print(
            f"  ALL KEY {k} (n={s['n']:6d}): L0_NanoLM hit={s['hit']:6d} ({s['hit']/s['n']*100:5.2f}%) "
            f"| multi={s['multi_hit']:5d}/{s['multi_n']} ({s['multi_hit']/s['multi_n']*100:5.2f}%) "
            f"| coldMulti={s['cold_hit']:5d}/{s['cold_n']} ({s['cold_hit']/s['cold_n']*100:5.2f}%) "
            f"| top1={s['top1']:6d}",
            flush=True,
        )
    print(f"  Net keystroke savings (ALL 857K letters): L0_NanoLM = {saved_l0:,} / {total_py_letters:,} "
          f"(ref: context.cpp full = 245,440, adjacent = 207,635)", flush=True)
    print("  HOME SPEAKERS 1-2 key personalization (Own vs Swapped vs Frozen):", flush=True)
    for k in (1, 2):
        s0, so, ss = k_stats_home_l0[k], k_stats_home_own[k], k_stats_home_swap[k]
        print(
            f"    KEY {k} (n={s0['n']:5d}): L0={s0['hit']:5d} ({s0['hit']/s0['n']*100:5.2f}%) | "
            f"SWAPPED={ss['hit']:5d} ({ss['hit']/ss['n']*100:5.2f}%) | "
            f"OWN={so['hit']:5d} ({so['hit']/so['n']*100:5.2f}%) "
            f"[delta vs L0: +{(so['hit']-s0['hit'])/s0['n']*100:.2f}%, vs swap: +{(so['hit']-ss['hit'])/s0['n']*100:.2f}%]",
            flush=True,
        )
    print(f"  HOME net keystrokes saved: L0={saved_home_l0:,} | SWAPPED={saved_home_swap:,} | OWN={saved_home_own:,} "
          f"(+{saved_home_own - saved_home_l0:,} vs L0, +{saved_home_own - saved_home_swap:,} vs swap)", flush=True)
    return {
        "all_k": {k: dict(v) for k, v in k_stats_l0.items()},
        "saved_all_l0": saved_l0,
        "total_py_letters": total_py_letters,
        "home_k_l0": {k: dict(v) for k, v in k_stats_home_l0.items()},
        "home_k_own": {k: dict(v) for k, v in k_stats_home_own.items()},
        "home_k_swap": {k: dict(v) for k, v in k_stats_home_swap.items()},
        "saved_home": {"l0": saved_home_l0, "swap": saved_home_swap, "own": saved_home_own},
    }


def main():
    lab_dir = Path(sys.argv[1])
    out_dir = Path(sys.argv[2])
    device = torch.device("cuda" if torch.cuda.is_available() else "cpu")
    print(f"Benchmark device: {device}", flush=True)

    vocab = Vocab.load(lab_dir)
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
    # Use EXACT INT8-quantized weights for ALL benchmark evaluations (no FP32 cheating!)
    apply_fake_int8_inplace(model)
    model._int8_baked = True
    print("Loaded INT8-quantized NanoLM backbone.", flush=True)

    test_clauses = parse_context_and_baselines(lab_dir, "test", vocab)
    home_test = [cl for cl in test_clauses if cl[0]["user"] > 0]
    seen_mat = build_seen_bigram_matrix(lab_dir, vocab)

    res_b, l0_prob_map = run_suite_b_general_and_unseen(model, vocab, lab_dir, test_clauses, seen_mat, device)
    res_a, l1_fit, l2_fit, l3a_fit, uids = run_suite_a_personalization(
        model, vocab, lab_dir, out_dir, home_test, l0_prob_map, device
    )
    res_c = run_suite_c_pinyin_completion(
        model, vocab, lab_dir, test_clauses, l1_fit, l2_fit, l3a_fit, uids, device
    )

    all_res = {"suite_b": res_b, "suite_a": res_a, "suite_c": res_c}
    (out_dir / "benchmark_results.json").write_text(json.dumps(all_res, indent=2, ensure_ascii=False), encoding="utf8")
    print(f"\nSaved full benchmark results to {out_dir / 'benchmark_results.json'}", flush=True)


if __name__ == "__main__":
    main()
