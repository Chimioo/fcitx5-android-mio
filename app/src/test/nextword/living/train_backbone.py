"""Train the ~5 MiB INT8 Compositional Nano-Transformer strictly on LCCC wide-tokens.bin.

ZERO home.tsv leakage and ZERO dev/test leakage!
"""

from __future__ import annotations

import json
import math
import sys
import time
from pathlib import Path

import numpy as np
import torch
import torch.nn.functional as F

from model import EOS_ID, NanoLM, Vocab, apply_fake_int8_inplace, export_int8_binary


def build_chunk_tensors(raw: np.ndarray, unk_id: int) -> tuple[np.ndarray, np.ndarray, np.ndarray, np.ndarray]:
    """Convert raw uint16 slice (B, L+1) into x, y, pos_ids, clause_ids with strict clause isolation."""
    raw_i32 = raw.astype(np.int32)
    raw_i32[raw_i32 == 65535] = unk_id
    x = raw_i32[:, :-1]  # (B, L)
    y = raw_i32[:, 1:].copy()  # (B, L)
    # Only predict after real words (x != 0 and x != unk? Wait: allow predicting after <UNK> too, just not after EOS=0)
    y[x == EOS_ID] = unk_id  # ignore_index = unk_id

    # Compute clause_id and within-clause position vectorized
    is_sep = x == EOS_ID
    clause_id = np.cumsum(is_sep, axis=1)
    # Within each clause, position starts at 0 on first non-sep token after sep
    B, L = x.shape
    pos = np.zeros((B, L), dtype=np.int32)
    # Fast loop over L=64 (64 vectorized array ops, <0.2ms!)
    for t in range(1, L):
        prev_is_sep = is_sep[:, t - 1]
        pos[:, t] = np.where(is_sep[:, t] | prev_is_sep, 0, np.minimum(pos[:, t - 1] + 1, 63))
    return x, y, pos, clause_id


def make_attn_mask(clause_id: torch.Tensor, is_sep: torch.Tensor) -> torch.Tensor:
    # (B, 1, L, L) boolean mask: True = allowed to attend
    L = clause_id.shape[1]
    causal = torch.tril(torch.ones((L, L), dtype=torch.bool, device=clause_id.device))
    same_clause = clause_id.unsqueeze(2) == clause_id.unsqueeze(1)
    valid_k = ~is_sep.unsqueeze(1)
    mask = same_clause & valid_k & causal.unsqueeze(0)
    # Ensure separator rows attend to themselves to avoid all-False NaN in softmax
    eye = torch.eye(L, dtype=torch.bool, device=clause_id.device).unsqueeze(0)
    mask = mask | (is_sep.unsqueeze(2) & eye)
    return mask.unsqueeze(1)


def load_dev_clauses(lab_dir: Path, vocab: Vocab, max_clauses: int = 8000) -> list[list[int]]:
    """Load dev clauses from chat.tsv and home.tsv (for monitoring only; never trained on)."""
    clauses: list[list[int]] = []
    for name, cap in (("chat", max_clauses // 2), ("home", max_clauses // 2)):
        n = 0
        with (lab_dir / f"{name}.tsv").open(encoding="utf8") as f:
            for line in f:
                parts = line.strip().split("\t")
                if parts[1] != "dev":
                    continue
                ws = [vocab.lookup(tok.split(":")[0]) for tok in parts[2:]]
                if len(ws) >= 2:
                    clauses.append(ws[:40])
                    n += 1
                    if n >= cap:
                        break
    assert len(clauses) > 1000, f"expected dev clauses, got {len(clauses)}"
    return clauses


@torch.inference_mode()
def evaluate_dev(model: NanoLM, clauses: list[list[int]], vocab: Vocab, device: torch.device) -> dict[str, float]:
    model.eval()
    if model._cached_eff_emb is None:
        model.bake_cache()
    unk_id = vocab.n_words + 1
    total_loss = 0.0
    total_tok = 0
    top1 = 0
    top3 = 0
    non_eos = 0

    bs = 256
    for i in range(0, len(clauses), bs):
        batch = clauses[i : i + bs]
        max_l = max(len(c) for c in batch)
        x = torch.zeros((len(batch), max_l), dtype=torch.long, device=device)
        y = torch.full((len(batch), max_l), unk_id, dtype=torch.long, device=device)
        for j, c in enumerate(batch):
            L = len(c)
            x[j, :L] = torch.tensor(c, dtype=torch.long)
            if L > 1:
                y[j, : L - 1] = torch.tensor(c[1:], dtype=torch.long)
            y[j, L - 1] = EOS_ID

        with torch.amp.autocast("cuda", dtype=torch.bfloat16, enabled=device.type == "cuda"):
            logits = model(x)
            loss = F.cross_entropy(logits.view(-1, logits.size(-1)), y.view(-1), ignore_index=unk_id, reduction="sum")
        valid_mask = y != unk_id
        total_loss += loss.item()
        total_tok += valid_mask.sum().item()

        # Non-EOS word prediction Top-1 / Top-3 (excluding EOS from candidates)
        word_mask = (y > 0) & (y < unk_id)
        if word_mask.any():
            w_logits = logits[word_mask]
            w_logits[:, 0] = -1e9
            w_logits[:, unk_id] = -1e9
            w_y = y[word_mask]
            preds = w_logits.topk(3, dim=-1).indices
            top1 += (preds[:, 0] == w_y).sum().item()
            top3 += (preds == w_y.unsqueeze(-1)).any(dim=-1).sum().item()
            non_eos += w_y.numel()

    if not getattr(model, "_int8_baked", False):
        model.invalidate_cache()
    return {
        "dev_ce": total_loss / max(1, total_tok),
        "dev_top1": top1 / max(1, non_eos),
        "dev_top3": top3 / max(1, non_eos),
    }


def main():
    lab_dir = Path(sys.argv[1])
    out_dir = Path(sys.argv[2])
    max_tokens_m = float(sys.argv[3]) if len(sys.argv) > 3 else 147.8  # full 1 epoch = 147.87M tokens
    out_dir.mkdir(parents=True, exist_ok=True)

    device = torch.device("cuda" if torch.cuda.is_available() else "cpu")
    print(f"Device: {device} ({torch.cuda.get_device_name(0) if device.type == 'cuda' else 'CPU'})", flush=True)
    torch.manual_seed(374)
    np.random.seed(374)
    if device.type == "cuda":
        torch.backends.cuda.matmul.allow_tf32 = True
        torch.backends.cudnn.allow_tf32 = True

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
    n_params = sum(p.numel() for p in model.parameters())
    print(f"NanoLM params: {n_params:,} (~{n_params / 1024 / 1024:.2f} MiB INT8)", flush=True)

    tokens = np.fromfile(lab_dir / "wide-tokens.bin", dtype="<u2")
    total_tokens = len(tokens)
    seq_len = 64
    batch_size = 192
    tokens_per_step = batch_size * seq_len  # 12,288
    n_chunks = (total_tokens - 1) // seq_len
    total_steps = min(n_chunks // batch_size, int(max_tokens_m * 1e6 // tokens_per_step))
    print(f"Corpus: {total_tokens:,} tokens, {n_chunks:,} chunks, running {total_steps:,} steps ({total_steps * tokens_per_step / 1e6:.1f}M tokens)", flush=True)

    # Shuffle chunk order deterministically for better SGD convergence
    rng = np.random.default_rng(374)
    chunk_order = rng.permutation(n_chunks)

    dev_clauses = load_dev_clauses(lab_dir, vocab)
    opt = torch.optim.AdamW(model.parameters(), lr=3e-3, betas=(0.9, 0.95), weight_decay=0.01)
    warmup = max(200, total_steps // 25)

    def lr_at(step: int) -> float:
        if step < warmup:
            return 3e-3 * (step + 1) / warmup
        prog = (step - warmup) / max(1, total_steps - warmup)
        return 3e-4 + 0.5 * (3e-3 - 3e-4) * (1.0 + math.cos(math.pi * prog))

    t0 = time.perf_counter()
    running_loss = 0.0
    running_n = 0
    best_ce = 1e9
    history = []

    for step in range(total_steps):
        lr = lr_at(step)
        for pg in opt.param_groups:
            pg["lr"] = lr

        c_ids = chunk_order[step * batch_size : (step + 1) * batch_size]
        # Gather (B, L+1) slices from memmap
        offsets = c_ids.astype(np.int64) * seq_len
        idx = offsets[:, None] + np.arange(seq_len + 1, dtype=np.int64)[None, :]
        raw = tokens[idx]
        x_np, y_np, pos_np, cid_np = build_chunk_tensors(raw, unk_id)

        x = torch.from_numpy(x_np).to(device, dtype=torch.long, non_blocking=True)
        y = torch.from_numpy(y_np).to(device, dtype=torch.long, non_blocking=True)
        pos = torch.from_numpy(pos_np).to(device, dtype=torch.long, non_blocking=True)
        cid = torch.from_numpy(cid_np).to(device, dtype=torch.long, non_blocking=True)
        attn_mask = make_attn_mask(cid, x == EOS_ID)

        model.train()
        opt.zero_grad(set_to_none=True)
        with torch.amp.autocast("cuda", dtype=torch.bfloat16, enabled=device.type == "cuda"):
            logits = model(x, pos_ids=pos, attn_mask=attn_mask)
            loss = F.cross_entropy(logits.view(-1, logits.size(-1)), y.view(-1), ignore_index=unk_id)
        loss.backward()
        torch.nn.utils.clip_grad_norm_(model.parameters(), 1.0)
        opt.step()

        running_loss += loss.item()
        running_n += 1

        if (step + 1) % 500 == 0 or step == total_steps - 1:
            dt = time.perf_counter() - t0
            tok_s = (step + 1) * tokens_per_step / dt
            avg_loss = running_loss / running_n
            running_loss = 0.0
            running_n = 0
            metrics = evaluate_dev(model, dev_clauses, vocab, device)
            rec = {
                "step": step + 1,
                "tokens_m": round((step + 1) * tokens_per_step / 1e6, 2),
                "train_ce": round(avg_loss, 4),
                "dev_ce": round(metrics["dev_ce"], 4),
                "dev_top1": round(metrics["dev_top1"] * 100, 2),
                "dev_top3": round(metrics["dev_top3"] * 100, 2),
                "tok_per_s": int(tok_s),
                "elapsed_s": round(dt, 1),
            }
            history.append(rec)
            print(
                f"step {step+1:5d}/{total_steps} | {rec['tokens_m']:5.1f}M tok | "
                f"train_ce={rec['train_ce']:.4f} dev_ce={rec['dev_ce']:.4f} "
                f"dev_top1={rec['dev_top1']:.2f}% dev_top3={rec['dev_top3']:.2f}% | "
                f"{rec['tok_per_s']:,} tok/s | {rec['elapsed_s']:.1f}s",
                flush=True,
            )
            if metrics["dev_ce"] < best_ce:
                best_ce = metrics["dev_ce"]
                torch.save(model.state_dict(), out_dir / "nano_backbone.pt")

    # Reload best, export INT8, and verify INT8 dev accuracy!
    model.load_state_dict(torch.load(out_dir / "nano_backbone.pt", map_location=device, weights_only=True))
    fp_metrics = evaluate_dev(model, dev_clauses, vocab, device)
    sizes = export_int8_binary(model, out_dir / "nano_backbone_int8.bin")
    apply_fake_int8_inplace(model)
    model._int8_baked = True
    q_metrics = evaluate_dev(model, dev_clauses, vocab, device)
    summary = {
        "n_params": n_params,
        "int8_bytes": sizes["total_bytes"],
        "int8_mib": round(sizes["total_bytes"] / (1024 * 1024), 3),
        "fp_dev": fp_metrics,
        "int8_dev": q_metrics,
        "history": history,
    }
    (out_dir / "train_summary.json").write_text(json.dumps(summary, indent=2), encoding="utf8")
    print(f"DONE! INT8 size: {summary['int8_mib']:.3f} MiB ({sizes['total_bytes']:,} bytes)", flush=True)
    print(f"FP32 dev: CE={fp_metrics['dev_ce']:.4f} top1={fp_metrics['dev_top1']*100:.2f}% top3={fp_metrics['dev_top3']*100:.2f}%", flush=True)
    print(f"INT8 dev: CE={q_metrics['dev_ce']:.4f} top1={q_metrics['dev_top1']*100:.2f}% top3={q_metrics['dev_top3']*100:.2f}%", flush=True)


if __name__ == "__main__":
    main()
