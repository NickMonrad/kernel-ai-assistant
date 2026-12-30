# Delegating work to subagents

How a coordinating session in this repo hands a self-contained task to a separate agent. Read this when a task should run in parallel or in the background, or when the owner asks for "a sub-agent".

## When to delegate

This guide covers how to delegate. For when, follow `.omp/AGENTS.md`, "Agent working model". In addition, the owner has asked that a coordinating session working with them directly (for example, Claude Code acting as an orchestrator) hand self-contained changes (an issue, a fix, a PR) to subagents rather than doing them inline, so the coordinating conversation stays focused. Quick reads, single edits, and decisions the owner still has to make are not delegated.

OMP or Codex sessions that coordinate work have no `Agent` tool. They use their own task tool (OMP: the `task` rule in `.omp/AGENTS.md`) and follow the same worker and review rules.

## Use workers

Pick the worker per .omp/AGENTS.md, "Usage rules (agents and reviews)" (owner, 16 Dec 2026).

### Claude Code subagents

**Model rule (owner's standing instruction).** Always pass `model` explicitly. Without it, a subagent gets its agent definition's model or a configured default, and otherwise the coordinator's model.

| Work | `model` | Notes |
|---|---|---|
| Coding, fixes, device runs, research, reading code, summarising logs | `"haiku"` (latest Claude Haiku) | The default for Claude Code subagent work. |
| Every code review, security review or verification of another agent's work; design questions; hard debugging where Haiku already failed | `"opus"` (latest Claude Opus) | Reviews are read-only. Fixes from a review go back to the agent that owns the PR, not to the Opus reviewer. Pass `effort: "high"` for reviews. |

Use the latest released version of each model; never Haiku 4.5 or older. Never use Fable for subagents unless the owner asks.
Don't use `subagent_type: "fork"` for delegated work: a fork ignores `model` and runs on the coordinator's model.

**Isolation.**
- Any agent that edits files gets `isolation: "worktree"`, so it never touches another agent's checkout. Tell it to branch from `origin/dev` (hotfixes: `origin/main`; local branches can be stale) as `<type>/<issue>-<short-name>`.
- For an existing PR, tell it to fetch the PR head into its worktree. Push with `git push origin HEAD:<pr-branch>`, where `<pr-branch>` comes from `gh pr view <N> --json headRefName -q .headRefName`. Never create a new remote branch.
- Read-only reviewers and investigators may skip isolation only if they read the PR with `gh pr diff`, `gh pr view` and `git show <sha>:<path>`, and never check out a branch. A reviewer that needs the PR tree checked out gets `isolation: "worktree"`.

**Running and steering.**
- Subagents run in the background and report back when they finish. Don't poll them.
- Send a follow-up or correction with `SendMessage` to the agent's ID. A message reaches the agent at its next step, not mid-command.
- Stop a runaway agent with `TaskStop`.
- A subagent lives inside the coordinator's session. If that session or the host restarts, the agent is gone; only what it committed or left in its worktree survives. So every brief must tell the agent to commit and push at each milestone (code done, tests green, device evidence in), and to keep the PR body current. A replacement agent then restarts from the branch, not from scratch.
- Device work: the agent takes and releases the phone lock exactly as the Device lock protocol in `.docs/agents/risk-based-evidence-policy.md` says, and follows the other device rules there. Paste those rules into the brief, because a subagent does not load the on-demand docs by itself.

**Separate sessions.** For a long job the owner wants to open, watch or steer directly (a multi-hour soak, for example), start it as its own Claude Code session instead of a subagent, with the same model rule.

## What a brief must contain

The agent knows only what the brief says. Include:

1. The issue number, or the goal and acceptance criteria.
2. The files or area to start from, and anything already ruled out.
3. What "done" looks like: tests to run, and whether to open a draft PR and against which base.
4. A pointer to `.omp/AGENTS.md` for commit, PR and review conventions, rather than restating them. Subagents load it through `CLAUDE.md`; point at it rather than restating it.
5. Devices: the device lock, battery and heat limits, stay-awake setting and install rules from `.docs/agents/risk-based-evidence-policy.md`, pasted into the brief.
6. Secrets: never read, print or copy `keystore.properties`, the upload keystore or the Play service-account key.
7. Scope boundaries: what the agent must not touch.
   Also: make only the changes the issue asks for. List any other change (an added guard, check, caveat, fallback, scope, or wording in user-facing or legal text) under "Unrequested changes" in the PR body, or leave it out. Never add one silently, and never drop a change the work needs. Not unrequested: tests, imports, migrations and doc updates the change needs, or anything `.omp/AGENTS.md` or the review checklist requires.
8. Commit and push at each milestone, and keep the PR body current (see Running and steering).
9. Router or text-pattern work: paste the standard probes from `quality-rules.md`, or point at it (subagents don't load on-demand docs themselves).
10. End the brief with: Do not merge — wait for review.

## Review brief template

Every code-review agent gets this brief, whatever tool runs it. Fill the placeholders and paste the block as `<brief>`.

```text
Review PR #<N> (<owner/repo>) at head <sha>. Linked issue: #<issue>. Acceptance criteria: <paste from the issue>.
Re-review: <no | yes: previous findings with IDs; scope = those findings plus commits after <previous sha>>.
Risks from the coordinator: <one per line, PR-specific>.
Gates: <gate names from the key below that the diff touches>.

Read-only: do not edit, commit, push, comment on GitHub or start workflow runs. Run as the latest Claude Opus with high thinking. State the model ID you ran as, and put anything you cannot confirm under Not verified. Check every claim against a primary source (code file:line, AOSP or platform docs, CI logs) and cite it.

Report three axes separately:
1. Standards: apply .docs/agents/review-checklist.md and each matching section of .docs/agents/review-gates.md.
2. Spec: check the diff against the linked issue's acceptance criteria and, on re-review, against each previous finding.
   Then list every change the issue (or, with no issue, the stated goal) did not ask for (added guards, checks, caveats, fallbacks, wording in user-facing or legal text, wider scope), and say whether the PR body names it; on re-review, only in commits after the previous sha. An unrequested change the PR body does not name is a High finding. Not unrequested: tests, imports, migrations and doc updates the change needs, or anything `.omp/AGENTS.md` or the review checklist requires.
3. Failure modes: for each risk above, say how it fails in production, on real devices, and with real install sources (Play, adb install -r, sideload).

Output, in this order:
**Verdict:** merge | fix first | don't merge
**Findings:** ranked Critical > High > Medium > Low; each with file:line, the problem and the exact fix.
**Standards:** per-item results.
**Spec:** per-criterion results, then unrequested changes (each: file:line, named in the PR body yes/no).
**Failure modes:** per-risk results.
**Not verified:** what you could not check, and why.

Do not merge — wait for review.
```

Gate key (name → section of `.docs/agents/review-gates.md`; what the diff touches):
- `voice` → "Voice (STT / TTS / VAD / wake-word)": STT, TTS, VAD, wake word, audio focus, voice mode
- `litert` → "LiteRT / model handling": LiteRT engine or session, model load/warmup, backend fallback, `safeTokenCount`
- `permissions` → "Permissions": runtime permission prompts, repair or revocation, Settings bridges
- `test-harness` → "Test harness": `scripts/adb_skill_test.py`, evidence scripts and schema, pre-flight oracle
- `navigation-ui` → "Navigation / UI": navigation graph, settings flows, dialogs and sheets, back stack, layout or theme
- `wallpaper-theme` → "Wallpaper / theme": wallpaper picker, save/restore/delete, dynamic colour, dark mode, theme persistence

## Fix rounds

A fix brief goes to the agent that owns the PR (see "Model rule" above; fixes go to Haiku, not the Opus reviewer). It must include:
- the reviewer's findings, with their probes;
- "test what your fix loosens": run the probes that the fix could over-match, not only the new ones;
- "re-run all earlier rounds' probes";
- Router or text-pattern work: paste the standard probes from `quality-rules.md`, or point at it (subagents don't load on-demand docs themselves).

Re-reviews after round 1 check the fix diff plus the earlier probes, not the whole PR again. The probe rules are in `quality-rules.md`.

## Legacy: OMP agents through Paseo

Agents started through Paseo before 10 Dec 2026 may still be finishing their PRs. Manage them with the `paseo` CLI until they are done (`paseo ls`, `paseo logs <id> --tail N`, `paseo send <id> "<message>"`, `paseo stop <id>`, `paseo archive <id>`). Smaller work now starts new Paseo agents on the local Qwen4 model first (see "Use workers"). For Claude-model OMP agents, use `paseo run --provider omp/anthropic/claude-haiku-5-5 --new-workspace worktree --base origin/dev --new-branch <branch> --mode full --title "<title>" --no-wait "<brief>"`. For reviews, use the latest Opus that Paseo lists, currently `--provider omp/anthropic/claude-opus-5-6 --thinking high --worktree-mode checkout-pr --pr-number <N>`. Tell OMP agents to poll in waits of 300 s or less: in practice an OMP agent that waits about 10 minutes without output fails with "OMP provider idle deadline exceeded". A Paseo session listed as `closed` may only be asleep: send a harmless ping and read the transcript before reusing it.

## After merge: clean up

Abandoned worktrees filled the disk on 2 Dec 2026 (225+ worktrees, about 240 GB), which crashed agents and corrupted APK builds. Clean up as you go.

**Orchestrator (whoever runs `gh pr merge`).** Right after the merge succeeds, remove that PR's worktrees: the builder's, fixers' and reviewers'.
- Claude Code subagent worktrees: the harness removes a worktree the agent left unchanged. For one with commits, run `git -C <main checkout> worktree remove <path>`, then `git -C <main checkout> worktree prune`, once the PR is merged or closed.
- Paseo workspaces (legacy agents): identify the PR's workspaces with `paseo workspace ls --json`. Keep only those whose `git -C <cwd> rev-parse HEAD` equals the PR's `headRefOid`, or whose branch equals `headRefName` exactly (ignore a `-N` suffix only after confirming the SHA). Don't archive the workspace you are running in until last. Run the checks below before archiving. Then run `paseo workspace archive <wks_id>`: this archives the workspace's agents (interrupting running ones) and terminals. Paseo removes the worktree directory and its git registration once no active workspace references it. Re-run `paseo workspace ls` to confirm it is gone.
- Non-Paseo worktrees: `git -C <main checkout> worktree remove <path>`, then `git -C <main checkout> worktree prune`.
- Closed, unmerged PRs: the same cleanup, once the owner has closed the PR.
- Sweep with the tool: run `scripts/cleanup-worktrees.sh` (dry run, changes nothing), read the table, then run `scripts/cleanup-worktrees.sh --apply`. It removes only worktrees whose PR is merged or closed and that have no uncommitted, ignored or unpushed work, and prunes stale Gradle output. Branches survive a worktree removal. No-PR entries under `.claude/worktrees/agent-*` are KEPT by design; clean those by hand after the merge.

**Only a merged or closed PR makes a worktree removable.** A branch contained in `origin/dev` or `origin/main`, a clean tree, or no commits does not: a new branch with no commits looks exactly like that. Never remove a worktree that has uncommitted changes other than build output, commits not on the PR's remote branch, no PR yet, an open PR, or any agent that isn't archived (Paseo; idle agents count) or is still running (Claude Code subagent). Report it instead.

**Each agent, when its task finishes.**
- Delete the temporary copies you made: worktrees you added with `git worktree add` (under `~/.omp/wt/` or `/tmp`, removed with `git worktree remove` then `git worktree prune`), APK copies, and scratch builds.
- Legacy Paseo agents: archive them with `paseo archive <agent>` when finished.

**Before any build:** the disk check in `.omp/AGENTS.md`, Build and test.
