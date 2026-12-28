---
status: accepted
date: 2026-12-20
decided-by: owner, on #1594 (comment 7879320643), from the design in PR #2874
---

# Chat context: a lean sliding window now, then idle-time compaction with provenance

**Status update, 29 Dec 2026:** phase 2 is dropped. Compaction (#2881 to #2883) is not being built, and the thinking budget (#2884) stays off. In-chat summaries were considered and dropped (#1594). Phase 1 (the lean window, #2875, #2879, #2880) stands.

A long chat on a 7,000-token window resets every 4–6 turns and then keeps only 2–3 turns, because the fixed prompt
takes about 2,500 tokens and the replay over-counts prose. Build 15 fixes this in two phases. Phase 1 shrinks the
fixed prompt, costs replay in real tokens and fixes same-chat retrieval. Phase 2 adds a continuation summary made by
the resident model in idle time. The summary records the messages it covers and never replaces them.

## Decision

- **Phase 1:**
  - Prompt diet: drop the date/time and delete-a-memory rules, cut the never-claim-without-the-tool rules to one
    sentence each, and use one shared rule block for every persona. Measure it on the long-chat driver (#2878)
    before merge.
  - Replay costed in real tokens.
  - Same-chat retrieval scoped to the chat, skipping messages in the live window (#2875).
- **Phase 2, committed to Build 15, whether or not phase 1 has landed:**
  - Compaction runs only when the chat is idle, in text chat (not voice mode), and below thermal MODERATE. Otherwise
    the turn takes a plain reset.
  - The summary may cover the user's messages, Jandal's answers and tool outcomes. It is prompt state for that chat
    only: never an episodic memory or user fact.
  - Each summary records its source message range, generation and schema version. It is regenerated from canonical
    messages plus the previous summary, so it is never a summary of summaries without sources.
  - Canonical messages are never deleted. A small "Earlier messages summarised" marker shows where the summary applies.
- **Thinking budget, required for Build 15 (#2884):** near the window limit, cap thinking with
  `ThinkingConfig.thinkingTokenBudget` (LiteRT-LM 0.19.1) instead of turning it off.
- **Later:** the manual "Compress and continue" button.

## Considered options

- **Sliding window plus RAG only (today):** no new cost, but the model forgets everything older than a few turns, and
  same-chat RAG mostly returns nothing.
- **Summary at reset time with no provenance:** same GPU cost as compaction (about 18–37 s per run on the S23U and
  S21), plus 18–37 s of waiting on the turn if it runs inline. It cannot be checked or rebuilt, and it drifts when it
  summarises its own output.
- **Tool declarations loaded on demand:** rejected. The declarations are part of the conversation config, so each
  switch is a full rebuild and prefill (about 5–13 s), which costs more than it saves.
- **A larger window:** rejected for E-4B. 8,000 overflowed GPU memory on the S23U (#2407).

## Consequences

- `.omp/AGENTS.md` and `docs/SPECIFICATION.md` describe the sliding window (#2872). Compaction adds a history-trimming
  path, and `.omp/AGENTS.md` forbids trimming paths it does not list. So the phase 2 PR (#2882) must update
  `.omp/AGENTS.md:30` and `docs/SPECIFICATION.md:22` in the same change.
- Compaction adds 18–37 s of background GPU work per run. The idle, text-only and thermal gates limit when it runs.
- A Room migration adds the compact-summary record.
- Any new token size passed to LiteRT (the summary output cap) goes through `safeTokenCount`. The summary call uses
  `generateOnce` on `LlmDispatcher`, with no new engine init path.

## References

#1594, #2875, #2878, #2879, #2880, #2881, #2882, #2883, #2884, #2409, #2410, #2417, #2419, #2555, #2407, #1823, PR #2872, PR #2874.
Design and measurements: [`../research/1594-chat-context-design.md`](../research/1594-chat-context-design.md).
