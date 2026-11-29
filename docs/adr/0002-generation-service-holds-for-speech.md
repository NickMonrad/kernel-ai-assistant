---
status: proposed
date: 2026-11-29
decided-by: pending; becomes accepted when PR #2237 merges
---

# The reply's generation service stays up while the reply is spoken, with a time limit

When a reply starts or finishes with the screen off or the phone locked, Android moves Jandal's process to the
small cores. Speech synthesis then ran at about 3× real time instead of 0.4–0.9×, and testers heard 13–20 s of
silence between spoken chunks (#1959). Android also refuses to start a `mediaPlayback` foreground service from
the background, so `SpeechPlaybackService` cannot be started once the screen is already off. The decision: the
`InferenceGenerationService` started at send time (type `specialUse`) is already in the foreground, and it stays
up while that reply is spoken. It no longer stops as soon as generation ends. Each speech start re-arms a
5-minute cap that releases the hold if speech end is never reported. A 30 s linger after a screen-off reply
(PR #2119) remains the only other time-based hold.

## Considered options

- **Stop the service when generation ends (the earlier behaviour).** Speech that outlives generation loses
  foreground scheduling, and long replies stall with the screen off.
- **Start `SpeechPlaybackService` early, while the UI is still visible** (#2000 option 2, using a "speech pending"
  signal from `SpeechStopCoordinator`). This needs no change to the generation service. It cannot help a reply
  that starts after the screen is already off, because the start would come from the background.
- **Keep the already-promoted generation service up** (#2000 option 1, chosen). There is no new start from the
  background, so the OS cannot deny it.

## Consequences

- The `specialUse` subtype now covers speaking the reply as well as generating it. The manifest's
  `PROPERTY_SPECIAL_USE_FGS_SUBTYPE`, the Play Console declaration and
  [`../release-audit/play-permission-declarations.md`](../release-audit/play-permission-declarations.md) must use
  the same wording. Change all three together. Play review compares them. The Play Console update is #2243.
- `:core:inference` cannot depend on `:core:voice`. The app module bridges them: `SpeechStopSessionManager` calls
  `InferenceGenerationService.setSpeechHeld(context, held)`.
- The 5-minute cap releases only the service hold, never the speech itself.
- Two cases remain open (#2000): quick-action speech with no generation has no service to hold. A reply that ends
  with the screen on, before its speech starts, still stops the service at reply end.

## References

- Problem and measurements: #1959 (PR #1995 and PR #1951 measurements), #2000, #1989
- The 30 s reply linger: PR #2119 (`ReplyLingerGate` in `core/inference/.../InferenceGenerationService.kt`)
- This decision: PR #2237
- Foreground-service declarations: [`../release-audit/play-permission-declarations.md`](../release-audit/play-permission-declarations.md); spec §2.6 in [`../SPECIFICATION.md`](../SPECIFICATION.md)
