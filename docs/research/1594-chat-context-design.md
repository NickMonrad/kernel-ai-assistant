# #1594: chat context on the phone — review and design (design note)

**Status, 29 Dec 2026: phase 2 (compaction, #2881 to #2883) is dropped, and so is the thinking cap (#2884). In-chat summaries are not being built; unlimited chat length is not a goal.** Phase 1 (#2875, #2879, #2880) stays. The sections below are the design as it stood on 20 Dec 2026. They are kept as the record of what was considered.

Status: design note; the owner decided the open questions on 20 Dec 2026 ([#1594 comment](https://github.com/NickMonrad/kernel-ai-assistant/issues/1594#issuecomment-7879320643)).
The decision is recorded in [ADR-0025](../adr/0025-chat-context-sliding-window-then-compaction.md). No code changes.
Refs #1594, #2419, #2409, #2410, #2417, #2555, #2407, #2875. PR #2872 (merged) corrected the "recursive summarisation,
never truncated" wording in `.omp/AGENTS.md` and the spec. When phase 2 ships, those lines change again.

Labels used below: **[measured]** comes from device evidence in the repo or an issue. **[counted]** is a token count of
the prompt text from the repo (method in the appendix). **[estimate]** is arithmetic on those numbers. **[inference]**
is a reading of the code that has not been run.

## Summary

- The fixed prompt is about **2,500 native tokens** [measured: first-turn prefill 2,515–2,552 on S23U and S21, #1920,
  #1923]. On a 7,000 window that is 36% of the window and 48% of the 5,250 reset trigger.
- Roughly half of it is the native tool declarations (about 1,300) and 40% is the persona prompt (999 for Half
  Jandal). Of the persona prompt, 81% is the shared IMPORTANT rules, not persona. Several rules repeat the tool
  descriptions, the tool-use rules or checks that now live in code.
- A long chat resets every 4–6 turns. After a reset the model sees the fixed prompt plus about 2–3 recent turns
  [measured: #2409 run6, post-reset native 2,835–3,210]. Each reset adds about 7–9 s on the S23U and 8–15 s on the S21
  to that turn [estimate from measured prefill rates].
- The replay is under-filled. It costs history at chars × 4/7, which is 2.4–2.6 times the real count for English
  prose. A 1,000-unit replay budget holds about 400 real tokens.
- Thinking is off for most of a long chat. It needs 2,048 tokens of headroom beyond the reply reserve, so it runs
  only while native + prompt ≤ 3,928. With a 2,500 fixed prompt that is about 1,400 tokens of chat, and never after a
  reset [measured: #2419 S21 run, thinking off from turn 1].
- Retrieval of this chat's own messages mostly does not work. It searches the top 3 messages across **all** chats,
  then keeps only those from this chat. It does not exclude messages that are still in the live window, and it does
  not look for the turns that the last reset dropped.
- Episodic distillation is a different tool. It runs at chat close, reads user turns only (#1823), and stores
  standalone user facts. It cannot serve as a continuation summary.

**Plan:** both phases are planned for Build 15. The owner moved #1594 to Build 15 and committed phase 2 to it (20
Dec). Phase 1: prompt diet, real-token replay costing, the same-chat retrieval fix (#2875), a recall test, and the
thinking budget (#2884, required for Build 15). Phase 2, committed whether or not phase 1 has landed: a minimal
retrieval-aware compaction from #1594. It runs only in idle text chat below thermal MODERATE, with a plain reset
otherwise, and shows a small "Earlier messages summarised" marker. The manual "Compress and continue" button,
repeated-cycle drift work and prefix-cache research come later.

## Part 1: how chat context works today

### 1.1 The fixed prompt

The fixed prompt is everything installed before the first user message: the system prompt from `buildSystemPrompt`
(`feature/chat/.../ChatViewModel.kt`), the native tool declarations that LiteRT-LM renders from the `@Tool` methods in
`KernelAIToolSet`, and the chat template.

Token cost by part. Counts use the Gemma 3 SentencePiece model from the LiteRT-LM repo test data. The repo has no
Gemma 4 tokenizer. Gemma 3, 3n and 4 share the 262k vocabulary as far as we know, but this is not verified, so treat
the counts as ±10%.

| Part | Chars | Tokens | Source |
|---|---:|---:|---|
| Half Jandal prompt (`HALF_JANDAL_SYSTEM_PROMPT`, default persona) | 4,528 | 999 | [counted] |
| – persona sentences (before the first IMPORTANT) | 823 | 187 | [counted] |
| – the 10 IMPORTANT rules | 3,705 | 813 | [counted] |
| Full Jandal prompt (`DEFAULT_SYSTEM_PROMPT`) | 4,577 | 1,011 | [counted] |
| Boring prompt | 3,850 | 839 | [counted] |
| MINIMAL prompt (tool turns after a reset) | 2,833 | 635 | [counted] |
| Session vocab (Half: one phrase) | ~150 | ~30 | [estimate] |
| `[Current date and time]` block | ~70 | ~20 | [estimate] |
| `[User Profile]` YAML (≤ 700 chars at a 7,000 window) | ≤ 700 | ≤ 170 | [estimate] |
| Native tool declarations, 9 tools, 12 parameters | — | ~1,300 | [inference]: descriptions alone count 953; the rest is schema and template, from the measured prefill minus the text parts |
| **Fixed prompt total** | | **~2,500** | [measured] first prefill 2,515–2,552 |

Per-turn additions (these stay in the KV cache for the rest of the conversation):

| Part | Tokens | Notes |
|---|---:|---|
| `nonToolTurnInstruction()` | 44 | Same text every non-tool turn [counted] |
| Greeting instruction | ~20 | Changes after turn 1 |
| RAG block | 0–~250 | 5% budget (350 app units at 7,000), counted at chars/3 |
| Tool-use rules (`buildToolUsePrompt`, tool turns only) | 991 + skill list | 1,631 measured on S21 with the skill list (`HardwareProfileDetector` KDoc) |
| Compact run_intent envelope (reserved on tool turns) | 878 app units | Reserve, not always sent |

**Duplication in the IMPORTANT rules.** The rules are copied into four prompts (Full, Half, Boring, and shorter forms
in the two MINIMAL prompts). By rule, for Half Jandal:

| # | Rule | Tokens | Also covered by | Keep? |
|---|---|---:|---|---|
| 1 | Date/time → `get_system_info` | 36 | The router answers time queries (ADR-0009); the prompt carries `[Current date and time]`; the `getSystemInfo` description says the same | Drop |
| 2 | `[System:]` completed action → acknowledge, no tools | 46 | Nothing in code | Keep, short |
| 3 | Never report tool results not called | 72 | Hallucinated-confirmation check (`looksLikeToolConfirmation`), raw tool-call shape check (#2609) | Keep one sentence |
| 4 | saveMemory: must call, third person, "remember this" | 135 | `normaliseSaveContent` makes the content third person; `SaveMemoryContentGuard` asks when there is no fact; the hallucination check catches "saved" | Cut to one sentence |
| 5 | Device actions → run_intent, calendar parameters, indirect requests | 248 | Tool-use rules 6, 7 and 9; `runIntent` @ToolParam text; the router and frames (ADR-0023) | Cut to one sentence; the parameter recipe stays in @ToolParam |
| 6 | Deleting a memory | 47 | `searchMemory` description says the same | Drop |
| 7 | Copy literals faithfully | 69 | Stored-value recall answers before the model (#968) | Keep |
| 8 | `[NZ Context]` blocks | 43 | — | Keep (merge with 9) |
| 9 | `[Memory]` blocks | 35 | — | Keep (merge with 8) |
| 10 | Te reo: never invent meanings | 91 | — | Keep, shorter |

[estimate] A shared rule block of about 250–300 tokens keeps every behaviour above. Half Jandal would drop from 999 to
about 450 tokens. The tool-use rules (991) repeat rules 4, 5 and the calendar text a third time and could drop to
about 450. Trimming the duplicated rule text from the `@Tool` descriptions (953) could save another 200–300.
Total: the fixed prompt goes from ~2,500 to ~1,700–1,800, and a tool turn's prompt shrinks by ~500 more.

**How the app estimates the fixed prompt.** `FixedPromptTokenBudget.estimateFixedPromptTokens` takes the largest of:

- system prompt at chars/3 plus a measured tool-declaration cost;
- system prompt at chars/3 plus a fallback cost (`fallbackNativeToolDeclarationTokenEstimate`);
- the floor of 2,400.

Findings:

- The measured cost is calibrated as native prefill minus the app's chars/3 estimate of the text it sent. The chars/3
  overcount on the text is absorbed by the calibration, so the total tracks the native prefill. This part works.
- The fallback costs the **skill list text** from `SkillRegistry.buildNativeDeclarations()`, not the native
  declarations. It is a different string. It is used until the first calibration and can dominate the max.
- The 2,400 floor hides any saving. A prompt diet changes nothing in the budgets until the floor follows the measured
  prefill. On the S21 run in #2419 the floor was the binding term (`fixed=2400` on turn 1).
- chars/3 overcounts English prose by 1.4–1.5 times [counted: Gemma gives 4.1–4.6 chars per token on the prompts and a
  sample user turn]. It undercounts digits by 3 times (one token per digit [counted]). The distillation cost function
  (`tokenUnits`, #2555) already weights digits separately.

### 1.2 Window management

`ContextWindowManager` and the turn body in `ChatViewModel` (around lines 4560–5040) work like this:

- **Windows.** S23U with E-4B and S21 with E-2B both run a 7,000-token window (#2407; MID_RANGE is 7,000). E-2B on a
  flagship runs 8,000. Window sizes pass through `safeTokenCount`.
- **Projection.** Before a turn, the app projects native tokens after this turn: the native count from the last turn
  (`Conversation.getTokenCount()`, #2417) plus the larger of the last turn's growth and this turn's estimate.
- **Proactive reset.** A plain turn resets when the projection passes 75% of the window (5,250) or would not fit with
  the 1,024 reply reserve. A tool turn resets when `promptFitHeadroom` is negative (#2410).
- **Replay.** A reset rebuilds the conversation and gives the selected history to LiteRT-LM as **real user and model
  turns** (`ConversationConfig.initialMessages`), after the system prompt and the tool declarations, as in a chat that
  was never rebuilt (#3419). Up to 0.1.32 the history was text at the end of the system prompt, with the tool
  declarations after it. E-2B had that text but often did not use it: 1 of 7 follow-ups in a carried-on chat kept
  their subject, against 6 of 6 with real turns [measured: #3419, S21]. An exchange is one user turn and one model turn.
  A message with no answer gets `(no answer was given)`, and only the first reply with text is replayed. Each exchange
  is charged 10 tokens for its turn markers. One-shot calls and `resetConversation()` carry no history.
  The budget is `turnReplayBudget`: TRIGGER mode is 5,250 − 1,024 − fixed estimate − current prompt, floored at 512. RARE mode uses the full window. OVERFLOW_RECOVERY halves TRIGGER.
- **History costing.** `selectHistory(..., conservative = true)` costs each turn at chars × 4/7. That is 2.4–2.6 times
  the real count for English prose and 0.57 times for digits. [estimate] At a 7,000 window the TRIGGER budget is about
  1,000–1,600 units, which holds about 400–650 real tokens of prose: two or three turn pairs.
- **Turn cap.** `maxTurnsForContext(7000)` is 45 turns. The token trigger fires long before it.
- **Cadence** [measured: #2409 run6, S21, 17 turns]: resets at turns 5, 10 and 14; native after the next turn
  2,835–3,210; most turns add 250–650 tokens, long ones up to 1,600. So the model sees between about 2 and 6 turns verbatim.
- **Tool turns** that reset install the MINIMAL prompt, and the next turn replays FULL again (`minimalReplay`). A reset
  on a tool turn therefore costs two rebuilds.
- **Overflow recovery** (#2417): on `ContextOverflowException` with no tool call and no output yet, it rebuilds with
  the OVERFLOW_RECOVERY budget and retries once. The pre-send check (#2410) shrinks replay, RAG, anaphora and tool
  rules, in that order, then refuses with a clear message.

**Cost of a reset.** `createConversation` takes about 1.5 s on the S23U and 2.3–4.1 s on the S21 [measured: #1920].
Prefill runs at 370–515 tokens/s on the S23U (E-4B) and 280–560 on the S21 (E-2B; the low end when warm) [measured:
#1923]. A ~3,000-token replay therefore adds about **7–9 s on the S23U and 8–15 s on the S21** to the reset turn
[estimate].

**Thinking room (#2419).** `thinkingHasRoom` requires window − used − prompt − 1,024 ≥ 2,048, with
used = max(fixed estimate, native count). At 7,000, thinking runs only while used + prompt ≤ 3,928. The fixed prompt
uses 2,500 of that. A first tool turn (prompt 1,889) already fails it, and every post-reset turn (native ~3,000)
fails it. LiteRT-LM 0.19.1 exposes `ThinkingConfig(enableThinking, thinkingTokenBudget)` on `sendMessage`, but the
repo does not use it [inference: `javap` on the 0.19.1 AAR; behaviour with Gemma 4 not tested].

### 1.3 Retrieval

`RagRepository.getRelevantContext` builds one block per non-tool turn, with a budget of 5% of the window clamped to
200–600 app units (350 at 7,000), counted at chars/3. Tiers, in budget order:

1. Core memories and NZ (kiwi) entries: up to 6 core, 2 kiwi in Half mode; up to 5 lines; 300 chars per line.
2. Distilled episodic memories: up to 3, cross-chat; 400 chars per line.
3. Message history from this chat: whatever budget is left.

Findings on the message-history tier:

- **It mostly misses.** It calls `vectorStore.search(TABLE, query, topK + excluded)` with topK = 3 over the whole
  `message_embeddings` table, applies the 0.65 cosine cap, and only then filters to this conversation
  (`getByRowIdsForConversation`). With many chats, the top 3 often come from other chats, and the tier returns
  nothing [inference].
- **It duplicates the live window.** The caller passes no `excludeMessageIds`. The nearest messages to a question are
  often the last few turns, which are still in the KV cache. Those come back a second time, inside the budget
  [inference].
- **It does not target dropped turns.** Nothing links retrieval to the reset. The turns the last reset dropped are
  found only if the query happens to match them and the global top 3 happens to include them.
- **It gets the leftovers.** Core and episodic lines are added first. Five 300-char core lines (about 500 app units)
  can use the whole 350-unit budget.
- **It grows the KV cache.** The RAG block is part of the user message, so it stays in the native conversation. A
  250-token block on each turn is a large share of the 240–600 tokens a turn adds, so RAG brings the next reset
  closer.

The current user message is indexed only after the reply, so it never retrieves itself. That part is correct.

### 1.4 Distillation

`EpisodicDistillationUseCase` runs when a chat closes (`onCleared`, skipped at SEVERE heat) and in an idle sweep
(`sweepPending`). It:

- reads **user turns only** (#1823);
- condenses an over-budget transcript in chunks (`fitTranscript`, at most 8 chunks and depth 4; #2555);
- keeps only sentences grounded in the transcript;
- stores each sentence as an `EpisodicMemoryEntity` with an Arctic vector.

It runs through `generateOnce`, which takes the generation mutex on `LlmDispatcher`, swaps in a one-shot conversation
with no tools, and restores the chat afterwards (#2418, #2550).

What this means for #1594: distillation produces cross-chat user facts. It leaves out the assistant's answers,
decisions, open questions and tool outcomes, which are what a continuation summary needs. #1594 asks us to reuse the
existing summary path "where possible". The reusable parts are the chunked condense code, the `tokenUnits` cost
function, the `generateOnce` swap and the Arctic embedding path. The record itself needs a new type.

## Part 2: options

Phone constraints that apply to every option:

- **KV cache and GPU memory.** E-4B at 7,000 uses 5.83 GB of GPU memory with 1.5–1.65 GB free; 8,000 overflowed
  [measured: #2407]. The window cannot grow on E-4B. Any option must work inside 7,000.
- **One conversation at a time.** `generateOnce` swaps the chat conversation out and back. A summary call therefore
  costs a rebuild of the chat afterwards, unless it runs just before a reset.
- **Prefill and decode.** Prefill 370–515 tokens/s (S23U, E-4B) and 280–560 (S21, E-2B). Decode 10–18 tokens/s (S23U)
  and 10–16 (S21; 8–10 when hot) [measured: #1923, #1892].
- **Adreno reshape bug.** Any new token size passed to LiteRT (a window, a summary output cap, a thinking budget)
  goes through `safeTokenCount`. For example a 256-token summary cap becomes 250.
- **Thermal.** Extra GPU work must respect `ThermalGovernor`. Distillation already skips at SEVERE.
- **Hard constraints.** No cloud inference. Inference only on `LlmDispatcher`. No new engine init path; if one is
  needed, it goes behind `initializationMutex`.

### (a) What we have now: sliding replay window plus RAG

- **Benefit.** No new cost. Recovery paths (#2409, #2410, #2417) are tested and shipped.
- **Cost.** The model forgets anything older than 2–6 turns unless RAG finds it, and RAG's same-chat tier mostly
  does not.
- **Risk.** Long chats feel forgetful. Planning chats lose decisions made 10 turns ago.
- **Latency.** Normal turn: no change. Reset turn: +7–9 s (S23U), +8–15 s (S21), every 4–6 turns.
- **Test.** The baseline for every other option (see "Measurement" below).

### (b) Rolling summary of dropped turns, made at reset time by the same model

At each reset, a `generateOnce` call summarises the turns that are about to drop, plus the previous summary, into
about 200 tokens. The replay puts the summary after the fixed prompt and before the recent turns.

- **Benefit.** Continuity: goals, decisions and open questions survive resets.
- **Cost** [estimate]. Input about 2,300 tokens (dropped turns, previous summary, a short instruction; no tool
  declarations in a one-shot), output about 200, thinking off.
  - S23U: create 1.5 s + prefill ~5 s + decode 11–20 s ≈ **18–27 s**.
  - S21: create 2.3–4.1 s + prefill 4–8 s + decode 12–25 s ≈ **19–37 s**.
  - Inline on the reset turn, the user waits that long on top of the reset. That is not acceptable as the default.
- **Risk.** Summarising summaries drifts. E-2B summaries are weaker. Nothing records which turns a summary covers, so
  it cannot be rebuilt or checked. A summary of assistant turns can repeat a wrong answer as fact.
- **Thermal.** About 20–40 s more GPU work per reset cycle. With resets every 4–6 turns of 20–40 s each, that is
  roughly 10–40% more GPU time in a long chat, depending on turn length.

### (c) Retrieval-aware compaction as #1594 describes it

(b) with the missing parts:

- a typed compact-summary record that names its source message IDs or range, its generation, and its schema/prompt
  version;
- regeneration from canonical messages and the previous summary, not summaries of summaries alone;
- the summary embedded through the existing Arctic and sqlite-vec path, and deduplicated against its sources at
  retrieval;
- retrieval that is meant to recover details the summary left out;
- a non-intrusive "earlier messages compressed" marker, a manual "Compress and continue", and "New chat";
- transactional failure handling: any failure keeps the previous usable state and falls back to a plain reset.

Design points that keep it cheap on phones:

- **Run it in idle time, not on the user's turn.** After a reply completes and the projection passes a pre-trigger
  (say 65% of the window), compact while the user reads or listens. The summary call's restore step *is* the reset,
  so the user's next turn starts on a compacted conversation with no reset cost. If the user sends first, cancel the
  compaction and do a plain reset. `generateOnce` already handles cancel by rebuilding (#2417).
- **Compact less often.** With real-token replay costing (phase 1), the replay holds 3–4 times as many turns, so
  compaction runs about every 10–15 turns, not every 4–6.
- **Skip under load.** Run only in text chat (not voice mode) and below thermal MODERATE; otherwise fall back to (a)
  (owner decision, 20 Dec).
- **Scope the record to the chat.** Retrieve compact summaries only for their own conversation, so they do not
  compete with episodic memory.

Benefit, cost, risk and latency:

- **Benefit.** The best continuity of any option, with canonical history kept and the summary checkable against its
  sources.
- **Cost.** Room migration (a new entity, or a type column on an existing one), retrieval changes, the test list in
  #1594. Several PRs over at least one build.
- **Risk.** The highest of the four options. It touches the same reset and recovery code as #2409, #2410, #2417 and
  #2419, which are high-risk.
- **Latency per compaction** [estimate]. S23U ≈ 18–27 s and S21 ≈ 19–37 s of background GPU work, plus one Arctic embed
  (median 756 ms on the S23U, #1559). If it runs in idle time, the user sees about 0 s; a send that cancels it costs
  the same as a reset today.

### (d) Prompt diet

The changes:

1. One shared rule block of about 250–300 tokens for every persona. Drop rules 1 and 6. Cut rules 3, 4 and 5 to one
   sentence each.
2. De-duplicate the tool-use rules (991 → ~450) and the `@Tool` descriptions (953 → ~650). Parameter recipes stay in
   `@ToolParam`.
3. Move the constant `nonToolTurnInstruction` into the system prompt (it is the same every turn: 44 tokens per turn
   saved in the KV cache).
4. Let `FixedPromptTokenBudget` follow the measured prefill: replace the 2,400 floor with the calibrated value and
   fix the fallback to estimate from the real declarations.

Loading tool declarations on demand is **rejected**. The declarations are part of the conversation config. Turning
them on or off means a new conversation and a full prefill (1.5–4 s + 4–9 s). That is worse than paying ~1,300 tokens
once per reset. Trimming their text gets most of the gain with none of the rebuilds.

- **Benefit** [estimate], with the fixed prompt at ~1,750:
  - ~750 more tokens for chat before each reset (+27%);
  - the thinking region grows from ~1,400 to ~2,150 tokens (+50%);
  - first-turn and reset prefill drop by ~750 tokens: −1.5 to −2 s (S23U) and −1.3 to −2.7 s (S21).
- **Cost.** Prompt and description edits, test updates, and the floor change. Small.
- **Risk.** Tool routing or hallucination behaviour can regress when rule text goes. The router (ADR-0009, ADR-0023)
  and the code checks carry most of it now, but this must be shown, not assumed. Thinking on for more turns also
  makes those turns slower.
- **Test.** The router golden gate (`scripts/router_golden_gate.py`), the safe smoke and tool subsets used in #2409
  and #2410, and the LLM tools harness (#1107). These run before and after on the same device, with the same counts.

### Comparison

| | (a) Now | (b) Summary at reset | (c) #1594 compaction | (d) Prompt diet |
|---|---|---|---|---|
| Continuity in long chats | Poor (2–6 turns) | Good, drifts | Best | Somewhat better (more turns per window) |
| Extra GPU work | None | +18–37 s per reset | +18–37 s per compaction, in idle time | Less (−750 prefill) |
| User-visible latency | Reset +7–15 s | Reset +25–50 s if inline | ~0 if idle; else as (a) | −1.3 to −2.7 s per prefill |
| Thinking room | ~1,400 tokens | Same | Same | ~2,150 tokens |
| Implementation risk | None | Medium | High | Low–medium |
| Room migration | No | No | Yes | No |

## Recommendation

Do (d) and the cheap fixes to (a), and build a minimal (c). The plan puts all of it in Build 15; the owner committed
phase 2 to Build 15 on 20 Dec. Do not build
(b) on its own: it has (c)'s cost without the provenance that makes it safe to repeat.

Phase 2 does not depend on phase 1 to be correct. Without real-token replay costing it compacts more often (every
4–6 turns, not every 10–15), which costs more GPU time but loses nothing. The two phases can land in either order.

### Build 15, phase 1: fix the basics (low–medium risk)

1. **Measure the baseline** (#2878). Add a recall mode to the long-chat driver (below) and run it on `main` on the S23U and the
   S21.
2. **Prompt diet** (#2879; option (d), items 1–4), as decided: drop rules 1 and 6, cut rules 3, 4 and 5 to one sentence
   each, one shared rule block for every persona. Measure it on the long-chat driver before merge.
3. **Real-token replay costing** (#2880). Store each message's native token growth when it is sent (the `getTokenCount()`
   delta), and cost replay from that. Fall back to the `tokenUnits` weights from distillation (digits at their own
   rate). The proactive reset stays anchored to the native count, so this makes the replay fuller without making it
   unsafe.
4. **Retrieval fixes** (#2875).
   - Search this conversation's messages directly: overfetch (for example k = 50) and filter, or search inside the
     conversation's vectors only. A chat has hundreds of vectors at most, so a scan is cheap.
   - Exclude messages that are in the live window (replayed, or sent since the reset).
   - Prefer the turns that the last reset dropped.
   - Give this-chat history a guaranteed share of the budget, so core lines cannot take all of it.
5. **Thinking budget** (#2884, required for Build 15, owner decision). Near the window limit, cap thinking with
   `ThinkingConfig.thinkingTokenBudget` instead of turning it off below 2,048 headroom. Verify on device first that
   Gemma 4 on LiteRT-LM 0.19.1 honours the budget.

Exit check for phase 1: on the recall run, recall of facts from 8–15 turns back improves, resets per 30 turns drop, no
overflow or blank turns, and the tool and router gates show no regression.

### Build 15, phase 2: minimal compaction (high risk; committed to Build 15)

Issues: #2881 (record and dedupe), #2882 (compaction), #2883 (marker).

1. A compact-summary record in Room, with conversation ID, first and last source message IDs, generation number,
   schema version, text and created time. It is embedded through the Arctic path in its own typed table and
   retrieved for its own chat only. It is prompt state: never an episodic memory, never a user fact, never shown on
   the Memory screens.
2. The summary may cover everything in the source range: the user's messages, Jandal's answers and tool outcomes
   (owner decision, 20 Dec).
3. Idle-time compaction at a pre-trigger, through `generateOnce` (mutex, `LlmDispatcher`, cancel and rebuild as in
   #2417). It runs only when the chat is idle, in text chat (not voice mode), and below thermal MODERATE. Otherwise
   the turn takes today's plain reset. The summary is regenerated from the previous summary plus the canonical
   messages it now covers. The output cap goes through `safeTokenCount`.
4. The replay installs fixed prompt, then summary, then recent turns. Any failure or cancel falls back to today's
   reset. Nothing is deleted.
5. Retrieval drops a message hit whose ID the injected summary already covers, and a summary hit that duplicates the
   injected summary.
6. A small, non-interactive "Earlier messages summarised" marker in the transcript at the point the summary covers.
   The transcript still shows every canonical message.
7. The same PR (#2882) updates `.omp/AGENTS.md:30` and `docs/SPECIFICATION.md:22`. Compaction is a new
   history-trimming path, and `.omp/AGENTS.md` forbids trimming paths it does not list.
8. Device checks per #1594: S23U first, then S21.

### Later (Build 16 or after)

- The manual "Compress and continue" button (owner decision: later).
- Drift study over three or more compaction cycles.
- `Conversation.clone()` (present in 0.19.1) as a prefix cache: prefill the fixed prompt once and clone it on reset.
  This could save ~4–6 s per reset, but it may copy the KV buffers, and E-4B has only 1.5 GB free. Research first.
- Revisit (b) or (c) for E-2B quality on low-RAM phones (#2426).

## Measurement

Use the long-chat driver from #2417 and #2419 (`scripts/device/long_chat_thinking_driver.py`). It types turns into one
chat, checks focus before each tap, and records `turn_context`, `proactive_reset`, `history_replay_selection`,
`thinking_off_for_pass` and overflow lines. Add a recall mode:

- Plant 6 synthetic facts at turns 2, 5, 9, 14, 20 and 27 (made-up names, numbers and decisions; no personal data).
- Use realistic prose filler turns in real phrasing, not only digits. Keep one digit-heavy variant for
  the estimator.
- Ask one probe question per fact at turns 30–40. Score exact recall by script.
- Log per turn: native tokens, app estimate, reset (yes/no), replay kept and dropped, RAG tiers used, thinking on or
  off, TTFT, prefill tokens and rate, decode rate, thermal status, battery temperature.
- For phase 2, add `context_compaction start|done|cancel|fail` with input tokens, output tokens, ms and source range.

Compare builds on the same device, screen on, following the heat rules (pause at 44 °C; 42 °C for speed runs). S23U
first, then S21. Report the model and backend.

Unit tests: budget arithmetic, replay costing, retrieval scoping and exclusion, dedupe, provenance, cancel and failure
fallbacks. Mock `InferenceEngine`. No network.

## Owner decisions (20 Dec 2026)

Recorded on [#1594](https://github.com/NickMonrad/kernel-ai-assistant/issues/1594#issuecomment-7879320643) and in
[ADR-0025](../adr/0025-chat-context-sliding-window-then-compaction.md).

1. **Prompt diet: all of it.** Drop the date/time rule (1) and the delete-a-memory rule (6). Cut the "never claim a
   save or action without the tool" rules (3, 4, 5) to one sentence each. Use one shared rule block for every persona.
   Measure it on the long-chat driver before merge.
2. **Phase 2 compaction is committed to Build 15**, whether or not phase 1 has landed.
3. **Compaction runs only** when the chat is idle, in text chat (not voice mode), and below thermal MODERATE.
   Otherwise the turn takes a plain reset.
4. **The summary may contain everything:** the user's messages, Jandal's answers and tool outcomes. It is prompt state
   for this chat only, never stored as a user fact.
5. **A small "Earlier messages summarised" marker** ships with phase 2. The manual "Compress and continue" button comes
   later.
6. **Thinking budget is required for Build 15** (#2884): near the limit, cap thinking with
   `ThinkingConfig.thinkingTokenBudget` instead of turning it off.
7. **ADR-0025** records the phased plan. PR #2872 (the context wording fix) merged as `07faa8c9e`.

## Appendix: method

- Code read on `origin/main` at `35d59704c` (20 Dec 2026).
- Token counts: a dependency-free SentencePiece BPE counter run over the Kotlin string constants, using the Gemma 3
  tokenizer model from the LiteRT-LM repository's test data (262,144 pieces, byte fallback, no dummy prefix). The
  counter and its inputs are not committed. Tool-declaration tokens are inferred, not counted, because LiteRT-LM
  renders the schema natively.
- Device figures come from evidence already in the repo: `docs/evidence/1920/`, `docs/evidence/1923/`,
  `docs/evidence/2409/run6-reset-on-17-turns.log`, the #2407 PR body and the #2419 comments. No new device runs were
  made for this note.
