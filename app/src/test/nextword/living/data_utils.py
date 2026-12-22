"""Shared data loading and batched encoding utilities for living experiments."""

from __future__ import annotations

from collections import defaultdict
from pathlib import Path

import torch

from model import EOS_ID, NanoLM, Vocab


def load_tsv_clauses(path: Path, vocab: Vocab) -> dict[tuple[str, str], list[list[tuple[str, int, str]]]]:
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


@torch.inference_mode()
def encode_clause_batch(
    model: NanoLM,
    clauses_ids: list[list[int]],
    clauses_words: list[list[str]],
    vocab: Vocab,
    device: torch.device,
) -> tuple[list[torch.Tensor], list[torch.Tensor]]:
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


def parse_context_and_baselines(lab_dir: Path, phase: str, vocab: Vocab):
    records = []
    with (
        (lab_dir / f"context-{phase}.txt").open(encoding="utf8") as fc,
        (lab_dir / f"memory-{phase}.txt").open(encoding="utf8") as fm,
        (lab_dir / f"wide-{phase}.txt").open(encoding="utf8") as fw,
    ):
        clause_id = 0
        cur_clause = []
        for lc, lm, lw in zip(fc, fm, fw, strict=True):
            u_s, pos_s, w, y, py, cold_s, _ref_s, _chosen = lc.rstrip("\n").split("\t")
            m_parts = lm.rstrip("\n").split("\t")
            w_parts = lw.rstrip("\n").split("\t")
            pos = int(pos_s)
            if pos == 0:
                if cur_clause:
                    records.append(cur_clause)
                cur_clause = []
                clause_id += 1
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
