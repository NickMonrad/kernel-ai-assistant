---
status: accepted
date: 2026-12-09
decided-by: owner, 27 Nov 2026 ("S23U/Honor-class", #2130); coordinator, 27 Nov 2026 (Qualcomm FLAGSHIP mapping, #2130); owner, 9 Dec 2026 (#2392: S23U ships E-4B, FP32, 7000 window)
---

# GPU activation precision: FP32 on Qualcomm flagships

With LiteRT's default FP16 activations, Gemma garbles digits and words on the Adreno GPU. Jandal requests FP32 activations for GPU engines only on Qualcomm/QTI FLAGSHIP phones with at least 10 GiB of RAM. Every other engine keeps the LiteRT default.

## Context

- The S23U digit copy isolates the cause. The weights were the same, and only the activation precision changed. Default precision gave 0/9 exact; FP32 gave 9/9 (#2395, `docs/evidence/2395/SCORES.md`).
- The shipped weights are Google mobile-QAT packages (#1630). The upstream LiteRT-LM bugs with FP16 activations are #4001 and #4749.
- Earlier reports of dropped leading digits (76% became 6% in #385, 92% became 9% in #421, and 1475 became 75 in #968) recorded no backend or precision. #968 also names sampling as a possible factor, so those examples are not used as evidence here.
- The S21 also corrupts at default precision: its digit copy was 0/9 exact in #2395.

## Decision

- `BackendType.activationDataType` returns `FLOAT32` for a GPU engine only when the SoC manufacturer is `qualcomm` or `qti`, the hardware tier is `FLAGSHIP`, and total RAM is at least `FLOAT32_MIN_TOTAL_RAM_BYTES` (10 GiB). The S23U qualifies by the S23U evidence. The Honor Magic8 Pro qualifies by spec; no READY event has confirmed it yet.
- Every other case gets `null`, the LiteRT default: other GPUs (for example the Exynos/Mali S21), Qualcomm MID_RANGE phones, unknown SoCs, CPU, NPU and AUTO.
- A FLOAT32 GPU init also needs free memory. `planGpuAttempts` (EngineAttemptPlan.kt) needs MemAvailable of at least 2 GiB. It tries FLOAT32 only above 2 GiB plus `FLOAT32_EXTRA_AVAIL_MEM_BYTES` (1,600 MiB). Between those values it starts at the default precision (reason "float32 memory short"). If the FLOAT32 init fails, it retries at the default precision, then falls back to CPU. Below 2 GiB the GPU is skipped (see Consequences).

## Considered options

- **14 GiB RAM gate for FLOAT32.** The owner chose it on 6 Dec, on condition that it be reverted if corruption appeared. The #2395 head with that gate gave 0/9 exact on the S23U, so it was reversed on 9 Dec. The gate is now the 10 GiB tier floor.
- **Default precision everywhere.** Rejected: the S23U digit copy was 0/9 exact on default precision.
- **E-2B FP32 at 8000 on the S23U.** Rejected in the paired quality set: 15/33 passed, against 23/33 for E-4B FP32 at 4000.

## Evidence

- S23U digit copy, same weights and prompt (`docs/evidence/2395/SCORES.md`): default precision 0/9 exact (8 corrupt); FLOAT32 9/9 exact.

## Cost

- About +2.05 GB GL mtrack on the S23U, and about 1.4 GB less MemAvailable (#2130).
- The margin above gates init only. After init at the 7000 window the READY event reports 1,350 to 1,736 MB MemAvailable (`mem_after_mb`).

## The 9 Dec owner decision

The S23U ships Gemma-4 E-4B, FP32 activations, and a 7000-token window (#2392).

The quality A/B (`docs/evidence/2392-levers/README.md`, 33 paired prompts): E-4B FP32 at 4000 tokens passed 23/33; E-2B FP32 at 8000 passed 15/33. That ranks the two models at their measured windows only. The 9 Dec #2392 comment also cites a blind review; its judgements are not committed, so this ADR does not rely on it.

The 7000 cap (#2407, merged 9 Dec) was chosen for memory headroom. At 7000 MemAvailable stayed at 1.51 to 1.65 GB; at 8000 it fell to 1.18 to 1.28 GB (`docs/evidence/2392-levers/README.md`). The window sweep also hit overflow at 8000 (`Status Code 8`, then `Status Code 13`). #2409 traces that overflow to a token-estimator under-count, not to the window size alone. Six typed turns at 7000 showed no engine error. That sample is small, so 7000 is not a measured margin.

## Revert knobs

In `BackendType.kt`:

- `FLOAT32_SOC_MANUFACTURERS` (a private `Set<String>` val, not a constant): set to `emptySet()` to return every device to the LiteRT default.
- `FLOAT32_MIN_TOTAL_RAM_BYTES` (an internal const): set to 14 GiB to put 10 to 14 GiB phones back on the default. Setting it to 10 GiB or lower changes nothing, because the tier floor still applies.

In `EngineAttemptPlan.kt`:

- `FLOAT32_EXTRA_AVAIL_MEM_BYTES` is the init-time margin. Changing it moves the threshold at which FLOAT32 is tried; it does not turn FLOAT32 off.

## Consequences

- The S21 (Exynos 2100, Mali, 7 GB) and MID_RANGE phones keep the default precision. Number accuracy there is open in #968, and the S21 digit copy was 0/9 exact in #2395.
- If MemAvailable is below 2 GiB at init, the GPU is skipped and E-4B runs on CPU. The 0.1.23 Play smoke on the S23U had 1,408 MB free and TTFT of 27 to 129 s (#2392, 10 Dec).
- Between 2 GiB and about 3.6 GiB, a qualifying phone starts the GPU at the default precision (logged as `float32 memory short`).
- The shipped 7000-token config has not had a full quality run. The window sweep ran only a window and memory check at 7000 (`docs/evidence/2392-levers/README.md`, "Not measured").
- The screen-off and foreground low-memory kills with Gemma and Kokoro loaded are tracked in #2392. The extra GL memory from FLOAT32 is part of that footprint.

## References

- Issues: #1765 (digit and word loss), #2130 (FLOAT32 gate and cost figures, merged), #2395 (RAM gate and READY diagnostics, merged), #2392 (memory and the 9 Dec decision), #2407 (model-aware context cap, merged 9 Dec), #2409 (estimator under-count), #1630 (mobile-QAT weights), #968 (numeric reliability, open)
- Evidence: `docs/evidence/2395/SCORES.md`, `docs/evidence/2392-levers/README.md`
- Code: `core/inference/src/main/java/com/kernel/ai/core/inference/BackendType.kt` (`activationDataType`), `EngineAttemptPlan.kt` (`planGpuAttempts`)
