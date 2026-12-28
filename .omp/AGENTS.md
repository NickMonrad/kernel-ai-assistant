# Jandal AI Assistant — Agent Context

Android-native, local-first AI assistant (app name "Jandal AI"). All inference is on-device: LiteRT-LM for Gemma, LiteRT for embeddings and the intent classifier, ExecuTorch, ONNX Runtime. Kotlin host. **Repo:** `NickMonrad/kernel-ai-assistant` | **Min SDK:** 35 | **Debug package:** `ai.jandal.assistant.debug` (Kotlin packages stay `com.kernel.ai.*`).

## Architecture

```
User input → Tier 2: QuickIntentRouter (regex + MiniLM, <5ms)
           ↘ no match → Tier 3: Gemma-4 E-4B / E-2B (GPU resident)
```

|Model|Role|Loading|
|---|---|---|
|Gemma-4 E-4B / E-2B|Reasoning + tool calling (~2.5GB E-2B, ~3.5GB E-4B), thinking mode|Eager, E-4B first|
|Arctic Embed M v1.5|768-dim RAG embeddings, sqlite-vec cosine indexes|Lazy on first RAG query|
|all-MiniLM-L6-v2 int8|Zero-shot intent classifier|Lazy, null fallback|

Backend fallback: NPU → GPU (Adreno 740) → CPU. Room is the canonical memory store. Short-term memory is the LiteRT KV cache. When it nears the window, the chat resets it and replays the fixed prompt plus the most recent turns that fit (a sliding window). The main trigger is a projected 75% of the window. Older turns stay in Room, and same-chat search can bring back relevant ones (#2875). Exact recall is not guaranteed.

Modules: `settings.gradle.kts` is the list; `.docs/agents/repo-map.md` says what each holds.

## Hard constraints

- No cloud LLM inference. User-enabled integrations may use the network only within their existing contracts.
- Inference runs on `LlmDispatcher`, never `Dispatchers.Main`.
- Engine init is serialised by `initializationMutex` in `LiteRtInferenceEngine`; keep every init path behind it.
- FunctionGemma-270M is deprecated: do not load it at startup or wire new features to it.
- `tryExecuteToolCall()`: an unknown skill or malformed JSON falls back to plain text, never a crash.
- `safeTokenCount()` nudges powers-of-2 token counts down ~2.4% (Adreno reshape buffer bug); route token counts through it.
- Context: history is trimmed only by the chat's reset paths: the projected-75% proactive reset, the turn-count cap, the tool-turn and pre-send fit checks, and overflow recovery. Each replays the fixed prompt plus the most recent turns that fit the `ContextWindowManager` budget. Dropped turns stay in Room, and same-chat search can bring them back (#2875). Exact recall is not guaranteed. Don't add other trimming paths. Summarising older turns inside a long chat (compaction) was considered and dropped (#1594); unlimited chat length is not a goal. Episodic memories made from closed chats are separate and stay.
- SMS and email go through user-mediated `ACTION_SENDTO` with `smsto:`/`mailto:` URIs, never silent sends or generic share Intents.
- Wasm is deferred (ADR-0018). When it lands, capabilities come only from Kotlin host bridge functions; no generic `fetch()`.
- Regex must be Android ICU-compatible: JVM unit tests pass on syntax that crashes on device (#1968). See `.docs/agents/validation.md`.
- UI: touch targets ≥ 48×48dp, contrast 4.5:1 body / 3:1 large text, 8dp grid.
- No broad formatting-only diffs.

## Agent working model

Start from the issue, its acceptance criteria and the existing code; make the smallest change that satisfies them. Proceed on settled decisions and safe, reversible steps. Escalate only an unresolved decision, an inaccessible prerequisite, or an unauthorised destructive action.

Work inline by default. Delegate when the user asks, or when two or more workstreams can progress independently under a contract you have already defined. The active agent owns scope, design, integration, final validation, full-diff review and the PR. Delegate to workers per "Usage rules" below; Claude Code subagent mechanics: `.docs/agents/delegation.md`. Task briefs carry the objective and source issue/PR, scope, acceptance criteria, tests and device checks, and `Do not merge — wait for review.` Point at this file; don't restate it.

OMP sessions only (OMP's own `task` tool; Claude Code's Agent tool always takes an explicit `model`, see `delegation.md`): leave `effort` and model selection to configured agent definitions and `task.agentModelOverrides`; pass no per-call `model`; no nested delegation by default. If isolated-task integration fails, recover from the retained patch or branch (`.docs/agents/failure-handling.md`).

## Usage rules (agents and reviews)

Usage is limited. Follow these on every Jandal session and worker.

### Sessions
- One session per build. When a build's work is merged or paused, write the handover file and end the session. Start the next build fresh from the handover file; don't carry a long context forward.
- Keep the orchestrator's own turns short. Don't re-run checks that a worker already reported.
- When usage runs short (the owner says so, or the weekly limit is mostly spent well before it resets): stop recurring heartbeats, start no new workers, let running workers finish, then pause until the owner says to resume.

### Workers
- For smaller work, use Paseo agents on the local Qwen4 model (`omp/llama.cpp/Qwen4-35B-A3B-UD-Q4_K_XL`; free; at most 2 at a time) first.
- Use Claude Code Haiku subagents (the jandal-worker agent) when both Qwen4 slots are busy, for work Qwen4 can't do, or after Qwen4 stalls twice on the same task.
- Opus only for reviews, design and hard debugging. No Haiku-only reviews.
- Fixes after a review go back to the agent that owns the PR. The coordinator coordinates and verifies, and does not make the fixes.

### Reviews and merges
- Opus reviews every PR. Low-risk PRs (docs, tests, copy, small UI, debug-only switches) get one Opus round.
- Small review fixes: the coordinator checks them against the diff and merges without a re-review. Big fixes get another Opus round.
- Medium and high risk keep follow-up rounds as needed. High risk: router, inference and model loading, permissions, anything that changes data or sends messages, release and signing.
- If unsure of the tier, pick the higher one and say so in the PR body.
- Merge: a clean independent review plus green CI, then squash-merge (promotion, merge-back and batch PRs: merge commit, see runbook Branches). No approval comment needed. Phone-tested PRs merge in batches, see below. Voice PRs also need listening or device evidence. Report merges to the owner.
- Phone tests run per batch, not per PR (owner decision, 24 Dec 2026): combine 10 to 15 reviewed changes that are not really risky in one test app, run one set of checks, merge them together. A really risky change is tested and merged by itself. Rules: "Batch testing" in `.docs/agents/risk-based-evidence-policy.md`.
- Clear the phone-test queue first: when more than about 15 reviewed PRs wait for a phone, start no new features. Safety fixes and work already under way go on. (Agent default; the owner may change it.)

## Branches, commits, PRs

- Work in a task worktree, never a shared `main` checkout. Check `git branch --show-current` and `git worktree list` first; add one with `git worktree add ~/.omp/wt/<task-name> <branch>` only if needed.
- Branch from `origin/dev` (hotfixes: `origin/main`) as `<type>/<issue>-<short-name>` (e.g. `fix/2241-cancel-retry-voice-mode`). `docs/`, `refactor/` and `chore/` may omit the issue (see CONTRIBUTING.md).
- Commit: `type(#issue): short description`; types `feat`, `fix`, `refactor`, `docs`, `test`, `chore`, `ci`.
- PR body: `Closes #N`, risk tier, evidence (`.docs/agents/evidence-manifest.md`), and "Unrequested changes" (each change the issue, or with no issue the stated goal, did not ask for, or "None"). PRs target `dev` (hotfixes: `main`). After opening, merge the base if behind and check each CI job.
- No GitHub auto-merge. Merge per the Usage rules section above. End implementation handoffs with **Do not merge — wait for review.**
- Review path: an independent Opus review (see Usage rules) plus repo evidence. Do not request GitHub Copilot Review; treat Copilot-generated reviews as non-authoritative.
- CI publishes `app-debug.apk` to prerelease `pr-<number>` after each successful PR CI run (not for `ci-validation-only` PRs), and `debug-latest` from `dev`. Both are standing-authorised. Production signing, release publishing and Play submission each need explicit approval.

## Build and test

- Narrowest check first: `./gradlew :module:testDebugUnitTest` (see validation.md). Install with `adb -s <serial> install -r app/build/outputs/apk/debug/app-debug.apk`, never `./gradlew installDebug`. Logs: `adb -s <serial> logcat -s KernelAI`.
- Before any build, run `df -h /home`; below ~50 GB free, stop and report rather than build.
- Unit tests: JUnit 5 + MockK in `src/test/`; mock `InferenceEngine`; never make network calls. Coroutine tests set `Dispatchers.setMain`. Compose UI tests: `src/androidTest/`.
- When the issue or risk tier needs real-model device validation, run it and report the model and backend tested.
- CI runs lint, unit tests, debug build and an androidTest compile only: no devices, no real models.
- Instrumented runs on a phone: follow `.docs/agents/validation.md`, not a bare `connectedDebugAndroidTest`.
- Devices (serials, house rules, lock protocol): `.docs/agents/risk-based-evidence-policy.md`. S23U is primary, S21 second; never the Honor. All Jandal data on the S21 and S23U is test data, and agents may change any setting there; restore settings and app permissions that affect later runs. Never uninstall or clear the Play build, never alter other apps' content, and never touch remote accounts without authorisation.
- Evidence: CI generates it. Publish to `test-results` only when asked, under the **PR** number (`gh pr view --json number --jq .number`), never the issue number. See `.docs/agents/test-evidence-workflow.md`.
- Output and search tools (`rtk`, `lsp`): `.docs/agents/validation.md`.

## Agent memory

Consult `memory://root` before unfamiliar-module work when available. Store only durable, non-obvious knowledge not already in this file or an on-demand doc.

## On-demand docs

Paths are under `.docs/agents/` unless shown. Read one when its trigger applies:

- Checks before a PR, risk tiers, devices: `validation.md`, `risk-based-evidence-policy.md`
- Reviewing: `review-checklist.md` (includes performance targets) plus the matching section of `review-gates.md`
- Evidence publishing: `test-evidence-workflow.md`, `evidence-manifest.md`
- Device debugging, logs, ADB: `debugging.md`
- Delegation (a coordinating session hands self-contained changes to Claude Code subagents): `delegation.md`; blocked or failed delegated work: `failure-handling.md`
- After a PR merges or closes, or your task finishes: "After merge: clean up" in `delegation.md`
- Several valid approaches: `decision-heuristics.md`; finding files: `repo-map.md`
- New screen or UI pattern: `docs/UX_PATTERNS.md`; model-facing screens: `docs/model-availability-ux-patterns.md`
- Skills: `docs/agents/skill-reference.md`; save-memory routing: `docs/agents/save-memory-routing.md`; thinking mode: `docs/agents/thinking-mode.md`
- Planning a build, triaging a bug, cutting a release: `docs/BUILD_PROCESS.md`
- Filing issues: `docs/agents/issue-hygiene.md`; domain terms: `GLOSSARY.md` (use these names in issues and docs)
- Specs, ADRs, roadmap: `docs/SPEC_INDEX.md`, `docs/adr/`, `docs/ROADMAP.md`
- Writing or fixing code (router especially): `quality-rules.md`
