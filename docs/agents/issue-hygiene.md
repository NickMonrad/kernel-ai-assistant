# GitHub issue hygiene

Applies to every issue an agent files. `gh issue create` skips the issue form (`.github/ISSUE_TEMPLATE/jandal_work_item.yml`), so agents follow this file and `docs/agents/agent-issue-body.md`. Use the terms in `GLOSSARY.md`. If two names are in use, pick one and say so under Decisions.

## Issue standard

Body headings, in this order:

- **Problem**: what is wrong or missing, and for whom. One paragraph.
- **Evidence**: logs, repro steps, device and build, links. No personal data: no account names, phone numbers, message contents or raw private logs. Write "n/a" if there is no evidence yet.
- **Proposal**: the intended solution, or "To investigate:" followed by the open questions.
- **Decisions**: settled choices with their source (owner decision with date, ADR, or PR). Write "n/a" if none.
- **Out of scope**: what this issue does not do.
- **Done when**: observable outcomes as a checklist.
- **Testing**: unit tests, device checks (which phone, screen on or off), and evidence to attach. Device rules are in `.docs/agents/risk-based-evidence-policy.md`.
- **Refs**: related issues, PRs and ADRs, and the parent epic as `Parent epic: #N`, or "standalone".

Bugs may merge Problem and Evidence under one heading. Do not invent content to fill a heading.

### Required metadata

Set these when filing. They are labels and fields, not body text.

- **Milestone**: the build the issue targets, or "Tech Debt & Research".
- **One label from each group**: type (`type:bug`, `type:feature`, `type:chore`, `type:spike`, `type:performance`, `type:docs`, `type:refactor`, `type:test`, `type:epic`); size (`size:XS` to `size:XL`); priority (`priority:high`, `priority:medium`, `priority:low`); launch (`launch:blocking`, `launch:post`, `launch:deferred`).
- **Domain labels**: one or more existing labels such as `voice`, `ui`, `testing`, `technical-debt`, `documentation`, `skills`, `memory`. Check the list with `gh label list`. Do not invent a label; if a needed label is missing, say so under Decisions.
- **`go:needs-research`**: add when the architecture is still open.

### Choosing the milestone

A bug goes in the current build only if it meets the triage bar in [`docs/BUILD_PROCESS.md`](../BUILD_PROCESS.md#3-bug-triage). Otherwise file it in the next build or "Tech Debt & Research". Decide this when you file.

### Filing

Copy `docs/agents/agent-issue-body.md` to a temp file, fill in the headings, then file it:

```bash
gh issue create --repo NickMonrad/kernel-ai-assistant \
  --title "fix(voice): short summary" \
  --milestone "Tech Debt & Research" \
  --label "type:bug,size:S,priority:high,launch:blocking,voice" \
  --body-file /tmp/issue-body.md
```

Check the result with `gh issue view <N> --json labels,milestone`.

### Example

Invented for illustration; not a real issue.

```md
## Problem
Lists due reminders show no snooze action on the lock screen, so the user has to unlock the phone to snooze.

## Evidence
n/a

## Proposal
To investigate: whether the reminder notification can carry a snooze action without the full-screen alert path.

## Decisions
n/a

## Out of scope
- Changing the reminder schedule.

## Done when
- [ ] Snooze is available from the lock-screen reminder on the primary test device.

## Testing
- [ ] Unit tests: reminder action mapping.
- [ ] Device validation: primary test device, screen locked.

## Refs
Parent epic: #NNNN
```

## Epic standard

An epic is one issue labelled `type:epic`. The repo has no separate `epic` label. Make an epic when work spans three or more issues or more than one build. Otherwise file a single issue.

Body headings, in this order:

- **Goal**: the outcome, in one to three sentences.
- **Non-goals**: what the epic will not do.
- **Child issues**: a task list (`- [ ] #N title`), in dependency order. Keep it current as children are filed and closed; mark done children `- [x]`. Also add each child as a GitHub sub-issue, which this repo uses.
- **Decisions**: settled choices with their source. When a decision changes, add a dated update rather than rewriting the old one, as #1977 does.
- **Exit criteria**: observable conditions that close the epic.
- **Milestones**: the milestone each child work targets.

### Example

Invented for illustration; not a real epic.

```md
## Goal
Lists reminders work offline and show on the lock screen.

## Non-goals
- Sync to other services.

## Child issues
- [ ] #NNNN lock-screen snooze action
- [ ] #NNNN offline due-date store

## Decisions
- 30 Nov 2026: reminders stay on the app-owned alarm path (ADR-0019).

## Exit criteria
- [ ] Both child issues closed and verified on the primary test device.

## Milestones
- Tech Debt & Research
```