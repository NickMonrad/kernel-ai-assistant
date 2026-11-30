# Hey Jandal wake classifier: OpenWakeWord V5 retrain (#1669)

Status: **Phases 1–7 complete. No candidate is adopted; the bundled `hey_jandal.onnx` stays.** Phase 1 (below) is the source and licence review. Phases 2–7 record training and evaluation, and Phase 7 supersedes the earlier tables.

## What was checked

| Item | Finding | Source |
|---|---|---|
| Upstream repo identity | `dscripka/openWakeWord`, owner `dscripka`, Apache-2.0 code, not archived. Last push 2025-12-30. | `gh api repos/dscripka/openWakeWord`; clone of `main` (242 commits, read-only) |
| Upstream releases and tags | Latest tag `v0.6.0` (2024-02-11). Tags `v0.3.1`–`v0.6.0`. No release or tag after 2024-02. | `gh api .../releases`, `git tag` |
| Upstream remote branches | 13 branches, newest `self_confirm` (2025-10-22). None named or describing a V5 pipeline or a hard-negative fine-tuning stage. | `git branch -r`, branch commit dates |
| "V5" text in upstream | No match for "pipeline v5" or "hard negative" in `README.md`, `CHANGELOG.md`, `openwakeword/`, `notebooks/`. | `grep` over the clone |
| Source of the V5 claim | The #1669 body cites an email, "Less false activations: Pipeline V5", dated 27 Oct 2026, "supplied by the maintainer". No public primary source for it was found. | #1669 body |
| openwakeword.com | A separate hosted "Training Center" (GPU Optuna training, library pages). Not the upstream repo. It describes no V5 recipe or licence. | `openwakeword.com/train`, library pages (web search) |
| Upstream recipe data | `notebooks/automatic_model_training.ipynb` and `openwakeword/train.py` use: `openwakeword_features_ACAV100M_2000_hrs_16bit.npy` (~2,000 h), `validation_set_features.npy` (~11 h), MIT RIR, AudioSet `bal_train`, FMA, and a piper-sample-generator model. | upstream notebook cells |
| ACAV100M feature set licence | HF dataset `davidscripka/openwakeword_features`: **`cc-by-nc-sa-4.0`**. Its validation set includes DiPCo, Santa Barbara Corpus and MUSDB. | HF dataset card |
| MIT IR dataset licence | HF `davidscripka/MIT_environmental_impulse_responses`: **`license: unknown`**. | HF dataset card |
| Upstream model licence | Upstream README (`v0.5.1`, line 242): pre-trained models are CC BY-NC-SA 4.0 "due to the inclusion of datasets with unknown or restrictive licensing". | `docs/legal/wakeword-licence-review.md` |
| Current `hey_jandal.onnx` | Trained in `e969d15e8` (#984/#1000). Stage 3 only; Stage 1/2 are upstream v0.5.1 files (SHA-256 in `docs/legal/wakeword-licence-review.md`). Positives are 780 Piper-TTS clips from 11 voices plus 174 real-recording augmentations. | `training/wakeword/README.md`, `training/train.py` |
| Piper voices in the current positives | `docs/legal/piper-voice-review.md` (#1263): **no Piper voice is release-OK**. Ten voices descend from Lessac or Ryan (non-commercial research or NC datasets). Amy has no traceable licence. The MIT tag on `rhasspy/piper-voices` is not a grant. | `docs/legal/piper-voice-review.md` |
| Negative corpus used for the current model | Not recorded in `training/wakeword/README.md` (the #2021 review flags this). `train.py` prefers the ACAV pre-computed features. | `docs/legal/wakeword-licence-review.md`, `training/train.py` |
| Owner data rule (#1669 comment) | Positives: owner voice (Qwen3-TTS clone, real recordings), Cori, Inflect, retrained Piper voices once cleared (#2019), Qwen3-TTS designed voices, CC BY 4.0 corpora. Negatives: LibriSpeech, Speech Commands, MUSAN/RIR (each to verify). Avoid WHAM! (CC BY-NC) and unrecorded corpora. | #1669 comment, owner, 21 Nov |
| #2018 / PR #2232 | Fast-path and default threshold set to 0.75 (owner interim pick, commit `cafa5c955`) on PR branch `fix/2018-near-miss-verifier`, merged to `main` (merge commit `b7e2094aa0`). | `git show b7e2094aa0` |
| This worktree | `training/wakeword/data/` and `piper_voices/` are gitignored and absent here. The 954 positives are not in this checkout. | `ls training/wakeword` |

## Compute and disk (this PC)

- CPU: AMD Ryzen 7 5700X3D, 8 cores / 16 threads.
- RAM: 31 GiB total, about 6 GiB available at the time of the check (24 GiB used by other workloads).
- GPU: AMD Radeon RX 9070 (Navi 48). ROCm kernel module loaded. No CUDA. `torch` is not installed; ROCm torch is not verified. `training/` assumes CPU.
- Disk: `/home` and `/tmp` on the same volume, 101 GiB free of 928 GiB (90% used).
- Python: system `python3` is 3.14.10. `training/requirements.txt` needs 3.10+, and `torch`, `onnxruntime`, `piper-tts` and `openwakeword` are not installed. A `python3.12` interpreter exists under `~/.local/bin`. Torch wheels for 3.14 were not checked.
- Estimate [INFERENCE, not measured]: the Stage 3 classifier is small and trains on CPU in minutes. The cost is embedding extraction over clean negatives, roughly 1,000 h of 16 kHz audio, plus the augmentation and download time. On 16 threads this is probably hours, not days. Downloads and the data-licence review are the long part.

## Blockers

**B1. The V5 recipe cannot be verified from a primary source.** The genuine upstream project has no V5 pipeline, hard-negative stage, release, tag or notebook. The only source is an email quoted in the issue. The task requires "OpenWakeWord's current V5 process". Reproducing a described process from a summary would be improvising, and the task rules that out. Needed: the maintainer's V5 recipe (script, config and hard-negative mining procedure) at a pinned upstream revision, or an owner decision to accept the emailed description as the spec.

**B2. The upstream negative and validation data is not commercial-clean.** The pre-computed ACAV100M features are CC BY-NC-SA 4.0 on the HF card. Their validation set includes DiPCo, SBCSAE and MUSDB. The MIT IR set is `license: unknown`. Using them would break the owner's #1669 rule. Clean replacements (LibriSpeech, Speech Commands, MUSAN per subset) must be downloaded, verified per corpus, and turned into openWakeWord features by a new pipeline. That is a new pipeline, not the V5 recipe, so its results would not be a V5 result.

**B3. Positives are not clean.** The existing 954 clips come from Piper voices that the licence review rules out for release. The owner's rule needs cleared positives: owner recordings and Qwen3-TTS voices (#1556), Cori, Inflect, the retrained Piper voices once cleared (#2019), and CC BY 4.0 speaker corpora. None of these is assembled in this checkout. A candidate trained on the current positives could be measured, but it could not ship under the owner's rule.

**B4. A result could not be adopted under current constraints.** Given B1–B3, even a V5-style candidate that wins the comparison would not be shippable. Running Phases 2–3 now would spend compute and device time on a model that cannot ship. The owner needs to decide the order: clean positives and negatives first, then the V5 comparison.

## Decisions requested from the owner

1. Provide the V5 recipe at a pinned revision, or accept the email text as the spec (B1).
2. Approve the clean negative set (LibriSpeech, Speech Commands, MUSAN/RIR, each verified) and the feature pipeline (B2).
3. Confirm the positive plan: which of owner recordings, Qwen3-TTS voices, Cori, Inflect and CC BY corpora to use, and whether #2019 must land first (B3).
4. Confirm whether the Phase 3 comparison may run on the current positives, for measurement only and not for shipping (B4).

## Plan once unblocked

- Phase 2: download the approved negatives, verify each licence, record source/revision/licence in `training/wakeword/README.md`. Extract features with the pinned upstream `Stage 1/2` models. Train the candidate from the clean positives, logging progress to a file, in the background.
- Phase 3: compare candidate and current model with the existing wake validation tooling and the #2012 corpus simulation, at 0.80 and at the #2018 fast-path threshold. Measure near-miss and background false accepts, genuine recall (all voices and the owner), and sweep thresholds 0.50–0.95. Then run on-device checks on S21 first, then S23U, using owner clips, under the device-lock rules.
- Phase 4: replace the bundled model only if the candidate clearly reduces false accepts without losing genuine recall. Update the licence/NOTICE entries, set the threshold, and open the PR under the Build 11 milestone.

## Validation

Phase 1: no code changed. Phase 2–4 validation is in the sections below.

## Phase 2–4 outcome (29 Nov)

**Result: the candidate is not clearly better. The bundled `hey_jandal.onnx` stays.** The on-device gate (S21, S23U) was not run, because the offline gate failed. No device lock taken, nothing installed.

Commits: `bb0d90b41` (Phase 1 threshold correction), this PR's follow-up commit (trainer, ignore rules, this record).

### Engine choice

- **livekit-wakeword: rejected.** It uses LiveKit's own encoders (`livekit-wakeword-encoder-standard`/`-micro`), not the openWakeWord mel→embedding→classifier ONNX chain that `OnnxWakeWordDetector` runs. Its README says the openWakeWord-based implementation is deprecated and incompatible. Training also depends on LiveKit Inference TTS (cloud). Verified at `livekit/livekit-wakeword` v2.1.3, Apache-2.0.
- **openWakeWord stack: chosen.** Upstream `dscripka/openWakeWord` (Apache-2.0 code, last push 2025-12-30) has no V5 recipe. "V5 here" means our hard-negative mining plus fine-tune in `training/train_v5.py`.

### Positives (ASR-verified with faster-whisper tiny.en; keep = jandal/jandle/jandel only)

| Engine | Kept | Attempted | Keep rate | Voices |
|---|---|---|---|---|
| Piper | 120 | 256 | 46.9% | 8 (cori, jenny_dioco, alba, aru, northern_english_male, semaine, joe, lessac) |
| Kokoro-82M | 45 | 45 | 100% (small sample, timer templates, forced phonemes) | 8 |
| Qwen3-TTS 0.6B Base (owner clone, CPU fp32) | 18 | 32 | 56.3% | owner-clone reference; 14 `asr-mismatch`. Phase 5 |
| Inflect | 0 | 0 | unavailable | Micro v2 needs the patched sherpa-onnx AAR; stock sherpa-onnx 1.13 has no Inflect model type |

- Adversarial near-miss negatives: **0 generated.** Not reached.
- Piper licences: per voice in the table in `training/wakeword/README.md`. amy is dropped (no traceable source). Lessac (Blizzard 2013 research licence) and the NC-SA voices (semaine, ryan, hfc_female) are not releasable as downloaded.
- Kokoro spelling comparison is invalid: misaki markup `[Jandal](/ʤˈændəl/)` forces the same phonemes, so only the label changes. Without markup Kokoro rendered "Jandles"/"Jamdle".
- The tiny.en gate rejects about half of Piper clips as `asr-mismatch` (135 rejects, 1 `handle-like`). The kept set therefore favours speech tiny.en already understands.
- Per-engine tables (aggregate only): `positives-keep-rates.md`.

### Training (`training/train_v5.py`)

- Positives: 151 clips, 906 training windows; held-out voices `piper/en_GB-aru-medium` and `kokoro-82m/bm_lewis` (84 windows). Only the last 6 window right-edges per clip are used.
- Negatives: ACAV100M features (CC BY-NC-SA 4.0), 90/10 row split, 500k sampled for training, 562,500 holdout rows. Hard mining over 5,062,500 train rows; top 20,000 kept.
- Architecture: `openwakeword.train.Model(layer_dim=32, n_blocks=1)`. This matches the bundled graph. The export is 205,429 bytes, opset 13, input `[1,16,96]`, ORT vs torch max diff 7.4e-8. SHA-256 `1a21b99dcdc09cf5c50a11814efb50a978895d573aa633baf73240fd74d7b0c6` (run 2; matches `metrics.json`, the eval asset and the file on disk). A first run (run 1, SHA-256 `87c6a410…`) was overwritten by run 2 and is not the evaluated candidate. The runtime I/O is unchanged, so no Kotlin change is needed.
- Base 6000 steps (lr 1e-3), fine-tune 4000 steps (lr 3e-4, neg pool 0.60 random / 0.25 hard, adversarial pool dropped because it is empty).
- Offline holdout: FP per 1M windows is 0 at all thresholds 0.50–0.95 for both base and fine-tuned. Held-out voice recall is 1.0 for both. **These holdouts do not discriminate.** The #2012 corpus is the decision basis.

### Bugs found and fixed during Phase 2

- `load_clip` returned float in [-1, 1], but openwakeword's feature extractor expects int16-scale samples. The first candidate scored 0 on all speech and 1.00 on silence. Fixed in `Embedder.windows` (`x * 32768`). ACAV features are already int16-derived and are unchanged.
- An empty adversarial pool crashed the sampler. Fixed: the pool is dropped when empty.
- ROCm training on this box stalled: 50 steps did not finish in 200 s on the GPU, while CPU ran 50 steps in 0.16 s. Default is now `--device cpu`.
- `training/train.py` (current pipeline) labels every sliding window positive, and its docstring says its 1536→128→1 net matches the official openWakeWord classifier. The bundled graph is the 32-wide, 1-block net (205 KB), so that docstring is wrong. Recorded as a finding; `train.py` is unchanged.
- `training/train.py` also loads WAVs as float in [-1, 1] (`_load_wav`, lines 122–123) with no int16 scaling, the same scale mismatch fixed in `train_v5.py`. Not run here; positives from `train.py` may be at the wrong scale.

### #2012 corpus re-score (1,476 items over full streams; production verifier: tiny.en in the 0.50 band)

Baseline is the bundled model (items and verdicts from the #2012 spike, same asset hashes). Candidate is re-run through `wake_eval.py prepare --assets` and `engine whisper-tiny-en`. Sweep: `scripts/wake_threshold_sweep.py` (merged to `main` with #2232).

Verifier-accepted rates (%), genuine / near-miss, and background-speech accepts (of 118):

| Threshold | Bundled genuine | Candidate genuine | Bundled near-miss | Candidate near-miss | Bundled bg | Candidate bg |
|---|---|---|---|---|---|---|
| 0.70 | 70.2 | 58.2 | 12.0 | 6.3 | 0 | 4 |
| 0.75 (current fast path) | 69.6 | 58.1 | 10.9 | 6.3 | 0 | 4 |
| 0.80 | 68.5 | 58.1 | 10.6 | 6.0 | 0 | 4 |
| 0.85 | 66.2 | 57.6 | 8.4 | 5.7 | 0 | 4 |
| 0.90 | 63.5 | 56.8 | 6.9 | 5.4 | 0 | 4 |
| 0.95 | 37.1 | 56.3 | 0.0 | 5.3 | 0 | 4 |

Owner-natural accepted (of 5) and owner-clone accepted (of 20) at 0.75: bundled 4/5 and 19/20; candidate 2/5 and 17/20.

Above 0.92, the candidate keeps more genuine items (56% at 0.95 versus 37%), but its near-miss rate is also higher there (5.3% versus 0.0%). Below 0.92 it is worse on genuine recall, and it adds 4 background-speech false accepts at every threshold.

**Decision.** The shipped threshold (0.75) loses 11.5 points of genuine recall and two of five owner-natural clips, to buy a 4.6-point near-miss reduction and 4 background false accepts. That fails the owner's rule (fewer false accepts without losing genuine recall). The bundled model is not replaced. The threshold also stays at the current value; this run does not justify a change.

### Open items for the owner

1. **"Handle-like" positives.** The owner's wording includes handle-like clips. #2012 measured "Hey Handle" at 0.93 on the bundled model, so those clips are excluded from positives here. This is a deliberate departure: confirm before any retrain includes them.
2. **Piper voices.** Lessac-derived, semaine (CC BY-NC-SA) and cori are flagged as not releasable as downloaded. Confirm they are acceptable under the non-commercial basis (#2025).
3. **What would change the call.** More ASR-verified positives (Qwen3-TTS needs more RAM or a CPU-only load; Inflect needs the patched AAR), clean-licensed negatives (LibriSpeech, Speech Commands, not yet downloaded), and adversarial near-miss negatives (0 generated).

### Not done

- Device run on S21 and S23U: skipped (offline gate not met).
- Adversarial near-miss negatives: not generated.
- Clean negatives: LibriSpeech dev-clean added in Phase 5 (below). Speech Commands and MUSAN not added.
- No model replacement, NOTICE change, or Kotlin change.

## Phase 5: clean negatives and Qwen positives (run 3, 29 Nov)

**Result: still not clearly better. The bundled `hey_jandal.onnx` stays.** The on-device gate was not run.

### Changes

- `training/train_v5.py --clean_root DIR` adds a negative pool of 16 kHz WAV or FLAC files (every window is a negative; `--clean_stride`, default 4). `embed_dir` now reads FLAC as well. Clean windows enter the fine-tune pool at 15% and hard mining (top 5,000 clean windows by base-model score). Base training is unchanged (ACAV only).
- Adversarial pool still empty (`negatives_adversarial` does not exist), as in run 2.

### Clean negatives

| Corpus | Licence (verified) | Files | Windows used |
|---|---|---|---|
| LibriSpeech dev-clean (OpenSLR 12) | CC BY 4.0, `LICENSE.TXT` in the corpus | 2,703 | 41,512 (every 4th window) |

### Qwen3-TTS positives

- Model: `Qwen/Qwen3-TTS-12Hz-0.6B-Base`, **Apache-2.0** (HF model card). Voice-cloned from the owner's reference clip. CPU fp32, `max_new_tokens=96`.
- Keep rule unchanged: tiny.en transcript must match jandal/jandle/jandel. 18 of 32 kept (56.3%); 14 `asr-mismatch`.
- Timing on this box: model load 6.7 s; one clip 49 s; batches of 4 took 134–310 s (about 35–75 s per clip). Qwen3-TTS 1.7B was not attempted.
- Training positives: 183 clips, 169 for training, 14 held out (`piper/en_GB-aru-medium`, `kokoro-82m/bm_lewis`).
- **Eval caveat:** the owner-clone eval set (`cloned1736-take1..4`) is synthetic speech in the same owner voice. Training on Qwen clone speech of that voice means this set is no longer an independent test. Owner-natural (one real utterance under 5 conditions; effectively n = 1) stays independent.

### Run 3 output

- `hey_jandal_v5.onnx`, 205,429 bytes, opset 13, same I/O as the bundled model. SHA-256 `bb984bb9195a94e3a1160fc09005d9de7ff36c77f1e2ec8016e5624795437cb3`. Stored in the private runs directory, not in git.
- Base 6000 steps, fine-tune 4000 steps, 20,000 ACAV hard negatives plus 5,000 clean.

### #2012 corpus re-score (1,476 items; tiny.en verifier)

Rings: 4,695. The ring keys are `item@frame`, taken from each model's own candidate frames, so the ring set differs per model. This is the harness design, not noise.

Verifier-accepted rates (%), genuine / near-miss, background (of 118):

| Threshold | Bundled genuine | v5 (run 2) genuine | v5b (run 3) genuine | Bundled near-miss | v5 near-miss | v5b near-miss | Bundled bg | v5 bg | v5b bg |
|---|---|---|---|---|---|---|---|---|---|
| 0.70 | 70.2 | 58.2 | 60.8 | 12.0 | 6.3 | 8.1 | 0 | 4 | 10 |
| 0.75 | 69.6 | 58.1 | 60.2 | 10.9 | 6.3 | 7.9 | 0 | 4 | 10 |
| 0.80 | 68.5 | 58.1 | 60.2 | 10.6 | 6.0 | 7.7 | 0 | 4 | 10 |
| 0.90 | 63.5 | 56.8 | 59.7 | 6.9 | 5.4 | 7.3 | 0 | 4 | 9 |
| 0.95 | 37.1 | 56.3 | 59.0 | 0.0 | 5.3 | 7.1 | 0 | 4 | 9 |

At 0.75: owner-natural 2/5 (bundled 4/5); owner-clone 17/20 (bundled 19/20), with the caveat above.

**Decision.** The owner's rule needs fewer false accepts without losing genuine recall. At 0.75 run 3 is 9.4 points lower on genuine than the bundled model. It is 3.0 points lower on near-miss, but it adds 10 background false accepts (bundled 0). Against run 2, it gains 2.1 genuine points and adds 1.6 near-miss points and 6 background accepts. Background is the worst change. Run 3 changed both data sources together, so the effect of each is not separated; no ablation was run. Threshold stays 0.75; no model, NOTICE or Kotlin change.

### Not done

- Qwen3-TTS 1.7B: not attempted.
- Inflect: still blocked on the patched sherpa-onnx AAR.
- Speech Commands and MUSAN: not downloaded.
- Adversarial near-miss negatives: none. Mining them from the #2012 eval set would contaminate it.
- Device runs: not run (offline gate failed).

## Phase 6: V6 data and ablations (run 4, 30 Nov)

Counts and percentages only. Audio, transcripts and clip ids stay in the private fixture tree. The PR #2236 comments carry the full tables.

**Data.** Piper v6: 514 kept of 702 (13 voices). Kokoro v6: 650 kept of 684 (19 voices, `bm_lewis` held out). Qwen3-TTS 0.6B owner clone: 300 kept of 547 attempts, plus 18 earlier clips and 5 probe clips. Qwen 1.7B dropped: about 8.5 min without completing one clip on CPU. Near-miss negatives: Piper 1,300 of 1,300; Kokoro 950 of 950; Qwen owner clone 100 of 100 (50 phrases × 2 takes). Negative pools: MUSAN 2,016 noise files and Speech Commands `_background_noise_` 6 files (2,022 in total), LibriSpeech dev-clean 2,703 files. Augmentation: 1,382 positives, 3 variants each, ASR-gated (reverb 42%, noise 81%, gain and band-limit 89% kept); the 256 new Qwen originals add 482 more kept variants.

**Superseded.** The numbers below predate the labelling fix (window labels within ±0.10 s of the ASR wake end, see `training/train_v5.py`), the speaker holdout, and the amy licence drop. Do not compare them with the reruns; the superseding table is in Phase 7 below.

**Ablations** (threshold 0.75, genuine n = 625, near-miss n = 700, background n = 118):

| candidate | genuine % | near-miss % | background | owner-natural (of 5) | owner-clone (of 20) |
|---|---|---|---|---|---|
| bundled | 69.6 | 10.86 | 0 | 4 | 19 |
| A (base) | 58.08 | 6.29 | 4 | 2 | 17 |
| B (base + owner clone) | 61.92 | 17.29 | 18 | 3 | 18 |
| C (base + Piper/Kokoro near-miss) | 38.24 | 1.57 | 4 | 0 | 11 |
| D1 (full, 50 Qwen near-miss) | 88.96 | 20.86 | 26 | 5 | 20 |
| D2 (full, 100 Qwen near-miss) | 94.88 | 43.29 | 41 | 5 | 20 |

**Decision.** No candidate passes the replacement rule at any threshold from 0.50 to 0.75. Bundled `hey_jandal.onnx` is unchanged. A and C lose genuine recall. B, D1 and D2 raise near-miss and background false accepts.

**Caveats.**
- Phase 6 predates the speaker holdout. Phase 7 holds out, by speaker, the five Piper eval voices (cori, alan, jenny_dioco, lessac, ryan) plus `piper/en_GB-aru-medium` and `kokoro-82m/bm_lewis`, so the genuine eval set is never in training.
- The D2 jump in near-miss accepts (145 to 303 when 50 Qwen clips are added) is not isolated. Bare "Jandal" is one of the 50 near-miss phrases.
- The owner-clone eval uses the owner's voice, which is also in training for B, D1 and D2. Only owner-natural (one real utterance under 5 conditions; effectively n = 1) is independent of training audio.
- Qwen 1.7B and Inflect not run. Speech Commands and MUSAN were capped at 1,000 files per root in D.
- The "Not done" list above predates this phase. Speech Commands, MUSAN and Qwen near-miss negatives are now built.

Next: Phase 7 below holds the matched ablation that tests the D2 near-miss jump (M1, M2, Cc) and the step-count undertraining question (D2, D2x).

## Phase 7 (fixed trainer, honest holdout)

Counts and percentages only. Audio, transcripts and clip ids stay in the private fixture tree.

**Tooling and fixes in this phase.**
- Labels: positive windows follow the ASR wake end within ±0.10 s (`wake_window_mask`, `training/train_v5.py`).
- Word timings: `training/word_timings.py --rewake` recomputes the `wake` field of all 5,062 sidecars from stored word timings, with no ASR rerun. Status counts: ok 4,704, no_match 230, low_confidence 128 after removing `randall`, `handel`, `handal` and `hando` (before that removal: ok 4,715, no_match 205, low_confidence 142; before the matcher change: ok 4,606, no_match 330, low_confidence 126).
- Matcher: adds prompted spellings `jandle` and `jandull`, plus whisper renderings seen at least twice within two edits. `randall`, `handel`, `handal` and `hando` were removed after the ablation runs (near-miss names; see caveats). Applies to positives only. The verifier phrase is unchanged, so the eval set does not test these spellings.
- Adversarial cap: `--adv_max_ratio` (default 10; 0 disables) limits adversarial windows to 10× positive windows. `metrics.json` records `adversarial_windows_before_cap`.
- Holdout: seven voices held out by speaker: kokoro-82m/bm_lewis, piper en_GB-alan, en_GB-aru, en_GB-cori, en_GB-jenny_dioco, en_US-lessac, en_US-ryan.
- Sweep tool: `training/tools/wake_threshold_sweep.py` is byte-identical to `scripts/wake_threshold_sweep.py` (merged from `main` into this branch).

**Positive counts per config** (train positive clips; train windows where recorded):

|config|positive clips|positive windows|
|---|---|---|
|A|92|217|
|B|381|944|
|C|92|217|
|D2 (old matcher, final PR comment)|3,955|9,202|
|M0, M1|3,216|7,336|
|M2, D2, D2x (new matcher)|4,042|9,415|
|Cc|93|219|

**Ablation** (threshold 0.75; genuine n = 625, near-miss n = 700, background n = 118; verifier-gated):

|run|positive clips|genuine %|near-miss %|background|owner-natural (of 5)|owner-clone (of 20)|rule|
|---|---|---|---|---|---|---|---|
|bundled|—|69.60|10.86|0|4|19|reference|
|A|92|53.28|10.00|0|—|—|fail|
|B|381|62.88|18.29|0|—|—|fail|
|C|92|6.40|0.14|0|—|—|fail|
|D2 (old matcher)|3,955|51.36|7.43|0|—|—|fail|
|M0 (matched positives, no adversarial, no Qwen)|3,216|80.64|29.29|0|3|19|fail|
|M1 (M0 + adversarial)|3,216|44.48|4.00|0|1|14|fail|
|M2 (M0 + Qwen positives)|4,042|85.28|45.14|0|5|20|fail|
|Cc (A-style positives + capped adversarial)|93|21.44|1.00|0|0|9|fail|
|D2 (new matcher, 1× steps)|4,042|65.76|12.00|0|5|19|fail|
|D2x (new matcher, 2× steps)|4,042|61.60|12.14|0|5|20|fail|

Best genuine at 0.50, with near-miss at that threshold: bundled 72.48 (14.43); A 54.56; B 64.48; C 7.36; D2 (old) 55.04; M0 80.64 (30.43); M1 49.28 (5.71); M2 85.92 (47.14); Cc 22.40 (1.29); D2 71.20 (16.71); D2x 65.92 (13.57). No run meets the replacement rule at any threshold from 0.50 to 1.00.

**Findings.**
- Qwen positives raise near-miss under matched positives: M0 to M2 adds 826 Qwen clips and moves near-miss 29.29 to 45.14, genuine 80.64 to 85.28. This isolates the Phase 6 caveat for this config and seed.
- Adversarial near-miss negatives trade recall for near-miss: M0 to M1 moves near-miss 29.29 to 4.00 and genuine 80.64 to 44.48. The cap does not bind here (38,500 adversarial windows against a 73,360 cap).
- The cap alone does not restore recall. Cc has 219 positive windows, so the cap binds (38,500 to 2,190 adversarial windows). Genuine rises from 6.40 (C, uncapped) to 21.44, still far below A's 53.28 with no adversarial data.
- Correction to the final PR comment (7263574182): it attributed C's collapse to pool imbalance (217 positive windows against 38,500 adversarial). The cap run shows imbalance is only part of it. Step arithmetic for C's fine-tune also gives about 1,180 passes over each positive window, against about 28 for D2. Positive reuse is at least as likely a driver. This is not isolated: no run has 219 positive windows with no adversarial data.
- Undertraining is not the cause: doubling steps (D2 to D2x) moves genuine 65.76 to 61.60 and near-miss 12.00 to 12.14.
- Run-to-run noise is large. Adding 87 positive clips (old D2 to new D2) moves genuine 51.36 to 65.76 and near-miss 7.43 to 12.00. Single-seed differences under about 15 points are not interpretable.

**Caveats.**
- Single seed (42). No variance estimate.
- Owner-clone is in training for M2, D2 and D2x, so owner-clone counts are not independent. Owner-natural (one real utterance under five conditions; effectively n = 1) is the only independent owner measure.
- The verifier phrase lacks `jandle` and `jandull`, so the eval does not measure the prompted spellings the matcher adds to training.
- Word-timing noise is about ±100 ms (faster-whisper). Label tolerance is ±0.10 s.
- M0 excluded 155 no_match and 73 low_confidence positive clips.
- Clean negatives: M0, D2 and D2x each use 3,000 files (at most 1,000 per root). Clean windows: M0 43,439 (stride 4); D2 and D2x 43,562 each (old D2, before the matcher change: 43,537).
- Qwen 1.7B not run (about 8.5 min per clip on CPU). Inflect not attempted.
- Licences: `lessac` is research-only. `amy` excluded. Eval-held-out voices need recording before any release decision.
- Matcher change after the runs: the ablation used the 13-word matcher. Removing `randall`, `handel`, `handal` and `hando` changed 25 sidecar labels: 11 `ok` to `no_match` (positives that were used in training) and 14 `low_confidence` to `no_match`. The runs were not repeated, so the tables above reflect the earlier labels.

**Not done.**
- Seed sweep (at least three seeds) on the D2 and M2 configs.
- Verifier phrase update. This needs a new verifier eval; the current one is not comparable after the change.
- `OWNER_NEAR_MISS` filter (`gen_v6.py:81-85`) and an `Embedder.windows` length guard.
- `training/test_train_v5_selection.py`: not created. Selection behaviour (include and exclude, holdout, cap, ratio 0) is already covered in `training/test_train_v5.py`.

**Decision.** No candidate adopted. Bundled `hey_jandal.onnx` is unchanged (SHA-256 `11bcdb0d800b3a93449197122bd9fb484c4b8db887364c629f6c975e3e38c206`). Any future candidate needs a seed sweep and a verifier phrase set that includes the prompted spellings.

