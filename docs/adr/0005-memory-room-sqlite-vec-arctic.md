---
status: accepted
date: 2026-09-23
decided-by: owner; store shape from PR #1 (8–9 Apr 2026), embedding model from #1559 (23–24 Sep 2026)
---

# Memory lives in Room; sqlite-vec holds a rebuildable cosine index of Arctic Embed M v1.5 vectors

Room is the source of truth for messages, core memories and episodes. Vectors sit in a separate native SQLite
database with `sqlite-vec` `vec0` tables, because Room cannot host virtual tables (PR #1). That index is derived
data: it is rebuilt from Room whenever the embedding model changes. The embedding model is Snowflake Arctic
Embed M v1.5 (#1559). It replaced EmbeddingGemma-300M, which is gated behind a Gemma licence and a Hugging Face
token. #1559 requires that memory "must not require a Hugging Face account, token, or gated licence acceptance".
Distance is cosine. The original thresholds were cosine values. The `vec0` tables ran on L2 instead, and the thresholds
became magic numbers (#647). #301, the switch to cosine, was closed without being implemented. Cosine landed with
#1559. The production thresholds are calibrated only for Arctic with cosine.

## Considered options

- **EmbeddingGemma-300M (previous):** gated, and slower. Median embed time on the S23U was 1,168 ms against
  Arctic's 756 ms. Its artefact is 184 MB against 114 MB. Arctic costs about 26 MiB more peak memory (#1559 Phase A).
- **Arctic Embed v2.0:** rejected for device fit, at 305M parameters (about 311 MB INT8) against 109M (#1559).
  That is "not a claim that v2.0 is lower quality".
- **Gecko:** cloud-only, which rules it out (PR #1 and [ADR-0003](0003-local-first-no-cloud-inference.md)).
- **Universal Sentence Encoder:** dropped in #358, because MiniLM was chosen for intent routing and EmbeddingGemma for RAG.
- **sqlite-vec against other vector stores:** no comparison was recorded. SQLite-VSS was replaced via the NDK
  (PR #1).
- **A graph database:** deferred at first (#419), and only if it unlocked two or more features for less than 5 MB.
  Not planned since 29 December 2026; see [`../MEMORY_PLAN.md`](../MEMORY_PLAN.md).

## Consequences

- Two databases to keep in step. A model SHA change triggers a full re-embed (`EmbeddingIndexMigration`).
- Distances are not comparable across models. Changing the model means recalibrating every threshold
  ([`../research/1559-arctic-phase-b-calibration.md`](../research/1559-arctic-phase-b-calibration.md)).
- The Arctic artefact is hosted at a project URL until a community host accepts it (#1563).

## References

PR #1, #301, #358, #419, #647, #1559, PR #1561, #1563; spec §3.3 in [`../SPECIFICATION.md`](../SPECIFICATION.md);
[`../research/1559-arctic-phase-a-evidence.md`](../research/1559-arctic-phase-a-evidence.md).
