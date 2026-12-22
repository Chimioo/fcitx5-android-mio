"""Package INT8 NanoLM weights + UTF-8 vocab/pinyin/char table into one self-contained MIO2 asset."""

from __future__ import annotations

import struct
import sys
from pathlib import Path

from model import Vocab


def pack(lab_dir: Path, living_dir: Path, out_path: Path) -> None:
    vocab = Vocab.load(lab_dir)
    # Recover exact apostrophe-separated full pinyin (e.g. "chi'huo'guo") for libime PinyinEncoder
    full_py: dict[str, str] = {}
    for name in ("home", "chat"):
        with (lab_dir / f"{name}.tsv").open(encoding="utf8") as tf:
            for line in tf:
                parts = line.strip().split("\t")
                if parts[1] != "fit":
                    continue
                for tok in parts[2:]:
                    w, py = tok.split(":")
                    full_py.setdefault(w, py)

    raw = (living_dir / "nano_backbone_int8.bin").read_bytes()
    hdr = struct.unpack_from("<8i", raw, 0)
    assert hdr[0] == 0x4D494F31, f"Unexpected magic {hdr[0]:#x}"
    V, C, d_emb, d_model, n_layers, n_heads, ffn_dim = hdr[1:]
    assert V == vocab.n_words + 2 and C == vocab.n_chars
    weights_payload = raw[32:]

    out_path.parent.mkdir(parents=True, exist_ok=True)
    with out_path.open("wb") as f:
        f.write(
            struct.pack(
                "<9i",
                0x4D494F32,  # magic "MIO2"
                V,
                C,
                d_emb,
                d_model,
                n_layers,
                n_heads,
                ffn_dim,
                len(vocab.chars),
            )
        )
        # Char table
        for ch, cid in vocab.chars.items():
            b = ch.encode("utf8")
            assert len(b) < 256
            f.write(struct.pack("<B", len(b)))
            f.write(b)
            f.write(struct.pack("<H", cid))
        # Word + apostrophe-separated full pinyin table (0..V-1)
        for i in range(V):
            w = vocab.words[i]
            wb = w.encode("utf8")
            py_str = full_py.get(w, vocab.pinyins[i]) if 0 < i <= vocab.n_words else ""
            pb = py_str.encode("ascii")
            assert len(wb) < 256 and len(pb) < 256
            f.write(struct.pack("<B", len(wb)))
            f.write(wb)
            f.write(struct.pack("<B", len(pb)))
            f.write(pb)
        # INT8 quantized weights payload
        f.write(weights_payload)

    sz = out_path.stat().st_size
    print(f"Packed {out_path} ({sz:,} bytes = {sz / (1024 * 1024):.3f} MiB)", flush=True)


if __name__ == "__main__":
    pack(Path(sys.argv[1]), Path(sys.argv[2]), Path(sys.argv[3]))
