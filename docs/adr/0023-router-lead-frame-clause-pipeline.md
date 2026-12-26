---
status: accepted
date: 2026-12-13
decided-by: owner direction, 13 Dec 2026 (#2623: stop one-phrase routing guards, release may slip); owner rulings D1–D8, 13 Dec 2026 (see "Owner decisions"); accepted per #2631 (PR #2627)
---

# The quick-command router runs lead, clause and frame steps before it matches an intent

The QuickIntentRouter (ADR-0009) looks for a command anywhere in the input. It has about 6,900 lines, 388 intent
patterns and 570 regexes. Recent fixes each add a guard for one phrasing: #2566, #2582, #2607 and #2610. Each guard
leaves near misses. On 13 Dec the owner decided to stop fixing routing one phrasing at a time and accepted a release
slip for this work (#2623).

This ADR proposes that `QuickIntentRouter` handles every input in fixed steps:

1. **Lead.** Strip the greeting, the app name, fillers and polite words.
2. **Whole-input checks and clause split.** Check the paste and conditional heads on the whole input, then split
   joined requests. Frames that own the rest of the input stop the split.
3. **Frame.** Strip each clause's own lead, then decide whether the user gives a command now or talks about one.
   Every clause is framed before any clause runs.
4. **Intent.** Match the existing patterns on each direct clause.

The frame decides the kind of result. A command inside a frame never runs directly. When a frame hands the turn to
the model, the verdict travels with it, so the model's turn cannot run the command either. One golden phrase table
measures the router, on the JVM and on a phone.

## Context: what the router does today

Line numbers refer to main at 97f499c24, unless marked otherwise.

`route()` (`QuickIntentRouter.kt` 5831) calls `routeUnguarded()` (5907). The steps run in this order:

| Order | Step | Where | Effect |
|---|---|---|---|
| 1 | `stripWakeLead` + `INTENT_PREFIX_RE` | `WAKE_LEAD_RE` 6300 | Strips "Jandal" or "hey Jandal", then **one** of "please", "can you", "could you", "I want to" or "I need to". It does not strip "kia ora" or "morena". |
| 2 | Long-input tail | `LONG_INPUT_CHARS` | A paste over 200 characters that ends in "summarise this" goes to the model. |
| 3 | Past-tense cancel | `PAST_CANCEL_RE` | "I deleted the timer" goes to the model. |
| 4 | Negation head (#2566) | `NEGATED_COMMAND_HEAD_RE` | Runs on the wake-stripped text. "don't set an alarm" goes to the model. |
| 5 | Forget memory (#2581) | `FORGET_MEMORY_RE` | Calls `routeUnguarded` again on the remainder, to veto commands. |
| 6 | Anaphora guards | `ANAPHORIC_*`, `INVALID_LIST_CREATE_PREFIX_RE` | "add it to my list" goes to the model. |
| 7 | `regexNormalized` | — | Curly apostrophes become straight. The STT pause comma is removed. |
| 8 | Alias and STT fixes, arithmetic, `listTailFixed` | — | These apply to the regex path only. |
| 9 | `forgetToReminderRewrite` (#2567) | — | "don't forget to remind me to X" becomes "remind me to X". On #2613, `forgetToAddRewrite` sits here too. |
| 10 | Guards computed on the whole sentence | — | `NEGATED_LIST_MENTION_RE`, `REMOVAL_LEAD_RE`, `REMIND_CANCEL_TASK_RE` (#2582). Each one filters the pattern list. |
| 11 | Stage 1: regex | `tryMatchPatterns` | Two passes: specific patterns, then fallback patterns. `pattern.regex.find(text)` matches **anywhere** in the sentence. A missing slot returns `NeedsSlot`. |
| 12 | Stage 2: MiniLM classifier | — | Classifies the whole sentence after step 1. It repeats the negation, removal and DND guards. Above 0.85 it returns `ClassifierMatch`. Otherwise it returns `FallThrough(bestGuess)`. |
| 13 | Stage 3 | — | `FallThrough`. |

### Entry points to `route()`

Production code calls `route()` from six places:

| # | Caller | Line | What it routes |
|---|---|---|---|
| 1 | `ChatViewModel.sendMessage` | 3388 | The user's turn. |
| 2 | `ChatViewModel` anaphoric save | 4074 | The **previous** user message, to resolve "save that" / "add that". |
| 3 | `ActionsViewModel` | 1853 | The user's turn, after `normalizeVoiceCommand` (3263): spoken times and numbers, mishearings, alarm time fragments, and "milk to shopping list" → "add milk to shopping list". |
| 4 | Widget `VoiceCommandHandler` | 33 | The transcript. |
| 5 | `SaveMemoryContentGuard.dictatedListIntent` | 71 | The **content** of a memory being saved, through `SaveMemorySkill`'s own `QuickIntentRouter()`. It looks for a dictated list. |
| 6 | `QuickIntentRouter.matchQuickIntent` | 6854 | A companion helper with no classifier. Only tests call it today. |

Callers 2 and 5 re-route text that is not a fresh request. Today they get the same pipeline as a user turn.

### Outside the router

- **Chat-level answers stay in chat.** Some answers run only after a fall-through, such as stored-value recall
  (`StoredValueRecall`, #968 / PR #2611). They stay in `ChatViewModel`. On a `FallThrough`, Actions and the widget
  hand the text to chat:
  - Actions emits `NavigateToChat`, which auto-submits `initialQuery` to `sendMessage`.
  - The widget opens chat with the transcript.

  So those turns reach chat-level answers anyway. Steps that block or replace a router match belong inside the
  router: leads, clause splits, frames and guards.
- **Pending slot.** `ChatViewModel` routes first. Then `SlotFillerManager.consumesReplyOrDropsQuestion` decides whether
  the text answers an open slot question.
- **Recovery orchestrator.** A `FallThrough` with a `bestGuess` goes to `IntentRecoveryOrchestrator.recover`. It
  **executes low-risk intents without confirmation**.
- **The model's turn is a tool turn more often than the route suggests.** `ChatViewModel` (4219–4227) marks a turn as
  a tool turn when the fall-through has a best guess, **or** when `looksLikeToolQuery(text)` is true
  (ChatTextUtils 570). A tool turn gets the tool rules and can call `run_intent`. So a turn the router refused can
  still set or cancel things through the model.
- **A second lead stripper.** `feature/chat` has its own, `stripPronounceLeads` with `PRONOUNCE_GREETING_LEAD`
  (ChatTextUtils). It handles "kia ora" for the pronunciation route and for `StoredValueRecall`.
- **Clocks.** The router takes a constructor clock (line 87), but two paths bypass it:
  - `LocalDate.now()` at 6890;
  - a `Clock.systemDefaultZone()` default at 6496.

  Date-dependent rows can therefore change result from day to day.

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

## Decision

### Step 1: Lead

One `RouterLeads` object in `core/skills` strips leads in a loop until nothing changes. Leads are:

- **Wake word:** Jandal, hey Jandal.
- **Greetings:** kia ora, mōrena or morena, tēnā koe, hi, hello, gidday. These are stripped with or without a comma
  or macron.
- **Fillers:** um, ok, so, right.
- **Politeness:** please; can, could or would you; I want to; I'd like to.

The rules:

- **Every clause gets the lead step again** after the split (step 2), `politeQuestion` included. In "set a timer for
  5 minutes, and please don't cancel the alarm", the second clause's "please" is stripped before its frame check, so
  it is a negation.
- **"I need to", "I have to" and "I've got to" are not leads.** They go to frame 3, where only a `set_alarm` or `set_timer` payload runs (D7).
- **A greeting on its own** is not stripped to nothing. It falls through to the model.
- **The `politeQuestion` flag.** The lead step records `politeQuestion = true` for "can / could / would you" and
  "can't / couldn't / won't you (just)". These are requests, not negations: "can't you just set an alarm for 7"
  sets the alarm. "Could you not set an alarm" stays a negation, as it is today.
- **Text normalisation.** Apostrophe and STT-comma normalisation (today's `regexNormalized`) moves here, so every
  later step sees one text.
- **Actions' voice preparation** moves here, behind an input-mode flag: `route(text, inputMode)`. Today Actions runs
  `normalizeVoiceCommand` on voice input only (`ActionsViewModel` 1812).
  - It never runs on typed input.
  - **Word-changing rewrites** (mishearings such as `\bsarah\s+a\b` → "set a" at 3539, and the list ellipsis) build
    a **matching copy** only. Slot values, payloads and the classifier keep the user's words. This follows the #2551
    rule that every step sees the same stripped text (`QuickIntentRouter.kt` 5935).
  - **Value-preserving rewrites** (spoken numbers and times, "seven thirty" → "7:30") may feed a number or time
    slot, but **only inside the span that slot captured**. Outside a captured number or time span, the user's words
    stay. `normalizeSpokenNumbers` maps "oh" / "o" to 0 and joins runs of digits (`ActionsViewModel` about
    3428–3444). Used anywhere else, it would change names and items.
  - Chat's re-route of a handed-off voice query passes the same input mode, so it gets the same verdict as Actions.
- **What it replaces:**
  - `WAKE_LEAD_RE` and `INTENT_PREFIX_RE`;
  - `PRONOUNCE_GREETING_LEAD`;
  - the "kia ora" lead inside `FORGET_MEMORY_RE`;
  - `WAKE_NAME_LEAD` in `DICTATED_LEAD`;
  - the filler leads in `REMOVAL_LEAD` and `PODCAST_CMD_HEAD`.
- **Shared with chat.** `feature/chat` calls the same object for the pronunciation route and for `StoredValueRecall`.
- **The classifier** gets the lead-stripped text, as it does today.

**Amendment (owner, 16 Dec 2026).** Step 1 also strips **trailing** filler and sign-offs, not only leading words
(see `pattern:signoff` in [`../testing/router-patterns.md`](../testing/router-patterns.md)).

### Step 2: Whole-input checks and clause split (owner decision D1: do both)

Joined requests are split into clauses, and each clause is framed on its own (step 3). Some checks must see the
whole input, and some frames own everything after their head, so the split works in this order.

**1. Whole-input checks, before any split.** These run on the whole lead-stripped input:

- **Paste.** Over 200 characters → frame 1 on the whole input, with no split. A pasted recipe with three sentences
  never yields `set_timer` from one of them.
- **Conditional head at the start** ("if / when / once / as soon as / after C …") → frame 11 on the whole input. The
  conditional's own "then" or ", then" belongs to it and never splits: "if it rains tomorrow, then set an alarm for 6"
  is one `Conditional`.

**2. Scan left to right for clause heads.** A clause starts at the input start, or after a separator (below). Its
first words after its own leads decide how far it reaches:

- **Owning frames take the rest of the input.** These are frames 6 and 6b (remember-that, don't-forget + noun
  phrase), 9 (message), 10a (open content: write down, save a note, note to self) and 11 (a conditional head inside
  a later clause). Nothing after their head is split.
  - "text mum that I'll pick up the kids then call the dentist" is one `send_sms` draft. It never dials.
  - "note that the plumber comes at 9. Turn off the water main first" is one note.
  - A dictated message with several sentences stays one body.
  - Message bodies are owning for "send a message / text / email to X saying|that …", "send X a message / text
    saying|that …" and "text / message X …". "send a message to Aroha saying I'll cancel the alarm and turn on the
    torch" is one draft, and the cancel never runs (coordinator decision, 18 Dec 2026, PR #2730).
  - Open-content notes are owning too: "make a note saying|that …", "create / add a note saying|that …"
    (coordinator decision, 18 Dec 2026, PR #2730).
- **Payload frames end only at a strong separator followed by a head.** These are frames 5 (remind) and 7 (remember
  to / don't forget to). A **strong separator** is a sentence stop, "; ", or a comma-led connector (", and", ", also",
  ", then"). A bare " and" ends a remember/don't-forget payload (D1, owner ruling 16 Dec 2026,
  docs/testing/router-golden-table.md:69-70). A bare " then" or " and then" never ends any payload. A "remind me to"
  payload is not ended by a bare " and" either. In PR (a), owner decisions 18 Dec 2026 (PR #2719 review): a command inside
  a payload clause never runs (the payload-command gate, decision 1), and a joined "remember to / don't forget to X and
  <command>" keeps main's result (decision 2). The to-do split is PR (a2).
  - "remind me to turn off the oven and call mum" is one reminder.
  - "remind me to pick up the kids then call mum" is one reminder. It never dials.
  - "remember to buy milk, and stop the timer" is a list add, then a timer cancel (D1). Owner decision, 18 Dec 2026, PR
    #2719 review: in PR (a) this keeps main's result; the list add half is PR (a2).
- **Direct clauses** split at any separator followed by a head.
- **Closed shapes** never split before their end. A closed shape is "add / put X to / on <list>" (frame 10b), which
  ends at the list name. After that, a separator plus a head starts a new clause.
  - It is a closed shape only when a **real list name** follows "to" or "on": an existing list, or a phrase ending in
    "list".
  - "add the dentist on Friday, and set an alarm on my phone" is not a list add to "my phone". With no list name,
    the input splits as usual.
  - "add milk, bread, and play dough to the shopping list" is one list add: ", and play" is inside the shape.
  - "add milk to my list and set a timer for 5 minutes" is a list add, then a timer.
- **Media titles are open.** A media title after "play" is never split: "play Stop and Stare" stays whole.

**Separators:**

- **Sentence stop** (". ", "? ", "! ") and "; ". These split without needing a head, except inside an owning frame.
  - A full stop after an abbreviation never splits. The list is closed and case-insensitive: St, Mt, Dr, No, Rd,
    Ave, Mr, Mrs, Ms, vs, a.m., p.m., e.g., i.e., etc., and a single capital letter.
  - So "St. Heliers", "7:30 a.m. called rugby" and "the 6 p.m. alarm" stay whole.
- **Connectors.** ", and", ", also", ", then", " and then", " then" and " and" split **only when a head follows**.
  - The Oxford-comma lists "tortilla chips, beef mince, and kidney beans" and "milk, eggs, and bread" stay whole.

**Heads:**

- **A head** is a command head or a frame head, after any leads:
  - **Command heads** are the closed list of verbs that start a router pattern: set, start, cancel, stop, turn,
    switch, add, put, remove, text, call, play, open, show, what's and others. The list is generated from the pattern
    table.
  - **Frame heads** are remind, remember, don't, never, if, note, write and the others in step 3's detection list.
- **The leads check comes first.** "…, and please don't cancel the alarm" and "…, then could you remind me to stop
  the alarm" split, because "please" and "could you" are skipped before the head check.

**3. Frame every clause before any clause runs** (step 3). Then:

- **No fragment rule.** A clause with no head that falls through (a sign-off, a statement) does not make the
  split unsafe. If any part does not route as a command, the whole input routes as one request, as on main
  (coordinator decision, 18 Dec 2026, PR #2730). "thanks, and set a timer" and "turn off the lights. Goodnight" keep
  main's routing.
  - "tell me a joke and then remind me to cancel the alarm" is two clauses only if both parts route as commands. The
    joke is not a command, so the whole input routes as main does. The alarm is never cancelled.
- **More than three clauses, or more than three command heads,** gives `UnsafeClauses`. Heads are counted after commas,
  semicolons and bare connectors, so "turn on the torch, set a timer, stop the music and open the camera" (four heads)
  is handed to the model rather than losing two commands. A bare comma is still not a separator
  (coordinator decision, 18 Dec 2026, PR #2730).
- **A negated clause is dropped.** A clause with "don't", "do not", "dont" or "never" anywhere (not only at its start)
  never runs and is not handed to the model. "stop, don't cancel the alarm, and set a timer for 5 minutes" runs only
  the timer (coordinator decision, 18 Dec 2026, PR #2730). "don't forget" and "never mind" are not negations here.
  - **Said, not run (owner, 18 Dec 2026, PR #2730 review).** Jandal says so briefly: "don't cancel the alarm and turn off
    the lights" → "Lights off. I won't cancel the alarm." Each dropped part is carried on `Clauses.skipped`. A joined
    request with one command left is still a `Clauses` (one clause, with a skipped part), so the note reaches the reply.
    Chat adds one line per skipped part, "I won't <rest>.", after the parts that ran and before the not-run line, and
    the line goes into the spoken line too.
- **"make sure I X" is a payload.** X never runs as a command: it is read as a reminder-style payload
  (coordinator decision, 18 Dec 2026, PR #2730).
- **`forget_memory` is never joined** (#2581 veto kept): a forget clause beside another command falls through framed, so neither runs (#3040). The chat then asks for one request at a time. The same goes for a save that would take the forget in as text ("remember that X, then forget Y") and for a question in the next sentence ("Forget X. What's the weather?") (#3134).
- **Clauses with a deterministic result run in order.** A list add, a reminder, an alarm and a message draft all
  have one.
- **Superseded for PR a2.2 (coordinator decision, 18 Dec 2026, PR #2730): a joined request no longer builds a
  hand-off.** A part that does not route as a command sends the whole input to the main route, and `Clauses.handOff` is
  null. The rest of this bullet is the earlier design, kept for reference.
- **The model gets the rest as one hand-off.** The clauses that fall through go to the model together, after the
  deterministic clauses, with the **strictest verdict** among them:
  - any frame verdict makes it a non-tool turn;
  - an unframed fall-through alone gets today's turn type.

  A clause that a frame already answered is never part of the hand-off text. The reply says what already ran.
- **A slot question holds the queue.**
  - A clause that needs a slot asks for it. The clauses after it, and the hand-off, wait in the pending-slot state.
    They run once the slot is filled.
  - A re-ask (#2136 silence re-prompt, or the slot's own re-ask) keeps the queue.
  - If the slot question is dropped (the user says something else, or the re-asks run out), the queued clauses are
    dropped too, and the reply names them: "I didn't set the timer".
  - Relative times in a queued clause ("in 10 minutes") resolve when that clause runs, not when it was said.

**Owner answers to the a2 questions (owner, 18 Dec 2026, a2 design review; the last two, owner, 18 Dec 2026, PR #2723
review).** These are the rules for PR a2 and later. They are stated in full here, so this step stands on its own:

1. **Reply shape.** One chat card per action, plus one combined spoken line.
2. **High-risk clauses run in order.** A call, a text or email draft, or the removal of a list item or a date runs in its
   place in the order said, each with exactly the confirmation and flow it has when said alone. There is no "at most one
   HIGH clause, and it must be last" rule. The 3-clause cap and the payload never-run rules still apply.
3. **Lock screen.** Each part follows the lock rule it would follow alone.
4. **Slot before the queue (PR b).** The parts before a question run, and the question is asked. Later parts are named
   and not done. The Actions screen and the widget open chat, which runs the joined request. A failed part does not stop
   the others, and the reply names it.
5. **A permission card stops the run, like a question.** The parts before it run. The card is shown, and the later parts
   are named and not done. (owner, 18 Dec 2026, PR #2723 review)
6. **A part that opens another app stops the run after it.** An SMS or email draft, or a call, is one such part. The
   parts after it are named and not done. (owner, 18 Dec 2026, PR #2723 review)
7. **Meal planning owns its conversation.** In a conversation where meal planning is active, only meal planning happens.
   A joined input there goes to the meal planner, the same as a single input does, and no clauses run. Owner, 18 Dec 2026,
   PR #2725 review. A refused locked part (opt-in off) fails with its usual unlock line and the other parts still run; a
   held part (opt-in on, asked) stops the run. (owner, 18 Dec 2026, PR #2725 review)

### Step 3: Frame

**Where a frame head can be.** A frame head can sit at the start of the clause, or after a leading adjunct:

- a time ("at 5pm");
- a day or date ("tomorrow", "on Friday");
- "tonight" or "in the morning";
- "after" + a noun phrase ("after lunch").

The adjunct goes into the frame's time slot. "Tomorrow remind me to cancel the alarm" and "at 5pm remind me to stop
the timer" are remind frames (#2615's shape). "After" + a clause with a subject ("after I get home, …") is a
conditional (frame 11).

The frames are checked in this order. The first frame that matches owns the result:

| # | Frame | Shapes (examples) | Result | Replaces |
|---|---|---|---|---|
| 1 | Paste | over 200 characters, checked on the **whole** input before any split (step 2) | Only a whole-input reminder, SMS, email, note, memory or list payload. Otherwise the model. | #2455 guards (kept as they are) |
| 2 | Negation | "don't / never / can't / I didn't / it isn't" + verb, and "no need to" + verb (#2724: "no need to set an alarm for 6, I'm already up"). Not negations: "don't forget", "don't let me forget", and a `politeQuestion` "can't you…". | Framed fall-through: `Negation` | `NEGATED_COMMAND_HEAD_RE` (#2566), the negation half of `TIMER_CANCEL_VETO_LEAD_RE` (#2205), `DND_NEGATION_OR_SCHEDULE_RE` (#2292), `NEGATED_LIST_MENTION_RE` (#2155) |
| 3 | Statement / past | "remind me that S" (#2744): a framed statement, so the whole request falls through and no command in it runs. "I set an alarm for 7", "I already stopped the timer", "my alarm is set for 7", "I need to / have to / I've got to X" | "I need to / have to / I've got to" + X, where X (read as in frame 7) is a plain RegexMatch or NeedsSlot, not HIGH risk and not a cancel or stop, runs (owner D7, amended 17 Dec 2026); a `set_alarm` or `set_timer` match must start at X's first token, as a direct request, like D3. "I need to tell Sarah to set an alarm for 6" is not. "I need to set an alarm for 7" asks "am or pm?" and sets it. A statement with "remember" or "note" → frame 6. "I need to / have to / I've got to" + a plain command (RegexMatch or NeedsSlot, owner amendment 17 Dec 2026) runs, e.g. "I need to call mum", "I need to find a pharmacy", "I need to add milk to the shopping list". Only cancelling or stopping an alarm or timer stays a statement: "I need to cancel my 6am alarm", "I need to stop the timer" (owner amendment 17 Dec 2026). Anything else → framed fall-through `Statement`, and nothing runs ("I need to tell Sarah to set an alarm for 6"). | `PAST_CANCEL_RE` (#2217), the "I need to" half of `INTENT_PREFIX_RE` |
| 4 | Question about acting | "should I…", "did I…", "how do I…", "what happens if I…", "can I…", where the verb maps to a **mutating** intent. **Noun-phrase question (#2787, owner 19 Dec 2026):** an interrogative lead ("is", "would", "could", "what's"), a determiner (a, an, the, my, this, that, one), a slot value (a clock such as "7am" or "6:30", or a duration), then the command noun (alarm, reminder, timer): "is a 7am alarm too early", "would a 6am alarm be too early". The slot-then-tail shape is "is 6:30 too early for an alarm". Both fall through as `Question` and never set or cancel. The one read in this frame: a status question about my own timer with its duration ("is my 20 minute timer finished", "how long is my 20 minute timer", "what's the 20 minute timer at") routes to `get_timer_remaining`. A duration question such as "is a 20 minute timer enough for rice" stays a framed question. | Framed fall-through: `Question` (owner D6). Owner amendment, 17 Dec 2026: "can I X" runs X under the rule set out under D6 below; every other head stays framed | The question half of `TIMER_CANCEL_VETO_LEAD_RE` (#2205), `TRACK_QUESTION_OR_LIST_RE` (#2475) |
| 5 | Remind | "remind me (at T) to X", "set / add / make a reminder (for / at T) to X", "reminder to X", "remember to / don't forget to remind me to X", "don't let me forget to X", plus the adjunct forms above | `add_reminder{item = X verbatim, time / day}`. X is never routed. **Reminder time:** from the frame (the adjunct, or "at T" in the head). A trailing time in X ("…to call mum at 5") is the reminder time, as today, **unless X is itself a clock command** (set or cancel an alarm, timer or reminder; X is read as in frame 7). That time belongs to X and never silently becomes the reminder time: the reminder asks (`NeedsSlot(time)`). | `REMIND_CANCEL_TASK_RE` + `REMIND_CANCEL_BLOCKED_INTENTS` (#2582), `FORGET_TO_REMIND_RE`, `LET_ME_FORGET_RE`, `CANCEL_ALARM_OR_TIMER_TASK_RE` (#2567), `REMEMBER_CANCEL_TASK_RE` (#2614); #2615 |
| 6 | Remember-that / note-that | "remember (that) S", "don't forget that S", "note that S", "keep in mind S" | `save_memory{content = S}`. S is never routed. | Part of the save_memory patterns; #2622 (first phrase) |
| 6b | Don't-forget + noun phrase | "don't forget <noun phrase>": "don't forget Dad's birthday on 5 May", "don't forget the bins on Tuesday" | Owner D8. The noun phrase never starts with "to" or "that" (those are frames 7 and 6). A grocery-shaped noun phrase ("don't forget the milk") → `add_to_list{list_name = "shopping list"}`, using frame 7's grocery check. A named date with a day → `save_important_date`. A time, with or without a day ("don't forget the dentist at 3 tomorrow") → `add_reminder` (derived from D2 and D8, not separately ruled). Anything else → `save_memory{content}`. A command never runs. | New; #2619 ("Dad's birthday on 5 May") |
| 7 | Remember-to / don't-forget-to (owner D2, D3) | "remember to X", "don't forget to X" | An action, not a memory. X never runs, with **one exception** (D3), and is routed by the rules under this table. | `forgetToAddRewrite` and its exclusion lists (#2613), the "remember to" / "don't forget to" halves of the save_memory patterns, #2619 |
| 8 | Forget | "forget that Q", "forget what I said about Q" | `forget_memory`, with today's vetoes (#2581) | The `FORGET_*` vetoes. The recursive `routeUnguarded` call goes. |
| 9 | Message (owner D5) | "text / message / tell / ask / email <contact> (that / to / saying) BODY". Not message heads: "tell me", "tell us", "ask me", "ask us", "ask Jandal". Those stay ordinary command heads ("tell me the time" is `get_time`, "tell me about Andy Samberg on Wikipedia" keeps its tools). | A deterministic **draft** (owner D5, confirmed): `send_sms` / `send_email{contact, body = BODY}`, user-mediated through `ACTION_SENDTO` with an `smsto:` / `mailto:` URI (ADR-0010). The user still presses send. BODY is never routed. "Tell Sarah to set an alarm for 6" drafts a text to Sarah. If no contact parses → framed fall-through: `Message`. | New |
| 10a | Open content | "write down X", "save / make a note (to / that) X", "note to self X" | `create_note` with X verbatim, to the end of the input. X's command never runs. | New |
| 10b | List add (closed) | "add / put X to / on <list>" | `add_to_list` with X verbatim. The shape ends at the list name. X's command never runs. | New |
| 11 | Conditional (owner D4) | Needs a clause structure: "if / when / once / as soon as / after C(,) X" or "X if / when C", where C has its own subject and verb, and X starts with a command head. STT often drops the comma, so "if it rains tomorrow set an alarm for 6" qualifies. Not conditionals: "when is my next alarm", "when's…", "once a day", "after lunch". The head scopes over the rest of the input, its "then" / ", then" included. At the input start it is checked before the split (step 2). | Framed fall-through: `Conditional(condition = C, action = X)`, with the two kept apart (see below) | New |
| 12 | None (direct) | everything else | Step 4 | — |

**Rules for frame 7** (owner D2 and D3, 13 Dec). They apply in the order 1 → 3 → 2 → 4 → 5, and the first that fits
wins.

**Reading X.** "X's route" means X routed alone through steps 3 and 4, with the regex patterns only. It is read, never
run, and the classifier is never called. Because X goes through the frames, a frame inside X stays a frame:
"remember to tell Sarah to set an alarm for 6" reads as a message frame, not as `set_alarm`.

1. **X is unframed, and its `set_alarm` or `set_timer` match starts at X's first token (D3):** a direct request. It runs
   exactly like the bare command. The rule uses X's route, not its wording:
   - "remember to set an alarm for 7" sets the alarm and asks "7 am or pm?" first, as today;
   - "remember to wake me up at 6" takes the alarm path too;
   - "remember to tell Sarah to set an alarm for 6" (X is a message frame) and "don't forget to check whether I set
     an alarm for 7" (the match doesn't start X) never set an alarm. They fall to the later rules.
3. **X is "remind me to Y":** frame 5.
2. **X's route is any other mutating clock or device intent** (contract kind `clock` or `device` with `mutates`) that
   rule 1 didn't take. This includes `set_alarm` and `set_timer` matches that don't start X, as well as cancelling an
   alarm or timer, toggles, volume, DND and media control. X **never runs**, and becomes a to-do item with X
   verbatim, its time included:
   - "remember to cancel the alarm" → to-do "cancel the alarm";
   - "don't forget to stop the timer at 5" → to-do "stop the timer at 5";
   - "don't forget to check whether I set an alarm for 7" → to-do "check whether I set an alarm for 7".

   People tasks (call, text, email, navigate) are not clock or device intents. They fall to rules 4 and 5.
4. **X has a time or day:** `add_reminder{item = X without the time, time / day}`, a reminder that notifies. "Don't
   forget to call mum at 5" is a reminder at 17:00.
   - **A time inside a nested frame** is not the reminder's. It stays in the item, and the reminder asks for its own
     time (`NeedsSlot(time)`). "Remember to tell Sarah to set an alarm for 6" gives
     `add_reminder{item = "tell Sarah to set an alarm for 6"}` and asks when. Frame 5 does the same for "remind me
     to tell Sarah to set an alarm for 6".
5. **No time:**
   - **Grocery-shaped X with no list named** ("…to add milk", "…to buy milk", "…to pick up eggs") →
     `add_to_list{item, list_name = "shopping list"}`.
   - **A list is named** ("…to add milk to the party list") → that list.
   - **Anything else** ("…to call mum") → `add_to_list{item = X, list_name = "to-do list"}`.

**Grocery-shaped:**

- The verb is "add", "buy", "pick up" or "grab", followed by item words and no second verb.
- The exclusions are reused, not rewritten:
  - #2613's lists: a person or "the kids", or "with" / "for" + a person;
  - #2155's `UNSAFE_LIST_NAME_RE` check.
- So "pick up the kids" and "grab a coffee with Sam" are to-do items. "Buy milk" and "add 2 litres of milk" go to
  the shopping list.
- "Get" is left out, because "get the car serviced" is a to-do.
- Rows pin the boundary cases.

**Framed fall-through.**

- A frame that hands the turn to the model returns `FallThrough(bestGuess = null, frame = <verdict>)`. The verdict
  is one of `Negation`, `Statement`, `Question`, `Message`, `Conditional` or `UnsafeClauses`. (#3167 adds
  `BesideCommand`, only on the hand-off beside a clear, harmless command that runs: see `OverheardSpeech`.)
- **What the caller does with it:**
  - No best guess, so the recovery orchestrator does nothing.
  - Chat treats a framed fall-through as a **non-tool turn**: no tool rules in the prompt. `looksLikeToolQuery` is not
    consulted for that turn.
  - Any call to a **mutating tool** is refused for that turn. `KernelAIToolSet` checks this at dispatch, for every
    tool:
    - `runIntent` is gated by the target intent's `mutates` flag;
    - `saveMemory` is always mutating;
    - `runJs` is treated as mutating, because a skill script can have side effects;
    - `loadSkill`, `getWeather`, `queryWikipedia`, `searchMemory`, `convertCurrency` and `getSystemInfo` are read-only.

    Example: "don't save my address" is a `Negation` turn, so the model cannot call `saveMemory`.
  - The legacy text tool-call path is gated the same way: `ChatViewModel` (about 5119) → `tryExecuteToolCall` →
    `SkillExecutor.execute`. `SkillExecutor` applies the same `mutates` check before it dispatches, so a tool call
    written as text gets no way around the gate.
- **Several clauses.** The hand-off carries the strictest verdict among the clauses that fall through (step 2).
- **What the model receives on a hand-off:**
  - the text of the clauses that fall through, and nothing else;
  - a system note of what already ran or is waiting, in plain words, such as "Added 'stop the timer' to your to-do
    list".

  A framed payload's text never appears as an instruction.
- **The conversation history** records the hand-off text plus the note, not the full user message. On a later turn,
  the model can't find the framed command in its history and act on it.
- **Framed payloads are gated too.** For that turn, a mutating tool call is also refused when its intent equals the
  read route of any framed payload in the input. **Every** framed payload is read for this gate (regex only), frame
  10b's list items included. Example: in "remember to stop the timer, and turn the heater up a
  bit", the first clause becomes a to-do item and the second goes to the model. The model cannot call
  `cancel_timer`, even though it may read about the timer in the note.
- **Actions and the widget.** They hand the text to chat. With the shared lead step, chat's route of the same text
  gives the same verdict. If a caller ever hands over different text, the verdict travels in the hand-off.
- **When it lands.** This lands with or before migration PR 2. Without it, a frame only moves the command from the
  router to the model.

**Conditional verdict.**

- `Conditional` carries `condition` (C) and `action` (X) as separate fields, plus X's own route, computed but not
  run.
- **Future:** once Jandal has scheduled tasks, a scheduled-task skill takes over `Conditional` verdicts ("if it rains
  tomorrow set an alarm for 6" becomes a scheduled conditional task) without parsing the input again. Until then the
  model answers, with no command attached.

**Amendment (owner, 25 Dec 2026, #2703).** A command with a condition that is a fixed event of the day ("after lunch", "before
bed", or "after work" at the end) can't run later, so it doesn't run. The router returns a `Conditional` fall-through with
`FallThrough.later`: the command without its condition, and a question. The chat asks "I can't start a timer later. Do you want
me to start it now?" and the model gets no turn. A yes straight after the question routes the command as if it had just been
said, and a no leaves it. Reminders, alarms, events, lists, notes, questions and joined requests keep their routes, and a call for help is never
held. This stands until Jandal has scheduled tasks. See `LaterAction`.

**The `mutates` flag.**

- Each intent contract in `IntentContractRegistry` gets a `mutates` flag and a `kind` (`clock`, `device`, `people`,
  `content` or `info`). Frame 7's rule 2 reads both.
- Set, cancel, add, remove, send, call and toggle intents mutate. Read-only intents (weather, time, battery, list
  items, timer remaining) don't.
- The flag is the single source for three checks:
  - the question frame (frame 4);
  - the orchestrator, which never executes a mutating best guess without confirmation;
  - the framed-turn tool gate in `KernelAIToolSet`.
- A unit test fails when a router intent has no contract, flag or kind.

**Other rules:**

- **The classifier never sees a framed clause.** The frame decides before Stage 2.
- **Detection** uses a closed list of head words at the clause start or after an adjunct. Use token checks where
  possible, as `StoredValueRecall` does, and short anchored regexes otherwise.
- **Frames don't nest.** A payload is stored verbatim, and a frame inside it never runs. Payloads are read only
  to decide frame 7's rule 1, D7, and frame 5's "is X a clock command". That reading goes through the frames with
  the regex patterns only, so a nested frame stays a frame.

### Step 4: Intent and slots

The existing patterns, guards and the classifier run on each direct clause. `NeedsSlot` is unchanged. Once the
table shows it is safe, command patterns tighten from `find()` anywhere to a match that starts the clause (the #2455
`wholeInputOnly` check, per clause). That tightening is a later PR, measured row by row.

### Re-routing a payload: `routePayload(text, kind)`

Callers 2 and 5 re-route text that is not a fresh request, so they get their own API:

| Kind | Caller | Steps that apply |
|---|---|---|
| `UserTurn` (= `route(text)`) | callers 1, 3, 4 | All |
| `PreviousTurn` | anaphoric save (caller 2) | Lead, clause split, frames. The result is only read, never executed. |
| `MemoryContent` | `SaveMemoryContentGuard` (caller 5) | Lead, then the list-dictation patterns only. Frames 5–7 and 9–11 don't apply, because the content is being saved, not requested. |

`matchQuickIntent` (caller 6) becomes a thin wrapper over `route()`, or it is deleted along with its tests.

### The golden table

One table of phrases, each with the route and slots it should give, measures routing. The format, runners and CI
gate are in [`../testing/router-golden-table.md`](../testing/router-golden-table.md). Every new routing bug becomes a
row, not a guard.

## Migration (strangler; one reviewed PR per step)

Every PR reports the table's pass rate before and after. A row that passes may never start failing. **A guard is
deleted only when** two things hold:

- at least one row fails with that guard disabled on today's router (the guard's own evidence);
- the table passes with the guard removed on the new path.

| PR | Adds | Fixes rows from | Guards it should make redundant |
|---|---|---|---|
| 0 | Golden table, JVM runner (pinned clock, spy classifier), device runner, baseline. Routes `LocalDate.now()` and `Clock.systemDefaultZone()` through the constructor clock. No routing change. | — | — |
| 1 | Lead step (`RouterLeads`), shared with feature/chat, with Actions' voice preparation moved in behind `inputMode` | #2620; "kia ora Jandal, remind me to cancel the alarm"; "can't you just set an alarm for 7" | `WAKE_LEAD_RE` + `INTENT_PREFIX_RE` (merged), `PRONOUNCE_GREETING_LEAD`, the per-pattern optional "please / can you / kia ora" leads (removed gradually) |
| 2a | Framed fall-through: `FallThrough.frame`, chat's non-tool turn, the mutating-tool gate at `KernelAIToolSet` dispatch **and** in `SkillExecutor`, the framed-payload intent gate, the hand-off text and note, the `mutates` flag and contract `kind`, `routePayload` | Golden rows check verdicts. Chat-level unit tests (required; the table only exercises `route()`) check: a framed turn is a non-tool turn; `saveMemory`, `runJs` and mutating `runIntent` are refused; a text tool call through `SkillExecutor` is refused; "remember to stop the timer, and turn the heater up a bit" cannot reach `cancel_timer`; "add cancel the alarm to my to-do list, and turn the heater up a bit" cannot reach `cancel_alarm`; the engine's conversation history holds the hand-off text and the note, not the full user message | — |
| 2 | Frames 2–4 (negation, statement, question) and the adjunct rule. Needs 2a. | "should I set an alarm", "did I set an alarm" | `NEGATED_COMMAND_HEAD_RE` (moved, not lost), `PAST_CANCEL_RE`, the veto halves of `TIMER_CANCEL_VETO_LEAD_RE`, `DND_NEGATION_OR_SCHEDULE_RE`, `TRACK_QUESTION_OR_LIST_RE`, and the repeated classifier-stage copies |
| 3 | Frame 5: remind | #2615, #2582 rows, "tomorrow remind me to cancel the alarm" | `REMIND_CANCEL_TASK_RE`, `REMIND_CANCEL_BLOCKED_INTENTS`, `FORGET_TO_REMIND_RE`, `LET_ME_FORGET_RE`, `CANCEL_ALARM_OR_TIMER_TASK_RE`, `REMEMBER_CANCEL_TASK_RE` |
| 4 | Frames 6–8: remember, don't forget (to / that / noun phrase), forget | #2622 (first half), #2610, #2619 (with bulk add), the owner's D2 / D3 rows | `forgetToAddRewrite` + `ADD_ITEM_NOT_LIST_RE` + `NEGATION_IN_ITEM_RE` (#2613; exclusions reused by the grocery check), `FORGET_AND_COMMAND_RE`, `FORGET_COMMAND_START_RE`, the recursive veto |
| 5 | Frames 9–11: message, content, conditional | "text mum that …", "tell Sarah to …", "save a note to …", "if it rains …" | — |
| 6 | Step 2: whole-input checks, owning frames, clause split, per-clause leads, all frames before running, the hand-off verdict, the slot queue (D1) | joined requests, "add milk to my list and set a timer for 5 minutes", the open-payload, per-clause-lead, paste, conditional-then and Oxford-comma rows, #2622 (second half) | The "and set …" half of `TIMER_NAME_UNSAFE_RE`, the set/create lookahead in `ALARM_CANCEL_CLAUSE_RE`, the lookahead in `STT_COMMAND_PAUSE_COMMA_RE` |
| 7+ | Step 4 tightening, and new phrasings as ordinary pattern fixes | #2617 (cross / strike off), "switch off the timer", "add party pies" → calendar (#2619) | Per row |

**The clause step lands last but runs second.** Until PR 6, the whole lead-stripped text is one clause. PRs 2–5 must
not depend on the split.

**A debug-only switch** (Settings.Global, like the #2419 thinking wall-clock override) bypasses the new steps for one
build after each PR, so a device regression can be compared with the old path.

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

- **More turns go to the model.** Negation, statement, question, conditional and unsafe-split verdicts hand the turn
  to the model. That is slower: about 2 s of GPU time against milliseconds.
  - The table records each row's expected route, so falling through is counted, not hidden.
  - Frames that know the answer (reminder, memory, list add, note, message draft) answer directly.
  - The question frame catches only questions about mutating intents.
- **A framed turn must not act through the model.** This holds only once PR 2a lands.
  - Framed fall-throughs carry no best guess.
  - Chat makes them non-tool turns.
  - Mutating tool calls (`runIntent` to a mutating intent, `saveMemory`, `runJs`) are refused for that turn.
- **Joined requests (D1).**
  - Doing both means a misjudged split can run two commands where the user meant one.
  - A split needs a separator followed by a head. Owning frames (6, 6b, 9, 10a, 11) are never split, and payload
    frames (5, 7) end only at a strong separator followed by a head.
  - Putting a message or note first swallows a later command: "text mum that I'm late, and set a timer" is one
    draft. This is the safe direction, because the user sees the draft.
  - STT punctuation is unreliable (`STT_COMMAND_PAUSE_COMMA_RE`), so rows cover comma and no-comma forms.
- **Classifier.**
  - It sees clauses, not whole sentences. That is closer to the single-command phrases its vectors were built from
    (`docs/minilm-intent-phrase-vectors.md`).
  - Thresholds stay as they are.
  - About 69 router-test phrases give different results with a fake classifier or a fixed clock. Table rows record
    their configuration.
- **ICU (#1968).**
  - Frame and lead checks use token tests where possible.
  - The golden table's device runner runs every row under Android's ICU engine, and catches errors per row.
  - Te reo leads with macrons ("mōrena") and Unicode `\w` / `\b` meanings are covered by rows.
- **Te reo and NZ phrasing.**
  - Strip only listed greetings, never content words (a "kai" list).
  - Add rows for STT variants of the greetings.
- **Latency.**
  - Measured on the JVM: today's router routes 281 phrases in 94–208 ms, about 0.3–0.7 ms a phrase including warm-up.
  - The new steps add a few anchored checks per clause.
  - PR 0 times the device runner to get a phone figure. ADR-0009 notes that its "<5 ms" figure is an estimate.
- **Table quality.**
  - Rows seeded from today's results encode today's mistakes. Seeded rows assert only what their source asserted, and
    are marked seeded until reviewed.
  - Harness expectations sometimes disagree with the router: "note to self call the dentist Monday" expects
    `save_memory`, but the router gives `create_note`. These disagreements are listed and ruled on, not silently
    accepted.

## Owner decisions

Answered, 13 Dec 2026:

- **D1. Joined requests: do both.** Each clause runs separately, each behind its own frame checks (step 2).
- **D2. "Remember to X" works like "don't forget to X"** (frame 7).
  - With a time, it is a reminder.
  - Otherwise, it is a to-do item, and grocery-shaped items go to the shopping list.
  - "Remember that S" and "don't forget that S" are memories.
- **D3. "Remember to / don't forget to set an alarm for 7" sets the alarm,** asking "7 am or pm?" first, as today.
  - Only `set_alarm` payloads, and by analogy `set_timer`, are direct requests.
  - "Remember to cancel the alarm" or "stop the timer" never runs: it becomes a to-do item.
  - A payload's own time never silently becomes a reminder time (frame 5).
- **D4. Conditionals: hand to the model,** with no command attached, as a `Conditional` verdict that keeps the
  condition and the action apart. Future: a scheduled-task skill takes these over.
- **D5. "Tell Sarah to… / text mum that…" opens a deterministic, user-mediated SMS draft** (`ACTION_SENDTO`,
  `smsto:`). The body never runs. Confirmed 13 Dec.
- **D6. Questions about acting ("should I…"): hand to the model,** with no command attached.
  - **Owner amendment, 17 Dec 2026 ("can I…" only).** "can I X" runs X when all of these hold:
    1. X is a plain `RegexMatch` or `NeedsSlot`, read from the payload after "can I" (regex only), as in D7. A clock
       intent (`set_alarm`, `set_timer`) also needs a clock verb at X's first token.
    2. The intent's contracted risk is not `HIGH` (the rule in D7 below).
    3. Owner ruling, 17 Dec 2026: a cancel or stop of an alarm or timer runs like the bare command. "can I cancel my
       alarm" gives the route of "cancel my alarm", including its slot question or confirmation when vague. This applies
       only to "can I". Under "I need to", a cancel or stop stays a Statement (D7 is unchanged).
    4. X holds no **capability marker**. The markers are: "from here", "on this", "on here", "on my phone",
       "through / with / using Jandal", "through / with / using you", "through / with / using the app", "from the lock
       screen", "while" before a clause ("while the…", "while I…", "while it…", "while you…", "while my…", and the other
       subjects listed in the router; "for a while" is not a marker), "without …", "at once", "at the same time", "more than one". (Two or more things "at once"
       is covered by "at once".)

    Adverbs ("just", "also", "really", "still", "now", "ever", "even", "actually"), "please", "quickly" and "go ahead
    and" may sit between "can I" and the command; they are stripped from the payload before it is read.

    Otherwise it stays a framed `Question`. Examples that run: "can I set a timer for 5 minutes", "can I play some
    music", "can I add eggs to the shopping list", "can I turn on the torch". Examples that stay a Question: "can I set
    two timers at once", "can I set an alarm for 6 without it ringing", "can I set a timer from the lock screen", "can
    I play music while the timer's running", "can I set alarms on this", "can I call mum" (HIGH), "can I text Sarah"
    (HIGH). "can you…", "could you…" and "will you…" are polite requests and stay unchanged.

- **D7. "I need to set an alarm for 7" sets the alarm** (asking "am or pm?"), as in D3. Only `set_alarm` and
  `set_timer` payloads count. "I need to cancel the alarm at some point" goes to the model, and nothing runs
  (frame 3).
  - **Owner amendment, 17 Dec 2026 (answering the D7 question left open in #2671):** "I need to / have to / I've got
    to X" runs when X is a plain command, a RegexMatch or a NeedsSlot, e.g. "I need to find a pharmacy" →
    `find_nearby`, "I need to add milk to the shopping list" → `add_to_list`. Only destructive clock intents stay a
    Statement: cancelling or stopping an alarm or timer (`cancel_alarm`, `cancel_timer`, `cancel_timer_named`). Frame 3
    is updated to match. The "need to" head also takes adverbs ("I really need to", "I just gotta") and the gotta forms
    ("I gotta", "I've gotta", "I've got to"), so the same rules apply to them.
  - **Owner amendment, 17 Dec 2026 (HIGH risk, rule A).** A HIGH-risk intent never runs straight from "I need to / have
    to / I've got to X", or from "can I X" (D6). The contracted risk is read from `IntentContractRegistry.riskLevel`,
    not a hard-coded list. Today the HIGH intents are `make_call`, `send_sms`, `send_email` and
    `remove_important_date`. Unknown intents default to LOW, so the rule only bites contracted HIGH intents. The turn
    becomes a framed fall-through (`Statement` for D7, `Question` for "can I"). The model answers and offers, for example
    "Want me to call Sarah now?", and nothing runs. A test checks that every HIGH contract is blocked in both frames,
    and that the sample set matches the HIGH contracts, so a new HIGH intent needs a sample.
  - **Exception for emergency calls (#3031, 23 Dec 2026).** "I need to call 111" and "I need an ambulance" do run. They only open
    the dialler with the number filled in, and the person still has to press call.
- **D8. "Don't forget <noun phrase>"** (no "to" or "that"): a grocery-shaped item goes to the shopping list, a date
  becomes `save_important_date`, and anything else is a memory. A command never runs (frame 6b).
  - **Derived from D2 and D8, not separately ruled:** a timed noun phrase ("don't forget the dentist at 3
    tomorrow") is a reminder, like a timed "don't forget to X".

**Amendments made in PR 4 (#2636, 17 Dec 2026):**

- **Owner ruling, calendar requests in frame 7 (17 Dec 2026, issue #2636).** A task that would create a calendar event
  on its own (calendar or schedule wording, or a meeting or appointment with a time) creates the event, as rule 1 runs
  `set_alarm`. The rule reads X's route, not its wording: "remember to put the dentist in my calendar for Friday at 2"
  and "remember to schedule a meeting with Sarah tomorrow at 10" create the event. "Remember to book the dentist on
  Friday at 2" is a reminder (rule 4), and "remember to book the dentist" is a to-do (rule 5). Implemented as a rule-1
  sibling (`create_calendar_event` with a calendar verb at X's first token), so `create_calendar_event` keeps kind CLOCK.
- **Frame 8 (forget that Q) reads no command.** The recursive `routeUnguarded(query)` veto is removed. It ran the
  remainder as a command, so "forget that the lamp is on" could switch a device on. The remainder is never routed:
  the command-head vetoes (`FORGET_COMMAND_START_RE`, `FORGET_AND_COMMAND_RE`) still decide, because dropping them
  turns "forget that set a timer for 5" into a memory.
- **Frames 6 and 7 leave named dates to the important-date rules.** "remember that Emily's birthday is 19 November" and
  "don't forget to add Dad's birthday on 5 May" keep `save_important_date`.

**Amendments made in PR 5 (#2637, 17 Dec 2026):**

- **Frame 9 (message), recipients.** A recipient is positive, never "not a function word". It is a family or role word
  ("mum", "dad", "nana", "koro", "aunty", "boss", "plumber", "school", …), with "my" or "the" in front, or a name typed with
  a capital letter in the original input. A two-word name needs its second word capitalised ("Aunt Mary"). A phone number
  is a recipient. Assistant names (Siri, Alexa, Google, …) are never recipients. "Jandal" is not a message head.
  Voice transcripts are lowercased, so a capital is not the only evidence of a name: after a bare "text / tell / ask", a
  single lowercase word that is not a pronoun, greeting, assistant name or time noun is a recipient when the body starts
  like a clause or a command ("text sarah I'm running late", "text liam running late"). The router never looks up contacts.
  A two-word recipient splits only when the second word is capitalised ("text aunt mary I'm late" goes to the model). A
  leading phone number is the recipient, and a keyword after it ("saying", "that", "to") is dropped.
- **Frame 9, drafts.** A keyword head ("to / that / saying") with a recipient that parses drafts. A keyword head with a
  recipient that does not parse is a framed Message fall-through, and nothing runs. A bare "text / message <recipient>
  BODY" drafts when the recipient parses. A bare "tell / ask <recipient> BODY" drafts when the body starts like a clause
  ("I'm", "we", "if", "when", a greeting, "dinner's …"); otherwise it is a framed Message fall-through. A "tell / ask"
  with one recipient word and a command body ("tell sarah cancel the alarm", "ask nikau turn off the lights") is framed,
  never run and never null. A "text" head with a command body drafts ("text sam cancel my alarm").
  Adverbs and settings nouns are never names ("now", "again", "later", "back", "quickly", "reminders", "mode", …), and a
  one-word "on" or "off" body is not a clause: "text reminders on", "message again running late" fall through to the model.
- **Frame 9, no draft.** A text head whose recipient does not parse ("text size bigger", "text the group chat") is an
  unframed fall-through, so the older path does not ask for a message. "text my boss" and "text me …" keep the older path.
- **Frame 9, "saying" and "me" (#2806).** "text saying BODY" never names a recipient called "saying": a family or role word
  after the last "to" is the recipient, no "to" asks who, and any other "to" is an unframed fall-through. "text me when …" is
  a Conditional fall-through, and "email me the notes" an unframed one ("email me the weather" still gives the weather).
  Beside a command such a clause goes to the model and the command still runs, as for "remind me that …".
- **Frame 10b (list add).** An item that starts with a command verb is held verbatim. A bare "my list" or "the list" gives
  `NeedsSlot(add_to_list, list_name)`. Any other item keeps the older path (quantities, pronouns). A named list keeps its
  list name and the creation name ("to-do list", "to-do").
- **Frame 11 (conditional), subject.** The condition needs a subject: a pronoun or contraction ("it rains", "nobody's
  home"), a "the / my / your … noun", or a family word or capitalised name ("Sarah calls", "mum gets home"). A time noun
  ("after lunch", "after work") is not a subject. "lock" and "unlock" are command heads. Any other single word followed by
  a verb is a subject too, so a lowercase name counts ("if liam rings cancel the alarm", "when sarah gets home turn on
  the lights"). "no one" and "no-one" are subjects ("if no one's home turn off the heater"). A false positive costs a
  model turn; a false negative would run the action.
- **Frame 11, politeness.** "if / when / once you can, don't mind, want, like, get a sec / chance / minute, are ready"
  and the like are not conditions. "you" as subject is politeness unless the verb is an event ("you get home").
  A politeness word after a condition's subject is not part of the condition: "if Sarah calls please cancel the alarm" is a
  conditional with the condition "Sarah calls" (the head regex takes "please", "could you", "can you", "would you" before
  the command; the tail form strips a trailing "please"). A condition that is only politeness is not a condition: "if
  possible", "if that's ok", "if it's not too much trouble" (anchored), as are "if you would / please / are able / are
  done" and "when ready". Such commands run as on main. "when that's done" stays a condition. The command stays with the older path, as on main, so it still runs. The polite phrase is
  not stripped from the input (no RouterLeads change), because the older path already routes these commands.
- **Frame 11, tail.** The tail form is "X if C" only. "when" and "once" tails are not conditionals, because "turn on DND
  when you can" is an idiom for "as soon as".
- **Not built here:** the conditional's action X is not routed, so the verdict carries no `action` route field yet.

Open for the owner: `clock.remember_wake_me_at_6` (ADR rule 1 and the golden row disagree on "wake me up at 6": alarm path with no am or pm question, or a bare-hour am or pm question).

## References

- #2623 (this design); ADR-0009 (deterministic routing before the LLM); ADR-0010 (user-mediated SMS and email).
- Guards it folds in: #2155, #2205, #2217, #2292, #2455, #2475, #2566, #2567, #2581, #2582, #2607 / PR #2614, #2610 /
  PR #2613.
- Paused issues folded into the table: #2615, #2617, #2619, #2620, #2622.
- [`../testing/router-golden-table.md`](../testing/router-golden-table.md) (table format, runners, CI gate, baseline).
