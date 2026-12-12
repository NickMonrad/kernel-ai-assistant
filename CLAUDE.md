@AGENTS.md
@.omp/AGENTS.md

## Usage rules (agents and reviews)

Usage is limited. Follow these on every Jandal session and worker. Where they differ from the delegation and review lines in `.omp/AGENTS.md` or `.docs/agents/delegation.md`, these rules win.

### Sessions
- One session per build. When a build's work is merged or paused, write the handover file and end the session. Start the next build fresh from the handover file; don't carry a long context forward.
- Keep the orchestrator's own turns short. Don't re-run checks that a worker already reported.
- When usage runs short (Nick says so, or the weekly limit is mostly spent well before it resets): stop recurring heartbeats, start no new workers, let running workers finish, then pause until Nick says to resume.

### Workers
- Use the jandal-worker agent (Haiku) for coding, tests, device runs and PR upkeep by default.
- Use a larger model only when the task is high risk (below) or a Haiku worker has failed the same task twice. Say why in the brief.
- At most two workers at a time.

### Reviews, by the PR's risk tier
- Low (docs, tests, copy, small UI, debug-only switches): CI green plus one Haiku review. No Opus review.
- Medium (feature code outside the areas below): one Opus review. Fix its findings without a second round unless a finding was disputed.
- High (QuickIntentRouter and routing, inference and model loading, permissions, anything that changes data or sends messages, release and signing): Opus review, two rounds at most.
- If unsure of the tier, pick the higher one and say so in the PR body.
- Merging still needs Nick's approval, recorded as a PR comment.
