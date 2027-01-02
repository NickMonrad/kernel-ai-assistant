# Router golden phrase table

`golden.jsonl` holds one router phrase per line, with the route it should give. Both runners read it:

- JVM: `RouterGoldenTableTest` (`:core:skills`): `./gradlew :core:skills:testDebugUnitTest --tests '*RouterGoldenTable*'`.
  It writes `core/skills/build/reports/router-golden/summary.json`.
- Device: `RouterGoldenTableDeviceTest` (`:app` androidTest), run with `am instrument` (see the spec).

The rules are in `RouterGolden.kt` (`parse`, `check`, `problem`) and are unit-tested by `RouterGoldenRulesTest`.
The spec is `docs/testing/router-golden-table.md`.

## Add a row

One JSON object per line, sorted by `id`. Use a stable dotted id (`<area>.<shape>.<case>`) and never reuse one.

```json
{"id":"lists.dont_forget_to.add_milk","phrase":"don't forget to add milk","expect":{"route":"intent","intent":"add_to_list","slots":{"item":"milk","list_name":"shopping list"}},"status":"pass","source":"owner","review":"reviewed","tags":["frame:dont_forget_to"]}
```

- `phrase` is exactly what the user says. Keep curly apostrophes.
- `source`: `router-test:<Class>`, `harness:<phase>:<case>`, `issue:<n>`, `review:<pr>` or `owner`.
- `review`: `seeded` (copied from a source, not read by a person) or `reviewed`.
- Unknown keys fail parsing, in the row and in `expect`. A typo is an error, not a silently ignored key.

## Fields

| Field | Meaning |
|---|---|
| `expect.route` | `intent`, `intent_or_slot`, `slot`, `classifier`, `fallthrough`, `not` or `clauses` (see below) |
| `expect.intent`, `expect.slots` | the intent, and slot values (trimmed, lower-cased); unlisted slots are not checked |
| `expect.missing` | `slot` only: the missing slot that `NeedsSlot` asks for |
| `expect.forbidden` | intents that must not be the result, on any route |
| `expect.allowed` | `fallthrough` only: intents that are also acceptable |
| `expect.frame` | the frame verdict; `null` asserts none. Fails until ADR PR 2a adds `FallThrough.frame` |
| `expect.bestGuess` | `null` asserts a fall-through with no best guess |
| `expect.clauses` | `clauses` only: one expectation per clause. Fails until ADR PR 6 |
| `status` | `pass` (must pass), `known_fail` (a measured failure), `decision` (not scored) |
| `issue` | required for `known_fail` |
| `observed` | required for `known_fail`: the result the router gave when recorded, e.g. `NeedsSlot(set_alarm, missing=time_of_day)` |
| `reason` | optional: why a row fails |
| `tags` | `frame:*`, `pattern:*`, `clause:multi`, `lead:*`, `caller:actions`, `direct`, `holdout`, `slang`, `region:nz`, `region:au`, `unpunctuated`, `probe:no_frame`, and others |
| `config` | optional; see below |

## Statuses and the gate

- `pass`: must route as expected. A failure, or a thrown error, fails the build.
- `known_fail`: must still fail, so a fix shows up as a ratchet failure (change it to `pass`). It fails the build only
  if it gets worse: its result changes from `observed` to a forbidden intent, to an error, or to a different intent
  (slot-only changes and fall-throughs stay green).
- `decision`: reported, not scored. Voice rows are `decision` until ADR PR 1 adds voice input (owner ruling, 16 Dec).
- Spy rule: a single-clause `frame:*` row fails if the router calls `classify()` at all.
- CI: `scripts/router_golden_gate.py` compares `golden.jsonl` with the PR base. Every status change except
  `known_fail` → `pass`, and every change to `expect`, `observed`, `phrase`, `config` or the tag set, must be named
  inside the PR body's `## Unrequested changes` section; a deleted row must be named there too. The section must
  exist while any change exists.

## Config

| Key | Values | Default |
|---|---|---|
| `classifier` | `spy` (never matches; records calls), `fake:<name>`, `real` (device only, reported, not gated) | `spy` |
| `clock` | ISO local date-time, the router's constructor clock | `2026-12-14T09:00:00` |
| `input` | `typed` or `voice` | `typed` |

## Direct commands

The `direct` tag marks single-clause direct commands: `intent` or `slot` route, no frame, clause, lead or
caller tag, and no framing word (remember, don't forget, remind me, note that, write down, need to, if,
when, should, can't you, text ... that, tell ... to). Tag the riskiest ones in particular: single-clause
direct commands with a time adjunct ("tomorrow at 9am", "7:30 a.m.", "for 10 minutes") or an "and"-joined
list item ("add bread and butter", "add eggs, milk, and bread") — those are the commands most likely to be
wrongly blocked. The runners report the direct rows that fall through as the headline number.

## Hold-out set

Rows tagged `holdout` are a fixed sample (about 20%) that no fix is tuned against. The runners report the hold-out
pass rate apart from the tuned pass rate. The sample is seeded: `random.Random(2631)`, and for each source prefix
in sorted order, `round(0.2 × rows)` of that prefix's scored rows, sampled from the id-sorted list. The selection
reproduces only against the table at 018fecda4; later table edits do not re-run it. New rows join by the same
seeded rule applied to the new rows alone: for each source prefix, `round(0.2 × new rows)` of that prefix's new
rows, sampled from the id-sorted list with a fresh `random.Random(2631)` for that prefix. Existing rows are never
re-sampled and no row leaves the set. Do not move rows into or out of it to change the rate.

**Rows seeded from sources the router is tuned against never join the hold-out** (#2647 H1). That covers every
`router-test:*` row: the router was tuned against those unit tests, and their phrases are in plain text in the test
sources, so a hold-out row from them would measure nothing. The importer never tags them, and the 281 that carried
the tag from the first import lost it. The hold-out is sampled per source prefix, so a future mixed import holds out
only from the prefixes that are not exempt.

The summary reports the **blind** hold-out rate first: the hold-out rows whose source is `owner`, `harness`, `review`
or `issue`. It then splits the hold-out pass rate by source prefix.

**Hold-out failure messages** (#2647 L1) print only the row id. A failing hold-out row never prints its phrase or the
result the router gave for it.

**The #2623 owner hold-out phrasings are always hold-out.** Every row this PR adds from the owner's hand-picked
phrasings is tagged `holdout` and is never used to tune the router; the older `source: owner` rows are not
retagged. A fix for an owner phrasing is written against the pattern catalogue (coming in a separate PR) and
against example rows the fixer writes into the tuned set; the fixer must not read or copy hold-out rows.

## Pattern, slang and region tags

`pattern:*` tags mark the real-world phrasing pattern a row exercises; a row can carry several. The JVM run prints
the pass rate per pattern, split tuned vs hold-out. The full catalogue and expected behaviour are in
[router-patterns.md](../../../../../../docs/testing/router-patterns.md); the tags in use are:

| Tag | Pattern |
|---|---|
| `pattern:signoff` | a trailing sign-off or courtesy word (chur, cheers, ta, eh, yeah, mate, thanks, …) |
| `pattern:daypart` | a day-part word (arvo, morning, afternoon, …) |
| `pattern:alarm_times` | two or three plain times in one alarm request ("set an alarm for 7am and 8pm") are one alarm each (#2726) |
| `pattern:date_no_year` | a reminder or an alarm for a date without a year ("5 March", "1/3", "the 20th") is set for the next such date, or for none (#2826) |
| `pattern:clock_as_said` | a clock that was read as another time ("at 2030", "12 in the morning", "8pm or 9pm", "every Friday at 8pm") is read as said, or asked (#2826, #3047, #3012) |
| `pattern:clock_idiom` | an idiomatic clock time (half six, half seven, …) |
| `pattern:slang_noun` | a slang noun (chilly bin, esky, togs, dairy, ute, brolly, …) |
| `pattern:item_time` | a time at the end of a reminder that belongs to something in the item ("the shop shuts at 5:30") is asked about (#3035) |
| `pattern:colloquial_verb` | a colloquial verb (chuck, pop to, ring, buzz, stick on, …) |
| `pattern:slot_boundary` | the expected slot value tests where the slot ends (a trailing sign-off dropped, label vs time, message body, list name) |
| `pattern:later` | a command with a condition that is not here yet ("after lunch", "before bed"): it is asked about, not run (#2703) |
| `pattern:list_alarms` | the user asks which alarms are set, or whether one is, and they are read back (#2658); older rows are `decision` rows |
| `pattern:clock_question` | a question about a running timer is answered from the timers (#3195) |
| `pattern:about_clock` | a question, a refusal or a report about an alarm or a timer ("I don't need an alarm for 6am") sets nothing, and a loose request still sets one (#3416) |
| `pattern:days_ahead` | a day counted from today ("the day after tomorrow", "in two days") |
| `pattern:calendar_day` | a calendar question about a named day ("on Wednesday", "for the 3rd") |
| `pattern:lead_in` | the command's own words ("me", "back", "at 6", "right now", "up") stay out of its value, and an ordinary sentence that opens with them runs nothing (#3024) |
| `pattern:closing_punctuation` | a short request ("Set an alarm.", "Can you make a list?") routes the same with and without its full stop or question mark; a real question about it does not run (#3295) |
| `pattern:timer_length` | a timer's length as people say it or as it is heard ("17 mine timer", "an hour thirty") is used; an unclear one is asked (#3347, #3368) |
| `pattern:split_meridiem` | a clock that is written in pieces ("9 p m", "7 30" in an event) is one clock (#3369) |
| `pattern:play_as_chat` | a sentence that says what a person plays ("I play netball on Tuesdays") plays nothing; a request with an instrument or a person in it still plays (#2938) |
| `pattern:weather_remark` | a remark about the weather ("we had great weather in Nelson") shows no weather; a question or request beside it does (#2938) |

A slang variant of a phrase is tagged `slang` plus `region:nz` or `region:au` (the region the slang term belongs
to). It is a hold-out row like its parent.

## Route kind `intent_or_slot`

`intent_or_slot` passes when the router returns the intent as either `RegexMatch` or `NeedsSlot`, with the slots
checked on whichever result arrives. The exporter uses it for a source that accepts both: a helper whose `when`
routes both results (`intentOf`, `intentName`), or a `when` block with both branches (#2647 M1). A row that must
be a `RegexMatch` stays `intent`; a row that must be a `NeedsSlot` stays `slot`.

## Sources

- **Router unit tests** (`router-test:*`, 1,455 rows): `scripts/export_router_test_phrases.py` reads the `:core:skills`
  router tests statically and writes every `route()` assertion it can read with confidence. The importer,
  `scripts/import_router_test_phrases.py`, merges them into this table from the main branch's table. Rows it cannot
  confirm are listed in `scripts/router_test_phrase_exclusions.txt` (13 rows, all of them failing on the router). The
  export's fixture tests: `python3 scripts/test_export_router_test_phrases.py`.
- **Follow-up #2688:** the exporter still misses some assertions (multi-line and sequential assertions it attributes to
  the wrong call). Closing that gap comes back to the exclusions file.
- **Unit tests are kept.** Phrases that are not covered by golden rows keep their unit test files, and no test file
  may be retired yet.
- **Other sources:** the ADB harness, issues and reviews, and owner rulings, as described in the spec
  (`docs/testing/router-golden-table.md`, "Sources and seeding").

## Output

The JVM run prints, and `summary.json` holds: pass and known_fail counts, the gate line
`golden: X/Y (R%), +fixed -regressed`, the fall-through count and rate, the direct-command fall-through count
and rate, the hold-out and tuned pass rates, and the changed rows. The device run logs the same numbers under
the `RouterGolden` tag.
