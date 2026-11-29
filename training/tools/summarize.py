"""Aggregate manifest.jsonl into keep-rate tables (counts and rates only)."""
import collections
import sys

sys.path.insert(0, str(__import__("pathlib").Path(__file__).parent))
import common as C  # noqa: E402


def rate(k, n):
    return f"{100.0 * k / n:.1f}%" if n else "n/a"


def table(rows, header):
    out = ["| " + " | ".join(header) + " |", "|" + "---|" * len(header)]
    return out, rows


def main():
    manifest = C.load_manifest()
    lines = []
    pos = [r for r in manifest if r["kind"] == "positive"]
    neg = [r for r in manifest if r["kind"] == "negative"]

    def group(rows, keyfn):
        d = collections.OrderedDict()
        for r in rows:
            k = keyfn(r)
            d.setdefault(k, [0, 0])
            d[k][0] += 1
            d[k][1] += 1 if r["kept"] else 0
        return d

    lines.append("## Positives: per engine\n")
    lines.append("| Engine | Attempted | Kept | Keep rate |")
    lines.append("|---|---|---|---|")
    for k, (n, kept) in group(pos, lambda r: r["engine"]).items():
        lines.append(f"| {k} | {n} | {kept} | {rate(kept, n)} |")
    lines.append("")

    lines.append("## Positives: per engine and voice\n")
    lines.append("| Engine | Voice | Attempted | Kept | Keep rate |")
    lines.append("|---|---|---|---|---|")
    for (e, v), (n, kept) in group(pos, lambda r: (r["engine"], r["voice"])).items():
        lines.append(f"| {e} | {v} | {n} | {kept} | {rate(kept, n)} |")
    lines.append("")

    lines.append("## Positives: per engine and spelling\n")
    lines.append("| Engine | Spelling | Attempted | Kept | Keep rate |")
    lines.append("|---|---|---|---|---|")
    for (e, s), (n, kept) in group(pos, lambda r: (r["engine"], r["spelling"])).items():
        lines.append(f"| {e} | {s} | {n} | {kept} | {rate(kept, n)} |")
    lines.append("")

    lines.append("## Positives: rejection reasons\n")
    lines.append("| Engine | Reason | Count |")
    lines.append("|---|---|---|")
    reasons = collections.Counter((r["engine"], r["reason"]) for r in pos if not r["kept"])
    for (e, why), c in sorted(reasons.items()):
        lines.append(f"| {e} | {why} | {c} |")
    lines.append("")

    lines.append("## Adversarial negatives: per engine and voice\n")
    lines.append("| Engine | Voice | Attempted | Kept | Keep rate |")
    lines.append("|---|---|---|---|---|")
    for (e, v), (n, kept) in group(neg, lambda r: (r["engine"], r["voice"])).items():
        lines.append(f"| {e} | {v} | {n} | {kept} | {rate(kept, n)} |")
    lines.append("")
    lines.append(f"Adversarial negatives kept, total: {sum(1 for r in neg if r['kept'])}")
    lines.append("")

    body = "\n".join(lines)
    print(body)
    (C.ROOT / "tables.md").write_text(body)


if __name__ == "__main__":
    main()
