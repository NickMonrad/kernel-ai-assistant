---
status: proposed
date: 2026-11-29
decided-by: pending. PR #2237 merged 29 Nov 2026 (`68058fcec`); accepted only once a measured screen-off chunk gap is ≤ ~1 s on the S21 or S23U
---

# The reply's generation service stays up while the reply is spoken, with a time limit

> **Status, 29 Nov 2026:** the code is on main (PR #2237). The decision stays `proposed` until the measurement in
> the open question below shows it fixes the screen-off gaps. If it does not, supersede this ADR.

When a reply starts or finishes with the screen off or the phone locked, Android moves Jandal's process to the
small cores. Speech synthesis then ran at about 3× real time instead of 0.4–0.9×, and testers heard 13–20 s of
silence between spoken chunks (#1959). Android may refuse to start a `mediaPlayback` foreground service from the
background, so `SpeechPlaybackService` may not be startable once the screen is already off. The proposal: the
`InferenceGenerationService` started at send time (type `specialUse`) is already in the foreground, and it would
stay up while that reply is spoken. It would no longer stop as soon as generation ends. Each speech start would
re-arm a 5-minute cap that releases the hold if speech end is never reported. A 30 s linger after a screen-off
reply (PR #2119) remains the only other time-based hold.

## Open question

The premise is that a foreground service keeps speech at normal speed. #1995's on-device QA contradicts this for
the case that matters. With `SpeechPlaybackService` foreground (`isForeground=true`, `mediaPlayback`) on the S21:

- A reply started after screen-off (row 2) ran at rtf 4.36–5.80, with chunk gaps of 4.5–31.0 s.
- Speech started before screen-off (row 1b) ran at rtf 0.97–1.12, with gaps of 1.2–5.3 s. It also showed no improvement.

(#1995, "Independent on-device QA".) The premise is unproven. PR #2237 does not yet show a chunk gap ≤ ~1 s.

## Considered options

- **Stop the service when generation ends (the earlier behaviour).** Speech that outlives generation loses
  foreground scheduling, and long replies stall with the screen off.
- **Start `SpeechPlaybackService` early, while the UI is still visible** (#2000 option 2, using a "speech pending"
  signal from `SpeechStopCoordinator`). This needs no change to the generation service. It cannot help a reply
  that starts after the screen is already off, because the start would come from the background.
- **Keep the already-promoted generation service up** (#2000 option 1, proposed). There is no new start from the
  background, so the OS cannot deny it.

## Consequences

- The `specialUse` subtype would cover speaking the reply as well as generating it. The manifest's
  `PROPERTY_SPECIAL_USE_FGS_SUBTYPE`, the Play Console declaration and
  [`../release-audit/play-permission-declarations.md`](../release-audit/play-permission-declarations.md) must use
  the same wording. Change all three together. Play review compares them. The Play Console update is tracked in #2243.
- The subtype text was already out of date before this proposal. PR #2119 (merged 27 Nov) added a 30 s
  `ReplyLingerGate` linger after a normally completed reply, so the service is also held after screen-off replies
  without speech. The declaration must describe that too.
- `:core:inference` cannot depend on `:core:voice`. The app module bridges them: `SpeechStopSessionManager` calls
  `InferenceGenerationService.setSpeechHeld(context, held)`.
- The 5-minute cap releases only the service hold, never the speech itself.
- Two cases remain open, as noted in PR #2237: quick-action speech with no generation has no service to hold. A
  reply that ends with the screen on, before its speech starts, still stops the service at reply end.

## References

- Problem and measurements: #1959 (PR #1995 and PR #1951 measurements), #2000, #1989
- The 30 s reply linger: PR #2119 (`ReplyLingerGate` in `core/inference/.../InferenceGenerationService.kt`)
- This proposal: PR #2237 (its notes give the chunk-gap limits and the two open cases)
- Foreground-service declarations: [`../release-audit/play-permission-declarations.md`](../release-audit/play-permission-declarations.md); spec §2.6 in [`../SPECIFICATION.md`](../SPECIFICATION.md)
