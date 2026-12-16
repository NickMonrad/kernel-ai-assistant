# Router pattern catalogue

> **Status:** first catalogue, 16 Dec 2026 (#2623). Companion to [ADR-0023](../adr/0023-router-lead-frame-clause-pipeline.md)
> and the [router golden phrase table](router-golden-table.md). Owner review pending.

This catalogue names the real-world Kiwi and Australian phrasing patterns the quick-command router must handle. It
also says what the router should do with each. It is derived from the owner's hand-picked hold-out phrasings (#2623).
It is written against the **pattern**, never against a hold-out row. Every example below is fresh and illustrative. A
fix for a pattern is written against the rule here and against example rows the fixer adds to the **tuned** set. The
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

**Owner rulings** are dated. The 13 Dec 2026 rulings (D1–D8) are in ADR-0023. The 16 Dec 2026 rulings are recorded
here.

## Summary

| Pattern | Owned by | Issue |
|---|---|---|
| `pattern:signoff` | slot (value cleanup) + trailing stripping | #2639 |
| `pattern:daypart` | intent + slot (time parsing) | #2639 |
| `pattern:clock_idiom` | intent + slot (time parsing) | #2639 |
| `pattern:slang_noun` | intent (vocabulary) | #2639 |
| `pattern:colloquial_verb` | intent (vocabulary) | #2639 |
| `pattern:slot_boundary` | slot | #2639 |
| `pattern:list_alarms` | intent (a new intent is needed) | #2639 |

---

## pattern:signoff

### General rule

A courtesy or filler word trails the command. It carries no command content. It must not reach a slot value, an
item, a label or a contact name. It must not stop the command from routing.

### Word list

From the #2623 slang research, plus common NZ/AU forms:

- **Confirmed single words:** chur, cheers, ta, eh, yeah, mate, thanks, sorry, bro, cuz, aye, sweet as, no worries,
  all good.
- **Confirmed multi-word and trailing forms:** thanks heaps, cheers mate, ta mate, a trailing *please*, a trailing
  *um*.
- **Tag endings:** *then* and *or what* can end a command as fillers ("…set it, then", "…what time, or what").
- **Not a sign-off:** *yeah nah* / *nah yeah*. The last word signals the speaker's leaning, so it is
  context-dependent and unreliable to route. Do not treat it as a plain sign-off.
- **To confirm:** kapai / ka pai (good; often a closing courtesy, but also a standalone comment).

### Guard rule

Strip only a **final unbound** word. Never strip a word that follows *my*, *for* or *the*: "for my mate" is content,
not a sign-off. The guard keeps possessive and prepositional phrases intact.

### Expected router behaviour

The sign-off is stripped before the intent and slot steps run, or dropped from any slot value it would otherwise be
captured into. The command routes as if the sign-off were not there.

### Owner rulings

- **16 Dec 2026:** sign-offs are **dropped from slot values**. A trailing *eh*, *cheers* or *ta* is never part of a
  memory content, reminder item, list item or label.

### Pipeline step and issue

Owned by the **slot** step (value cleanup) and, for the stripping itself, **#2639**. ADR-0023 step 1 (#2632) strips
leading words only, so trailing sign-offs are not covered by the lead step today. Whether to extend the lead step to
trailing words is open (see [Still to confirm](#still-to-confirm)).

### Examples (fresh, not hold-out)

- `play some music cheers` → `play_media`, no *cheers* in any slot.
- `turn off the heater ta` → `smart_home_off{device: heater}`, no *ta* in any slot.

---

## pattern:daypart

### General rule

A day-part word places the command in a part of the day. It usually combines with a clock time or a day.

### Word list

- **Confirmed:** arvo, morning, afternoon, evening, tonight, midday, midnight, this evening, lunchtime, first thing,
  tea time, noon.
- **Note:** *arvo* is Australian but common in New Zealand casual speech. *brekkie* (breakfast) and *tea* (the
  evening meal) are meal nouns that imply a day-part; see `pattern:slang_noun`.

### Expected router behaviour

The day-part resolves to a time-of-day. *arvo* means **afternoon**. When a day-part follows a clock time, the hour is
kept and the day-part sets the half of the day: *three this arvo* is 15:00. The bare-hour rule must recognise *arvo*
as a day-part. It currently lists *morning*, *afternoon*, *evening* and *night* only, so *arvo* must join that list;
otherwise *three this arvo* is misread as a bare hour. A bare day-part with no hour asks for the time if the intent
needs one.

### Owner rulings

- **16 Dec 2026:** *"X this arvo"* **keeps the hour**, and *arvo* = **afternoon**. *Three this arvo* is 15:00, not a
  dropped hour.
- **16 Dec 2026:** calendar events **ask for a time** rather than guessing one. `create_calendar_event` has only
  `title` and `date` today, so this needs a `time` slot added to its contract (#2639).

### Pipeline step and issue

Owned by the **intent** and **slot** steps (time parsing). Issue **#2639**.

### Examples (fresh, not hold-out)

- `is it going to rain this afternoon` → `get_weather`, day-part *afternoon*.
- `what's the weather like tomorrow morning` → `get_weather`, day *tomorrow*, day-part *morning*.

---

## pattern:clock_idiom

### General rule

An idiomatic clock time instead of a digital one: *half \<hour\>*, *quarter past*, *quarter to*, *o'clock*, or a bare
hour.

### Word list

- **Confirmed:** half \<hour\> (*half four* = 4:30), half past \<hour\>, quarter past \<hour\>, quarter to \<hour\>,
  \<hour\> o'clock, and a bare hour.
- **Note:** in NZ/AU usage *half \<hour\>* means the named hour plus thirty minutes (*half four* = 4:30).

### Expected router behaviour

A word-form clock time with **no am/pm and no day-part** sets the `bare_time` slot and asks the `time_of_day` slot
("Morning or evening?"). The router does not guess am/pm. With am/pm or a day-part, the time resolves directly. A
day-part said with a day and no time is kept as `day_part` for the later time question. A bare hour is ambiguous, so
asking am/pm is correct behaviour, not a failure.

### Owner rulings

- **16 Dec 2026:** *half \<hour\>* (for example *half four*) is a **valid clock idiom**, not a parse failure.
- **16 Dec 2026:** asking **am/pm for a bare hour is correct** behaviour.

### Pipeline step and issue

Owned by the **intent** and **slot** steps (time parsing). Issue **#2639**.

### Examples (fresh, not hold-out)

- `set an alarm for half four` → `set_alarm`, `bare_time` `04:30`, asks `time_of_day`.
- `set an alarm for quarter past eight` → `set_alarm`, `bare_time` `08:15`, asks `time_of_day`.

---

## pattern:slang_noun

### General rule

A slang noun stands for an object, place or meal. The intent step must recognise the noun so the command routes to
the right intent and the noun lands in the right slot.

### Word list

From the #2623 slang research, plus common NZ/AU forms:

- **Confirmed:** chilly bin (NZ cooler; AU *esky*), esky, dairy (NZ corner shop), brekkie (breakfast), kai (food),
  tea (NZ evening meal), ute (NZ/AU pick-up), whānau (family), hui (meeting), smoko (work break), servo (service
  station), bottle-o (liquor store), brolly (umbrella), sunnies (sunglasses), barbie (barbecue), bach / crib (holiday
  home / house), lollies (sweets), snags (sausages), jersey (jumper), gumboots, chook (chicken), mozzie (mosquito).
- **Ambiguous — handle with care:**
  - *togs*: swimwear.
  - *dairy*: a shop, but also dairy products in a list item.
  - *Maccas* (McDonald's): could be a place (`navigate_to`) or an app (`open_app`).
  - *jandals* (flip-flops): **excluded from phrases** — collides with the assistant's name and wake word *Jandal*.
- **To confirm:** *smoko* (some sources narrow it to a cigarette break); *tea* (can be confused with "a cup of tea").

### Expected router behaviour

The noun is understood in context. A list item keeps the slang word verbatim. A place noun routes to `find_nearby`
with the noun as the `query`. A meal noun that implies a day-part is handled with `pattern:daypart`. Ambiguous nouns
are disambiguated by the surrounding words, never by dropping the command.

### Owner rulings

None specific beyond the general 16 Dec rulings. Ambiguity flags above come from the #2623 slang research.

### Pipeline step and issue

Owned by the **intent** step (vocabulary). Issue **#2639**.

### Examples (fresh, not hold-out)

- `is there a dairy near me` → `find_nearby{query: dairy}`.
- `find me the nearest servo` → `find_nearby{query: servo}`.

---

## pattern:colloquial_verb

### General rule

A colloquial verb or verb phrase replaces a standard command verb. The intent step maps the colloquial verb to the
right intent.

### Word list

**Maps to an intent:**

- chuck / pop / toss / stick / bung + *X on the list* → `add_to_list`.
- stick on (media) → `play_media`; *whack on* and *bung on* as play synonyms are to confirm.
- ring / give a bell / give a buzz → `make_call`.
- shoot / flick \<contact\> a text → `send_sms`.
- kill / shut off / turn off → turn off or cancel: `smart_home_off` for a device, `toggle_flashlight_off` for the
  torch, `toggle_dnd_off` for dnd, and `toggle_wifi` with the `state` slot set to `off` for wifi.
- crank up / crank down → `set_volume`.
- *chuck* is also a toggle verb: with a trailing *off* it turns a target off (a toggle with the state slot set to
  off), not only a list-add verb.

**Related colloquial forms** (no dedicated routing; vocabulary the intent step may meet): keen (eager), heaps (a
lot), chocka / chockers (full, packed), kapai / ka pai (good), suss (work out), reckon (think).

### Expected router behaviour

The colloquial verb maps to its standard intent. The colloquial wording does not change the slots.

### Owner rulings

None specific beyond the general 16 Dec rulings.

### Pipeline step and issue

Owned by the **intent** step (vocabulary). Issue **#2639**.

### Examples (fresh, not hold-out)

- `ring the plumber` → `make_call`, contact *plumber*.
- `shoot Leon a text` → `send_sms`, contact *Leon*.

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

The slot value stops where the content stops. A trailing sign-off is not part of the value. A time adjunct is not
part of a label. A message body runs to the end of the clause. A list name is bounded by the list-add shape.

### Owner rulings

- **16 Dec 2026:** sign-offs are **dropped from slot values** (see `pattern:signoff`).

### Pipeline step and issue

Owned by the **slot** step. Issue **#2639**.

### Examples (fresh, not hold-out)

- `turn on the garage lights cheers` → `smart_home_on{device: garage lights}`, no *cheers* in any slot.

---

## pattern:list_alarms

### General rule

The user references alarm **state** and expects the alarms that are set to be read back. This is a listing query, not
a set or cancel.

### Word list

Not a word list. The request shapes are alarm-state references: *which alarms*, *what alarms*, *read back my
alarms*, *what's set*.

### Expected router behaviour

The router should return the list of alarms currently set. **The router has no alarm-listing intent today** (there is
no `list_alarms` intent in `QuickIntentRouter`; `list_timers` exists for timers). So these rows are `decision` rows:
reported, not scored, and they do not appear in the pass-rate summary. A new alarm-listing intent is needed. The
proposed name is `list_alarms`, to match `list_timers` (see [Still to confirm](#still-to-confirm)).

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

1. **Birthdays and anniversaries go to `save_important_date`.** *"remember that \<someone\>'s birthday/anniversary is
   \<date\>"* is an exception to ADR-0023 frame 6 (remember-that → `save_memory`): it routes to `save_important_date`
   with the date. **Owner ruling, 16 Dec 2026.** Frame owned by #2636; the intent routing is #2639.
  - Fresh example: `remember that Ray and Ana's 10th anniversary is on the 4th of July` → `save_important_date`.
2. **Asking am/pm for a bare hour is correct.** A bare hour is ambiguous, so the router sets `bare_time` and asks the
   `time_of_day` slot. This is intended behaviour, not a failure. **Owner ruling, 16 Dec 2026.** See
   `pattern:clock_idiom`.
3. **"never X" negations go to the model.** A *"never \<do X\>"* preference is a frame-2 `Negation` verdict: a framed
   fall-through with no best guess, handed to the model, and the mutating command never runs. **Owner ruling, 16 Dec
   2026**, scoped to *"never \<do X\>"* preferences. ADR-0023 frame 2; #2634. The frame-2 exclusions are **not**
   negations: *"don't forget"*, *"don't let me forget"*, and a polite *"can't you…"*.
   - Fresh example: `never turn off the alarm` → framed fall-through `Negation`, no command runs.

## Still to confirm

Open questions with no tag or ruling yet. Each needs an owner or code answer before it becomes a pattern rule.

- **Who owns trailing sign-off stripping.** ADR-0023 step 1 (#2632) strips leading words only. Extend the lead step
  to trailing words (ADR amendment?), or handle it entirely in the slot step? Tracked under #2639 for now.
- **The alarm-listing intent name.** Proposed `list_alarms`, to match `list_timers`.
- **The calendar time slot.** `create_calendar_event` needs a `time` slot added to its contract (#2639).
- **mate / smoko / tea / kapai.** Confirm region and meaning: *mate* is universal; *smoko* may narrow to a cigarette
  break; *tea* is the evening meal; *kapai* = good.
- **Mid-utterance self-corrections.** *"no sorry…"*, *"I mean…"*. No tag yet.
- **Possessive "me" for "my".** *"grab me X"*. No tag yet.
- **Weather idioms.** *"what's it doing"*, *"scorcher"*. No tag yet.

## Sources

- #2623: the router golden phrase table issue, and the slang research behind the hold-out phrasings (25 terms, each
  with a region and a source).
- PR #2648: the owner hold-out phrasings and NZ/AU slang variants added to the table.
- [ADR-0023](../adr/0023-router-lead-frame-clause-pipeline.md): pipeline steps, frames and owner decisions D1–D8.
- [Router golden phrase table](router-golden-table.md) and its
  [README](../../core/skills/src/sharedTest/resources/router/README.md): row schema, tags and the hold-out rule.