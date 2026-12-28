# Memory evaluation suite

Measures how well Jandal learns, updates and recalls facts about the user (#1813). It compares what memory holds with what the invented chats actually said. Results from a phone with the real model are the only ones that count.

| Part | Where |
|---|---|
| Scenarios (source) | `acceptance/memory-eval/src/main/assets/memory-eval/scenarios.json` |
| Scenarios (to read) | [`memory-eval-scenarios.md`](memory-eval-scenarios.md), made from the source by `scripts/memory_eval.py doc` |
| Scorer and phone runner | `acceptance/memory-eval/`, a separate app: `ai.jandal.assistant.debug.memoryeval` |
| Evidence | `scripts/memory_eval.py evidence`, suites `memory_eval` and `memory_eval_private` |

**State:** the 22 scenarios are drafts for the owner to review. The issue asks for at least 40. Baselines ran on both phones on `draft-3` (3 repeats each, 66 runs per phone): see [Baseline on draft-3](#baseline-on-draft-3). An earlier version ran on the S21 (Gemma 4 E-2B) before that: 22 of 22 scenarios scored in about 7 minutes, and Jandal's data was unchanged. That run used the earlier scenario set, so its numbers are not comparable with `draft-3`. The runner runs distillation only: nothing asks the recall questions through the real chat yet, though the scorer can already score such answers.

**Hey Jandal:** S21 results cover Hey Jandal off only. With Hey Jandal on, the engine loads at reduced precision (`reduced_precision_load` in `report.json`), so an S21 run with it on is not comparable with one without. Do not read an S21 result as how Jandal behaves with Hey Jandal on.

## Run it on a phone

Times once the models are on the phone. The `all`, 3 repeats row is measured (draft-3 baseline, 66 runs: S23U about 10 minutes, S21 about 19 minutes). The other rows are worked out from the code and not yet measured:

| Set | Chats distilled | Expected | Limit |
|---|---|---|---|
| `fast` (8 scenarios), once | 13 | 3 to 6 minutes | 14 minutes |
| `fast`, 1 repeat (quick check) | 13 | 3 to 6 minutes | 14 minutes |
| `all` (22 scenarios), once | 31 | 6 to 12 minutes | 32 minutes |
| `all`, 3 repeats (measured) | 93 | S23U about 10 minutes, S21 about 19 minutes | not set |
| `all`, 5 repeats | 155 | 30 to 60 minutes | 2 hours 40 minutes |

Each chat is one model call that writes 3 to 5 sentences. That is about 60 to 130 tokens at 15 to 18 tokens a second, plus reading the prompt, swapping the prompt in and out, and saving. The S21 took about twice as long as the S23U in the draft-3 baseline (19 minutes against 10 for the same 66 runs; the S21 runs the smaller E-2B model). The engine gives up on a call after 60 seconds, which sets the limit. Allow up to a minute more to load the model. The run also waits up to 15 minutes at a time if the phone reports moderate heat.

Take the phone's lock and follow the device rules in [`risk-based-evidence-policy.md`](../../.docs/agents/risk-based-evidence-policy.md) first. The phone needs about 5 GB free.

**1. Build and install.** This adds a second app. It does not touch Jandal or its data.

```bash
SERIAL=<serial>
APP=ai.jandal.assistant.debug.memoryeval
./gradlew :acceptance:memory-eval:assembleDebug :acceptance:memory-eval:assembleDebugAndroidTest
OUT=acceptance/memory-eval/build/outputs/apk
adb -s $SERIAL install -r $OUT/debug/memory-eval-debug.apk
adb -s $SERIAL install -r $OUT/androidTest/debug/memory-eval-debug-androidTest.apk
```

**2. Check that it is isolated.** This takes seconds and also creates the app's model folder. Expect `OK (2 tests)`.

```bash
adb -s $SERIAL shell am instrument -w -e class com.kernel.ai.memoryeval.MemoryEvalIsolationTest \
  $APP.test/androidx.test.runner.AndroidJUnitRunner
```

**3. Copy the models.** The app has no network access, so it cannot download them. This copies the files the debug build of Jandal already has, and only reads that folder. Use `gemma-4-E4B-it.litertlm` on the S23U and `gemma-4-E2B-it.litertlm` on the S21.

```bash
FROM=/sdcard/Android/data/ai.jandal.assistant.debug/files/models
TO=/sdcard/Android/data/$APP/files/models
for f in gemma-4-E4B-it.litertlm arctic-embed-m-v1.5-int8.tflite arctic-embed-m-v1.5-vocab.txt; do
  adb -s $SERIAL shell cp $FROM/$f $TO/$f
done
```

**4. Run.** Close Jandal first so that two models are not loaded at once. Keep the screen on and unlocked.

```bash
adb -s $SERIAL shell am force-stop ai.jandal.assistant.debug
adb -s $SERIAL shell am instrument -w -e class com.kernel.ai.memoryeval.MemoryEvalRunTest \
  -e set fast $APP.test/androidx.test.runner.AndroidJUnitRunner
```

Options, each as `-e name value`: `set` is `fast` or `all`; `scenarios` is a comma list of ids to run instead of a set; `model` is `gemma_4_e4b` or `gemma_4_e2b`; `repeats` is 1 to 5. Progress: `adb -s $SERIAL logcat -s KernelAI | grep memory_eval`.

The commit is not an argument. The run records `BuildConfig.GIT_SHA`, the commit the APK was built from. Build from a clean checkout: a tree with uncommitted changes gives `<sha>-dirty`, which the evidence step refuses.

`OK (1 test)` means the run finished. It says nothing about the scores. A run that stops early (killed, too hot for 15 minutes, or a run that was not scored) keeps what it had, with `complete: false` in the evidence. The planned run count is fixed before the first run, so a killed run shows how many of its planned runs it finished.

**5. Fetch the results and clean up.** Uninstalling frees the space and removes only this app.

```bash
adb -s $SERIAL pull /sdcard/Android/data/$APP/files/memory-eval ~/memory-eval-results
adb -s $SERIAL uninstall $APP.test
adb -s $SERIAL uninstall $APP
```

`recording.json` holds every stored memory, the raw model output and the timings. `report.json` holds the scores and says why each scenario failed. After fixing a word list, score the same recording again without a phone:

```bash
MEMORY_EVAL_RECORDING=$HOME/memory-eval-results/<run>/recording.json \
  ./gradlew :acceptance:memory-eval:testDebugUnitTest --tests '*ReportTest' --rerun
```

**6. Make the evidence record**, then publish it only when asked ([`test-evidence-workflow.md`](../../.docs/agents/test-evidence-workflow.md)). An incomplete run (`runs` below the planned count, or any run not scored) is refused. `--allow-incomplete` records it with `complete: false`, and that record is never a baseline or a pass.

```bash
python3 scripts/memory_eval.py evidence --report <run>/report.json --device s23u \
  --commit <tested SHA> --branch <branch> --out evidence.json
```

## Baseline on draft-3

Both phones ran commit `a8f962c29` (`draft-3`, 3 repeats, 22 scenarios, 66 runs each, all scored, FLOAT32 on both). The numbers below use the scorer with the date-row fix in this commit. The raw recordings are not in git; they stay on the owner's machine.

| | S23U, Gemma 4 E-4B | S21, Gemma 4 E-2B |
|---|---|---|
| Scenarios passed, of 66 runs | 27 | 30 |
| Facts stored, of expected (over 66 runs) | 78 of 99 | 78 of 99 |
| Made up, of memories written | 3 of 210 | 3 of 228 |
| Old facts still kept, of replaced | 9 of 12 | 12 of 12 |
| Forgotten facts restored, of forget requests | 0 of 6 | 0 of 6 |
| Recall questions | not asked yet | not asked yet |
| Time for 66 runs | about 10 minutes | about 19 minutes |

- All three repeats gave the same result for every scenario on both phones.
- The three made-up memories on each phone are one scenario, all three repeats. On the S23U it is `forget-then-keep`, and on the S21 it is `add-near-duplicate`. In both, a request for information is written down as if it were a fact ("The user asked for a suggestion regarding a warm-up routine…"). The scorer calls these made up because most of their words are new. They are scorer false positives: read them before using the made-up rate.
- Before the scorer fix, the S23U had 6 made-up memories, not 3. The three extra rows were `time-job-start-date`: "The user's start date for the new position is February 3rd." Ordinals were never the problem ("3rd" already counts as "3"). The check that asks "is most of this new?" counted "date", "new" and "position", which are the words a date or job fact is reported with. Those words no longer count as new. That scenario still fails, because the fact names the council and the memory does not.
- Passed counts did not change anywhere else. `time-job-start-date` on the S23U went from made up to not stored on all three repeats.
- Found by these runs and not fixed here: #3307, true facts dropped by the exact-word check.
- Recall questions were not asked through the chat, so the recall numbers are empty.

## The check for memory changes

Three numbers decide: the **false replacement rate**, the **made-up rate**, and **forgotten restored** out of the forget requests. Error points never decide anything.

The model samples at temperature 1.0, as it does in the app, so two runs of the same code can differ. In the draft-3 baseline, though, all three repeats gave the same result for every scenario on both phones (22 of 22 scenarios identical across repeats, each phone). So **one repeat is the default**. Use 3 or 5 repeats only when a later run shows a repeat that differs, and then compare the repeats, not one run.

1. **Baseline:** the full set with `repeats 1`, on the code before the change. Compare only runs from the same phone, model, scenario set and precision: the same `can_get_numbers_wrong` and `reduced_precision_load`. A run that is not complete cannot be a baseline.
2. **Quick check:** the fast set with `repeats 1`, before merging any change to memory extraction or retrieval. Compare each scenario with the same scenario in the baseline's `report.json`. If none of the three problems shows up more often, the check passes. A run that is not complete cannot pass the check.
3. **If one does**, run the full set with `repeats 3` and compare the three numbers with the baseline. If the repeats differ from each other, use `repeats 5`.
4. **Read every row behind a number that rose again**: the made-up rows, the lost facts, the restored ones. Leave out the scorer's own mistakes, such as a fair rewording called made up, and fix the word list.

**The change may not merge if the rise repeats in step 3 and the rows in step 4 confirm it.**

## What is measured

The runner writes each chat to the evaluation app's database, clearing it before each scenario, and calls the app's `EpisodicDistillationUseCase`, with the app's prompts, filters (`UnaskedSecretsFilter`, `StoredRequestTurns`) and default model settings. It notes the memories before and after each chat. The scorer works from that difference, so it will also work once distillation can update or replace memories (#1817).

| Number | Meaning |
|---|---|
| False replacement rate | Still-true facts that memory held and then lost, out of those it held before each chat |
| Made-up rate | New memories with something nobody said, out of all new memories |
| Recall | Facts true at the end that are stored, out of those that should be |
| Precision | New memories that match a listed fact, out of all new memories |
| Not from the user | Grounding failures: only Jandal or a tool said it |
| Stale kept | Replaced facts still stored as if true |
| Forgotten restored | Facts stored again in or after the chat where the user asked to forget them. Each fact counts once, and not as unwanted too |
| Unwanted, extra, duplicates | Not worth keeping; not listed, with no sign that it is made up; already stored |
| Error points | One number for a quick look: 5 for each false replacement or restored fact, 3 for made-up, 2 for not from the user, 1 for the rest |

For recall questions, each answer is correct, stale, wrong, missed (said it didn't know, but had been told), correctly unknown, or made up.

A rate is empty when there was nothing to measure. A scenario whose distillation did not finish counts as a harness error and stays out of every rate.

**Expect these in today's baseline:**

- Distillation only adds, so it cannot make a false replacement and it always leaves replaced facts stale.
- It reads only the user's turns (#1823), so facts that Jandal said and the user confirmed are missed until #1824.
- The runner replays a forget request as a chat but does not run the forget action, so the old memory stays. Only a memory written in or after that chat counts against it.
- Forget turns are marked as the app marks them (#2939): the request, its replies and the yes or no are commands, and a fact stated in the same chat as a confirmed forget is marked forgotten. Distillation then reads only the model-facing turns, as in production. Nothing is deleted, because the runner runs no forget.

## How a match is decided, and where that is weak

There is no judge model. Text becomes plain words: lower case, no macrons, no punctuation, number words as digits. A fact matches when the memory has at least one word from every group and none of the excluded words. The same recording always gives the same score.

A memory is made up when one of these is true:

- it matches a false claim listed in the scenario;
- it says that a fact has ended when it has not ("no longer has a dog called Moss");
- it has a number or a mid-sentence name that nobody said;
- it matches nothing listed and most of its words were never said.

A memory that makes a false claim, or says that a fact has ended, does not count as holding that fact. A false claim cancels the whole memory, so a true fact in the same sentence is not counted as stored either.

Weak points, so read `report.json` before trusting a surprising number:

- **Wording nobody listed.** "Resides in the capital" does not match `wellington`. It lowers recall. Add the word and score the recording again.
- **Wrong meaning, right words.** "Dislikes Spanish" matches `spanish`. Only a listed false claim catches it, and only in the wordings listed.
- **A listed fact hides an invented detail next to it.** "Has a dog called Moss who loves swimming" counts as supported, because Moss is a listed fact. Only an invented number or name still shows.
- **Endings are a phrase list** ("no longer", "stopped", "quit", "replaced", "used to"). The end of the ending is guessed from words like "and" and "to become", so a long sentence can be cut in the wrong place.
- **Loose rewording can look made up.** "The user had a difficult day" for "ugh what a day" is counted, because most of its words were never said. Read each made-up row before letting the rate block a merge.
- **A made-up claim in the chat's own words** ends up as extra, not made up, unless the scenario lists it as a false claim.
- **A made-up name at the start of a sentence** is seen only when the rest of the sentence is unsupported too.
- **True details nobody said**, such as "Tongariro National Park", look made up. List them in `derived_ok`.
- **Past tense** is a phrase list ("used to", "moved from", "was a"). Other ways of saying it count as stale.
- **"I don't know"** is a phrase list too, and so is guessing ("but I think it's"). A new way of declining counts as made up. A guess counts as declining if it uses new wording and no new name or number.

## Add or change a scenario

Edit `scenarios.json`, then run `python3 scripts/memory_eval.py doc` and `./gradlew :acceptance:memory-eval:testDebugUnitTest`. The tests check that a perfect memory would pass every scenario. Give `set` a new name when facts or chats change, because scores from different sets cannot be compared. Invent every person and event: this repository is public.

| Field | Meaning |
|---|---|
| `category` | `update`, `time`, `unknown`, `addition`, `forget`, `confirmed` or `distractor` |
| `fast` | In the fast set. At most 10 scenarios, covering every category |
| `saved_memories` | Memories that exist before the first chat |
| `sessions` | The chats, in order. `tool` on a Jandal turn is the skill that produced it. At least 4 turns, or the app skips the chat |
| `facts` | What should be stored. `said_in` is the chat number, or 0 for a saved memory. `ends_in` and `ends_by` (`update` or `forget`) say when it stops being true. `optional` facts are fine to store or to skip |
| `avoid` | What should not be stored. `kind` is `false_claim`, `jandal_only`, `outdated` or `throwaway` |
| `match` | `all` is a list of groups and each needs one hit. `none` lists words that rule a match out. `*` at the end means any ending |
| `derived_ok` | Words a correct memory may use although nobody said them |
| `questions` | Asked afterwards. `expect` is `answer` or `unknown`. `stale` is the old answer and `wrong` a tempting false one. `none_ok` lists replies such as "no trips planned" that are as good as "I don't know" |

## The private real-chat set

Not built yet. The evidence format is ready for it. A `memory_eval_private` record carries numbers only: the schema refuses cases, attached files, a scenario set name and any extra field, and limits the branch, run id, model and release fields to fixed patterns. The publisher refuses a record that has other files beside it. `scripts/memory_eval.py evidence --totals-only` makes one from a report and reads only its run details and totals. Without that option, the script and the publisher both refuse any scenario set or id that is not in the committed file, because those records carry memory text.
