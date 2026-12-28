# Production release and update runbook

This runbook covers the first production release of Jandal AI and every update after it. It uses the
workflows described in [Play Store Release Build Guide](../PLAY_RELEASE_BUILD.md). Read that guide
first for building, uploading and the `play-release` and `play-promote` workflows.

Owner decisions (17 and 21 Dec 2026) are fixed. This runbook records them. Change them only with the owner.

## 1. Promotion path

```
internal  →  owner smoke test  →  production
```

- The **same build** (same versionCode) moves through every step. Nothing is rebuilt or re-signed.
- **Closed testing (alpha) is skipped** from now on. Do not publish to it, so it never holds a higher
  versionCode than production.
- The owner's phone stays on **internal** to smoke test each build.
- Open testing (`beta`) is not on the release path. Do not promote to it. Owner decision (21 Dec 2026).
- Existing closed testers do not need to do anything. Once production has a higher versionCode, Play
  gives them the production build as a normal update. Optional: tell testers on Discord that they can
  leave the test program.
- All countries. English only.
- No device exclusion by RAM. Low-RAM phones are a monitored risk (#2674), not an excluded group.

Each step is a separate dispatch of **Play promote** (`.github/workflows/play-promote.yml`), or the same
action in Play Console. Each step has its own approval.

## 2. First live use

Do these in order. Do not skip a step.

1. **Owner creates the `play-production` environment.** Settings › Environments › New environment.
   Set a required reviewer (`NickMonrad`), turn off "Allow administrators to bypass", select
   **Selected branches and tags** with `main` only, and add no secrets. The full table is in
   [Promote a release: one-time setup for `play-production`](../PLAY_RELEASE_BUILD.md#promote-a-release-one-time-setup-for-play-production).
   The **Validate promotion** job refuses a run if this is wrong.
2. **Dry run of play-promote.yml.** Dispatch with `dry_run=true` (the default). Check that the plan in the
   run summary is what you expect. Then rerun with `dry_run=false` only for the step you mean to take.
3. **Owner smoke test first.** Do not start a promote step until the owner's smoke test of the internal build passes.
4. **promote-production, first release only.** Run `action=promote-production`, `rollout=full`, with the
   internal build's versionCode. The `full` option is accepted only while production has no release. After
   that it is refused.
   A 403 on the branch-policy read during this step means the job token lacks permission, not that the
   environment is set up wrong. The check fails closed, so nothing is approved. The plan job already has
   `actions: read`, the scope GitHub documents for the environment endpoints. Check that block before
   changing the environment.

Before step 4, confirm the **Keyless sign-in** steps in the first run (see
[Keyless sign-in](../PLAY_RELEASE_BUILD.md#keyless-sign-in-workload-identity-federation)). The first live
run is the first real test of that sign-in.

## 3. Staged rollout

| Release | Start | Steps | Who moves it |
|---|---|---|---|
| First production release | 100% (`rollout=full`) | none | Owner approves the run |
| Every later update | 10% (`rollout=staged`) | 10% → 50% → 100% | Owner approves each dispatch in `play-production` |

Minimum wait at each step (**suggestion for the owner to confirm**):

Rule (owner decision): a step moves on only after **at least one quiet day**. A quiet day means no halt
signal from section 4 in that day's vitals, and no open `tester-feedback` issue about the release.

Guidance only: 24 to 48 hours at each step is a sensible default. It is not a fixed wait.

Commands (dispatch from `main`, with the owner approving in `play-production`):

```bash
# Start an update at 10%
gh workflow run play-promote.yml --ref main \
  -f action=promote-production -f version_code=<internal versionCode> \
  -f rollout=staged -f user_fraction= -f dry_run=false

# Raise 10% -> 50%
gh workflow run play-promote.yml --ref main \
  -f action=rollout-raise -f version_code=<production versionCode> \
  -f user_fraction=0.5 -f dry_run=false

# Complete to 100%
gh workflow run play-promote.yml --ref main \
  -f action=rollout-complete -f version_code=<production versionCode> -f dry_run=false
```

The pre-check in the workflow refuses a `rollout-raise` that lowers the fraction, and refuses
`rollout-complete` for a release that is already complete.

## 4. Halt criteria

Halt a rollout if any of these happens. The numbers are Google's published limits on the
[Android vitals page](https://developer.android.com/topic/performance/vitals).

| Signal | Play threshold (bad behaviour) | Source |
|---|---|---|
| User-perceived crash rate, all devices | at least 1.09% of daily users | Play help, Android vitals |
| User-perceived crash rate, one device model | at least 8% of daily users | Play help, Android vitals |
| User-perceived ANR rate, all devices | at least 0.47% of daily active users | Play help, Android vitals |
| User-perceived ANR rate, one device model | at least 8% of daily active users | Play help, Android vitals |
| Memory usage, anonymous RSS + swap (#2674), apps, foreground / perceptible / background | 4 GB tier: 2.00 / 1.00 / 1.00 GB. 8 GB tier: 2.25 / 1.50 / 1.50 GB. 12 GB tier: 3.25 / 1.75 / 1.75 GB | developer.android.com vitals page |
| DEX code optimisation (#2675), apps over 10 MB of DEX | at least 25% optimisation, obfuscation and shrinking | developer.android.com vitals page |

Google says memory and DEX thresholds may affect store visibility from February 2027. Our planning date of 15 Feb 2027 comes from #2674.

Notes:

- The new memory metric reports Android 16 and later only (#2674). Crash and ANR rates cover all Android versions.
  Vitals data for this app exists only after production has users. Before production there is nothing to read.
- Memory is reported by RAM tier. Watch the 4 GB tier closely (#2674, with the LOW_POWER path from #2426).
- Halt on any single threshold breach for the new release, even at 10%. Do not wait for it to get worse.
- Do not halt for a single review. Halt for a pattern in vitals, or for a serious bug confirmed from
  `tester-feedback`.

Halting stops the update reaching users who do not have it yet. It does not uninstall anything. Users who
already have the build keep it until a fix is released.

## 5. Halt, resume and complete

Use the workflow (preferred) or Play Console. Both act on the same release.

| Need | Workflow action | Play Console |
|---|---|---|
| Stop the rollout | `rollout-halt`, with the production versionCode | Halt the rollout on the production release |
| Resume a halted rollout | `rollout-raise` with a fraction at or above the current one, or `rollout-complete` | Resume on the halted release |
| Raise the fraction | `rollout-raise` with `user_fraction` | Edit the rollout percentage |
| Finish the rollout | `rollout-complete` | Roll out to 100% |

`rollout-halt`, `rollout-raise` and `rollout-complete` all need the `play-production` approval. An urgent
halt can always be done directly in Play Console if the workflow is slow. Cancel any stale queued run
waiting for approval.

## 6. Hotfix path

Play has **no true rollback**. Once users have a build, you cannot take it back. You can:

- **Halt** the bad release so no more users get it (section 5), and
- **Ship a fix** with a higher versionCode.

Rules:

- The fix must have a **higher versionCode** than the bad release. Use the same Gradle/versionCode rule as
  other builds (see the versioning section of [PLAY_RELEASE_BUILD.md](../PLAY_RELEASE_BUILD.md#versioning-convention)).
- The fix goes through the **same path**: internal → owner smoke test → production. The path does not
  change for hotfixes. It can happen on one day if the owner is free.
- Hotfixes are staged like every update (10% → 50% → 100%). `full` is only for the first production release.
  To speed one up, run `rollout-complete` early, with owner approval.
- Once the fix is in production with a higher code, Play offers it to users on the halted build as its
  rollout reaches them.

Branch steps for a hotfix, including the merge back to `dev`, are in [Branches: dev, main and hotfixes](#branches-dev-main-and-hotfixes).

For what makes a hotfix urgent, see section 10.

## 7. Release notes

- Notes come from the **build milestone**: the milestone on the closing issues is the source. Write them in plain words.
- Keep them short. Say what changed for the user.
- Do not overclaim. Do not promise results the app has not measured. Do not list internal work the user cannot see.
- Use **English only**, in `app/src/main/play/release-notes/en-AU/default.txt`, merged to the branch the upload runs from (`dev` for a candidate, `main` for a hotfix) before the
  upload run (see [PLAY_RELEASE_BUILD.md](../PLAY_RELEASE_BUILD.md#release-steps)).
- Promotion keeps the notes already on the release. The promote job removes this checkout's next-build notes
  first.
- Keep the 8 GB recommendation wording consistent with the website and listing ("Works best with 8 GB of RAM or more", a recommendation, not a requirement).

## 8. Per-release declaration checks

Check these before each release. Each check is a stop, not a warning.

1. **Data Safety form (#1679).** Confirm it still matches what the app collects and shares. Update it in
   Play Console before the release is sent for review.
2. **Foreground service types.** If the manifest adds or changes a foreground service type, declare it in
   the App content form.
3. **Full-screen intent.** If the release uses full-screen intents, confirm the declaration is current.
4. **New permissions.** Upload with **bundle_only** first, so Play shows the new declarations. Complete them
   in **App content**. Then release that bundle from the Console. See the
   [Bundle only](../PLAY_RELEASE_BUILD.md#bundle-only-manual-console-upload) section. Do not run a normal
   workflow for the same code after that.

## 9. After release

- **48 hours:** watch Android vitals for the new release. Check crash and ANR rates and the memory
  breakdown. Vitals update with a delay, so give it a day.
- **Feedback:** triage `tester-feedback` issues and Play reviews the same day. Label what you act on.
- **Website and listing:** update `site/` and the Play listing when features change. Keep the claims
  accurate.
- **Record:** note the release, the versionCode and the rollout steps in the release issue.

## 10. Update cadence and urgency

Suggested rhythm (**suggestion for the owner to confirm**): one production update every two to four weeks,
with fixes batched into it. Every update goes through internal, the owner's smoke test and a staged rollout.

A **hotfix** is urgent when any of these holds:

- a crash or ANR threshold from section 4 is breached on the current release;
- a core flow is broken for most users (chat, voice, or startup);
- data is lost or exposed, or there is a security problem;
- Play sends a policy or technical-quality notice that needs a fix.

For urgent hotfixes, halt first, then ship the fix (section 6). For anything else, wait for the next batch.

## Branches: dev, main and hotfixes

Run `bash` first. Every command block in this section is bash; zsh and fish read comments and `<(...)` differently.

**Live** means the release is rolling out to any fraction of production users, including a staged rollout at 1%.

Owner decision (22 Dec 2026, Option A). `main` must match the release users run, so a hotfix cut from `main` never carries next-build code.

- `dev` holds the next build. Branch from `origin/dev` and PR into `dev`.
- Candidates are built from `dev` and uploaded to internal. Nothing else is uploaded from `dev`.
- `main` holds what production runs. A candidate's exact commit reaches `main` only after Google has approved it and it is live. Hotfixes go to `main`. Site and privacy-policy changes go to `main` between releases (they deploy from `main`), followed by a merge back.
- Freeze: from a candidate's upload until the candidate reaches `main`, `dev` takes only fixes for the current build.
- Both branches are protected. Direct pushes are blocked, so every change goes through a PR with green CI. Promotion, merge-back and batch PRs use a **merge commit**, never squash or rebase, so the candidate commit stays in `main`'s history unchanged.
- Do not cut a hotfix while a promotion PR is open. Merge the promotion PR first, so a hotfix branch carries the released code.

Closing keywords: GitHub closes issues from a PR only when it merges into the default branch. `dev` becomes the default branch (the owner's repository settings steps in the PR body), so `Closes #N` in a merge-back PR into `dev` closes the issue. A hotfix PR into `main` does not close it. Close those issues by hand, or put `Closes #N` in the merge-back PR.

### 1. Build and upload a candidate

```bash
git fetch origin
# the candidate commit; keep it
C=$(git rev-parse origin/dev)
echo "candidate: $C"
# check the notes on dev before the run
git show "${C}:app/src/main/play/release-notes/en-AU/default.txt"
gh workflow run play-release.yml --ref dev -f track=internal -f github_release=true
```

Confirm the run built `C`: `gh run list --workflow play-release.yml --limit 1 --json databaseId --jq '.[0].databaseId'`, then `gh run view <run-id> --json headSha --jq .headSha`. It must equal `C`. Note the versionCode from the run.

### 2. Smoke test, then Play promote, then Google

1. The owner smoke-tests the internal build. Install a candidate over the previous build without uninstalling, so the migration is tested. For a hotfix, see section 5, including its Room check.
2. **Play promote** moves the build to production (`promote-production`, runbook sections 2 and 3).
3. Google approves and the release is live. Only now go to step 3.

Do not touch `main` before this. If Google rejects the build, `main` stays as it is.

### 3. Promote the candidate commit to main (after the release is live)

```bash
C=<candidate commit from step 1>
VC=<versionCode>
git fetch origin
# If this prints STOP, do not run the blocks below.
if git merge-base --is-ancestor origin/main "$C"; then
  git branch "release/v0.1.$VC" "$C"
  git push origin "release/v0.1.$VC"
else
  echo "STOP: main has commits C lacks. Do not run the blocks below. Use 'A hotfix lands while a candidate is in internal' instead."
fi
```

Build the PR body. The router golden gate compares `main` with the candidate and refuses any changed golden row that the body does not name, so list them first:

```bash
G=core/skills/src/sharedTest/resources/router/golden.jsonl
ROWS=$(python3 scripts/router_golden_gate.py --base <(git show "origin/main:${G}") --head <(git show "${C}:${G}") --pr-body /dev/null \
  | sed -n 's/.*name these changes there: //p' | tr ',' '\n' | sed 's/^ *//;s/ *$//' | grep -v '^$' || true)
BODY=$(mktemp -d)/promote-body.md
{
  echo "Promotes candidate $C (versionCode $VC) to main. Merge commit only."
  echo
  echo "## Unrequested changes"
  if [ -n "$ROWS" ]; then echo "$ROWS" | sed 's/^/- /'; else echo "None"; fi
} > "$BODY"
```

Then open, check and merge:

```bash
gh pr create --base main --head "release/v0.1.$VC" --title "release: 0.1.$VC to production" --body-file "$BODY"
gh pr checks <PR-number> --watch
gh pr merge <PR-number> --merge --delete-branch --match-head-commit "$C"
git fetch origin
git merge-base --is-ancestor "$C" origin/main && echo "C is on main"
```

`--merge` makes a merge commit whose second parent is `C`. `--match-head-commit` stops the merge if the release branch has moved. Tested in a throwaway repository on v0.1.25 to v0.1.28 (see the PR).

### 4. Merge main back into dev

Run after every promotion and after every hotfix:

```bash
VC=<versionCode>
git fetch origin
git switch -c "chore/merge-main-into-dev-0.1.$VC" origin/dev
git merge --no-ff origin/main -m "chore: merge main into dev after release 0.1.$VC"
```

If git reports a conflict, expect it only in `app/src/main/play/release-notes/en-AU/default.txt`. It happens when both `dev` (the next build's notes) and `main` (the hotfix's notes) changed that file since the last merge back. A promotion merge never conflicts, and a hotfix merge back is clean when only `main` changed the notes. Keep dev's side:

```bash
# Runs only when the notes file is in conflict; otherwise it does nothing.
if git ls-files -u app/src/main/play/release-notes/en-AU/default.txt | grep -q .; then
  git checkout --ours app/src/main/play/release-notes/en-AU/default.txt
  git add app/src/main/play/release-notes/en-AU/default.txt
  git commit --no-edit
else
  echo "No notes conflict: nothing to resolve."
fi
```

During a merge, `--ours` is `dev`. Any other conflicted file: resolve it by hand and say so in the PR.

The golden gate also runs on this PR. If main changed any golden row that dev has not got, name those rows in the body. Build the body before the push. The command is the same as section 3, but it compares with `dev`:

```bash
G=core/skills/src/sharedTest/resources/router/golden.jsonl
ROWS=$(python3 scripts/router_golden_gate.py --base <(git show "origin/dev:${G}") --head <(git show "HEAD:${G}") --pr-body /dev/null \
  | sed -n 's/.*name these changes there: //p' | tr ',' '\n' | sed 's/^ *//;s/ *$//' | grep -v '^$' || true)
BODY=$(mktemp -d)/merge-back-body.md
{
  echo "Merge commit only. Merges main (release 0.1.$VC) back into dev."
  # hotfix only: add the line "Closes #<issue>" here, with the hotfix issue number
  echo
  echo "## Unrequested changes"
  if [ -n "$ROWS" ]; then echo "$ROWS" | sed 's/^/- /'; else echo "None"; fi
} > "$BODY"
```

A hotfix merge back must carry `Closes #<issue>` (see the closing-keywords note above). A candidate merge back does not need it.

Then push, open, check and merge:

```bash
git push -u origin "chore/merge-main-into-dev-0.1.$VC"
gh pr create --base dev --head "chore/merge-main-into-dev-0.1.$VC" --title "chore: merge main into dev after 0.1.$VC" --body-file "$BODY"
gh pr checks <PR-number> --watch
gh pr merge <PR-number> --merge --delete-branch
```

### 5. Hotfix (a fix for production, from main)

1. Branch from `main`: `git fetch origin && git switch -c fix/<issue>-<short-name> origin/main`. Commit, then `gh pr create --base main` with `Closes #<issue>` in the body (it will not close the issue; see the note above). Review and CI as usual. Merge with a merge commit or squash, after `gh pr checks <PR-number> --watch`.
2. Release from `main`: `gh workflow run play-release.yml --ref main -f track=internal -f github_release=true`.
3. Smoke test. **Room check first** (it applies only to a hotfix installed over a newer candidate): if `dev` has a higher database version than `main`, a phone that has the candidate installed will crash on the hotfix, because installing an older schema is a downgrade. Check:
   ```bash
   git show origin/main:core/memory/src/main/java/com/kernel/ai/core/memory/KernelDatabase.kt | grep -m1 "version = "
   git show origin/dev:core/memory/src/main/java/com/kernel/ai/core/memory/KernelDatabase.kt | grep -m1 "version = "
   ```
   If the numbers differ, the owner must **uninstall the internal build first. This deletes its local Jandal data** (chats, memories, downloaded models). Better: smoke-test the hotfix on a second phone, or move the data off first. Then continue.
4. Promote with **Play promote**, staged as usual (section 2). After Google approves and it is live, run "Merge main back into dev" (section 4) with the hotfix's versionCode. Put `Closes #<issue>` in that PR.

### A hotfix lands while a candidate is in internal or in Google review

If the candidate is already submitted to production (in Google review or rolling out), halt or withdraw it first. The pre-check refuses a new production promotion while a rollout is in progress. The hotfix replaces the candidate.

`C` cannot move to `main` by section 3, because `main` now has a commit `C` lacks. Promoting `C` by PR would put the hotfix into production untested with `C`. Do this instead:

1. Ship the hotfix alone (section 5), through internal, the smoke test, production, and the merge back (section 4). `dev` then contains the hotfix.
2. Cut a new candidate `C2` from `dev` with its own versionCode. Smoke test it. Install `C2` over the previous build without uninstalling, so the migration is tested.
3. Promote `C2` with section 3, using `C2` in place of `C`. `C` is discarded; its internal build is never promoted.

### Site and privacy-policy changes

`site/` and `PRIVACY.md` deploy from `main` (publish-test-dashboard runs on a push to `main`). Between releases, open the change as a PR into `main` (docs only, no candidate needed), wait for CI, merge with a merge commit, then run the merge back (section 4). Do this for each such merge, so `dev` does not drift from `main`. A site change has no versionCode: in section 4, use the branch `chore/merge-main-into-dev-site-<PR-number>` in place of `chore/merge-main-into-dev-0.1.$VC`, and title the PR "chore: merge main into dev after site change <PR-number>". The rest of section 4 is the same.

## Open items to check in Play Console

- Whether Play allows a staged rollout on a first production release. This runbook assumes it does not, so the
  first release uses `full`.
- Exact halt and resume labels in Play Console. They may change.
