# #2064: vocabulary biasing for the asr4all ExecuTorch engine (design note)

Status: design note and verdict. No engine code. Refs #2064, #2093, #2285; parent epic #1977.
Clean-room: uses only the engine's own sources, the #2093 comments and the spike PRs #2102, #2113 and #2127 (branches `spike/2093-suggest-first`, `spike/2093-bias-oracle`). Not read, excluded: FUTO's driver scripts (including `asr4all_executorch.py`), transcribe.cpp's asr4all sources, PR #1987, PR #2060, and the #2002 probe.

## Decision

- Approach: **b1, post-greedy CTC phrase rescoring over the slot frames** (Opus-reviewed 23 Nov). Viterbi score per candidate with per-piece boost β = 5, compared with the greedy best path over the same frames. Runs in `finish()` only; partials are unchanged. The frozen rule is in "b1 frozen rule" below.
- Verdict: **place-name biasing ships only on S23U-class or better phones, behind a measured speed gate at first use (p95 ≤ 50 ms), with `HardwareTier.FLAGSHIP` as a pre-filter only; recording is in Build 14.** Owner decision, 4 Dec 2026 11:00 UTC: [#2093 comment](https://github.com/NickMonrad/kernel-ai-assistant/issues/2093#issuecomment-7409506712). This replaces the verdict wording of the 10:19 UTC decision ("no default-on biasing in Build 13", [#2093 comment](https://github.com/NickMonrad/kernel-ai-assistant/issues/2093#issuecomment-7408539037)); its timing still holds: the recording session and any build behind the off setting are Build 14 (step 6). Phones below the bar keep the glossary corrections. The setting starts off (owner target, 23 Nov) and switches on only under the switch-on rule in step 3, which also says default-on needs a separate owner decision.
- Owner target, 23 Nov, unchanged: rewrite only when the strict rule is confident; otherwise "Did you mean …?"; behind a setting that starts off.
- Rejected as the first step (reasons in "Rejected alternatives").

## Basis for the verdict

Binding conditions (they gate switching the feature on; none has been run or shown to fail):

1. Held-out run, S23U playing into the S21 microphone, under the frozen v4/v4.1 rules. **Not run** (Build 14).
2. Scoring p95 ≤ 50 ms on an S23U-class release build (owner, 4 Dec 11:00 UTC: the cost gate; the S21 stays the gated-off test phone). **Measured, kept as evidence: S23U 47.9 ms p95 (pruned, debug JIT build), at budget. S21 83.5 ms p95 (pruned, debug JIT build), above budget; the S21 is the gated-off reference phone, not a blocker.** Not yet measured on a release (non-debuggable) build or on real slot audio, so not settled; see Measurement 3 caveats.
3. Owner switch-on decision after 1 and 2.

Supporting evidence (not the v3 criteria):

- Tuning set (#2113): the kept rule has 6 of 672 gold substitutions and 6 of 444 non-identity rewrites. The substitutions come from two noisy size-L clips and the rewrites from one noisy clip. The set is synthetic voice-clone audio with babble added. This is "not demonstrated to fail", not "measured to fail".
- False-boost lines: 20 recorded, 1–4 per class. Upper 95% bounds with zero failures are 97.5% (n=1), 60.2% (n=4) and 11.6% (n=30). The counts are uninformative; about 30 per class is needed for an ~11% bound.
- Recall: 37 of 94 gold cell-lines correct. Suggest-first S4 offers the right place on 34 of 94; the v4 precondition is ≥ 50%. S5 (rewrite or prompt on margin/boundary failures, a reported arm in v4.1) names the right place on 64 of 94, but that count includes margin and boundary suggestions, so it is not a rate of ranking first.

## Cost

| Quantity | Value | Basis | Device |
|---|---|---|---|
| Scoring p95, full candidate set, hint slot | 1.4–1.8 s | PC numpy, single thread, Python loop over frames (#2113) | PC numpy, not a device proxy |
| Scoring p95, rewritable + impostor probe | 53–73 ms | PC numpy (#2113) | PC numpy, not a device proxy |
| Scoring p95 with exact-bound pruning (#2127; 0 of 1,324 decisions changed) | hint 46–59 ms; trigger 35–46 ms; full slot 96–103 ms; p50 23–40 ms | PC numpy (`spike/2093-suggest-first` README:707–745) | PC numpy, not a device proxy |
| Evaluate step (decision) | p50 3.1 ms, p95 15.1 ms over 70,617 rows | PC (#2127) | PC numpy, not a device proxy |
| Opus estimate, Kotlin scoring | 10–30 ms on S21 | #2093 comment 23 Nov 08:29 | estimate, not measured |
| Kotlin span-best + pruning, S21, p95 | pruned p50 18.0 ms, p95 83.5 ms; full scan 2051 ms p50, 2775 ms p95 (debug JIT) | Measurement 3 below | on device |
| Kotlin span-best + pruning, S23U, p95 | pruned 9.7 ms p50, 47.9 ms p95; full scan 1267 ms p50, 1717 ms p95 (debug JIT) | Measurement 3 below | on device |
| `finish()` latency today, S23U (`stt_decode_done`) | not measured (see Measurement 2) | Measurement 2 below | on device |
| Candidate asset, 21,248 entries / 70,617 rows | 857,861 bytes packed (858 KB): 5-byte row header + 1 byte per label | Offline segmentation of the #2113 candidate set (Measurement 1) | offline; in-memory layout not measured |
| Retained logits | 25 Hz × 257 × float32 = 25.7 kB per second of audio | 640 samples/frame at 16 kHz (`core/voice/src/test/resources/asr4all/m/release_geom.json:1`, read at `Asr4AllModelConfig.kt:149–150`); 257 vocab, blank 256 (`config.json`) | derived from code |
| PCEC state (replay path only) | 166,976 floats = 652.25 KiB per checkpoint | `Asr4AllProgram.kt:223–227` | derived from code |

Memory: the two terms that apply to b1 are the candidate asset and the retained logits. The capture length cap is not confirmed in code, so total retained-logit memory per utterance is not stated. The PCEC state applies only to the rejected replay path.

## Rejected alternatives

- **Shallow fusion** (Zhao et al., Interspeech 2019, https://www.isca-archive.org/interspeech_2019/zhao19d_interspeech.html). Contextual shallow fusion needs no external language model: the bias list compiled into a weighted trie or FST plays that role. It is rejected here because fusion scores beam hypotheses, and this decoder is greedy with a single path. Fusion on this decoder becomes either the prefix-trie beam (below) or a trie-biased greedy decoder, which is causal like the next item.
- **Per-frame boost on logits before argmax** (#2064 hook point 1). Causal: it cannot recover a wrong first piece ("Funga" for Whangārei, "Rupeo" for Ruapehu). Posteriors are peaky: on the committed fixture (`core/voice/src/test/resources/asr4all/fixtures/1272-128104-0000_m_stream_c16r4_logits.f32`, 160 frames), 56 frames are non-blank, with median top-1 −0.002 and median second-best −6.64 nats. A per-piece boost therefore has to exceed about 6.6 nats to flip a typical frame, and at that size it pulls in ordinary words.
- **Biased-token flags in the PCEC lattice** (#2064 hook point 2). [INFERENCE, not costed] Flags on a lattice need per-hypothesis PCEC state (652 KiB each, `Asr4AllProgram.kt:223–227`), the same dominant cost as the prefix-trie beam.
- **Prefix-trie beam search.** Changes token commit timing (`CtcStreamDecoder.kt:36–39`: a token is handed to PCEC when the next one starts) and needs PCEC state per live hypothesis. Deferred.

## b1 frozen rule (the rule that was measured)

- Candidates: NZ place names (rewritable), LINZ and Australian GeoNames competitors, and impostors (world cities, common destinations, frequent words; `lexicon.py:31`). Each name gets letter-level respelling variants (`lexicon.py:55–58`), capped at `VARIANT_CAP = 12`.
- Score: CTC Viterbi over the slot frames; score = raw span score + β·n_pieces, with β = 5.0 (`suggest_v41.py:27`).
- Vetoes: an exact folded match of the slot text to a competitor or impostor vetoes the rewrite (`oracle.py:18–20`). Homograph veto: NZ rows whose folded name is also an AU or foreign GeoNames name (`oracle.py:318, 350`).
- Accept: the top candidate is an NZ place with score > 0, beats the runner-up of any kind by MARGIN = 1.0 (`suggest_v41.py:28`), and its span ends at a greedy word boundary and covers at most name words + 1 (`oracle.py:421–432`).
- Decision arms: S4 = suggest_v4.decide (rewrite when confident, otherwise suggest). S5 = reported arm: S4, plus PROMPT on a margin or boundary failure when the top is rewritable (`suggest_v41.py:50–54`).
- Pre-registration and amendments, all in `tools/asr4all-bias-oracle/` at commit `a8e35c445c` (branch `spike/2093-suggest-first`): `HELDOUT-PREREG-v3.md`, `HELDOUT-PREREG-v3-amendment-5.md` (tuning), `HELDOUT-PREREG-v3-amendment-6.md` (frozen decision), `HELDOUT-PREREG-v4.md`, `HELDOUT-PREREG-v4.1.md` (arms, criteria, Wilson bounds). The v4.1 file is authoritative for the arms; amendment 6 holds the review corrections.

## Verifier (#2064 done-when item)

**Not run.** The b1 rule above cannot serve the verifier. It runs only in navigate and weather slots, and "Jandal" is not in the place list, so the wake word never reaches b1. Approving b1 as "the #2064 design" therefore leaves #2064's main goal (replacing the ~100 MB Whisper verifier) without a design.

Separate variant to measure:

- Whole-utterance CTC keyword score for "hey jandal": no trigger gate, the whole clip is the slot, same Viterbi scorer.
- Rerun path: `Asr4AllHostHarnessTest` with `LogitsTapBackend` (branch `spike/2093-bias-oracle`). Not the #2012 harness: it drove FUTO's `asr4all_executorch.py` (`docs/evidence/wake-verifier/README.md:58`), which is excluded.
- Unbiased baseline (#2012): asr4all accepts 7–8% of genuine low-band wakes; Whisper tiny.en 38% on host and 46% on S21; KWS #1401 58–70%. The verifier stays Whisper tiny.en until a biased rerun shows otherwise.

## Measurements (this PR)

1. **Candidate asset memory (offline, PC).** 21,248 entries, 70,617 rows, 857,861 bytes packed (858 KB). Segmented with the frozen `oracle.Entries.build` on the NZ GeoNames asset and the impostor list. In-memory Kotlin layout not measured. The #2351 harness layout comes to ≈7.5 MB (derived, not measured); a production layout is not designed yet.
2. **`finish()` baseline, S23U: not measured.** The S23U app build takes the ANDROID_NATIVE voice route (`stt_route`, `route=ANDROID_NATIVE`), with no asr4all directory in app storage. `stt_decode_done` occurs 0 times in the 595 logged events; its emitter (`Asr4allVoiceInputController.kt:831–839`) is on the asr4all route. The review's "read it from an existing session" does not hold. A baseline needs asr4all selected on the S23U (model download, owner approval) or a driver. Build 14 item.
3. **Scoring p95, S21 and S23U (Kotlin microbenchmark).** Kotlin port of `span_best` and the exact-bound pruning, instrumented androidTest run with `am instrument`, over the committed fixture logits, windows of 54, 75 and 101 frames (12 windows, 5 reps). Parity: Full scan vs Python: top, runner-up and both scores on all 12 windows. Pruned vs full: top and its score, margin class; runner-up only when margin < 1.0. S23U (SM-S918B), debug JIT build: full scan p50 1267 ms / p95 1717 ms; pruned p50 9.7 ms / p95 47.9 ms. S21 (SM-G991B), debug JIT build: full scan p50 2051 ms / p95 2775 ms; pruned p50 18.0 ms / p95 83.5 ms. Both: 1–2 rounds; 256–2033 rows scored. Code: `spike/2093-kotlin-span-bench` (draft PR #2351, Refs #2093), not in this PR.

   Workload is one LibriSpeech clip with at most 2,033 rows and 101 frames, below the PC owner-slot p95 (2,732 / 4,927 rows, 123 frames). p95 ≈ the slowest of 12 windows. Times exclude the decision step. Debuggable build with app background work running and no clock or heat control. Error direction is mixed; not a pass/fail result against 50 ms.

## Build 14 next steps

1. **Held-out recording session (owner).** S23U playing into the S21 microphone; frozen v4/v4.1 rules; bare-name lines and about 30 false-boost lines per class (the 216-line set in #2127).
2. **Held-out scoring** (about half a day): P1–P3 per arm and per size, primary slot hint; precondition offered-right ≥ 50% at both sizes.
3. **Switch-on rule.** The setting may turn on only when the arm being shipped passes P1–P3 on the held-out run, the precondition is met, and the capability gate (step 5) passes on the device. Default-on needs a separate owner decision.
4. **Cost gate (S23U-class).**
   - Re-run the #2351 benchmark on a non-debuggable S23U build over owner-slot-sized windows: hint up to ~2,700 rows, full slot up to ~4,900 rows and 123 frames.
   - Time scoring plus the decision (vetoes, homograph check, boundary).
   - Pass: p95 ≤ 50 ms. If over: optimise (float32, no allocation per call, prefix sharing) and re-measure. If still over, the owner either changes the budget or shrinks the candidate set before anything is built.
5. **Capability gate design.** Fixture timing at first use (p95 ≤ 50 ms on a small built-in fixture), with `HardwareTier.FLAGSHIP` as a pre-filter only. Biasing ships only on phones that pass; below the bar, glossary corrections only (fallback = glossary).
6. **Build behind the off setting**, Build 14 only, after steps 1, 2, 4 and 5 pass (step 3 is checked on the built feature). Suggest-first first, if its precondition is met.
7. **Verifier variant.** Whole-utterance "hey jandal" score with the clean-room rerun path above. Verifier stays Whisper until it beats the #2012 baseline.
8. **Te reo.** Unambiguous mishearings go to the post-recognition glossary (#2285, #2063). Anything it cannot fix goes to #2093 with its measured failure.

Re-open #2064 for code only after owner approval of the b1 frozen rule and the verifier variant.
