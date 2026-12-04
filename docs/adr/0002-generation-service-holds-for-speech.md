---
status: accepted
date: 2026-11-30
decided-by: owner, 30 Nov 2026, after the #2252 measurement (https://github.com/NickMonrad/kernel-ai-assistant/issues/2252#issuecomment-7264714540); built in PR #2237 (`68058fcec`)
---

# The reply's generation service stays up while the reply is spoken, with a time limit

> **Measured outcome, 30 Nov 2026 (#2252):** the original acceptance condition (screen-off chunk gaps of about 1 s
> or less) was **not met**: case-2 gaps were 2.5 s and 3.5 s. The owner accepted this ADR on a different basis. It
> keeps the reply's speech alive with the screen off: with Jandal as the ASSISTANT role holder, the foreground start is
> allowed and the reply is spoken. It does not remove chunk gaps. Every case had a gap of at least 2.5 s (maximum
> 7.2 s), the screen-on control included (up to 6.0 s), so the gaps are not specific to screen-off. The owner reads
> them as synthesis speed; #2252 did not measure that (n = 2 per case). Tracked separately: #2267 (chunk gaps), #2265
> (no sound until the whole reply has generated, 52–116 s), #2264 (a reply started with the screen off never
> generates when Jandal is not the ASSISTANT), #2262 (speech stops after the first chunk).

When a reply starts or finishes with the screen off or the phone locked, Android moves Jandal's process to the
small cores. Speech synthesis then ran at about 3× real time instead of 0.4–0.9×, and testers heard 13–20 s of
silence between spoken chunks (#1959). Android may refuse to start a `mediaPlayback` foreground service from the
background, so `SpeechPlaybackService` may not be startable once the screen is already off. The proposal: the
`InferenceGenerationService` started at send time (type `specialUse`) is already in the foreground, and it would
stay up while that reply is spoken. It would no longer stop as soon as generation ends. Each speech start would
re-arm a 630 s (10.5-minute) cap that releases the hold if speech end is never reported. A 30 s linger after a screen-off
reply (PR #2119) and a 180 s voice handoff hold for a voice quick action (#2264, see Consequences) are the other time-based holds.

## Open question

The premise is that a foreground service keeps speech at normal speed. #1995's on-device QA contradicts this for
the case that matters. With `SpeechPlaybackService` foreground (`isForeground=true`, `mediaPlayback`) on the S21:

- A reply started after screen-off (row 2) ran at rtf 4.36–5.80, with chunk gaps of 4.5–31.0 s.
- Speech started before screen-off (row 1b) ran at rtf 0.97–1.12, with gaps of 1.2–5.3 s. It also showed no improvement.

(#1995, "Independent on-device QA".) The premise is unproven. PR #2237 does not yet show a chunk gap ≤ ~1 s.

**Partly answered by #2252 (30 Nov 2026):** the gaps are not specific to screen-off, since the screen-on control has them too. Their cause was not measured. See the measured outcome above.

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
- The 630 s cap releases only the service hold, never the speech itself. It was 5 minutes until #2327 (PR #2347) raised it: three native calls at the 180 s cap, one 60 s load step and a 30 s margin. It is a safety net for a missing speech end, not an upper bound on reply length.
- Both cases from PR #2237 are closed by #2305: quick-action speech from a local answer keeps its hold until the speech stops or fails,
  and a spoken chat reply that ends with the screen on before its speech starts keeps the turn's hold until the speech ends.
- The #2264 voice handoff: `startVoiceHandoff` starts the service from `MainActivity` while the voice quick action is still in the foreground, so a reply can run with the screen off. A local answer releases the quick action's hold when its skill finishes, or, if it is spoken, when its speech stops or fails, and a `NeedsSlot` route releases it when routing ends. A chat hand-off (a fall-through, a planner route, or a confirmation, including a skill miss that falls through) passes that hold to the chat turn, which takes its own hold on acceptance and only then releases it, so there is no moment without a hold. Each hold is independent and ends at a 180 s cap. A spoken chat reply, planner or not, keeps the turn's hold until its speech completes or fails, so the service is still running when the speech starts (with the screen off, the speech start can be refused without it). A typed reply, or a voice turn that speaks nothing, releases at turn end. The reply hold is not limited to the screen-off case: it runs with the screen on too, bounded by the 180 s cap and the speech length (review L-3, accepted). The cap must exceed the 150 s model init watchdog. The voice handoff is not a speech hold.
- The `specialUse` subtype now covers the typed or spoken request until the response is generated or the request ends without one, its generation, and speaking the response aloud with the screen on or off (each time-limited), so the manifest subtype, the Play declaration row, and SPECIFICATION §2.6 were all changed together for this decision. Play Console text changes, so #2243 must submit the new wording.
- Scope widened in #2305: typed and spoken chat requests hold the service from acceptance until their turn ends, not only voice quick actions. Release happens at turn end rather than at response start. The engine's own reply hold covers generation, so the service lifetime matches; a response-start release would need per-turn ownership of the reply. The Play Console FGS declaration must be resubmitted before this ships to Play (#2243).

## References

- Problem and measurements: #1959 (PR #1995 and PR #1951 measurements), #2000, #1989
- The 30 s reply linger: PR #2119 (`ReplyLingerGate` in `core/inference/.../InferenceGenerationService.kt`)
- This proposal: PR #2237 (its notes give the chunk-gap limits and the two open cases)
- Measurement and decision: #2252; follow-ups #2262, #2264, #2265, #2267
- Foreground-service declarations: [`../release-audit/play-permission-declarations.md`](../release-audit/play-permission-declarations.md); spec §2.6 in [`../SPECIFICATION.md`](../SPECIFICATION.md)
