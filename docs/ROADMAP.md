# Jandal AI — Roadmap

> **Last updated:** 2026-12-04 (planned the LFM3 bake-off restart in #2336)
>
> This is the living roadmap for Jandal AI. It tracks what's been built, what's next,
> and what's planned. If you have ideas, [open an issue](https://github.com/NickMonrad/kernel-ai-assistant/issues/new)
> and it'll get woven in here.

---

## Technical Stack

| Component | Technology |
|-----------|-----------|
| **Language** | Kotlin |
| **UI** | Jetpack Compose + Material 3 |
| **Min SDK** | API 35 (Android 15) |
| **DI** | Hilt |
| **Persistence** | Room + sqlite-vec (NDK) |
| **Inference** | LiteRT + LiteRT-LM |
| **Chat model** | Gemma-4 E-4B / E-2B |
| **Embeddings** | Arctic Embed M v1.5 (WordPiece + TFLite INT8; shipped via #1559) |
| **Intent router (simple)** | `QuickIntentRouter` (Kotlin regex, zero memory, <5ms) |
| **Intent recovery** | `IntentRecoveryOrchestrator` (deterministic slot extraction, risk-gated execution) |
| **Intent router (complex)** | Gemma-4 native SDK tool calling (`@Tool`) + constrained decoding |
| **Vector search** | sqlite-vec 0.1.9 via bundled SQLite 3.49.2 |
| **Wasm runtime** | Chicory (pure JVM) |
| **Test device** | Samsung Galaxy S23 Ultra (SD 8 Gen 2, 12GB RAM) is the primary test device; S21 Exynos (Mali GPU, 8GB RAM) is used only for named gates and extra capacity |

---

## v0.1 Play Store release candidate 🔄 Active

[#1014](https://github.com/NickMonrad/kernel-ai-assistant/issues/1014) and the `launch:blocking` label are the source of truth for the frozen v0.1 release scope.

Current release gates are deliberately narrow:

- [#1329](https://github.com/NickMonrad/kernel-ai-assistant/issues/1329) — release-candidate golden-journey validation;
- [#1447](https://github.com/NickMonrad/kernel-ai-assistant/issues/1447) — ship one higher-quality local TTS option, with current candidate safety/evidence in #1449 and #1485;
- [#441](https://github.com/NickMonrad/kernel-ai-assistant/issues/441) — Play Store, legal, and policy readiness through #1260–#1264, including #1474 under the licence/SBOM track.
- [#1495](https://github.com/NickMonrad/kernel-ai-assistant/issues/1495) — Lists long-item and hyperlink usability: bounded URL presentation, tappable links, practical long-item editing, and unchanged local/Nextcloud text.
- [#1787](https://github.com/NickMonrad/kernel-ai-assistant/issues/1787) — resolve list-add pronouns from explicit current/prior user-turn items; clarify when missing or ambiguous and never create lists from unresolved pronouns.
- [#1555](https://github.com/NickMonrad/kernel-ai-assistant/issues/1555) — Nextcloud Login Flow v2: browser-based account authorization as the preferred setup path, with manual app-password entry retained as fallback.
- [#1548](https://github.com/NickMonrad/kernel-ai-assistant/issues/1548) — Nextcloud task-list sharing management from Jandal for bound Lists, using Nextcloud's existing user/group ACL model.

### Immediate implementation sequence

This is the current engineering execution queue, not a redefinition of the launch gates; [#1014](https://github.com/NickMonrad/kernel-ai-assistant/issues/1014) remains authoritative for what blocks the v0.1 release.

Completed from the previous sequence: #1555, #1548, #1582 and #1581.

1. [#1593](https://github.com/NickMonrad/kernel-ai-assistant/issues/1593) — harden model tool discovery (`load_skill` → `run_intent`), via PR #1603 — `launch:pre`
2. [#1617](https://github.com/NickMonrad/kernel-ai-assistant/issues/1617) — S21 history budget underestimates the fixed prompt, causing LiteRT Status 9 mid-conversation — `launch:pre`
3. [#1605](https://github.com/NickMonrad/kernel-ai-assistant/issues/1605) — lexical tool-query detection suppresses conversation history on recall prompts — `launch:pre`
4. [#1586](https://github.com/NickMonrad/kernel-ai-assistant/issues/1586) — Lists: use the full item details surface when creating top-level and child items, via PR #1628 — `launch:pre`
5. [#1613](https://github.com/NickMonrad/kernel-ai-assistant/issues/1613) — enable speculative decoding (MTP) by default, via PR #1614 — `launch:pre`
6. [#31](https://github.com/NickMonrad/kernel-ai-assistant/issues/31) — upgrade LiteRT-LM to 0.18.0 and validate, via PR #1608
7. [#1618](https://github.com/NickMonrad/kernel-ai-assistant/issues/1618) — app-visible time to first token far exceeds engine TTFT; per-turn GPU conversation reset removed in #1703 (PR #2422), TTFT re-check after #31 — `launch:pre`
8. Return to the remaining #1014 release-evidence / Play-readiness work: [#1329](https://github.com/NickMonrad/kernel-ai-assistant/issues/1329) golden-journey validation, then legal and Play items (#1521, #1474, #1263, #1262).

`launch:pre` items are attempted before v0.1 but are not release gates. Any that do not land are recorded under Known Issues for the v0.1 release notes.

This sequence may be interrupted only by a newly discovered release blocker or regression.

Wake-word battery and reliability qualification are complete for v0.1. Broader permission orchestration (#1140), evidence-platform work (#1113), living voice QA (#824), and wake-word optimisation (#1395) are post-launch unless a new release-candidate regression proves otherwise.

### Build 6: closed-test feedback (onboarding and guidance)

Goal: make first run easy enough that testers can onboard unaided before public tester recruiting. This is closed-test onboarding polish and does not change the frozen #1014 v0.1 launch scope. Tracking issue: [#1866](https://github.com/NickMonrad/kernel-ai-assistant/issues/1866).

| Issue | Summary |
|-------|---------|
| [#1855](https://github.com/NickMonrad/kernel-ai-assistant/issues/1855) | Setup wizard: ask before any model download (Wi-Fi by default), choose speech in and out, and set up "Hey Jandal". |
| [#1857](https://github.com/NickMonrad/kernel-ai-assistant/issues/1857) | Models screen grouped by role with a Still needed card; plain-English purpose for each model (e.g. Arctic Embed = memory and search); E-2B shown as a smaller option, not as missing, when E-4B is installed. |
| [#1858](https://github.com/NickMonrad/kernel-ai-assistant/issues/1858) | Default-assistant loop: "set as default" opens the system page instead of re-prompting; in-app permission requests. |
| [#1853](https://github.com/NickMonrad/kernel-ai-assistant/issues/1853) | Android native speech stalls with online recognition off, and phones without Google services. Agreed fix: automatically fall back to Zipformer when Android native fails and Zipformer is downloaded, saved setting unchanged, and the user sees a note when the fallback happens. |
| [#1859](https://github.com/NickMonrad/kernel-ai-assistant/issues/1859) | Contact not found (e.g. "call my wife"): explain aliases and link straight to adding one. |
| [#1860](https://github.com/NickMonrad/kernel-ai-assistant/issues/1860) | Birthday or date not found: say when calendar or contact sync is off and link to turn it on. |
| [#1850](https://github.com/NickMonrad/kernel-ai-assistant/issues/1850) | Mic-ready cue: a clear visual "speak now" state and a haptic tick when the recognizer is ready (plus a soft audible cue), and a pre-roll buffer so words spoken up to ~500 ms early are not lost. |
| [#1852](https://github.com/NickMonrad/kernel-ai-assistant/issues/1852) | NZ place names: pronunciation lexicon for speech output and better recognition (e.g. "Petone"). |
| [#1854](https://github.com/NickMonrad/kernel-ai-assistant/issues/1854) / [#1856](https://github.com/NickMonrad/kernel-ai-assistant/pull/1856) | GitHub tester APKs: closed-test builds also published as signed APKs on GitHub Releases for Obtainium. |
| [#1026](https://github.com/NickMonrad/kernel-ai-assistant/issues/1026) | Speaker icon on Quick Action cards to play or stop TTS, reusing the sentence playback from #1842. |
| [#1864](https://github.com/NickMonrad/kernel-ai-assistant/issues/1864) | Friendly reply instead of a raw "Unknown intent" error (PR [#1865](https://github.com/NickMonrad/kernel-ai-assistant/pull/1865)). |
| [#942](https://github.com/NickMonrad/kernel-ai-assistant/issues/942) | Calendar: read events (e.g. "what's on this week"), which testers asked for. Creating events is an owner decision, not part of this build. |
| [#1867](https://github.com/NickMonrad/kernel-ai-assistant/issues/1867) | Welcome screen: the + button covers the download card and tips, and overlaps the Actions tab FAB; add bottom spacing. |
| [#1868](https://github.com/NickMonrad/kernel-ai-assistant/issues/1868) | Voice output: choosing Piper gets Cori straight away; Inflect row no longer shows a fake download; updated installs move off Android TTS. |
| [#1869](https://github.com/NickMonrad/kernel-ai-assistant/issues/1869) | Welcome card disappears after the first chat with no way back; keep download progress visible on Chats. |
| [#1870](https://github.com/NickMonrad/kernel-ai-assistant/issues/1870) | Support log on Honor/MagicOS has nothing from Jandal; include Jandal's own recent events. |
| [#1871](https://github.com/NickMonrad/kernel-ai-assistant/issues/1871) | Spoken list confirmation rushes the item ("…shopping list milk" with no pause). |
| [#1872](https://github.com/NickMonrad/kernel-ai-assistant/issues/1872) | Weather reply is slow to start speaking; measure where the time goes and fix the biggest delay. |
| [#1873](https://github.com/NickMonrad/kernel-ai-assistant/issues/1873) | Easy ways to stop Jandal talking: a volume key stops speech, Stop on the notification, shorter replies (part 1 of #1381). |
| [#1877](https://github.com/NickMonrad/kernel-ai-assistant/issues/1877) | Beta test page: "Join our Discord" link (PR [#1878](https://github.com/NickMonrad/kernel-ai-assistant/pull/1878)). |

Later / design: [#1862](https://github.com/NickMonrad/kernel-ai-assistant/issues/1862) — personal speech corrections (teach Jandal what you said vs what it heard). Not for build 6; needs design first. [#1874](https://github.com/NickMonrad/kernel-ai-assistant/issues/1874) — barge-in: "Hey Jandal" or "stop" interrupts speech via echo cancellation (part 2 of #1381), after build 6.

Follow-ups outside the build 6 milestone: [#1875](https://github.com/NickMonrad/kernel-ai-assistant/issues/1875) (sanitise intent and param logging) and [#1876](https://github.com/NickMonrad/kernel-ai-assistant/issues/1876) (`ChatViewModel` failure branches ignore `fallThroughToModel`).

---

## Phase 1: Core On-Device Chat ✅ Complete

Working chat app with Gemma-4 running entirely on-device.

| Task | Status | PR |
|------|--------|----|
| Project scaffold (9 Gradle modules) | ✅ Done | #3 |
| LiteRT-LM inference engine (NPU→GPU→CPU fallback) | ✅ Done | #5 |
| Model download manager (WorkManager, resume, progress) | ✅ Done | #6 |
| Chat UI (streaming tokens, thinking mode, conversations) | ✅ Done | #7, #8 |
| Hardware tier detection (Flagship/Mid/Compat) | ✅ Done | #8 |
| ADB device testing on S23 Ultra | ✅ Done | — |
| GPU alignment guard (`safeTokenCount`) — avoids LiteRT reshape::Eval bug at powers-of-2 token counts | ✅ Done | #221 |
| GPU kernel cache (serialized OpenCL kernels) | ✅ Done | #221 |
| Foreground service OOM protection during GPU init | ✅ Done | #221 |

---

## Phase 2: Local Semantic Memory (RAG) ✅ Complete

The assistant remembers facts across sessions using on-device vector search, with a
tri-tiered memory architecture inspired by the
[Memory Blueprint (#14)](https://github.com/NickMonrad/kernel-ai-assistant/issues/14).

### Memory Architecture Overview

```
┌─────────────────────────────────────────────────────────┐
│                    Prompt Assembly                       │
│                                                         │
│  [System Prompt]                                        │
│  [User Profile]          ← always injected              │
│  [Active Sliding Window] ← Tier 1: current conversation │
│  [Current User Prompt]   ← prepended with RAG context:  │
│    [Core Memories]       ← Tier 3: retrieved by RAG     │
│    [Episodic Memories]   ← Tier 2: retrieved by RAG     │
└─────────────────────────────────────────────────────────┘
```

### Tasks

| Task | Status | PR | Notes |
|------|--------|----|-------|
| sqlite-vec NDK integration | ✅ Done | #11 | Bundled SQLite + sqlite-vec as `libkernelvec.so` |
| EmbeddingGemma-300M integration | ✅ Done | #12 | Historical Phase 2 delivery: LiteRT Interpreter + SentencePiece tokenizer, SM8550 NPU model. Superseded by #1559 / Arctic Embed M v1.5 + cosine retrieval. |
| RAG pipeline (basic) | ✅ Done | #13 | `RagRepository`: index + retrieve + inject context. Cross-conversation recall working! |
| User profile (Tier 3 foundation) | ✅ Done | #23 | Singleton profile entity, injected into every prompt, manually editable |
| Cancel generation fix | ✅ Done | #28 | Clears stuck spinner + resets LiteRT conversation state |
| Structured prompt assembly + context window | ✅ Done | #77, #79 | Layered prompt (system→profile→episodic→window→user). KV cache management with 75% proactive reset. |
| Runtime context in system prompt | ✅ Done | #81, #82 | `[Runtime]` block: model name, backend (GPU/NPU/CPU), device info. Timing fix for backend resolution. |
| Smart chat titles ([#15](https://github.com/NickMonrad/kernel-ai-assistant/issues/15)) | ✅ Done | #80, #83 | `generateOnce()` API with directive system prompt. `.lines().first()` cleanup, mutex leak fix. |
| Full markdown rendering ([#36](https://github.com/NickMonrad/kernel-ai-assistant/issues/36), [#26](https://github.com/NickMonrad/kernel-ai-assistant/issues/26)) | ✅ Done | #61, #63 | Custom Compose markdown renderer: headings, bold, italic, code blocks, links, lists. |
| UI polish pass ([#22](https://github.com/NickMonrad/kernel-ai-assistant/issues/22), [#25](https://github.com/NickMonrad/kernel-ai-assistant/issues/25), [#27](https://github.com/NickMonrad/kernel-ai-assistant/issues/27)) | ✅ Done | #62, #64, #68 | Back/home button, last message persistence, keyboard gap fix. |
| Model selection ([#18](https://github.com/NickMonrad/kernel-ai-assistant/issues/18)) | ✅ Done | #72, #76 | E-2B/E-4B chooser in Settings, DataStore persistence, snackbar confirmation. |
| Model persistence ([#20](https://github.com/NickMonrad/kernel-ai-assistant/issues/20)) | ✅ Done | #57 | Models stored in app-specific external storage (`getExternalFilesDir`). Kept on update; deleted on uninstall (see [ADR-0007](adr/0007-models-in-app-specific-external-storage.md)). |
| Fun loading screens ([#13](https://github.com/NickMonrad/kernel-ai-assistant/issues/13)) | ✅ Done | #85 | 13 themed 3-step narratives (Kernel Kitchen, Techno-Wizard, Star Trek, etc.), animated transitions. |
| Episodic + Core memory tiers | ✅ Done | #101 | Split flat index into episodic (volatile) + core (permanent). Separate vec0 tables. Room DB v3→v4. |
| Memory management UI | ✅ Done | #102 | Core memories CRUD, episodic memory browser, stats. MemoryViewModel, MemoryScreen in Settings. |
| Bulk delete core memories ([#110](https://github.com/NickMonrad/kernel-ai-assistant/issues/110)) | ✅ Done | — | Multi-select + delete in the core memories list in Memory UI |
| Conversation search ([#151](https://github.com/NickMonrad/kernel-ai-assistant/issues/151)) | ✅ Done | #156 | Search bar on conversations list, filters by title with NULL guard and LIKE wildcard escaping. |
| RAG context framing | ✅ Done | #159 | Added framing instruction header, updated section labels to `[Core Memories — permanent facts about the user]` and `[Episodic Memories — recalled from a past conversation]`. |
| Core memory RAG-only ([#160](https://github.com/NickMonrad/kernel-ai-assistant/issues/160)) | ✅ Done | #162 | Removed core memories from system prompt. Core memories are retrieved by semantic RAG; current Phase B Arctic limits and separate identity/Kiwi vibe thresholds are documented in [the #1559 calibration report](research/1559-arctic-phase-b-calibration.md). |
| Fun loading screens v2 ([#96](https://github.com/NickMonrad/kernel-ai-assistant/issues/96)) | ✅ Done | — | Folded into Jandal visual identity (#226) |
| SM8550 Qualcomm AI Engine delegate ([#44](https://github.com/NickMonrad/kernel-ai-assistant/issues/44)) | ⏭️ Superseded | — | #1559 replaces the EmbeddingGemma runtime with Arctic Embed M v1.5; the old SM8550-specific EmbeddingGemma delegate task no longer applies. |

### Key Design Decisions

- **Embedding model:** Phase 2 originally shipped EmbeddingGemma; issue #1559 Phase B replaced the active RAG runtime with Arctic Embed M v1.5. The validated assets are anonymously downloadable from the public rolling GitHub release `model-arctic-embed-m-v1.5-current`; exact Phase B sizes and SHA-256 provenance are recorded in the calibration report. GitHub release immutability is not a launch gate. Long-term publication to `litert-community` is tracked in #1563.
- **Tokenizer:** Arctic's uncased WordPiece vocabulary and pure-Kotlin tokenizer are active; the former SentencePiece path is historical only.
- **Separate databases**: Room (`kernel_db`) for relational data, native SQLite (`kernel_vectors.db`)
  for vectors — because Room doesn't support sqlite-vec's vec0 virtual tables
- **Graceful degradation**: embedding engine returns empty arrays if models aren't loaded,
  RAG pipeline silently skips injection, chat works fine without memory

---

## Phase 3: Resident Agent Architecture + Native Skills 🔄 In Progress

> **Architecture pivot (Apr 2026):** FunctionGemma-270M has been deprecated from the
> startup sequence. Its 289MB footprint causes lmkd to terminate the process during
> Gemma-4's GPU kernel compilation peak (~4–5GB transient). After exhaustive testing (#219),
> the architecture was redesigned to a three-tier **Resident Agent** pattern.
>
> **Issue structure:** Phase 3 now spans the original shipped architecture tranche plus live follow-on parent issues. The active GitHub parent issues are:
> [#347](https://github.com/NickMonrad/kernel-ai-assistant/issues/347),
> [#348](https://github.com/NickMonrad/kernel-ai-assistant/issues/348),
> [#349](https://github.com/NickMonrad/kernel-ai-assistant/issues/349),
> [#350](https://github.com/NickMonrad/kernel-ai-assistant/issues/350),
> [#704](https://github.com/NickMonrad/kernel-ai-assistant/issues/704),
> and [#708](https://github.com/NickMonrad/kernel-ai-assistant/issues/708). Completed [#346](https://github.com/NickMonrad/kernel-ai-assistant/issues/346) remains below as historical context.
> See [GitHub milestone](https://github.com/NickMonrad/kernel-ai-assistant/milestone/3).

### Three-Tier Intent Architecture (with Intent Recovery)

```
User Input (voice/text)
    │
    ▼
┌─────────────────────────────┐
│  Tier 1: Wake Word          │  ← Always-on, ~0MB (future: Picovoice Porcupine)
│  "Hey Jandal"               │
└────────┬────────────────────┘
         │
         ▼
┌─────────────────────────────┐
│  Tier 2: QuickIntentRouter  │  ← Pure Kotlin regex, ~0MB, <5ms
│  Torch / Timer / DND /      │    Deterministic matching for ~8 simple actions
│  Bluetooth / WiFi / Time /  │    No ML model, no GPU, instantly available
│  Battery / Alarm            │
└────────┬────────────────────┘
         │ no match
         ▼
┌─────────────────────────────┐
│  Tier 3: Gemma-4 E-4B/E-2B │  ← Resident on GPU, TTFT ~2.3s
│  Native tool calling        │    Complex NLU: weather, calendar, email,
│  + RAG memory context       │    multi-step reasoning, conversation
└─────────────────────────────┘
```

---

### 3A: Inference & Prompt Architecture

The original inference/prompt-architecture tranche shipped under
[#345](https://github.com/NickMonrad/kernel-ai-assistant/issues/345).
Active follow-on model/runtime investigations now live under
[#704](https://github.com/NickMonrad/kernel-ai-assistant/issues/704).

| Sub-Issue | Title | Status | Priority |
|-----------|-------|--------|----------|
| [#341](https://github.com/NickMonrad/kernel-ai-assistant/issues/341) | Lazy skill loading (`load_skill` pattern) — refactor monolithic system prompt to on-demand skill instructions | ✅ Done | 🔴 High |
| [#372](https://github.com/NickMonrad/kernel-ai-assistant/issues/372) | Native SDK tool calling — migrate from custom `<\|tool_call\>` tokens to LiteRT-LM `@Tool` annotations with constrained decoding | ✅ Done | 🔴 High |
| [#342](https://github.com/NickMonrad/kernel-ai-assistant/issues/342) | Model settings — add topK, fix temp 1.0/0.7 conflict, task-aware presets | ✅ Done — PR #388 | 🟡 Medium |
| [#343](https://github.com/NickMonrad/kernel-ai-assistant/issues/343) | Thinking budget configuration — toggle + budget for Gemma-4 think mode | ✅ Done — PR #413 (toggle wired to LiteRT-LM Channel API; E-4B defaults ON, E-2B hidden; persisted in Room DB) | 🟡 Medium |
| [#231](https://github.com/NickMonrad/kernel-ai-assistant/issues/231) | NPU fallback — QTI Snapdragon device detection fix | ✅ Done | 🟡 Medium |
| [#230](https://github.com/NickMonrad/kernel-ai-assistant/issues/230) | Review `safeTokenCount()` token alignment logic | ✅ Done | 🟢 Low |
| [#690](https://github.com/NickMonrad/kernel-ai-assistant/issues/690) | Edge Gallery Gemma 4 E4B package comparison | ⬜ Pending | 🟢 Low |
| [#691](https://github.com/NickMonrad/kernel-ai-assistant/issues/691) | Qwen 3.5 4B LiteRT investigation | ⬜ Pending | 🟡 Medium |
| [#692](https://github.com/NickMonrad/kernel-ai-assistant/issues/692) | Inference stalls in Boring AI Mode | ⬜ Pending | 🟡 Medium |
| [#694](https://github.com/NickMonrad/kernel-ai-assistant/issues/694) | Thinking-mode behavior review vs Edge Gallery | ✅ Done | 🟡 Medium |
| [#792](https://github.com/NickMonrad/kernel-ai-assistant/issues/792) | MTP speculative decoding for Gemma 4 | ✅ Done — PR #792 | 🔴 High |
| [#699](https://github.com/NickMonrad/kernel-ai-assistant/issues/699) | Low-memory LiteRT model comparison (Qwen, MiniCPM5, LFM2.5) | ⬜ Pending | 🟢 Low |
| [#2336](https://github.com/NickMonrad/kernel-ai-assistant/issues/2336) | LFM3-1.7B bake-off restart: 8K builds, fixed harness, S23U re-run (after Build 14) | ⬜ Planned | 🟢 Low |
| [#1755](https://github.com/NickMonrad/kernel-ai-assistant/issues/1755) | LFM3-1.7B on ExecuTorch, 8K, CPU (stage 4 of #2336, only if LiteRT re-run is promising) | ⬜ Blocked on #2336 | 🟢 Low |
| [#701](https://github.com/NickMonrad/kernel-ai-assistant/issues/701) | External local-AI Android app review umbrella | ⬜ Pending | 🟢 Low |
| [#702](https://github.com/NickMonrad/kernel-ai-assistant/issues/702) | Box borrowings + optional `llama.cpp` backend | ⬜ Pending | 🟡 Medium |

> **LFM3 restart (#2336, planned after Build 14):** the 4 Nov 2026 no-go in #699 is provisional. Its faults (empty thinking output, a native crash after cancel, a state gate that tested the wrong thing) trace to the harness. The restart runs in stages, each with a stop gate: (1) host-built 8K files from the official conversion script, no phone; (2) harness fixes on the #1732 branch; (3) S23U re-run against E4B; (4) #1755 only if stage 3 is promising. Debug-only: no production model change (ADR-0004).

> **Key insight (from #340 analysis):** Phase 3A delivered the current prompt/tooling shape: concise system rules, `load_skill` for on-demand full instructions, LiteRT-LM native SDK tool calling with constrained decoding, and a legacy text-extraction fallback for the cases where the model emits raw JSON instead of going through the SDK path. PR #382 (#367 + #374) further reduced prompt pressure via a slim identity prompt, YAML structured profile, and NZ knowledge split. topK is now user-configurable via #342 (PR #388).

---

### 3B: Brand & Visual Identity ✅ Complete ([#346](https://github.com/NickMonrad/kernel-ai-assistant/issues/346))

| Sub-Issue | Title | Status | Notes |
|-----------|-------|--------|-------|
| [#226](https://github.com/NickMonrad/kernel-ai-assistant/issues/226) | Jandal visual identity — Fern Green palette, Paua loading shimmer, 🩴 UI | ✅ Done | Visual identity foundation, static branding, Dynamic Colour support, and Paua loading/thinking treatment completed through #1182–#1184/#1195. |
| [#71](https://github.com/NickMonrad/kernel-ai-assistant/issues/71) | Review UI patterns across the app | ✅ Done | Material 3/UI audit completed; findings recorded. |

**Already completed:**
- ✅ Jandal personality: Kiwi prompt, dynamic vocab (#225, PR #268)
- ✅ Jandal cultural identity: NZ/Kiwi facts (#264, PR #268)
- ✅ Fun loading screens v2 (#96, folded into #226)
- ✅ Copy chat content (#78)
- ✅ Copy tool call content (#260, PR #325/#326)

---

### 3C: Core Skills Completion ([#347](https://github.com/NickMonrad/kernel-ai-assistant/issues/347))

| Sub-Issue | Title | Status | Priority |
|-----------|-------|--------|----------|
| [#222](https://github.com/NickMonrad/kernel-ai-assistant/issues/222) | Rich tool result UI — weather cards, confirmation chips, list cards | ✅ Done | 🔴 High |
| [#619](https://github.com/NickMonrad/kernel-ai-assistant/issues/619) | `date_diff` tool — native date arithmetic (LLM is unreliable) | ✅ Done | 🔴 High |
| [#608](https://github.com/NickMonrad/kernel-ai-assistant/issues/608) | Colloquial weather phrases fall through to LLM instead of weather skill | ✅ Done | 🔴 High |
| [#261](https://github.com/NickMonrad/kernel-ai-assistant/issues/261) | Skill discoverability UI — settings screen with enable/disable | ⬜ Pending | 🟡 Medium |
| [#256](https://github.com/NickMonrad/kernel-ai-assistant/issues/256) | SMS/email — pre-populate recipient from contacts | ✅ Done | 🟡 Medium |
| [#258](https://github.com/NickMonrad/kernel-ai-assistant/issues/258) | Embedded map result / in-chat location preview follow-on | ⬜ Pending — #222 foundation complete | 🟢 Low |
| [#327](https://github.com/NickMonrad/kernel-ai-assistant/issues/327) | Full date-specific alarms via `AlarmManager.setExact()` | ✅ Done | 🟢 Low |
| [#407](https://github.com/NickMonrad/kernel-ai-assistant/issues/407) | WebSearchSkill — LLM tool calling via Brave/Tavily API | ⬜ Pending | 🟡 Medium |
| [#631](https://github.com/NickMonrad/kernel-ai-assistant/issues/631) | Important dates — taught dates + calendar birthday integration | ✅ Done — PR #797 | 🟡 Medium |
| [#638](https://github.com/NickMonrad/kernel-ai-assistant/issues/638) | Messaging-app intents (WhatsApp, Signal, Telegram, etc.) | ⬜ Pending | 🟡 Medium |
| [#658](https://github.com/NickMonrad/kernel-ai-assistant/issues/658) | Deterministic arithmetic / calculator tool | ✅ Done — PR #807 | 🔴 High |
| [#662](https://github.com/NickMonrad/kernel-ai-assistant/issues/662) | Lists management upgrades (rename, pin, sort, edit items, favorites, due dates) | ⬜ Pending | 🟡 Medium |
| [#676](https://github.com/NickMonrad/kernel-ai-assistant/issues/676) | Native unit conversion tool | ✅ Done — PR #816 | 🟡 Medium |
| [#677](https://github.com/NickMonrad/kernel-ai-assistant/issues/677) | World clock and timezone lookup | ✅ Done — PR #743 | 🟢 Low |
| [#697](https://github.com/NickMonrad/kernel-ai-assistant/issues/697) | Multi-day weather forecast card in chat | ✅ Done — PR #710 | 🟡 Medium |
| [#827](https://github.com/NickMonrad/kernel-ai-assistant/issues/827) | Cooking weights and measures for meal planning | ✅ Done — PR #855 | 🟡 Medium |
| [#831](https://github.com/NickMonrad/kernel-ai-assistant/issues/831) | Deterministic currency conversion skill | ✅ Done — PR #848 | 🟡 Medium |

**Already completed skills:**
- ✅ set_alarm (PR #257/#262, time param fix PR #339)
- ✅ set_timer (#257/#262)
- ✅ toggle_flashlight (#247)
- ✅ send_email / send_sms (#247)
- ✅ get_weather GPS + city (#274, #269)
- ✅ get_weather — profile location fallback (#403 fix, PR #412)
- ✅ query_wikipedia (#257)
- ✅ save_memory / search_memory (#257, #270, quality fixes #326)
- ✅ get_system_info (datetime fix PR #339)
- ✅ create_calendar_event (PR #309, date/time parsing PR #325)
- ✅ set_do_not_disturb (shipped — `NotificationManager.setInterruptionFilter()`, PR #390)
- ✅ rich tool result UI baseline (#222, PR #661)
- ✅ `get_date_diff` native date arithmetic (#619)
- ✅ colloquial + indirect weather routing (#608, #663, PR #667)
- ✅ list preview + fallback link polish (#664, #665, PR #668)

**Still pending:**
- WiFi / Bluetooth / Airplane / Hotspot settings fallbacks

---

### 3D: Memory & Data Improvements ([#348](https://github.com/NickMonrad/kernel-ai-assistant/issues/348))

| Sub-Issue | Title | Status | Priority |
|-----------|-------|--------|----------|
| [#334](https://github.com/NickMonrad/kernel-ai-assistant/issues/334) | search_memory misses episodic + nearby core memories | ✅ Done | 🔴 High |
| [#235](https://github.com/NickMonrad/kernel-ai-assistant/issues/235) | Artifact entity — persistent structured documents in Room DB | ⬜ Pending | 🟡 Medium |

**Already completed:**
- ✅ Episodic memory distillation (#165)
- ✅ search_memory quality — short entry filter (#323, PR #326)
- ✅ Stale weather prevention (#322, PR #326)
- ✅ save_memory triggers + search_memory skill (#223/#236, PR #257/#270)
- ✅ Memory management UI (#102)

---

### 3E: Community & Integration Skills ([#349](https://github.com/NickMonrad/kernel-ai-assistant/issues/349))

Lower-priority skill additions — third-party integrations and local utilities.

| Sub-Issue | Title | Status | Category |
|-----------|-------|--------|----------|
| [#311](https://github.com/NickMonrad/kernel-ai-assistant/issues/311) | Home Assistant integration | ⬜ Pending | Home & IoT |
| [#312](https://github.com/NickMonrad/kernel-ai-assistant/issues/312) | Google Home integration | ⬜ Pending | Home & IoT |
| [#313](https://github.com/NickMonrad/kernel-ai-assistant/issues/313) | DuckDuckGo web search | ✅ Done | Productivity |
| [#314](https://github.com/NickMonrad/kernel-ai-assistant/issues/314) | Donetick task integration | ⬜ Pending | Productivity |
| [#315](https://github.com/NickMonrad/kernel-ai-assistant/issues/315) | Personal notes & shopping list — Room DB | ✅ Done | Productivity |
| [#316](https://github.com/NickMonrad/kernel-ai-assistant/issues/316) | Plex media control | ⬜ Pending | Media |
| [#317](https://github.com/NickMonrad/kernel-ai-assistant/issues/317) | Calendar invites to contacts | ✅ Done | Productivity |

---

### 3F: Voice Interface ([#350](https://github.com/NickMonrad/kernel-ai-assistant/issues/350))

| Sub-Issue | Title | Status | Priority |
|-----------|-------|--------|----------|
| [#671](https://github.com/NickMonrad/kernel-ai-assistant/issues/671) | Offline push-to-talk voice input foundation | ✅ Done — PR #711 | 🟡 Medium |
| [#672](https://github.com/NickMonrad/kernel-ai-assistant/issues/672) | Generic spoken response / TTS foundation | ✅ Done — PR #711 | 🟡 Medium |
| [#678](https://github.com/NickMonrad/kernel-ai-assistant/issues/678) | Optional native Android STT engine alongside Vosk | ✅ Done — PR #714 | 🟡 Medium |
| [#717](https://github.com/NickMonrad/kernel-ai-assistant/issues/717) | Harden Android native STT on-device recognizer path | ✅ Done — PR #718 | 🟡 Medium |
| [#700](https://github.com/NickMonrad/kernel-ai-assistant/issues/700) | Parakeet CTC STT evaluation | ⬜ Deferred (see #1008) | 🟡 Medium |
| [#703](https://github.com/NickMonrad/kernel-ai-assistant/issues/703) | Whisper.cpp vs Vosk STT evaluation | ⬜ Deferred (see #1008) | 🟡 Medium |
| [#821](https://github.com/NickMonrad/kernel-ai-assistant/issues/821) | Sherpa-ONNX / Sherpa-ncnn STT + VAD evaluation | ✅ Done — adopted as default STT (#996, #1008) | 🟡 Medium |
| [#754](https://github.com/NickMonrad/kernel-ai-assistant/issues/754) | Verbal stop command during TTS playback | ✅ Done — PR #789 | 🟡 Medium |
| [#755](https://github.com/NickMonrad/kernel-ai-assistant/issues/755) | Incremental / low-latency streaming TTS during generation | ✅ Done — PR #780 | 🔴 High |
| [#770](https://github.com/NickMonrad/kernel-ai-assistant/issues/770) | Sherpa voice quality evaluation | ✅ Done — PR #780 | 🟡 Medium |
| [#775](https://github.com/NickMonrad/kernel-ai-assistant/issues/775) | TTS quality fixes (URL colon preservation, speech rate clamping, sentence splitting) | ✅ Done — PR #780 | 🟡 Medium |
| [#781](https://github.com/NickMonrad/kernel-ai-assistant/issues/781) | Semaine emotional TTS styles | ⛔ Closed — superseded by #817 | 🟢 Low |
| [#782](https://github.com/NickMonrad/kernel-ai-assistant/issues/782) | VCTK speaker selection | ✅ Done — PR #805 | 🟢 Low |
| [#817](https://github.com/NickMonrad/kernel-ai-assistant/issues/817) | Semaine speaker selection (Prudence / Spike / Obadiah / Poppy) | ✅ Done — PR #818 | 🟢 Low |
| [#783](https://github.com/NickMonrad/kernel-ai-assistant/issues/783) | Kokoro-82M / VoxSherpa research | ✅ Done | 🟢 Low |
| [#784](https://github.com/NickMonrad/kernel-ai-assistant/issues/784) | Kiwi language corpus tuning | ⬜ Pending | 🟢 Low |
| [#763](https://github.com/NickMonrad/kernel-ai-assistant/issues/763) | Voice-friendly spoken response rendering | ✅ Done — PR #771 | 🟡 Medium |
| [#785](https://github.com/NickMonrad/kernel-ai-assistant/issues/785) | Per-message speaker button | ✅ Done — PR #789 | 🟡 Medium |
| [#786](https://github.com/NickMonrad/kernel-ai-assistant/issues/786) | Expanded TTS settings (pitch, auto-speak toggle, max spoken sentences) | ✅ Done — PR #789 | 🟡 Medium |
| [#788](https://github.com/NickMonrad/kernel-ai-assistant/issues/788) | VITS noise_scale expressiveness tuning | ✅ Done | 🟢 Low |
| [#729](https://github.com/NickMonrad/kernel-ai-assistant/issues/729) | Better local TTS engine for conversational voice | ✅ Done — PR #804 | 🟡 Medium |
| [#756](https://github.com/NickMonrad/kernel-ai-assistant/issues/756) | Research: evaluate custom Piper voice training | ⬜ Pending | 🟢 Low |
| [#790](https://github.com/NickMonrad/kernel-ai-assistant/issues/790) | Voice slot-fill retry on no-speech + cancel phrases | ✅ Done — PR #825 | 🟡 Medium |
| [#791](https://github.com/NickMonrad/kernel-ai-assistant/issues/791) | Start-listening audio cue for Quick Actions voice capture | ✅ Done — PR #825 | 🟢 Low |
| [#823](https://github.com/NickMonrad/kernel-ai-assistant/issues/823) | Voice memo / note-taking native skill | ✅ Done | 🟡 Medium |
| [#675](https://github.com/NickMonrad/kernel-ai-assistant/issues/675) | Comprehensive Quick Actions + weather voice QA matrix | 🔴 Closed — superseded by #824 | 🟡 Medium |
| [#824](https://github.com/NickMonrad/kernel-ai-assistant/issues/824) | QA gate: Phase 3F real-device voice validation (current stack) | ⬜ Pending | 🟡 Medium |
| [#828](https://github.com/NickMonrad/kernel-ai-assistant/issues/828) | TTS pronoun normalisation (my/I → your/you) | ✅ Done — PR #830 | 🟢 Low |
| [#588](https://github.com/NickMonrad/kernel-ai-assistant/issues/588) | VoiceSession architecture for slot-fill + follow-on assistant mode | ✅ Done | 🟡 Medium |
| [#617](https://github.com/NickMonrad/kernel-ai-assistant/issues/617) | Homescreen widget for quick actions / voice | ✅ Done — PR #847 | 🟡 Medium |
| [#659](https://github.com/NickMonrad/kernel-ai-assistant/issues/659) | Translator skill with multilingual TTS | ⬜ Pending | 🟡 Medium |
| [#727](https://github.com/NickMonrad/kernel-ai-assistant/issues/727) | Chat voice foundation for conversational push-to-talk | ✅ Done — PR #731 | 🟡 Medium |
| [#728](https://github.com/NickMonrad/kernel-ai-assistant/issues/728) | Chat voice UI/UX and turn-taking controls | ✅ Done — PR #735 | 🟡 Medium |
| [#741](https://github.com/NickMonrad/kernel-ai-assistant/issues/741) | Chat voice mode switch (one-shot vs back-and-forth) | ✅ Done — PR #744 | 🟡 Medium |
| [#65](https://github.com/NickMonrad/kernel-ai-assistant/issues/65) | "Hey Jandal" wake word + Android Default Assistant | ✅ Launch-qualified foundation; post-launch hardening remains | 🟡 Medium |
| [#64](https://github.com/NickMonrad/kernel-ai-assistant/issues/64) | Live mode — real-time streaming interaction | 🧪 Research required — post-launch | 🟢 Low |

**Current state after merged PRs #780, #789, #805, #818, #995, #1044, #987, #1000, #1070, and #1067:**

> **Note:** #781 (Semaine emotional styles) is closed — the emotion detection approach was abandoned because Semaine exposes different *speakers*, not emotional variants. Speaker selection (#817) ships all 4 Semaine voices (Prudence/Spike/Obadiah/Poppy) via Settings → Voice, consistent with VCTK. Emotion research folded into #783 (TTS engine/expressiveness).

- Streaming TTS pipeline (`runStreamingPlayback()` two-coroutine producer/consumer), per-message speaker button, verbal stop command, expanded TTS settings, VCTK + Semaine multi-speaker selection, and chat voice push-to-talk are all shipped.
- Voice quality slice complete: URL colon preservation in `cleanTextForSpeech()`, speech rate clamping, abbreviation-aware sentence splitting, and Sherpa quality evaluation done on Samsung Galaxy S23 Ultra.
- `autoSpeakEnabled` is now a cached field in `ChatViewModel` — chat auto-speak is fully decoupled from the Quick Actions `spokenResponsesEnabled` toggle.
- **Sherpa-ONNX STT shipped** as the primary STT engine (#821/#1022, PRs #995/#1044): selectable Zipformer (streaming, default), SenseVoice (multilingual), Whisper tiny.en, and Paraformer families via Settings → Voice. All engines pass through the central `TranscriptNormaliser` (#1070) for Kiwi phonetic normalisation, unit alias tables, and trailing-punctuation strip.
- **"Hey Jandal" wake word/default-assistant foundation is launch-qualified** (#65): battery qualification (#1142/#1391) and unattended reliability (#1402/#1410) are complete for v0.1. Remaining session-isolation, screen-off, and optimisation work is post-launch.
- Remaining voice work is post-launch except the bounded v0.1 higher-quality TTS gate (#1447); #824 remains the broader living QA matrix and #64 requires a fresh design/research decision before implementation.
- Fallback-path issues and the appointment QIR bug ([#773](https://github.com/NickMonrad/kernel-ai-assistant/issues/773)) remain tracked separately.

---

### 3G: Multi-turn Dialog Management ([#708](https://github.com/NickMonrad/kernel-ai-assistant/issues/708))

Deterministic multi-turn quick actions — slot filling and confirmation baseline for the current state-machine path.

| Sub-Issue | Title | Status | Priority |
|-----------|-------|--------|----------|
| [#493](https://github.com/NickMonrad/kernel-ai-assistant/issues/493) | Multi-turn spike — slot fill loop for `send_sms` | ✅ Done (spike) | 🔴 High |
| [#518](https://github.com/NickMonrad/kernel-ai-assistant/issues/518) | Research: dialog state machine patterns (Gemini brainstorm) | ✅ Done (research consumed) | 🟡 Medium |
| [#522](https://github.com/NickMonrad/kernel-ai-assistant/issues/522) | Phase 2: deterministic slot-fill + confirmation baseline (#493 follow-up) | ✅ Done | 🔴 High |
| [#621](https://github.com/NickMonrad/kernel-ai-assistant/issues/621) | Dispatch pending intent on user confirmation (multi-turn QIR) | ✅ Done | 🔴 High |
| [#620](https://github.com/NickMonrad/kernel-ai-assistant/issues/620) | Bypass `needsConfirmation` for no-param MiniLM matches | ✅ Done | 🔴 High |
| [#591](https://github.com/NickMonrad/kernel-ai-assistant/issues/591) | NeedsSlot for remaining bare-query intents (`make_call`, `create_calendar_event`, etc.) | ✅ Done — PR #712 | 🟡 Medium |
| [#601](https://github.com/NickMonrad/kernel-ai-assistant/issues/601) | Multi-slot: re-check for missing slots after each slot reply | ✅ Done — PR #712 | 🟡 Medium |
| [#600](https://github.com/NickMonrad/kernel-ai-assistant/issues/600) | Slot fill spec: document expected multi-step interactions per intent | ✅ Done — PR #712 | 🟡 Medium |
| [#599](https://github.com/NickMonrad/kernel-ai-assistant/issues/599) | Unit tests for ActionsViewModel slot-fill state machine | ✅ Done — PR #712 | 🟡 Medium |

> Delivered scope today: deterministic slot-fill plus confirmation follow-through. Broader digression/session-stack and disambiguation ideas from the original research remain future design space, not shipped behavior.

**Current takeaways from #518 research:**

- Shipped baseline: `IDLE → QIR_MATCH → SLOT_FILLING ↔ AWAITING_SLOT → CONFIRMING → EXECUTING`
- Future design space: session-stack digressions / resumptions
- Future design space: broader prompt-limit and graceful-abandon policies beyond the current deterministic flow

---

### 3H: Media Playback Controls

| Sub-Issue | Title | Status | Priority |
|-----------|-------|--------|----------|
| [#521](https://github.com/NickMonrad/kernel-ai-assistant/issues/521) | Add media control intents: pause, stop, skip, previous | ✅ Done | 🟡 Medium |


### 3J: Conversation Management — Archive, Pin & Drag-to-Reorder ([#905](https://github.com/NickMonrad/kernel-ai-assistant/issues/905))

Full lifecycle management for conversations: archive/restore, pinning with sticky ordering, drag-to-reorder, and configurable auto-delete. DB bumped 41 → 44 (migrations 41→42, 42→43, 43→44).

| Sub-Issue | Title | Status | Priority |
|-----------|-------|--------|----------|
| [#905](https://github.com/NickMonrad/kernel-ai-assistant/issues/905) | Conversation archive, pin, and drag-to-reorder | ✅ Done — PR #924 | 🔴 High |

**Shipped scope (PR #924, branch `feature/905-chat-archive`):**

- `ConversationEntity` — added `archivedAt: Long?`, `pinned: Boolean`, `sortOrder: Int`
- `KernelDatabase` bumped to **v44** (migrations 41→42, 42→43, 43→44)
- `ConversationDao` — archive/restore/pin/sortOrder queries; `observeActive` orders by `pinned DESC, sort_order ASC, updated_at DESC`
- `ConversationRepository` — archive/restore/pin/reorder/bulk operations; sqlite-vec cleanup on delete
- `ChatPreferences` — DataStore-backed `archiveRetentionDays` (default 7, −1 = Never)
- `ArchiveCleanupWorker` — `@HiltWorker` `CoroutineWorker`, runs daily (battery-not-low), cleans sqlite-vec entries before bulk DELETE to prevent orphaned RAG embeddings
- Conversation list UI: pin/unpin toggle (pushpin icon), swipe-left archive + confirmation, swipe-right delete + confirmation, drag-to-reorder (`sh.calvin.reorderable:2.4.3`), multi-select (long-press) with bulk archive/restore/delete, ⋮ context menu per row, overflow "Show Archived / Show Active" toggle
- Chat screen: "Archived · Read-only" banner; input bar hidden; `initEngineWhenReady()` and eviction re-init skipped for archived conversations
- Settings: new "Chat Preferences" screen with archive retention picker (1d / 3d / 7d / 14d / 30d / Never)

---

### 3I: Meal Planning Roadmap ([#826](https://github.com/NickMonrad/kernel-ai-assistant/issues/826))

Deterministic meal planning now has its v1 foundation merged. The next phases are deliberately split so UX/resiliency work, durable artifact expansion, and recipe grounding can evolve independently without reopening the prompt-heavy architecture that #859 replaced.

| Sub-Issue | Title | Status | Priority |
|-----------|-------|--------|----------|
| [#827](https://github.com/NickMonrad/kernel-ai-assistant/issues/827) | Cooking weights and measures for meal planning | ✅ Done — PR #855 | 🟡 Medium |
| [#859](https://github.com/NickMonrad/kernel-ai-assistant/issues/859) | Deterministic meal planner foundation | ✅ Done — PR #864 | 🔴 High |
| [#869](https://github.com/NickMonrad/kernel-ai-assistant/issues/869) | Meal planner phase 2 — progressive reveal + interruption-safe generation | ✅ Done — PR #875 | 🔴 High |
| [#933](https://github.com/NickMonrad/kernel-ai-assistant/issues/933) | Recent meal plans and favourite recipes browser | ✅ Done — PR #934 | 🟡 Medium |
| [#971](https://github.com/NickMonrad/kernel-ai-assistant/issues/971) | Cuisine-type preferences for meal planning | ✅ Done — this PR | 🟡 Medium |
| [#932](https://github.com/NickMonrad/kernel-ai-assistant/issues/932) | Kiwi recipe wording / localisation pass | ✅ Done — this PR | 🟡 Medium |
| [#931](https://github.com/NickMonrad/kernel-ai-assistant/issues/931) | Batch replace / regenerate multiple meal-plan days | ✅ Done — this PR | 🟡 Medium |
| [#235](https://github.com/NickMonrad/kernel-ai-assistant/issues/235) | Artifact entity — persistent structured documents in Room DB | ⬜ Pending | 🟡 Medium |
| [#43](https://github.com/NickMonrad/kernel-ai-assistant/issues/43) | Recipe skill datasources & regional produce | ⬜ Pending | 🟢 Low |

**Current state after this PR:**

- Shipped: app-owned meal-planner session/day/recipe/grocery tables, bounded JSON generation, draft approval before recipe generation, progressive per-day recipe reveal, visible `Generating recipe x of y` status, interruption-safe resume prompts, deterministic shopping/recipe projections, and quick-action/widget handoff into chat.
- Shipped: cuisine preferences as a persisted plan-level slot with smart-reply chips, explicit `no cuisine preference`, help examples, and prompt wiring through plan generation, recipe generation, and replacement flows.
- Shipped: New Zealand recipe wording normalization for generated plan/recipe text (`capsicum`, `coriander`, `kumara`, `paua`) plus stronger AU/NZ prompt guidance.
- Shipped: batch `replace days ...` / `regenerate days ...` parsing for comma, `and`, and range syntax, with ordered execution and stop-on-first-failure partial progress.
- Shipped: a drawer-accessible Meal plans browser with Recent plans and Favourites tabs, recipe-name search, canonical favourite toggles outside chat, and export actions to recreate recipe lists or append ingredients into existing user lists.
- Later platform/data phases stay separate by design: #235 expands durable structured artifacts; #43 adds recipe grounding and regional produce data.

---

| Task | Status | Notes |
|------|--------|-------|
| `QuickIntentRouter` — Kotlin regex matcher | ✅ Done | Zero memory, <5ms, deterministic — PR #365 |
| Wire real OS actions in `NativeIntentHandler` | ✅ Done | 21+ intents: alarm, timer, torch, DND, BT, email, SMS, calendar |
| Refactor Actions tab to use `QuickIntentRouter` | ✅ Done | PR #366 |
| Quick Actions tab UI (#221) | ✅ Done | FAB, bottom sheet, Room persistence |
| Bottom nav bar (Chats / Actions) | ✅ Done | PR #221 |
| Actions tab FallThrough → LLM bridge | ✅ Done | #373/#405 — FallThrough queries correctly navigate to Chat with query intact (PR #410) |
| MiniLM-L6-v2 INT8 classifier ([#353](https://github.com/NickMonrad/kernel-ai-assistant/issues/353)) | ✅ Done | Phase 2 complete — 30+ intents, 10-12 phrases each, bundled TFLite model (PRs #406 #408 #409) |

### Lists and Nextcloud ([#1141](https://github.com/NickMonrad/kernel-ai-assistant/issues/1141))

Room-backed Lists remain the authoritative local state consumed by the UI, skills and widgets. The shared-data foundation and the first self-managed provider integration are now delivered.

**Delivered:**
- [#1489](https://github.com/NickMonrad/kernel-ai-assistant/issues/1489) — local-data home-screen Lists widget and shortcut.
- [#1491](https://github.com/NickMonrad/kernel-ai-assistant/issues/1491) → [#1492](https://github.com/NickMonrad/kernel-ai-assistant/issues/1492) → [#928](https://github.com/NickMonrad/kernel-ai-assistant/issues/928) → [#1493](https://github.com/NickMonrad/kernel-ai-assistant/issues/1493) → [#1494](https://github.com/NickMonrad/kernel-ai-assistant/issues/1494) — transport-independent shared-data contract, sync-ready atomic Room mutation/change-recording seam, two-level hierarchy, encrypted package exchange, and paired-device convergence proof.
- [#1539](https://github.com/NickMonrad/kernel-ai-assistant/issues/1539) plus [#1551](https://github.com/NickMonrad/kernel-ai-assistant/issues/1551) — optional bidirectional sync for explicitly selected Lists with a user-configured Nextcloud Tasks server over CalDAV/VTODO. Room stays authoritative and offline-capable; provider bindings are separate from Jandal stable identities, and per-list stop/resume retains both local and remote copies.

**Nextcloud follow-up work:**
- [#1555](https://github.com/NickMonrad/kernel-ai-assistant/issues/1555) — browser-based Nextcloud Login Flow v2 authentication. **v0.1 launch gate.**
- [#1548](https://github.com/NickMonrad/kernel-ai-assistant/issues/1548) — Nextcloud task-list sharing/ACL management. **v0.1 launch gate.**
- [#1552](https://github.com/NickMonrad/kernel-ai-assistant/issues/1552) — explicit selected-note sync with Nextcloud Notes. Post-launch.

These follow-ups are not prerequisites for the already-shipped Lists sync capability. [#1495](https://github.com/NickMonrad/kernel-ai-assistant/issues/1495) is independently tracked as a v0.1 usability gate for long list items and hyperlinks; it does not change the shipped plain-text/Nextcloud sync model. [#1490](https://github.com/NickMonrad/kernel-ai-assistant/issues/1490) remains open until its remaining acceptance state is checked.

### Known Issues / Decisions

| Issue | Description |
|-------|-------------|
| [#230](https://github.com/NickMonrad/kernel-ai-assistant/issues/230) | `safeTokenCount()` uses 4000 not 4096 — GPU reshape::Eval workaround |
| [#231](https://github.com/NickMonrad/kernel-ai-assistant/issues/231) | **NPU fallback rejects QTI devices** — high priority device compat |
| [#232](https://github.com/NickMonrad/kernel-ai-assistant/issues/232) | Chicory Wasm significantly slower than JIT — design constraint for Phase 5 |

---

## Phase 4: Dreaming Engine ([#705](https://github.com/NickMonrad/kernel-ai-assistant/issues/705))

Overnight WorkManager consolidation cycle + Semantic Cache + Self-Healing Identity System.

### The Dreaming Cycle

WorkManager runs three sequential phases while the device is charging and idle:

| Sleep Phase | What happens |
|-------------|-------------|
| Light Sleep | Prune `semantic_cache` entries not accessed in 7 days. Prune episodic memories older than 30 days. |
| REM Sleep | Batch distil recent conversations into episodic memories (replaces Phase 3's inline trigger). Extract candidate facts via Gemma-4 E-2B inference. |
| Deep Sleep | Route candidate facts: permanent identity → structured profile fields; specific/temporary → `core_memories_vec` via `vector_promotion`. Clear the profile sandbox. |

### Tasks

| Task | Status | Notes |
|------|--------|-------|
| Semantic Cache ([#49](https://github.com/NickMonrad/kernel-ai-assistant/issues/49)) | 🧪 Research required | Product goal retained, but the historical FunctionGemma-270M routing design is superseded; re-spec against the current QuickIntentRouter/model-fallback and memory/dreaming seams before implementation. |
| Self-Healing Identity System ([#47](https://github.com/NickMonrad/kernel-ai-assistant/issues/47)) | ⬜ Pending | Replace free-text profile with structured fields (name, role, env, rules, sandbox). Gemma-4 promotes sandbox → core identity or core memories in Deep Sleep. |
| WorkManager chain scaffold | ⬜ Pending | Light Sleep → REM Sleep → Deep Sleep chained workers, runs on CHARGING + IDLE |
| Episodic distillation (overnight batch) | ⬜ Pending | Move Phase 3's inline distillation to REM Sleep batch |
| Profile maintenance LLM routing | ⬜ Pending | Gemma-4 E-2B classifies candidate memories: permanent facts → structured profile, specific → `vector_promotion` array |
| Failure handling + rollback | ⬜ Pending | Malformed JSON output → abort transaction, preserve existing profile, retry next cycle |
| Token budget & context optimization ([#286](https://github.com/NickMonrad/kernel-ai-assistant/issues/286)) | ⬜ Pending | Research optimal token allocation for system prompt, tools, memory, conversation across Gemma-4 context window |
| Vision pipeline research ([#287](https://github.com/NickMonrad/kernel-ai-assistant/issues/287)) | ⬜ Pending | Investigate LiteRT-LM multimodal support for camera/image input with Gemma-4 vision variants |

---

## Phase 5: WebAssembly Runtime + Skill Store ([#706](https://github.com/NickMonrad/kernel-ai-assistant/issues/706))

Community-extensible skills running in sandboxed Wasm via Chicory.

| Task | Status | Notes |
|------|--------|-------|
| Chicory Wasm integration | ⬜ Pending | Load `.wasm`, WASIp1 environment, host bridges |
| **Design constraint ([#232](https://github.com/NickMonrad/kernel-ai-assistant/issues/232)):** Chicory is a pure-JVM interpreter — significantly slower than JIT engines (Wasmtime/Wasmer). Community skills must stay lightweight (API glue + data formatting). Avoid complex computation (image processing, heavy parsing) to stay within 5s timeout. |  |  |
| Host bridge functions | ⬜ Pending | `host_log`, `host_get_input`, `host_set_output`, `host_http_get` |
| Resource limiting | ⬜ Pending | Wall-clock timeout, memory cap, output/network limits |
| GitHub skill store ([#29](https://github.com/NickMonrad/kernel-ai-assistant/issues/29)) | ⬜ Pending | `NickMonrad/kernel-ai-skills` repo with manifest |
| Example Wasm skills | ⬜ Pending | Recipe parser, unit converter |
| Sideloading + permission audit | ⬜ Pending | Import from local storage or URL, risk dialog |
| Skill management UI | ⬜ Pending | Install/update/uninstall, per-skill permissions |
| Skill building & baseline skills ([#177](https://github.com/NickMonrad/kernel-ai-assistant/issues/177)) | ⬜ Pending | User-facing skill builder and management ecosystem |
| Recipe skill + regional produce data ([#43](https://github.com/NickMonrad/kernel-ai-assistant/issues/43)) | ⬜ Pending | Recipe Wasm skill with regional/seasonal produce datasources |
| Multimodal capabilities ([#32](https://github.com/NickMonrad/kernel-ai-assistant/issues/32)) | ⬜ Pending | Image/camera input using a multimodal model variant |
| LiteRT-LM auto-update mechanism ([#31](https://github.com/NickMonrad/kernel-ai-assistant/issues/31)) | ⬜ Pending | App picks up new LiteRT-LM library releases automatically |

---

## Phase 6: 8GB Device Optimization ([#707](https://github.com/NickMonrad/kernel-ai-assistant/issues/707))

Dynamic weight loading/unloading so the app runs smoothly on 8GB RAM devices.

| Task | Status | Notes |
|------|--------|-------|
| Memory profiling ([#428](https://github.com/NickMonrad/kernel-ai-assistant/issues/428)) | ⬜ Pending | Peak RAM states, concurrent model usage |
| Dynamic model loading state machine ([#430](https://github.com/NickMonrad/kernel-ai-assistant/issues/430)) | ⬜ Pending | Never hold Gemma-4 + Arctic Embed simultaneously on low RAM |
| Embedding dimension reduction ([#429](https://github.com/NickMonrad/kernel-ai-assistant/issues/429)) | ⬜ Pending | Matryoshka reduction to 256-dim on 8GB devices |
| Compatibility tier model swap ([#432](https://github.com/NickMonrad/kernel-ai-assistant/issues/432)) | ⬜ Pending | Auto-select E-2B on 8GB, smaller KV cache |
| Battery optimization ([#431](https://github.com/NickMonrad/kernel-ai-assistant/issues/431)) | ⬜ Pending | Defer background work in low battery |

---

## Ideas & Enhancements

Collected from [GitHub Issues](https://github.com/NickMonrad/kernel-ai-assistant/issues).
File new ideas there — they'll get reviewed and woven into the roadmap.

| Issue | Title | Phase | Status |
|-------|-------|-------|--------|
| [#13](https://github.com/NickMonrad/kernel-ai-assistant/issues/13) | Fun loading screens | Phase 2 | ✅ Done (#85) |
| [#14](https://github.com/NickMonrad/kernel-ai-assistant/issues/14) | Memory Blueprint (tri-tiered architecture) | Phase 2 (adopted) | ✅ Closed |
| [#15](https://github.com/NickMonrad/kernel-ai-assistant/issues/15) | Smart chat titles with override | Phase 2 | ✅ Done (#80, #83) |
| [#18](https://github.com/NickMonrad/kernel-ai-assistant/issues/18) | Model selection in Settings | Phase 2 | ✅ Done (#72) |
| [#20](https://github.com/NickMonrad/kernel-ai-assistant/issues/20) | Model persistence (app-specific external storage; not kept on uninstall, ADR-0007) | Phase 2 | ✅ Done (#57) |
| [#21](https://github.com/NickMonrad/kernel-ai-assistant/issues/21) | Brand Strategy: Jandal AI | Phase 3 | ✅ Closed — superseded by #225 + #226 |
| [#22](https://github.com/NickMonrad/kernel-ai-assistant/issues/22) | Missing Home/back button | Phase 2 | ✅ Done (#62) |
| [#25](https://github.com/NickMonrad/kernel-ai-assistant/issues/25) | Last streaming message lost on nav away | Phase 2 | ✅ Done |
| [#26](https://github.com/NickMonrad/kernel-ai-assistant/issues/26) | URL/markdown links not clickable | Phase 2 | ✅ Done (#61) |
| [#27](https://github.com/NickMonrad/kernel-ai-assistant/issues/27) | Keyboard gap at bottom of chat | Phase 2 | ✅ Done (#68) |
| [#29](https://github.com/NickMonrad/kernel-ai-assistant/issues/29) | WASM Plugin/Skill Storefront | Phase 5 | ⬜ Pending |
| [#31](https://github.com/NickMonrad/kernel-ai-assistant/issues/31) | LiteRT-LM auto-update mechanism | Phase 5 | ⬜ Pending |
| [#32](https://github.com/NickMonrad/kernel-ai-assistant/issues/32) | Multimodal capabilities | Phase 5 | ✅ Done |
| [#34](https://github.com/NickMonrad/kernel-ai-assistant/issues/34) | Skill building & baseline skills | Phase 5 | ✅ Done |
| [#36](https://github.com/NickMonrad/kernel-ai-assistant/issues/36) | Markdown/code blocks not rendering | Phase 2 | ✅ Done (#63) |
| [#38](https://github.com/NickMonrad/kernel-ai-assistant/issues/38) | Handle gated model downloads | Phase 3 | ✅ Done |
| [#43](https://github.com/NickMonrad/kernel-ai-assistant/issues/43) | Recipe skill datasources & regional produce | Phase 5 | ⬜ Pending |
| [#44](https://github.com/NickMonrad/kernel-ai-assistant/issues/44) | SM8550 Qualcomm AI Engine delegate for EmbeddingGemma | Phase 6 | ✅ Done |
| [#46](https://github.com/NickMonrad/kernel-ai-assistant/issues/46) | Model Settings UI | Phase 3 | ✅ Done |
| [#47](https://github.com/NickMonrad/kernel-ai-assistant/issues/47) | Self-Healing Identity System | Phase 4 | ⬜ Pending |
| [#49](https://github.com/NickMonrad/kernel-ai-assistant/issues/49) | Semantic Caching via sqlite-vec | Phase 4 | 🧪 Research required |
| [#56](https://github.com/NickMonrad/kernel-ai-assistant/issues/56) | Download worker saves to wrong path | Phase 1 | ✅ Fixed (#57) |
| [#58](https://github.com/NickMonrad/kernel-ai-assistant/issues/58) | Engine init stuck (stale WorkManager) | Phase 1 | ✅ Fixed (#75) |
| [#59](https://github.com/NickMonrad/kernel-ai-assistant/issues/59) | Settings: show active model/backend/tier | Phase 2 | ✅ Done (#72) |
| [#60](https://github.com/NickMonrad/kernel-ai-assistant/issues/60) | Model selection: choose E2B/E4B | Phase 2 | ✅ Done (#72) |
| [#61](https://github.com/NickMonrad/kernel-ai-assistant/issues/61) | Full markdown rendering | Phase 2 | ✅ Done (#63) |
| [#65](https://github.com/NickMonrad/kernel-ai-assistant/issues/65) | "Hey Jandal" wake word + Android Default Assistant | Phase 3F | ✅ Launch-qualified foundation; post-launch hardening remains |
| [#64](https://github.com/NickMonrad/kernel-ai-assistant/issues/64) | Live mode — real-time streaming interaction | Phase 3F | 🧪 Research required — post-launch |
| [#71](https://github.com/NickMonrad/kernel-ai-assistant/issues/71) | Review UI patterns | Phase 3 | ✅ Done |
| [#78](https://github.com/NickMonrad/kernel-ai-assistant/issues/78) | Copy chat content | Phase 3 | ✅ Done |
| [#84](https://github.com/NickMonrad/kernel-ai-assistant/issues/84) | Gemma 4 native tool calling | Phase 3 | ✅ Done |
| [#86](https://github.com/NickMonrad/kernel-ai-assistant/issues/86) | GetSystemInfo native skill | Phase 3 | ✅ Done |
| [#96](https://github.com/NickMonrad/kernel-ai-assistant/issues/96) | Fun loading screens v2 | Phase 3 (brand pass) | ✅ Done — folded into #226 |
| [#103](https://github.com/NickMonrad/kernel-ai-assistant/issues/103) | SaveMemory native skill | Phase 3 | ✅ Done |
| [#110](https://github.com/NickMonrad/kernel-ai-assistant/issues/110) | Bulk delete core memories | Phase 2 | ✅ Done |
| [#151](https://github.com/NickMonrad/kernel-ai-assistant/issues/151) | Conversation search by title | Phase 2 | ✅ Done (#156) |
| [#160](https://github.com/NickMonrad/kernel-ai-assistant/issues/160) | Core memory RAG-only + User Profile framing | Phase 2 | ✅ Done (#162) |
| [#163](https://github.com/NickMonrad/kernel-ai-assistant/issues/163) | message_embeddings_vec orphan cleanup on conversation delete | Phase 3 | ✅ Done |
| [#164](https://github.com/NickMonrad/kernel-ai-assistant/issues/164) | Message embedding stats in Memory screen | Phase 3 | ✅ Done |
| [#165](https://github.com/NickMonrad/kernel-ai-assistant/issues/165) | Episodic memory distillation on conversation close | Phase 3 | ✅ Done |
| [#229](https://github.com/NickMonrad/kernel-ai-assistant/issues/229) | Cannot copy tool call output | Phase 3 | ✅ Done — PR #325/#326 |
| [#236](https://github.com/NickMonrad/kernel-ai-assistant/issues/236) | Cross-conversation search_memory skill | Phase 3 | ✅ Done — PR #270 |
| [#239](https://github.com/NickMonrad/kernel-ai-assistant/issues/239) | JS skill execution layer (WebView gateway) | Phase 3 | ✅ Done — #247/#251 |
| [#240](https://github.com/NickMonrad/kernel-ai-assistant/issues/240) | Unit tests for extractToolCallJson / tryExecuteToolCall | Phase 3 | ✅ Done — PR #318 (`ToolCallExtractor` + `SkillExecutorTest`, 28 tests) |
| [#248](https://github.com/NickMonrad/kernel-ai-assistant/issues/248) | "Morena" used at wrong time of day | Phase 3 | ✅ Fixed — #252 |
| [#250](https://github.com/NickMonrad/kernel-ai-assistant/issues/250) | Wrong emoji on chat background | Phase 3 | ✅ Fixed — #252 |
| [#253](https://github.com/NickMonrad/kernel-ai-assistant/issues/253) | set_timer intent | Phase 3 | ✅ Done — #257/#262 |
| [#254](https://github.com/NickMonrad/kernel-ai-assistant/issues/254) | GPS weather location name (Nominatim) | Phase 3 | ✅ Done — #257 |
| [#255](https://github.com/NickMonrad/kernel-ai-assistant/issues/255) | Weather forecast for tomorrow / next N days | Phase 3 | ✅ Done — PR #269/#274 |
| [#256](https://github.com/NickMonrad/kernel-ai-assistant/issues/256) | SMS/email — pre-populate recipient from contact name | Phase 3 | ✅ Done |
| [#258](https://github.com/NickMonrad/kernel-ai-assistant/issues/258) | Embedded map result / in-chat location preview follow-on | Phase 3C | ⬜ Pending — #222 foundation complete |
| [#260](https://github.com/NickMonrad/kernel-ai-assistant/issues/260) | Copy tool call content for debugging | Phase 3 | ✅ Done — PR #325/#326 |
| [#261](https://github.com/NickMonrad/kernel-ai-assistant/issues/261) | Skill discoverability UI | Phase 3 | ⬜ Pending |
| [#264](https://github.com/NickMonrad/kernel-ai-assistant/issues/264) | Jandal doesn't know his own culture | Phase 3 | ✅ Done (PR #268) |
| [#265](https://github.com/NickMonrad/kernel-ai-assistant/issues/265) | Calendar event intent | Phase 3 | ✅ Done — PR #309 |
| [#230](https://github.com/NickMonrad/kernel-ai-assistant/issues/230) | Review `safeTokenCount()` token alignment logic | Phase 3 (technical debt) | ✅ Done |
| [#231](https://github.com/NickMonrad/kernel-ai-assistant/issues/231) | NPU fallback rejects QTI Snapdragon devices | Phase 3 (device compat) | ✅ Done |
| [#232](https://github.com/NickMonrad/kernel-ai-assistant/issues/232) | Chicory WASM performance design constraint | Phase 5 | ⬜ Open — design note, guides skill authoring guidelines |
| [#272](https://github.com/NickMonrad/kernel-ai-assistant/issues/272) | GPS weather routing — model always used JS skill | Phase 3 | ✅ Done (PR #274) |
| [#301](https://github.com/NickMonrad/kernel-ai-assistant/issues/301) | Switch vec0 tables to `distance_metric=cosine` | Phase 3A | ✅ Done |
| [#311](https://github.com/NickMonrad/kernel-ai-assistant/issues/311) | Home Assistant integration skill | Phase 3/5 | ⬜ Pending |
| [#312](https://github.com/NickMonrad/kernel-ai-assistant/issues/312) | Google Home integration skill | Phase 3/5 | ⬜ Pending |
| [#313](https://github.com/NickMonrad/kernel-ai-assistant/issues/313) | DuckDuckGo web search skill | Phase 3/5 | ✅ Done |
| [#314](https://github.com/NickMonrad/kernel-ai-assistant/issues/314) | Donetick task integration | Phase 3/5 | ⬜ Pending |
| [#315](https://github.com/NickMonrad/kernel-ai-assistant/issues/315) | Personal notes, reminders, shopping list — Room DB MVP | Phase 3 | ✅ Done |
| [#316](https://github.com/NickMonrad/kernel-ai-assistant/issues/316) | Plex media skill | Phase 3/5 | ⬜ Pending |
| [#317](https://github.com/NickMonrad/kernel-ai-assistant/issues/317) | Send calendar invites to contacts | Phase 3 | ✅ Done |
| [#319](https://github.com/NickMonrad/kernel-ai-assistant/issues/319) | resolveDate fails on natural date formats | Phase 3 (bug) | ✅ Done — PR #325 |
| [#320](https://github.com/NickMonrad/kernel-ai-assistant/issues/320) | resolveTime single-digit minute padding | Phase 3 (bug) | ✅ Done — PR #325 |
| [#321](https://github.com/NickMonrad/kernel-ai-assistant/issues/321) | Alarm AM/PM no-colon format (`10pm` → `01:00`) | Phase 3 (bug) | ✅ Done — PR #325 |
| [#322](https://github.com/NickMonrad/kernel-ai-assistant/issues/322) | Model uses stale weather from memory instead of tool | Phase 3 (bug) | ✅ Done — PR #326 |
| [#323](https://github.com/NickMonrad/kernel-ai-assistant/issues/323) | search_memory returns low-quality short fragments | Phase 3 (bug) | ✅ Done — PR #326 |
| [#324](https://github.com/NickMonrad/kernel-ai-assistant/issues/324) | Tomorrow alarm sets for today | Phase 3 (bug) | ⚠ Partial — PR #326 warning label; full fix tracked in #327 |
| [#327](https://github.com/NickMonrad/kernel-ai-assistant/issues/327) | Full date-specific alarm via `AlarmManager.setExact()` | Phase 3C | ✅ Done |
| [#334](https://github.com/NickMonrad/kernel-ai-assistant/issues/334) | search_memory misses episodic + nearby core memories | Phase 3D | ✅ Done |
| [#335](https://github.com/NickMonrad/kernel-ai-assistant/issues/335) | Alarm params: hours/minutes wrong for PM times | Phase 3 (bug) | ✅ Done — PR #339 |
| [#336](https://github.com/NickMonrad/kernel-ai-assistant/issues/336) | System time / 24hr time prompt-induced error (1pm=13 bug) | Phase 3 (bug) | ✅ Done — PR #339 |
| [#339](https://github.com/NickMonrad/kernel-ai-assistant/issues/339) | Alarm time param fix + get_system_info datetime + parser fix | Phase 3 (PR) | ✅ Merged |
| [#340](https://github.com/NickMonrad/kernel-ai-assistant/issues/340) | Skill loading architecture vs AI Edge Gallery | Phase 3 (research) | ✅ Closed — decomposed into #341, #342, #343 |
| [#341](https://github.com/NickMonrad/kernel-ai-assistant/issues/341) | Lazy skill loading (`load_skill` pattern) | Phase 3A | ✅ Done — PR #369 |
| [#342](https://github.com/NickMonrad/kernel-ai-assistant/issues/342) | Model settings: topK, temperature, task-aware presets | Phase 3A | ✅ Done — PR #388 |
| [#343](https://github.com/NickMonrad/kernel-ai-assistant/issues/343) | Thinking budget configuration (toggle + budget) | Phase 3A | ✅ Done — PR #413 (toggle wired to LiteRT-LM Channel API) |
| [#345](https://github.com/NickMonrad/kernel-ai-assistant/issues/345) | Phase 3A: Inference & Prompt Architecture (parent) | Phase 3 | 🔖 Tracking |
| [#346](https://github.com/NickMonrad/kernel-ai-assistant/issues/346) | Phase 3B: Brand & Visual Identity (parent) | Phase 3 | ✅ Closed — completed |
| [#347](https://github.com/NickMonrad/kernel-ai-assistant/issues/347) | Phase 3C: Core Skills Completion (parent) | Phase 3 | 🔖 Tracking |
| [#348](https://github.com/NickMonrad/kernel-ai-assistant/issues/348) | Phase 3D: Memory & Data Improvements (parent) | Phase 3 | 🔖 Tracking |
| [#349](https://github.com/NickMonrad/kernel-ai-assistant/issues/349) | Phase 3E: Community & Integration Skills (parent) | Phase 3 | 🔖 Tracking |
| [#350](https://github.com/NickMonrad/kernel-ai-assistant/issues/350) | Phase 3F: Voice Interface (parent) | Phase 3 | 🔖 Tracking |
| [#353](https://github.com/NickMonrad/kernel-ai-assistant/issues/353) | Tier 2: QuickIntentRouter + MiniLM classifier | Phase 3 | ✅ Done — MiniLM-L6-v2 INT8 bundled, 30+ intents, PRs #406 #408 #409 |
| [#373](https://github.com/NickMonrad/kernel-ai-assistant/issues/373) | Actions tab FallThrough → Chat bridge | Phase 3 | ✅ Done — PR #410 (deferred initialQuery until ViewModel ready) |
| [#402](https://github.com/NickMonrad/kernel-ai-assistant/issues/402) | Profile parser truncation — loses hardware/gaming/AI prefs | Phase 3 (bug) | ✅ Fixed — PR #411 (location field, `.take(20)`, new pattern categories) |
| [#403](https://github.com/NickMonrad/kernel-ai-assistant/issues/403) | Weather skill ignores profile location — GPS-only | Phase 3 (bug) | ✅ Fixed — PR #412 (profile location fallback via Nominatim) |
| [#405](https://github.com/NickMonrad/kernel-ai-assistant/issues/405) | FallThrough bridge drops query — Chat opens blank | Phase 3 (bug) | ✅ Fixed — PR #410 (race condition fix) |
| [#407](https://github.com/NickMonrad/kernel-ai-assistant/issues/407) | WebSearchSkill — Brave/Tavily API for LLM tool calling | Phase 3C | ⬜ Pending |
| [#493](https://github.com/NickMonrad/kernel-ai-assistant/issues/493) | Multi-turn spike — slot fill loop, disambig chips | Phase 3G | ✅ Done (spike) |
| [#518](https://github.com/NickMonrad/kernel-ai-assistant/issues/518) | Research: multi-turn dialog state machine patterns | Phase 3G | ✅ Done (research consumed) |
| [#519](https://github.com/NickMonrad/kernel-ai-assistant/issues/519) | User profile parser bugs + Phase 2b LLM extraction | Phase 3D | ✅ Done — PR #520 |
| [#521](https://github.com/NickMonrad/kernel-ai-assistant/issues/521) | Media control intents: pause, stop, skip, previous | Phase 3H | ✅ Done — PR #520 |
| [#522](https://github.com/NickMonrad/kernel-ai-assistant/issues/522) | Deterministic slot-fill + confirmation baseline | Phase 3G | ✅ Done |
| [#524](https://github.com/NickMonrad/kernel-ai-assistant/issues/524) | Add podcast patterns to QIR | Phase 3H | ✅ Done — PR #520 |
| [#525](https://github.com/NickMonrad/kernel-ai-assistant/issues/525) | Timer management — list, pause, cancel individual timers | Phase 3H | ✅ Done — PR #520 |
| [#526](https://github.com/NickMonrad/kernel-ai-assistant/issues/526) | Side panel: active alarms and timers in nav drawer | Phase 3H | ✅ Done — PR #530 |
| [#529](https://github.com/NickMonrad/kernel-ai-assistant/issues/529) | Improve LLM tool selection for bulk list operations | Phase 3H | 🔄 Open — on-device verification needed |
| [#591](https://github.com/NickMonrad/kernel-ai-assistant/issues/591) | NeedsSlot for remaining bare-query intents (`make_call`, `create_calendar_event`, etc.) | Phase 3G | ✅ Done — PR #712 |
| [#593](https://github.com/NickMonrad/kernel-ai-assistant/issues/593) | Minor UX: icon on model download screen | Phase 3B | ✅ Done |
| [#599](https://github.com/NickMonrad/kernel-ai-assistant/issues/599) | Unit tests for ActionsViewModel slot-fill state machine | Phase 3G | ✅ Done — PR #712 |
| [#600](https://github.com/NickMonrad/kernel-ai-assistant/issues/600) | Slot fill spec: document expected multi-step interactions per intent | Phase 3G | ✅ Done — PR #712 |
| [#601](https://github.com/NickMonrad/kernel-ai-assistant/issues/601) | Multi-slot: re-check for missing slots after each slot reply | Phase 3G | ✅ Done — PR #712 |
| [#608](https://github.com/NickMonrad/kernel-ai-assistant/issues/608) | Colloquial weather phrases fall through to LLM instead of weather skill | Phase 3C | ✅ Done — PR #667 follow-up completed the routing/references path |
| [#617](https://github.com/NickMonrad/kernel-ai-assistant/issues/617) | Homescreen widget for quick actions / voice | Phase 3F | ✅ Done — PR #847 |
| [#619](https://github.com/NickMonrad/kernel-ai-assistant/issues/619) | `date_diff` tool — native date arithmetic (LLM arithmetic unreliable) | Phase 3C | ✅ Done |
| [#620](https://github.com/NickMonrad/kernel-ai-assistant/issues/620) | Bypass `needsConfirmation` for no-param MiniLM matches | Phase 3G | ✅ Done |
| [#621](https://github.com/NickMonrad/kernel-ai-assistant/issues/621) | Multi-turn QIR: dispatch pending intent on user confirmation | Phase 3G | ✅ Done |
| [#624](https://github.com/NickMonrad/kernel-ai-assistant/issues/624) | Add more NZ truth memories (Kiwi memes + cultural touchpoints) | Phase 3B | ✅ Done |
| [#754](https://github.com/NickMonrad/kernel-ai-assistant/issues/754) | Verbal stop command during TTS playback | Phase 3F | ✅ Done — PR #789 |
| [#755](https://github.com/NickMonrad/kernel-ai-assistant/issues/755) | Incremental / low-latency streaming TTS during generation | Phase 3F | ✅ Done — PR #780 |
| [#763](https://github.com/NickMonrad/kernel-ai-assistant/issues/763) | Voice-friendly spoken response rendering | Phase 3F | ✅ Done — PR #771 |
| [#770](https://github.com/NickMonrad/kernel-ai-assistant/issues/770) | Sherpa voice quality evaluation | Phase 3F | ✅ Done — PR #780 |
| [#775](https://github.com/NickMonrad/kernel-ai-assistant/issues/775) | TTS quality fixes (URL colon, speech rate, sentence splitting) | Phase 3F | ✅ Done — PR #780 |
| [#781](https://github.com/NickMonrad/kernel-ai-assistant/issues/781) | Semaine emotional TTS styles | Phase 3F | ⛔ Closed — superseded by #817 |
| [#782](https://github.com/NickMonrad/kernel-ai-assistant/issues/782) | VCTK speaker selection | Phase 3F | ✅ Done — PR #805 |
| [#785](https://github.com/NickMonrad/kernel-ai-assistant/issues/785) | Per-message speaker button | Phase 3F | ✅ Done — PR #789 |
| [#786](https://github.com/NickMonrad/kernel-ai-assistant/issues/786) | Expanded TTS settings (pitch, auto-speak, max sentences) | Phase 3F | ✅ Done — PR #789 |
| [#717](https://github.com/NickMonrad/kernel-ai-assistant/issues/717) | Harden Android native STT on-device recognizer path | Phase 3F | ✅ Done — PR #718 |
| [#727](https://github.com/NickMonrad/kernel-ai-assistant/issues/727) | Chat voice foundation for conversational push-to-talk | Phase 3F | ✅ Done — PR #731 |
| [#728](https://github.com/NickMonrad/kernel-ai-assistant/issues/728) | Chat voice UI/UX and turn-taking controls | Phase 3F | ✅ Done — PR #735 |
| [#729](https://github.com/NickMonrad/kernel-ai-assistant/issues/729) | Better local TTS engine for conversational voice | Phase 3F | ✅ Done — PR #804 |
| [#741](https://github.com/NickMonrad/kernel-ai-assistant/issues/741) | Chat voice mode switch (one-shot vs back-and-forth) | Phase 3F | ✅ Done — PR #744 |
| [#817](https://github.com/NickMonrad/kernel-ai-assistant/issues/817) | Semaine speaker selection (all 4 speakers) | Phase 3F | ✅ Done — PR #818 |
| [#788](https://github.com/NickMonrad/kernel-ai-assistant/issues/788) | VITS noise_scale expressiveness tuning | Phase 3F | ✅ Done |
| [#756](https://github.com/NickMonrad/kernel-ai-assistant/issues/756) | Research: evaluate custom Piper voice training | Phase 3F | ⬜ Pending |
| [#783](https://github.com/NickMonrad/kernel-ai-assistant/issues/783) | Kokoro-82M / VoxSherpa + expressiveness research | Phase 3F | ✅ Done |
| [#784](https://github.com/NickMonrad/kernel-ai-assistant/issues/784) | Kiwi language corpus tuning | Phase 3F | ⬜ Pending |
| [#790](https://github.com/NickMonrad/kernel-ai-assistant/issues/790) | Voice slot-fill retry on no-speech + cancel phrases | Phase 3F | ✅ Done — PR #825 |
| [#791](https://github.com/NickMonrad/kernel-ai-assistant/issues/791) | Start-listening audio cue for Quick Actions voice capture | Phase 3F | ✅ Done — PR #825 |
| [#823](https://github.com/NickMonrad/kernel-ai-assistant/issues/823) | Voice memo / note-taking native skill | Phase 3F | ✅ Done |
| [#824](https://github.com/NickMonrad/kernel-ai-assistant/issues/824) | QA gate: Phase 3F real-device voice validation (current stack) | Phase 3F | ⬜ Pending |
| [#828](https://github.com/NickMonrad/kernel-ai-assistant/issues/828) | TTS pronoun normalisation (my/I → your/you) | Phase 3F | ✅ Done |
| [#821](https://github.com/NickMonrad/kernel-ai-assistant/issues/821) | Sherpa-ONNX / Sherpa-ncnn STT + VAD evaluation | Phase 3F | ⬜ Pending |
| [#675](https://github.com/NickMonrad/kernel-ai-assistant/issues/675) | Comprehensive Quick Actions + weather voice QA matrix | Phase 3F | 🔴 Closed |
| [#588](https://github.com/NickMonrad/kernel-ai-assistant/issues/588) | VoiceSession architecture for slot-fill + follow-on assistant mode | Phase 3F | ✅ Done |
| [#905](https://github.com/NickMonrad/kernel-ai-assistant/issues/905) | Conversation archive, pin, and drag-to-reorder | Phase 3J | ✅ Done — PR #924 |

---

## Key Resources

| Resource | URL |
|----------|-----|
| Gemma-4 E-2B (LiteRT) | [huggingface.co/litert-community/gemma-4-E2B-it-litert-lm](https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm) |
| Gemma-4 E-4B (LiteRT) | [huggingface.co/litert-community/gemma-4-E4B-it-litert-lm](https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm) |
| Arctic Embed M v1.5 | [Snowflake/snowflake-arctic-embed-m-v1.5](https://huggingface.co/Snowflake/snowflake-arctic-embed-m-v1.5) (Apache-2.0; temporary runtime host is the public rolling [Jandal GitHub release](https://github.com/NickMonrad/kernel-ai-assistant/releases/tag/model-arctic-embed-m-v1.5-current); long-term community publication tracked in #1563) |
| FunctionGemma-270M Mobile Actions | [huggingface.co/litert-community/functiongemma-270m-ft-mobile-actions](https://huggingface.co/litert-community/functiongemma-270m-ft-mobile-actions) |
| LiteRT-LM | [github.com/google-ai-edge/LiteRT-LM](https://github.com/google-ai-edge/LiteRT-LM) — stable target 0.18.0 tracked in #31 |
| sqlite-vec | [github.com/asg017/sqlite-vec](https://github.com/asg017/sqlite-vec) |
| Chicory (Wasm) | [github.com/nickkmonrad/chicory](https://github.com/nickkmonrad/chicory) |