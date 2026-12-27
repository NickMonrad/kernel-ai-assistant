---
status: accepted
date: 2026-12-17
decided-by: owner, 17 Dec 2026, on the delay (10 s); #2674, PR #2686
---

# On LOW_POWER devices, release the inference engine a fixed delay after the app goes to the background

On LOW_POWER devices (the 4 GB tier) the app releases the inference engine once it has stayed in the background
with the engine ready and idle for a fixed delay. FLAGSHIP and MID_RANGE devices keep the existing path: release
only under memory pressure. This ADR records the choice and its cost. The owner chose the delay on 17 Dec 2026 (10 s).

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

The release is timed only on LOW_POWER. The delay is `LOW_POWER_BACKGROUND_RELEASE_DELAY_MS`, 10 s (owner decision, see "Decision: the delay").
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

- **Background means the activity is stopped, not only that another app is open.** The release reads
  `JandalActivityVisibility.foreground`, which is false whenever no Activity is started. A screen timeout or a
  device lock during a chat therefore counts as background. A user who pauses mid-conversation and comes back after
  the delay loses the KV cache, and their next reply pays a cold load.
- **KV cache is lost.** The conversation's short-term memory lives in the LiteRT KV cache, and a release clears it.
  Memory for earlier turns is kept in Room and in the episodic store; the in-session KV context is not.
- **Cold load on return.** The next reply after a background release reloads the model. The measured cost is in
  "Measured cost" below.
- **Background paths can load the engine too.** The timer only releases, but three background paths can initialise
  the engine while the app is backgrounded, and the timer then releases it again after the delay:
  - `NoteSmartTitleUseCase.schedule()` is called by `NativeIntentHandler` when a note is saved without a title. If the
    engine is not ready, it initialises the engine in the background, then generates a title. Cost per note: one cold
    load plus one title generation, on LOW_POWER, when the engine was released.
  - The Kokoro and Inflect auto-checks can load the chat model in the background through
    `ChatModelLoader.ensureLoaded()` once their pack is ready. Cost: one cold load, once per pending check.
  - Background loads are not gated by the timer, so a load and a release can alternate while the app stays in the
    background. The release always fires after the delay, so a load costs one cold start per trigger.
- **A release can land well after the delay.** While a one-shot generation holds `generationMutex` with
  `isGenerating` false, the release waits and retries each second until the mutex is free. The mutex is held during
  the one-shot's conversation swap and restore (the log shows `CONV_REBUILD reason=generateOnceRestore`). The likely
  source is the after-reply title or profile extraction; this is not yet confirmed. On the S21 run the release
  landed about 18 s after HOME, not 3 s (see "Measured cost").
- **A multi-call flow can lose its output.** The retry loop can land the release between the model calls of a
  multi-call flow, such as a meal plan. A backgrounded meal plan on LOW_POWER can then end with no output. It fails
  cleanly and does not crash. Tracked in #2692.

## Measured cost

S21 (R5CR605B71K, Exynos, forced LOW_POWER, CPU backend, E-2B), CI build of commit 171d233a9, 17 Dec 2026.
Each turn asked "Name three planets in the solar system." Time to first token (TTFT) is the `first_token` stage
of `TTFT_STAGE`, measured from when the send was accepted. The engine-side figure is from `generate_called`.

| Turn | Condition | TTFT, send to first token | Engine, generate to first token |
|---|---|---|---|
| 1 | Cold start, first reply of the session | 25.3 s | 23.3 s |
| (a) | Warm second turn | 35.3 s | 29.0 s |
| (b) | HOME, release, return, then ask | 29.5 s | 23.7 s |
| (c) | Warm again | 34.7 s | 28.9 s |

- **Difference (b) minus (a): −5.8 s.** Difference (c) minus (a): −0.7 s. In this run the release did not
  add to TTFT. The reload ran on return, before the question was sent, and cost about 4.5 s on the loading screen
  (engine ready 4.5 s after the app resumed). Run-to-run variation is about ±5 s, with the battery at 96 % and
  the phone at 34–38 °C.
- **Warm turns are not faster than cold.** Each turn logged `prompt_reset` of 3.8–4.1 s, so the KV cache from the
  previous turn was not reused. This is the path that decides warm TTFT, and it is not part of this ADR.
- **Release timing.** HOME at 13:46:47.96. The LOW_POWER timer fired at +3 s, but the release was skipped each
  second while the generation mutex was held. A one-shot generation (`CONV_REBUILD reason=generateOnceRestore`) held
  it from HOME to about +18 s, with `isGenerating` false. The release landed at 13:47:06 (+18 s), and the teardown
  logged completion at 13:47:09. The retry loop (MED-1) is what made the release land. The delay alone did not
  guarantee it. The origin of the one-shot was not identified.
- **Episodic sweep.** The sweep gate opened at HOME and closed at the release (+18 s). The sweep needs the gate open
  for 20 s, so it never ran in the background.
- The PR's background-memory metric (anonymous RSS plus swap) was not re-measured for round 3. The earlier
  measurement stands.

## Decision: the delay

Owner decision, 17 Dec 2026: the delay is `LOW_POWER_BACKGROUND_RELEASE_DELAY_MS = 10_000L` (10 s).

Reason: a reload costs about 4.5 s on return, and warm turns reuse no KV cache today (#2691). A 10 s delay avoids
that reload on quick app switches, without long stretches over the 1 GB background limit. The trade-off is the one
described under Context: a longer delay keeps the footprint high for longer.

Note on the delay and warm turns: warm turns currently replay the history after the after-reply one-shot, so they
reuse no KV cache. A longer delay therefore saves only the ~4.5 s engine reload on return, not a history replay.
Revisit the delay if #2691 is fixed, because then warm turns could reuse the cache and a longer delay would save more.

## Consequences

- The LOW_POWER background release is a timed behaviour, not a memory-pressure response. Tests must cover the
  delay boundary (`BackgroundEngineReleaseCoordinatorTest`).
- Embedding and classifier models are not released by this path. Only the chat engine is.
- The remaining acceptance for #2674 is tracked in #2690 (per-state regression check, Play vitals P90,
  the Android 17 MemoryLimiter check, and the bitmap audit). The delay decision is made (see "Decision: the delay").

## Amendment, 26 Dec 2026: every tier (#3264)

The alternative "Apply the timed release on every tier" was rejected because larger phones were thought to have the
headroom. Measurements on #3264 say otherwise. On the S23U (12 GB, E-4B) `TRIM_MEMORY_BACKGROUND` did not arrive within
10 minutes, 2 to 5 GB stayed taken, and Android closed other apps.

- MID_RANGE and FLAGSHIP now release after `BACKGROUND_RELEASE_DELAY_MS`, 60 s. LOW_POWER keeps 10 s. Owner decision,
  26 Dec 2026, recorded on #3264.
- More work blocks the release: a "Hey Jandal" question being captured or held for a tap, and a voice speed check.
- A coroutine timer stands still while Android has the cached process frozen, so an inexact alarm backs it up
  (`BackgroundReleaseAlarm`). The alarm stays set until the native close has returned.
- With the screen off the release starts 10 s earlier, at 50 s. On the S23U, Samsung's freezer stops the app 55 to 65 s after
  the screen goes off. In 7 of 9 tries it hit the release or came just before it, and the memory stayed held.
- The teardown after a release runs under `initializationMutex`.
- **The summary catch-up (#3069) does not start the delay again.** The 60 s rule comes first. When the release falls due, the
  catch-up finishes the chat it is on and starts no other. The model is freed right after that. The rest of the backlog waits
  until the model is loaded and idle again. The running chat is not cut off, because a long chat would then never get its
  summary and would hold up the others each time.
- An exception for a charging phone with its screen off was dropped. Samsung's freezer stops the app about a minute after the
  screen goes off, and the alarm does not wake a sleeping phone. Without a wake lock or a foreground service the model could
  stay loaded in a frozen app.
