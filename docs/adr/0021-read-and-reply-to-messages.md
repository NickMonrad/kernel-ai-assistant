---
status: proposed
date: 2026-11-29
decided-by: owner intent, 29 Nov 2026; the method waits on #1822
---

# Jandal will read the user's messages and reply to them (method open)

Jandal aims to replace Google Assistant, so it needs to work with messages, not only send them. The owner wants
two capabilities (29 Nov 2026):

1. **Ask about messages on demand**, the way the user can already ask "what's in my calendar?". Calendar reading
   uses the `READ_CALENDAR` runtime permission through `CalendarContract`, requested when the feature is first used.
2. **Read incoming message notifications aloud and reply to them**, as in the messaging epic #884, with replies
   through `RemoteInput` (#885).

Today Jandal reads no messages. It declares no `READ_SMS` and has no notification listener. It only drafts
messages for the user to send ([ADR-0010](0010-user-mediated-sms-and-email.md)).

## Options to decide (#1822)

- **A notification listener** (`NotificationListenerService`): reads the active notifications of any messaging app
  (SMS, WhatsApp, Signal), and enables `RemoteInput` replies without SMS permissions. It sees only conversations
  with a current notification, not message history. It also exposes every notification on the phone, not only
  messages (#1822 review note, 13 Nov).
- **The SMS inbox** (`READ_SMS`): full SMS history for on-demand questions, but SMS only. It is a Play-restricted
  permission, normally allowed only for the default SMS app or a listed exception. Whether a default assistant
  qualifies is unverified (#1822).
- **Email:** no on-device provider exists for Gmail. Reading email would need the provider's API, which is a
  network exception under [ADR-0003](0003-local-first-no-cloud-inference.md), like Nextcloud sync. Not scoped yet.

## Constraints any option must meet

- Message text is **untrusted input**. It can carry prompt injection, so it must never trigger a tool call on its
  own or reach a send without the user's confirmation (#1811 tiers; sends follow ADR-0010 or its successor).
- Message content stays on the device ([ADR-0003](0003-local-first-no-cloud-inference.md)).
- The release-scope gates in [ADR-0020](0020-release-scope-for-models-and-voices.md) apply, including the Play
  declarations and Data Safety.

When #1822 decides, rewrite this ADR with the chosen method and set it to `accepted`. If direct sending is chosen,
supersede ADR-0010 at the same time.

## References

#884, #885, #886, #638, #1811, #1822 (spike and 13 Nov review note); `CalendarEventStore.kt` for the calendar pattern.
Note: #884's permission table is stale. It lists `SEND_SMS` and a notification listener as already granted, and the app declares neither.
