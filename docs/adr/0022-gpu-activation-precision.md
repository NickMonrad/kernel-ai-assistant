---
status: accepted
date: 2026-12-09
decided-by: owner, 27 Nov 2026 ("S23U/Honor-class", #2130); coordinator, 27 Nov 2026 (Qualcomm FLAGSHIP mapping, #2130); owner, 9 Dec 2026 (#2392: S23U ships E-4B, FP32, 7000 window); owner, 16 Dec 2026 (#968: FP32 on MID_RANGE GPUs, gate 3.2 GiB); owner, 27 Dec 2026 (#3264: default precision for a reload on a locked MID_RANGE phone; #3299: also for a load that a spoken request starts); owner, 28 Dec 2026 (#3299: default precision for every load on those phones while "Hey Jandal" is on); coordinator, 28 Dec 2026 (#3299: a loaded model is not replaced for a typed message)
---

# GPU activation precision: FP32 on Qualcomm flagships and MID_RANGE GPUs

With LiteRT's default FP16 activations, Gemma garbles digits and words on the Adreno and Mali GPUs. Jandal requests FP32 activations for GPU engines on Qualcomm/QTI FLAGSHIP phones with at least 10 GiB of RAM, and on any MID_RANGE phone (16 Dec 2026, #968). Every other engine keeps the LiteRT default. One exception, since 27 Dec 2026: a MID_RANGE phone with less than 10 GiB of RAM uses the default when it loads the model again while locked (#3264), or loads it for a spoken request (#3299). While "Hey Jandal" is on, every load on those phones uses the default (28 Dec, #3299).

## Context

- The S23U digit copy isolates the cause. The weights were the same, and only the activation precision changed. Default precision gave 0/9 exact; FP32 gave 9/9 (#2395, `docs/evidence/2395/SCORES.md`).
- The shipped weights are Google mobile-QAT packages (#1630). The upstream LiteRT-LM bugs with FP16 activations are #4001 and #4749.
- Earlier reports of dropped leading digits (76% became 6% in #385, 92% became 9% in #421, and 1475 became 75 in #968) recorded no backend or precision. #968 also names sampling as a possible factor, so those examples are not used as evidence here.
- The S21 also corrupts at default precision: its digit copy was 0/9 exact in #2395.

## Decision

- `BackendType.activationDataType` returns `FLOAT32` for a GPU engine when either (a) the SoC manufacturer is `qualcomm` or `qti`, the hardware tier is `FLAGSHIP`, and total RAM is at least `FLOAT32_MIN_TOTAL_RAM_BYTES` (10 GiB), or (b) the hardware tier is `MID_RANGE`, on any SoC manufacturer (16 Dec, #968). The S23U qualifies by the S23U evidence. The Honor Magic8 Pro qualifies by spec; no READY event has confirmed it yet.
- MID_RANGE evidence (#968): on the S21 (Exynos 2100, Mali, soc_manufacturer=Samsung, E-2B), FP16 stored 0/10 numbers exactly and restated 0/5. FLOAT32 got 10/10 and 5/5, at about 2x the time to first token. Adreno, MediaTek and Tensor MID_RANGE phones are unmeasured.
- Every other case gets `null`, the LiteRT default: other FLAGSHIP GPUs (for example a non-Qualcomm SoC), FLAGSHIP phones below 10 GiB, LOW_POWER, CPU, NPU and AUTO.
- A FLOAT32 GPU init also needs free memory. `planGpuAttempts` (EngineAttemptPlan.kt) needs ActivityManager `availMem` of at least 2 GiB. FLAGSHIP tries FLOAT32 only at or above 2 GiB plus `FLOAT32_EXTRA_AVAIL_MEM_BYTES` (1,600 MiB), 3.6 GiB in total. MID_RANGE tries FLOAT32 only at or above `MID_RANGE_FLOAT32_MIN_AVAIL_MEM_BYTES` (3.2 GiB, 16 Dec, #968). Below the gate it starts at the default precision on the GPU (reason "float32 memory short"), not on the CPU. If the FLOAT32 init fails, it retries at the default precision, then falls back to CPU. Below 2 GiB the GPU is skipped (see Consequences).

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

## The 16 Dec owner decision (#968)

Option C: exact saves are tracked separately in #2636, and FP32 applies to S21-class phones (MID_RANGE GPUs).

- **Rule:** GPU on the MID_RANGE tier gets FLOAT32 on any SoC manufacturer (`HardwareTier.MID_RANGE` branch in `activationDataType`).
- **Gate:** the MID_RANGE init gate is ActivityManager `availMem` of 3.2 GiB. It is the lowest of three measured S21 cold-launch readings (3,395, 3,970 and 4,142 MiB), minus 0.1 GiB and rounded down to 0.1 GiB. The lowest reading leaves about 0.12 GiB (about 118 MiB) of margin above the gate. The gate is never set below 3.0 GiB. Changing the gate is a tighten or a loosen, not a revert of the rule.
- **S21 evidence:** FP16 0/10 exact and 0/5 restated; FLOAT32 10/10 and 5/5, at about 2x the time to first token. Memory: a 5-turn FLOAT32 run (2 turns with the screen off) was not killed. The lowest `/proc` MemAvailable was 1,006 MiB at engine ready (debug override run; availMem at init not recorded, so this is not the post-init headroom at the 3.2 GiB gate, which is unmeasured), and the process PSS was about 0.5 to 0.65 GB above the default precision (#968).
- **Revert the MID_RANGE rule:** delete the `HardwareTier.MID_RANGE` branch in `BackendType.activationDataType()`. Every MID_RANGE GPU then returns to the LiteRT default.

## The 17 Dec kill guard (#2665)

lmkd can SIGKILL the process during or soon after a FLOAT32 engine init. A SIGKILL leaves no exception, so nothing is persisted and the next launch would try FLOAT32 again; on a tight-memory phone that can become a launch → kill → launch loop. The engine now commits a "float32 init started" marker to SharedPreferences before a FLOAT32 attempt. READY alone is not proof of survival — the kill can land soon after it — so the marker clears on the first completed generation while the engine runs FLOAT32, or 60 s after READY, whichever comes first; if the process dies before then, the next launch is guarded. If the marker is still set at the next init, `planGpuAttempts` plans default precision only (READY reason `FLOAT32_PREVIOUS_INIT_DIED`). A guarded launch counts at most one clean launch per process; an app update clears the guard (the marker stores the versionCode). The clean launches needed before FLOAT32 is retried double with each guard clear (3, 6, 12, capped at 24), and a successful FLOAT32 run resets that back-off. The debug precision override (#2641) wins over the guard. A handled FLOAT32 failure that falls back to default precision leaves the marker set — accepted as conservative: the next launch stays guarded until the guard clears, because a handled failure and a kill are indistinguishable from the marker alone.

## The 27 Dec owner decision (#3264)

Since #3264 the model is released about a minute after the app is left, so a "Hey Jandal" question on a locked phone often has to load it again. On the S21 (8 GB, E-2B) Android then killed the app in most FLOAT32 tries, before or during the answer. The owner chose the smaller setting on the lock screen: an answer that arrives, with numbers that can be wrong, over an exact answer that often never comes.

- **Rule:** a load runs at default precision when the process has released an engine before, the tier is MID_RANGE with less than `FLOAT32_MIN_TOTAL_RAM_BYTES` (10 GiB), and the lock screen is showing at that moment (`reducedPrecisionReason` in EngineAttemptPlan.kt). The log says `reason=locked reload`, the READY event `LOCKED_RELOAD`.
- **What stays FLOAT32** (spoken requests changed this, see #3299 below): the first load of a process, also on a locked phone; a reload with the phone unlocked; phones with 10 GiB or more. An engine that is loaded or loading keeps its precision.
- **How long:** until the next release. Unlocking or typing does not change it.
- **Cost: numbers in those answers can be wrong.** In the #968 test default precision stored 0 of 10 numbers exactly and restated 0 of 5. This applies to what is said, and to what the model saves through a tool in that time.
- **Memories of earlier chats:** at first, summarising a chat into permanent memories waited for an exact load. Since 28 Dec it runs, with a check of the numbers (see "Stored text" below). Automatic titles of notes and chats, and meal plans, are not checked: a title is a short label above the exact text, and a meal plan runs only when the user asks. Any of them can still get a number wrong in that time.
- **Kill guard:** such a load neither sets the marker nor counts as a clean launch.

Evidence, S21, a question from the lock screen about 72 s after leaving:

| App | Precision | Answered |
|---|---|---|
| With the release (#3264) | default | 5 of 5 |
| With the release (#3264) | FLOAT32 | 3 of 8 |
| 0.1.29, no release | FLOAT32 | 0 of 4, all killed by lmkd |

The first word also came about 10 s sooner at default precision (TTFT about 13 s, against 20 to 27 s). FLOAT32 took over 1 GB more memory. The app's priority does not help: it was also killed at `oom_score_adj` 0. A higher availMem gate does not help either: killed tries had 3.5 to 3.7 GB free at load, and so did two that answered.

Revert: remove the `LOCKED_RELOAD_REASON` branch in `reducedPrecisionReason`.

## The second 27 Dec owner decision (#3299)

The same kill happens with the phone unlocked. On the S21, a "Hey Jandal" question about 10 s after the release was cut off by Android in 8 of 8 FLOAT32 runs, 5 of them with Jandal on screen. At default precision 3 of 3 were answered in full, with the first word after about 11 s, against 17 to 19 s. The owner chose the smaller setting for spoken requests.

- **Rule:** on the same phones (MID_RANGE below 10 GiB), a load that starts because of a spoken request runs at default precision, locked or not. That covers "Hey Jandal", the assistant button, and a voice action in Quick Actions or in a chat. The first load of a process counts too: it needs the same memory. The log says `reason=spoken request`, the READY event `SPOKEN_REQUEST`. A spoken request never loads a model again that is loaded or loading.
- **An engine that was loaded this way stays until its release.** Typed messages use it too, so their numbers can be wrong. The next load follows the usual rules: with "Hey Jandal" off, a typed first question loads FLOAT32. Loading the model again at FLOAT32 for a typed message was tried and removed (see 28 Dec).
- **Voice follow-ups** keep the loaded engine, at either precision.
- **Summaries and the profile:** see "Stored text" below.
- **Not covered:** the model load for the automatic title of a note. It stays FLOAT32, also after a spoken note.

Revert: remove the `SPOKEN_REQUEST_REASON` branch in `reducedPrecisionReason`.

## The 28 Dec owner decision (#3299)

An earlier version of #3299 loaded the model again at FLOAT32 for a typed message after a voice turn. This was tested on the S21. With FLOAT32 really loaded after a voice turn, Android closed the app in 3 of 3 runs: two were the mid-chat load (one with Hey Jandal on, one off), and one was a fresh load after a release with it on. The mid-chat load with "Hey Jandal" on had 3.3 GB available before it. Its first word came after 52 s, the numbers were exact, and Android closed the app 65 s after the answer. The fresh load had 4.2 GB available, and the app was closed in the middle of the reply. So the 3.2 GiB gate does not predict it. Typed only, with 5 questions each, the app stayed open with "Hey Jandal" off at FLOAT32 (app 7147, confirmed by its engine line: `activation=FLOAT32 reason=float32`), and with "Hey Jandal" on at default precision, which was also faster. The owner chose default precision for all loads while "Hey Jandal" is on, knowing that numbers in answers can then be wrong.

With "Hey Jandal" off, the mid-chat load was tried 3 times. In the one run that really loaded FLOAT32, Android closed the app for low memory at `oom_score_adj` 0, before the first word. The other two stayed open because the kill guard kept default precision, and one of them fell back to the CPU, with the first word after 60 s. So this load is removed: no typed message replaces a loaded engine.

- **Rule:** on the same phones (MID_RANGE below 10 GiB), while the stored "Hey Jandal" switch is on, every load runs at default precision, typed or spoken. The switch is the user's setting (`HeyJandalSwitch`), not whether the service runs now. It is read from storage at each load. The log says `reason=hey jandal on`, the READY event `HEY_JANDAL_ON`. A locked reload or a spoken request keeps its own reason, and a load with too little memory for FLOAT32 stays `MEMORY_SHORT`.
- **Changing the switch** loads nothing. It takes effect at the next load, after the release.

Revert: remove the `HEY_JANDAL_ON_REASON` branch in `reducedPrecisionReason`.

### Stored text at default precision

The first rule (#3264) made summaries wait for an exact load. With "Hey Jandal" on, the next load is at default precision too, so they would never run. This replaces that rule:

- **Summaries of earlier chats** run at every precision. If the model ran at default precision on a phone that otherwise uses FLOAT32 (`InferenceEngine.canGetNumbersWrong`: the three rules above, `MEMORY_SHORT`, and a FLOAT32 load that failed or died), a summary sentence is dropped when it has a number that is not in the user's own messages it was made from. Numbers are compared by value: "4,827" and "4827", "two" and "2". In doubt the sentence is dropped (`SummaryNumbers`). If no sentence is left, the chat counts as done and nothing is stored, as for any summary without a usable sentence.
- **What the check cannot see:** a wrong number that the user wrote elsewhere in the same chat, or a wrong word.
- **At FLOAT32** nothing is checked. Phones that always run at default precision are not checked either, as before.
- **The user's profile:** the model does not make the structured copy when `isReducedPrecisionLoad` is true, and no regex copy is stored in its place, because that can drop part of a sentence. The chat prompt then uses the user's own text, with the same length limit. The next save with an exact model makes the copy again. After a `MEMORY_SHORT` load the model still makes the copy, as before.

## Revert knobs

In `BackendType.kt`:

- `FLOAT32_SOC_MANUFACTURERS` (a private `Set<String>` val, not a constant): set to `emptySet()` to remove FLOAT32 from FLAGSHIP GPUs only. It does not affect the MID_RANGE rule; see the 16 Dec section to revert that.
- `FLOAT32_MIN_TOTAL_RAM_BYTES` (an internal const): set to 14 GiB to put 10 to 14 GiB phones back on the default. Setting it to 10 GiB or lower changes nothing, because the tier floor still applies.

In `EngineAttemptPlan.kt`:

- `FLOAT32_EXTRA_AVAIL_MEM_BYTES` is the FLAGSHIP init-time margin. Changing it moves the threshold at which FLOAT32 is tried; it does not turn FLOAT32 off.
- `MID_RANGE_FLOAT32_MIN_AVAIL_MEM_BYTES` (3.2 GiB) is the MID_RANGE init gate. Raising it is a tighten: more launches start at the default precision. Lowering it is a loosen, and it should not go below 3.0 GiB without new measurements.

## Consequences

- The S21 (Exynos 2100, Mali, 8 GB) and MID_RANGE GPUs use FLOAT32 when availMem is at least 3.2 GiB at init, except for a reload on a locked phone, a load for a spoken request, and every load while "Hey Jandal" is on, below 10 GiB of RAM (27 and 28 Dec). Below that gate they run at the default precision, and digit garbling returns on those launches (visible as READY reason=MEMORY_SHORT). Adreno, MediaTek and Tensor MID_RANGE phones are unmeasured.
- Inflect Micro (1024 MiB floor) may be refused more often on 8 GB phones under FP32; it falls back cleanly.
- If MemAvailable is below 2 GiB at init, the GPU is skipped and E-4B runs on CPU. The 0.1.23 Play smoke on the S23U had 1,408 MB free and TTFT of 27 to 129 s (#2392, 10 Dec).
- Between 2 GiB and the gate (3.2 GiB on MID_RANGE, 3.6 GiB on FLAGSHIP), a qualifying phone starts the GPU at the default precision (logged as `float32 memory short`).
- The shipped 7000-token config has not had a full quality run. The window sweep ran only a window and memory check at 7000 (`docs/evidence/2392-levers/README.md`, "Not measured").
- The screen-off and foreground low-memory kills with Gemma and Kokoro loaded are tracked in #2392. The extra GL memory from FLOAT32 is part of that footprint.

## References

- Issues: #1765 (digit and word loss), #2130 (FLOAT32 gate and cost figures, merged), #2395 (RAM gate and READY diagnostics, merged), #2392 (memory and the 9 Dec decision), #2407 (model-aware context cap, merged 9 Dec), #2409 (estimator under-count), #1630 (mobile-QAT weights), #968 (numeric reliability, open), #2665 (kill guard, open)
- Evidence: `docs/evidence/2395/SCORES.md`, `docs/evidence/2392-levers/README.md`
- Code: `core/inference/src/main/java/com/kernel/ai/core/inference/BackendType.kt` (`activationDataType`), `EngineAttemptPlan.kt` (`planGpuAttempts`)
