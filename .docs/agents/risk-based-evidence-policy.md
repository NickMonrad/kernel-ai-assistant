# Risk-Based Evidence Policy

Every PR should carry evidence proportional to its risk level. This document defines the
three-tier risk classification and the minimum evidence expected for each tier.

## Guiding Principles

1. **Low-risk changes stay lightweight.** Docs, copy and no-behaviour refactors need no device testing, screenshots or broad regression runs.
2. **S23U (Wi-Fi adb `192.168.31.248:5555`; USB `RFCW11265XH`) is the default evidence device.** If it is unavailable, report the blocker. The S21 (`R5CR605B71K`, Exynos) is a second dedicated test device for parallel runs, overflow and second-SoC comparison. Explicit device requirements in the issue or conversation win. These S21-bound gates keep their S21 scope:
   - only a complete S21 `regression` run sets `release_gate_success` (`docs/automated-testing.md`);
   - the S21 model-readiness preflight (`docs/testing/s21-model-readiness.md`);
   - the S21 `permission_flows` instrumented suite (run per `docs/adb-testing.md`) and `scripts/run_permission_scenarios.py --device-id s21-exynos` (`docs/testing/permission-scenario-runner.md`);
   - the wake-word acoustic harness's launch-blocking target (`docs/testing/wake-word-acoustic-reliability-harness.md`).
3. **Manual on-device testing is for high-risk or hard-to-automate changes.**
4. **Targeted beats broad.** A focused unit test for the changed function gives more signal than a full instrumented run.
5. **Check each CI job's result** before claiming validation passed. CI evidence artifacts record results; durable publishing to `test-results` happens only on request.

## Device Handling Rules

- **Target devices explicitly.** Always use `adb -s <serial>`
  (S23U = `192.168.31.248:5555` over Wi-Fi adb, or `RFCW11265XH` over USB; S21 = `R5CR605B71K`). Install the debug APK with `adb -s <serial> install -r app/build/outputs/apk/debug/app-debug.apk`; never use `./gradlew installDebug`, which installs on every connected phone. Gradle connected-test tasks (`connectedDebugAndroidTest`) are emulator-only; on a phone, install the app and androidTest APKs with `adb -s <serial> install -r` and run `adb -s <serial> shell am instrument -w` (see `validation.md`).
  The S23U is normally reached over Wi-Fi adb (currently `192.168.31.248:5555`; see **Never reboot the S23U**). Lock names stay per phone.
- **Dedicated test devices.** Both phones are owned by the project, connected to the dev machine 24/7, and eligible for testing at any time. The same house rules apply to both:
  - keep media and alarm volume low;
  - timers/alarms of 10 seconds or less only, and cancel everything started;
  - never uninstall or clear `ai.jandal.assistant` (Play build) or legacy `com.kernel.ai` / `com.kernel.ai.debug`. Agents may uninstall, clear and reinstall the debug build `ai.jandal.assistant.debug` on these phones for from-scratch testing (fresh-install and first-run paths). A cleared debug app needs its models downloaded again (about 3 GB), so prefer Wi-Fi and say so in the report;
  - between 21:00 and 06:00 `Australia/Brisbane`, full suites (including alarm-producing ones) are allowed only after the silencing protocol below; check it with `adb -s <serial> shell dumpsys audio | grep -A3 STREAM_ALARM` shows `Muted: true` before starting;
  - Agents may change any device setting on the S21 and S23U without asking (owner decision, 17 Dec 2026). Record the value first. Before releasing the phone's lock, restore settings and Jandal app permissions that would change later runs (font scale, rotation, animation scales, volumes and ringer, runtime permissions and appops); the permission scenario runner assumes a known permission state. Exception: never restore the S23U's `stay_on_while_plugged_in` to `0`; see **Instrumented runs**.
  - All Jandal data on the S21 and S23U is test data (owner decision, 21 Dec 2026, verbatim: "All chats are from testing. None from me."). That covers chats, memories, list items, reminders, alarms and notes. Agents may delete or change it, and should not report such changes as owner data loss. This does not lift the rule above: never uninstall or clear the Play build or the legacy packages.
  - Don't ask before using these phones for a test (owner, 24 Dec 2026: "You already know you can do whatever you need to with the test devices"). That includes adding made-up contacts and calendar events, and downloading models over Wi-Fi. Save contacts and events on the phone only, not in a synced account, use made-up names and numbers, and delete exactly the ones you added. Still never: a real call, a sent message, an emergency number, the Play build, or a remote account.
  - Other apps' data on these phones: agents may change app settings and permissions, but should not delete other apps' content. Remote accounts (online services) stay out of scope and need authorisation.
  - silencing protocol: record `adb -s <serial> shell settings get global mode_ringer` (0 silent, 1 vibrate, 2 normal), `adb -s <serial> shell settings get global zen_mode`, and `adb -s <serial> shell cmd media_session volume --stream N --get` for N=3 (media), 4 (alarm), 2 (ring), 5 (notification). Then `adb -s <serial> shell cmd audio set-ringer-mode SILENT` (uppercase; lowercase is rejected), `adb -s <serial> shell cmd media_session volume --stream N --set 0` for N=3 and N=5, and `adb -s <serial> shell cmd notification set_dnd on` (total silence; it overrides the S23U `Sleeping` DND schedule). Before starting, confirm `adb -s <serial> shell dumpsys audio | grep -A3 STREAM_ALARM` shows `Muted: true`. Afterwards run `adb -s <serial> shell cmd notification set_dnd off`, restore `zen_mode` to the recorded value, restore the ringer with `cmd audio set-ringer-mode NORMAL|VIBRATE|SILENT` to the recorded mode, and `--set <recorded>` for each stream.
  - known limits on S23U: alarm stream (4) cannot go below 1 (`--set 0` is rejected with "invalid volume index 0 ... [1..15]"; `cmd audio set-volume 4 0` is clamped back to 1). Under total-silence DND the alarm stream reports `Muted: true`; that mute flag is the evidence used. Ring stream (2) `--set 0` fails with a Do Not Disturb SecurityException; ring is silenced by the SILENT ringer mode instead.
- **Never touch the owner's personal Honor phone.**
- **Never reboot the S23U.** Its USB port is unreliable and Wi-Fi adb (`192.168.31.248:5555`, tcp mode) is lost on reboot, so a reboot can leave the S23U unreachable over adb. The Wi-Fi address can change after a reboot (DHCP): check `adb devices` and the coordinator's notes for the current one. If the USB cable connects (RFCW11265XH), `adb -s RFCW11265XH tcpip 5555` re-enables Wi-Fi adb.
- **Device lock protocol.** One lock per phone: `/tmp/jandal-s23u.lock` (RFCW11265XH) and `/tmp/jandal-s21.lock` (R5CR605B71K). Hold a phone's lock for the whole device run.
  1. Take it atomically with `mkdir /tmp/jandal-s21.lock`. A non-zero exit means the phone is held; do not use it.
  2. On success, write the owner file: `printf '%s\n%s\n' '<agent-id>' "$(date +%s)" > /tmp/jandal-s21.lock/owner`.
  3. Release only your own lock, after confirming the owner file names your agent id: `rm -rf /tmp/jandal-s21.lock`.
  4. A lock whose owner timestamp is more than 25 minutes old is stale. Report it to the operator; agents must not remove it. Use the other phone if it is free, otherwise report the blocker.
  5. Never remove another agent's lock. Never `pkill` by broad pattern; stop only processes you started, by PID.
- **Battery.** Long GPU runs (Gemma soaks, eval sets, memory measurements) can drain a phone faster than USB charges it. The S23U ran flat on 6 Dec 2026. A flat S23U blocks every agent until it is charged.
  - Check `adb -s <serial> shell dumpsys battery | grep -E "level|status|AC powered|USB powered|Wireless powered|temperature"` before a device run, and every 15 minutes during any run longer than 15 minutes. Record it in the run log. At each check, also refresh your lock timestamp so pauses don't make the lock look stale: `printf '%s\n%s\n' '<agent-id>' "$(date +%s)" > /tmp/jandal-<phone>.lock/owner`.
  - A run on the S23U may start at 25% or above. Don't start a run on either phone below 25%. Below 25% on either phone, stop at the next turn boundary, release the lock, and report.
  - If `level` drops between two checks while `USB powered`, `AC powered` or `Wireless powered` is `true` (except a `status: 3` hold at about 80% from Battery protection), the charger can't keep up. Samsung phones often still report `status: 2` (charging) then. Add a 10-minute idle pause after every 20 minutes of generation and say so in the report.
  - The S23U charges on a wireless pad with Battery protection set to Maximum 80%. A `status: 3` (not charging) near 80% is normal, not a fault.
  - Pauses never let the S23U screen time out: keep it awake as described under **Instrumented runs**.
  - Heat (battery temperature, tenths of °C), non-speed tests: pause at or above 44 °C (`temperature: 440`); resume below 42.5 °C (`temperature: 425`).
  - Heat (battery temperature, tenths of °C), speed and TTFT tests: pause at or above 42 °C (`temperature: 420`); resume below 39 °C (`temperature: 390`). If a run reports any speed or TTFT figure, use this rule. Heat throttles the GPU and skews timing results.
  - Run long GPU work on one phone at a time per agent, and never on the same phone in back-to-back agents without a charge check.
- **Wake, lock and unlock over adb** (both phones; screen-off tests may run on the S23U, which has no screen-lock PIN; the examples use the S21 serial, so for the S23U substitute `192.168.31.248:5555` (or `RFCW11265XH` over USB)):
  ```
  adb -s R5CR605B71K shell input keyevent KEYCODE_WAKEUP
  adb -s R5CR605B71K shell wm dismiss-keyguard
  adb -s R5CR605B71K shell input keyevent KEYCODE_SLEEP  # lock (screen off)
  ```
  A dozing S21 shows `mCurrentFocus=…NotificationShade` (its lock screen), which looks like a stuck notification shade. Check `adb -s <serial> shell dumpsys power | grep mWakefulness`; if it is `Dozing` or `Asleep`, wake and unlock as above, then recheck focus. Before a screen-off test on the S23U, read back that no secure lock is set: `adb -s <serial> shell dumpsys lock_settings | grep CredentialType` must show `NONE` (verified on the S23U, 8 Dec 2026). If a PIN prompt ever appears, stop and ask the owner; never enter a PIN.
- **Instrumented runs** keep the screen on. First record `adb -s <serial> shell settings get global stay_on_while_plugged_in`. On the S21, use `adb -s <serial> shell svc power stayon usb` and restore it afterwards (`svc power stayon false` if the recorded value was `0`). **On the S23U, never set it to `0` or "restore" it to `0`, and never run `svc power stayon false`.** On the S23U use `svc power stayon true` (reads back as `15`: AC 1 + USB 2 + wireless 4 + dock 8) and leave it there, so a long run does not doze mid-test whether it charges over USB, AC or a power bank.
- **Debug install check:** after `adb -s <serial> install -r app/build/outputs/apk/debug/app-debug.apk`, confirm with `adb -s <serial> shell dumpsys package ai.jandal.assistant.debug | grep lastUpdateTime`, then launch with `adb -s <serial> shell am start -n ai.jandal.assistant.debug/com.kernel.ai.MainActivity`.
- **Committed screenshots must never show real names, contacts, calendar entries, birthdays, or messages.** The repo is public; use test data or redact before committing.

This section is the single home for device rules; other docs point here.

---

## Batch testing

Owner decision, 24 Dec 2026: phone tests run per batch, by risk. A phone run costs hours and an extra PR in the same app costs minutes, so small changes share one run and only really risky changes get their own.

### Which changes go together

| Kind of change | How it is tested and merged |
|---|---|
| Low risk, or medium risk that CI covers in full | No phone. Merge on review plus CI. |
| Medium risk, and high risk that is not in the next row | In a batch of about 10 to 15 PRs. |
| Really risky: calls and emergency requests; Room migrations and anything that deletes or rewrites stored data; model loading, downloads and the inference engine; permissions; release and signing | Alone, or only with PRs it is stacked on. |

If unsure, test it alone and say why in the PR body. Emergency requests are never tried on a phone: they are "alone" for review and unit tests.

### Steps

1. **Collect.** A PR joins a batch when its independent Opus review is clean and its own CI is green. The batch does not replace the review. A stacked PR gets no CI until its base is `dev`. Run its unit tests and lint locally; the batch PR's CI covers the rest.
2. **Build one app.** Merge the PR heads into `batch/<build>-<n>`, cut from `origin/dev`, in merge order. Never add local-only debug commits. Run the full unit tests, lint and the golden gate on it. Write down the PR numbers, heads and conflict choices.
3. **One list of checks.** Take from each PR only the checks that need a phone (real model, sound, heat, permissions, Android regex engine). Remove doubles. Name the PR on every row, so that a failure points to its cause.
4. **Run it.** Typed checks run from a script that sends the message, waits for the reply and compares the reply, the log and the database with what is expected. An agent looks only at the failures. Use one phone, the S23U unless a check needs the S21. Use both only when the model size or the chip matters (S21: E-2B, S23U: E-4B). Voice checks get one session per batch, by day, at normal volume (this overrides "keep media volume low" for that session). One phone listens and the other one plays; never two voice tests at the same time, because the microphones hear each other. Contacts, calendar and downloads get one session per batch.
5. **Judge.** A failure counts after one repeat. An Opus agent judges unclear ones. Rows with a wrong or missing transcript or typed text are not valid and are repeated.
6. **Merge.**
   - Everything passes: open one PR from the batch branch into `dev` and list the PRs in it. Copy every `Closes #N` into its body, and name every changed golden row under `## Unrequested changes`. An Opus agent reviews only the conflict resolutions. If `dev` moved, merge it in and repeat the checks it touches. Phone evidence goes under the batch PR number. After green CI, merge it with a **merge commit**, not a squash. GitHub then marks the PRs in it as merged. Check that it did, and that their issues closed.
   - Something fails: build the batch branch again without the PR that caused it (and without PRs stacked on it), repeat the checks of the PRs that touch the same code, and merge the rest. The PR that failed goes into the next batch. If no single PR is the cause, build half of the batch at a time until it is found.
   - If a check can't run yet (for example, the voice session is still due), take that PR and those stacked on it out, rebuild, and merge the rest.
7. **Keep the list.** Rows that found a fault go into the scripted set that runs on every batch.

### Stacked PRs

- **Avoid the stack.** Branch from `origin/dev` unless the change really needs code from an open PR. Keep stacks to two or three PRs, and say in the PR body what it is stacked on.
- **A stack stays together.** A PR goes into a batch only with every PR below it, or after those are merged. Merge the heads bottom first.
- **The riskiest PR decides.** If one PR in a stack is really risky, test that PR and the ones below it first, by themselves. The ones above it join a later batch.
- **When one fails,** take out that PR and everything above it. The PRs below it can stay.
- **Room versions** follow the merge order. If a PR with a migration drops out, renumber the later ones before the next app is built. Never install a lower database version over a higher one on a test phone; clear the debug app first, which means downloading its models again.
- **Before the batch PR merges,** set the base of every stacked PR in it to `dev` (`gh pr edit N --base dev`). GitHub marks a PR as merged only when its commits reach its own base branch. Delete the branches only after that, because deleting a base branch closes the PRs on it.
- A risky stack that is tested by itself also merges with a merge commit. It keeps the original commits, so the PRs above don't get the false conflicts that a squash causes.

Don't wait for a full batch. When the phones are free, test what is ready.

---

## Risk Tiers

### Low Risk

**Examples:** Documentation changes, copy/text changes, labels and metadata updates,
isolated visual polish (colour, spacing, typography only), refactors with no behaviour
change, build config changes that do not affect behaviour, test-only changes.

**Minimum evidence by change type:**

| Change Type | Minimum Evidence |
|---|---|
| Docs/template/copy-only | `git diff --check`; markdown lint if configured; no Android build/unit tests/device testing |
| Build config | `./gradlew assembleDebug` (or targeted module build) |
| Isolated visual polish | `./gradlew assembleDebug`; before/after screenshots; manual visual check only if alignment/touch-target judgement needed |
| Test-only changes | `./gradlew :module:testDebugUnitTest` (or relevant script-level test); no app build unless touched area warrants it |
| Refactor, no behaviour change | Targeted unit build/test based on changed area |

**When CI-only evidence is enough:** Always, for pure docs/copy/build-config changes.

**When screenshots are enough:** For isolated visual polish with no behaviour change.

**Manual on-device testing:** Not required.

---

### Medium Risk

**Examples:** Compose navigation changes, settings flow modifications, QIR mapping
changes, list/calendar/tool behaviour changes, new skills with straightforward tool
selection, test additions or harness improvements, model availability UX changes.

**Minimum evidence:**
- Applicable Low Risk evidence for the changed area (see table above)
- `./gradlew testDebugUnitTest` passes
- Targeted regression tests run
- Device test evidence — S23U is default (single device minimum)
- Screenshots for UI changes _(if applicable)_
- ROADMAP / SPEC updated _(if user-visible behaviour changes)_

**When CI-only evidence is enough:** When the change has no device-specific behaviour
and automated unit/instrumentation tests cover the changed paths.

**When screenshots are enough:** For moderate UI changes where the visual result is
the primary concern and interaction logic is unchanged.

**When S23U evidence is expected:** Default — medium-risk changes that touch
device-specific behaviour or where automated tests don't cover the full path.

**S21:** as in Guiding Principle 2; a second-SoC comparison adds signal for inference or GPU changes.

**Manual on-device testing:** Not required unless the change touches audio focus,
STT/TTS, wake-word, or permission flows (see subsystem review gates).

---

### High Risk

**Examples:** Voice pipeline changes (STT, TTS, VAD, wake-word), LiteRT/model handling
(session isolation, KV cache, warmup, context budget), permission flows (new permissions,
repair paths, Android Settings bridges), alarms/timers, test harness changes (ADB
pipeline, oracle, schema), device-compatibility changes, new inference paths, any
change touching shared subsystem lifecycle.

**Minimum evidence:**
- Applicable Medium Risk evidence for the changed area
- Device test evidence — S23U required; the S21 may be used as a second test device or for a second-SoC comparison
- Pre-flight oracle result in evidence _(for harness changes)_
- Session-isolation smoke test evidence _(for LiteRT changes)_
- Permission path checklist completed _(for permission changes)_
- Device-config matrix consulted _(for device-compatibility changes)_
- Instrumented tests pass _(where applicable)_: `connectedDebugAndroidTest` on an emulator; `am instrument -w` `OK (N tests)` on a phone
- Known limitations and deferred work documented

**When S23U evidence is required:** Always — S23U is the primary device for high-risk
evidence.

**When S21 use is justified** (second test device):
- More test capacity is needed (parallel runs)
- Lower-memory or degraded-device checks
- Change is model/device-sensitive and a second-SoC (Exynos/Mali) comparison adds signal
- Release confidence requires comparison evidence

**Manual on-device testing — required for:**
- STT/TTS changes (audio pipeline, engine swaps)
- Wake-word / VAD threshold or lifecycle changes
- Audio focus management changes
- Alert-time listening behaviour
- Permission flows (first-run, denied, revoked, repair)
- Visual polish and UI alignment where automated comparison is insufficient
- Android permission flows and system dialog interactions
- Ambiguous automated evidence that needs human judgement

**Manual on-device testing — not required for:**
- Pure inference changes that can be verified via ADB harness
- Build or config changes
- Test harness changes validated by pre-flight oracle
- Changes with clear, unambiguous automated evidence
