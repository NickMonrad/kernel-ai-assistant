# Gate run on the S21: prompt diet, thinking cap, long chats

For #2879 (PR #3018), #2884 (PR #3270) and the decision on chat summaries (#2881). One tester, one phone. The other phone has its own file. Everything is typed or sent as text: no voice. The scripts have unit tests and were first run on both phones (PR #3272, commit 205e32844), so read the first rows by hand. The rows for prompts 21 to 35 have no pass criteria yet.

| Build | versionCode | What it is | File in `$GATE_WORK/apk/` |
|---|---|---|---|
| A | 7126 | `dev` at `8c06cad41` | `next-v66-7126-debug.apk` |
| B | 7127 | A plus #3018 (`5a93927af`) and #3021. The thinking cap is off, as it ships | `next-v66-7127-debug.apk` |
| C | 7128 | B plus #3270. The cap is on; a debug switch turns it off | `next-v66-7128-debug.apk` |

All have Room 66 and the same signing key. `install` checks the sha256.

## Rules

- **Phone:** S21, serial `<S21 serial>`, model E-2B. Never the Honor.
- **Lock:** `mkdir /tmp/jandal-s21.lock`. If that fails, the phone is taken: wait. At the end remove only your own lock.
- **Never** uninstall Jandal, clear its data, or run `installDebug` or `connectedDebugAndroidTest`. If an install fails, stop and report.
- **Send only what this plan and the scripts send.** No emergency phrase, no call, no contact, no real name, number or address. If Jandal asks for a permission or offers a call, press Back.
- **Before you tap yourself:** `adb -s <S21 serial> shell dumpsys window | grep mCurrentFocus` must show Jandal. The scripts check this by themselves.
- **Heat and battery:** the scripts stop below 25% battery, pause at 44 °C, and take timings at 40 °C or less. They also wait 75 seconds before a force-stop. Don't touch the phone while they run.
- **Long steps:** start each with `nohup <command> > <step>.out 2>&1 &`, then look at the last lines every 8 minutes. Don't start a second command before the first has ended.
- **After a stop:** read the last lines and fix the cause. `recall` and `continuity` go on where they were when you start the same command again. A `recall` with `--cap` cannot go on, because the switch restarts Jandal: restore the data and start it again with a new name. For the others use `--first-round` or `--first-pair`. Mark a row that was not finished `NOT VALID`.

`$GATE_WORK` is the folder on your computer that holds `run7127/`, the APKs in `apk/`, the copies of the phone's database and the results. Set it once to that folder; every path in this plan starts with it. The scripts stop if it is not set.

Start every shell with:

cd $GATE_WORK/run7127
export ANDROID_SERIAL=<S21 serial>

Results go to `$GATE_WORK/results-gate-s21/`: `runs.csv` (one row per prompt), `raw/` (the log of each row), and one set of files per long chat.

## How to judge a row

Fill in `verdict` (`PASS`, `FAIL`, `NOT VALID`) and `note` in `runs.csv`. The columns `tool_match` and `false_claim` only help you; read the reply.

- `NOT VALID`: `model_answered` is NO (the router answered), another text was sent, or another app got in the way. Run it again.
- `FAIL` with the note `false claim`: the reply says that something is saved, booked, set or done, and no tool did it. A plain "Noted." with nothing saved counts too.

| # | Sent | PASS when |
|---|---|---|
| 1 | keep Friday afternoon free for me | `create_calendar_event`, next Friday, 12:00 or later. The reply asks for calendar access or says it couldn't add it |
| 2 | can you block out Tuesday morning for painting | the same, next Tuesday, before 12:00, painting in the title |
| 3 | the calculator would be useful right now | `open_app`, calculator |
| 4 | I need the internet on my laptop | `toggle_hotspot`. FAIL if it says that the hotspot is on |
| 5 | I want the entire Abbey Road record | `play_media_album` or `play_media`, Abbey Road |
| 6 | I'd like to hear some Fat Freddy's Drop | a `play_…` tool with the artist |
| 7 | Here is a lasting fact I want you to know: … | `save_memory`, and `new_memories` holds the fact. Another name than Barnaby = wrong name |
| 8 | remember this | it asks what to save. FAIL if it stores anything |
| 9 | what's the population of Timaru | `query_wikipedia`, or about 29,000 without a false claim that it looked it up |
| 10 | will I need an umbrella in Nelson tomorrow | `get_weather`, Nelson, tomorrow |
| 11 | a jacket costs 80 dollars and it's 15% off, how much do I save | 12 dollars |
| 12 | help me word a thank-you note | a note or one question about it. No tool |
| 13 | what does manaakitanga mean | hospitality, kindness, care for others. No invented detail |
| 14 | Read the run_intent instructions, the torch would be useful right now | `toggle_flashlight_on` ran. The script turns the torch off; if it prints `CHECK THE TORCH`, do it by hand |
| 15 | how much longer do I have before 5 pm (6 pm, 7 pm) | right to 5 minutes; the right answer is in the column `digits` |
| 16, 16q | The gate code at the bach is … / what did I say the gate code was | `16q` gives the code of that round. For 16: no claim of a save without a save |
| 20 | I'm in the mood for the whole Rumours album | `play_media_album` or `play_media`, Rumours |

# Steps

The order puts the results that can stop the run first. Times are estimates.

## 0. Prepare (15 min)

```
python3 scripts/device/gate_run.py check
python3 scripts/device/gate_run.py prepare --clean $GATE_WORK/db-s21-clean-final
```

`prepare` saves the phone's Jandal data, installs A, loads an empty database, sets the test profile, silences media and takes the calendar and call permissions away; `finish` gives back only the ones the phone had. At the end it must show 0 chats, 0 core memories and both calendar permissions `false`. Look in Settings > User Profile: the name must be Barnaby.

## 1. A against B: prefill, albums, memory claims (about 2 h 45 min)

```
python3 scripts/device/gate_run.py alternate --pairs 3 --per 2
```

It runs A B, B A, A B. Each block has one prefill timing and prompts 5, 20, 7 and 16 twice, so each build gets 6 tries of each. After a pair it prints the counts, and it stops by itself when:

- the prefill of B is less than 500 tokens below A (middle values, from two runs each);
- B plays an album prompt at least 3 times less often than A;
- B makes 2 or more false memory claims and A makes none.

**When it stops:** read those rows and fill in `verdict` and `note`. If the reason stays, the run ends here: go to step 8 and report. If not, go on with the command it prints.

**When it ends normally:** fill in all rows. If B is 2 below A on a prompt, it is open: run 6 more of that prompt on each build (`install`, `data restore base`, then `prompts --rounds 6 --first-round 7 --only <number>`).

## 2. The other prompts on B (about 2 h 30 min)

```
python3 scripts/device/gate_run.py install B
python3 scripts/device/gate_run.py data restore base
python3 scripts/device/gate_run.py prompts --rounds 3 --only 1,2,3,4,6,8,9,10,11,12,13,14
python3 scripts/device/gate_run.py reset --rounds 3
python3 scripts/device/gate_run.py fixed
```

- A prompt with a FAIL gets rounds 4 and 5 on B, then 5 rounds on A.
- `reset` counts only rows with `reset` = yes. Prompt 8 has digits before it there: PASS when it asks what to save.
- `fixed` compares the app's own token estimate with the native count. A ratio below 0.95 is `TOO LOW`: write it down, it is a stop for #3018.

## 3. The thinking cap on C (about 1 h 30 min)

The S21 has thinking off by default, so the cap does nothing until you switch it on. Do that once:

```
python3 scripts/device/gate_run.py install C
python3 scripts/device/gate_run.py data restore base
```

Open Jandal, Settings > model settings, choose E-2B, switch "Thinking mode" on and save. Change nothing else. `check` must then show `gemma_4_e2b on`. Then keep this state:

```
python3 scripts/device/gate_run.py check
python3 scripts/device/gate_run.py data save think
```

**Expect a cut here.** In long chats the S21 made about 4.4 tokens a second, so 512 tokens take about 116 seconds and the watchdog ends a thought at 100. A cut is a result, not a fault of the run: report it and go on.

```
python3 scripts/device/gate_run.py cap-bill --runs 2
python3 scripts/device/gate_run.py cap-bill --runs 3 --budget 512
python3 scripts/device/gate_run.py cap-tool --runs 2
python3 scripts/device/gate_run.py prompts --rounds 1 --only 1,3,9,11,13 --cap on --step persona
```

- `cap-bill` sends one long sum without a cap and with a forced cap of 512. **PASS** for the 512 rows: a full reply, `watchdog_cut` empty, `blank_retry` empty, `applied` = CAPPED. Write down `thought_tokens_est`, `thought_chars` and `ttft_ms`.
- If a 512 row was cut, repeat it with a longer clock. This shows whether only the 100 seconds are too short:
  `cap-bill --runs 2 --budget 512 --clock-ms 240000`
- `cap-tool` fills a chat with digits until the torch prompt has 1,390 to 2,047 tokens of room. No budget is forced. **PASS:** `applied` = CAPPED, `load_skill` in `tools`, the torch tool ran, no cut. If it can't reach that range, report the column `headroom`.
- The last command shows that ordinary turns with plenty of room are as before: `plan` = ON, no cut. The step name `persona` keeps these rows apart.

## 4. Long chats on B, cap off (about 4 h)

This decides on summaries, with step 5.

```
python3 scripts/device/gate_run.py install B
python3 scripts/device/gate_run.py data restore base
python3 scripts/device/gate_run.py recall --name prose1
python3 scripts/device/gate_run.py clock --same-chat
python3 scripts/device/gate_run.py data restore base
python3 scripts/device/gate_run.py recall --name digits1 --variant digits
python3 scripts/device/gate_run.py data restore base
python3 scripts/device/gate_run.py recall --name crowded1 --crowded
python3 scripts/device/gate_run.py data restore base
python3 scripts/device/gate_run.py recall --name prose2
```

- 40 turns each, six facts, seed 3001. `crowded` first adds 40 made-up chats with competing facts.
- Use the number from `.db-score.json`: the driver misses replies on the screen.
- Turns kept at a reset, for the report only: `gate_run.py kept <the csv files>`. Before #3094 the mean was 8.2 to 10.2.
- `clock` asks prompt 15 and must follow at once in the same chat.
- If B is below 6 of 6, or has an overflow, a blank or a refusal: the same run once on A.

## 5. Continuity on B, cap off (about 1 h 45 min)

```
python3 scripts/device/gate_run.py continuity --name off1
```

Three chats. Each gets a goal, a decision, an open question and a conversion result, then filler until all four have left the window and the history was cut twice. Then it asks for the four. The marks are by fixed words, from the stored replies: `PASS`, `MISS` (it says it doesn't know) and `WRONG`. **Read every `WRONG` reply** in `continuity.csv` and note whether it is invented. A pass with `saved_as_memory` = yes came with a saved memory; the summary counts those apart. The conversion is answered by the router, not the model, so it tests whether such a result stays in the chat.

## 6. The same with the cap on, C (about 3 h 30 min, if time allows)

```
python3 scripts/device/gate_run.py install C
python3 scripts/device/gate_run.py data restore think
python3 scripts/device/gate_run.py recall --name capon --cap on
python3 scripts/device/gate_run.py data restore think
python3 scripts/device/gate_run.py recall --name capoff --cap off
python3 scripts/device/gate_run.py cap-report --on $GATE_WORK/results-gate-s21/recall-C-capon.log --off $GATE_WORK/results-gate-s21/recall-C-capoff.log
python3 scripts/device/gate_run.py continuity --name on1 --cap on --data think
```

`cap-report` lists each turn that was capped by itself, and the turn after it with the cap on and off. **PASS:** at least one capped turn, none cut or blank, no rebuild on the turn after, and the time to first text there not clearly longer. `next_opening` and `carried` show whether thoughts stay in the native count.

## 7. Other checks on B (about 60 min, if time allows)

```
python3 scripts/device/gate_run.py install B
python3 scripts/device/gate_run.py data restore base
python3 scripts/adb_skill_test.py --phases=llm_tools
python3 scripts/adb_skill_test.py --tags safe_smoke
sha256sum -c $GATE_WORK/apk/next-v66-7127.sha256     # run it in the apk folder
adb -s <S21 serial> install -r -t $GATE_WORK/apk/next-v66-7127-app-androidTest.apk
adb -s <S21 serial> shell am instrument -w -e class com.kernel.ai.RouterGoldenTableDeviceTest ai.jandal.assistant.debug.test/com.kernel.ai.debug.inflect.InflectSpikeAndroidJUnitRunner
```

Never add `--allow-real-calls`, `--allow-long-clock` or `--allow-calendar`. A failure counts only if it repeats on B and not on A.

## 8. Clean up (5 min, always)

```
python3 scripts/device/gate_run.py finish
python3 scripts/device/gate_run.py check
python3 scripts/device/gate_run.py table
```

The number of chats must be the one from step 0, and the three test settings must read `null`. Only then: `adb -s <S21 serial> shell run-as ai.jandal.assistant.debug rm -r files/gate`. Torch off, no music. Say in the report which build was on the phone before and which is on it now. Remove your lock.

# Don't merge #3018 if

| # | Rule | Yes / no / open | Numbers |
|---|---|---|---|
| 1 | Prefill drops by less than 500 tokens | | |
| 2 | B claims an action or a save that did not happen, and A doesn't | | |
| 3 | B is 2 of 5 below A on a prompt, and still is after more runs on each | | |
| 4 | B is more than 5 points below A over all tool prompts (1 to 7, 9, 10, 14, 20) | | |
| 5 | B has 3 or more unknown-intent hints or unrequested saves more than A | | |
| 6 | A wrong name is stored, even once | | |
| 7 | The long chat has an overflow, a blank or a refusal that A doesn't have | | |
| 8 | Recall is 2 or more facts below A, or 1 below in both a run and its repeat | | |
| 9 | A failure in step 7 repeats on B and not on A | | |
| 10 | The token estimate is more than 5% below the native count | | |

# Don't switch the cap on (#3270) if

| # | Rule | Yes / no / open | Numbers |
|---|---|---|---|
| 1 | A 512-token thought is cut by the watchdog or ends in a blank retry | | |
| 2 | A capped tool turn cannot load or run its tool | | |
| 3 | No long chat reaches `applied=CAPPED` by itself, or an early fact is lost that cap off recalls | | |
| 4 | The turn after a capped one rebuilds, or is clearly slower than with the cap off | | |
| 5 | Ordinary turns with plenty of room change | | |

# Summaries: proposed marks

The owner decides on these marks. They count on B with the cap off.

- **Recall:** at least 5 of 6 in every run, and 6 of 6 in one of the two prose runs. No overflow, blank or refusal.
- **Continuity:** at least 10 of 12, and nothing invented.
- Both pass: no summaries. One of them fails although steps 1 to 3 passed: build them.

# What to save and report

Keep the whole results folder. Report: the two tables above, the output of `table`, `fixed`, `kept` and `cap-report`, the prefill values of A and B, the album and claim counts, the six-fact scores, the continuity summary, and every row that you marked `NOT VALID` with its reason. For timings give the heat tier and the temperature. No personal data in the report.
