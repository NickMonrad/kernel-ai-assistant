# Validation Policy

Load this when deciding how to verify a change.

## Validation hierarchy (narrowest first)

1. **Targeted unit tests** — `./gradlew :module:test` or `./gradlew :module:testDebugUnitTest`
2. **Module-level build** — `./gradlew :module:assembleDebug`
3. **Feature-specific instrumentation tests** — `./gradlew connectedDebugAndroidTest` (emulator; on a phone see the rule below)
4. **Full app build** — `./gradlew assembleDebug` (only for cross-cutting changes)

## When to use each level

| Change scope | Validation |
|-------------|------------|
| Single file, no callers | Unit test for the changed function |
| ViewModel logic | Unit test with mocked dependencies |
| UI changes | Compose UI test; manual device test for visual alignment, permission flows, or navigation interaction |
| Inference engine | Unit test with mocked `InferenceEngine` |
| Skill logic | Unit test; manual device test for voice-driven skill interaction |
| Build config / Gradle | Full `assembleDebug` |
| Cross-module refactor | Full `assembleDebug` + `lint` |
| Regex or text patterns (lexicons, normalisers, routers) | Unit tests **plus** an androidTest that compiles and runs the pattern, executed on a device (phone: `adb install -r` + `am instrument -w`; emulator: `connectedDebugAndroidTest`) (CI only compiles it). Android's regex engine is ICU-backed: it rejects some constructs the desktop JVM accepts (for example `(?U:…)`) and gives `\s`/`\w`/`\d`/`\b` Unicode meanings, so JVM unit tests can pass while the app crashes or matches differently (#1968). |

## CI constraints

- CI runs: lint, unit tests, debug build, and an androidTest Kotlin compile (instrumented tests are not executed)
- CI unit tests run on the desktop JVM, so they cannot catch Android-only runtime differences such as ICU regex syntax (#1968)
- CI **cannot** run real model inference (no GPU/NPU, models too large)
- Inference tests use mocked `InferenceEngine` — never download models in CI
- Compose UI / instrumented tests run only locally: `connectedDebugAndroidTest` on an API 35 emulator, or `adb install -r` + `am instrument -w` on a phone; CI compiles them but does not run them
- On a phone, do not run bare `connectedDebugAndroidTest`: it can uninstall the debug app and clear its data, so the next run re-downloads about 3 GB of models. Install with `adb -s <serial> install -r` and run instrumentation with `am instrument -w`; use the Gradle task on an API 35 emulator.

## Connected Compose/UI tests on a physical device

The device must be listed and authorised in `adb devices`, awake and unlocked. For long runs keep it awake, and restore the prior keep-awake setting afterwards unless the operator explicitly asks to leave it enabled (record-and-restore steps: Device Handling Rules in `risk-based-evidence-policy.md`). `IllegalStateException: No compose hierarchies found in the app` usually means the device dozed or the screen went off: check wake/unlock state before treating it as a product or harness defect.

### Running instrumented tests on a phone

Use `adb`, not a Gradle connected task (see the rule above). Worked example for `:app`; `<serial>` is the phone. The target `ai.jandal.assistant.debug.test/…` is the AGP default `.test` package, not yet confirmed on a device: check it with `adb -s <serial> shell pm list instrumentation`:

```bash
SERIAL=<serial>
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest -PversionCode=<greater than the installed versionCode>
adb -s "$SERIAL" install -r app/build/outputs/apk/debug/app-debug.apk
adb -s "$SERIAL" install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s "$SERIAL" shell am instrument -w \
  -e class <fully.qualified.TestClass> \
  ai.jandal.assistant.debug.test/com.kernel.ai.debug.inflect.InflectSpikeAndroidJUnitRunner
```

- Other modules: build `:feature:settings:assembleDebugAndroidTest`, install `feature/settings/build/outputs/apk/androidTest/debug/settings-debug-androidTest.apk`, then run `adb -s <serial> shell pm list instrumentation` to get its runner.
- `install -r` refuses a lower versionCode (`INSTALL_FAILED_VERSION_DOWNGRADE`): raise `-PversionCode`.
- Judge the result by the `am instrument` summary: only `OK (N tests)` is a pass. `FAILURES!!!`, `Process crashed` or no summary is a failure; do not rely on the exit code alone.
- Keep the phone awake and unlocked (above), and report the serial and the summary.

## Before opening a PR

1. Classify the change using `.docs/agents/risk-based-evidence-policy.md` and any applicable subsystem review gate.
2. Run the **smallest relevant local checks** described above and in that policy. In particular, docs-only changes need `git diff --check` (and configured Markdown lint), not unconditional Android builds, lint, or unit tests.
3. For changed shared paths, cover relevant existing consumers, not only the new acceptance example.
4. For UI, permissions, inference, and other device-sensitive work, collect the device evidence required by the risk policy and issue. S23U is the default where the policy permits it; a specified device should not trigger a redundant confirmation request. Report anything not run rather than treating an instrumentation APK build as an executed test.
5. After opening the PR, check each CI job's result and report every failure as a failure. CI does not replace required physical-device evidence; evidence publication stays with the requester/reviewer.

A broader local `./gradlew test`, `lint`, or `assembleDebug` run is appropriate when the scope warrants it, but it is not a universal pre-PR prerequisite.

## Disk and worktree clean-up

Worktrees and Gradle output fill the disk fast (2 Dec: the disk filled and crashed agents). Run the dry run before any build when free space is below about 100 GB, and `--apply` after merges:

```sh
scripts/cleanup-worktrees.sh               # dry run: classes, sizes, reasons, totals
scripts/cleanup-worktrees.sh --apply       # removes merged/closed, clean worktrees; prunes stale build output
```

It only removes worktrees whose PR is MERGED or CLOSED with no uncommitted source and no unpushed commits. Open PRs, no-PR branches, and active Paseo agents are kept. Options: `--gradle-stop`, `--protect PATH`, `--stale-hours N`; `--help` lists them.

## Output and search tools

- `rtk` (`rtk test|lint|log|err|summary <cmd>`, `rtk git diff`) for output-heavy commands. Do not wrap short or interactive commands. Use raw output when filtering hides a failure.
- `lsp` for symbols, definitions and call sites; targeted text search for text, configuration and resources.
