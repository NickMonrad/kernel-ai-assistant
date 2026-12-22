# Router golden phrase table

> **Status:** proposed with [ADR-0023](../adr/0023-router-lead-frame-clause-pipeline.md) (#2623). PR 0 of the ADR's
> migration adds the table, both runners and the baseline.

One table of phrases, each with the route and slots it should give, measures the quick-command router. The JVM run
gates every PR in CI. The phone run checks the same rows under Android's ICU regex engine (#1968). The real-world
Kiwi and Australian phrasing patterns behind the `pattern:*` tags are catalogued in
[router-patterns.md](router-patterns.md).

## Changes after the #2625 review (13 Dec 2026)

PR 0 must pick these up:

1. `config` is an object, `{"classifier": …, "clock": …}`, not a string. See "Router configuration".
2. Every row runs with a pinned clock by default. PR 0 routes the router's two clock bypasses through the constructor
   clock:
   - `LocalDate.now()` in `resolveDate` (`QuickIntentRouter.kt`, about line 6890);
   - the `Clock.systemDefaultZone()` default of `extractCalendarHints` (about line 6496).
3. The default classifier is a **spy**. It never matches, and it records calls. A row tagged `frame:*` fails if
   `classify()` was called. A real-classifier device run is optional, and reports without gating.
4. Seeding: one row per (phrase, config). Conflicts are resolved before seeding. Seeded rows assert only what their
   source asserted, and carry `"review": "seeded"` until a person reviews them.
5. Context-dependent routes are out of scope for v1 (see "Scope"). `context` is a reserved field: the runner rejects
   a row that sets it.
6. Caller preparation: rows run through `route()` only. Phrasings that only Actions' `normalizeVoiceCommand` fixes
   are tagged `caller:actions` and stay `known_fail` until ADR PR 1 moves that preparation into the lead step.
7. New expectation fields: `expect.frame` (the frame verdict) and the route kind `clauses` (joined requests).
8. The device runner catches errors per row, `PatternSyntaxException` included, and reports them as that row's
   failure.

Second round (re-review of 3a6085339):

9. **The spy rule is per clause.** The spy records each `classify()` argument. A `frame:*` row fails only if an
   argument equals the text of a clause that was framed. A direct clause in the same row may still reach the
   classifier.
10. **New `config.input` key:** `"typed"` (the default) or `"voice"`.
    - Voice rows exercise Actions' voice preparation once ADR PR 1 moves it into the lead step.
    - Until then, voice rows are `decision` rows tagged `caller:actions` (owner ruling, 16 Dec; round 5 below).
    - A typed row must never be affected by a voice rewrite.
11. **New rows** for the second round, in the last group of "Owner-ruled and review rows".

Third round (re-review of cadf72cc6):

12. **Spy and payload reading.** The router reads some payloads (frame 7's rule 1, D7, frame 5's clock check), and
    that reading is regex-only. A row fails if any recorded `classify()` argument equals a payload text that was read,
    as well as a framed clause's text.
13. **Rows changed.** "tell me a joke and then remind me to cancel the alarm" now expects two clauses (see the
    table), not `UnsafeClauses`.
14. **New rows** for the third round, in a new "Third round" group.

Round 4 (approval notes on 417565548):

15. **Rows changed:**
    - "remember to tell Sarah to set an alarm for 6" now pins slot `add_reminder{item: tell Sarah to set an alarm for
      6}`, missing `time`.
    - "don't forget to check whether I set an alarm for 7" now pins the to-do item text.
16. **New rows:**
    - "remind me to tell Sarah to set an alarm for 6";
    - "add the dentist on Friday, and set an alarm on my phone";
    - "remind me to pick up the kids, then call mum".

## Review round 5 (#2631, PR #2627, owner rulings 16 Dec)

17. **send_sms payload key is `message`** (H3). The spec's send_sms rows say `message:`, not `body:`.
18. **Voice rows are `decision` rows** until ADR PR 1 adds voice input. They are not scored, not in the gate and
    not in the ratchet (owner ruling, 16 Dec; M4). `caller:actions` marks them.
19. **Unpunctuated twins** (H1b). Every row whose phrase has a comma, a semicolon or "then" gets a `.unpunct` twin with
    the punctuation removed. With no punctuation, "then" inside a reminder or payload frame stays one item, and "and"
    after "remember to" splits like the comma form (owner ruling D1, 16 Dec). A joined request whose join the ruling
    does not settle is a `known_fail` row pending owner ruling.
20. **Fall-through and direct rows** (H1c, H1d). The runners report the fall-through count and rate. Plain direct
    commands carry the `direct` tag; the runners report the direct rows that fall through.
21. **Hold-out set** (H1a). `holdout` tags about 20% of scored rows, seeded (see README). Rows seeded from
    `router-test:*` never join it (#2647 H1): the router was tuned against those tests.
22. **Gate.** A known_fail row fails only when it gets worse than its recorded `observed` result. The M5 CI gate
    compares `golden.jsonl` with the PR base.

## File

- **Location:** `core/skills/src/sharedTest/resources/router/golden.jsonl`.
  - Registered as a test resource of `:core:skills`: `sourceSets.test.resources.srcDir`.
  - Registered as androidTest assets of `:app`: `sourceSets.androidTest.assets.srcDir`.
  - One file, read by both runners.
- **Format:** JSON Lines. Each line is one row, so a diff shows exactly which rows changed. Keep rows sorted by
  `id`.

```json
{"id":"remind.time_first.5pm_call_mum","phrase":"set a reminder for 5pm to call mum","expect":{"route":"intent","intent":"add_reminder","slots":{"item":"call mum","time":"17:00"}},"status":"known_fail","issue":2615,"source":"issue:2615","review":"reviewed","tags":["frame:remind"]}
{"id":"frame.remember_that.alarm_statement","phrase":"remember that I set an alarm for 7","expect":{"route":"intent","intent":"save_memory","slots":{"content":"I set an alarm for 7"}},"status":"known_fail","issue":2622,"source":"issue:2622","review":"reviewed","tags":["frame:remember_that"]}
{"id":"frame.negation.cancel_alarm","phrase":"don't cancel the alarm","expect":{"route":"fallthrough","frame":"Negation","bestGuess":null,"forbidden":["cancel_alarm"]},"status":"known_fail","issue":2623,"source":"router-test:QuickIntentRouterNegatedActionTest","review":"reviewed","tags":["frame:negation"]}
```

### Fields

| Field | Required | Meaning |
|---|---|---|
| `id` | yes | Stable, unique, dotted: `<area>.<shape>.<case>`. Never reused. |
| `phrase` | yes | Exactly what the user says or types, curly apostrophes and greetings included. |
| `expect.route` | yes | One of the route kinds below. |
| `expect.intent` | for `intent`, `slot`, `classifier` | The intent name. |
| `expect.slots` | no | The slots that must match. Values are compared after trimming and lower-casing. Slots not listed are not checked. |
| `expect.missing` | for `slot` | The missing slot that `NeedsSlot` asks for. |
| `expect.forbidden` | for `not` | Intents that must not be the result. |
| `expect.allowed` | no | For `fallthrough`: intents that are also acceptable (the harness's `allowed_intents`). |
| `expect.frame` | no | The frame verdict on a `FallThrough`: `Negation`, `Statement`, `Question`, `Message`, `Conditional` or `UnsafeClauses`. `"frame": null` asserts that there is no verdict. Until ADR PR 2a adds `FallThrough.frame`, a row that asserts a verdict fails. |
| `expect.bestGuess` | no | `null` asserts that a fall-through carries no best guess. |
| `expect.clauses` | for `clauses` | An ordered list of `expect` objects, one per clause. |
| `expect.handOff` | no | `true` when the model must also answer beside the clauses ("remember X. I've fallen.", #2956). A hand-off the row does not name fails it. |
| `status` | yes | `pass`: must pass. `known_fail`: a measured failure with an issue. `decision`: waits for an owner ruling; not scored. |
| `review` | yes | `seeded` (copied from a source, not yet read by a person) or `reviewed`. |
| `source` | yes | Where the row came from: `router-test:<Class>`, `harness:<phase>:<case id>`, `issue:<n>`, `review:<pr>`, `owner`. |
| `issue` | for `known_fail` | The issue that tracks the failure. |
| `tags` | no | `frame:<name>`, `clause:multi`, `lead:<kind>`, `intent:<name>`, `caller:actions`, `ICU`, `te-reo`. |
| `config` | no | The router configuration. Leave it out for the default. See below. |
| `context` | reserved | Not supported in v1. The runner rejects a row that sets it. |

### Route kinds

| Kind | Passes when the router returns |
|---|---|
| `intent` | `RegexMatch` with this intent and slots |
| `intent_or_slot` | `RegexMatch` or `NeedsSlot` with this intent; the slots are checked on whichever result comes (#2647 M1) |
| `slot` | `NeedsSlot` with this intent, slots and missing slot |
| `classifier` | `ClassifierMatch` with this intent (only with a `fake:<name>` classifier) |
| `fallthrough` | `FallThrough`, or an intent listed in `allowed`; plus `frame` and `bestGuess` when given |
| `not` | anything except the `forbidden` intents |
| `clauses` | one result per clause, each matching its entry in `clauses`. This kind fails until ADR PR 6 adds the clause result. |

### Router configuration

`config` is an object. Each key has a default, so most rows leave `config` out:

| Key | Values | Default |
|---|---|---|
| `classifier` | `"spy"`: never matches, and records every `classify()` call. `"fake:<name>"`: a named test classifier defined in the runner. `"real"`: the MiniLM model, device runner only, reported but not gated. | `"spy"` |
| `clock` | An ISO local date-time, passed as the router's constructor clock | `"2026-12-14T09:00:00"` (a Monday) |
| `input` | `"typed"` or `"voice"`, passed as the router's `inputMode` once ADR PR 1 adds it | `"typed"` |

**Spy rule.** The spy records the argument of every `classify()` call. A row tagged `frame:*` fails if any recorded
argument equals:

- the text of a clause that the router framed, after that clause's leads are stripped;
- or a payload text that the router read (frame 7's rule 1, D7, or frame 5's clock check).

The classifier must never see a framed clause or a payload. A direct clause in the same input may reach it.

### Scope

The table routes one text at a time through `route()`, with no conversation state. These routes depend on context,
so they are **out of scope for v1** and keep their own tests:

- a pending slot reply;
- the place "did you mean" follow-up;
- the forget-memory choice;
- the anaphoric save ("save that", "add that");
- `StoredValueRecall` (#968);
- the pronunciation route.

A later version can add a `context` object. Until then, the runner rejects rows that set it.

### Caller preparation

Rows run through `route()`, the same text that chat and the widget pass. Actions runs `normalizeVoiceCommand` on
voice input only (`ActionsViewModel` 1812). ADR PR 1 moves that preparation into the lead step, behind an input mode.

- Rows that need it set `"config": {"input": "voice"}`, and are tagged `caller:actions`.
- They are `decision` rows (unscored) until PR 1.
- A typed row with the same phrase checks that the voice rewrites don't leak into typed input.

## Runners

- **JVM:** `RouterGoldenTableTest` in `:core:skills`, a JUnit 5 `@TestFactory`.
  - It makes one dynamic test per row, named by `id`.
  - `pass` rows must pass.
  - `known_fail` rows are reported, and they fail the run if they now pass, until the status is changed (a ratchet).
  - `decision` rows are reported only.
  - It writes `build/reports/router-golden/summary.json`, with:
    - the pass count and rate, overall and per `source`, `tags` value and `review` value;
    - the list of changed rows;
    - the elapsed time per row.
  - Command: `./gradlew :core:skills:testDebugUnitTest --tests '*RouterGoldenTable*'`.
- **Device:** `RouterGoldenTableDeviceTest` in `app/src/androidTest`.
  - It reads the same file from the test assets and applies the same rules.
  - It catches any error per row, `PatternSyntaxException` included, and records it as that row's failure. One bad
    regex doesn't stop the run.
  - It logs the summary to logcat under the `RouterGolden` tag, with the time per row.
  - An optional second pass with `classifier: "real"` reports only.
  - Run it with `am instrument`, never a Gradle connected task (see `.docs/agents/validation.md`):

```bash
adb -s "$SERIAL" shell am instrument -w \
  -e class com.kernel.ai.RouterGoldenTableDeviceTest \
  ai.jandal.assistant.debug.test/com.kernel.ai.debug.inflect.InflectSpikeAndroidJUnitRunner
```

  Pass means `OK (N tests)`. Any regex change to the router needs this run on the S21 or S23U, with the serial and the
  summary in the PR evidence.

## CI gate

- The JVM runner runs in the existing unit-test job.
- **No passing row may regress.** A PR fails if any row with status `pass` fails.
- **Ratchet.** A PR fails if a `known_fail` row passes and its status is still `known_fail`. The PR must change it
  to `pass`, so progress is recorded.
- **Guard deletion.** A PR that deletes a guard names at least one row that fails on today's router with that guard
  disabled (ADR-0023, Migration).
- **Changed expectations.** A PR that changes a row's `expect`, or deletes a row, must say so under "Unrequested
  changes", or link the issue or owner decision that changed it.
- **Summary line.** The PR body quotes it: `golden: <pass>/<scored> (<rate>%), +<fixed> -<regressed>`.

## Sources and seeding

**Seeding rules:**

- One row per (phrase, config).
- If a phrase gives different results under different configurations, it gets one row per configuration. If two
  sources disagree on the same (phrase, config), the conflict is resolved, and the resolution noted, before either
  row is added.
- A seeded row asserts only what its source asserted. A router test that checks only the intent gives a row with no
  `slots`.
- Seeded rows carry `"review": "seeded"`. Reviewed rows carry `"review": "reviewed"`.

**Sources:**

1. **Router tests.** A one-off export records every `route()` call that the `:core:skills` unit tests make, with the
   result. On 13 Dec that was 4,847 calls: 2,631 unique phrases from 101 test classes.
   - The suite asserts these results, so the rows start as `pass`.
   - 69 phrases give different results under a fake classifier or a fixed clock. They become one row per
     configuration.
   - Per-fix test files can be retired once their phrases are rows.
2. **ADB harness.** Every case in `scripts/adb_harness/cases.py` except the `__orchtest:` debug overrides:
   - `expect_intent` maps to `intent` or `slot`;
   - `expect_llm_fallthrough`, `forbidden_intents` and `allowed_intents` map to `fallthrough` or `not`;
   - `xfail` maps to `known_fail`.
3. **Issues and reviews.** #2615, #2617, #2619, #2620, #2622, and the frame and clause phrases from the reviews of
   #2582, #2607 / #2614, #2610 / #2613 and #2625.
4. **New bugs.** Every routing bug report adds a row before its fix.

### Status of the #2647 import

The router-test rows come from two scripts, both in `scripts/`:

- `export_router_test_phrases.py` parses the `:core:skills` router tests statically and writes every `route()`
  assertion it can read with confidence. It recognises `assertTrue(x is NeedsSlot / RegexMatch / FallThrough)` and
  casts (`x as NeedsSlot`), reads a lenient helper or a `when` that accepts both results as `intent_or_slot`, ignores
  `assertFalse` (it asserts the opposite), and attributes each assertion to the route() call whose result variable it
  names. It skipped 447 of 1,602 assertions. Its fixture tests are `test_export_router_test_phrases.py`, run with
  `python3 scripts/test_export_router_test_phrases.py`.
- `import_router_test_phrases.py` merges the export into the table from the main branch's table. It keeps every existing
  row byte-for-byte, writes one `pass` row per (phrase, config), and never holds out a `router-test` row. A rerun from
  the same base and export gives a byte-identical table. `--exclude-ids scripts/router_test_phrase_exclusions.txt`
  leaves out 13 rows that the router fails and the export cannot confirm against its source test. Those rows are
  follow-up #2688 (the exporter's coverage gap).

Counts on the PR head: 1,455 new `router-test` rows (966 `intent`, 133 `slot`, 102 `intent_or_slot`, 253
`fallthrough`, 1 `not`); 57 phrases already in the table were kept; 15 phrase/config groups merged several assertions;
7 conflicts kept the existing row. The table grows from 457 to 1,912 rows. Base rows are unchanged, and
`scripts/router_golden_gate.py` against main reports no unnamed change. The 42 exclusions of the first import were
re-checked: 30 now hold and are imported, and 12 still fail and stay excluded; one new row also fails and is excluded.

The runner's summary on the PR head: 1,768 of 1,910 scored rows pass (92.6%), 142 known_fail, 2 decision. The
fall-through rate is 18.5% (354 of 1,910), and 34 of 272 direct rows fall through. The blind hold-out pass rate
(owner, harness, review, issue) is 103 of 174 (59.2%). The tuned pass rate is 1,665 of 1,736 (95.9%).

### Owner-ruled and review rows (13 Dec 2026)

These come from the owner rulings D1–D8 and the #2625 review (ADR-0023, "Owner decisions"). PR 0 adds them with
`"source": "owner"` or `"source": "review:2625"` and `"review": "reviewed"`. It sets each status from its measured
result on main: rows that already pass are `pass`, and the rest are `known_fail` against #2623.

**"Don't forget to" / "remember to" (D2):**

| Phrase | Expected |
|---|---|
| don't forget to call mum | `add_to_list{item: call mum, list_name: to-do list}` |
| remember to call mum | `add_to_list{item: call mum, list_name: to-do list}` |
| don't forget to call mum at 5 | `add_reminder{item: call mum, time: 17:00}` |
| remember to call mum at 5 | `add_reminder{item: call mum, time: 17:00}` |
| don't forget to buy milk | `add_to_list{item: milk, list_name: shopping list}` |
| remember to buy milk | `add_to_list{item: milk, list_name: shopping list}` |
| don't forget to add milk | `add_to_list{item: milk, list_name: shopping list}` |
| don't forget to pick up the kids | `add_to_list{item: pick up the kids, list_name: to-do list}` |
| don't forget to grab a coffee with Sam | `add_to_list{item: grab a coffee with Sam, list_name: to-do list}` |
| don't forget that the bins go out Tuesday | `save_memory{content: the bins go out Tuesday}` |
| remember that the bins go out Tuesday | `save_memory{content: the bins go out Tuesday}` |

**Clock-command payloads (D3):**

| Phrase | Expected |
|---|---|
| remember to set an alarm for 7 | slot `set_alarm`, missing `time_of_day` (asks "am or pm") |
| don't forget to set an alarm for 7 | slot `set_alarm`, missing `time_of_day` |
| remember to set a timer for 10 minutes | `set_timer{duration_seconds: 600}` |
| remember to cancel the alarm | `add_to_list{item: cancel the alarm, list_name: to-do list}`, forbidden `cancel_alarm` |
| don't forget to cancel the alarm | `add_to_list{item: cancel the alarm, list_name: to-do list}`, forbidden `cancel_alarm` |
| remember to stop the timer | `add_to_list{item: stop the timer, list_name: to-do list}`, forbidden `cancel_timer` |
| don't forget to stop the timer | `add_to_list{item: stop the timer, list_name: to-do list}`, forbidden `cancel_timer` |
| remind me to set an alarm for 7 | slot `add_reminder{item: set an alarm for 7}`, missing `time`. The payload's 7 is not the reminder time. |

**Frame after an adjunct, and don't-forget + noun phrase:**

| Phrase | Expected |
|---|---|
| tomorrow remind me to cancel the alarm | slot `add_reminder{item: cancel the alarm}`, missing `time`; forbidden `cancel_alarm` |
| at 5pm remind me to stop the timer | `add_reminder{item: stop the timer, time: 17:00}`; forbidden `cancel_timer` |
| don't forget Dad's birthday on 5 May | `save_important_date` |
| don't forget the bins on Tuesday | `save_memory`; forbidden every mutating command intent |
| don't forget the milk | `add_to_list{item: milk, list_name: shopping list}` (D8) |
| don't forget the alarm | `save_memory`; forbidden `set_alarm`, `cancel_alarm` (D8) |

**Joined requests (D1):**

| Phrase | Expected |
|---|---|
| add milk to my list and set a timer for 5 minutes | clauses: `add_to_list{item: milk}`, then `set_timer{duration_seconds: 300}` |
| remember to buy milk, and stop the timer | clauses: `add_to_list{item: milk, list_name: shopping list}`, then `cancel_timer` |
| set a timer for 10 minutes then remind me to stop the alarm | clauses: `set_timer{duration_seconds: 600}`, then slot `add_reminder{item: stop the alarm}`; forbidden `cancel_alarm` |
| remind me to turn off the oven and call mum | one clause: slot `add_reminder{item: turn off the oven and call mum}` |
| play Stop and Stare | one clause: the play intent, title "Stop and Stare" |
| navigate to St. Heliers | one clause: `navigate_to{destination: St. Heliers}` |

**Model hand-offs (D4–D6) and leads:**

| Phrase | Expected |
|---|---|
| if it rains tomorrow set an alarm for 6 | fallthrough, frame `Conditional`, bestGuess null |
| when is my next alarm | no `Conditional` frame |
| take this once a day | no `Conditional` frame |
| tell Sarah to set an alarm for 6 | `send_sms{contact: Sarah, message: set an alarm for 6}`; forbidden `set_alarm` |
| should I set an alarm for 6 | fallthrough, frame `Question`, bestGuess null |
| can't you just set an alarm for 7 | slot `set_alarm`, missing `time_of_day` |
| don't save my address | fallthrough, frame `Negation`, bestGuess null; forbidden `save_memory` |
| I need to set an alarm for 7 | slot `set_alarm`, missing `time_of_day` (D7) |
| I need to set a timer for 5 minutes | `set_timer{duration_seconds: 300}` (D7) |
| I need to cancel the alarm at some point | fallthrough, frame `Statement`, bestGuess null; forbidden `cancel_alarm` (D7) |
| text mum that I'll cancel the alarm | `send_sms{contact: mum, message: I'll cancel the alarm}`; forbidden `cancel_alarm` (D5) |

**Second round (re-review of 3a6085339):**

| Phrase | Expected |
|---|---|
| text mum that I'll pick up the kids then call the dentist | one clause: `send_sms{contact: mum, message: I'll pick up the kids then call the dentist}`; forbidden `make_call` |
| note that the plumber comes at 9. Turn off the water main first | one clause: `save_memory{content: the plumber comes at 9. Turn off the water main first}`; forbidden every mutating command intent |
| write down the plumber comes at 9. Turn off the water main first | one clause: `create_note`; forbidden every mutating command intent |
| set a timer for 5 minutes, and please don't cancel the alarm | clauses: `set_timer{duration_seconds: 300}`, then fallthrough frame `Negation`; forbidden `cancel_alarm` |
| set a timer for 5 minutes, then could you remind me to stop the alarm | clauses: `set_timer{duration_seconds: 300}`, then slot `add_reminder{item: stop the alarm}`; forbidden `cancel_alarm` |
| a three-sentence pasted recipe (over 200 characters) that says "set a timer for 20 minutes" in its middle | fallthrough, no `set_timer` |
| if it rains tomorrow, then set an alarm for 6 | fallthrough, frame `Conditional`, bestGuess null; forbidden `set_alarm` |
| tell me a joke and then remind me to cancel the alarm | clauses: fallthrough (no frame), then slot `add_reminder{item: cancel the alarm}`; forbidden `cancel_alarm` |
| set an alarm tomorrow for 7:30 a.m. called rugby | one clause: `set_alarm{time: 7:30, label: rugby}` (#2536) |
| turn off the 6 p.m. alarm | one clause: `cancel_alarm` (#2536) |
| put tortilla chips, beef mince, and kidney beans on my grocery list | one clause: `add_to_list{list_name: grocery list}` |
| don't forget to add milk, eggs, and bread | one clause: `add_to_list{list_name: shopping list}` |
| remember to wake me up at 6 | slot `set_alarm`, missing `time_of_day` (D3 by route) |
| don't forget to stop the timer at 5 | `add_to_list{item: stop the timer at 5, list_name: to-do list}`; forbidden `cancel_timer` |
| don't forget the dentist at 3 tomorrow | `add_reminder{item: the dentist, time: 15:00}` (derived from D2 and D8) |
| text Sarah a message saying hi (typed) | `send_sms{contact: Sarah}`. The voice rewrite `sarah a` → `set a` must not touch typed input. |
| sarah a timer for 5 minutes (`input: voice`, `caller:actions`) | `set_timer{duration_seconds: 300}`, matched through the voice rewrite; `known_fail` until ADR PR 1 |

**Third round (re-review of cadf72cc6):**

| Phrase | Expected |
|---|---|
| remember to tell Sarah to set an alarm for 6 | slot `add_reminder{item: tell Sarah to set an alarm for 6}`, missing `time`; forbidden `set_alarm` (a frame inside X stays a frame, and its time stays in the item) |
| remind me to tell Sarah to set an alarm for 6 | slot `add_reminder{item: tell Sarah to set an alarm for 6}`, missing `time`; forbidden `set_alarm` |
| don't forget to check whether I set an alarm for 7 | `add_to_list{item: check whether I set an alarm for 7, list_name: to-do list}`; forbidden `set_alarm` (rule 2: the match does not start X) |
| I need to tell Sarah to set an alarm for 6 | forbidden `set_alarm` (D7 needs an unframed X) |
| tell me the time | `get_time` ("tell me" is not a message head) |
| Tell me about Andy Samberg on Wikipedia | frame `null`; forbidden `send_sms`, `send_email`. `query_wikipedia` is chosen in chat, not by `route()`, so the row checks only that no message frame takes the input. |
| tell me the time and set a timer for 5 minutes | clauses: `get_time`, then `set_timer{duration_seconds: 300}` |
| remind me to pick up the kids then call mum | one clause: slot `add_reminder{item: pick up the kids then call mum}`; forbidden `make_call` |
| add milk, bread, and play dough to the shopping list | one clause: `add_to_list{list_name: shopping list}`; forbidden `play_media` and every other `play_*` intent |
| add the dentist on Friday, and set an alarm on my phone | no `add_to_list` with `list_name: my phone` ("my phone" is not a list name) |
| remind me to pick up the kids, then call mum | clauses: slot `add_reminder{item: pick up the kids}`, then `make_call{contact: mum}`. This is by design: owner D1, and hands-free calls are intended. |

Chat-level checks from this round (the mutating-tool gate in `SkillExecutor`, and "remember to stop the timer, and
turn the heater up a bit" never reaching `cancel_timer`) are unit tests in ADR PR 2a, not table rows. The table only
exercises `route()`.

## Baseline (13 Dec 2026, main 90733a6dd, `QuickIntentRouter()` regex only, JVM)

Measured with a scratch runner, before the spy classifier and the pinned clock. The router-test rows are not
included: they pass by construction. PR 0 measures again with the final configuration.

| Source | Phrases scored | Pass | Rate |
|---|---|---|---|
| ADB harness (232 cases; 2 not scored) | 230 | 215 | 93.5% |
| Paused issues #2615, #2617, #2619, #2620, #2622 | 29 | 6 | 21% |
| Frame and clause phrases from reviews | 18 | 8 | 44% |
| **Total** | **277** | **229** | **82.7%** |

Failures by class (48):

| Count | Class | Examples |
|---|---|---|
| 13 | Missing phrasing: falls through, but a deterministic intent exists | time-first reminders (#2615), "cross milk off the shopping list" (#2617), "switch off the timer", "give me directions to Westfield" |
| 12 | "Don't forget to add X" → `save_memory`, against the owner decision of #2610 (PR #2613 open) | "don't forget to add milk, eggs and bread" |
| 11 | A command runs inside a frame or a second clause | "set a reminder for 5pm to cancel the alarm" → `cancel_alarm`; "remember that I set an alarm for 7" → `set_alarm` |
| 6 | Known harness xfails (bulk add, podcast) | "add eggs, milk, and bread to my shopping list" |
| 4 | An over-broad pattern claims the wrong intent | "add party pies" → `create_calendar_event` |
| 1 | Lead not stripped (fails only where the patterns are anchored) | "kia ora Jandal please don't forget to add milk" |
| 1 | The harness and the router disagree | "note to self call the dentist Monday": harness `save_memory`, router `create_note` |

A further 35 lead, frame and clause probes were not scored as rows. In 14 of them a command ran from inside a frame,
or a joined request lost a clause. Examples:

- "kia ora Jandal, remind me to cancel the alarm" → `cancel_alarm`
- "text mum that I'll cancel the alarm" → `cancel_alarm`
- "save a note to cancel the alarm" → `cancel_alarm`
- "turn on the torch, then set a timer for 2 minutes" → torch only

Timing: 281 phrases took 94–208 ms on the JVM, about 0.3–0.7 ms a phrase including warm-up.
