---
status: proposed
date: 2026-12-13
decided-by: owner direction, 13 Dec 2026 (#2623: stop one-phrase routing guards, release may slip); the design waits on owner review
---

# The quick-command router runs lead, frame and clause steps before it matches an intent

The QuickIntentRouter (ADR-0009) looks for a command anywhere in the input. It has about 6,900 lines, 388 intent
patterns and 570 regexes. Recent fixes each add a guard for one phrasing: #2566, #2582, #2607 and #2610. Each guard
leaves near misses. On 13 Dec the owner decided to stop fixing routing one phrasing at a time and accepted a release
slip for this work (#2623).

This ADR proposes that `QuickIntentRouter.route()` handles every input in four fixed steps:

1. **Lead.** Strip the greeting, the app name and polite words, once.
2. **Frame.** Decide whether the user gives a command now or talks about one.
3. **Clause.** Split joined requests.
4. **Intent.** Match the existing patterns on one clause.

The frame decides the kind of result. A command inside a frame never runs directly. One golden phrase table measures
the router, on the JVM and on a phone.

## Context: what the router does today

All line numbers refer to `core/skills/.../QuickIntentRouter.kt` on main at 90733a6dd.

`route()` (5821) calls `routeUnguarded()` (5897). The steps run in this order:

| Order | Step | Where | Effect |
|---|---|---|---|
| 1 | `stripWakeLead` + `INTENT_PREFIX_RE` | 179, 173, `WAKE_LEAD_RE` 6289 | Strips "Jandal" / "hey Jandal", then **one** of "please", "can you", "could you", "I want to". It does not strip "kia ora" or "morena". |
| 2 | Long-input tail | `LONG_INPUT_CHARS` 343 | A paste over 200 characters that ends in "summarise this" goes to the model. |
| 3 | Past-tense cancel | `PAST_CANCEL_RE` 435 | "I deleted the timer" goes to the model. |
| 4 | Negation head (#2566) | `NEGATED_COMMAND_HEAD_RE` 449 | Runs on the wake-stripped text before `INTENT_PREFIX_RE`. "don't set an alarm" goes to the model. |
| 5 | Forget memory (#2581) | `FORGET_MEMORY_RE` 5836 | Calls `routeUnguarded` again on the remainder to veto commands. |
| 6 | Anaphora guards | `ANAPHORIC_*`, `INVALID_LIST_CREATE_PREFIX_RE` | "add it to my list" goes to the model. |
| 7 | `regexNormalized` | 5931 | Curly apostrophes become straight. The STT pause comma is removed. |
| 8 | Alias and STT fixes, arithmetic, `listTailFixed` | 5968 | Applies to the regex path only. |
| 9 | `forgetToReminderRewrite` (#2567) | 262 | "don't forget to remind me to X" becomes "remind me to X". On #2613, `forgetToAddRewrite` sits here too. |
| 10 | Guards computed on the whole sentence | 5990–6005 | `NEGATED_LIST_MENTION_RE`, `REMOVAL_LEAD_RE`, `REMIND_CANCEL_TASK_RE` (#2582, 254). Each one filters the pattern list. |
| 11 | Stage 1: regex | `tryMatchPatterns` 5580 | Two passes: specific patterns, then fallback patterns. `pattern.regex.find(text)` matches **anywhere** in the sentence. Missing slots return `NeedsSlot` (5629). |
| 12 | Stage 2: MiniLM classifier | 6034 | Classifies `trimmed` (the whole sentence after step 1). Repeats the negation, removal and DND guards. Above 0.85 it returns `ClassifierMatch`. Otherwise it returns `FallThrough(bestGuess)`. |
| 13 | Stage 3 | 6099 | `FallThrough`. |

Outside the router:

- **Callers.** There are three: `ChatViewModel.sendMessage` (3386), `ActionsViewModel` (1853) and the widget
  `VoiceCommandHandler` (33). The new steps must live inside `route()`, or the Actions screen and the widget miss them.
  This applies to steps that block or replace a router match: leads, frames, clause splits and guards.
- **Chat-level answers stay in chat.** Some answers run only after a fall-through, such as stored-value recall
  (`StoredValueRecall`, #968 / PR #2611). These stay in `ChatViewModel`. On a `FallThrough`, Actions and the widget
  hand the text to chat:
  - Actions emits `NavigateToChat`, which auto-submits `initialQuery` to `sendMessage`.
  - The widget opens chat with the transcript.

  So these turns reach chat-level answers anyway.
- **Pending slot.** `ChatViewModel` routes first. Then `SlotFillerManager.consumesReplyOrDropsQuestion` (3511) decides
  whether the text answers an open slot question.
- **Recovery orchestrator.** A `FallThrough` with a `bestGuess` goes to `IntentRecoveryOrchestrator.recover`
  (ChatViewModel 3712). It **executes low-risk intents without confirmation**. So falling through does not
  guarantee that nothing runs.
- **The model.** Gemma can still call `run_intent`, so the model can also set or cancel things.
- **A second lead stripper.** `feature/chat` has its own: `stripPronounceLeads` with `PRONOUNCE_GREETING_LEAD`
  (ChatTextUtils 1044). It handles "kia ora" for the pronunciation route. PR #2611 (`StoredValueRecall`, not merged)
  calls it too, after `matchedIntent == null`.

### What the guards miss

These results are from main on the JVM (13 Dec), with the regex-only router:

- **Commands run from inside frames:**
  - "set a reminder for 5pm to cancel the alarm" → `cancel_alarm`
  - "remember that I set an alarm for 7" → `set_alarm`
  - "remember to stop the timer" → `cancel_timer`
  - "add a reminder to turn off the alarm" → `cancel_alarm`
  - "note that I need to cancel the alarm" → `cancel_alarm`
  - "text mum that I'll cancel the alarm" → `cancel_alarm`
  - "tell Sarah to set an alarm for 6" → `set_alarm`
  - "should I set an alarm for 6" → `set_alarm`
  - "did I set an alarm for 7" → `set_alarm`
  - "save a note to cancel the alarm" → `cancel_alarm`
  - "put cancel the alarm on my to-do list" → `cancel_alarm`
- **A lead defeats an anchored guard.** "kia ora Jandal, remind me to cancel the alarm" → `cancel_alarm`, but
  "Jandal, remind me to cancel the alarm" → `add_reminder`. `REMIND_CANCEL_TASK_RE` is anchored with `^`, and the
  greeting is never stripped.
- **Joined requests run the first command and drop the rest silently:**
  - "set a timer for 5 minutes and stop the music" → timer only
  - "turn on the torch, then set a timer for 2 minutes" → torch only
  - "set a timer for 10 minutes then remind me to stop the alarm" → `cancel_alarm`, and no timer is set

## Decision (proposed)

### Step 1: Lead

One `RouterLeads` object in `core/skills` strips leads in a loop until nothing changes. Leads are:

- **Wake word:** Jandal, hey Jandal.
- **Greetings:** kia ora, mōrena or morena, tēnā koe, hi, hello, gidday. Strip them with or without a comma or
  macron.
- **Fillers:** um, ok, so, right.
- **Politeness:** please, can / could / would you, I want / need / would like to.

The rules:

- A greeting on its own is not stripped to nothing: it falls through to the model.
- The lead step records `politeQuestion = true` for "can/could you". The negation frame needs this flag:
  "could you not set an alarm" is a softened request, as it is today.
- It replaces `WAKE_LEAD_RE`, `INTENT_PREFIX_RE`, `PRONOUNCE_GREETING_LEAD`, the "kia ora" lead inside
  `FORGET_MEMORY_RE`, `WAKE_NAME_LEAD` in `DICTATED_LEAD`, and the filler leads in `REMOVAL_LEAD` and
  `PODCAST_CMD_HEAD`.
- `feature/chat` calls the same object for the pronunciation route and `StoredValueRecall`.
- Apostrophe and STT-comma normalisation (today's `regexNormalized`) moves here, so every later step sees one text.
- The classifier gets the lead-stripped text, as it does today.

### Step 2: Frame

The frame step checks the lead-stripped text against a fixed list of frames, in this order. The first frame that
matches owns the result. These are the rules:

| # | Frame | Shapes (examples) | Result | Replaces |
|---|---|---|---|---|
| 1 | Paste | over 200 characters | Only a whole-input reminder, SMS, email, note, memory or list payload. Otherwise the model. | #2455 guards (kept as they are) |
| 2 | Negation | "don't / never / can't / I didn't / it isn't" + verb. "Don't forget" and "don't let me forget" are not negations: they go to frames 5–7. | The model, unclassified | `NEGATED_COMMAND_HEAD_RE` (#2566), the negation half of `TIMER_CANCEL_VETO_LEAD_RE` (#2205), `DND_NEGATION_OR_SCHEDULE_RE` (#2292), `NEGATED_LIST_MENTION_RE` (#2155) |
| 3 | Statement / past | "I set an alarm for 7", "I already stopped the timer", "my alarm is set for 7" | A statement with "remember/note" → frame 6. Otherwise the model, unclassified. | `PAST_CANCEL_RE` (#2217) |
| 4 | Question | "should I…", "did I…", "how do I…", "what happens if I…" | A question may answer with a **read-only** intent (weather, time, battery, list items, timer remaining). It never gets a mutating intent (set, cancel, add, remove, send, call, toggle). Otherwise the model, unclassified. | The question half of `TIMER_CANCEL_VETO_LEAD_RE` (#2205), `TRACK_QUESTION_OR_LIST_RE` (#2475) |
| 5 | Remind | "remind me (at T) to X", "set / add / make a reminder (for / at T) to X", "reminder to X", "remember to / don't forget to remind me to X", "don't let me forget to X" | `add_reminder{item = X verbatim, time / day from the frame}`. With no time it is `NeedsSlot(time)`, as today. X is never routed. | `REMIND_CANCEL_TASK_RE` + `REMIND_CANCEL_BLOCKED_INTENTS` (#2582), `FORGET_TO_REMIND_RE`, `LET_ME_FORGET_RE`, `CANCEL_ALARM_OR_TIMER_TASK_RE` (#2567); #2615; `REMEMBER_CANCEL_TASK_RE` (#2614, if merged) |
| 6 | Remember-that / note-that | "remember (that) S", "don't forget that S", "note that S", "keep in mind S" | `save_memory{content = S}`. S is never routed. | Part of the save_memory patterns; #2622 (first phrase) |
| 7a | Don't-forget-to (owner rule, 13 Dec) | "don't forget to X" | An action, not a memory. X never runs as a command. **With a time or day in X** ("…to call mum at 5") → `add_reminder{item = X without the time, time / day}`, a reminder that notifies. **Grocery-shaped X, no list named** ("…to add milk", "…to buy milk", "…to pick up eggs") → `add_to_list{item, list_name = "shopping list"}`. **A list named** ("…to add milk to the party list") → that list. **Anything else, no time** ("…to call mum") → `add_to_list{item = X, list_name = "to-do list"}`. "…to remind me to X" → frame 5. | `forgetToAddRewrite` and its exclusion lists (#2613), the "don't forget to" half of the save_memory patterns, #2619 |
| 7b | Remember-to | "remember to X" | **Open decision** (below). It is likely the same as 7a by analogy. Until the owner rules: "remember to remind me to X" → frame 5, and anything else → `save_memory{content = "to X"}` (today's behaviour). X never runs. | `REMEMBER_CANCEL_TASK_RE` (#2614) |
| 8 | Forget | "forget that Q", "forget what I said about Q" | `forget_memory`, with today's vetoes (#2581) | `FORGET_*` vetoes. The recursive `routeUnguarded` call goes. |
| 9 | Message | "text / message / tell / ask / email <contact> (that / to / saying) BODY" | `send_sms` / `send_email{contact, body = BODY}` (user-mediated, `ACTION_SENDTO`). If no contact parses, the model. BODY is never routed. | New; "text mum that I'll cancel the alarm" |
| 10 | Content | "write down X", "save / make a note (to / that) X", "note to self X", "add / put X to / on my <list>" | `create_note` / `add_to_list` with X verbatim. X's command never runs. | New |
| 11 | Conditional | "if / when / once / after C, X" | The model, unclassified (**open decision**) | New |
| 12 | None (direct) | everything else | Step 3, then step 4 | — |

General rules:

- **No best guess.** A frame that sends the turn to the model returns `FallThrough(bestGuess = null)`. The
  recovery orchestrator executes low-risk best guesses without confirmation, so a best guess would let it run the
  framed command again. #2582 already works this way ("unclassified").
- **The classifier never sees a framed input.** The frame decides before Stage 2.
- **Detection.** A frame is found by its head, a closed list of words at the start of the lead-stripped text or of a
  clause. Use token checks where possible, as `StoredValueRecall` does, and short anchored regexes otherwise.
- **Grocery-shaped (frame 7a).** The verb is "add", "buy", "pick up" or "grab", followed by item words and no second
  verb. Example: "buy milk" and "add 2 litres of milk" are grocery-shaped. "Buy a present for Sarah" also goes to the
  shopping list. "Get" is left out because "get the car serviced" is a to-do. Rows pin the boundary cases. The time
  test reuses the reminder time extractor: a clock time, a day, or "tonight", "tomorrow" and so on. A day with no
  time asks for the time, as `add_reminder` does today.
- **Frames don't nest.** A remind frame's payload is taken verbatim. A frame inside it ("remind me to remember to
  …") is not parsed again.

### Step 3: Clause split

Only direct (frame 12) text is split. Split at:

- a sentence stop (". ", "; ");
- ", and", " and then", " then" or ", also", but **only when a command head follows**.

A command head is the closed list of verbs that start a router pattern: set, start, cancel, stop, turn, switch, remind,
add, put, remove, text, call, play, open, show, what's and others, generated from the pattern table.

- A connector followed by a noun never splits. These stay one clause: "milk and eggs", "fish and chips", "salt and
  vinegar chips", "add apples, bananas and pears".
- Each clause gets its own frame check. "remember to buy milk, and stop the timer" gives a memory and a direct
  command.
- **Unsafe combinations fall through** (unclassified):
  - more than three clauses;
  - a clause that is still a fragment after the split;
  - two clauses that both change device state, until the owner rules on joined requests (open decision 1).
- Today's router drops the second request silently, so even falling through is better.

### Step 4: Intent and slots

The existing patterns, guards and the classifier run on the head clause. `NeedsSlot` is unchanged. Once the table
shows it is safe, command patterns tighten from `find()` anywhere to a match that starts the clause (the #2455
`wholeInputOnly` check, per clause). That tightening is a later PR, measured row by row.

### The golden table

One table of phrases, with the route and slots each should give, measures routing. The format, runners and CI gate
are in [`../testing/router-golden-table.md`](../testing/router-golden-table.md). Every new routing bug becomes a
row, not a guard.

## Migration (strangler; one reviewed PR per step)

Every PR reports the table's pass rate before and after. A row that passes may never start failing. A guard is
deleted only when the table passes with that guard removed.

| PR | Adds | Fixes rows from | Guards it should make redundant |
|---|---|---|---|
| 0 | Golden table, JVM runner, device runner, baseline. No router change. | — | — |
| 1 | Lead step (`RouterLeads`), shared with feature/chat | #2620; "kia ora Jandal, remind me to cancel the alarm" | `WAKE_LEAD_RE` + `INTENT_PREFIX_RE` (merged), `PRONOUNCE_GREETING_LEAD`, the per-pattern optional "please / can you / kia ora" leads (removed gradually) |
| 2 | Frames 2–4: negation, statement, question | "should I set an alarm", "did I set an alarm" | `NEGATED_COMMAND_HEAD_RE` (moved, not lost), `PAST_CANCEL_RE`, the veto halves of `TIMER_CANCEL_VETO_LEAD_RE`, `DND_NEGATION_OR_SCHEDULE_RE`, `TRACK_QUESTION_OR_LIST_RE`, and the repeated classifier-stage copies (6040–6075) |
| 3 | Frame 5: remind | #2615, #2582 rows, #2622 (second half, with step 3) | `REMIND_CANCEL_TASK_RE`, `REMIND_CANCEL_BLOCKED_INTENTS`, `FORGET_TO_REMIND_RE`, `LET_ME_FORGET_RE`, `CANCEL_ALARM_OR_TIMER_TASK_RE`, `REMEMBER_CANCEL_TASK_RE` |
| 4 | Frames 6–8: remember, don't forget, forget | #2622 (first half), #2610, #2619 (with bulk add), the owner's "don't forget to" rows | `forgetToAddRewrite` + `ADD_ITEM_NOT_LIST_RE` + `NEGATION_IN_ITEM_RE` (#2613), `FORGET_AND_COMMAND_RE`, `FORGET_COMMAND_START_RE`, the recursive veto |
| 5 | Frames 9–10: message, content | "text mum that …", "save a note to …" | — |
| 6 | Step 3: clause split (after the owner decision) | joined requests | The "and set …" half of `TIMER_NAME_UNSAFE_RE`, the set/create lookahead in `ALARM_CANCEL_CLAUSE_RE`, the lookahead in `STT_COMMAND_PAUSE_COMMA_RE` |
| 7+ | Step 4 tightening and new phrasings as ordinary pattern fixes | #2617 (cross / strike off), "switch off the timer", "add party pies" → calendar (#2619) | Per row |

A debug-only switch (Settings.Global, like the #2419 thinking wall-clock override) bypasses steps 1–3 for one build after each PR,
so a device regression can be compared with the old path.

## Considered options

- **Keep adding guards.** Rejected by the owner: each guard lists words and leaves near misses. The four guards of the
  past month are all frames written as one-off regexes.
- **Send every non-trivial input to Gemma.** Rejected. It costs about 2 s of GPU time a turn (ADR-0009), and Gemma
  restates values and calls tools unreliably (#968, #1094).
- **Replace the regexes with the MiniLM classifier.** Rejected. It extracts no slots, it sees the whole sentence, and
  its thresholds were tuned for single commands (ADR-0009, §4.1).
- **Rewrite the router at once.** Rejected. It is the busiest code in the app. The strangler keeps the 388 patterns
  and changes one step at a time behind the table.

## Consequences and risks

- **More turns fall through.** Negation, question, conditional and joined-request frames hand the turn to the model.
  That is slower, about 2 s of GPU time against milliseconds.
  - The table records each row's expected route, so falling through is counted, not hidden.
  - Frames that know the answer (reminder, memory, list add, note, message) answer directly.
  - The question frame blocks only mutating intents.
- **Falling through is not "nothing runs".** The model can call `run_intent`. Frame fallthroughs carry no best guess,
  so the orchestrator cannot revive the framed command.
- **Classifier.**
  - It sees clauses, not whole sentences. That is closer to the single-command phrases its vectors were built from
    (`docs/minilm-intent-phrase-vectors.md`).
  - Thresholds stay as they are.
  - About 69 router-test phrases give different results with a fake classifier or a fixed clock. Table rows record
    their router configuration.
- **ICU (#1968).**
  - Frame and lead checks use token tests where possible.
  - Every regex is run by the golden table's device runner, so the whole table runs under Android's ICU engine.
  - Te reo leads with macrons ("mōrena") and Unicode `\w` / `\b` meanings are covered by rows.
- **Te reo and NZ phrasing.**
  - Strip only listed greetings, never content words (a "kai" list).
  - Add rows for STT variants of the greetings.
- **Latency.**
  - Measured on the JVM: today's router routes 281 phrases in 94–208 ms, about 0.3–0.7 ms a phrase including warm-up.
  - The new steps add a few anchored checks per input.
  - PR 0 times the device runner to get a phone number. ADR-0009 notes that its "<5 ms" figure is an estimate.
- **Table quality.** Rows seeded from today's results encode today's mistakes. Each seeded row needs a reviewed
  status. Harness expectations sometimes disagree with the router: "note to self call the dentist Monday" expects
  `save_memory`, but the router gives `create_note`. These disagreements are listed and ruled on, not silently
  accepted.

## Open owner decisions

1. **Joined requests.** "Remember to buy milk, and stop the timer". Options: do both, ask, or hand to the model.
2. **"Remember to X".** "remember to call mum at 5": a reminder or a memory? "Don't forget to X" is **answered**
   (owner, 13 Dec; frame 7a): it is an action. With a time it is a reminder. With no time it is a to-do list item,
   and grocery-shaped items go to the shopping list. "Don't forget that S" stays a memory. "Remember to X" is still
   open. It is likely the same by analogy.
3. **"Remember to set an alarm for 7".** A memory, or an alarm? Today it asks for the alarm time.
4. **Conditional commands.** "If it rains tomorrow, set an alarm for 6": the model, or ask?
5. **Message frame with a command body.** "tell Sarah to set an alarm for 6": draft a text to Sarah, or the model?
6. **Questions that could be requests.** "should I set an alarm for 6": answer only, or offer to set it?

## References

- #2623 (this design); ADR-0009 (deterministic routing before the LLM); ADR-0010 (user-mediated SMS and email).
- Guards it folds in: #2155, #2205, #2217, #2292, #2455, #2475, #2566, #2567, #2581, #2582, #2607 / PR #2614, #2610 /
  PR #2613.
- Paused issues folded into the table: #2615, #2617, #2619, #2620, #2622.
- [`../testing/router-golden-table.md`](../testing/router-golden-table.md) (table format, runners, CI gate, baseline).
