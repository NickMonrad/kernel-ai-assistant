---
status: accepted
date: 2026-04-14
decided-by: owner (#220, #353; router shipped PR #354, classifier #359/#362)
---

# Requests go through a deterministic router before the language model

Simple device actions (timer, alarm, torch, battery and similar) used to go through E4B, at about 2 s of GPU time
each. They could be handled on the CPU in milliseconds (#353). Every request now passes through the
QuickIntentRouter first:

1. **Regex patterns**, in priority order. The most generic patterns (smart home) go last.
2. **A MiniLM-L6 sentence-embedding classifier** as the fallback (#359, #362). The plans called it
   "BERT-tiny". TinyBERT and MobileBERT were rejected because they are not sentence-embedding models
   ([`../research/bert-intent-classifier-research.md`](../research/bert-intent-classifier-research.md)).
3. **The Intent Recovery Orchestrator** (#1094, PR #1095), added later between the router's fall-through and the
   model, because quantised Gemma was unreliable at tool calls.
4. **Gemma E4B native tool calling**, as the last tier.

#220 and #353 weighed regex against a classifier and kept both, in that order. No source records a reason for
not using a single ML router.

## Consequences

- Deterministic intents are fast, cheap and testable without a model.
- Regex patterns must use `find()`, not `matchEntire()` (#353).
- Thresholds are documented in spec §4.1: router gate 0.85, MiniLM confidence 0.50 (lowered in #1094
  so that the orchestrator sees weak guesses).
- Fast-path intents (`FAST_PATH_INTENTS`) use the same 0.85 gate and need no confirmation. The former
  `FAST_PATH_THRESHOLD` (0.75) never took effect behind that gate; #2248 resolved this by removing the constant.
  A 0.75 floor was rejected: in the measured 0.75–0.85 band it routed wrong intents.
- The latency claims ("<5 ms" for regex, "~12 ms" for the classifier) are estimates, not measurements. Only the
  classifier's start-up time is measured (6.2 s, then 0.25 s with precomputed vectors, PR #1632).

## References

#220, #353, PR #354, #356, #358, #359, #362, #1094, PR #1095, PR #1632; spec §4.1–4.2 in
[`../SPECIFICATION.md`](../SPECIFICATION.md); [`../minilm-intent-phrase-vectors.md`](../minilm-intent-phrase-vectors.md).
