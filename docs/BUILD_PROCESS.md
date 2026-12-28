# Build process, release flow and bug triage

This doc covers how a build is planned, worked, frozen and released, and which bugs a build takes. Other docs cover the details of each step. This doc links to them and does not repeat them.

- Filing issues: [docs/agents/issue-hygiene.md](agents/issue-hygiene.md)
- Building and uploading to Play: [docs/PLAY_RELEASE_BUILD.md](PLAY_RELEASE_BUILD.md)
- Promotion, staged rollout, halts and hotfixes: [docs/play-store/production-runbook.md](play-store/production-runbook.md)
- Branches, commits, PRs, reviews and merges: [.omp/AGENTS.md](../.omp/AGENTS.md) and [CONTRIBUTING.md](../CONTRIBUTING.md)
- Risk tiers, test devices and device rules: [.docs/agents/risk-based-evidence-policy.md](../.docs/agents/risk-based-evidence-policy.md), [.docs/agents/validation.md](../.docs/agents/validation.md)
- Delegating work to agents: [.docs/agents/delegation.md](../.docs/agents/delegation.md)

## 1. What a build is

A build is a GitHub milestone named `Build N — <theme>`, for example `Build 14 — wake word and te reo voice`. The milestone description states the build's goal.

- Every issue gets a milestone when it is filed: a build, or `Tech Debt & Research`. See [issue-hygiene.md](agents/issue-hygiene.md#required-metadata).
- The Play release notes come from the build milestone. The closing issues in the milestone are the source. See [production-runbook.md, section 7](play-store/production-runbook.md#7-release-notes).

## 2. Lifecycle

| Step | What happens | Who |
|---|---|---|
| Plan | Set the theme, the goal and the first issue list. Create the milestone. | Owner sets the theme and goal. Agents draft the issue list; the owner approves it. |
| Work in waves | Agents take issues in waves. Each issue gets its own branch, PR, independent review and CI. Reviewed changes that need a phone are tested in batches. See section 6. | Coordinating agent assigns and verifies. Worker agents build and fix. Opus reviews. |
| Feature freeze | The freeze is the first release candidate. From its upload until it is promoted to `main`, `dev` takes only current-build fixes. See section 4 and the [branch rules](play-store/production-runbook.md#branches-dev-main-and-hotfixes). | Agents finish the planned work first. |
| Release candidate | A known commit on `dev` becomes the candidate, built and uploaded to internal from `dev`. Agents test it and file what they find. Cut a new candidate only when no open current-build bug meets the triage bar, so each candidate is a real candidate for the owner's smoke test. | Agents. |
| Golden journeys | Run the golden-journey validation (#1329) on the S21 and the S23U. Each phone needs its own passing record. See section 4 for partial journeys. Evidence format: [test-evidence-workflow.md](../.docs/agents/test-evidence-workflow.md). | Agents, on the test phones. |
| Play internal | Upload the candidate to the internal track. See [PLAY_RELEASE_BUILD.md, Release steps](PLAY_RELEASE_BUILD.md#release-steps). | Agents prepare the release notes PR. The upload needs the owner's explicit approval. |
| Owner smoke test | The owner installs the internal build on their own phone and checks it. | Owner. |
| Promotion | The same build moves from internal straight to production, after the owner's smoke test. Each step needs the owner's approval. Once Google has approved it and it is live, the candidate's exact commit moves to `main` by a merge-commit PR (see the branch rules). Closed testing (alpha) and open testing (beta) are not on the path (owner decision, 21 Dec 2026; see [#2677](https://github.com/NickMonrad/kernel-ai-assistant/issues/2677) and [#2678](https://github.com/NickMonrad/kernel-ai-assistant/issues/2678)). See [production-runbook.md](play-store/production-runbook.md). | Owner approves each step. Agents dispatch the workflow and watch vitals. |
| Close out | Move the build's open issues to the next build or `Tech Debt & Research`. Finish the release notes. Close the milestone. | Agents do it; the owner checks the release notes. |

## 3. Bug triage

We log every bug. The current build takes a bug only if it meets at least one of these:

1. **Crash, hang, or data loss or corruption.**
2. **A core flow fails for a common, realistic phrasing.** Core flows: chat, voice in and out, alarms, timers, reminders, lists, memory save/recall/forget, and the call and SMS hand-off.
3. **A wrong action, or a false statement with consequences.** Examples: the wrong time or day is set; Jandal says it changed something when it did not; Jandal acts on a stale offer. Rule 3 applies to any wrong time or day for a phrasing a user would plausibly say. How common the phrasing is only matters for rule 2.
4. **A Play policy, privacy, permissions or store-listing requirement.**
5. **A regression since the last release.**
6. **A fix that already has a PR nearly done.**

Everything else goes to the next build or to `Tech Debt & Research`. That includes rare phrasings, polish, review follow-ups and enhancements. The owner can pull any issue into the current build.

### When to triage

Triage happens when the bug is filed. The person or agent who files it sets the milestone by the rules above.

### Review findings

A review can find rare leftover cases after the main fix is right. File those as follow-up issues in the next build. Do not hold the PR for another review round over them. A finding that meets the triage bar still blocks the PR.

### Why we do this

Release-candidate testing finds about ten small bugs a day. If the build had to fix every one, it would never finish. The triage bar decides when a build is done.

## 4. Freeze and done criteria

The freeze is the first release candidate. When the first candidate goes to Play internal, the planned work must be done. After that, only bugs that meet the triage bar go into the build.

When the owner pulls an issue that does not meet the bar into a frozen build, the next candidate includes it. It does not restart validation of flows it does not touch. Its own flow gets a golden-journey check. (Agent default; the owner may change it.)

A build is ready to release when all of these hold:

- no open bug in the build milestone meets the triage bar;
- CI is green on `dev` at the candidate commit;
- the golden journeys pass on the S21 and the S23U, with a passing record for each phone.

A `partial` or `manual_remaining` journey does not block the release if both hold:

- the release record or the release notes say what was not covered;
- the journey is not a core flow (section 3, rule 2).

## 5. Hotfix builds

A hotfix uses a lighter process and keeps the checks.

- Skip the plan, the waves and the freeze.
- Keep the independent Opus review and green CI.
- Run the golden journeys for the affected flows on one phone.
- The owner smoke tests the internal build before promotion.

The Play path is the same as for any build. See [production-runbook.md, section 6](play-store/production-runbook.md#6-hotfix-path).

## 6. Merge rules (summary)

The full rules are in [.omp/AGENTS.md](../.omp/AGENTS.md), "Usage rules" and "Branches, commits, PRs".

- Every PR needs an independent Opus review.
- Router PRs go round until the review is clean. They also need the router golden-table run on the S21 ([router-golden-table.md](testing/router-golden-table.md)). The S21 is the lower-end phone, so it covers ICU regex and timing. Use the S23U only when the S21 is unavailable, and say so in the PR.
- Merge on a clean review plus green CI. Never use GitHub auto-merge.
- Changes that need a phone test are tested and merged in batches of about 10 to 15. Really risky changes go alone. See "Batch testing" in the [evidence policy](../.docs/agents/risk-based-evidence-policy.md#batch-testing).
