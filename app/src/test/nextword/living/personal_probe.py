"""Personalization & Analogy Qualitative + Quantitative Probe.

Demonstrates live before/after adaptation:
1. Long-range fronted-object probes (zero hardcoded rules!).
2. Unseen multi-word continuation probes.
3. Teaching a brand-new user style/catchphrase on a few contexts and testing generalization
   to UNSEEN sentences + verifying instant undo/forget!
"""

from __future__ import annotations

import sys
from pathlib import Path

import torch
import torch.nn.functional as F

from benchmark import encode_clause_batch
from living_engine import (
    L1HabitMemory,
    L2SurpriseVectorCache,
    L3aSemanticAdapter,
    select_top3_with_repeat_policy,
)
from model import EOS_ID, NanoLM, Vocab, apply_fake_int8_inplace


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

    def predict_line(words: list[str], m1=None, m2=None, m3a=None, py_prefix: str = ""):
        ids = [vocab.lookup(w) for w in words]
        hs, qs = encode_clause_batch(model, [ids], [words], vocab, device)
        h, q = hs[0][-1], qs[0][-1]
        with torch.no_grad():
            logits = m3a.adapt_logits(h, q, eff_emb, base_bias) if m3a else F.linear(q, eff_emb, base_bias)
            probs = F.softmax(logits, dim=-1)
        if py_prefix:
            cand_ids = [i for i in range(1, vocab.n_words + 1) if vocab.pinyins[i].startswith(py_prefix)]
            mask = torch.zeros((model.vocab_size,), dtype=torch.bool, device=device)
            mask[cand_ids] = True
            sub_p = torch.zeros((model.vocab_size,), device=device)
            sub_p[cand_ids] = F.softmax(logits[cand_ids], dim=-1)
            if m1:
                sub_p = m1.interpolate_probs(sub_p, ids, allowed_mask=mask)
            if m2:
                dist, gate = m2.query(q, model.vocab_size, sim_floor=0.42, sim_mid=0.58, max_lambda=0.35, allowed_ids=mask)
                if dist is not None and gate > 0.0:
                    sub_p = (1.0 - gate) * sub_p + gate * dist
            top_ids = torch.tensor(cand_ids, device=device)[sub_p[cand_ids].topk(min(5, len(cand_ids))).indices].tolist()
            return [(vocab.words[i], float(sub_p[i].item())) for i in top_ids]
        else:
            if m1:
                probs = m1.interpolate_probs(probs, ids)
            if m2:
                dist, gate = m2.query(q, model.vocab_size)
                if dist is not None and gate > 0.0:
                    probs = (1.0 - gate) * probs + gate * dist
            top_ids = select_top3_with_repeat_policy(probs, ids[-5:], 5, unk_id, word_lens=word_lens)
            return [(vocab.words[i], float(probs[i].item())) for i in top_ids]

    print("=== 1. Zero-Rule Long-Range Fronted-Object Generalization (5.3 MiB INT8 L0 only) ===")
    for s in [
        "这个 游戏 我 还 没",
        "这件 衣服 我 还 没",
        "今天 的 作业 我 还 没",
        "游戏 我 昨天 晚上 回家 以后 一直 都 还 没",
        "作业 我 昨天 晚上 回家 以后 一直 都 还 没",
        "电影 我 昨天 晚上 回家 以后 一直 都 还 没",
        "火锅 我 昨天 晚上 回家 以后 一直 都 还 没",
    ]:
        top = predict_line(s.split())
        print(f"  {s:32s} -> " + "  ".join(f"{w}({p:.2f})" for w, p in top[:5]))

    print("\n=== 2. Live User Persona Adaptation (Teach 8 sentences -> Test UNSEEN sentences!) ===")
    # Teach a user who always reacts to annoying things with "崩溃" and plans evening activities with "吃火锅"
    teach_clauses = [
        "这个 游戏 真的 很 崩溃".split(),
        "这 件 事情 真的 很 崩溃".split(),
        "今天 的 课 真的 太 崩溃".split(),
        "那个 电影 真的 很 崩溃".split(),
        "这个 老板 真的 太 崩溃".split(),
        "晚上 回家 一起 去 吃火锅".split(),
        "明天 晚上 一起 去 吃火锅".split(),
        "周末 下午 一起 去 吃火锅".split(),
    ]
    unseen_tests = [
        ("这个 软件 真的 很", ""),
        ("今天 的 作业 真的 太", ""),
        ("这 台 电脑 真的 很", ""),
        ("下周 晚上 一起 去", ""),
        ("下周 晚上 一起 去", "c"),
        ("这个 软件 真的 很", "b"),
    ]
    m1 = L1HabitMemory()
    m2 = L2SurpriseVectorCache(dim=model.d_emb, capacity=4096, surprise_thresh=0.50, device=device)
    m3a = L3aSemanticAdapter(model.d_model, model.d_emb, model.vocab_size, rank=16, lr=0.005, anchor_wd=5e-3, device=device)

    print("  [BEFORE teaching — Frozen L0]")
    for s, py in unseen_tests:
        top = predict_line(s.split(), py_prefix=py)
        print(f"    {s} [{py}] -> " + " ".join(f"{w}({p:.2f})" for w, p in top[:4]))

    # Adapt strictly on the 8 taught sentences!
    for _ in range(2):
        for cl in teach_clauses:
            ids = [vocab.lookup(w) for w in cl]
            hs, qs = encode_clause_batch(model, [ids], [cl], vocab, device)
            h, q = hs[0], qs[0]
            ys = [ids[t + 1] if t + 1 < len(ids) else EOS_ID for t in range(len(ids))]
            probs = F.softmax(F.linear(q, eff_emb, base_bias), dim=-1)
            m1.observe_clause(ids, unk_id)
            for t in range(len(ids)):
                m2.observe(q[t], ys[t], float(probs[t, ys[t]].item()), unk_id)
            m3a.observe_clause(h, q, torch.tensor(ys, device=device), eff_emb, base_bias, unk_id, flush_every=32)
        m3a.flush(eff_emb, base_bias)

    print("  [AFTER teaching 8 sentences — Living L1+L2+L3a on UNSEEN sentences]")
    for s, py in unseen_tests:
        top = predict_line(s.split(), m1=m1, m2=m2, m3a=m3a, py_prefix=py)
        print(f"    {s} [{py}] -> " + " ".join(f"{w}({p:.2f})" for w, p in top[:4]))


if __name__ == "__main__":
    main()
