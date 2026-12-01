# Jandal AI Assistant — Agent Context

Android-native, local-first AI assistant (app name "Jandal AI"). All inference is on-device: LiteRT-LM for Gemma, LiteRT for embeddings and the intent classifier, ExecuTorch, ONNX Runtime. Kotlin host. **Repo:** `NickMonrad/kernel-ai-assistant` | **Min SDK:** 35 | **Debug package:** `ai.jandal.assistant.debug` (Kotlin packages stay `com.kernel.ai.*`).

## Architecture

```
User input → QuickIntentRouter (regex + MiniLM, <5ms)
           ↘ no match → Gemma-4 E-4B / E-2B (GPU resident)
```

| Model | Role | Loading |
|-------|------|---------|
| Gemma-4 E-4B / E-2B | Reasoning + tool calling (~3.4GB), thinking mode | Eager, E-4B first |
| Arctic Embed M v1.5 | 768-dim RAG embeddings, sqlite-vec cosine indexes | Lazy on first RAG query |
| all-MiniLM-L6-v2 int8 | Zero-shot intent classifier | Lazy, null fallback |

Backend fallback: NPU → GPU → CPU. Room is the canonical memory store. Short-term memory is the LiteRT KV cache, summarised recursively at 80% capacity.

Modules: `settings.gradle.kts` is the list; `.docs/agents/repo-map.md` says what each holds.

## Hard constraints

- No cloud LLM inference. User-enabled integrations may use the network only within their existing contracts.
- Inference runs on `LlmDispatcher`, never `Dispatchers.Main`.
- Engine init is serialised by `initializationMutex` in `LiteRtInferenceEngine`; keep every init path behind it.
- `tryExecuteToolCall()`: an unknown skill or malformed JSON falls back to plain text, never a crash.
- `safeTokenCount()` nudges powers-of-2 token counts down ~2.4% (Adreno reshape buffer bug); route token counts through it.
- Context is managed by recursive summarisation, never truncated.
- SMS and email go through user-mediated `ACTION_SENDTO` with `smsto:`/`mailto:` URIs, never silent sends or generic share Intents.
- Wasm is deferred (ADR-0018). When it lands, capabilities come only from Kotlin host bridge functions; no generic `fetch()`.
- Regex must be Android ICU-compatible: JVM unit tests pass on syntax that crashes on device (#1968). See `.docs/agents/validation.md`.
- UI: touch targets ≥ 48×48dp, contrast 4.5:1 body / 3:1 large text, 8dp grid.
- No broad formatting-only diffs.

## Agent working model

Start from the issue, its acceptance criteria and the existing code. Make the smallest change that satisfies them. Proceed on settled decisions and safe, reversible steps; escalate only an unresolved decision, an inaccessible prerequisite, or a destructive action not already authorised.

Work inline by default. Delegate when the user asks, or when two or more workstreams can progress independently under a shared contract you have already defined. The active agent owns scope, design, integration, final validation, full-diff review and the PR. A session coordinating directly with the owner hands self-contained changes to OMP agents: see `.docs/agents/paseo-delegation.md`.

Task briefs carry: the objective and source issue/PR, scope boundaries, acceptance criteria, the tests and device checks to run, and `Do not merge — wait for review.` Point at this file for conventions; don't restate it.

OMP `task` tool: leave `effort` and model selection to the configured agent definitions and `task.agentModelOverrides` unless the user asks otherwise; no nested delegation by default. When isolated-task integration fails, recover from the retained patch or task branch (`.docs/agents/failure-handling.md`).

## Branches, commits, PRs

- Work in a task worktree, never a shared `main` checkout. Check `git branch --show-current` and `git worktree list` first; create one with `git worktree add ~/.omp/wt/<task-name> <branch>` only if needed.
- Branch from `origin/main` as `<type>/<issue>-<short-name>` (e.g. `fix/2241-cancel-retry-voice-mode`).
- Commit: `type(#issue): short description`, types `feat`, `fix`, `refactor`, `docs`, `test`, `chore`, `ci`.
- PR body: `Closes #N`, risk tier, evidence (`.docs/agents/evidence-manifest.md`). After opening, merge `main` in if behind and check each CI job.
- The repo has no GitHub auto-merge. Merge only with the owner's approval. End implementation handoffs with **Do not merge — wait for review.**
- Review path: human or ChatGPT/Claude review plus repo evidence. GitHub Copilot review is not used and not authoritative.
- CI publishes a preview `app-debug.apk` to prerelease `pr-<number>` on every PR, and `debug-latest` from `main`. That is standing-authorised. Production signing, release publishing and Play submission each need explicit approval.

## Build and test

```bash
./gradlew :module:testDebugUnitTest      # narrowest first; see validation.md
./gradlew assembleDebug / lint
adb -s <serial> install -r app/build/outputs/apk/debug/app-debug.apk   # never ./gradlew installDebug
adb -s <serial> logcat -s KernelAI
```

- Unit tests: JUnit 5 + MockK in `src/test/`; mock `InferenceEngine`. When the issue or risk tier needs real-model device validation, run it and report the model and backend tested. Coroutine tests set `Dispatchers.setMain` to a test dispatcher. Compose UI tests: `src/androidTest/`.
- CI runs lint, unit tests, debug build and an androidTest compile only: no devices, no real models.
- Device work (serials, house rules, lock protocol): `.docs/agents/risk-based-evidence-policy.md`, Device Handling Rules. S23U is primary, S21 second; never the Honor.
- Evidence: CI generates it. Publish to `test-results` only when asked, under the **PR** number (`gh pr view --json number --jq .number`), not the issue number. See `.docs/agents/test-evidence-workflow.md`.
- Prefer `rtk` (`rtk test|lint|log|err|summary <cmd>`, `rtk git diff`) for output-heavy commands; use raw output when filtering hides a failure.
- Prefer `lsp` for symbols and call sites; targeted text search otherwise. When changing shared routing, normalisation, persistence or lifecycle paths, check the existing consumers.

Performance targets: cold start < 1s (show progress past 2s); frames ≤ 16ms, jank < 1%, a 700ms frozen frame is critical; Play Vitals crash < 1.09%, ANR < 0.47%.

## Agent memory

Consult `memory://root` before unfamiliar-module work when available. Store only durable, non-obvious knowledge not already in this file or an on-demand doc.

## On-demand docs

Read a doc when its trigger applies:

- **Choosing checks** before a PR: `.docs/agents/validation.md`; risk tier and device evidence: `.docs/agents/risk-based-evidence-policy.md`
- **Reviewing** a PR: `.docs/agents/review-checklist.md`, plus the matching section of `.docs/agents/review-gates.md` (voice, LiteRT, permissions, test harness, navigation/UI, wallpaper/theme)
- **Evidence** publishing or PR evidence: `.docs/agents/test-evidence-workflow.md`, `.docs/agents/evidence-manifest.md`
- **Device debugging**, logs, ADB: `.docs/agents/debugging.md`
- **Delegating** to OMP agents via Paseo: `.docs/agents/paseo-delegation.md`
- **Blocked** or failed delegated work: `.docs/agents/failure-handling.md`
- **Several valid approaches**: `.docs/agents/decision-heuristics.md`
- **Finding files** by area: `.docs/agents/repo-map.md`
- **New screen** or UI pattern: `docs/UX_PATTERNS.md`; model-facing screens: `docs/model-availability-ux-patterns.md`
- **Skills**: `docs/agents/skill-reference.md`; save-memory routing: `docs/agents/save-memory-routing.md`; thinking mode: `docs/agents/thinking-mode.md`
- **Filing issues**: `docs/agents/issue-hygiene.md`
- **Specs and ADRs**: `docs/SPEC_INDEX.md`, `docs/adr/`; roadmap: `docs/ROADMAP.md`
