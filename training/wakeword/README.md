# Hey Jandal Wake Word Training

Produces `hey_jandal.onnx` — the Stage 3 classifier for the openWakeWord pipeline used in Kernel AI.

## Architecture

The runtime uses a fixed 3-stage pipeline in `OnnxWakeWordDetector`:

```
16kHz mono PCM (80ms = 1280 samples)
  → melspectrogram.onnx      Stage 1: raw PCM → mel-spectrogram patch
  → embedding_model.onnx     Stage 2: mel → 96-dim embedding (one per 80ms frame)
  → ring buffer (16 frames ≈ 1.28s context)
  → hey_jandal.onnx          Stage 3: 16×96 window → confidence [0,1]
```

You only train Stage 3. Stages 1 and 2 are pre-built shared models downloaded automatically by `train.py`.

All three ONNX files must be placed in `app/src/main/assets/models/wakeword/` for the toggle to activate.

## Setup

```bash
cd <repo root>
python -m venv training/venv
source training/venv/bin/activate
pip install -r training/requirements.txt
# openWakeWord from source (PyPI release may lag)
pip install git+https://github.com/dscripka/openWakeWord.git
```

Order of operations for the V5/v6 trainer (CPU):

```bash
# 1. Word timings for every positive (faster-whisper tiny.en; writes <clip>.words.json next to each wav)
WAKE_V5_ROOT=<private fixtures root> training/venv/bin/python training/word_timings.py --root <private fixtures root>/positives
# 2. Trainer tests (pytest is not needed; the file runs directly)
training/venv/bin/python training/test_train_v5.py
# 3. Train and evaluate (see train_v5.py --help for the holdout, labelling and near-miss options)
training/venv/bin/python training/train_v5.py --help
```

Generation and eval tools live in `training/tools/`. Private inputs are set by environment, not hard-coded: `WAKE_V5_ROOT` (fixtures root, default `~/private-acoustic-fixtures/wake-v5`), `WAKE_V5_REFERENCE_DIR` (owner reference clip, Qwen only), `WAKE_V5_PIPER_DIR` (Piper voice models), `WAKE_VERIFIER_PY` (python with the verifier harness deps, used by `eval_candidate.sh`).

## Step 1 — Generate positive clips (already done)

954 positive clips exist in `training/wakeword/data/positives/` (local only, gitignored):
- 174 from real recordings in `training/wakeword/data/real_recordings/` (29 originals × augmented)
- 780 from Piper TTS across 11 voices and 13 phonetic variants

To regenerate or add more clips:

```bash
# TTS clips (Piper, multi-voice)
python training/wakeword/generate_tts_clips.py \
    --voices_dir training/wakeword/piper_voices \
    --real_dir training/wakeword/data/real_recordings \
    --output_dir training/wakeword/data/positives \
    --augment_factor 5
```

Piper voices are downloaded separately (~60MB each, gitignored):
```bash
# Example: download en_AU-karen-medium
python -c "
from piper.download import get_voices, ensure_voice_exists
voices = get_voices(update_voices=True)
ensure_voice_exists('en_AU-karen', voices, 'training/wakeword/piper_voices')
"
```

## Step 2 — Add real recordings

Place your own "Hey Jandal" recordings as 16kHz mono WAV files in `training/wakeword/data/real_recordings/`. Convert M4A files:

```bash
for f in training/wakeword/data/real_recordings/raw_m4a/*.m4a; do
    ffmpeg -i "$f" -ar 16000 -ac 1 \
        "training/wakeword/data/real_recordings/$(basename "${f%.m4a}").wav"
done
```

## Step 3 — Train

```bash
source training/venv/bin/activate

python training/train.py \
    --positive_dir training/wakeword/data/positives \
    --output_dir   training/wakeword/output \
    --epochs       200 \
    --false_positive_weight 5.0 \
    --neg_count    1000
```

Output in `training/wakeword/output/`:
- `hey_jandal.onnx` — trained Stage 3 classifier
- `melspectrogram.onnx` — downloaded Stage 1 backbone
- `embedding_model.onnx` — downloaded Stage 2 backbone

Training on CPU (5700X3D) typically takes 5–15 minutes with 954 positive clips.

## Step 4 — Deploy

```bash
python training/train.py \
    --positive_dir training/wakeword/data/positives \
    --output_dir   training/wakeword/output \
    --deploy       app/src/main/assets/models/wakeword

# Then build and install
./gradlew installDebug
```

Or manually copy:
```bash
cp training/wakeword/output/{melspectrogram,embedding_model,hey_jandal}.onnx \
   app/src/main/assets/models/wakeword/
./gradlew installDebug
```

## Step 5 — Validate

After installing:
1. Open Settings → Voice → Hey Jandal and enable the toggle (should no longer show "unavailable")
2. Say "Hey Jandal" — voice input should trigger within ~2.5s
3. Run 10 minutes of continuous NZ speech — target <1 false activation/hour

If FP rate is too high, retrain with a higher `--false_positive_weight` (try 10.0, 20.0). Tracking in issue #986.

## Phonetic notes

"Jandal" = /ˈdʒændl/ — short front /a/ as in "jam". V6 positives use the spellings `Jandal`, `Jandle` and `Jandull`; `Jandull` passed the ASR gate less often in the owner-clone run (see the V5 evidence README). The earlier variants `Jandel`, `Handal` and `Handel` are no longer generated; see the note under "Known issues" below. Voice diversity matters more than clip count.

## Training sources and licences

Recorded for the V5 hard-negative experiment (#1669). Nothing from this list is shipped as a new model; the bundled `hey_jandal.onnx` is unchanged. Each licence below was read from the model card, dataset page or corpus file named in its row. Rows marked "not verified" were not checked.

| Source | Used for | Licence (as checked) |
|---|---|---|
| openWakeWord code (`dscripka/openWakeWord`) | training code and feature extraction | Apache-2.0 |
| openWakeWord pre-trained models, incl. Stage 1/2 `melspectrogram.onnx` and `embedding_model.onnx` (v0.5.1) | feature backbones | CC BY-NC-SA 4.0 (upstream README) |
| ACAV100M pre-computed features (`davidscripka/openwakeword_features`) | negatives in every V5/v6 run (`train_v5.py --acav`) | CC BY-NC-SA 4.0 (HF card) |
| MIT environmental impulse responses (`davidscripka/MIT_environmental_impulse_responses`) | not used | `license: unknown`, excluded |
| Kokoro-82M, 20 voices (V5: bf_emma, bf_isabella, bm_george, bm_lewis, af_heart, af_bella, am_michael, am_adam; V6 adds af_nicole, af_sarah, af_sky, am_eric, am_liam, am_puck, am_onyx, bf_alice, bf_lily, bm_daniel, bm_fable, af_aoede; `bm_lewis` is held out of training) | positives and near-miss negatives (`train_v5.py`, V6 generation) | Apache-2.0 (model card, `hexgrad/Kokoro-82M`). Individual voice-pack terms: not verified. |
| LibriSpeech dev-clean (OpenSLR 12, 2,703 files) | clean negatives (`train_v5.py --clean_root`) | CC BY 4.0 (`LICENSE.TXT` in the corpus) |
| Qwen3-TTS-12Hz-0.6B-Base (`Qwen/Qwen3-TTS-12Hz-0.6B-Base`) | positives (owner-clone voice) and near-miss negatives | Apache-2.0 (HF model card). The reference clip is the owner's private recording; outputs are private, not committed. |
| Inflect | not used (no clips produced) | n/a |
| MUSAN corpus (OpenSLR 17; noise, music and speech subsets) | negatives (`--clean_root`) and augmentation noise (V6) | Per subset, from the LICENSE files in the corpus: music has CC BY 3.0, CC BY-SA 3.0 (US and Unported) and public domain entries; noise has CC BY 3.0 and public domain entries; speech is public domain. Per-file attribution: not verified. |
| Speech Commands v0.02 (Google; `_background_noise_` and word clips) | background-speech negatives and augmentation noise (V6) | CC BY 4.0 (archive LICENSE). Fetched from the Google Cloud Storage host because the download.tensorflow.org certificate did not verify on this host. |
| Piper voices (`rhasspy/piper-voices`) | positives and near-miss negatives | Per voice, from each voice's `MODEL_CARD`; see the table below. |

Piper voices, licence per `MODEL_CARD` (`amy` was dropped: no traceable source, see `UNTRACED_VOICES` in `train_v5.py`):

| Voice | Use in V5/v6 runs | Licence |
|---|---|---|
| en_GB-alba-medium | training | CC BY 4.0 |
| en_GB-northern_english_male-medium | training | CC BY-SA 4.0 |
| en_GB-southern_english_female-low | training | CC BY-SA 4.0 |
| en_GB-semaine-medium | training | CC BY-NC-SA 4.0 (non-commercial) |
| en_US-bryce-medium | training | public domain |
| en_US-hfc_female-medium | training | CC BY-NC-SA 4.0 (non-commercial) |
| en_US-joe-medium | training | CC0 |
| en_US-kristin-medium | training | public domain |
| en_US-libritts_r-medium | training | CC BY 4.0 |
| en_GB-aru-medium | eval only (held out) | CC BY 4.0 |
| en_GB-cori-medium, en_GB-cori-high | eval only (held out) | cori-medium: CC BY 4.0 (NVIDIA Hi-Fi Multi-Speaker dataset); cori-high: public domain |
| en_GB-alan-medium | eval only (held out) | Card says "See URL": source is mimic3-voices `apope_low`. The mimic3-voices repository LICENSE is CC BY-SA 4.0; voice-level terms not verified. |
| en_GB-jenny_dioco-medium | eval only (held out) | Dioco custom licence: commercial use permitted; attribution required in software or products that generate audio on user action ("Jenny", "Jenny (Dioco)"). |
| en_US-lessac-medium | eval only (held out) | Blizzard 2013 research licence agreement (click-through, research use). Not releasable. |
| en_US-ryan-medium | eval only (held out) | CC BY-NC-SA 4.0 (non-commercial) |
| en_US-amy-medium | excluded | No traceable source (mimic3-voices lists no amy entry). Dropped from positives and near-miss negatives. |

Held-out voices are used only for recall and near-miss measurement; they are not in training (`EVAL_VOICE_HOLDOUT` and `DEFAULT_HOLDOUT` in `train_v5.py`). Release gating for Piper voices is `docs/legal/piper-voice-review.md`; this table records licences only.

Excluded from training by the owner's rule: WHAM! (CC BY-NC) and unrecorded corpora. Owner recordings are private fixtures outside the repo and are never committed.

## Known issues in `train.py`

- Every 16-frame window of each positive clip is labelled positive, including windows over silence or padding (`compute_embeddings`, labels at `train_classifier`). `train_v5.py` uses the right-edge windows of the last 6 positions only.
- Positive WAVs are loaded as float in [-1, 1] with no int16 scaling; openwakeword's features expect int16-scale samples. `train_v5.py` scales to int16 (`Embedder.windows`).
- The module docstring says the classifier matches the official openWakeWord net. The bundled graph is `layer_dim=32, n_blocks=1` (205 KB).

The phonetic notes above predate the #2012 near-miss result: "Handal" and "Handel" appear in the old positives, and "Handle" is a near-miss on the bundled model (0.93). Do not add those spellings to new positives without a check.

## What's gitignored

| Path | Reason |
|------|--------|
| `training/venv/` | Python venv |
| `training/wakeword/data/` | Large audio dataset (~200MB) |
| `training/wakeword/piper_voices/` | Piper ONNX voices (~600MB) |
| `training/wakeword/output/` | Training outputs (deployed to assets/) |
| `training/shared/reference_voice*.wav` | Personal audio |

Source scripts (`generate_tts_clips.py`, `generate_hey_jandal.py`, `train.py`) and this README are tracked.
