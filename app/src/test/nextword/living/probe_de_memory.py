"""Test a per-speaker retrieval bank for 的. Only the earlier fit split is indexed."""
import argparse
from collections import Counter
import numpy as np
from probe_de import native
from pathlib import Path


def examples(path):
    counts = Counter()
    for line in path.read_text(encoding="utf8").splitlines():
        who, phase, *tokens = line.split()
        counts[who, phase] += 1
        words = [t.split(":")[0] for t in tokens]
        for i, w in enumerate(words[:-1]):
            if w == "的":
                yield phase, who, counts[who, phase], words[:i + 1], words[i + 1]


def encode_living(path, rows, lab):
    import torch
    from data_utils import encode_clause_batch
    from model import NanoLM, Vocab, apply_fake_int8_inplace
    vocab = Vocab.load(lab)
    model = NanoLM(vocab.n_words + 2, vocab.n_chars, vocab.word_chars, vocab.word_char_len)
    model.load_state_dict(torch.load(path, weights_only=True, map_location="cpu"))
    model.eval()
    apply_fake_int8_inplace(model)
    vectors = []
    for i in range(0, len(rows), 128):
        words = [r[-2][-24:] for r in rows[i:i+128]]
        ids = [[vocab.lookup(w) for w in sentence] for sentence in words]
        _, queries = encode_clause_batch(model, ids, words, vocab, torch.device("cpu"))
        vectors.extend(q[-1].numpy() for q in queries)
    return np.stack(vectors)


def encode(path, rows):
    import torch
    from transformers import AutoTokenizer, AutoModel
    tok = AutoTokenizer.from_pretrained(path, local_files_only=True, padding_side="left")
    tok.pad_token = tok.eos_token
    model = AutoModel.from_pretrained(path, local_files_only=True, torch_dtype=torch.bfloat16)
    model.eval().to("cuda")
    vectors = []
    with torch.inference_mode():
        for i in range(0, len(rows), 64):
            texts = ["".join(r[-2]) for r in rows[i:i+64]]
            batch = tok(texts, return_tensors="pt", padding=True,
                        add_special_tokens=False).to("cuda")
            out = model(**batch, use_cache=False, output_hidden_states=True)
            vectors.append(out.hidden_states[-2][:, -1].float().cpu().numpy())
    return np.concatenate(vectors)


def evaluate(rows, vectors, native_exe, replay_path):
    fit = [i for i, r in enumerate(rows) if r[0] == "fit"]
    vectors -= vectors[fit].mean(axis=0)
    vectors /= np.maximum(np.linalg.norm(vectors, axis=1, keepdims=True), 1e-8)
    speakers = sorted({r[1] for r in rows})
    banks = {s: np.array([i for i in fit if rows[i][1] == s]) for s in speakers}
    print("memory rows", len(fit), "speakers", len(speakers))

    def retrieve(ids, swapped):
        neighbors = {}
        for j, speaker in enumerate(speakers):
            queries = [i for i in ids if rows[i][1] == speaker]
            bank = banks[speakers[(j + int(swapped)) % len(speakers)]]
            similarity = vectors[queries] @ vectors[bank].T
            for i, scores in zip(queries, similarity):
                top = scores.argsort()[::-1][:16]
                weights = np.exp((scores[top] - scores[top[0]]) / 0.09)
                votes = Counter()
                for pos, weight in zip(top, weights / weights.sum()):
                    votes[rows[bank[pos]][-1]] += float(weight)
                neighbors[i] = votes
        return neighbors

    def score(ids, base, neighbors, strength):
        hit = long_hit = first = 0
        for i, words in zip(ids, base, strict=True):
            ranking = dict(zip(words, (1., .65, .45)))
            if strength:
                for word, vote in neighbors[i].items():
                    ranking[word] = ranking.get(word, 0.) + strength * vote
            selected = sorted(ranking, key=ranking.get, reverse=True)[:3]
            ok = rows[i][-1] in selected
            first += rows[i][-1] == selected[0]
            hit += ok
            long_hit += ok and len(rows[i][-2]) > 5
        return hit, long_hit, first

    for phase in ("dev", "test"):
        ids = [i for i, r in enumerate(rows) if r[0] == phase]
        base = [x[-1] for x in native(native_exe, [rows[i][-2:] for i in ids])]
        own = retrieve(ids, False)
        if phase == "dev":
            choices = (0, .6, 1., 1.5, 2., 3.)
            best = max(choices, key=lambda w: score(ids, base, own, w)[0])
            print("dev", [(w, score(ids, base, own, w)) for w in choices], "weight", best)
            continue
        other = retrieve(ids, True)
        def compare(label, predictions):
            print(label, len(ids), "top3 / long top3 / top1", "base", score(ids, predictions, own, 0),
                  "own", score(ids, predictions, own, best), "swapped", score(ids, predictions, other, best))
        compare("frozen", base)
        if replay_path:
            replay = {}
            for line in replay_path.read_text(encoding="utf8").splitlines():
                r = line.split("\t")
                if r[-1] == "的":
                    replay[r[0], int(r[1]), int(r[2])] = r
            aligned = [replay[s, c, len(prefix)] for _, s, c, prefix, _ in (rows[i] for i in ids)]
            if any(r[12] != rows[i][-1] for i, r in zip(ids, aligned, strict=True)):
                raise ValueError("Replay and fixture targets differ")
            compare("online", [r[9:12] for r in aligned])
            compare("fused", [[w.removeprefix("+") for w in r[6:9]] for r in aligned])


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("fixture", type=Path)
    parser.add_argument("native")
    parser.add_argument("teacher", type=Path)
    parser.add_argument("--replay", type=Path)
    args = parser.parse_args()
    rows = list(examples(args.fixture))
    vectors = (encode_living(args.teacher, rows, args.fixture.parent) if args.teacher.is_file()
               else encode(args.teacher, rows))
    evaluate(rows, vectors, args.native, args.replay)
