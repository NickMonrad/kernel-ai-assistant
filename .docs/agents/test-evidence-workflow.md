# Test Evidence Workflow

Agent guide to generating, reporting and publishing test evidence. Schema: `docs/testing/test-evidence-schema.md`. Dashboard and `test-results` branch operations: `docs/testing/README.md`.

## Lifecycle

```text
PR CI generates normalised evidence artifacts (ci-test-evidence-<sha>)
  → agent reports the PR number and CI outcome in the PR
  → reviewer/user decides whether to publish a durable snapshot
  → if yes: Publish PR test evidence workflow → test-results branch → dashboard rebuilds
```

Agents make sure CI produces artifacts and report them. **Publish only when the reviewer, user or issue asks.** Publishing is optional and never a merge gate. Skip it for WIP commits, before CI finishes, or while tests are known broken.

## PR number, not issue number

`pr` always means the GitHub pull request number, never the `Closes #N` issue. Derive it; never copy it:

```bash
PR_NUMBER="$(gh pr view --json number --jq .number)"
```

Use it for `--pr`, the evidence JSON `pr` field, and `results/pr/<PR_NUMBER>/`. The issue number appears only in `Closes #N` and prose. `publish_test_evidence.py` checks `--pr` against the branch's open PR; `--allow-pr-mismatch` is only for re-publishing after a PR has closed.

## CI evidence: PR-number-first workflow (default)

Run **Actions → Publish PR test evidence** (`publish-pr-test-evidence.yml`) with the PR number only. It resolves the latest successful CI run, the `ci-test-evidence-<sha>` artifact and its commit, publishes via `scripts/publish_test_evidence.py`, and triggers the dashboard rebuild. Don't ask the user for run IDs or SHAs.

The artifact SHA is the `pull_request` merge commit, not the PR head; the workflow handles this.

| Failure | Fix |
|---|---|
| No successful CI run, or no artifact | Wait for or re-run CI, then retry |
| Artifact expired (30-day retention) | Re-run CI |
| Auto-resolution wrong | Pass `run_id` / `commit` overrides (flagged ⚠️ in the summary); `allow_commit_mismatch` skips the SHA check |

**Fallback:** `publish-test-evidence.yml` (Actions → Publish test evidence) takes `source`, PR or release, commit and run ID. Use it for release-scoped evidence, or when the PR-number-first workflow cannot resolve the run; say why. It supports `source=ci` only.

## On-device evidence

Run it when the issue, the risk policy or a review gate requires it; don't ask again when those settle it. Device choice and handling: Device Handling Rules in `risk-based-evidence-policy.md`.

1. Confirm the target in `adb devices`; take the device lock.
2. Build and install: `./gradlew assembleDebug`, then `adb -s <serial> install -r app/build/outputs/apk/debug/app-debug.apk`.
3. Run `scripts/adb_skill_test.py` with the relevant phases or tags.
4. Take the newest report in `scripts/test-reports/` and normalise it to the schema.
5. Only if publication was requested: `scripts/publish_test_evidence.py --input <normalised.json> --source on_device --pr <PR_NUMBER> --commit <full 40-char tested SHA>` (or `--input-dir` for a directory) locally, then trigger **Publish test dashboard** if `gh` auth is available.
6. Report the commands, report path, and any published path.

On-device evidence never goes through the CI workflows, and CI never stands in for it.

**Acoustic wake-word runs:** use `scripts/acoustic_wake_reliability_runner.py`. Publish its whole `scripts/private-acoustic-runs/<run-id>/sanitized/` directory with `publish_test_evidence.py --input-dir … --source on_device --pr <n> --commit <sha>` so relative `artifact_refs` resolve. Diagnostic, smoke, interrupted and feasibility records stay visible but never report release-gate success.

**Golden-journey release evidence:** one `suite: "golden_journeys"` record of exactly ten journeys (schema extension in `test-evidence-schema.md`), each `proven`, `partial`, `blocked` or `manual_remaining`. An unrun journey is never a failure. The record carries the artifact, tested commit, device IDs, blocker references, remaining manual checks and a recommendation. Validate the current run's normalised output before publishing:

```bash
python3 scripts/publish_test_evidence.py --input <result.json> --source on_device \
  --release <candidate-version> --commit <tested-40-char-sha>
```

Never publish raw logcat, private paths, serials, unsigned artifact contents, tracked fixtures or a prior release's result. Durable real evidence belongs only on `test-results`, never on `dev` or `main`.

## Reporting

- Keep CI (build, lint, unit tests) and on-device (real model on hardware) results separate; never merge their pass rates.
- Say which kind was published.
- Missing on-device evidence that nobody asked for: note it neutrally. Required but missing: report it as incomplete work.
- Device IDs are registry-backed (`scripts/testdata/devices.yaml`); use the public aliases.
