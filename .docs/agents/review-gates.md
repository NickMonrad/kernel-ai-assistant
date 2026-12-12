# Review Gates

Per-subsystem evidence and regression checks for PR review. Use the section whose triggers match the diff; a PR can hit several. General items live in `review-checklist.md`; risk tiers in `risk-based-evidence-policy.md`.

**Devices, all gates:** S23U is the default; the S21 is a second test device for parallel runs, overflow, or second-SoC (Exynos) comparison. Follow the Device Handling Rules in `risk-based-evidence-policy.md` (explicit `adb -s <serial>`, house rules, lock protocol).

## Voice (STT / TTS / VAD / wake-word)

**Triggers:** STT or TTS engine or pipeline; VAD parameters or lifecycle; wake-word model, threshold or processing; audio focus; alert-time listening; voice mode or push-to-talk.

| Change | Minimum evidence |
|---|---|
| Isolated STT engine swap | That engine's recognition path with representative audio |
| TTS voice tweak | That TTS backend, one utterance |
| VAD threshold | Onset/offset with varied audio levels |
| Wake-word threshold | Detection at near-threshold audio |
| Shared lifecycle (audio focus, orchestration, alert-time) | Broader voice integration suite |

**On-device:** always for audio focus acquire/release, wake-word/VAD interaction, alert-time listening, STT no-match retry; required for STT/TTS engine swaps and audible-behaviour changes (an ADB harness gives functional evidence but does not replace listening checks). Not for config-only changes with no audible effect. S23U evidence is required for voice changes.

**Regressions:** audio focus acquired and released on start/stop; wake word triggers after VAD state changes; no infinite STT no-match retry or stall; TTS tail not clipped; thinking-mode fallback when LiteRT fails to populate; the relevant engine backend actually exercised.

**Commands:** `./gradlew :core:voice:testDebugUnitTest`; `adb -s <serial> shell dumpsys media_session`; `adb -s <serial> logcat -s KernelAI AudioManager`. On-device STT/wake-word procedures: `docs/automated-testing.md` (there is no generic `voice` harness phase).

## LiteRT / model handling

**Triggers:** inference engine or session lifecycle; model loading, warmup, KV cache; context budget; `generateStructuredOnce`; NPU/GPU/CPU backend selection; `safeTokenCount`; conversation state or session isolation; blank-response handling.

| Change | Minimum evidence |
|---|---|
| Session isolation | 3 independent intents in sequence, each returns the correct intent |
| Context budget | Budget scales with window size, not a fixed absolute (#1093) |
| Blank-response guard | 0-token output → retry without RAG → fallback; a non-empty DirectReply with blank model output returns without retry |
| Backend fallback | NPU → GPU → CPU with a forced failure at each tier |
| Structured output | `generateStructuredOnce` with varied schema shapes; no hang on malformed schema or empty response |

**On-device:** required for warmup timing and cross-command contamination (the S21 has a known intermittent warmup timeout). Not for unit-testable logic (budget maths, schema parsing) or build/config.

**Regressions:** `conversation.reset()` clears the KV cache, not just state variables; token counts go through `safeTokenCount()`; 3+ independent intents keep distinct parameters; warmup completes in the expected window.

**Commands:** `./gradlew :core:inference:testDebugUnitTest`; `python3 scripts/adb_skill_test.py --tags safe_smoke` (session isolation); `--tags deterministic_core` (blank responses; selects 77 cases by default). Routing evidence on the S21/S23U should add `--allow-long-clock`, which selects all 97 `deterministic_core` cases; without it the run skips the 20 cases that set a long timer, alarm or reminder.

## Permissions

**Triggers:** new Android permissions; runtime request flows; repair paths (missing permission mid-flow); revocation handling; Settings deep-links; rationale dialogs or permission screens. Spec: `docs/specs/permissions-ux.md`.

| Change | Minimum evidence |
|---|---|
| New permission request | Full flow: first-run → denied → revoked → repair |
| Permission UI | Screenshots of every permission state + repair path |
| Settings bridge | Deep-link to OS settings and return |
| Graceful degradation | Behaviour with each permission denied/revoked |

**On-device:** required for all runtime permission flows (automation cannot drive the system dialog faithfully). Not for unit-testable state or rendering logic.

**Regressions:** rationale shown before the request where applicable; permission requested at the right time; deny continues gracefully and re-requests only at an appropriate time; "Don't ask again" routes to Settings or degrades; revoking in OS Settings while running is detected and offers repair; repair mid-flow works without a crash; features degrade in proportion to the missing permission; Settings deep-link opens the right page; no crash on revocation.

**Commands:** `adb -s <serial> shell pm grant|revoke ai.jandal.assistant.debug <permission>`; `adb -s <serial> shell am start -a android.settings.APPLICATION_DETAILS_SETTINGS -d package:ai.jandal.assistant.debug`. S21-bound permission suites: see the risk policy.

## Test harness

**Triggers:** `scripts/adb_skill_test.py`; evidence generation, normalisation or publishing scripts; the evidence schema (`docs/testing/test-evidence-schema.md`); pre-flight oracle or pass/fail fixtures; dashboard builders. Run commands: `docs/automated-testing.md`.

| Change | Minimum evidence |
|---|---|
| Oracle/fixture | Deliberate pass and deliberate fail fixtures both report correctly |
| Evidence schema | Old-format evidence still validates; new format generates; version bump documented |
| ADB stream | No `logcat -c` corruption (#1181); output captured |
| Publishing | Dry-run publish validates with no side effects |
| Dashboard | Builds without JS errors on current evidence |

**On-device:** required for ADB pipeline (stream health, log capture) and harness core logic. Not for schema, publishing, dashboard or pure script changes covered by oracle + unit tests.

**Regressions:** oracle passes before collection; no false `NO_MATCH` in summaries; output paths consistent; no file-descriptor exhaustion with many cases.

**Commands:** `python3 scripts/adb_skill_test.py --tags safe_smoke` (runs the oracle preflight; there is no `--oracle` flag); `python -m pytest scripts/tests/`; `python scripts/publish_test_evidence.py --dry-run`.

## Navigation / UI

**Triggers:** navigation graph or routes; settings flows; bottom bar, tabs, drawer; dialogs, sheets, overlays; back-stack behaviour; new screens; theme, typography or spacing. Patterns: `docs/UX_PATTERNS.md`.

| Change | Minimum evidence |
|---|---|
| Single screen content | Screenshot of the changed screen |
| Route change | Back-stack for that route + tab return |
| Dialog / sheet | Screenshot + every dismiss path |
| Theme / colour | Light and dark screenshots |
| Layout / spacing | Screenshot at reference width |
| New screen | Screenshot + back-stack + tab return |

**On-device:** required for back-stack changes, overlay dismiss paths, rotation, font-scale clipping, TalkBack focus order. Not for content/colour changes a screenshot settles.

**Regressions:** System Back, app-bar Up and gesture nav agree; tab return keeps state; rotation loses nothing; both themes legible; large font scale doesn't clip; TalkBack order logical; 48dp targets, 8dp grid, contrast per `.omp/AGENTS.md`.

**Commands:** `./gradlew :app:assembleDebug`. For instrumented runs on a phone, follow `.docs/agents/validation.md`; do not run bare `connectedDebugAndroidTest` there.

## Wallpaper / theme

**Triggers:** wallpaper picker, import, save/restore, delete; solid-colour wallpapers; dynamic colour; dark-mode override; theme persistence.

| Change | Minimum evidence |
|---|---|
| Set / import | From gallery, camera and file |
| Restore | Saved wallpaper restores after restart |
| Delete | Removes both the in-app and the storage reference |
| Solid colour | Apply, restore, delete |
| Dynamic colour | Theme follows wallpaper colour change |
| Dark mode | Every wallpaper in light and dark |

**On-device:** required for visual appearance (colour, scaling, cropping), dynamic colour, dark-mode consistency. Not for unit-tested persistence or covered file I/O.

**Regressions:** restore survives process death; no bitmap leaks on rapid set/delete.

**Commands:** `adb -s <serial> shell run-as ai.jandal.assistant.debug ls files/chat_wallpapers/`.
