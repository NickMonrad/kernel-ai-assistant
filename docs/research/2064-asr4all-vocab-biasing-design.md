# #2064: vocabulary biasing for the asr4all ExecuTorch engine (design note)

Status: design note and go/no-go. No engine code. Refs #2064, #2093, #2285.
Clean-room: this note uses only the engine's own sources, the #2093 comments and the closed spike PRs #2102, #2113 and #2127. It does not read FUTO's driver scripts, transcribe.cpp's asr4all sources, PR #1987 or PR #2060.

## Decision

- Approach: **post-greedy CTC phrase rescoring, scored over the slot frames** (the "b1" design in #2093, Opus-reviewed 23 Nov). Viterbi phrase score with a per-piece boost β, compared against the greedy best path over the same frames. Runs in `finish()` only. Partials are unchanged.
- Rejected as the first step:
  - **Shallow fusion**: needs an external language model. Too heavy on-device, and the engine has none.
  - **Hotword boosting on per-frame logits before argmax**: causal. It cannot recover a wrong first piece, which is the owner's failure ("Funga" for Whangārei, "Rupeo" for Ruapehu). A bonus large enough to matter pulls ordinary words in.
  - **Prefix-trie beam search**: changes token commit timing and the PCEC streaming state. PCEC needs a separate state per live hypothesis, which is the dominant cost. Deferred.
- **Go/no-go for #2093: NO-GO for building decoder-side biasing into the app this build.** Owner decisions of 23 Nov (rewrite only when the strict rule is confident, otherwise "Did you mean …?", behind a setting that starts off) are kept as the target.

## Why no-go now

Evidence is in the #2093 comments and the closed spike PRs (#2102, #2113, #2127):

- The step-2 go conditions were never met. The held-out run through the S21 microphone has not been done.
- S21 scoring p95 ≤ 50 ms has not been measured. On PC the full candidate set is p95 1.4–1.8 s. The rewritable plus impostor probe is p95 53–73 ms, not reliably under 50 ms.
- The kept tuning rule fails both hard constraints: 6 gold substitutions and 6 non-identity false-boost rewrites on the tuning set.
- The 20 recorded false-boost lines have 1–4 lines per class. That is too few to bound a false-boost rate (about 30 per class is needed for the ~11% bound).
- Recall is weak: 37 of 94 gold cell-lines are correct. Suggest-first (S4) reaches 34 of 94 and needs the ≥50% precondition; the "prompt on margin and boundary failures" variant names the right place in 64 of 94 but was not pre-registered.

## Cost (what is measured, what is not)

| Quantity | Measured | Source |
|---|---|---|
| Scoring p95, full candidate set, hint slot | 1.4–1.8 s (PC) | #2113, time_scoring |
| Scoring p95, rewritable + impostor probe | 53–73 ms (PC) | #2113 |
| Scoring p95 on S21 | **not measured** | — |
| Evaluate step (decision) | p50 3.1 ms, p95 15.1 ms over 70,617 rows (PC) | #2127 |
| `finish()` added latency on S23U | **not measured** | — |
| Retained logits | 25 Hz × 257 float32 ≈ 26 KB/s of audio | `samples_per_frame` 640 (`Asr4AllModelConfig`) |
| PCEC state, if replay were used | 166,976 floats ≈ 652 KiB per checkpoint | engine state layout |

The retained-logit figure is the only memory number that comes from the code, not a measurement. The design needs no PCEC checkpoint, because it splices the gazetteer form into the echo slots.

## Verifier rerun (#2064 done-when item)

**Not run.** The rerun needs asr4all biased towards "Jandal", and no biasing exists in the engine. Building it needs owner design approval, which #2064 requires before code. The unbiased baseline from #2012 stands: asr4all accepted 7–8% of genuine low-band wakes; Whisper tiny.en 38% (host) and 46% (S21); KWS #1401 58–70%. The verifier stays Whisper tiny.en until a biased rerun shows otherwise.

## Blockers for owner

1. Approve the b1 design (rescoring in `finish()`, splice rewrite, suggest-first fallback) as the #2064 design.
2. Decide whether the S21 held-out run and the S23U `finish()` latency measurement are in scope for this build. Without them the cost row above stays open.

## Next steps (in order)

1. Post the findings on #2093 (no-go for this build; re-scope to a pre-registered suggest-first test and a smaller competitor set).
2. For te reo words, use the post-recognition glossary (#2285) for unambiguous mishearings. Anything it cannot fix goes to #2093 with its measured failure.
3. Re-open #2064 only after owner approval of item 1 above.
