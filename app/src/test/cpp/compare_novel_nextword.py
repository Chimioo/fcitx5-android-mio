import csv
import sys


def load(path):
    rows = []
    with open(path, encoding="utf-8") as f:
        for r in csv.reader(f, delimiter="\t"):
            if len(r) >= 8:
                rows.append((r[0], r[1], r[2], int(r[3]), int(r[4]), int(r[5]), int(r[6]), r[7]))
    return rows


def summarize(base_path, cand_path):
    base = load(base_path)
    cand = load(cand_path)
    assert len(base) == len(cand), (len(base), len(cand))

    def bucket_stats(name, pred):
        n = b1 = b3 = c1 = c3 = w1 = l1 = w3 = l3 = 0
        b_echo = c_echo = 0
        for b, c in zip(base, cand):
            assert b[:5] == c[:5] and b[7] == c[7]
            if not pred(b):
                continue
            n += 1
            br, cr = b[5], c[5]
            b_echo += b[6]
            c_echo += c[6]
            bh1, ch1 = (br == 1), (cr == 1)
            bh3, ch3 = (0 < br <= 3), (0 < cr <= 3)
            b1 += bh1
            c1 += ch1
            b3 += bh3
            c3 += ch3
            w1 += (not bh1 and ch1)
            l1 += (bh1 and not ch1)
            w3 += (not bh3 and ch3)
            l3 += (bh3 and not ch3)
        print(f"{name} N={n}")
        print(f"  top1: {b1} ({100*b1/n:.3f}%) -> {c1} ({100*c1/n:.3f}%)  won={w1} lost={l1} net={c1-b1:+d} ({100*(c1-b1)/n:+.3f} pp)")
        print(f"  top3: {b3} ({100*b3/n:.3f}%) -> {c3} ({100*c3/n:.3f}%)  won={w3} lost={l3} net={c3-b3:+d} ({100*(c3-b3)/n:+.3f} pp)")
        print(f"  top3 echo/query: {b_echo/n:.4f} -> {c_echo/n:.4f} ({100*(c_echo-b_echo)/max(1,b_echo):+.2f}%)")

    bucket_stats("ALL", lambda r: True)
    bucket_stats("NOVEL_ALL (target not recent content)", lambda r: r[4] == 0)
    bucket_stats("NOVEL_CONTENT (target >=2 Han, not recent)", lambda r: r[3] == 1 and r[4] == 0)
    bucket_stats("RECENT_CONTENT (target >=2 Han, in last 12)", lambda r: r[3] == 1 and r[4] == 1)


if __name__ == "__main__":
    summarize(sys.argv[1], sys.argv[2])
