---
status: accepted
date: 2026-12-09
decided-by: owner, 27 Nov 2026 (#2130, flagship gate); owner, 9 Dec 2026 (#2392, S23U ships E-4B, FP32, 7000 window)
---

# GPU activation precision: FP32 on Qualcomm flagships

With LiteRT's default FP16 activations, Gemma garbles digits and words on the Adreno GPU. Jandal requests FP32 activations for GPU engines only on Qualcomm/QTI FLAGSHIP phones with at least 10 GiB of RAM. Every other engine keeps the LiteRT default.

## Context

- On Adreno with the FP16 default, numbers and words are corrupted: 76% became 6% (#385), 92% became 9% (#421), and 1475 became 75 (#968). The upstream bugs are LiteRT-LM #4001 and #4749.
- The weights are not the cause. The shipped packages are Google mobile-QAT (w2/4/8, per-channel) (#1630). The loss comes from the activation precision.

## Decision

- `BackendType.activationDataType` returns `FLOAT32` for a GPU engine only when the SoC manufacturer is `qualcomm` or `qti`, the hardware tier is `FLAGSHIP`, and total RAM is at least `FLOAT32_MIN_TOTAL_RAM_BYTES` (10 GiB). The S23U and the Honor Magic8 Pro qualify. A 14 GiB gate proposed on 6 Dec was dropped (#2395): the RAM check is the FLAGSHIP tier floor.
- Every other case gets `null`, the LiteRT default: other GPUs (for example the Exynos/Mali S21), Qualcomm MID_RANGE phones, unknown SoCs, CPU, NPU and AUTO.
- A FLOAT32 GPU init also needs free memory. `planGpuAttempts` (EngineAttemptPlan.kt) needs MemAvailable of at least 2 GiB, plus `FLOAT32_EXTRA_AVAIL_MEM_BYTES` (1,600 MiB) before it tries FLOAT32. Below that it starts at the default precision (reason "float32 memory short"). If the FLOAT32 init fails, it retries at the default precision, then falls back to CPU.

## Evidence

- S23U digit copy, same prompt (`docs/evidence/2395/SCORES.md`): default precision 0/9 exact (8 corrupt); FLOAT32 9/9 exact.

## Cost

- About +2.05 GB GL mtrack on the S23U, and about 1.4 GB less MemAvailable (#2392).
- The margin above gates init only. After init at the 7000 window the READY event reports 1,350 to 1,736 MB MemAvailable (`mem_after_mb`).

## The 9 Dec owner decision

The S23U ships Gemma-4 E-4B, FP32 activations, and a 7000-token window (#2392).

The quality A/B (`docs/evidence/2392-levers/README.md`, 33 paired prompts): E-4B FP32 at 4000 tokens passed 23/33; E-2B FP32 at 8000 passed 15/33. That ranks the two models at their measured windows only.

The 7000 cap comes from the window limit. At 8000, E-4B hit the engine's window limit at recall (`Status Code 8`, then `Status Code 13`) (#2409). The model-aware cap (#2407) sets E-4B to 7000 and E-2B to 8000. Six typed turns at 7000 showed no engine error. That sample is small, so 7000 is not a measured margin.

## Revert knobs

Both are `private`/`internal` constants in `BackendType.kt`:

- `FLOAT32_SOC_MANUFACTURERS`: set to `emptySet()` to return every device to the LiteRT default.
- `FLOAT32_MIN_TOTAL_RAM_BYTES`: set to 14 GiB to put 10 to 14 GiB phones back on the default. Setting it to 10 GiB or lower changes nothing, because the tier floor still applies.

## Consequences

- The S21 (Exynos 2100, Mali, 7 GB) and MID_RANGE phones keep the default precision. Number accuracy there is open in #968. The S21 digit copy was 0/9 exact in #2395, on both base and head.
- With MemAvailable between 2 GiB and about 3.6 GiB, a GPU engine starts at the default precision even on a qualifying phone (logged as `float32 memory short`).
- The shipped 7000-token config has not had a full quality run. The window sweep ran only a window and memory check at 7000 (`docs/evidence/2392-levers/README.md`, "Not measured").
- The screen-off and foreground low-memory kills with Gemma and Kokoro loaded are tracked in #2392. The extra GL memory from FLOAT32 is part of that footprint.

## References

- Issues: #1765 (digit and word loss), #2130 (FLOAT32 gate, merged), #2395 (RAM gate and READY diagnostics, merged), #2392 (memory and the 9 Dec decision), #2407 (model-aware context cap), #2409 (window-limit failure at 8000), #1630 (mobile-QAT weights), #968 (numeric reliability, open)
- Evidence: `docs/evidence/2395/SCORES.md`, `docs/evidence/2392-levers/README.md`
- Code: `core/inference/src/main/java/com/kernel/ai/core/inference/BackendType.kt` (`activationDataType`), `EngineAttemptPlan.kt` (`planGpuAttempts`)
