# Production release and update runbook

This runbook covers the first production release of Jandal AI and every update after it. It uses the
workflows described in [Play Store Release Build Guide](../PLAY_RELEASE_BUILD.md). Read that guide
first for building, uploading and the `play-release` and `play-promote` workflows.

Owner decisions (17 Dec 2026) are fixed. This runbook records them. Change them only with the owner.

## 1. Promotion path

```
internal  →  owner smoke test  →  open testing (beta)  →  production
```

- The **same build** (same versionCode) moves through every step. Nothing is rebuilt or re-signed.
- **Closed testing (alpha) is skipped** from now on. Do not publish to it, so it never holds a higher
  versionCode than production.
- The owner's phone stays on **internal** to smoke test each build.
- Open testing (`beta`) is the public "try new features early" channel. It replaces the beta page (#2676).
- Existing closed testers do not need to do anything. Once production has a higher versionCode, Play
  gives them the production build as a normal update. Optional: tell testers on Discord that they can
  leave the test program, or join open testing for early builds.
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
3. **promote-beta.** Run `action=promote-beta` with the internal build's versionCode, after the owner's
   smoke test passes. The environment is `play-release`.
   A 403 on the branch-policy read during this step means the job token lacks permission, not that the
   environment is set up wrong. The check fails closed, so nothing is approved. The plan job already has
   `actions: read`, the scope GitHub documents for the environment endpoints. Check that block before
   changing the environment.
4. **promote-production, first release only.** Run `action=promote-production`, `rollout=full`, with the
   beta build's versionCode. The `full` option is accepted only while production has no release. After
   that it is refused.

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
  -f action=promote-production -f version_code=<beta versionCode> \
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
- The fix goes through the **same path**: internal → owner smoke test → beta → production. The path does not
  change for hotfixes. It can happen on one day if the owner is free.
- Hotfixes are staged like every update (10% → 50% → 100%). `full` is only for the first production release.
  To speed one up, run `rollout-complete` early, with owner approval.
- Once the fix is in production with a higher code, Play offers it to users on the halted build as its
  rollout reaches them.

For what makes a hotfix urgent, see section 10.

## 7. Release notes

- Notes come from the **build milestone**: the milestone on the closing issues is the source. Write them in plain words.
- Keep them short. Say what changed for the user.
- Do not overclaim. Do not promise results the app has not measured. Do not list internal work the user cannot see.
- Use **English only**, in `app/src/main/play/release-notes/en-AU/default.txt`, merged to `main` before the
  upload run (see [PLAY_RELEASE_BUILD.md](../PLAY_RELEASE_BUILD.md#release-steps)).
- Promotion keeps the notes already on the release. The promote job removes this checkout's next-build notes
  first.
- Keep the 6 GB recommendation wording consistent with the website and listing ("works best with 6 GB RAM
  or more", a recommendation, not a requirement).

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
with fixes batched into it. Every update goes through internal, beta and a staged rollout.

A **hotfix** is urgent when any of these holds:

- a crash or ANR threshold from section 4 is breached on the current release;
- a core flow is broken for most users (chat, voice, or startup);
- data is lost or exposed, or there is a security problem;
- Play sends a policy or technical-quality notice that needs a fix.

For urgent hotfixes, halt first, then ship the fix (section 6). For anything else, wait for the next batch.

## Open items to check in Play Console

- Whether Play allows a staged rollout on a first production release. This runbook assumes it does not, so the
  first release uses `full`.
- Exact halt and resume labels in Play Console. They may change.
