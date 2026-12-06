# Config B: E-2B FP32, context 8000 (S23U)

Config setup: `cfgB` snapshot (model_settings `gemma_4_e2b` = 8000 and `gemma_4_e4b` = 8000; `preferred_conversation_model` = `GEMMA_4_E2B`), deployed with the app stopped. Source: `/tmp/cfg/cfgB-*`.

Earlier runs filed here were E-4B 8000 (mislabelled). They live in `../s23u-E4B-8000-mislabelled/`. This folder holds only the verification below until the B tool, memory, kill, numbers, quality, speed and blind-pair runs are done.

## Three verification facts (run `warm-B`)
| Fact | Value |
|---|---|
| READY event | `1796588866379 engine init_stage stage=READY` (jandal_events.log) |
| Budget line | `app_context_window=8000` (logcat) |
| Live model | `/proc/19788/maps` → `gemma-4-E2B-it.litertlm` |
| Engine | `backend=GPU activation=FLOAT32 reason=float32 soc_manufacturer=QTI tier=FLAGSHIP` |

Warm-up reply (Gemma, 50 s wall): `config-verify/…` (`config-verify-warm-B.json`).

Not yet run for B: tool prompts, memory, kill survival, numbers, quality, speed, blind pairs.

Do not merge — wait for review.
