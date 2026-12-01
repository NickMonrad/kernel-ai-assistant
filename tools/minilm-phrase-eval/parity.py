"""Parity of the host encoder against the committed intent_phrase_vectors.bin (#2253 method).

Reports the minimum cosine between each host-encoded phrase and its committed vector, the header source hashes
against the current model, vocab and phrase files, and whether the top-one intent of every phrase still matches.
The committed asset's own tolerance is 0.9975 (docs/minilm-intent-phrase-vectors.md). After a phrase edit and
before regeneration the header hashes and phrase counts no longer match; the script reports that and exits 1.

Usage: uv run --project tools/minilm-phrase-eval python tools/minilm-phrase-eval/parity.py
"""

from __future__ import annotations

import sys
from pathlib import Path

import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parent))

from minilm_host import (  # noqa: E402
    MODEL,
    REPO_ROOT,
    PHRASES,
    VECTORS,
    VOCAB,
    Encoder,
    committed_source_hashes,
    load_phrase_intents,
    read_committed_vectors,
    sha256_file,
)

TOLERANCE = 0.9975


def main() -> int:
    intents = load_phrase_intents()
    committed = read_committed_vectors()
    header_hashes = committed_source_hashes()
    current_hashes = (sha256_file(MODEL), sha256_file(VOCAB), sha256_file(PHRASES))
    labels = ("model", "vocab", "phrases")
    stale = False
    for label, header, current in zip(labels, header_hashes, current_hashes):
        status = "match" if header == current else "MISMATCH"
        stale = stale or header != current
        print(f"source {label:<7} header vs current: {status}")

    counts_match = {name: len(committed.get(name, [])) for name in intents} == {n: len(p) for n, p in intents.items()}
    print(f"intent phrase counts match committed asset: {counts_match}")
    if not counts_match or stale:
        print("committed vectors are stale for the current sources; regenerate before parity is meaningful")
        return 1

    encoder = Encoder()
    worst = 1.0
    top1_mismatch = []
    for name, phrases in intents.items():
        for index, phrase in enumerate(phrases):
            host = encoder.embed(phrase.lower().strip())
            worst = min(worst, float(np.dot(host, committed[name][index])))
    host_matrix = {name: np.stack([encoder.embed(p.lower().strip()) for p in phrases])
                   for name, phrases in intents.items()}
    for name, phrases in intents.items():
        for index in range(len(phrases)):
            query_host = host_matrix[name][index]
            host_best = max(host_matrix, key=lambda k: float((host_matrix[k] @ query_host).max()))
            committed_best = max(committed, key=lambda k: float((committed[k] @ committed[name][index]).max()))
            if host_best != committed_best:
                top1_mismatch.append((name, phrases[index]))
    total = sum(len(p) for p in intents.values())
    print(f"phrases: {total}  min cosine host vs committed: {worst:.6f}  (tolerance {TOLERANCE})")
    print(f"top-one intent disagreements host vs committed: {len(top1_mismatch)}")
    for name, phrase in top1_mismatch:
        print(f"  {name}: {phrase}")
    print(f"vectors: {VECTORS.relative_to(REPO_ROOT)}")
    return 0 if worst >= TOLERANCE and not top1_mismatch else 1


if __name__ == "__main__":
    raise SystemExit(main())
