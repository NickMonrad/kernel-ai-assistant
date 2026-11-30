# Wake retrain v5: positive keep rates (aggregate only)

Generated from the private manifest (`tools/summarize.py`; Qwen rows from `logs/qwen-positives.jsonl`). Counts and keep rates only; no transcripts, no audio. Status is partial: Inflect produced no clips, and no adversarial negatives were generated.

## Positives: per engine

| Engine | Attempted | Kept | Keep rate |
|---|---|---|---|
| piper | 256 | 120 | 46.9% |
| kokoro-82m | 45 | 45 | 100.0% |
| qwen3-06b (owner clone, Qwen3-TTS 0.6B Base, Apache-2.0) | 32 | 18 | 56.3% |

## Positives: per engine and voice

| Engine | Voice | Attempted | Kept | Keep rate |
|---|---|---|---|---|
| piper | en_GB-cori-medium | 32 | 15 | 46.9% |
| piper | en_GB-jenny_dioco-medium | 32 | 27 | 84.4% |
| piper | en_GB-alba-medium | 32 | 13 | 40.6% |
| piper | en_GB-aru-medium | 32 | 8 | 25.0% |
| piper | en_GB-northern_english_male-medium | 32 | 10 | 31.2% |
| piper | en_GB-semaine-medium | 32 | 16 | 50.0% |
| piper | en_US-joe-medium | 32 | 24 | 75.0% |
| piper | en_US-lessac-medium | 32 | 7 | 21.9% |
| kokoro-82m | bf_emma | 6 | 6 | 100.0% |
| kokoro-82m | bf_isabella | 6 | 6 | 100.0% |
| kokoro-82m | bm_george | 6 | 6 | 100.0% |
| kokoro-82m | bm_lewis | 6 | 6 | 100.0% |
| kokoro-82m | af_heart | 6 | 6 | 100.0% |
| kokoro-82m | af_bella | 5 | 5 | 100.0% |
| kokoro-82m | am_michael | 5 | 5 | 100.0% |
| kokoro-82m | am_adam | 5 | 5 | 100.0% |
| qwen3-06b | owner-clone | 32 | 18 | 56.3% |

## Positives: per engine and spelling

| Engine | Spelling | Attempted | Kept | Keep rate |
|---|---|---|---|---|
| piper | jandal | 88 | 48 | 54.5% |
| piper | jandle | 88 | 47 | 53.4% |
| piper | jan-dull | 80 | 25 | 31.2% |
| kokoro-82m | jandal | 16 | 16 | 100.0% |
| kokoro-82m | jandle | 16 | 16 | 100.0% |
| kokoro-82m | jan-dull | 13 | 13 | 100.0% |
| qwen3-06b | jandal | 11 | 8 | 72.7% |
| qwen3-06b | jandle | 11 | 10 | 90.9% |
| qwen3-06b | jan-dull | 10 | 0 | 0.0% |

## Positives: rejection reasons

| Engine | Reason | Count |
|---|---|---|
| piper | asr-mismatch | 135 |
| piper | handle-like | 1 |
| qwen3-06b | asr-mismatch | 14 |

## Adversarial negatives: per engine and voice

| Engine | Voice | Attempted | Kept | Keep rate |
|---|---|---|---|---|

Adversarial negatives kept, total: 0
