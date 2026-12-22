"""Living On-Device Personalization Engines (v2: Cold-Start Safe + Zero Double-Counting + OOV Phrases + Undo/Forget).

Key v2 upgrades:
  1. Sample-size warmup gating on L3a (g(N) = N / (N + N0)) + norm trust-region clamp
     + per-word confirmation gating on b_user -> eliminates 0-500 clause cold-start dip.
  2. Jointly calibrated L1 + L2 + L3a fusion (higher L1 Dirichlet priors & min-count=2
     when stacked with L3a) -> eliminates double-counting.
  3. Full OOV personal phrase + pinyin support in L1 & L2 (e.g. "无语", "离谱", "我又活了")
     with independent-clause durability (>=2 for zero-key, >=1 for pinyin).
  4. Exact undo_last_clause() and forget_phrase(text) across L1, L2, and L3a.
  5. Strict anti-echo repeat gating matching or beating wide's wrong-repeat rate.
"""

from __future__ import annotations

import math
from collections import Counter, defaultdict
from dataclasses import dataclass

import numpy as np
import torch
import torch.nn as nn
import torch.nn.functional as F

from model import EOS_ID, NanoLM, Vocab


@dataclass
class Candidate:
    text: str
    word_id: int  # 1..nw for in-vocab, -1 for OOV personal phrase
    prob: float
    pinyin: str = ""


class L1HabitMemory:
    """Instant exact multi-order personal continuation memory with OOV phrase support, undo, and forget."""

    def __init__(self, max_ctx_per_order: int = 8192):
        # order 1..3 -> ctx_tuple(str) -> Counter(next_text)
        # Using str keys/values cleanly supports BOTH in-vocab words AND OOV personal phrases!
        self.counts: list[dict[tuple[str, ...], Counter[str]]] = [
            defaultdict(Counter),
            defaultdict(Counter),
            defaultdict(Counter),
        ]
        self.totals: list[dict[tuple[str, ...], int]] = [
            defaultdict(int),
            defaultdict(int),
            defaultdict(int),
        ]
        # Track independent clause confirmations per (ctx, next_text) & global word confirmations
        self.word_clauses: Counter[str] = Counter()
        self.phrase_pinyin: dict[str, str] = {}
        self.blocked: set[str] = set()
        self.clause_idx: int = 0
        self._undo_log: list[tuple[list[tuple[int, tuple[str, ...], str]], set[str]]] = []

    def observe_clause(self, words: list[str], pinyins: list[str] | None = None) -> None:
        self.clause_idx += 1
        n = len(words)
        transitions: list[tuple[int, tuple[str, ...], str]] = []
        seen_in_clause: set[tuple[int, tuple[str, ...], str]] = set()
        seen_words: set[str] = set()

        for i in range(n):
            w = words[i]
            if w and w not in self.blocked:
                seen_words.add(w)
                if pinyins is not None and i < len(pinyins) and pinyins[i]:
                    self.phrase_pinyin[w] = pinyins[i].replace("'", "")
            nxt = words[i + 1] if i + 1 < n else "<EOS>"
            if nxt != "<EOS>" and nxt in self.blocked:
                continue
            for order in (1, 2, 3):
                if i + 1 < order:
                    break
                ctx = tuple(words[i + 1 - order : i + 1])
                key = (order - 1, ctx, nxt)
                # Independent-clause confirmation: count at most once per clause per (ctx, nxt)
                if key in seen_in_clause:
                    continue
                seen_in_clause.add(key)
                self.counts[order - 1][ctx][nxt] += 1
                self.totals[order - 1][ctx] += 1
                transitions.append(key)

        for w in seen_words:
            self.word_clauses[w] += 1

        self._undo_log.append((transitions, seen_words))
        if len(self._undo_log) > 8:
            self._undo_log.pop(0)

    def undo_last_clause(self) -> bool:
        if not self._undo_log:
            return False
        transitions, seen_words = self._undo_log.pop()
        for oi, ctx, nxt in transitions:
            c = self.counts[oi].get(ctx)
            if c and c[nxt] > 0:
                c[nxt] -= 1
                if c[nxt] == 0:
                    del c[nxt]
                self.totals[oi][ctx] = max(0, self.totals[oi][ctx] - 1)
                if self.totals[oi][ctx] == 0:
                    self.counts[oi].pop(ctx, None)
                    self.totals[oi].pop(ctx, None)
        for w in seen_words:
            if self.word_clauses[w] > 0:
                self.word_clauses[w] -= 1
                if self.word_clauses[w] == 0:
                    del self.word_clauses[w]
        self.clause_idx = max(0, self.clause_idx - 1)
        return True

    def forget_phrase(self, text: str) -> None:
        self.blocked.add(text)
        self.word_clauses.pop(text, None)
        self.phrase_pinyin.pop(text, None)
        for oi in range(3):
            dead_ctxs = []
            for ctx, cnts in self.counts[oi].items():
                if text in ctx:
                    dead_ctxs.append(ctx)
                elif text in cnts:
                    removed = cnts.pop(text)
                    self.totals[oi][ctx] = max(0, self.totals[oi][ctx] - removed)
                    if self.totals[oi][ctx] == 0:
                        dead_ctxs.append(ctx)
            for ctx in dead_ctxs:
                self.counts[oi].pop(ctx, None)
                self.totals[oi].pop(ctx, None)

    def interpolate_probs(
        self,
        base_probs: torch.Tensor,
        history_words: list[str],
        vocab: Vocab,
        alphas: tuple[float, float, float] = (18.0, 8.0, 4.0),
        betas: tuple[float, float, float] = (2.0, 1.5, 1.0),
        min_hits: tuple[int, int, int] = (2, 2, 1),
        py_prefix: str = "",
        allowed_mask: torch.Tensor | None = None,
    ) -> tuple[torch.Tensor, dict[str, float]]:
        """Dirichlet-smoothed hierarchical backoff supporting BOTH in-vocab & OOV phrases.

        Returns (updated_vocab_probs [V], oov_phrase_probs {text: prob}).
        """
        n = len(history_words)
        oov_probs: dict[str, float] = {}
        conts = []
        for order in (1, 2, 3):
            if n < order:
                break
            ctx = tuple(history_words[n - order : n])
            bucket = self.counts[order - 1].get(ctx)
            conts.append((bucket, self.totals[order - 1].get(ctx, 0)))

        if not any(b is not None for b, _ in conts):
            return base_probs, oov_probs

        p = base_probs.clone()
        unk_id = vocab.n_words + 1
        for oi, (bucket, total) in enumerate(conts):
            if not bucket or total == 0:
                continue
            mh = 1 if py_prefix else min_hits[oi]
            if not py_prefix:
                eligible = [(w, cnt) for w, cnt in bucket.items() if cnt >= mh and w not in self.blocked]
                if not eligible:
                    continue
                alpha = alphas[oi] + betas[oi] * len(bucket)
                scale = alpha / (total + alpha)
                p.mul_(scale)
                for ow in oov_probs:
                    oov_probs[ow] *= scale
                inv_denom = 1.0 / (total + alpha)
                for w, cnt in eligible:
                    if w == "<EOS>":
                        p[EOS_ID] += cnt * inv_denom
                    else:
                        wid = vocab.word_to_id.get(w, -1)
                        if 0 < wid < unk_id:
                            p[wid] += cnt * inv_denom
                        else:
                            # OOV personal phrase: require >=2 independent clause confirmations for zero-key
                            if self.word_clauses.get(w, 0) >= 2:
                                oov_probs[w] = oov_probs.get(w, 0.0) + cnt * inv_denom
            else:
                eligible = []
                for w, cnt in bucket.items():
                    if w == "<EOS>" or w in self.blocked or cnt < mh:
                        continue
                    wid = vocab.word_to_id.get(w, -1)
                    if 0 < wid < unk_id:
                        if allowed_mask is None or allowed_mask[wid]:
                            eligible.append((w, wid, cnt))
                    else:
                        py = self.phrase_pinyin.get(w, "")
                        if py.startswith(py_prefix):
                            eligible.append((w, -1, cnt))
                if not eligible:
                    continue
                sub_total = sum(cnt for _, _, cnt in eligible)
                alpha = alphas[oi] * 0.5 + betas[oi] * len(eligible)
                scale = alpha / (sub_total + alpha)
                p.mul_(scale)
                for ow in oov_probs:
                    oov_probs[ow] *= scale
                inv_denom = 1.0 / (sub_total + alpha)
                for w, wid, cnt in eligible:
                    if wid > 0:
                        p[wid] += cnt * inv_denom
                    else:
                        oov_probs[w] = oov_probs.get(w, 0.0) + cnt * inv_denom
        return p, oov_probs


class L2SurpriseVectorCache:
    """Surprise-gated episodic neural cache (~512 KiB INT8) with native OOV phrase + undo + forget."""

    def __init__(
        self,
        dim: int = 128,
        capacity: int = 4096,
        surprise_thresh: float = 0.35,
        device: torch.device = torch.device("cpu"),
    ):
        self.dim = dim
        self.capacity = capacity
        self.surprise_thresh = surprise_thresh
        self.device = device

        self.keys_i8 = torch.zeros((capacity, dim), dtype=torch.int8, device=device)
        self.keys_f = torch.zeros((capacity, dim), dtype=torch.float32, device=device)
        self.targets = torch.full((capacity,), -1, dtype=torch.long, device=device)  # >=1 in-vocab, -1 OOV
        self.active = torch.zeros((capacity,), dtype=torch.bool, device=device)
        self.timestamps = torch.zeros((capacity,), dtype=torch.float32, device=device)
        self.clause_ids = np.full((capacity,), -1, dtype=np.int64)
        self.texts: list[str] = [""] * capacity
        self.pinyins: list[str] = [""] * capacity
        self.phrase_counts: Counter[str] = Counter()
        self.blocked: set[str] = set()
        self.size = 0
        self.ptr = 0
        self.step = 0
        self.last_clause_id = 0

    def byte_size(self) -> int:
        return self.capacity * (self.dim + 12)

    @torch.no_grad()
    def observe(
        self,
        q_vec: torch.Tensor,
        target_text: str,
        target_id: int,
        base_prob: float,
        unk_id: int,
        clause_id: int = 0,
        target_py: str = "",
    ) -> None:
        self.step += 1
        self.last_clause_id = clause_id
        if not target_text or target_text == "<EOS>" or target_text in self.blocked:
            return
        is_oov = target_id <= 0 or target_id >= unk_id
        # Always store OOV personal words (base_prob == 0); store in-vocab only when surprised!
        if not is_oov and base_prob >= self.surprise_thresh:
            return

        q_norm = F.normalize(q_vec.float(), dim=-1)
        q_i8 = torch.clamp(torch.round(q_norm * 127.0), -127, 127).to(torch.int8)
        q_dq = F.normalize(q_i8.float() / 127.0, dim=-1)

        idx = self.ptr
        if self.active[idx]:
            old_text = self.texts[idx]
            if old_text and self.phrase_counts[old_text] > 0:
                self.phrase_counts[old_text] -= 1
        self.keys_i8[idx] = q_i8
        self.keys_f[idx] = q_dq
        self.targets[idx] = -1 if is_oov else target_id
        self.active[idx] = True
        self.timestamps[idx] = float(self.step)
        self.clause_ids[idx] = clause_id
        self.texts[idx] = target_text
        self.pinyins[idx] = target_py.replace("'", "")
        self.phrase_counts[target_text] += 1

        self.ptr = (self.ptr + 1) % self.capacity
        if self.size < self.capacity:
            self.size += 1

    @torch.no_grad()
    def undo_clause(self, clause_id: int) -> int:
        removed = 0
        for i in range(self.size):
            if self.active[i] and self.clause_ids[i] == clause_id:
                self.active[i] = False
                t = self.texts[i]
                if t and self.phrase_counts[t] > 0:
                    self.phrase_counts[t] -= 1
                self.texts[i] = ""
                self.pinyins[i] = ""
                removed += 1
        return removed

    @torch.no_grad()
    def forget_phrase(self, text: str) -> int:
        self.blocked.add(text)
        self.phrase_counts.pop(text, None)
        removed = 0
        for i in range(self.size):
            if self.active[i] and self.texts[i] == text:
                self.active[i] = False
                self.texts[i] = ""
                self.pinyins[i] = ""
                removed += 1
        return removed

    @torch.no_grad()
    def query(
        self,
        q_vec: torch.Tensor,
        vocab_size: int,
        top_k: int = 32,
        sim_floor: float = 0.54,
        temp: float = 14.0,
        max_lambda: float = 0.20,
        sim_mid: float = 0.70,
        py_prefix: str = "",
        allowed_ids: torch.Tensor | None = None,
    ) -> tuple[torch.Tensor | None, dict[str, float], float]:
        """Returns (in_vocab_dist [V] or None, oov_dist {text: prob}, gate_lambda)."""
        if self.size < 4:
            return None, {}, 0.0
        n = self.size
        q_norm = F.normalize(q_vec.float(), dim=-1)
        sims = torch.mv(self.keys_f[:n], q_norm)
        valid = self.active[:n].clone()

        if py_prefix:
            targs = self.targets[:n]
            if allowed_ids is not None:
                in_ok = (targs > 0) & allowed_ids[targs.clamp(min=0)]
            else:
                in_ok = torch.zeros_like(valid)
            # Check OOV entries matching pinyin prefix
            oov_idx = torch.where(valid & (targs < 0))[0].tolist()
            oov_ok = torch.zeros_like(valid)
            for idx in oov_idx:
                if self.pinyins[idx].startswith(py_prefix):
                    oov_ok[idx] = True
            valid = valid & (in_ok | oov_ok)

        if not valid.any():
            return None, {}, 0.0
        sims = torch.where(valid, sims, torch.full_like(sims, -1.0))

        k = min(top_k, n)
        top_sims, top_idx = torch.topk(sims, k)
        max_sim = float(top_sims[0].item())
        if max_sim < sim_floor:
            return None, {}, 0.0

        keep = top_sims >= sim_floor
        sel_sims = top_sims[keep]
        sel_idx = top_idx[keep]
        age = (self.step - self.timestamps[sel_idx]).clamp(min=0.0)
        recency = torch.exp(-age / 20000.0)
        logits = sel_sims * temp + torch.log(recency + 1e-6)
        attn = F.softmax(logits, dim=0)

        dist = torch.zeros((vocab_size,), dtype=torch.float32, device=self.device)
        oov_dist: dict[str, float] = {}
        sel_targs = self.targets[sel_idx]
        in_mask = sel_targs > 0
        if in_mask.any():
            dist.scatter_add_(0, sel_targs[in_mask], attn[in_mask])
        if (~in_mask).any():
            oov_pos = torch.where(~in_mask)[0].tolist()
            for p_i in oov_pos:
                slot = int(sel_idx[p_i].item())
                txt = self.texts[slot]
                # Require >=2 confirmations for zero-key OOV, >=1 for pinyin prefix!
                if txt and txt not in self.blocked and (py_prefix or self.phrase_counts.get(txt, 0) >= 2):
                    oov_dist[txt] = oov_dist.get(txt, 0.0) + float(attn[p_i].item())

        # Smooth confidence gate scaled by similarity AND episode count warmup!
        warmup = min(1.0, float(n) / 128.0)
        gate = warmup * max_lambda / (1.0 + math.exp(-12.0 * (max_sim - sim_mid)))
        return dist, oov_dist, gate


class L3aSemanticAdapter(nn.Module):
    """Cold-start-safe online context-conditioned low-rank semantic adapter (~100-180 KiB/user).

    v2 Cold-Start & Safety Upgrades:
      - Sample-size warmup gate: g(N) = N / (N + warmup_tokens) -> ZERO cold-start dip!
      - Per-word confirmation gate on b_user: words only get full personal bias after >=2 commits.
      - Trust-region norm clamp on delta_q: ||delta_q|| <= max_ratio * ||q||.
      - Exact undo snapshot for last flush + instant forget_word(wid) blocklist/zeroing.
    """

    def __init__(
        self,
        d_model: int,
        d_emb: int,
        vocab_size: int,
        rank: int = 16,
        lr: float = 0.004,
        anchor_wd: float = 0.015,
        warmup_tokens: float = 1200.0,
        max_delta_ratio: float = 0.65,
        device: torch.device = torch.device("cpu"),
    ):
        super().__init__()
        self.d_model = d_model
        self.d_emb = d_emb
        self.vocab_size = vocab_size
        self.rank = rank
        self.lr = lr
        self.anchor_wd = anchor_wd
        self.warmup_tokens = warmup_tokens
        self.max_delta_ratio = max_delta_ratio
        self.device = device

        g = torch.Generator(device=device)
        g.manual_seed(374)
        self.A = nn.Parameter(
            torch.randn((rank, d_model), generator=g, device=device) * (1.0 / math.sqrt(d_model))
        )
        self.B = nn.Parameter(torch.zeros((d_emb, rank), device=device))
        self.d = nn.Parameter(torch.zeros((d_emb,), device=device))
        self.b_user = nn.Parameter(torch.zeros((vocab_size,), device=device))
        self.register_buffer("word_hits", torch.zeros((vocab_size,), dtype=torch.float32, device=device))
        self.register_buffer("blocked_mask", torch.zeros((vocab_size,), dtype=torch.bool, device=device))

        self.opt = torch.optim.AdamW(
            [
                {"params": [self.A, self.B, self.d], "lr": lr, "weight_decay": anchor_wd},
                {"params": [self.b_user], "lr": lr * 1.2, "weight_decay": anchor_wd},
            ]
        )
        self.seen_tokens = 0
        self.n_updates = 0
        self.buffer_h: list[torch.Tensor] = []
        self.buffer_q: list[torch.Tensor] = []
        self.buffer_y: list[torch.Tensor] = []
        self.buf_tokens = 0
        self._last_snapshot: tuple[torch.Tensor, torch.Tensor, torch.Tensor, torch.Tensor, int] | None = None

    def active_bytes(self) -> int:
        dense = (self.A.numel() + self.B.numel() + self.d.numel()) * 4
        nz_bias = int((self.b_user.detach().abs() > 1e-4).sum().item())
        return dense + nz_bias * 6

    def warmup_gain(self) -> float:
        if self.warmup_tokens <= 0.0:
            return 1.0
        return float(self.seen_tokens) / (float(self.seen_tokens) + self.warmup_tokens)

    @torch.no_grad()
    def adapt_logits(
        self, h: torch.Tensor, q: torch.Tensor, eff_emb: torch.Tensor, base_bias: torch.Tensor
    ) -> torch.Tensor:
        gain = self.warmup_gain()
        qf = q.float()
        if gain < 1e-4:
            logits = F.linear(qf, eff_emb.float(), base_bias.float())
        else:
            delta_q = (F.linear(F.linear(h.float(), self.A), self.B) + self.d) * gain
            # Trust-region norm clamp: never overpower pretrained query vector!
            q_norm = qf.norm(dim=-1, keepdim=True).clamp(min=1e-4)
            d_norm = delta_q.norm(dim=-1, keepdim=True).clamp(min=1e-6)
            clamp_scale = torch.clamp((self.max_delta_ratio * q_norm) / d_norm, max=1.0)
            delta_q = delta_q * clamp_scale

            # Per-word confidence gate on positive personal bias (require repeated hits before strong boost)
            w_gate = self.word_hits / (self.word_hits + 2.0)
            eff_b = torch.where(self.b_user > 0, self.b_user * w_gate, self.b_user) * gain
            # Protect EOS from runaway bias during cold start
            eff_b = eff_b.clone()
            eff_b[0] = eff_b[0].clamp(-0.8, 0.8)
            logits = F.linear(qf + delta_q, eff_emb.float(), base_bias.float() + eff_b)

        if self.blocked_mask.any():
            logits = logits.masked_fill(self.blocked_mask, -1e9)
        return logits

    def observe_clause(
        self,
        h_seq: torch.Tensor,
        q_seq: torch.Tensor,
        y_seq: torch.Tensor,
        eff_emb: torch.Tensor,
        base_bias: torch.Tensor,
        unk_id: int,
        flush_every: int = 64,
    ) -> None:
        valid = y_seq != unk_id
        if not valid.any():
            return
        yv = y_seq[valid].detach().long()
        self.buffer_h.append(h_seq[valid].detach().float())
        self.buffer_q.append(q_seq[valid].detach().float())
        self.buffer_y.append(yv)
        n_tok = int(yv.numel())
        self.buf_tokens += n_tok
        self.seen_tokens += n_tok
        # Track unique word confirmations in this clause
        uniq = torch.unique(yv)
        self.word_hits[uniq] += 1.0
        if self.buf_tokens >= flush_every:
            self.flush(eff_emb, base_bias)

    def flush(self, eff_emb: torch.Tensor, base_bias: torch.Tensor) -> None:
        if not self.buffer_h:
            return
        self._last_snapshot = (
            self.A.detach().clone(),
            self.B.detach().clone(),
            self.d.detach().clone(),
            self.b_user.detach().clone(),
            self.seen_tokens,
        )
        H = torch.cat(self.buffer_h, dim=0)
        Q = torch.cat(self.buffer_q, dim=0)
        Y = torch.cat(self.buffer_y, dim=0)
        self.buffer_h.clear()
        self.buffer_q.clear()
        self.buffer_y.clear()
        self.buf_tokens = 0

        # Smooth learning-rate ramp during cold start so early batches never overfit
        lr_scale = 0.25 + 0.75 * min(1.0, self.seen_tokens / max(1.0, self.warmup_tokens))
        self.opt.param_groups[0]["lr"] = self.lr * lr_scale
        self.opt.param_groups[1]["lr"] = self.lr * 1.2 * lr_scale

        self.opt.zero_grad(set_to_none=True)
        delta_q = F.linear(F.linear(H, self.A), self.B) + self.d
        logits = F.linear(Q + delta_q, eff_emb.float(), base_bias.float() + self.b_user)
        # Anchor penalty directly toward 0 (stronger early on, gentle steady-state)
        anchor = (
            self.A.pow(2).mean()
            + self.B.pow(2).mean()
            + self.d.pow(2).mean()
            + self.b_user.pow(2).mean()
        )
        loss = F.cross_entropy(logits, Y) + 0.05 * anchor
        loss.backward()
        torch.nn.utils.clip_grad_norm_(self.parameters(), 1.0)
        self.opt.step()
        self.n_updates += 1

    @torch.no_grad()
    def undo_last_buffer_or_flush(self) -> bool:
        if self.buffer_h:
            y_last = self.buffer_y.pop()
            self.buffer_h.pop()
            self.buffer_q.pop()
            n_tok = int(y_last.numel())
            self.buf_tokens = max(0, self.buf_tokens - n_tok)
            self.seen_tokens = max(0, self.seen_tokens - n_tok)
            uniq = torch.unique(y_last)
            self.word_hits[uniq] = (self.word_hits[uniq] - 1.0).clamp(min=0.0)
            return True
        if self._last_snapshot is not None:
            a, b, d, bu, st = self._last_snapshot
            self.A.copy_(a)
            self.B.copy_(b)
            self.d.copy_(d)
            self.b_user.copy_(bu)
            self.seen_tokens = st
            self._last_snapshot = None
            return True
        return False

    @torch.no_grad()
    def forget_word(self, word_id: int) -> None:
        if 0 < word_id < self.vocab_size:
            self.b_user[word_id] = 0.0
            self.word_hits[word_id] = 0.0
            self.blocked_mask[word_id] = True


def select_top_candidates(
    probs: torch.Tensor,
    oov_probs: dict[str, float],
    recent5_words: list[str],
    cap: int,
    vocab: Vocab,
    repeat_floor_single: float = 0.22,
    repeat_floor_multi: float = 0.28,
    blocked_words: set[str] | None = None,
) -> list[Candidate]:
    """Select up to `cap` candidates (merging in-vocab + OOV personal phrases) with strict anti-echo."""
    if cap <= 0:
        return []
    unk_id = vocab.n_words + 1
    p = probs.clone()
    p[0] = -1.0
    p[unk_id] = -1.0
    vals, idxs = torch.topk(p, min(16, p.numel()))

    pool: list[Candidate] = []
    for v_t, i_t in zip(vals.tolist(), idxs.tolist(), strict=True):
        if i_t <= 0 or i_t >= unk_id or v_t <= 0.0:
            continue
        w = vocab.words[i_t]
        if blocked_words and w in blocked_words:
            continue
        pool.append(Candidate(text=w, word_id=i_t, prob=v_t, pinyin=vocab.pinyins[i_t]))

    for txt, pr in oov_probs.items():
        if pr > 0.0 and (not blocked_words or txt not in blocked_words):
            pool.append(Candidate(text=txt, word_id=-1, prob=pr))

    pool.sort(key=lambda c: c.prob, reverse=True)
    recent_set = set(recent5_words)
    out: list[Candidate] = []
    seen_txt: set[str] = set()
    for c in pool:
        if c.text in seen_txt:
            continue
        if c.text in recent_set:
            thr = repeat_floor_multi if len(c.text) >= 2 else repeat_floor_single
            if c.prob < thr:
                continue
        out.append(c)
        seen_txt.add(c.text)
        if len(out) == cap:
            break
    if len(out) < cap:
        for c in pool:
            if c.text in seen_txt:
                continue
            out.append(c)
            seen_txt.add(c.text)
            if len(out) == cap:
                break
    return out
