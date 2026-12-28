# Testing Documentation

## Current operational docs

| Document | Purpose |
|----------|---------|
| [`docs/automated-testing.md`](../automated-testing.md) | Primary operational index — harness commands, supported phases, report inspection, on-device validation, CI vs on-device evidence, failure interpretation |
| [`docs/adb-testing.md`](../adb-testing.md) | Device setup, build & install, logcat filters, TTFT benchmarking, memory monitoring, wireless debugging, and the S21 `permission_flows` instrumented suite |
| [`docs/testing/test-evidence-schema.md`](./test-evidence-schema.md) | Normalised evidence schema, `ci` vs `on_device` definitions, field reference |
| [`.docs/agents/test-evidence-workflow.md`](../../.docs/agents/test-evidence-workflow.md) | Agent guidance on evidence lifecycle — generation, reporting, publishing, dashboard |
| [`docs/testing/llm-tools-harness.md`](./llm-tools-harness.md) | Deep reference for the `llm_tools` harness phase — markers, assertions, troubleshooting |
| [`docs/testing/s21-model-readiness.md`](./s21-model-readiness.md) | S21 model readiness preflight — after reinstall, run this before accepting model-backed ADB evidence |
| [`litertlm-0171-device-validation.md`](./litertlm-0171-device-validation.md) | S21/S23 Ultra baseline-versus-0.17.1 device procedure for issue #31; currently prepared, not run |
| [`2879-gate-run-s21.md`](./2879-gate-run-s21.md), [`2879-gate-run-s23u.md`](./2879-gate-run-s23u.md) | Phone runs for the prompt diet (#2879), the thinking cap (#2884) and the need for chat summaries (#2881); one plan per phone, run by `scripts/device/gate_run.py`; first phone runs done on the S21 and S23U, prompts 21 to 35 have no pass criteria yet |
| `scripts/generate_permission_flow_evidence.py` | Converts `permission_flows` connected-test XML into #1113 normalised JSON/CSV/Markdown evidence |

## Design / specification docs

These documents were written during earlier phases and contain design proposals,
coverage matrices, or test specifications that are not fully implemented. They are
retained for reference but may contain stale assumptions.

| Document | Status | Description |
|----------|--------|-------------|
| [`automated-test-specification.md`](./automated-test-specification.md) | **Design / Draft** (#427) | Comprehensive test coverage matrix with proposed ADB, UI Automator, and manual tests. Many items predate the current harness structure. |
| [`nl-test-specification.md`](./nl-test-specification.md) | **Design / Living** | Implementation-agnostic natural-language test cases written without knowledge of regex patterns or routing internals. |
| [`harness-metrics-dashboard-design.md`](./harness-metrics-dashboard-design.md) | **Dashboard integration complete** (#1224, #1237) | Metrics summariser + dashboard cards for evidence validity, failure buckets, device context, stuck-mode, and artifact links. |

## Historical audits

| Document | Date | Description |
|----------|------|-------------|
| [`481-outcomes-review.md`](./481-outcomes-review.md) | 2025-07-19 | Hallucination guard outcomes audit — reviewed QIR param gaps, ChatViewModel C2 guard, NL coverage |
| [`issue-audit.md`](./issue-audit.md) | 2025-07-18 | Open issues audit — 61 issues reviewed during Sprint 3 |

## PR-specific test plans

These manual test plans were written for specific pull requests and are retained
as historical documentation only.

| Document | PRs | Description |
|----------|-----|-------------|
| [`PR-72-settings-model-info-selection.md`](./PR-72-settings-model-info-selection.md) | #72, #74 | Settings: model info display and manual E-2B/E-4B selection |
| [`PR-95-100-101-102-testing.md`](./PR-95-100-101-102-testing.md) | #95, #100, #101, #102 | Complex LaTeX rendering, onboarding, system prompt, Gemini Flash fallback |

## Dashboard and `test-results` branch

Agent steps for generating and publishing evidence are in `.docs/agents/test-evidence-workflow.md`; this section covers the dashboard and the `test-results` branch.

| Component | Location | Purpose |
|-----------|----------|---------|
| Evidence storage | `test-results` branch | Durable evidence snapshots by source/PR/release |
| Dashboard builder | `scripts/build_test_dashboard.py` | Static site from `test-results/results/` |
| Dashboard deployment | GitHub Pages (`github-pages` env) | Published by `publish-test-dashboard.yml` |
| Evidence publisher | `scripts/publish_test_evidence.py` | Validates and writes evidence to `test-results` |
| Manual publish workflow | `.github/workflows/publish-test-evidence.yml` | Dispatch → publish → dashboard rebuild |
| PR-number-first workflow | `.github/workflows/publish-pr-test-evidence.yml` | PR number → resolve run/artifact → publish → rebuild |
| Dashboard workflow | `.github/workflows/publish-test-dashboard.yml` | Manual dispatch, push to main, or `repository_dispatch` |

The dashboard workflow requires `test-results/results/`. A missing or unreadable branch, or a checkout without `results/`, fails before Pages packaging and is never replaced with an empty directory. An existing empty `results/` renders an intentionally empty dashboard; the local builder enforces the same rule.

The `test-results` branch needs deletion and force-push protection, with no required status checks or PR reviews, so publishers can append directly. If admin permissions don't allow setting it via API: **Settings → Rules → Rulesets → New branch ruleset**, target `test-results`, enable **Restrict deletions** and **Block force pushes**, leave merge/status requirements off.

Non-goals: evidence is not a merge gate; no auto-publish on every push; no external analytics or client-side telemetry; no PR comments from the pipeline; no self-hosted device runner; local/on-device publishes don't refresh the dashboard by themselves.

## Related issues

- [#1118](https://github.com/NickMonrad/kernel-ai-assistant/issues/1118) — This documentation update
- [#1113](https://github.com/NickMonrad/kernel-ai-assistant/issues/1113) — GitHub-native test evidence dashboard for CI and on-device results
- [#427](https://github.com/NickMonrad/kernel-ai-assistant/issues/427) — Living test document (comprehensive QA gate)
- [#1107](https://github.com/NickMonrad/kernel-ai-assistant/issues/1107) — LLM tools harness and `llm_tools` marker logic
