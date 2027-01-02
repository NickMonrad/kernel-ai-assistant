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
| `pattern:signoff` | lead (trailing stripping) + slot (value cleanup) | #2632 |
| `pattern:daypart` | intent + slot (time parsing) | #2639 |
| `pattern:clock_idiom` | intent + slot (time parsing) | #2639 |
| `pattern:slang_noun` | intent (vocabulary) | #2639 |
| `pattern:colloquial_verb` | intent (vocabulary) | #2639 |
| `pattern:slot_boundary` | slot | #2639 |
| `pattern:list_alarms` | intent (`ClockQuestion`) | #2658 |
| `pattern:self_correction` | clause + slot | #2639 |
| `pattern:me_for_my` | slot | #2639 |
| `pattern:weather_idiom` | intent | #2639 |

---

## pattern:signoff

### General rule

A courtesy or filler word trails the command. It carries no command content. It must not reach a slot value, an
item, a label or a contact name. It must not stop the command from routing.

### Word list

From the #2623 slang research, plus common NZ/AU forms:

- **Confirmed single words:** chur, cheers, ta, eh, yeah, mate, thanks, sorry, bro, cuz, aye, sweet as, no worries,
  all good, kapai / ka pai (good).
- **Confirmed multi-word and trailing forms:** thanks heaps, cheers mate, ta mate, a trailing *please*, a trailing
  *um*.
- **Tag endings:** *then* and *or what* can end a command as fillers ("…set it, then", "…what time, or what").
- **Not a sign-off:** *yeah nah* / *nah yeah*. The last word signals the speaker's leaning, so it is
  context-dependent and unreliable to route. Do not treat it as a plain sign-off.

### Guard rule

Strip only a **final unbound** word. Never strip a word that follows *my*, *for* or *the*: "for my mate" is content,
not a sign-off. The guard keeps possessive and prepositional phrases intact.

### Expected router behaviour

The sign-off is stripped before the intent and slot steps run, or dropped from any slot value it would otherwise be
captured into. The command routes as if the sign-off were not there.

### Owner rulings

- **16 Dec 2026:** sign-offs are **dropped from slot values**. A trailing *eh*, *cheers* or *ta* is never part of a
  memory content, reminder item, list item or label.
- **16 Dec 2026:** *mate* is a filler and is stripped like a sign-off. *kapai* / *ka pai* means **good**; confirmed.

### Pipeline step and issue

Owned by the **lead** step: ADR-0023 step 1 (#2632) is extended to strip trailing filler and sign-offs too (owner
ruling, 16 Dec 2026; see the ADR-0023 amendment). The **slot** step still drops a sign-off from a slot value it would
otherwise be captured into (#2639).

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
- **16 Dec 2026:** calendar events **ask for a time** rather than guessing one. `create_calendar_event` gets a `time`
  slot added to its contract (#2639) — owner confirmed, 16 Dec 2026.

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

A word-form clock time with **no am/pm and no day-part** is read by the calendar's rule: 1 to 7 is pm, 8 to 11 is am,
and 12 is noon. This applies to reminders with a named day and to reminders with no day. "Remind me tomorrow at 2" is
14:00, "remind me on Friday at 9" is 09:00, "quarter to 1" is 12:45. With no day, a time that has already passed moves to
tomorrow. An explicit am or pm always wins. A reminder with a bare hour is never asked about. Only "tonight at 1 to 4"
and "this evening at 1 to 4" on another day still ask. set_alarm keeps its own question ("set an alarm for 6" asks
for the time of day). A day-part said with a day and no time is kept as `day_part` for the later time question.

### Owner rulings

- **16 Dec 2026:** *half \<hour\>* (for example *half four*) is a **valid clock idiom**, not a parse failure.
- **16 Dec 2026:** asking **am/pm for a bare hour is correct** behaviour (for set_alarm and the cases above).
- **17 Dec 2026 (#2615):** a reminder with a bare hour uses the **calendar's rule** (1 to 7 pm, 8 to 11 am, 12 noon),
  with a named day or with no day. With no day, a passed time moves to tomorrow. Explicit am or pm wins.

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
  tea (the evening meal when it is about food or time; a drink otherwise), ute (NZ/AU pick-up), whānau (family),
  hui (meeting), smoko (a short work break, morning or afternoon tea; not the lunch break), servo (service station),
  bottle-o (liquor store), brolly (umbrella), sunnies (sunglasses), barbie (barbecue), bach / crib (holiday home /
  house), lollies (sweets), snags (sausages), jersey (jumper), gumboots, chook (chicken), mozzie (mosquito).
- **Ambiguous — handle with care:**
  - *togs*: swimwear.
  - *dairy*: a shop, but also dairy products in a list item.
  - *Maccas* (McDonald's): could be a place (`navigate_to`) or an app (`open_app`).
  - *jandals* (flip-flops): **excluded from phrases** — collides with the assistant's name and wake word *Jandal*.

### Expected router behaviour

The noun is understood in context. A list item keeps the slang word verbatim. A place noun routes to `find_nearby`
with the noun as the `query`. A meal noun that implies a day-part is handled with `pattern:daypart`. Ambiguous nouns
are disambiguated by the surrounding words, never by dropping the command.

### Owner rulings

- **16 Dec 2026:** *smoko* is a short work break (morning or afternoon tea), **not** the lunch break. *tea* is the
  evening meal when it is about food or time, and a drink otherwise. Both confirmed.

Ambiguity flags above come from the #2623 slang research.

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

`list_alarms` (#2658), read by `ClockQuestion` when the question is the whole clause. Its slots say which alarm is meant:
`old_time`, `old_day` (also `weekend`), `old_day_part`, `next_part` (the next morning), `label`, `next`. `ask: yes_no`
makes the answer open with a yes or a no. Any other sentence that is plainly a question, a refusal or a report about an
alarm ("skip the alarm for 6am", "my alarm for 6am didn't go off") sets nothing: it goes to the model
(`AskedForClock`, #3416). A refusal of their own alarm or timer asks whether to cancel it: see `ask_to_cancel` below. A sentence that is none of these keeps what the patterns give it, so a loose request ("shall I
set an alarm for 6am") still sets one. Without a time ("my alarm didn't go off") the patterns find nothing; such a message
gets its frame when it says nothing else, so the model can't set one either. "I don't need my alarm tomorrow" has none, as the
model may have to cancel that one. Older rows with this tag are `decision`
rows from before the intent existed: reported, not scored.

### Owner rulings

- The owner's note on the alarm-listing phrasings: the expected behaviour is to **tell the user which alarms are
  set**.
- **16 Dec 2026:** the alarm-listing intent is named `list_alarms` (matches `list_timers`).

### Pipeline step and issue

Owned by the **intent** step. Issue **#2658**.

### Examples (fresh, not hold-out)

- `which alarms do I have` → `list_alarms`.
- `did I set an alarm for 6am` → `list_alarms{ask: yes_no, old_time: 6:00}`.
- `I don't need an alarm for 6am` → `ask_to_cancel{kind: alarm, old_time: 6:00}`.

### Refusals: `ask_to_cancel` (#3421)

"I don't need", "don't want", "won't need", "don't worry about", "don't bother with" and "no need for" an alarm or a timer are read
by `ClockRefusal`, when that is the whole message or stands beside plain statements ("I'm on holiday, I don't need my 6am alarm").
Nothing is cancelled: one that matches gets "You have an alarm for 6:00 am tomorrow. Shall I cancel it?", several get "Which one
should I cancel: …?", none gets "OK, there's no alarm for 6:00 am in Jandal.". Only a clear yes within two minutes, while the
question is Jandal's last message, cancels that one by its id, when it is still on and unchanged. With another request beside it
("… set one for 7") the message goes where it went before. Not about one of their alarms: "I don't need an alarm to wake up",
"another alarm", "a smoke alarm", "an alarm clock", "don't worry about it".

The reply is read by `CancelClockQuestion` and `ClockChoice`, before the router. A name, a time, a length or a place counts only when
it is the whole reply ("just the first one", "yes cancel the 6am alarm"), and "both" or "all of them" means the ones in the question.
"Keep the gym one", "no cancel it", "ok thanks" and other short replies that the router does not know ask again, twice at most, and then
Jandal says that the alarm is still on. A request that the router knows, or a cancel of another one, drops the question. When in doubt
it asks; it never cancels. When the dropped reply could seem to answer it ("yes and set one for 7", "make it 7"), Jandal first says that
the alarm is still on. A lone "yes" that the model takes for a cancel without a name opens this same question.

A day never cancels an alarm that repeats. "I don't need my alarm tomorrow" asks "Shall I skip it just for tomorrow?", and "just cancel
tomorrow's alarm" skips that ring and leaves the alarm on. "Skip it" is a yes to that question and a no to "Shall I cancel it?".
"Not just tomorrow" and "no, delete it" ask whether to cancel it for all days. The app can skip only the next ring, and not a snoozed one. For another day
it says "I can't skip just that day" and asks whether to cancel it for all days, or leaves it on when the day was in the reply.

- **2 January 2027 (owner):** ask before it is cancelled, since a misheard sentence could make someone oversleep.

---

## pattern:self_correction

### General rule

The speaker corrects a value they just said, mid-utterance. The correction replaces the earlier value: the **last
value wins**.

### Word list

Not a word list. The correction shapes are *no sorry …*, *I mean …* and *actually …* said mid-utterance, followed by
the corrected value.

### Expected router behaviour

The clause and slot steps take the last stated value and drop the earlier one. The command routes with the corrected
value only.

### Owner rulings

- **16 Dec 2026:** mid-utterance self-corrections are handled by the clause and slot steps; the last value wins.
  Issue #2639.

### Pipeline step and issue

Owned by the **clause** and **slot** steps. Issue **#2639**.

### Examples (fresh, not hold-out)

- `set an alarm for 6 no sorry 7` → `set_alarm`, time **07:00**; the *6* is dropped.
- `set a timer for ten minutes actually make it fifteen` → `set_timer`, duration **15 minutes**.

---

## pattern:me_for_my

### General rule

*me* is read as *my* when a noun follows it. It is not read as *my* when *me* is the object of the verb.

### Word list

Not a word list. The shape is *me* + noun (*me keys*, *me phone*). The object shapes are *remind me*, *call me* and
similar, where *me* is the indirect object.

### Expected router behaviour

The slot step reads *me X* as *my X* when a noun follows, so the possessive lands in the slot. When *me* is the
object of the verb, it stays the object and no possessive reading applies.

### Owner rulings

- **16 Dec 2026:** *me* is read as *my* when a noun follows; not when *me* is an object. Issue #2639.

### Pipeline step and issue

Owned by the **slot** step. Issue **#2639**.

### Examples (fresh, not hold-out)

- `where's me keys` → *me keys* reads as *my keys*; a possessive reading, not the object *me*.
- `remind me to water the plants` → *me* stays the object of *remind*; no possessive reading.

---

## pattern:weather_idiom

### General rule

An idiomatic weather question routes to `get_weather`, like a plain weather question.

### Word list

The idioms are *scorcher* (a very hot day), *bucketing down* (raining hard), and shapes like *what's it doing
outside*.

### Expected router behaviour

The intent step recognises the idiom and routes to `get_weather`. The wording does not change the slots.

### Owner rulings

- **16 Dec 2026:** weather idioms route to `get_weather`: *scorcher* (a hot day), *bucketing down* (heavy rain), and
  *what's it doing* + a place or time. Issue #2639.

### Pipeline step and issue

Owned by the **intent** step. Issue **#2639**.

### Examples (fresh, not hold-out)

- `is it going to pour later` → `get_weather`.
- `looks like rain out there` → `get_weather`.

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

## Sources

- #2623: the router golden phrase table issue, and the slang research behind the hold-out phrasings (25 terms, each
  with a region and a source).
- PR #2648: the owner hold-out phrasings and NZ/AU slang variants added to the table.
- [ADR-0023](../adr/0023-router-lead-frame-clause-pipeline.md): pipeline steps, frames and owner decisions D1–D8.
- [Router golden phrase table](router-golden-table.md) and its
  [README](../../core/skills/src/sharedTest/resources/router/README.md): row schema, tags and the hold-out rule.