---
status: accepted
date: 2026-04-13
decided-by: owner (#247); #1822 (Play restriction and the send rule) and #1811 (tool tiers) in Nov 2026
---

# Jandal drafts SMS and email; the user sends them

`send_sms` and `send_email` open the user's messaging or mail app with the message filled in, using
`ACTION_SENDTO` with `smsto:` or `mailto:`. The user reviews it and taps Send there. Jandal never sends a
message itself. The original plan had background sending with `SEND_SMS`. It was replaced in #247 (13 Apr),
matching Google AI Edge Gallery. `ACTION_SENDTO` is used instead of the generic share sheet (`ACTION_SEND`), so
only messaging or mail apps are offered.

Two later decisions hold this in place:

- **Play policy:** `SEND_SMS` and `READ_SMS` are restricted Google Play permissions, normally limited to the default
  SMS handler and a short list of exceptions (#1822). The main manifest does not declare `SEND_SMS`, and its git
  history has never added it.
- **Safety rule for any future direct send** (#1822, "Fixed design rule", built on the #1811 tier T4): every send
  is always confirmed with the recipient and the full text, and is never sent from a locked phone. Composer
  hand-off satisfies this, because the user confirms in the other app.

## Consequences

- The spec's earlier "explicit intents only" wording for SMS and email was wrong for this design and is corrected:
  the rule is user-mediated composers, never silent sending.
- The recipient can come straight from the model. An email address or a raw phone number in the `contact`
  parameter is used as is; a name is resolved through Contacts. The composer hand-off is therefore the only
  exfiltration guard: the user sees the recipient and the full text before sending. An earlier spec line claiming
  the model never supplies the recipient was wrong and is corrected (spec §5, 29 Nov 2026).
- #1822 is an open spike on sending directly, including Notification `RemoteInput` replies. Any direct send needs
  a new ADR that supersedes this one.

## References

#247, #1811, #1822; `NativeIntentHandler.kt`; spec §5 in
[`../SPECIFICATION.md`](../SPECIFICATION.md); `.docs/agents/decision-heuristics.md`.
