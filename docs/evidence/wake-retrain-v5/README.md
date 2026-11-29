# Hey Jandal wake classifier: OpenWakeWord V5 retrain (#1669), Phase 1 blockers

Status: **stopped before heavy compute.** No training, no package installs, no device use, no model change. This record covers Phase 1 only (source verification, licence and compute review). It is an engineering record, not legal advice.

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
| #2018 / PR #2232 | Fast-path and default threshold set to 0.75 (owner interim pick, commit `cafa5c955`) on the open PR branch `fix/2018-near-miss-verifier`, not merged. | `git show origin/fix/2018-near-miss-verifier` |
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

No code changed. The only change in this PR is this record. No check was run beyond reading the sources above.
