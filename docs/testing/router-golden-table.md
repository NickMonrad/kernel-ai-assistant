# Router golden phrase table

> **Status:** proposed with [ADR-0023](../adr/0023-router-lead-frame-clause-pipeline.md) (#2623). Nothing here is
> built yet. PR 0 of the ADR's migration adds the table, both runners and the baseline.

One table of phrases, each with the route and slots it should give, measures the quick-command router. The JVM run
gates every PR in CI. The phone run checks the same rows under Android's ICU regex engine (#1968).

## File

- **Location:** `core/skills/src/sharedTest/resources/router/golden.jsonl`.
  - Registered as a test resource of `:core:skills`: `sourceSets.test.resources.srcDir`.
  - Registered as androidTest assets of `:app`: `sourceSets.androidTest.assets.srcDir`.
  - One file, read by both runners.
- **Format:** JSON Lines. Each line is one row, so a diff shows exactly which rows changed. Keep rows sorted by
  `id`.

```json
{"id":"remind.time_first.5pm_call_mum","phrase":"set a reminder for 5pm to call mum","expect":{"route":"intent","intent":"add_reminder","slots":{"item":"call mum","time":"17:00"}},"status":"known_fail","source":"issue:2615","tags":["frame:remind"],"config":"regex"}
{"id":"frame.remember_that.alarm_statement","phrase":"remember that I set an alarm for 7","expect":{"route":"not","forbidden":["set_alarm","cancel_alarm"]},"status":"known_fail","source":"issue:2622","tags":["frame:remember_that"],"config":"regex"}
{"id":"lists.dont_forget_add.milk","phrase":"don't forget to add milk","expect":{"route":"intent","intent":"add_to_list","slots":{"item":"milk","list_name":"shopping list"}},"status":"known_fail","issue":2623,"source":"owner","tags":["frame:dont_forget_to"],"config":"regex"}
```

### Fields

| Field | Required | Meaning |
|---|---|---|
| `id` | yes | Stable, unique, dotted: `<area>.<shape>.<case>`. Never reused. |
| `phrase` | yes | Exactly what the user says or types, curly apostrophes and greetings included. |
| `expect.route` | yes | One of the route kinds below. |
| `expect.intent` | for `intent`, `slot`, `classifier` | The intent name. |
| `expect.slots` | no | The slots that must match. Values are compared after trimming and lower-casing. Slots not listed are not checked. |
| `expect.missing` | for `slot` | The missing slot `NeedsSlot` asks for. |
| `expect.forbidden` | for `not` | Intents that must not be the result. |
| `expect.allowed` | no | For `fallthrough`: intents that are also acceptable (the harness's `allowed_intents`). |
| `status` | yes | `pass`: must pass. `known_fail`: a measured failure with an issue. `decision`: waits for an owner ruling; not scored. |
| `source` | yes | Where the row came from: `router-test:<Class>`, `harness:<phase>:<case id>`, `issue:<n>`, `review:<pr>`, `owner`. |
| `issue` | for `known_fail` | The issue that tracks the failure. |
| `tags` | no | `frame:<name>`, `clause:multi`, `lead:<kind>`, `intent:<name>`, `ICU`, `te-reo`. |
| `config` | yes | `regex` (`QuickIntentRouter()`, no classifier; the default), `fake-classifier:<name>` (a named test classifier from the runner), or `clock:<ISO time>` (a fixed clock). |

Route kinds:

| Kind | Passes when the router returns |
|---|---|
| `intent` | `RegexMatch` with this intent and slots |
| `slot` | `NeedsSlot` with this intent, slots and missing slot |
| `classifier` | `ClassifierMatch` with this intent (only with a `fake-classifier` config) |
| `fallthrough` | `FallThrough`, or an intent listed in `allowed`. A frame fallthrough must also have `bestGuess == null`, written as `"bestGuess":null`. |
| `not` | anything except the `forbidden` intents |

## Runners

- **JVM:** `RouterGoldenTableTest` in `:core:skills`, a JUnit 5 `@TestFactory`.
  - It makes one dynamic test per row, named by `id`.
  - `pass` rows must pass. `known_fail` rows are reported, and they fail the run if they now pass, until the status
    is changed (a ratchet). `decision` rows are reported only.
  - It writes `build/reports/router-golden/summary.json` with:
    - the pass count and rate, overall and per `source` and per `tags` value;
    - the list of changed rows;
    - the elapsed time per row.
  - Command: `./gradlew :core:skills:testDebugUnitTest --tests '*RouterGoldenTable*'`.
- **Device:** `RouterGoldenTableDeviceTest` in `app/src/androidTest`.
  - It reads the same file from the test assets and applies the same rules.
  - It logs the summary to logcat under the `RouterGolden` tag, and the time per row.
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
- A PR that changes a row's `expect`, or deletes a row, must say so under "Unrequested changes" or link the issue
  or owner decision that changed it.
- The PR body quotes the summary line: `golden: <pass>/<scored> (<rate>%), +<fixed> -<regressed>`.

## Sources and seeding

1. **Router tests.** A one-off export records every `route()` call that the `:core:skills` unit tests make, with the
   result. On 13 Dec that was 4,847 calls: 2,631 unique phrases from 101 test classes.
   - Their result is today's behaviour, and the suite asserts it, so these rows start as `pass`.
   - 69 phrases give different results under different router configurations (a fake classifier or a fixed clock).
     They become rows with that `config`.
   - Per-fix test files can be retired once their phrases are rows.
2. **ADB harness.** Every case in `scripts/adb_harness/cases.py` except the `__orchtest:` debug overrides:
   - `expect_intent` maps to `intent` or `slot`;
   - `expect_llm_fallthrough` / `forbidden_intents` / `allowed_intents` map to `fallthrough` / `not`;
   - `xfail` maps to `known_fail`.
3. **Issues and reviews.** #2615, #2617, #2619, #2620, #2622, and the frame and clause phrases from the reviews of
   #2582, #2607 / #2614 and #2610 / #2613.
4. **New bugs.** Every routing bug report adds a row before its fix.

### Owner-ruled rows (13 Dec 2026)

The owner ruled that "don't forget to X" is an action ([ADR-0023](../adr/0023-router-lead-frame-clause-pipeline.md),
frame 7a). These rows go in the table as written, with status `known_fail`. Today's result on main (JVM, regex only)
is noted after each row:

```json
{"id":"frame.dont_forget_to.todo.call_mum","phrase":"don't forget to call mum","expect":{"route":"intent","intent":"add_to_list","slots":{"item":"call mum","list_name":"to-do list"}},"status":"known_fail","issue":2623,"source":"owner","tags":["frame:dont_forget_to"],"config":"regex"}
{"id":"frame.dont_forget_to.reminder.call_mum_at_5","phrase":"don't forget to call mum at 5","expect":{"route":"intent","intent":"add_reminder","slots":{"item":"call mum","time":"17:00"}},"status":"known_fail","issue":2623,"source":"owner","tags":["frame:dont_forget_to"],"config":"regex"}
{"id":"frame.dont_forget_to.shopping.buy_milk","phrase":"don't forget to buy milk","expect":{"route":"intent","intent":"add_to_list","slots":{"item":"milk","list_name":"shopping list"}},"status":"known_fail","issue":2623,"source":"owner","tags":["frame:dont_forget_to"],"config":"regex"}
{"id":"frame.dont_forget_that.memory.bins_tuesday","phrase":"don't forget that the bins go out Tuesday","expect":{"route":"intent","intent":"save_memory","slots":{"content":"the bins go out Tuesday"}},"status":"pass","source":"owner","tags":["frame:dont_forget_that"],"config":"regex"}
```

Today's results:

- "don't forget to call mum" → `save_memory{content = "to call mum"}`. Fails.
- "don't forget to call mum at 5" → `save_memory{content = "to call mum at 5"}`. Fails.
- "don't forget to buy milk" → `save_memory{content = "to buy milk"}`. Fails.
- "don't forget that the bins go out Tuesday" → `save_memory{content = "the bins go out Tuesday"}`. Passes.

Notes on the expected values:

- "At 5" resolves to 17:00. That matches today's result for "remind me to call mum at 5".
- The to-do list is named "to-do list", as in today's "add call mum to my to-do list".

## Baseline (13 Dec 2026, main 90733a6dd, `QuickIntentRouter()` regex only, JVM)

Measured with a scratch runner. The router-test rows are not included: they pass by construction.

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

A further 35 lead, frame and clause probes were not scored as rows. In 14 of them a command ran from inside a frame
or a joined request lost a clause. Examples:

- "kia ora Jandal, remind me to cancel the alarm" → `cancel_alarm`
- "text mum that I'll cancel the alarm" → `cancel_alarm`
- "save a note to cancel the alarm" → `cancel_alarm`
- "turn on the torch, then set a timer for 2 minutes" → torch only

Timing: 281 phrases took 94–208 ms on the JVM, about 0.3–0.7 ms a phrase including warm-up.
