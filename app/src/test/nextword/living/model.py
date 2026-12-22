"""Compact Compositional Causal Nano-Transformer (~5 MiB INT8) with optional per-user LoRA."""

from __future__ import annotations

import math
from dataclasses import dataclass
from pathlib import Path

import numpy as np
import torch
import torch.nn as nn
import torch.nn.functional as F

PAD_CHAR = 0
EOS_ID = 0
UNK_ID = 26241


@dataclass
class Vocab:
    chars: dict[str, int]
    words: list[str]  # 0=<EOS>, 1..nw=words, nw+1=<UNK>
    pinyins: list[str]
    freqs: list[int]
    word_to_id: dict[str, int]
    word_chars: np.ndarray  # (V, max_char_len) int32
    word_char_len: np.ndarray  # (V,) int32
    max_char_len: int
    n_chars: int
    n_words: int  # 26240

    @classmethod
    def load(cls, lab_dir: Path) -> "Vocab":
        with (lab_dir / "context.tsv").open(encoding="utf8") as f:
            nc, nw = map(int, next(f).split())
            chars: dict[str, int] = {}
            for _ in range(nc):
                ch, cid = next(f).split()
                chars[ch] = int(cid)
            words = ["<EOS>"]
            pinyins = [""]
            freqs = [0]
            word_to_id: dict[str, int] = {}
            for i in range(1, nw + 1):
                w, py, fr, _head = next(f).split()
                words.append(w)
                pinyins.append(py)
                freqs.append(int(fr))
                word_to_id[w] = i
        words.append("<UNK>")
        pinyins.append("")
        freqs.append(0)

        v_size = nw + 2
        max_len = max(len(w) for w in words[1 : nw + 1])
        word_chars = np.zeros((v_size, max_len), dtype=np.int32)
        word_char_len = np.zeros((v_size,), dtype=np.int32)
        for i in range(1, nw + 1):
            w = words[i]
            word_char_len[i] = len(w)
            for j, ch in enumerate(w):
                word_chars[i, j] = chars.get(ch, nc + 1)

        return cls(
            chars=chars,
            words=words,
            pinyins=pinyins,
            freqs=freqs,
            word_to_id=word_to_id,
            word_chars=word_chars,
            word_char_len=word_char_len,
            max_char_len=max_len,
            n_chars=nc + 2,  # 0=pad, 1..nc=known, nc+1=unk_char
            n_words=nw,
        )

    def lookup(self, w: str) -> int:
        return self.word_to_id.get(w, self.n_words + 1)

    def encode_chars(self, w: str) -> list[int]:
        unk_c = self.n_chars - 1
        return [self.chars.get(ch, unk_c) for ch in w]


class RMSNorm(nn.Module):
    def __init__(self, dim: int, eps: float = 1e-6):
        super().__init__()
        self.eps = eps
        self.weight = nn.Parameter(torch.ones(dim))

    def forward(self, x: torch.Tensor) -> torch.Tensor:
        norm = x.float().pow(2).mean(-1, keepdim=True).add(self.eps).rsqrt()
        return (x.float() * norm).to(x.dtype) * self.weight


def precompute_rope(dim: int, max_len: int = 64, theta: float = 1000.0) -> tuple[torch.Tensor, torch.Tensor]:
    freqs = 1.0 / (theta ** (torch.arange(0, dim, 2, dtype=torch.float32) / dim))
    t = torch.arange(max_len, dtype=torch.float32)
    angles = torch.outer(t, freqs)
    return torch.cos(angles), torch.sin(angles)


def apply_rope(x: torch.Tensor, cos: torch.Tensor, sin: torch.Tensor) -> torch.Tensor:
    # x: (B, H, T, D), cos/sin: (B, 1, T, D/2)
    x1, x2 = x[..., ::2], x[..., 1::2]
    y1 = x1 * cos - x2 * sin
    y2 = x1 * sin + x2 * cos
    return torch.stack((y1, y2), dim=-1).flatten(-2)


class LoRALinear(nn.Module):
    """Linear layer with optional detachable per-user low-rank adapter."""

    def __init__(self, in_features: int, out_features: int, bias: bool = False):
        super().__init__()
        self.linear = nn.Linear(in_features, out_features, bias=bias)
        self.lora_a: nn.Parameter | None = None
        self.lora_b: nn.Parameter | None = None
        self.lora_scale: float = 1.0

    def attach_lora(self, rank: int, alpha: float = 16.0, device=None, dtype=torch.float32):
        dev = device if device is not None else self.linear.weight.device
        self.lora_a = nn.Parameter(
            torch.randn(rank, self.linear.in_features, device=dev, dtype=dtype)
            * (1.0 / math.sqrt(self.linear.in_features))
        )
        self.lora_b = nn.Parameter(
            torch.zeros(self.linear.out_features, rank, device=dev, dtype=dtype)
        )
        self.lora_scale = alpha / rank

    def detach_lora(self):
        self.lora_a = None
        self.lora_b = None

    def forward(self, x: torch.Tensor) -> torch.Tensor:
        out = self.linear(x)
        if self.lora_a is not None and self.lora_b is not None:
            delta = F.linear(F.linear(x.float(), self.lora_a), self.lora_b) * self.lora_scale
            out = out + delta.to(out.dtype)
        return out


class TransformerBlock(nn.Module):
    def __init__(self, d_model: int, n_heads: int, ffn_dim: int):
        super().__init__()
        self.n_heads = n_heads
        self.head_dim = d_model // n_heads
        self.norm1 = RMSNorm(d_model)
        self.wqkv = LoRALinear(d_model, 3 * d_model, bias=False)
        self.wo = LoRALinear(d_model, d_model, bias=False)
        self.norm2 = RMSNorm(d_model)
        self.w_gate = LoRALinear(d_model, ffn_dim, bias=False)
        self.w_up = LoRALinear(d_model, ffn_dim, bias=False)
        self.w_down = LoRALinear(ffn_dim, d_model, bias=False)

    def forward(
        self,
        x: torch.Tensor,
        cos: torch.Tensor,
        sin: torch.Tensor,
        attn_mask: torch.Tensor | None,
    ) -> torch.Tensor:
        B, T, D = x.shape
        h = self.norm1(x)
        qkv = self.wqkv(h).view(B, T, 3, self.n_heads, self.head_dim)
        q, k, v = qkv.unbind(dim=2)
        q = q.transpose(1, 2)  # (B, H, T, Dh)
        k = k.transpose(1, 2)
        v = v.transpose(1, 2)
        q = apply_rope(q, cos, sin)
        k = apply_rope(k, cos, sin)
        if attn_mask is not None:
            att = F.scaled_dot_product_attention(q, k, v, attn_mask=attn_mask)
        else:
            att = F.scaled_dot_product_attention(q, k, v, is_causal=True)
        att = att.transpose(1, 2).contiguous().view(B, T, D)
        x = x + self.wo(att)
        h2 = self.norm2(x)
        ff = self.w_down(F.silu(self.w_gate(h2)) * self.w_up(h2))
        return x + ff


class NanoLM(nn.Module):
    """Compositional word+char embedding + 4-layer Causal Transformer (~5.3 MiB INT8)."""

    def __init__(
        self,
        vocab_size: int,
        n_chars: int,
        word_chars: np.ndarray,
        word_char_len: np.ndarray,
        d_emb: int = 128,
        d_model: int = 192,
        n_layers: int = 4,
        n_heads: int = 4,
        ffn_dim: int = 384,
        max_len: int = 64,
    ):
        super().__init__()
        self.vocab_size = vocab_size
        self.n_chars = n_chars
        self.d_emb = d_emb
        self.d_model = d_model
        self.n_layers = n_layers
        self.n_heads = n_heads
        self.ffn_dim = ffn_dim
        self.max_len = max_len

        self.word_emb = nn.Embedding(vocab_size, d_emb)
        self.char_emb = nn.Embedding(n_chars, d_emb, padding_idx=0)
        nn.init.normal_(self.word_emb.weight, std=0.02)
        nn.init.normal_(self.char_emb.weight, std=0.02)
        with torch.no_grad():
            self.char_emb.weight[0].zero_()

        self.register_buffer("word_chars", torch.from_numpy(word_chars.astype(np.int64)))
        inv_sqrt = np.zeros_like(word_char_len, dtype=np.float32)
        nz = word_char_len > 0
        inv_sqrt[nz] = 1.0 / np.sqrt(word_char_len[nz].astype(np.float32))
        self.register_buffer("word_inv_sqrt", torch.from_numpy(inv_sqrt).unsqueeze(-1))

        self.proj_in = nn.Linear(d_emb, d_model, bias=False)
        self.blocks = nn.ModuleList(
            [TransformerBlock(d_model, n_heads, ffn_dim) for _ in range(n_layers)]
        )
        self.norm_f = RMSNorm(d_model)
        self.proj_out = LoRALinear(d_model, d_emb, bias=False)
        self.out_bias = nn.Parameter(torch.zeros(vocab_size))

        cos, sin = precompute_rope(d_model // n_heads, max_len=max_len)
        self.register_buffer("rope_cos", cos)
        self.register_buffer("rope_sin", sin)

        # Cached pre-baked effective embeddings for fast eval/inference
        self._cached_eff_emb: torch.Tensor | None = None

    def effective_word_table(self) -> torch.Tensor:
        if not self.training and self._cached_eff_emb is not None:
            return self._cached_eff_emb
        c_sum = self.char_emb(self.word_chars).sum(dim=1) * self.word_inv_sqrt
        return self.word_emb.weight + c_sum

    def invalidate_cache(self):
        self._cached_eff_emb = None

    def bake_cache(self):
        with torch.no_grad():
            c_sum = self.char_emb(self.word_chars).sum(dim=1) * self.word_inv_sqrt
            self._cached_eff_emb = (self.word_emb.weight + c_sum).detach()

    def encode_oov_char_emb(self, char_ids: list[int], device) -> torch.Tensor:
        if not char_ids:
            return self.word_emb.weight[self.vocab_size - 1]
        t = torch.tensor(char_ids, dtype=torch.long, device=device)
        return self.char_emb(t).sum(dim=0) / math.sqrt(len(char_ids))

    def encode_hidden(
        self,
        token_ids: torch.Tensor,
        pos_ids: torch.Tensor | None = None,
        attn_mask: torch.Tensor | None = None,
        oov_embs: torch.Tensor | None = None,
    ) -> tuple[torch.Tensor, torch.Tensor, torch.Tensor]:
        """Returns (h_model [B,T,d_model], q_emb [B,T,d_emb], eff_table [V,d_emb])."""
        B, T = token_ids.shape
        eff_table = self.effective_word_table()
        x = F.embedding(token_ids, eff_table)
        if oov_embs is not None:
            # oov_embs replaces positions where token_ids == vocab_size - 1
            mask = (token_ids == self.vocab_size - 1).unsqueeze(-1)
            x = torch.where(mask, oov_embs.to(x.dtype), x)
        x = self.proj_in(x)
        if pos_ids is None:
            cos = self.rope_cos[:T].view(1, 1, T, -1).to(x.dtype)
            sin = self.rope_sin[:T].view(1, 1, T, -1).to(x.dtype)
        else:
            cos = self.rope_cos[pos_ids].unsqueeze(1).to(x.dtype)
            sin = self.rope_sin[pos_ids].unsqueeze(1).to(x.dtype)
        for blk in self.blocks:
            x = blk(x, cos, sin, attn_mask)
        h = self.norm_f(x)
        q = self.proj_out(h)
        return h, q, eff_table

    def forward(
        self,
        token_ids: torch.Tensor,
        pos_ids: torch.Tensor | None = None,
        attn_mask: torch.Tensor | None = None,
    ) -> torch.Tensor:
        _, q, eff_table = self.encode_hidden(token_ids, pos_ids, attn_mask)
        return F.linear(q, eff_table, self.out_bias)

    def attach_user_lora(self, rank: int = 8, alpha: float = 16.0, layers: tuple[int, ...] = (2, 3)):
        """Attach trainable LoRA adapters to selected top Transformer blocks + proj_out."""
        params: list[nn.Parameter] = []
        for p in self.parameters():
            p.requires_grad_(False)
        for li in layers:
            blk = self.blocks[li]
            for mod in (blk.wqkv, blk.wo, blk.w_down):
                mod.attach_lora(rank=rank, alpha=alpha)
                params.extend([mod.lora_a, mod.lora_b])
        self.proj_out.attach_lora(rank=rank, alpha=alpha)
        params.extend([self.proj_out.lora_a, self.proj_out.lora_b])
        return params

    def detach_user_lora(self):
        for blk in self.blocks:
            for mod in (blk.wqkv, blk.wo, blk.w_down):
                mod.detach_lora()
        self.proj_out.detach_lora()


def quantize_per_row_int8(w: np.ndarray) -> tuple[np.ndarray, np.ndarray]:
    """Symmetric per-row INT8 quantization. Returns (int8_weights, fp32_scales)."""
    w = w.astype(np.float32)
    max_abs = np.max(np.abs(w), axis=1)
    scales = np.where(max_abs > 1e-8, max_abs / 127.0, 1.0).astype(np.float32)
    q = np.clip(np.round(w / scales[:, None]), -127, 127).astype(np.int8)
    return q, scales


def dequantize_per_row_int8(q: np.ndarray, scales: np.ndarray) -> np.ndarray:
    return q.astype(np.float32) * scales[:, None]


def export_int8_binary(model: NanoLM, out_path: Path) -> dict[str, int]:
    """Export quantized INT8 model for standalone C++ inference; also report exact byte breakdown."""
    model.eval()
    model.bake_cache()
    eff_emb = model.effective_word_table().detach().cpu().numpy()  # (V, d_emb)
    char_emb = model.char_emb.weight.detach().cpu().numpy()  # (C, d_emb)

    sizes: dict[str, int] = {}
    with out_path.open("wb") as f:
        header = np.array(
            [
                0x4D494F31,  # magic "MIO1"
                model.vocab_size,
                model.n_chars,
                model.d_emb,
                model.d_model,
                model.n_layers,
                model.n_heads,
                model.ffn_dim,
            ],
            dtype="<i4",
        )
        f.write(header.tobytes())

        def write_qmat(name: str, mat: np.ndarray):
            q, s = quantize_per_row_int8(mat)
            f.write(q.tobytes())
            f.write(s.astype("<f4").tobytes())
            sizes[name] = q.nbytes + s.nbytes

        def write_f32(name: str, vec: np.ndarray):
            arr = vec.astype("<f4")
            f.write(arr.tobytes())
            sizes[name] = arr.nbytes

        write_qmat("eff_word_emb", eff_emb)
        write_qmat("char_emb", char_emb)
        write_qmat("proj_in", model.proj_in.weight.detach().cpu().numpy())
        for i, blk in enumerate(model.blocks):
            write_f32(f"b{i}_norm1", blk.norm1.weight.detach().cpu().numpy())
            write_qmat(f"b{i}_wqkv", blk.wqkv.linear.weight.detach().cpu().numpy())
            write_qmat(f"b{i}_wo", blk.wo.linear.weight.detach().cpu().numpy())
            write_f32(f"b{i}_norm2", blk.norm2.weight.detach().cpu().numpy())
            write_qmat(f"b{i}_wgate", blk.w_gate.linear.weight.detach().cpu().numpy())
            write_qmat(f"b{i}_wup", blk.w_up.linear.weight.detach().cpu().numpy())
            write_qmat(f"b{i}_wdown", blk.w_down.linear.weight.detach().cpu().numpy())
        write_f32("norm_f", model.norm_f.weight.detach().cpu().numpy())
        write_qmat("proj_out", model.proj_out.linear.weight.detach().cpu().numpy())
        write_f32("out_bias", model.out_bias.detach().cpu().numpy())

    sizes["total_bytes"] = out_path.stat().st_size
    return sizes


def apply_fake_int8_inplace(model: NanoLM) -> None:
    """Replace model weights with exact INT8-dequantized values to measure true INT8 accuracy."""
    model.eval()
    model.bake_cache()
    with torch.no_grad():
        def dq(t: torch.Tensor) -> torch.Tensor:
            q, s = quantize_per_row_int8(t.detach().cpu().numpy())
            return torch.from_numpy(dequantize_per_row_int8(q, s)).to(t.device, t.dtype)

        model._cached_eff_emb = dq(model._cached_eff_emb)
        model.char_emb.weight.copy_(dq(model.char_emb.weight))
        model.proj_in.weight.copy_(dq(model.proj_in.weight))
        for blk in model.blocks:
            blk.wqkv.linear.weight.copy_(dq(blk.wqkv.linear.weight))
            blk.wo.linear.weight.copy_(dq(blk.wo.linear.weight))
            blk.w_gate.linear.weight.copy_(dq(blk.w_gate.linear.weight))
            blk.w_up.linear.weight.copy_(dq(blk.w_up.linear.weight))
            blk.w_down.linear.weight.copy_(dq(blk.w_down.linear.weight))
        model.proj_out.linear.weight.copy_(dq(model.proj_out.linear.weight))
