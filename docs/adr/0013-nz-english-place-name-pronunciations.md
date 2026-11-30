---
status: accepted
date: 2026-11-14
decided-by: owner (PR #1882, closing #1852); reasons recorded 29 Nov 2026
---

# Speech uses common NZ English pronunciations, chosen by ear, not attempted te reo Māori

The pronunciation lexicon respells NZ place names, and other te reo words in everyday NZ English, the way most
NZ English speakers say them. The owner picks each respelling by listening to candidate clips on the target voice
(for example, "Pih-toe-nee" was the best of 7 variants, #1852). The owner gave two reasons (29 Nov 2026):

- **Phonemes:** te reo Māori uses sounds the English TTS voices cannot produce well. Attempted Māori
  pronunciations came out worse than a natural NZ English form.
- **Everyday speech:** the target is what NZ English speakers actually say.

Entries without a widely documented form are marked `verify: true` rather than invented (#1852).

## Considered options

- **Te reo phonemic rendering** (part of #784, including testing whether Kokoro's wider phoneme set handles te
  reo): superseded by this decision. #784 stays open for its other goals: the vocabulary audit, the regression
  corpus and the per-voice substitution table. Those follow this policy (re-scoped 29 Nov 2026).

## Consequences

- Picks are per voice. A form chosen for Cori may need its own round for Kokoro or other voices (rounds 5–6 are in
  PR #2227).
- Some names are still unsolved after six rounds: Jandal, Rotorua, Taumarunui, Tokoroa and whānau (#2226).
- The lexicon is shared by the Piper and Kokoro front ends ([`../pronunciation-lexicon.md`](../pronunciation-lexicon.md)).

## References

#1852, PR #1882, #1993, PR #2227, #2226, #784.
