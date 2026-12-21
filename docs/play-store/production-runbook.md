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

Owner decision (22 Dec 2026, Option A). Commands use `gh` and `git`; run them from a clean checkout.

- `dev` holds the next build. Agents branch from `origin/dev` and PR into `dev`.
- Candidates are built from `dev` and uploaded to internal. Nothing else is uploaded from `dev`.
- `main` holds production. It gets the exact commit of each promoted candidate, and any hotfix.
- Freeze: from a candidate's upload until its promotion, `dev` takes only fixes for the current build.
- Both branches are protected. Direct pushes are blocked, so every change goes through a PR with green CI.
  Use **merge commits** on these PRs. **Never squash or rebase** a candidate into `main`: the candidate
  commit must stay in `main`'s history unchanged, so the released code is exactly what was tested.

### Build and upload a candidate

```bash
git fetch origin
git rev-parse origin/dev            # the candidate commit C; note it
gh workflow run play-release.yml --ref dev -f track=internal -f github_release=true
```

Record the commit the run used: `gh run list --workflow play-release.yml --limit 1` then
`gh run view <run-id> --json headSha --jq .headSha`. This must equal C.

### Promote the candidate commit to main (no hotfix since C)

Run this after the owner's smoke test passes. `C` is the candidate commit recorded above.

```bash
git fetch origin
git merge-base --is-ancestor origin/main C && echo "main is behind C: continue" \
  || echo "main has a commit C lacks: go to the hotfix section, do not promote C"
git push origin C:refs/heads/release/v0.1.<versionCode>
gh pr create --base main --head release/v0.1.<versionCode> \
  --title "release: 0.1.<versionCode> to production" \
  --body "Promotes candidate commit C (versionCode <versionCode>) to main. Merge commit only."
gh pr merge <PR-number> --merge          # merge commit, not --squash or --rebase
git fetch origin
git merge-base --is-ancestor C origin/main && echo "C is on main"
```

Because the release branch points at C, GitHub's merge commit has C as its second parent and leaves C
unchanged. A fast-forward (`git push origin C:main`) would also keep C exact, but branch protection
blocks direct pushes to `main`, so use the PR. If the PR shows a merge with more than C's changes,
stop: `main` moved after C was cut.

Then run **Play promote** as usual (it runs from `main`, see [Promote a release](#promote-a-release-play-promoteyml) in the guide).

### Merge main back into dev

After promotion, `main` contains `dev` at C plus a merge commit, so the merge back is usually a fast-forward:

```bash
git fetch origin
git switch -c chore/2934-merge-main-into-dev origin/dev
git merge --no-ff origin/main -m "chore: merge main into dev after release 0.1.<versionCode>"
gh pr create --base dev --head chore/2934-merge-main-into-dev --title "chore: merge main into dev" \
  --body "Merges main (release 0.1.<versionCode>) back into dev. Merge commit only."
```

Release notes: `app/src/main/play/release-notes/en-AU/default.txt` on `dev` is the next build's notes, and
`main` holds the notes of the release it shipped. Keep dev's copy: if git reports a conflict there, run
`git checkout --ours app/src/main/play/release-notes/en-AU/default.txt && git add` on that file during the
merge (during a merge, `--ours` is dev). Do not edit the notes on `main` to match dev, or the next
merge-back conflicts again. The version name is set on `dev` only, and the versionCode comes from Play,
so a hotfix does not change a version file.

### Hotfix (a fix for production, from main)

1. Branch from `main`: `git fetch origin && git switch -c fix/<issue>-<short-name> origin/main`.
   Commit, then `gh pr create --base main`. Review and CI as usual. Merge with a merge commit or squash.
2. Release from `main`: `gh workflow run play-release.yml --ref main -f track=internal -f github_release=true`.
   Smoke test, then promote with **Play promote**, staged as usual (section 6).
3. Merge main back into dev before the next candidate is cut. Use the merge-back commands above, on a
   branch named for the hotfix issue (`chore/<issue>-merge-main-into-dev`), then PR into `dev`.

### A hotfix lands while a candidate is in internal

If `main` gets a hotfix H after C was cut, C cannot move to `main` by the steps above: `main` has a
commit C lacks, and promoting C would put H into production without testing it together with C.
Do this instead:

1. Ship H on its own (hotfix steps above, through internal, the owner's smoke test, then production).
2. Merge main into dev (merge-back above), so dev contains H.
3. Cut a new candidate C2 from `dev` with a new versionCode, smoke test it, and promote C2 with the
   "Promote the candidate commit" steps, using C2 in place of C.

C is then discarded. Its internal build is never promoted.

## Open items to check in Play Console

- Whether Play allows a staged rollout on a first production release. This runbook assumes it does not, so the
  first release uses `full`.
- Exact halt and resume labels in Play Console. They may change.
