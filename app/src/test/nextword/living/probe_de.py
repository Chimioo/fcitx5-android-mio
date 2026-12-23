"""Offline probe for a Chinese causal base model and the native Living engine.

Only read the public replay fixtures. No prompts, training or network calls.
A visible token can be a partial word. Report token and first-character hits
separately so BPE segmentation does not masquerade as IME word accuracy.
"""
import argparse
import subprocess
from pathlib import Path


def load(path, phase):
    for line in path.read_text(encoding="utf8").splitlines():
        _, split, *tokens = line.split()
        if phase != split:
            continue
        words = [w.split(":")[0] for w in tokens]
        for i, word in enumerate(words[:-1]):
            if word == "的":
                yield words[:i + 1], words[i + 1]


def native(exe, rows):
    text = "".join(" ".join(words) + "\n" for words, _ in rows)
    out = subprocess.run([exe], input=text, capture_output=True, check=True, encoding="utf8")
    return [[col.split() for col in row.split("\t")] for row in out.stdout.splitlines()]


def teacher(model_dir, rows):
    import torch
    from transformers import AutoTokenizer, AutoModelForCausalLM
    tok = AutoTokenizer.from_pretrained(model_dir, local_files_only=True, padding_side="left")
    tok.pad_token = tok.eos_token
    model = AutoModelForCausalLM.from_pretrained(
        model_dir, local_files_only=True, torch_dtype=torch.bfloat16
    ).eval().to("cuda")
    def predict(texts):
        with torch.inference_mode():
            for start in range(0, len(texts), 64):
                x = tok(texts[start:start + 64], padding=True, return_tensors="pt",
                        add_special_tokens=False).to("cuda")
                logits = model(**x, use_cache=False, logits_to_keep=1).logits[:, -1]
                for ids in logits.topk(128).indices.tolist():
                    candidates = []
                    for idx in ids:
                        w = tok.decode([idx])
                        if w and all("\u4e00" <= c <= "\u9fff" for c in w):
                            candidates.append(w)
                            if len(candidates) == 3:
                                break
                    yield candidates
    queries = [["".join(prefix[-n:]) for n in [1, 5, len(prefix)]] for prefix, _ in rows]
    texts = list(dict.fromkeys(q for group in queries for q in group))
    cache = dict(zip(texts, predict(texts), strict=True))
    return [[cache[q] for q in group] for group in queries]


def report(name, rows, outputs):
    for minimum in (1, 6):
        sample = [(r, out) for r, out in zip(rows, outputs, strict=True) if len(r[0]) >= minimum]
        if not sample:
            continue
        for col in range(3):
            exact = char = changed = 0
            for (_, target), result in sample:
                exact += target in result[col]
                char += any(w[0] == target[0] for w in result[col])
                changed += result[col] != result[1]
            print(name, "min", minimum, "N", len(sample), ("last", "five", "full")[col],
                  "exact", exact, "initial", char, "changed_vs_five", changed)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("fixture", type=Path)
    parser.add_argument("native")
    parser.add_argument("--teacher", type=Path)
    parser.add_argument("--examples", type=Path)
    parser.add_argument("--phase", default="test")
    args = parser.parse_args()
    data = list(load(args.fixture, args.phase))
    extra = [] if not args.examples else [(r.split(), "") for r in
             args.examples.read_text(encoding="utf8").splitlines() if r.strip()]
    for name, run, path in [("Living", native, args.native), ("Base", teacher, args.teacher)]:
        if not path:
            continue
        results = run(path, data + extra)
        report(name, data, results[:len(data)])
        for (words, _), result in zip(extra, results[len(data):]):
            print(name, "".join(words), *result[-1])
