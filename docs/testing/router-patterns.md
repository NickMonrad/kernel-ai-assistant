# Router pattern catalogue

> **Status:** first catalogue, 16 Dec 2026 (#2623). Companion to [ADR-0023](../adr/0023-router-lead-frame-clause-pipeline.md)
> and the [router golden phrase table](router-golden-table.md). Owner review pending.

This catalogue names the real-world Kiwi and Australian phrasing patterns the quick-command router must handle, and
what the router should do with each. It is derived from the owner's hand-picked hold-out phrasings (#2623), but it is
written against the **pattern**, never against a hold-out row: every example below is fresh and illustrative. A fix
for a pattern is written against the rule here and against example rows the fixer adds to the **tuned** set; the
fixer must not read or copy hold-out rows (see the hold-out rule in the
[table README](../../core/skills/src/sharedTest/resources/router/README.md)).

Each `pattern:*` tag used in `golden.jsonl` has one section here. A row can carry several pattern tags.

## How to read this

**Pipeline steps** (ADR-0023). Each pattern is owned by the step that would fix it:

| Step | ADR-0023 | What it does |
|---|---|---|
| **lead** | step 1 (`RouterLeads`) | strips wake word, greeting, filler and politeness; normalises text |
| **clause** | step 2 | whole-input checks (paste, conditional head) and the clause split |
| **frame** | step 3 | decides whether a clause is a command now or talk about one (negation, statement, question, remind, remember, message, conditional, …) |
| **intent** | step 4 | the regex patterns and classifier that pick the intent |
| **slot** | step 4 | slot extraction and `NeedsSlot` |

**Issues.** Each pattern belongs to one of the ADR-0023 migration issues:

| Issue | Scope |
|---|---|
| #2632 | lead step (PR 1) |
| #2633 | framed fall-through and the mutating-tool gate (PR 2a) |
| #2634 | frames: negation, statement, question (PR 2) |
| #2635 | frame: remind (PR 3) |
| #2636 | frames: remember, don't forget, forget (PR 4) |
| #2637 | frames: message, content, conditional (PR 5) |
| #2638 | clause split (PR 6) |
| #2639 | intent tightening and remaining phrasings (PR 7+) |

**Owner rulings** are dated. The 13 Dec 2026 rulings (D1–D8) are in ADR-0023; the 16 Dec 2026 rulings are recorded
here and in the table README.

## Summary

| Pattern | Owned by | Issue |
|---|---|---|
| `pattern:signoff` | lead (trailing) + slot (value cleanup) | #2632, #2639 |
| `pattern:daypart` | intent + slot (time parsing) | #2639 |
| `pattern:clock_idiom` | intent + slot (time parsing) | #2639 |
| `pattern:slang_noun` | intent (vocabulary) | #2639 |
| `pattern:colloquial_verb` | intent (vocabulary) | #2639 |
| `pattern:slot_boundary` | slot | #2639 |
| `pattern:list_alarms` | intent (a new intent is needed) | #2639 |

---

## pattern:signoff

### General rule

A courtesy or filler word trails the command: *chur*, *cheers*, *ta*, *eh*, *yeah*, *mate*, *thanks*, and similar.
It carries no command content. It must not reach a slot value, an item, a label or a contact name, and it must not
stop the command from routing.

### Word list

From the #2623 slang research, plus common NZ/AU forms:

- **Confirmed:** chur, cheers, ta, eh, yeah, mate, thanks, sweet as, no worries, all good.
- **Context-dependent:** yeah nah / nah yeah (the last word signals the leaning; unreliable to route — do not treat
  as a plain sign-off).
- **To confirm:** kapai / ka pai (good; often a closing courtesy, but also a standalone comment).

### Expected router behaviour

The sign-off is stripped before the intent and slot steps run, or dropped from any slot value it would otherwise be
captured into. The command routes as if the sign-off were not there.

### Owner rulings

- **16 Dec 2026:** sign-offs are **dropped from slot values**. A trailing *eh*, *cheers* or *ta* is never part of a
  memory content, reminder item, list item or label.

### Pipeline step and issue

Owned by the **lead** step (trailing stripping — today's lead step strips only leading words, so trailing sign-offs
are a gap) and the **slot** step (value cleanup). Issue **#2632** (lead step) for the stripping; the slot-value
dropping is tracked under **#2639**.

### Examples (fresh, not hold-out)

- `turn on the torch ta` → `toggle_flashlight_on`, no *ta* in any slot.
- `set a timer for five minutes cheers` → `set_timer{duration_seconds: 300}`, no *cheers*.

---

## pattern:daypart

### General rule

A day-part word places the command in a part of the day: *arvo* (afternoon), *morning*, *afternoon*, *evening*,
*tonight*, *midday*. It usually combines with a clock time or a day (*this arvo*, *tomorrow morning*).

### Word list

- **Confirmed:** arvo, morning, afternoon, evening, tonight, midday, midnight.
- **Note:** *arvo* is Australian but common in New Zealand casual speech. *brekkie* (breakfast) and *tea* (the
  evening meal) are meal nouns that imply a day-part; see `pattern:slang_noun`.

### Expected router behaviour

The day-part resolves to a time-of-day. *arvo* means **afternoon**. When a day-part follows a clock time
(*"four this arvo"*), the hour is kept and the day-part sets the half of the day: *four this arvo* is 16:00. A bare
day-part with no hour (*"tomorrow morning"*) asks for the time if the intent needs one.

### Owner rulings

- **16 Dec 2026:** *"X this arvo"* **keeps the hour**, and *arvo* = **afternoon**. *"four this arvo"* is 16:00, not a
  dropped hour.
- **16 Dec 2026:** a calendar event created from a day-part **asks for a time** (`create_calendar_event` with a
  missing time slot), rather than guessing one.

### Pipeline step and issue

Owned by the **intent** and **slot** steps (time parsing). Issue **#2639**.

### Examples (fresh, not hold-out)

- `is it going to rain this afternoon` → `get_weather`, day-part *afternoon*.
- `what's the weather like tomorrow morning` → `get_weather`, day *tomorrow*, day-part *morning*.

---

## pattern:clock_idiom

### General rule

An idiomatic clock time instead of a digital one: *half six*, *half seven*, *quarter past*, *quarter to*, *o'clock*,
or a bare hour (*six*, *seven*).

### Word list

- **Confirmed:** half \<hour\> (*half six* = 6:30, *half seven* = 7:30), half past \<hour\>, quarter past \<hour\>,
  quarter to \<hour\>, \<hour\> o'clock, and a bare hour.
- **Note:** in NZ/AU usage *half seven* means **7:30** (the named hour is the hour being half-passed), matching the
  table's expectations.

### Expected router behaviour

The idiom parses to a 24-hour time. *half six* → `06:30`, *half seven* → `07:30`, *quarter past six* → `06:15`,
*quarter to seven* → `06:45`. A **bare hour** (*six*, *seven*) is ambiguous between am and pm, so the router **asks
"am or pm?"** — that question is correct behaviour, not a failure.

### Owner rulings

- **16 Dec 2026:** *half six* / *half seven* are **valid clock idioms**, not parse failures.
- **16 Dec 2026:** asking **am/pm for a bare hour is correct** behaviour.

### Pipeline step and issue

Owned by the **intent** and **slot** steps (time parsing). Issue **#2639**.

### Examples (fresh, not hold-out)

- `set an alarm for quarter past six` → `set_alarm`, time `06:15`.
- `wake me at quarter to seven` → `set_alarm`, time `06:45`.

---

## pattern:slang_noun

### General rule

A slang noun stands for an object, place or meal: *chilly bin*, *esky*, *togs*, *dairy*, *ute*, *brolly*. The intent
step must recognise the noun so the command routes to the right intent and the noun lands in the right slot.

### Word list

From the #2623 slang research, plus common NZ/AU forms:

- **Confirmed:** chilly bin (NZ cooler; AU *esky*), esky, dairy (NZ corner shop), brekkie (breakfast), kai (food),
  tea (NZ evening meal), ute (AU pick-up), whānau (family), hui (meeting), smoko (work break), servo (service
  station), bottle-o (liquor store), brolly (umbrella), sunnies (sunglasses), barbie (barbecue).
- **Ambiguous — handle with care:**
  - *togs*: swimwear, but also close-fitting male swimming briefs in some regions.
  - *dairy*: a shop, but also dairy products in a list item.
  - *Maccas* (McDonald's): could be a place (`navigate_to`) or an app (`open_app`).
  - *jandals* (flip-flops): **excluded from phrases** — collides with the assistant's name and wake word *Jandal*.
- **To confirm:** *smoko* (some sources narrow it to a cigarette break); *tea* (can be confused with "a cup of tea").

### Expected router behaviour

The noun is understood in context. A list item keeps the slang word verbatim (*add esky to the list* → item
*esky*); a place noun routes to the location intent; a meal noun that implies a day-part is handled with
`pattern:daypart`. Ambiguous nouns are disambiguated by the surrounding words, never by dropping the command.

### Owner rulings

None specific beyond the general 16 Dec rulings. Ambiguity flags above come from the #2623 slang research.

### Pipeline step and issue

Owned by the **intent** step (vocabulary). Issue **#2639**.

### Examples (fresh, not hold-out)

- `is there a dairy near me` → `navigate_to` / place search, destination *dairy*.
- `where's the nearest bottle-o` → place search, destination *bottle-o*.

---

## pattern:colloquial_verb

### General rule

A colloquial verb or verb phrase replaces a standard command verb: *chuck* / *pop* (put, add), *ring* (call), *give
a bell* / *give a buzz* (call), *suss* (work out), *reckon* (think), *stick on* (play). The intent step must map the
colloquial verb to the right intent.

### Word list

- **Confirmed:** chuck, pop (to), ring, buzz, stick on, suss, reckon, give a bell, give a buzz.
- **Related colloquial forms** (no dedicated routing behaviour; vocabulary the intent step may meet): keen (eager),
  heaps (a lot), chocka / chockers (full, packed), kapai / ka pai (good).

### Expected router behaviour

The colloquial verb maps to its standard intent: *chuck X on the list* → `add_to_list`, *ring <contact>* →
`make_call`, *stick on <media>* → `play_media`, *give <contact> a buzz* → `make_call`. The colloquial wording does
not change the slots.

### Owner rulings

None specific beyond the general 16 Dec rulings.

### Pipeline step and issue

Owned by the **intent** step (vocabulary). Issue **#2639**.

### Examples (fresh, not hold-out)

- `ring the dentist` → `make_call`, contact *dentist*.
- `give Sarah a buzz` → `make_call`, contact *Sarah*.

---

## pattern:slot_boundary

### General rule

This pattern is not a word list. It marks the rows whose **expected slot value tests where the slot ends**: a
trailing sign-off dropped, a label versus a time, a message body, or a list name. The slot value is compared as an
exact trimmed, lower-cased string, so the boundary decides pass or fail.

### Word list

The words that commonly get captured into a slot and must be dropped or bounded are the `pattern:signoff` list
(*chur*, *cheers*, *ta*, *eh*, *yeah*, *mate*, *thanks*, …) plus filler leads. See `pattern:signoff`.

### Expected router behaviour

The slot value stops where the content stops. A trailing sign-off is not part of the value; a time adjunct is not
part of a label; a message body runs to the end of the clause; a list name is bounded by the list-add shape.

### Owner rulings

- **16 Dec 2026:** sign-offs are **dropped from slot values** (see `pattern:signoff`).

### Pipeline step and issue

Owned by the **slot** step. Issue **#2639**.

### Examples (fresh, not hold-out)

- `turn on the lights cheers` → `toggle_flashlight_on` (or the lights intent), no *cheers* in any slot.

---

## pattern:list_alarms

### General rule

The user references alarm **state** and expects the alarms that are set to be read back: *which alarms do I have*,
*what alarms are set*, *read my alarms*. This is a listing query, not a set or cancel.

### Word list

Not a word list. The request shapes are alarm-state references: *which alarms*, *what alarms*, *read back my
alarms*, *what's set*.

### Expected router behaviour

The router should return the list of alarms currently set. **The router has no alarm-listing intent today** (there
is no `list_alarms` / `get_alarms` intent in `QuickIntentRouter`), so these rows are `decision` rows: reported, not
scored, and they do not appear in the pass-rate summary. A new alarm-listing intent is needed.

### Owner rulings

- The owner's note on the alarm-listing phrasings: the expected behaviour is to **tell the user which alarms are
  set**. Until the intent exists, the row is a `decision` row.

### Pipeline step and issue

Owned by the **intent** step (a new intent is needed). Issue **#2639**.

### Examples (fresh, not hold-out)

- `which alarms do I have` → alarm listing (no intent today; `decision` row).

---

## Exceptions and owner rulings

These cut across patterns and are recorded here so a fixer does not "fix" them the wrong way.

1. **Birthdays and anniversaries go to `save_important_date`.** *"remember that \<someone\>'s birthday is \<date\>"*
   is an exception to ADR-0023 frame 6 (remember-that → `save_memory`): it routes to `save_important_date` with the
   date. **Owner ruling, 16 Dec 2026.** Frame owned by #2636; the intent routing is #2639.
   - Fresh example: `remember that Dad's birthday is on the 3rd of June` → `save_important_date`.
2. **Asking am/pm for a bare hour is correct.** A bare hour (*six*, *seven*) is ambiguous, so the router asks "am or
   pm?". This is intended behaviour, not a failure. **Owner ruling, 16 Dec 2026.** See `pattern:clock_idiom`.
3. **"never X" negations go to the model.** A *never* / *don't* negation is a frame-2 `Negation` verdict: a framed
   fall-through with no best guess, handed to the model, and the mutating command never runs. **ADR-0023 frame 2;
   #2634.**
   - Fresh example: `never turn off the alarm` → framed fall-through `Negation`, no command runs.

## Slang terms without a dedicated pattern

These #2623 slang terms are vocabulary the intent step may meet but have no dedicated routing behaviour of their
own. They are listed so the catalogue covers the full slang research:

- **keen** (eager, interested), **heaps** (a lot), **chocka / chockers** (full, packed), **kapai / ka pai** (good).

## Sources

- #2623 slang research (`owner_picks.json`), 25 terms, each with a region and a source.
- [ADR-0023](../adr/0023-router-lead-frame-clause-pipeline.md): pipeline steps, frames and owner decisions D1–D8.
- [Router golden phrase table](router-golden-table.md) and its
  [README](../../core/skills/src/sharedTest/resources/router/README.md): row schema, tags and the hold-out rule.