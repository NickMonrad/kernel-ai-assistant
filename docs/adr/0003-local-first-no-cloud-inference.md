---
status: accepted
date: 2026-04-08
decided-by: owner, at project start
---

# Inference runs on the device; network use is limited to named, bounded exceptions

Jandal is a privacy-centred assistant. Every language model, embedding, speech and wake-word inference runs on
the phone, and the app never calls a cloud LLM or inference endpoint. This was set in the first commits
(`e34d8b493`, `f0c94ca00`, 8 Apr 2026). Agent instructions repeat it ("never introduce network calls to cloud
inference endpoints"). No alternative was weighed; this is the product's premise, not a trade-off within it.

"Local-first" does not mean "offline". Each network feature is opt-in or sends only what the task needs, and
[`PRIVACY.md`](../../PRIVACY.md) lists them:

- **Weather and geocoding:** device location is rounded to 2 decimal places before any call (#1260, #1696).
  Typed place names go to the geocoder. MET Norway receives the rounded coordinates and the user's IP address.
- **Currency:** Frankfurter receives the currency codes, never the amount.
- **Wikipedia lookups:** the search text, over HTTPS.
- **Model and voice downloads:** HTTPS only, with cleartext denied in `network_security_config.xml`
  (#1678, #1698). Hugging Face sign-in is optional.
- **Nextcloud sync:** opt-in per list, over CalDAV and HTTPS. Room stays the source of truth (#1490).
- **Online speech recognition:** off by default, with its own switch in Settings.

## Consequences

- A feature that needs a new host must name it, say what it sends, and add it to `PRIVACY.md` and the Play Data
  safety form (#1260, #1679).
- README and spec statements that "inference runs entirely on-device" are true for inference only. Do not widen
  them to "works offline".
- Capability gaps are solved with on-device models (see [ADR-0004](0004-resident-gemma-on-litert-lm.md) and
  [ADR-0001](0001-executorch-shared-runtime.md)), never with a cloud fallback.

## References

`PRIVACY.md`; spec §1 and §5 in [`../SPECIFICATION.md`](../SPECIFICATION.md); #1260, #1696 / PR #1699,
#1922 / PR #1966, #1678, #1698, #1490.
