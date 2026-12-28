# Architecture decision records

An ADR records that a decision was made and why. Specs say how the system behaves now; an ADR says why it is
shaped that way, so nobody "fixes" a deliberate choice or re-proposes an alternative that was already rejected.

## When to write one

Write an ADR only when all three are true:

1. **Hard to reverse.** Changing your mind later costs real work (a runtime, a storage format, a licence position).
2. **Surprising without context.** A reader of the code would ask "why did they do it this way?"
3. **A real trade-off.** There were genuine alternatives, and one was picked for specific reasons.

If any is missing, skip the ADR. Behaviour contracts go in the specs listed in [`../SPEC_INDEX.md`](../SPEC_INDEX.md),
and work tracking stays in GitHub issues. An ADR links to the issue, PR and evidence that support it; it does not
copy them.

## Format

File name: `NNNN-short-slug.md`, numbered from the highest existing number plus one. Numbers are never reused.

```md
---
status: accepted            # proposed | accepted | deprecated | superseded by ADR-NNNN
date: YYYY-MM-DD            # the day the decision was made, not the day it was written up
decided-by: owner           # or the PR / issue where it was agreed
---

# {Short title of the decision}

{1–3 sentences: the context, what was decided, and why.}

## Considered options        <!-- optional: only when the rejected options are worth remembering -->

## Consequences              <!-- optional: only for non-obvious downstream effects -->

## References                <!-- issues, PRs, evidence, the spec section that implements it -->
```

An ADR can be one paragraph. Do not edit an accepted ADR's decision. To change it, write a new ADR and set the old
one's status to `superseded by ADR-NNNN`. Fixing typos and adding references is fine.

## Index

| ADR | Decision | Status |
|---|---|---|
| [0001](0001-executorch-shared-runtime.md) | asr4all STT runs on ExecuTorch INT8 through one shared `:core:executorch` runtime | accepted |
| [0002](0002-generation-service-holds-for-speech.md) | The reply's generation service stays up while the reply is spoken, with a time limit | accepted (keeps speech alive; does not remove chunk gaps, #2267) |
| [0003](0003-local-first-no-cloud-inference.md) | Inference runs on the device; network use is limited to named, bounded exceptions | accepted |
| [0004](0004-resident-gemma-on-litert-lm.md) | Gemma-4 E4B/E2B is the one resident language model, on the GPU through LiteRT-LM | accepted |
| [0005](0005-memory-room-sqlite-vec-arctic.md) | Memory lives in Room; sqlite-vec holds a rebuildable cosine index of Arctic Embed vectors | accepted |
| [0006](0006-wasm-skills-no-os-capabilities.md) | Third-party code gets no OS capabilities, only domain-scoped host bridges (Wasm deferred, see ADR-0018) | accepted |
| [0007](0007-models-in-app-specific-external-storage.md) | Downloaded models live in app-specific external storage (they do not survive uninstall) | accepted |
| [0008](0008-drop-functiongemma.md) | No second resident model for device actions: FunctionGemma-270M is dropped | accepted |
| [0009](0009-deterministic-routing-before-llm.md) | Requests go through a deterministic router before the language model | accepted |
| [0010](0010-user-mediated-sms-and-email.md) | Jandal drafts SMS and email; the user sends them | accepted |
| [0011](0011-wake-word-openwakeword-whisper-verifier.md) | "Hey Jandal" uses an openWakeWord detector and a Whisper tiny.en verifier | accepted |
| [0012](0012-tts-engines-and-cori-default.md) | Speech output: Piper Cori by default, Android TTS on low-power, Inflect and Kokoro optional | accepted |
| [0013](0013-nz-english-place-name-pronunciations.md) | Common NZ English pronunciations, chosen by ear, not attempted te reo Māori | accepted |
| [0014](0014-clean-room-asr4all-engine.md) | The asr4all speech engine is a clean-room implementation | accepted |
| [0015](0015-repo-native-specs.md) | Specs stay as repo-native Markdown with an authority index, not OpenSpec | accepted |
| [0016](0016-onnx-runtime-retention.md) | Keep ONNX Runtime alongside ExecuTorch; no convergence | accepted |
| [0017](0017-licence-position.md) | GPLv3 Sherpa/eSpeak ships with a source bundle; the wake word ships on a non-commercial basis | accepted |
| [0018](0018-extension-strategy.md) | Extensions use MCP, bundled JS skills and prompt-only skills; Wasm is deferred | accepted |
| [0019](0019-app-owned-alarms-and-exact-alarm.md) | Alarms and timers run on Jandal's own clock backend; exact alarms use USE_EXACT_ALARM | accepted |
| [0020](0020-release-scope-for-models-and-voices.md) | A model, voice or speech engine ships in release only after four gates | accepted |
| [0021](0021-read-and-reply-to-messages.md) | Jandal will read the user's messages and reply to them (method open) | proposed (#1822) |
| [0022](0022-gpu-activation-precision.md) | GPU engines use FP32 activations on Qualcomm flagships with 10 GiB+ RAM and on MID_RANGE phones, except a MID_RANGE reload on a locked phone; everything else keeps the LiteRT default | accepted |
| [0023](0023-router-lead-frame-clause-pipeline.md) | The quick-command router strips leads, splits clauses and checks each clause's frame before it matches an intent | proposed (#2623) |
| [0024](0024-low-power-timed-background-engine-release.md) | On LOW_POWER devices, release the inference engine a fixed delay after the app goes to the background | accepted |
| [0025](0025-chat-context-sliding-window-then-compaction.md) | Chat context: a lean sliding window now, then idle-time compaction with provenance (Build 15); phase 2 dropped 29 Dec 2026 | accepted |
