# Review Checklist

Load this during code review. Select the applicable items — not all items apply to every review.
For subsystem-specific guidance, see the matching section of `.docs/agents/review-gates.md`.
Review output follows the review brief template in `.docs/agents/delegation.md` (Review brief template).

## Structure & Scope
- [ ] Issue number referenced in PR body (`Closes #N`)
- [ ] Parent epic referenced (if applicable)
- [ ] Branch name follows `<type>/<issue>-<short-name>` (`docs/`, `refactor/`, `chore/` may omit the issue; see CONTRIBUTING.md)
- [ ] Scope is clear and out-of-scope items are documented
- [ ] Every change the issue (or, with no issue, the stated goal) did not ask for (added guard, check, caveat, fallback, scope, or wording in user-facing or legal text) is named in the PR body; an unnamed one is a High finding. Not unrequested: tests, imports, migrations and doc updates the change needs, or anything `.omp/AGENTS.md` or the review checklist requires.
- [ ] Risk tier is declared (Low / Medium / High)
- [ ] No GitHub Copilot Review requested or used as merge signal

## Build & Code Quality
- [ ] Applicable checks from `.docs/agents/validation.md` and the risk policy pass (docs-only changes do not require Android builds)
- [ ] Each CI job's result checked
- [ ] No new lint warnings or deprecations introduced
- [ ] No broad formatting-only diffs
- [ ] No secrets, credentials, or hardcoded tokens

## Tests
- [ ] Router or text-pattern PR: check the probe results in the PR body first, against `quality-rules.md`
- [ ] Targeted unit tests added/updated for changed code
- [ ] Existing tests still pass (regression)
- [ ] Test evidence attached matches risk tier
- [ ] Device model and Android version noted (if device-tested)
- [ ] Regex changes use only Android ICU-compatible syntax (no `(?U)`/`(?U:…)` or `Pattern.UNICODE_CHARACTER_CLASS`) and are covered by an androidTest that compiles and runs the pattern, run on an emulator (`connectedDebugAndroidTest`) or a phone (`adb install -r` + `am instrument -w`, see `validation.md`) because CI only compiles it (#1968)

## Security & Memory Safety
- [ ] SMS/email composers preserve safe, user-mediated `ACTION_SENDTO` behaviour
- [ ] Inference on `LlmDispatcher`, not `Dispatchers.Main`
- [ ] Engine init stays behind `initializationMutex`
- [ ] LiteRT session isolation verified (if applicable)
- [ ] Permission paths covered: first-run, denied, revoked, repair (if new permission)
- [ ] Native, model and bitmap resources released after use; Room cursors closed; coroutine scopes cancelled when a ViewModel clears
- [ ] No Context captured in Compose code or ViewModels
- [ ] Arctic Embed M v1.5 and Gemma-4 not held in memory together unless verified on device (OOM risk on 8 GB)
- [ ] Quantised model weights loaded (mobile-QAT INT2/INT4/INT8), never FP32 weights (GPU activation precision is a separate choice, see [ADR-0022](../../docs/adr/0022-gpu-activation-precision.md)); `libOpenCL.so` declared for the GPU delegate (`app/src/main/AndroidManifest.xml`)
- [ ] Native skills check permissions before acting

## Docs
- [ ] ROADMAP.md reviewed / updated (if user-visible or roadmap-relevant change)
- [ ] SPECIFICATION.md reviewed / updated (if architecture change)
- [ ] AGENTS.md reviewed / updated (if agent-workflow change)
- [ ] UX_PATTERNS.md reviewed / updated (if new UI pattern)

## Limitations
- [ ] Known limitations declared in PR body
- [ ] Required follow-up issues tracked when remaining work blocks acceptance
- [ ] Compatibility assessed where released/external consumers actually depend on changed contracts

## Performance targets

- Cold start < 1s (show progress past 2s). Frames ≤ 16ms; a 700ms frozen frame is critical; jank < 1% of frames.
- Google Play Vitals: crash rate < 1.09%, ANR rate < 0.47%.
