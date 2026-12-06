# Config A: E-4B FP32, context 4000 (S23U)

Config setup: `cfgA` snapshot (model_settings `gemma_4_e4b` = 4000; `preferred_conversation_model` = `GEMMA_4_E4B`), deployed with the app stopped. Source: `/tmp/cfg/cfgA-*`. Set via the Save & Restart path in case c of `docs/evidence/2392-levers/settings-save/`.

## Three verification facts (run `warm-A`, 2026-12-07 06:26)
| Fact | Value |
|---|---|
| READY event | `1796588807502 engine init_stage stage=READY` (jandal_events.log) |
| Budget line | `generation_context_budget … resolved_token_cap=4000 app_context_window=4000` (logcat, `config-verify/logcat-cfgA.txt`) |
| Live model | `/proc/19002/maps` → `gemma-4-E4B-it.litertlm` (`config-verify/maps-cfgA-*.txt`) |
| Engine | `backend=GPU activation=FLOAT32 reason=float32 soc_manufacturer=QTI tier=FLAGSHIP` |

Warm-up reply (Gemma, 51 s wall): factual answer about the Moon (`config-verify/warm-A.json`).

Step (d) of #2392 item 5 is answered here: the engine loaded the 4000 value saved by Save & Restart.

Not yet run: tool prompts, memory, kill survival, numbers, quality, speed, blind pairs.

Do not merge — wait for review.
