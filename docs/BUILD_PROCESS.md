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
| Work in waves | Agents take issues in waves. Each issue gets its own branch, PR, independent review and CI. See section 5. | Coordinating agent assigns and verifies. Worker agents build and fix. Opus reviews. |
| Feature freeze | The build stops taking new features. After the freeze, only bugs that meet the triage bar (section 3) go in. | Owner decides when to freeze. |
| Release candidate | `main` at a known commit becomes the candidate. Agents test it and file what they find. | Agents. |
| Golden journeys | Run the golden-journey validation (#1329) on the S21 and the S23U. Evidence format: [test-evidence-workflow.md](../.docs/agents/test-evidence-workflow.md). | Agents, on the test phones. |
| Play internal | Upload the candidate to the internal track. See [PLAY_RELEASE_BUILD.md, Release steps](PLAY_RELEASE_BUILD.md#release-steps). | Agents prepare the release notes PR. The upload needs the owner's explicit approval. |
| Owner smoke test | The owner installs the internal build on their own phone and checks it. | Owner. |
| Promotion | The same build moves internal, then open testing (beta), then production. Each step needs the owner's approval. Closed testing (alpha) is no longer on the path (owner, 17 Dec 2026, #2678). See [production-runbook.md](play-store/production-runbook.md). | Owner approves each step. Agents dispatch the workflow and watch vitals. |
| Close out | Move the build's open issues to the next build or `Tech Debt & Research`. Finish the release notes. Close the milestone. | Agents do it; the owner checks the release notes. |

## 3. Bug triage

We log every bug. The current build takes a bug only if it meets at least one of these:

1. **Crash, hang, or data loss or corruption.**
2. **A core flow fails for a common, realistic phrasing.** Core flows: chat, voice in and out, alarms, timers, reminders, lists, memory save/recall/forget, and the call and SMS hand-off.
3. **A wrong action, or a false statement with consequences.** Examples: the wrong time or day is set; Jandal says it changed something when it did not; Jandal acts on a stale offer.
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

After the freeze, only bugs that meet the triage bar go into the build.

A build is ready to release when all of these hold:

- no open bug in the build milestone meets the triage bar;
- CI is green on `main`;
- the golden journeys pass on the S21 and the S23U.

## 5. Merge rules (summary)

The full rules are in [.omp/AGENTS.md](../.omp/AGENTS.md), "Usage rules" and "Branches, commits, PRs".

- Every PR needs an independent Opus review.
- Router PRs go round until the review is clean. They also need the router golden-table run on the S21 ([router-golden-table.md](testing/router-golden-table.md)).
- Merge on a clean review plus green CI. Never use GitHub auto-merge.

## 6. Open points for the owner

These are not settled by the existing docs or decisions. Each needs an owner answer before this doc states a rule.

1. **When to freeze.** Is the freeze a date, a point in the issue list (for example, all planned features merged), or an owner call each time?
2. **Release-candidate cadence.** How often do we cut a new candidate during testing: after each fix, once a day, or when the triage-qualifying list is empty?
3. **Hotfix builds.** The runbook says a hotfix takes the same Play path (internal, smoke test, beta, staged production). Does a hotfix also skip the plan, waves and freeze steps, and does it need the full golden journeys on both phones, or a smaller check?
4. **Golden journeys on both phones.** The golden-journey record holds one device. Do we need two passing records (S21 and S23U), and does a `manual_remaining` or `partial` journey block the release?
5. **Router device test phone.** [router-golden-table.md](testing/router-golden-table.md) allows the S21 or the S23U. Should router PRs require the S21 only?
6. **Promotion path wording.** This doc follows the 17 Dec 2026 decision: internal, then open testing (beta), then production, with closed testing dropped. Confirm that is still the path.
7. **Pulling issues in after the freeze.** When the owner pulls a non-qualifying issue into a frozen build, does it reset the release-candidate testing?
