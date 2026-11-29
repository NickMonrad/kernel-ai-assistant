---
status: accepted
date: 2026-04-13
decided-by: owner (closing #218 and #219; architecture pivot #220). Code removed 15 Apr (#358).
---

# No second resident model for device actions: FunctionGemma-270M is dropped

FunctionGemma-270M handled device actions alongside Gemma-4 E4B. Loading its 289 MB model next to E4B during GPU
initialisation caused low-memory kills and engine-creation failures (#219). It also covered device actions only,
not retrieval (#218). It was dropped, and the job went to the CPU-only QuickIntentRouter
([ADR-0009](0009-deterministic-routing-before-llm.md)). That router needs no model memory and answers in
milliseconds.

## Considered options (#219, A–F)

- Defer FunctionGemma's load and reserve memory for it (A, judged "hacky").
- A smaller or further-quantised model (B), or incremental GPU initialisation (C).
- **Rule-based routing with zero model memory (D, chosen).**
- A LoRA fine-tune (E), or loading only on wake word (F).

## Consequences

- E4B loads first and alone, so there is one GPU model at a time ([ADR-0004](0004-resident-gemma-on-litert-lm.md)).
- Any future helper model must show it can coexist with E4B on 8 GB devices before it ships.

## References

#218, #219, #220, #341, #345, #358; spec §2.2 note in [`../SPECIFICATION.md`](../SPECIFICATION.md).
