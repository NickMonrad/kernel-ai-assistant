---
status: proposed
date: 2026-12-17
decided-by: pending owner decision on the delay (#2674; PR #2686)
---

# On LOW_POWER devices, release the inference engine a fixed delay after the app goes to the background

On LOW_POWER devices (the 4 GB tier) the app releases the inference engine once it has stayed in the background
with the engine ready and idle for a fixed delay. FLAGSHIP and MID_RANGE devices keep the existing path: release
only under memory pressure. This ADR records the choice and its cost. The delay value is still an owner decision.

## Context

Android's background memory limit for the app is about 1 GB of anonymous RSS plus swap. On the S21 (a LOW_POWER
proxy, forced to that tier) the loaded E-2B engine holds about 1.29 GB of anonymous memory and swap after the first
reply. The existing release path runs from `onTrimMemory` at `TRIM_MEMORY_BACKGROUND`. On the S21 that level arrived
about 65 s after HOME. For that whole window the app was over the limit (#2674).

The Play memory limit is the reason this matters. An app that stays over the limit in the background is a vitals
problem on the 4 GB tier, and the owner wants the background footprint under the limit within seconds.

## Decision

`BackgroundEngineReleaseCoordinator` (app module) releases the engine through the existing
`InferenceEngine.releaseForMemoryPressure()` when all of these hold, and the state has held for the delay:

- the app is in the background;
- the engine is ready;
- no reply is generating or speaking, and no voice turn holds the generation service.

The release is timed only on LOW_POWER. The delay is `LOW_POWER_BACKGROUND_RELEASE_DELAY_MS`, currently 3 s.
A background period shorter than the delay does not release, so a quick app switch keeps the engine. If the engine
comes back up while still backgrounded, it is released again after the same delay.

Nothing else changes: `onTrimMemory`, the release under pressure, and the non-LOW_POWER tiers keep their behaviour.

## Alternatives

- **Keep the trim-level release only.** Rejected. TRIM_MEMORY_BACKGROUND arrives too late on the S21 (about 65 s).
- **Release at the moment of backgrounding, with no delay.** Rejected. A notification glance or recent-apps peek
  would destroy the KV cache and force a cold load on return.
- **Apply the timed release on every tier.** Rejected for now. FLAGSHIP and MID_RANGE devices have the headroom, and
  the cost of a cold load would fall on users who do not need it. The owner has not asked for it.

## Cost

- **KV cache is lost.** The conversation's short-term memory lives in the LiteRT KV cache, and a release clears it.
  Memory for earlier turns is kept in Room and in the episodic store; the in-session KV context is not.
- **Cold load on return.** The next reply after a background release reloads the model. The S21 measurement in
  PR #2686 gives the reload-to-ready time and the first-token time; they are the main cost of this decision.
- **Engine reload cost in the background.** Only the foreground path reloads the engine, so a background timer does
  not trigger a load by itself.

## Open decision: the delay

The value is `LOW_POWER_BACKGROUND_RELEASE_DELAY_MS = 3_000L`. The owner has not chosen it. The value trades a
quick-app-switch cost (a longer delay keeps the engine for brief switches) against how long the app stays over the
limit (a longer delay keeps the footprint high for longer). Fill in the chosen value and its evidence here before
this ADR is accepted.

## Consequences

- The LOW_POWER background release is a timed behaviour, not a memory-pressure response. Tests must cover the
  delay boundary (`BackgroundEngineReleaseCoordinatorTest`).
- Embedding and classifier models are not released by this path. Only the chat engine is.
- The remaining acceptance for #2674 is tracked in a follow-up issue (per-state regression check, Play vitals P90,
  the Android 17 MemoryLimiter check, and the bitmap audit).
