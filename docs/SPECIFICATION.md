# Technical Specification: Jandal AI — Local-First Android AI Assistant

> **Last updated:** 2026-09-24 (#1559 Arctic Embed M v1.5 / cosine documentation reconciliation)
>
> This is the authoritative technical specification for Jandal AI. For feature status and
> delivery timeline, see [`ROADMAP.md`](./ROADMAP.md).

---

## 1. Executive Summary

Jandal AI is a privacy-centric, local-first mobile assistant for Android. Inference runs
entirely on-device via Google AI Edge (LiteRT), and normal app data is local by default.
Explicit user-enabled integrations may exchange only the narrowly scoped data required for
that integration. The system uses a **Resident Agent Architecture** with three tiers of
intent routing, a local RAG memory pipeline, and a modular skill framework for extensibility.

**Design principles:**
- Local-first: inference and core processing stay on-device; app data is local by default, with explicit integrations opt-in
- Resident model: Gemma-4 stays loaded on GPU between queries, and is released under memory pressure or when the app is backgrounded — no cold-start per query
- Deterministic fast path: simple device actions handled by regex, then a MiniLM classifier, before any LLM call
- Context-window managed: before the window fills (a projected 75%, among other checks), the native conversation is reset and replays the fixed prompt plus recent turns (sliding window). Older messages stay in Room; RAG recall of them within the same chat is limited today (#2875). Compaction design: #1594
- Security-first: no silent sending of messages, Wasm sandboxing, no prompt-injection exfiltration

---

## 2. System Architecture

The assistant is built on a **Brain–Memory–Action** triad, orchestrated centrally in Kotlin.

```
┌──────────────────────────────────────────────────────────┐
│                     User Input (text/voice)               │
└────────────────────────────┬─────────────────────────────┘
                             │
                    ┌────────▼────────┐
                    │  Tier 1          │  Wake word, on-device ONNX ("Hey Jandal")
                    │  "Hey Jandal"   │  Verified by Whisper tiny.en (scores below the 0.75 fast path); triggers Tier 2
                    └────────┬────────┘
                             │
                    ┌────────▼────────┐
                    │  Tier 2          │  QuickIntentRouter (regex, then
                    │  Fast Actions   │  MiniLM classifier) — torch, timer,
                    │                 │  alarm, DND, bluetooth, wifi, time, battery
                    └────────┬────────┘
                             │ fall-through
                    ┌────────▼────────┐
                    │  Intent         │  Deterministic slot extractors only,
                    │  Recovery       │  no LLM call (best guess >= 0.55)
                    └────────┬────────┘
                             │ not recovered
                    ┌────────▼────────┐
                    │  Tier 3          │  Gemma-4 E-4B / E-2B on GPU
                    │  Deep Reasoning │  RAG context + native tool calling
                    │                 │  TTFT ~2.3s, resident in memory
                    └─────────────────┘
```

### 2.1 Module Structure

```
:app                      Entry point, Hilt DI, navigation, splash screen, Application lifecycle
:acceptance:boot-restore  Instrumented acceptance harness for boot-completed restore
:acceptance:timer-cancel  Instrumented acceptance harness for timer cancellation
:core:inference           LiteRT inference engine, KernelModel catalogue, LlmDispatcher, hardware tier detection, inference services
:core:memory              Room-canonical memory, sqlite-vec cosine indexes, Arctic Embed M v1.5 RAG
:core:voice               Speech input and output: STT and TTS engines, wake word, voice preferences
:core:skills              SkillRegistry, SkillExecutor, QuickIntentRouter, Intent Recovery Orchestrator, native Kotlin skills
:core:wasm                Placeholder for the community-skill Wasm runtime (Phase 5, #706); engine not chosen (ADR-0006)
:core:ui                  Shared Compose components and Material 3 theme
:core:model-availability  Model role availability state, download state mapping and model cards
:core:permissions         Capability registry, runtime permission readiness and repair routes
:core:datetime            Date and time display preferences and formatting
:core:executorch          Shared ExecuTorch runtime (sole owner of org.pytorch:executorch-android)
:feature:chat             ChatScreen, ChatViewModel, ActionsScreen, ActionsViewModel
:feature:convert          Convert tab: units, cooking measures and currency conversion
:feature:settings         Memory management, model settings, voice and date and time settings, persona config
:feature:widget           Glance homescreen widget, VoiceCommandActivity, WidgetTextInputActivity, WidgetNavigator
```

### Lists synchronisation seam

Lists synchronisation follows the existing local-first path:

`Room-backed Lists → authoritative atomic mutation/change-recording seam → optional transport adapter → provider`

Room remains the authoritative state consumed by Lists UI, skills and widgets. Local mutations commit through the atomic Room/change-recording seam before any transport attempt, so Lists remain usable offline. Only explicitly bound Lists are passed to a transport, and provider bindings remain metadata separate from Jandal stable list/item identities.

The shipped optional provider is a user-configured Nextcloud Tasks server using CalDAV/VTODO. Conditional writes use provider ETags (including `If-Match`) to avoid blind overwrites. Sharing uses Nextcloud's user/group ACLs; read-only or removed access blocks writes, and stranded changes require explicit Keep-local-copy or Discard resolution. Copies are unbound and never auto-publish or silently re-associate. See the transport-independent [Shared Lists sync contract](./specs/shared-lists-sync.md) and the provider-specific [Nextcloud Tasks sync contract](./specs/nextcloud-tasks-sync.md) for detailed behaviour.

### 2.2 Model Inventory

| Model | Role | Size | Backend | Loading |
|-------|------|------|---------|---------|
| Gemma-4 E-4B | Reasoning, tool calling | ~3.5GB | GPU (OpenCL) | Eager at startup; stored in app-specific external storage (`getExternalFilesDir("models")`), which Android deletes on uninstall (#20, PR #57) |
| Gemma-4 E-2B | Reasoning (8GB devices) | ~2.5GB | GPU (OpenCL) | Eager at startup; stored in app-specific external storage (`getExternalFilesDir("models")`), which Android deletes on uninstall |
| Arctic Embed M v1.5 | Semantic embeddings (768-dim) | 113,850,784-byte INT8 model + 231,508-byte vocabulary | CPU | Lazy on first RAG query; anonymous HTTPS assets from public release `model-arctic-embed-m-v1.5-current`; validated SHA-256 provenance in #1559 evidence |

> **FunctionGemma-270M deprecated (13 Apr 2026, removed 15 Apr 2026 in #358):** Its 289MB footprint causes lmkd to
> terminate the process during Gemma-4's GPU kernel compilation peak (~4–5GB transient).
> After testing 5 loading strategies (#219), simple device actions were migrated to a
> zero-memory `QuickIntentRouter`; complex tool calls use Gemma-4 natively (#218, #219; see #345 and #341).

> **Release under memory pressure:** The resident engine is released, not kept for the life of the process.
> `KernelAIApplication.onTrimMemory` calls `releaseForMemoryPressure()` at `TRIM_MEMORY_RUNNING_CRITICAL` and at
> `TRIM_MEMORY_BACKGROUND` or higher. The engine is not released while a generation is active, and it reloads on the next use.

### 2.3 Hardware Tiering

| Component | Performance Tier (12GB+ RAM) | Compatibility Tier (8GB RAM) |
|-----------|------------------------------|------------------------------|
| Reasoning | Gemma-4 E-4B | Gemma-4 E-2B |
| Embeddings | Arctic Embed M v1.5 (768-dim) | Arctic Embed M v1.5 (768-dim; 256-dim Matryoshka deferred to #429) |
| GPU backend | OpenCL (Adreno 740) | OpenCL |
| Context window | 4,000 tokens | 2,000 tokens |
| Model file size | ~3.5GB (E4B) | ~2.5GB (E2B) |

> **Token alignment guard:** Exact powers of 2 (4096, 8192) are avoided for `maxNumTokens`.
> `safeTokenCount()` nudges values down by ~2.4% (e.g. 4096→4000) to prevent a LiteRT GPU
> `reshape::Eval` buffer-alignment bug on Adreno GPUs.

### 2.4 LlmDispatcher

All LiteRT operations run on a single-threaded `LlmDispatcher` (`Executors.newSingleThreadExecutor`,
thread name `llm-inference`). This prevents concurrent native API calls on the non-thread-safe
LiteRT engine. All coroutines doing inference use `withContext(LlmDispatcher)`.

### 2.5 GPU OOM Protection

`InferenceLoadingService` is a foreground service (`FOREGROUND_SERVICE_TYPE_SPECIAL_USE`) that
starts during Gemma-4 GPU initialisation (~20s). It keeps `oom_score_adj` at 0, preventing
Samsung lmkd from demoting the process to cached (adj ~700) during the GPU kernel compilation
peak. The service stops automatically once `InferenceEngine.isReady` becomes true.

### 2.6 Active Generation Foreground Protection

`InferenceGenerationService` is held from an accepted chat request, typed or spoken, until its turn ends (`ChatViewModel.sendMessage` via `holdForAcceptedReply`). A voice quick action holds it from the spoken request, while the app is still in the foreground (`MainActivity`, via `startVoiceHandoff`). A local answer releases that hold when its skill finishes, or, if it is spoken, when its speech stops or fails, and a `NeedsSlot` route releases it when routing ends. A chat hand-off (a fall-through, a planner route, or a confirmation, including a skill miss that falls through) passes the hold to the chat turn instead: the chat turn takes its own hold on acceptance, while the activity is still in the foreground, and only then releases the quick action's hold, so no moment is left without a hold. Each hold is independent and carries its own sequence: an owner releases only its own sequence through `endVoiceHandoff`, so a finished turn or an older hand-off cannot release a newer request's hold, and a stale or already-released sequence is a no-op. The service stops only when no hold is live. Each hold also ends at a 180 s cap. A voice reply that is spoken keeps its turn's hold until its speech stops or fails (`ChatViewModel.replySpeechHoldSeq`), with the screen on or off, because the screen can turn off before or during the speech. That hold still ends at the turn's 180 s cap, after which only the speech hold (630 s, 10.5 min, after the last speech start) keeps a running service up. A typed reply, or a voice turn that speaks nothing, releases at turn end. A voice quick action's local answer keeps its hold until its speech stops or fails. The cap is longer than the 150 s model init watchdog, so a slow init does not lose the service. A chat reply calls `start()` once the engine and conversation are ready, the generation mutex is acquired, and a native request is about to be sent. When the OS refuses a background start (`ForegroundServiceStartNotAllowedException`), the start still counts as held if the process is at foreground-service importance (≤ 125) or the service is already promoted. Otherwise the start is refused: its own hold ends at once and the reply fails fast with `BackgroundStartRefusedException`. A refused voice reply speaks and persists "I couldn't finish that in the background. Ask me again with Jandal open."; a refused typed reply persists the same text without speech. A stop requested before Android promotes the service with `startForeground()` is deferred until promotion, so rapid completion or cancellation cannot race the required foreground-service startup. The generation/cancellation path stops the service on completion, failure, or cancellation, except while a turn hold, a speech hold, or the 30 s reply linger keeps it up.

---

## 3. Memory Architecture

### 3.1 Short-Term (Session) Memory

- **Implementation:** LiteRT-LM KV Cache
- **Window:** 4,000 tokens (Performance) / 2,000 tokens (Compatibility)
- **Proactive reset:** At ~75% capacity, `ChatViewModel` injects history-aware system prompt
  and resets the conversation, preserving selected turns
- **Token estimation:** `ContextWindowManager.estimateTokens()` (~3 chars/token heuristic).
  History selection subtracts the estimated system prompt and tool-declaration cost plus the
  response reserve. Only complete non-tool prefills that cover the estimated system and request
  prompt calibrate tool cost; the total fixed-prompt estimate never falls below its 2,400-token
  floor or the fallback declaration estimate. Context-use estimates include the fixed prompt.
- **Cancel generation:** Tapping cancel clears the stuck spinner and resets the LiteRT
  conversation state (`#28`). Without this fix, a cancelled generation would leave the UI
  in a perpetual loading state with stale LiteRT conversation context.

### 3.2 Prompt Assembly Order

```
[System Prompt]          ← persona (FULL / HALF / BORING; MINIMAL for tool turns), date/time
[Runtime Context]        ← model name, backend (GPU/NPU/CPU), device info (`#81`, `#82`)
[User Profile]           ← structured YAML injection (name, role, environment, context, rules)
[Core Memories]          ← permanent facts split by category:
                            user (coreTopK=10), agent_identity (identityTopK=5)
                            USER CORE cutoff: cosine distance ≤ 0.789
                            IDENTITY cutoffs: vibes 1–5 ≤ 0.759 / 0.764 / 0.737 / 0.720 / 0.691
                            KIWI cutoffs: vibes 1–5 ≤ 0.564 / 0.731 / 0.667 / 0.620 / 0.500
                            EPISODIC cutoff: cosine distance ≤ 0.666 (episodicTopK=3)
                            MESSAGE cutoff: cosine distance ≤ 0.650 (topK=3)
[Conversation Window]    ← selected recent turns (75% token budget)
[Current User Message]   ← with RAG context prepended; tool instructions prepended only for tool-like turns
```

**Identity tiers:** `IdentityTier.FULL` (Chat) includes greeting, vocab phrases, profile, and history.
`IdentityTier.MINIMAL` (Actions tab / tool-like turns) uses a slim prompt with no profile/history.

**Persona modes:** `PersonaMode.FULL`, `HALF`, and `BORING` are user-selectable from Model Management.
New installs default to **Half a Jandal**. Full mode keeps the strongest Kiwi flavour, Half mode keeps
the tone but reduces random slang and trims kiwi-memory injection, and Boring mode disables Kiwi vocab
and kiwi RAG entirely.

**Per-turn tool injection:** The `[Tool Use]` block is no longer baked into every chat system prompt.
`ChatViewModel` injects it only when the current turn is considered tool-like:

- `QuickIntentRouter.RouteResult.FallThrough` has a non-null `bestGuess`, or
- `looksLikeToolQuery(text)` matches explicit tool-oriented phrasing such as "search Wikipedia",
  "look up", "system info", "set alarm", "remember", or "add to my list"

This keeps ordinary chat lean while preserving tool guidance for explicit tool requests. When adding a
new skill whose user phrasing is not obviously tool-like, the corresponding router coverage or
`looksLikeToolQuery(...)` patterns should be updated so the skill remains reachable.

**Per-turn reasoning bias:** For turns that are *not* classified as tool-like, `ChatViewModel`
injects a soft non-tool instruction: prefer direct reasoning, but still allow tools when the
request is clearly about current, external, or retrieved information. This is intentionally not a
hard "never call tools" rule; a stricter version caused visible internal conflict in Gemma's
thinking traces for some `get_system_info` requests before the tool was correctly invoked.

All sections are conditionally included — omitted entirely if no results meet their distance threshold. Token budget is allocated sequentially: Core → Episodic → Message History.

### 3.3 Long-Term (Semantic) Memory

- **Vector store:** sqlite-vec (compiled via NDK for arm64-v8a), bundled as `libkernelvec.so`
- **Embedding model:** Arctic Embed M v1.5 — normalized 768-dim vectors; query-only retrieval prefix; document vectors are unprefixed.
- **Five cosine vec0 tables:**
  - `core_memories_vec` — permanent facts about the user and NZ cultural truths (Settings → Core Memories)
  - `episodic_memories_vec` — distilled conversation summaries from `EpisodicDistillationUseCase` (Settings → Episodic Memories)
  - `kiwi_memories_vec` — Jandal/NZ cultural corpus
  - `message_embeddings` — per-message vectors for intra-conversation fuzzy recall (Settings → Message History (RAG))
  - `chat_summaries_vec` — the summary of a chat's earlier messages, for recall in that chat only (#2881). Nothing writes one yet (#2882)
- **Retrieval:** cosine distance `1 - cosine_similarity`; lower values are more similar and score is `1 - distance`. Phase B uses separately calibrated message (`0.650`), user-core (`0.789`), episodic (`0.666`), identity-by-vibe (`0.759` / `0.764` / `0.737` / `0.720` / `0.691`) and Kiwi-by-vibe (`0.564` / `0.731` / `0.667` / `0.620` / `0.500`) limits. Calibration and held-out evidence, fixture hashes and limitations: [`1559-arctic-phase-b-calibration.md`](research/1559-arctic-phase-b-calibration.md).
- **Index identity and migration:** a persisted Arctic model SHA, vocabulary SHA, 768-dimension and cosine-version identity prevents querying stale vectors. On mismatch, the app recreates all five derived indexes and re-embeds canonical Room content; failed rebuilds remain retryable and do not delete Room data.
- **Separate databases:** Room (`kernel_db.db`) remains canonical relational storage; native SQLite (`kernel_vectors.db`) stores derived vectors (Room doesn't support vec0 virtual tables).
- **Archiving (#1828):** `prune()` runs on every write. It deletes no memory because of age or number:
  1. **Orphan pass** — deletes episodic memories whose conversation no longer exists, with their vectors. The daily archive clean-up runs this pass too.
  2. **Age pass** — sets `status` to `archived` on active episodic memories where both `createdAt` and `lastAccessedAt` are older than 30 days. `lastAccessedAt` is updated on every RAG retrieval, so a recalled memory stays active.
  3. **Limit pass** — keeps the 500 active episodic memories that were saved or recalled last (the later of `createdAt` and `lastAccessedAt`) and archives the rest.
  - An archived memory keeps its row, source links and vector. It is not recalled: search passes only the active row IDs. The Memory screen lists it as archived. Deleting it, forgetting it or deleting its chat removes the row, the links and the vector. The archive has no size limit, because nothing is deleted automatically (#1817).
  - Core memories: never archived or deleted automatically. Only the user deletes them (#2940; a review prompt past a soft limit is still open in #1828).
- **Deleting a chat:** deleting a chat, or auto-deleting an archived chat past retention, removes its episodic memory rows in the same Room transaction as the chat. Their vectors live in a separate database, so they are removed after that commit, not in the same transaction; a failed vector delete leaves a stray vector, which is never recalled; nothing sweeps those yet (#2940). Core memories are kept, including core memories saved from the chat. Archiving or restoring a chat deletes nothing. Recall reads only episodic rows whose conversation still exists (#2941).

- **Chat summaries (#2881, ADR-0025):** the `chat_summaries` table holds at most one summary per chat, with its first and last source message, generation and schema version. It is prompt state: never an episodic memory or a user fact, and not on the Memory screens. The messages stay as they are.
  - A confirmed forget deletes every chat's summary in its own transaction, because a summary can state a fact in words that no message has. Hiding or deleting a covered message deletes that chat's summary, and so does an undo that brings one back. The undo does not restore a summary. Deleting a chat deletes its summary. The vector goes after the commit.
  - A summary is saved only if no forget or undo ran, and none of its messages was hidden or deleted, since its messages were read.
  - Recall leaves out the messages that the summary in the prompt covers, and a stored summary that covers nothing more.

#### 3.3.1 Core Memory Schema

Core memories are stored in the `core_memories` Room table with the following fields:

| Field | Type | Purpose |
|-------|------|---------|
| `rowId` | Long (PK) | Auto-generated row ID, also the vector's row ID |
| `id` | String | UUID |
| `content` | String | The raw text embedded and injected into prompts |
| `category` | String | `"user"` (facts about the user) or `"agent_identity"` (NZ cultural truths) |
| `createdAt` | Long | When it was saved, epoch millis |
| `lastAccessedAt` | Long | Updated on every RAG retrieval |
| `term` | String | Short display name, e.g. `"Pavlova"` (NZ truths only, empty for user facts) |
| `definition` | String | Full human-readable definition (NZ truths only) |
| `triggerContext` | String | When this truth should be surfaced, e.g. `"When discussing Christmas or desserts"` |
| `vibeLevel` | Int | 1–5 energy scale controlling retrieval sensitivity (NZ truths only, defaults to 1) |
| `metadataJson` | String | JSON blob with tags, era, etc. (NZ truths only) |
| `status` | String | `active`, `superseded` or `archived`. Every writer saves `active`; `prune()` archives episodic memories. Nothing sets `superseded` yet |
| `superseded_by` | String? | `id` of the memory that replaced it |
| `said_at` | Long? | The time of the newest source message. For a distilled memory that is the time of the run's messages, not of the fact. Null when not known, and after the text is edited |
| `valid_to` | Long? | When it stopped being true |
| `origin` | String | `user_stated`, `user_edited`, `user_confirmed`, `model_extracted`, `app_generated`, or `unknown` (saved before DB v66) |
| `last_confirmed_at` | Long? | When the user last edited or accepted the saved text |

The last six fields are on `episodic_memories` too (DB v66, #1828).

**Source messages:** `memory_sources` links a core or episodic memory to the user messages it came from, several per memory, with each message's chat and time. A link goes with its memory (foreign key). It has no foreign key to the message or chat, so a core memory's links outlive a deleted chat. Forgetting a message, or marking it as a forget request, removes its links in the same transaction. A distilled memory is linked to every user message of its run. A memory the model saves with `save_memory` is linked to the user's message, or else the one before it, only if that message shares a content word with the saved text. A memory saved outside a chat has no links, and editing a memory's text drops its links.

**Active rows only:** `searchMemories()` passes the active row IDs to the vector search, so an inactive memory takes no place in the top-k. Deleting or forgetting a memory also deletes every memory it replaced, down the chain.

**Distilled messages:** `messages.distilled_at` is set on the messages a finished distillation read. With `forget_state` it gives each message's state: excluded, done or pending. Distillation still selects messages by the chat's `lastDistilledAt`.

**User memory example** (learned from conversation):
```
content:    "User prefers dark mode"
category:   "user"
term:        ""   ← empty for user facts
definition:  ""
vibeLevel:   1   ← default, no vibe filtering
```

**NZ truth memory example** (seeded from `nz_truth_memories.json`):
```
content:    "Pavlova. Meringue dessert. Christmas food. Trans-Tasman rivalry."  ← vectorText, embedded
category:   "agent_identity"
term:       "Pavlova"
definition: "A meringue-based dessert... source of an eternal, fierce debate with Australia."
vibeLevel:  3
```

The `content` field stores the dense `vector_text` from the JSON asset (e.g. `"Pavlova. Meringue dessert. Christmas food."`) — not the human-readable `definition`. Dense keyword text yields better vector similarity matches. The `definition` is stored separately and injected into the prompt at retrieval time.

#### 3.3.2 How Memories Are Injected into Prompts

When `RagRepository.getRelevantContext()` retrieves a core memory result:

- **User fact** (`term` is empty): injected as-is: `"User prefers dark mode"`
- **NZ truth** (`term` non-empty): injected as: `"[NZ Context: Pavlova] A meringue-based dessert... NZ invented it, not Australia."`

The `[NZ Context: ...]` prefix signals to the LLM that this is cultural background knowledge, not a personal fact about the user.

**Example prompt injection (RAG section):**
```
The following context has been retrieved from memory.
[Core Memories — permanent facts about the user]
User prefers dark mode
[End of core memories]

[NZ Cultural Context — general New Zealand knowledge, not facts about the user]
[NZ Context: Pavlova] A meringue-based dessert with crisp crust and soft inside, topped with kiwifruit and cream. NZ and Australia both claim to have invented it (it was definitely NZ).
[End of NZ cultural context]
```

NZ truth (cultural) entries get their own section, so the model never reads them as facts about the user (#3052).

#### 3.3.3 NZ Truth Vibe Metadata

NZ truth entries retain `vibe_level` (1–5) as canonical metadata. Kiwi retrieval uses independent Arctic cosine-distance cutoffs by vibe: `0.564`, `0.731`, `0.667`, `0.620`, and `0.500` for levels 1–5. Agent identity entries use their own independently calibrated limits (`0.759`, `0.764`, `0.737`, `0.720`, `0.691`); they are not filtered through the user-core cutoff. See [`1559-arctic-phase-b-calibration.md`](research/1559-arctic-phase-b-calibration.md) for per-consumer held-out results and sample limits.

**Examples by vibe level:**
- **Vibe 1** — `"Kate Sheppard"` (women's suffrage leader, face of the $10 note) — surfaces for any NZ history or feminism query
- **Vibe 2** — `"Ernest Rutherford"` (split the atom, $100 note) — surfaces for science or NZ intellect queries
- **Vibe 3** — `"Pavlova"` (Christmas dessert, Aus/NZ rivalry) — surfaces when discussing desserts or Christmas, not random queries
- **Vibe 4** — `"Karl Urban"` (Billy Butcher in The Boys) — only surfaces when the query closely matches The Boys, sci-fi franchises, or Kiwi actors
- **Vibe 5** — `"Antony Starr"` (Homelander) — tight match required; won't intrude into unrelated conversations

The shared cosine cutoff runs in `MemoryRepositoryImpl.searchMemories()` after the vec search; per-vibe thresholds are not currently applied.

#### 3.3.4 Memory Management UI

The Settings → Core Memories screen provides:

- **Bulk delete (#110):** Multi-select mode allows the user to select multiple core memories and delete them in one action. A checkbox appears on each memory entry when multi-select is active; a confirm-delete action removes all selected entries from both the Room table and the `core_memories_vec` vec0 table.
- **CRUD operations:** Individual core memories can be viewed, edited, and deleted. New memories can be added manually.
- **Delete and chat messages (#3116):** A delete on the Memory screen ends in the same transaction as "forget X": the chat messages
  linked to the memory, or that state all of it, are marked as forgotten. They stay visible in the chat but are no longer
  summarised, searched or replayed. For an episodic memory only the messages that state all of it
  are marked. The match is strict: a message that is not plainly the same statement is left alone.
- **Undo a forget (#2960):** For 10 minutes after "forget X" in chat, "undo" straight after the reply, the Undo button or "undo the forget"
  brings back the memories with their links, the chat summaries, the messages, the profile sentence and the saved date. What was forgotten is
  held in RAM only (`ForgetUndo`). After the 10 minutes it can't be brought back. The copy is removed then, or as soon as the app next runs
  (within seconds) if the phone slept or Android froze the app. It is removed sooner on use, by a later forget or delete, by a chat delete,
  and when the app's process ends. A delete on the Memory screen has no undo.
- **Delete the messages too (#2939):** When a forget stopped using chat messages that state the fact, or that the memory was made from, its reply
  offers once to delete those. A message that only shares words with it stays. The words are "delete those messages"
  next, or the button. The words count only while that reply, or an answer about this delete, is Jandal's last message and no other question is open. The chat
  then shows each message and the forget request in full, says that it can't be undone, and deletes only after a plain yes to that question, as
  the next message in the same chat within 2 minutes. The whole message rows go, with their index rows and vectors, and so do Jandal's replies about
  that forget. No message of the user goes that the question did not show. An undo can still bring back the rest. A chat named after the start of a deleted message loses that
  name; if a chat still has a title, the reply says that it may still mention it. Nothing is offered or deleted on a locked phone.
- **Category filtering:** Memories are grouped and filterable by category (`user` vs `agent_identity`).
- **Memory stats:** The screen shows total counts for core memories and episodic memories. Archived memories are counted and marked as archived.

### 3.4 Episodic Distillation

On conversation close, `EpisodicDistillationUseCase` uses Gemma-4 to summarise the conversation
into 3–5 episodic memory sentences, stored in `episodic_memories_vec`. This runs fire-and-forget
on `Dispatchers.IO` from `ChatViewModel.onCleared()`.

**Tool-call turn filtering:** Before building the distillation transcript, assistant turns that have
a non-null `toolCallJson` and whose `skillName` appears in `EPHEMERAL_SKILLS` are stripped. The
ephemeral set covers device-state skills whose results would become stale and misleading in future
RAG context (e.g. "The torch is on", "Smart home device turned off"). Only conversational content
is passed to the summarisation model. If fewer than `MIN_TURNS = 4` non-ephemeral messages remain
after filtering, distillation is skipped entirely (#614).

**Ephemeral skills filtered out:**
```
run_intent, toggle_flashlight_on/off, get_weather, get_system_info, get_time, get_date,
set_alarm, set_timer, set_volume, set_brightness, toggle_dnd, toggle_wifi, toggle_bluetooth
```

**Quality filter:** `MIN_SENTENCE_LENGTH = 20` characters is applied to distilled sentences
before embedding. Sentences shorter than 20 chars (e.g. "Yes.", "OK.") are discarded at write
time. A matching `MIN_EPISODIC_CONTENT_LENGTH = 20` filter in `MemoryRepositoryImpl.searchMemories()`
also drops pre-existing short entries from search results, preventing low-signal fragments from
surfacing in `search_memory` responses (#323).

**Interrupted-reply notice:** the assistant message saved for a reply that process death cut off is not conversation content. `EpisodicDistillationUseCase` skips it (`isInterruptedTurnNotice`), as does the embedding index migration. See §6.0, Turn lifecycle.

### 3.5 Testing Memory Behaviour

#### What to verify on first launch after install

1. **Seeding triggered:** Check logcat for `JandalPersona` tag — should log `"Seeding X NZ truth memories"`. Triggered by absence of the current `truths_seeded_v29` SharedPrefs key.
2. **138 entries seeded:** Settings → Core Memories should show ~138 entries with category `agent_identity`.
3. **Correct vector text embedded:** Each entry's `content` is the `vector_text` from the JSON (dense keywords), not the definition.

#### How to test RAG retrieval manually

Ask questions that should trigger specific NZ truths and observe whether Jandal's response reflects the context:

| Query | Expected truth surfaced |
|-------|------------------------|
| "what's a good NZ Christmas dessert?" | Pavlova (vibe 3) |
| "tell me about NZ scientists" | Ernest Rutherford (vibe 2) |
| "who plays homelander?" | Antony Starr (vibe 5 — tight match) |
| "anything interesting about NZ birds?" | Kererū, Tūī, Kiwi (vibe 1–2) |
| "what's a flat white?" | Flat White (vibe 1) |

To inspect what RAG actually injected, enable debug logging for the `RagRepository` tag — it logs raw vec search distances for each query.

#### What good core memories look like

User memories extracted by the LLM during conversation should be short, factual, third-person facts:
```
✅ "User is a software engineer based in Auckland"
✅ "User prefers concise responses"
✅ "User has a cat named Luna"
❌ "We had a long conversation about the user's job" (too vague — episodic, not core)
❌ "Yes" (too short — filtered out by MIN_SENTENCE_LENGTH)
```

NZ truths use `vector_text` (dense keywords for embedding), not `definition`:
```
✅ vector_text: "Pavlova. Meringue dessert. Christmas food. Trans-Tasman rivalry."
❌ vector_text: "A meringue-based dessert with a crisp crust and soft, light inside..."  (too verbose, poor embedding)
```

## 4. Skill & Tool Framework

### 4.1 Tier 2: QuickIntentRouter

A pure-Kotlin regex matcher with a MiniLM-L6-v2 classifier fallback. Deterministically maps user
input to supported device actions in two regex passes before falling through to the classifier.
A fall-through with a best guess at or above `SOFT_FALLBACK_THRESHOLD` (0.55) then goes to the
Intent Recovery Orchestrator (#1094, PR #1095), which fills slots with deterministic extractors
and makes no LLM call. Anything it does not recover goes to Tier 3 (Gemma-4 E4B).

**Two-pass regex routing (`route()`):**

| Pass | Patterns tried | Purpose |
|------|---------------|---------|
| Pass 1 | All patterns with `isFallback = false` | Specific patterns in declaration order |
| Pass 2 | All patterns with `isFallback = true` | Catch-all / broad patterns (e.g. generic `play_media`, smart-home `<device> on/off`) |

Pass 2 only runs if Pass 1 produces no match. This eliminates first-match-wins ordering
fragility: catch-alls are declared `isFallback = true` and never steal matches from specific
patterns regardless of their position in the list.

**MiniLM nearest-neighbour fallback (Stage 2):**

If both regex passes miss, `MiniLMIntentClassifier` (`all-MiniLM-L6-v2`, int8 TFLite, 384-dim)
is invoked. It embeds the (lowercased) input, then computes cosine similarity against
per-intent nearest-neighbour prototype vectors pre-built from `intent_phrases.json`. The
best-matching intent wins if it clears both a confidence floor and an ambiguity margin:

| Threshold | Value | Role |
|-----------|-------|------|
| `MiniLMIntentScorer.CONFIDENCE_THRESHOLD` | 0.50 | Minimum cosine similarity for the classifier to return a match. Kept at or below the soft-fallback threshold so low-confidence guesses reach E4B |
| `AMBIGUITY_MARGIN` | 0.05 | Gap between top-1 and top-2 scores; below this → ambiguous → `null` |
| `QuickIntentRouter` `similarityThreshold` | 0.85 | Gate: a classifier result becomes `ClassifierMatch` only if `confidence ≥ 0.85`. Below it, the result is a `FallThrough` with a best guess |
| `IntentContractRegistry.SOFT_FALLBACK_THRESHOLD` | 0.55 | Minimum best-guess confidence for the Intent Recovery Orchestrator to attempt recovery |

Fast-path intents (`QuickIntentRouter.FAST_PATH_INTENTS`: no-param device actions such as `get_time`, `toggle_wifi`, `stop_media`) use the same 0.85 gate. There is no lower fast-path floor (#2248): a fast-path intent scoring 0.75–0.85 falls through to Stage 3 with its best guess. At or above the gate, fast-path intents execute without confirmation; other classifier matches below 0.90 ask for confirmation (Chat only; Actions and voice run any ClassifierMatch).

If the classifier is absent or returns `null`, there is no best guess. The input goes straight to
Tier 3 (Gemma-4 E4B), without the recovery step.

**Deterministic calculator commands:** In addition to symbolic/infix arithmetic, the regex path
accepts complete `multiply A by B`, `divide A by B`, `add A and/to B`, and `subtract A from B`
commands when both operands are numeric or simple written-out integers. Subtraction preserves
English operand order (`subtract A from B` evaluates as `B - A`). This normalization is limited
to those complete command forms; unrelated text remains on the normal routing path.

**Actions-tab deterministic slot-fill loop:**

For quick actions, pending slot state lives inside `ActionsViewModel`, not a shared
`SlotFillerManager` singleton. `executeAction()` reacts to `QuickIntentRouter.RouteResult`
like this:

1. `RegexMatch` / `ClassifierMatch` with complete params → execute immediately.
2. `NeedsSlot` → call `primePendingSlot(...)` and show the missing-slot prompt.
3. `FallThrough` → hand off to chat.

When a slot reply arrives, `onSlotReply()` merges the reply into the accumulated params,
calls `quickIntentRouter.nextMissingSlot(intentName, mergedParams)`, and then either:

- prompts for the next missing required slot if one remains
- clears pending state and executes only when all required slots are present
- cancels on a blank reply via `cancelSlotFill()`

Current deterministic slot-fill coverage in this sprint is:

| Intent | Required slots |
|--------|----------------|
| `set_alarm` | `time` |
| `set_timer` | `duration_seconds` |
| `open_app` | `app_name` |
| `navigate_to` | `destination` |
| `find_nearby` | `query` |
| `send_sms` | `contact`, `message` |
| `send_email` | `contact`, `subject`, `body` |
| `add_to_list` | `item`, `list_name` |
| `make_call` | `contact` |
| `save_memory` | `content` |
| `forget_memory` | `query` (chat only; finds matching memories, chat summaries and messages, and a saved date with that label, and asks; deletes nothing) |
| `confirm_forget_memory` | `memory_ids` (set by the forget question, chat only; deletes what the question showed after a yes, in one transaction. That includes a user profile sentence that says only the forgotten fact; the question quotes it) |
| `create_list` | `list_name` |

`add_to_list` has no implicit default shopping-list fallback in this slot contract.
List-name slot replies preserve the raw standalone title, including leading `In`, `To`,
or `On`, so exact existing-name resolution runs before fallback normalization. On an exact
miss, native fallback removes a leading preposition only when followed by `my` or `the`,
then removes that word for alias lookup or create-on-miss naming (for example,
`on my shopping list`). `display list called <title>` is matched before generic list reads
so titles ending in `List` retain their full name.

This sprint explicitly excludes weather/forecast, `create_calendar_event`,
`remove_from_list`, and zero-slot toggles/media controls from multi-turn slot
continuation. Weather/forecast stays single-turn because the existing weather path already
has safe defaults, including current-location behavior and optional forecast fields.

| Pattern | Action | OS API |
|---------|--------|--------|
| "turn on/off torch/flashlight" | Torch toggle | `CameraManager.setTorchMode()` |
| "set a timer for X minutes" | Timer | App-owned clock scheduler + notification pipeline |
| "cancel timer" / "cancel all timers" | Cancel a uniquely targeted timer; clarify ambiguous multi-timer requests; bulk-cancel only on explicit intent | App-owned clock scheduler |
| "set an alarm for X:XX" | Alarm | App-owned clock scheduler + notification pipeline |
| "turn on/off do not disturb/dnd" | DND | `NotificationManager.setInterruptionFilter()` |
| "turn on/off bluetooth" | Bluetooth | `BluetoothAdapter.enable()/disable()` |
| "turn on/off wifi" | Wi-Fi | `WifiManager.setWifiEnabled()` |
| "what time is it / what's the date" | Time/Date | `LocalDateTime.now()` |
| "battery level / how much battery" | Battery | `BatteryManager.getIntProperty()` |
| "how many days until X / how long since Y" | Date diff | `LocalDate` calculation |
| "how's the weather / what's it like outside / weather forecast" | Weather (colloquial) | `GetWeatherUnifiedSkill` via `getWeather()` — colloquial routing added by #608 |
| "what's the weather in [city/landmark]" | Weather (indirect location) | `GetWeatherUnifiedSkill` + Nominatim geocoding for indirect-location resolution (#608, #663, PR #667) |

If no regex or classifier match → query goes to Intent Recovery when the best guess is at or above 0.55, and otherwise to Tier 3 (Gemma-4).

**Design constraints:**
- Regex pass has no ML model — available at ~0ms from app start
- Deterministic: same input always produces same result
- MiniLM loads lazily in background; `classify()` waits up to 500ms on first call if init is in progress
- Testable: pure function, no Android dependencies in unit tests (via interface)

#### Colloquial + Indirect Weather Routing (#608, #663, PR #667)

The `QuickIntentRouter` includes dedicated QIR patterns for colloquial weather phrases so these queries route directly to the weather skill rather than falling through to Gemma-4. The indirect-location resolution path uses Nominatim geocoding to convert city names and landmarks to GPS coordinates when the user specifies a location by name.

**Colloquial patterns matched (examples):**
- "how's the weather" / "what's the weather like" / "what's it like outside"
- "weather forecast" / "will it rain today" / "is it going to be hot"
- "should I bring an umbrella" / "is it sunny out"

**Indirect-location resolution path:**
- When the user specifies a named location ("weather in Queenstown", "forecast for the CBD"), the router resolves the name via Nominatim forward geocoding (the `/search` endpoint, name → lat/long) into coordinates, then passes them to `GetWeatherUnifiedSkill` — the same unified skill used for GPS-based requests. Note: reverse geocoding (lat/long → display name) is a separate call used only to label GPS-based results.
- Direct GPS weather and profile-location fallback remain available as before.

#### NLU/Routing Hardening (#871, #874)

A set of quality improvements to `QuickIntentRouter` and the `important_dates` skill routing pipeline:

| Fix | Description |
|-----|-------------|
| **Important dates label fix** (#871) | Corrects a display-label regression in the `important_dates` skill result card so saved dates render with correct labels |
| **"important day" synonym** (#871) | Added "important day" as a routing synonym for `important_dates` in `QuickIntentRouter`, so queries like "what important days do I have?" route correctly without LLM fallthrough |
| **STT "is"→"as" correction** (#874) | Normalises a common STT transcription error where "as" is heard as "is" in date-related queries (e.g. "remind me what's coming as October" → correct parse) |
| **Fuzzy month spelling corrector** (#874) | Applies a Levenshtein-based correction pass for common STT month misspellings before date parsing (e.g. "Janury" → "January", "Feburary" → "February") |
| **Alias normalisation in QuickIntentRouter** (#874) | Intent alias normalisation pass ensures synonyms and partial phrases reliably map to canonical intent names before regex matching, reducing false-negatives on intent detection |

### 4.2 Tier 3: E4B Native Tool Calling

Gemma-4 uses LiteRT-LM's native `@Tool`/`@ToolParam` SDK annotations for tool calling.
The SDK auto-discovers annotated methods on `KernelAIToolSet`, generates tool declarations
for the model, applies **constrained decoding** to guarantee well-formed JSON calls, invokes
the matching method, and feeds the return value back as a tool response.

This mirrors Google AI Edge Gallery's `AgentTools` pattern and replaces the earlier custom
`<|tool_call>` control token format (removed in #372).

**SDK wiring (in `LiteRtInferenceEngine`):**
```kotlin
// Enable constrained decoding before creating conversation
ExperimentalFlags.enableConversationConstrainedDecoding = true
engine.createConversation(ConversationConfig(
    tools = listOf(toolProvider),  // ToolProvider wraps KernelAIToolSet
    systemInstruction = systemPrompt,
    ...
))
ExperimentalFlags.enableConversationConstrainedDecoding = false
```

> **Direct-first tool calling (#341, #372, #946):** The system prompt injects only skill names +
> one-line descriptions (~100 tokens). The model now prefers direct native tool calls when the
> target is obvious (`queryWikipedia`, `getSystemInfo`, `getWeather`, `saveMemory`,
> `searchMemory`). `loadSkill()` remains available for complex or gateway-driven tasks where extra
> instruction payload is still useful. This keeps the baseline prompt compact without forcing
> every tool turn through the older `loadSkill → gateway` recipe.

**KernelAIToolSet gateway tools:**

| Category | Tool method | Dispatcher | Use for |
|---------|------------|-----------|---------|
| Meta | `loadSkill(skillName)` | `LoadSkillSkill` | Load full or compact instructions within remaining context; fail if neither fits |
| Native | `runIntent(intentName, parameters)` | `NativeIntentHandler.kt` | Android OS intents and deterministic local actions (alarm, timer, DND, media, navigation, date diff, lists, etc.) |
| Direct native | `queryWikipedia(query)` | `QueryWikipediaSkill` → `JsSkillRunner.kt` | Public Wikipedia lookup surface; internally bridges to the JS runtime |
| Direct native | `getSystemInfo()` | `GetSystemInfoSkill` | Current device/runtime/date-time snapshot |
| Direct native | `getWeather(location, forecastDays)` | `GetWeatherUnifiedSkill.kt` | Unified weather entry point (GPS + explicit city + indirect-location resolution) |
| Direct native | `saveMemory(content)` | `SaveMemorySkill` | Store facts to long-term memory |
| Direct native | `searchMemory(query)` | `SearchMemorySkill` | Semantic search across memories |
| Gateway | `runJs(parameters)` | `JsSkillRunner.kt` | Internal JS skills in `assets/skills/`; parameters is a JSON string with `skill_name` and `data` |

Each `@Tool` method delegates to the matching `Skill.execute()` via `SkillRegistry`, bridging
the SDK's synchronous callback with `runBlocking` (acceptable since the SDK already blocks its
inference loop waiting for the tool result).

**Skill interface:**
```kotlin
interface Skill {
    val name: String
    val description: String
    val schema: SkillSchema           // parameter definitions + required list
    val examples: List<String>        // native tool call examples for system prompt
    val fullInstructions: String      // complete instructions, returned when the budget permits
    val compactInstructions: String?  // optional shorter form for constrained contexts
    suspend fun execute(call: SkillCall): SkillResult
}
```

`ChatViewModel` passes the estimated remaining instruction-token budget through `SkillCall`.
`LoadSkillSkill` returns full instructions when they fit, otherwise a compact form, or a short
`Failure` before an oversized tool-result continuation is prefetched.
If even the bounded failure envelope cannot fit, the active stream is cancelled; `ChatViewModel`
resets the partial LiteRT conversation and replays persisted history before the next generation
while retaining the honest failure response.

**Response handling:** The SDK handles tool calls transparently during `generate()`.
`KernelAIToolSet` tracks turn state (`wasToolCalled()`, `lastToolName()`, `lastToolResult()`,
`lastToolWasDirectReply()`) so `ChatViewModel` can attach tool call metadata to the UI. For tools
that return `SkillResult.DirectReply`, `ChatViewModel` now prefers the tool result text itself over
the model's post-tool synthesis. This guards against visible meta-leaks such as "I used
query_wikipedia..." or "The result says..." appearing in chat after a successful tool turn. A
`ToolCallExtractor` text-parsing fallback still exists for edge cases where the model emits raw
JSON outside the SDK path.

#### 4.2.1 Thinking Mode on Tool Turns

Thinking mode for Gemma-4 is enabled only when **both** of these are true:

1. `ConversationConfig.channels` registers `Channel("thought", "<|think|>", "<|/think|>")`
2. `sendMessageAsync(..., extraContext = mapOf("enable_thinking" to true))` is used for the turn

Either requirement on its own produces zero thinking tokens.

**Streaming quirk:** Even with channel registration, LiteRT-LM can still mirror wrapped thought
content through `message.toString()` in the SDK's internal form:

```text
<|channel>thought
...
<channel|>
```

`LiteRtInferenceEngine` strips this wrapper with `CHANNEL_WRAPPER_RE` and uses
`ThinkingStreamStateMachine` to split hidden thought deltas from visible response deltas.

**Current hardening for tool turns (PR #946):**
- explicit tool-like turns get the `[Tool Use]` block
- follow-up tool turns suppress repeated greetings
- `query_wikipedia`, `get_system_info`, weather, and memory-search style direct replies are shown
  from the tool result itself when they return `SkillResult.DirectReply`
- question-shaped turns ("Is X Jewish?", "When was X founded?") make `query_wikipedia` return
  bounded evidence (summary plus up to 3 question-matching article passages, each ≤700 chars, from
  the MediaWiki plain-text extract) as `SkillResult.Success`, so the model answers the question in
  the same native-tool continuation or says Wikipedia does not establish it (#1689). The question
  is the turn's user message supplied by `KernelAIToolSet`, not a model argument. Question-shaped
  explicit "look up … on Wikipedia" requests skip the summary fast path for the same reason.
- leaked raw tool syntax / instruction dumps are filtered by `looksLikeRawToolCall(...)`

**Known open gaps / follow-up issues:**
- #956 — relative weekday phrasing with "tomorrow" can still misroute in QIR
- #957 — `What do you remember about me` can still misroute to `save_memory`
- #958 — anaphoric `remember that` follow-ups still need better prior-turn fact resolution


**E2B thinking support:** Both E-4B and E-2B support thinking mode (confirmed from HuggingFace model cards). The Settings UI currently exposes the thinking toggle for E4B only; E2B toggle support is tracked as a follow-up.

**Background calls must suppress thinking:** Utility `generateOnce()` calls — smart chat title generation, episodic memory distillation, and user profile extraction — must explicitly pass `thinkingEnabled = false`. Omitting this flag silently wastes GPU time on chain-of-thought for non-user-facing tasks.
**Registered `run_intent` intents:**

> This is the broader native-tool inventory. The current deterministic quick-action
> slot-fill sprint only locks `set_alarm`, `set_timer`, `open_app`, `navigate_to`,
> `find_nearby`, `send_sms`, `send_email`, `add_to_list`, `make_call`, `save_memory`,
> and `create_list`.

| `intent_name` | Action | OS API | Status |
|---------------|--------|--------|--------|
| `toggle_flashlight_on` | Torch on | `CameraManager.setTorchMode(true)` | ✅ |
| `toggle_flashlight_off` | Torch off | `CameraManager.setTorchMode(false)` | ✅ |
| `send_email` | Email composer | `ACTION_SENDTO` + `mailto:` | ✅ |
| `send_sms` | SMS composer | `ACTION_SENDTO` + `smsto:` | ✅ |
| `make_call` | Dialer / call handoff | `ACTION_DIAL` | ✅ |
| `set_alarm` | Set alarm | `ClockRepository.scheduleAlarm()` | ✅ |
| `set_timer` | Countdown timer | `ClockRepository.scheduleTimer()` | ✅ |
| `create_calendar_event` | Add calendar event | `ACTION_INSERT` + `CONTENT_URI` | ✅ |
| `toggle_dnd_on/off` | Do Not Disturb | `NotificationManager.setInterruptionFilter()` | ✅ (on API 35+, off only reverses Jandal's own rule; the reply reports the state the system holds) |
| `toggle_wifi` / `toggle_bluetooth` | Connectivity toggles | Settings / adapter bridge | ✅ |
| `toggle_airplane_mode` / `toggle_hotspot` | Settings handoff | Settings intent / guarded flow | ✅ |
| `set_volume` | Media volume | `AudioManager` | ✅ |
| `play_media` family | Media playback / app-specific launches | Media session + explicit app intents | ✅ |
| `navigate_to` / `find_nearby` / `open_app` | Navigation / nearby / launcher intents | Explicit Android intents | ✅ |
| `get_battery` / `get_time` / `get_date` | Deterministic device info | Android APIs / `LocalDateTime` | ✅ |
| `get_date_diff` | Deterministic date arithmetic | `LocalDate` calculation | ✅ |
| `convert_units` | Deterministic unit conversion (length, mass, volume, temperature, speed) | `UnitConversionEvaluator` via `NativeIntentHandler` | ✅ |
| `convert_cooking_measure` | Deterministic ingredient-aware cooking conversion (volume ↔ mass) | `CookingConversionService` via `NativeIntentHandler` | ✅ |
| `convert_currency` | Deterministic currency conversion using latest ECB-backed rates | `CurrencyConversionService` via `NativeIntentHandler` | ✅ |
| `add_to_list` / `bulk_add_to_list` / `create_list` / `get_list_items` / `remove_from_list` | Room-backed list management | `NativeIntentHandler` + Room DAOs | ✅ |
| `important_dates` | Taught dates + calendar birthday integration via Calendar Provider | `NativeIntentHandler` + `ContentResolver` query on `CalendarContract.Events` | ✅ — PR #797 |
| `create_note` | Create a note / voice memo backed by Room DB | Tier 2 QIR instant routing ("add a note", "voice memo", "note to self", "make a note", etc.) + Tier 3 fallback via `NativeIntentHandler`. Notes accessible in nav drawer Notes browser; an untitled note starts the preferred local conversation model on demand under the shared initialization lock, then waits up to 30 seconds for readiness before generating a title. If inference remains unavailable, the saved note content is retained. | ✅ — PR #989 |
| `world_clock` | Timezone lookup and world clock display | `ZoneId` / `ZonedDateTime` with timezone database | ✅ — PR #743 |

Native list actions resolve an existing exact title before case-insensitive, bounded optional
`list`-suffix, and shopping/grocery or todo/to-do aliases, including `todo list`. Ambiguous derived matches ask
which list was intended; canonical names are used only for the established create-on-miss behavior.
Matching never renames or rebinds a collection.

Store questions of the form "what do I need [to get/buy] from/at [my/our/the/a] <place> [today/tonight/tomorrow/this week/this weekend/later/on the way home]" use
`get_list_items` in both chat and Actions. `StoreListCatalog` is the single data table for
generic shops, grocery chains, hardware stores, and pharmacies. Exact store-named lists win,
then category list candidates are checked in order. A missing category list gets a friendly
create-list prompt; another place reads its exact named list when present and otherwise
continues to the model. Unrelated bring/know questions are not store-list requests. `Pak 'n Save` and `Pak n' Save` are accepted STT spellings of Pak'nSave.



> **`convert_units` deterministic routing and reply contract:** `QuickIntentRouter` matches direct phrasing (`convert 5 miles to km`, `60 mph in m/s`), reversed phrasing (`how many cups in 2 L`), mixed-target phrasing (`convert 189 cm to feet and inches`), and spoken-STT variants (`convert 100 km an hour to metres a second`). The router normalises aliases before execution, including uppercase short forms like `L`/`mL`, natural spoken speed phrases (`km an hour`, `metres a second`), and mixed feet/inches input (`6 feet 2 inches` → total inches). `UnitConversionEvaluator` enforces same-category conversion only, rejects unsupported units and invalid physical values (for example below absolute zero), and marks non-terminating or mixed-unit results as approximate. Display text keeps full precision; spoken/TTS output uses `spokenSummary` rounded to 2 decimal places for verbose scalar results and 1 decimal place for the inches component of mixed feet/inches replies so speech stays concise without hiding exact on-screen values.

#### `convert_units` supported capabilities

**Supported conversion families and units**

| Family | Supported units |
|--------|------------------|
| Mass | `mg`, `g`, `kg`, `oz`, `lb` |
| Distance | `mm`, `cm`, `m`, `km`, `in`, `ft`, `yd`, `mi` |
| Volume | `mL`, `L`, `tsp`, `tbsp`, `fl oz`, `cup`, `pt`, `qt`, `gal` |
| Speed | `m/s`, `km/h`, `mph` |
| Temperature | `celsius`, `fahrenheit`, `kelvin` |

**Accepted phrasing patterns**

- Direct phrasing: `convert 5 miles to km`, `60 mph in m/s`, `100m to yards`
- Reversed phrasing: `how many cups are in 2 liters`, `how many cups in 2 L`, `how many yards in 350 m`
- Mixed target output: `convert 189 cm to feet and inches`
- Mixed source input: `convert 6 feet 2 inches to cm`
- Spoken/STT-friendly variants: `convert 100 km an hour to metres a second`

**Alias and normalization behavior**

- Metric spelling variants: `meter`/`metre`, `liter`/`litre`, `kilometer`/`kilometre`
- Short forms: `L`, `mL`, `km`, `cm`, `mm`, `kg`, `oz`, `lb`, `yd`, `mi`, `ft`, `in`
- Speed synonyms: `km/h`, `kmh`, `kph`, `m/s`, `mps`, `mph`
- Spoken speed phrases normalized before evaluation:
  - `km a hour`, `km an hour` → `kilometers per hour`
  - `meter(s) a second`, `meter(s) an second` → `meters per second`
  - `metre(s) a second`, `metre(s) an second` → `metres per second`
- Mixed feet/inches input is normalized to total inches before deterministic evaluation
- Mixed `feet and inches` output is produced by converting to inches first, then formatting a feet + inches breakdown for reply text

**Behavior and guardrails**

- Only same-category conversions are allowed; cross-category conversions fail clearly
- Unsupported units fail clearly instead of guessing
- Invalid physical values fail clearly, including temperatures below absolute zero
- Negative non-temperature values are rejected
- Display replies keep full precision
- Spoken/TTS replies are rounded for readability:
  - scalar results: 2 decimal places when a shorter spoken form differs from the displayed exact value
  - mixed feet/inches replies: inches rounded to 1 decimal place in speech
- Approximate wording is used for non-terminating decimal results and mixed-unit breakdown replies

**Explicit non-goals in this implementation**

- No ingredient-aware cooking density conversions in `convert_units` — those live on the separate `convert_cooking_measure` path
- No cross-category interpretation such as inferring mass from volume without material context
- No historical FX charting, offline exchange-rate cache, or real-time market feed


> **`convert_cooking_measure` deterministic routing and reply contract:** `QuickIntentRouter` matches ingredient-qualified cooking phrases such as `how much does 3 tbsp of butter weigh`, `convert 2 cups flour to grams`, `how many grams is 250 ml milk`, `convert 400 g plain flour to cups`, and `convert 3 tbsp of butter to ml`, then routes them to the dedicated native `convert_cooking_measure` path. Plain unit math with no ingredient still stays on `convert_units`. The native path uses a small built-in ingredient-density table, keeps kitchen-unit assumptions explicit, and leads replies with the converted result instead of pretending there is a universal exact answer.

#### `convert_cooking_measure` supported capabilities

**Accepted phrasing patterns**

- Weight-style phrasing: `how much does 3 tbsp of butter weigh`
- Direct phrasing: `convert 2 cups flour to grams`, `convert 1 Australian tablespoon honey to grams`, `convert 400 g plain flour to cups`
- Reversed phrasing: `how many grams is 250 ml milk`, `how many cups are in 400 g plain flour`
- Same-category kitchen-unit phrasing also stays on this path so `tbsp` / `cup` assumptions remain consistent: `convert 3 tbsp of butter to ml`

**Supported units in this implementation**

- Volume: `mL`, `L`, `tsp`, `tbsp`, `AU tbsp`, `cup`
- Mass: `g`, `kg`

**Kitchen-unit assumptions**

- `1 tsp = 5 mL`
- `1 tbsp = 15 mL`
- `1 Australian tablespoon = 20 mL`
- `1 cup = 250 mL`

**Ingredient set in this implementation**

- Butter
- Plain / all-purpose flour
- White sugar and brown sugar
- Rice and rolled oats
- Milk and water
- Olive oil and honey
- Tomato paste and crushed tomatoes
- Grated cheddar / mozzarella
- Lentils

**Behavior and guardrails**

- This path is intentionally separate from `convert_units`; it exists for ingredient-qualified cooking questions and kitchen-unit assumptions
- Cross-category volume↔mass replies use the built-in ingredient density table
- Same-category ingredient-qualified kitchen-unit replies still use this path so `tsp` / `tbsp` / `cup` values stay consistent with the cooking assumptions
- Replies are always approximate and lead with the converted result rather than the assumption text
- Unknown ingredients fail clearly instead of guessing when density data is actually required
- Unsupported units fail clearly instead of guessing
- Exact amounts can vary by brand, packing, moisture, and grate size, so cross-category replies state the built-in assumption rather than implying laboratory precision

> **`convert_currency` deterministic routing and reply contract:** `QuickIntentRouter` matches direct phrasing (`convert 100 Australian dollars to New Zealand dollars`, `100 aud in nzd`, `how much is 100 usd in eur`) and reversed phrasing (`how many euros are in 100 usd`) and routes them to the dedicated native `convert_currency` path rather than `convert_units`. The native path resolves ISO codes plus supported currency names, fetches the latest ECB-backed rate from Frankfurter `/v1/latest`, and always returns a direct reply that includes the effective rate date, the quoted pair rate, and an explicit note that exchange rates are not real-time.

#### `convert_currency` supported capabilities

**Accepted phrasing patterns**

- Direct phrasing: `convert 100 Australian dollars to New Zealand dollars`, `100 aud in nzd`, `how much is 100 usd in eur`
- Reversed phrasing: `how many euros are in 100 usd`
- Connectors: `to`, `in`, `into`, `for`

**Data source and freshness model**

- Source: Frankfurter `/v1` latest-rates API backed by ECB reference rates
- Freshness: the reply includes the returned trading date and treats the result as approximate, not real-time
- Staleness guard: if the latest available date is older than 5 days, the conversion fails instead of returning a misleading amount
- Offline / unavailable state: conversions fail closed with an explicit error instead of guessing or hallucinating an exchange rate

**Supported currency set in this implementation**

- Limited to the ECB/Frankfurter `/v1/currencies` catalog returned by the upstream service
- Common ISO-code inputs such as `AUD`, `NZD`, `USD`, `EUR`, `GBP`, `JPY`, `CAD`, `CHF`, `CNY`, `INR`, `SGD`, `MXN`, `ZAR` are supported when present in that catalog
- Common full-name phrasing such as `Australian dollars`, `New Zealand dollars`, `United States dollars`, and `euros` is normalized before lookup

**Behavior and guardrails**

- Currency conversion is intentionally separate from `convert_units`; physical units and exchange rates do not share a parser or evaluator
- Replies always use approximate wording and include provenance/date so the user can judge market drift
- Unknown, unsupported, or ambiguous currencies fail clearly instead of being guessed
- Same-currency requests short-circuit after successful currency resolution (`100 USD` → `100 USD`)
- No historical-range, cached offline, or truly real-time market data claims are made

> **Alarm/timer ownership:** Core alarm and timer behavior now stays inside the app-owned
> clock backend. If exact alarms are unavailable, the action fails truthfully instead of
> bouncing the user into a system clock app that Jandal cannot track.

> **`resolveDate` / `resolveTime` natural language parsing:** `NativeIntentHandler` normalises
> free-text date/time before passing to `SimpleDateFormat`. `resolveDate` handles formats like
> `"tomorrow"`, `"next Friday"`, `"June 15"`, `"15th June"`, `"15/06/2025"`, `"2025-06-15"`.
> `resolveTime` applies a three-step pre-processor: (1) strip extra trailing digits, (2) pad
> single-digit minutes (`9:0` → `9:00`), (3) expand bare hour+meridiem (`10pm` → `10:00pm`).
> Order is critical — padding must precede format-string matching (#319, #320, #321).
>
> **Alarm `hours` parameter is 24h format (0–23):** The model must convert PM times — 10pm=22,
> 9pm=21, 8pm=20, 1pm=13, 12pm=12, 12am=0. The skill description and alarm rule both explicitly
> state this conversion. Examples added for `"Set alarm 10pm"` (hours:22) and
> `"Remind me at 09:05"` (hours:9,minutes:5) so the model doesn't rely on implicit conversion
> (#335, #336).

**Registered JS skills (`run_js`):**

| `skill_name` | Location | Status |
|-------------|----------|--------|
| `get-weather-city` | `assets/skills/get-weather-city/index.html` | ✅ (legacy city-weather path; unified `getWeather()` is preferred) |
| `query-wikipedia` | `assets/skills/query-wikipedia/index.html` | ✅ |

> **Colloquial + indirect weather routing (`#608`, `#663`, PR #667):** The QuickIntentRouter
> includes dedicated patterns for colloquial weather phrases (e.g. "how's the weather",
> "what's it like outside", "weather forecast") so these queries are routed directly to the
> weather skill instead of falling through to the LLM. Indirect-location resolution uses
> Nominatim geocoding to resolve city names and landmarks to coordinates when the user
> specifies a location by name rather than GPS.
>
> **Multi-day weather forecast card (PR #710, `#697`):** The weather skill returns a
> day-by-day forecast with WMO weather emoji (☀️🌤️⛅☁️🌧️❄️⛈️), min/max temps, and
> precipitation summaries. This renders as a rich card inline in the chat stream.
> Forecast is triggered by `forecast_days > 0` or `query_type = "forecast"` in the
> `get-weather-city` JS skill (legacy path) and via the unified `getWeather()` skill entry.
>
> **`get-weather-city` forecast support (PR #269):** Pass `forecast_days` (integer 1–7) for a
> day-by-day forecast instead of current conditions. When `forecast_days > 0` or
> `query_type = "forecast"`, the skill calls the Open-Meteo `daily` API
> (`temperature_2m_max`, `temperature_2m_min`, `precipitation_sum`, `weather_code`,
> `timezone=auto`) and returns a breakdown with WMO weather emoji (☀️🌤️⛅☁️🌧️❄️⛈️) and
> min/max temps. Default `forecast_days = 3` when a forecast is requested. A defensive
> array-length guard prevents crashes on partial API responses.
>
> **MET Norway fallback (`#1922`):** The native weather skill (`GetWeatherSkill`) answers from MET Norway
> Locationforecast 2.0 only when the Open-Meteo request fails (timeout, transport error, or any HTTP error).
> The raw MET body is cached per coordinate with its Expires and Last-Modified. Inside Expires there is no
> network call; after it, a conditional request is sent, and a 304 refreshes Expires and re-converts the
> stored body at the current clock. MET requests use the app User-Agent and 4-decimal coordinates; a 429
> sets a Retry-After back-off. Attribution is shown only when MET answers. Named places use the device time
> zone, not Open-Meteo's `timezone=auto`. After 15:00 local, today's high, low, and rain are omitted because
> they would cover only the hours left. The `get-weather-city` JS skill has no fallback.

JS skills expose a single async entry point:
```javascript
async function ai_edge_gallery_get_result(args) { /* ... */ return resultString; }
```
`JsSkillRunner` injects args as a JSON string, evaluates the function in a hidden WebView,
and awaits the result with a 15s timeout.

**Backing `Skill` implementations:**

| Skill name | Description | Status |
|------------|-------------|--------|
| `get_system_info` | Device/model/backend/battery stats; returns `DirectReply` so grounded output wins over post-tool narration | ✅ |
| `query_wikipedia` | Public Wikipedia lookup skill; exposed as direct `queryWikipedia(query)` wrapper and internally bridged to JS; returns `DirectReply` summaries, or `Success` question evidence for question-shaped turns (#1689) | ✅ |
| `save_memory` | Persist a note/fact to `core_memories_vec` | ✅ (explicit trigger only — see memory rule below) |
| `search_memory` | Semantic search across core memories, episodic memories, and `message_embeddings` | ✅ |
| `get_weather_gps` / `get_weather` | Weather retrieval with GPS, explicit locations, and indirect-location resolution | ✅ |
| `important_dates` | Taught dates + calendar birthday integration via Calendar Provider | ✅ — PR #797 |
| `world_clock` | Timezone lookup and world clock display | ✅ — PR #743 |
| `meal_planner` | Multi-stage meal planning with deterministic slot collection, bounded JSON generation, and Room-backed persistence/projections | ✅ — PR #864, expanded PR #925 |

> **`important_dates` skill (#631, PR #797):** Manages user-taught important dates (birthdays, anniversaries, custom events) and integrates with the Android Calendar Provider to surface calendar birthdays. Operations: `save` (store a date with label and type), `list` (show all saved dates), `remove` (delete by label), `lookup` (check what's coming up or what happened on a date). Calendar birthday integration queries `CalendarContract.Events` via `ContentResolver`. The `QuickIntentRouter` routes "important dates", "important day", "upcoming dates", and related phrases (including #871 synonym additions) to this skill path.

> **`world_clock` skill (#677, PR #743):** Timezone lookup and world clock display. The user can ask "what time is it in Tokyo" or "world clock for New York" and get the current local time in the target timezone. Uses Android's `ZoneId` / `ZonedDateTime` with the bundled timezone database. Supports common city and country names mapped to IANA timezone IDs.

#### Complete Phase 3C Skills Inventory (#347)

The following skills are all shipped and registered in `SkillRegistry` / `NativeIntentHandler`:

| Skill | Entry point | Notes |
|-------|-------------|-------|
| `set_alarm` | `run_intent` → `ClockRepository` | App-owned alarm backend (ADR-0019): direction #527, PR #719; earlier `AlarmClock`-intent path PR #257/#262; time fix PR #339 |
| `set_timer` | `run_intent` → `ClockRepository` | App-owned timer scheduler (ADR-0019): direction #527, PR #719; earlier `AlarmClock`-intent path PR #257/#262 |
| `toggle_flashlight` | `run_intent` → `CameraManager` | On/off; PR #247 |
| `send_email` | `run_intent` → `ACTION_SENDTO` (`mailto:`) | User-mediated email composer; no silent send; PR #247 |
| `send_sms` | `run_intent` → `ACTION_SENDTO` (`smsto:`) | User-mediated SMS composer; `SEND_SMS` not declared (Play-restricted, #1822); PR #247 |
| `get_weather` | `getWeather()` (unified) | GPS + city + profile location fallback + colloquial QIR routing + indirect-location Nominatim; PR #274, #412, #667 |
| `query_wikipedia` | `queryWikipedia()` → `QueryWikipediaSkill` → `run_js` → WebView | PR #257, hardened PR #946 |
| `save_memory` | `SaveMemorySkill` | Explicit user trigger; PR #257/#270 |
| `search_memory` | `SearchMemorySkill` | Cross-conversation semantic search; PR #270, quality PR #326 |
| `get_system_info` | `getSystemInfo()` → native Kotlin | datetime fix PR #339, hardened PR #946 |
| `create_calendar_event` | `run_intent` → `ACTION_INSERT` | PR #309, date parsing PR #325 |
| `set_dnd` | `run_intent` → `NotificationManager` | PR #390 |
| `rich tool result UI` | `ToolResultCard` Compose | Weather cards, confirmation chips, list cards; #222, PR #661 |
| `get_date_diff` | `run_intent` | Native date arithmetic; #619 |
| `list preview + fallback link` | `NativeIntentHandler` | List item preview with fallback link for long lists; #664/#665, PR #668 |
| `important_dates` | `run_intent` → `ContentResolver` | Taught dates + Calendar Provider birthdays; #631, PR #797 |
| `world_clock` | `run_intent` → `ZonedDateTime` | Timezone lookup; #677, PR #743 |
| `multi-day weather forecast` | `getWeather(forecastDays)` | Day-by-day with WMO emoji, min/max temps; #697, PR #710 |
| `meal_planner` | `MealPlannerSkill` → `MealPlannerCoordinator` | Deterministic slot collection, app-owned session/day/recipe tables, shopping/recipe projections, pinned chat status surface; #859, #879, #880, #883, #910, #913, PR #864 / #925 |

> **save_memory trigger:** Works reliably when the user explicitly says "remember", "save",
> "don't forget", "can you remember", or "make a note of". Does not activate proactively from
> implicit personal facts shared in conversation — small model limitation. The trigger is
> enforced via the per-turn tool-instruction context assembled in `ChatViewModel`, not via the
> skill description alone.

> **search_memory:** Exposed to the model via `KernelAIToolSet.searchMemory()` and backed by
> `SearchMemorySkill`. It merges explicit memories (`MemoryRepository.searchMemories()`) with
> raw message-history retrieval (`RagRepository.searchMessages()`).
> Arctic retrieval uses cosine distance with separately calibrated limits:
> message `0.650`, user core `0.789`, episodic `0.666`, identity and Kiwi by
> vibe. See [`1559-arctic-phase-b-calibration.md`](research/1559-arctic-phase-b-calibration.md)
> for exact vibe cutoffs and the separate calibration/held-out evidence.
> Results are returned as a numbered direct reply with dates and conversation
> prefixes, bypassing LLM rephrasing to preserve detail.

**Per-turn `[Tool Use]` rules (injected only for tool-like turns by `ChatViewModel`):**
- Injection gate: `QuickIntentRouter` fall-through with non-null `bestGuess`, or `looksLikeToolQuery(...)`
- Memory rule: user says "remember", "save", "don't forget", "can you remember", or "make a note of" → MUST call `save_memory`
- Alarm rule: user asks to set an alarm → MUST call `run_intent{intent_name: set_alarm}`
- Weather rule: `GetWeatherSkill` description includes "ALWAYS call this tool, never use memory" to prevent Gemma-4 from serving stale weather from episodic memory instead of fetching fresh data (#322)
- Wikipedia rule: `query_wikipedia` is the public skill surface for encyclopedia lookups; the model should prefer direct `queryWikipedia(query=...)`, which internally bridges to the JS runtime
- System info rule: prompts like "system info" / "device info" should be treated as tool-like so they receive `[Tool Use]` context instead of the softer non-tool reasoning bias

> **Adding new skills:** Registering a skill automatically makes it available in the dynamically
> generated tool list. If the skill serves requests that do not already look obviously tool-like,
> update `looksLikeToolQuery(...)` and/or `QuickIntentRouter` best-guess coverage so the per-turn
> `[Tool Use]` block is injected for those requests.

### 4.3 Deterministic Meal Planner

The meal planner is an **app-owned state machine**, not an open-ended agent loop. `QuickIntentRouter` routes direct meal-planning requests to `start_meal_planner`, the Actions surface hands that off into Chat, and `MealPlannerSkill` / `MealPlannerCoordinator` own the rest of the flow.

This keeps orchestration deterministic while still using Gemma-4 for the bounded generation steps:
- **Deterministic collection:** required slots are gathered by `MealPlannerSlotExtractor` and persisted on the active session
- **Bounded plan generation:** Gemma-4 produces a strict high-level day plan JSON payload
- **Bounded recipe generation:** Gemma-4 generates one day at a time into strict recipe JSON
- **App-side validation and persistence:** Kotlin validates quantities, normalizes grocery items, writes canonical Room rows, and rebuilds user-facing list projections

#### 4.3.1 Session and day state model

Canonical state lives in Room and survives process death.

| Scope | States | Meaning |
|---|---|---|
| Session | `COLLECTING_REQUIRED_SLOTS`, `PLAN_REVIEW`, `RECIPES_IN_PROGRESS`, `AWAITING_USER_EDIT_OR_RECOVERY`, `COMPLETED`, `CANCELLED` | Slot filling, plan approval, active generation, recovery/editing, finalized, abandoned |
| Day | `PENDING`, `DRAFTED`, `PERSISTED`, `FAILED` | Awaiting recipe work, draft saved, final recipe persisted, generation failed and needs explicit recovery |
| Pending generation kind | `PLAN`, `RECIPE`, `REPLACEMENT` | Distinguishes the current long-running planner operation for resume/status handling |

Planner writes that transition state are wrapped in `database.withTransaction`, and repository transition methods defensively refuse to mutate cancelled sessions. This keeps multi-step save/cancel flows consistent on interruption or concurrent failure.

#### 4.3.2 Persistence model and naming

The planner's canonical data does **not** live in generic list tables or RAG memory.

Primary Room tables:
- `meal_plan_sessions` — one planner session per active conversation handoff, with counts, dietary restrictions, protein preferences, cuisine preferences, optional slots, pending-generation metadata, and a stable `displayCode`
- `meal_plan_days` — one row per day in the plan, tracking title, summary, protein tags, attempts, and per-day status
- `meal_plan_recipe_versions` — immutable-ish recipe versions per day with structured ingredients and method steps
- `meal_plan_grocery_items` — canonical grocery rows plus normalization metadata
- `meal_plan_projection_writes` — planner-owned bookkeeping for rebuilding/removing derived shopping and recipe list projections safely

User-facing names are generated from the session's stable `displayCode`, yielding titles like `Meal Plan 2026-05-18 (MP-001)`. `ChatViewModel` syncs the conversation title to the canonical meal-plan name unless the user has already manually renamed that conversation.

#### 4.3.3 Inputs, constraints, and compatibility rules

Required slots today:
- people count
- day count
- dietary restrictions
- protein preferences
- cuisine preferences

Supported preference handling includes:
- explicit dietary/lifestyle values such as vegetarian, vegan, pescatarian, halal, paleo, keto, low lactose, gluten free, celiac safe, and kid friendly
- allergen-style constraints such as dairy free, egg free, peanut free, nut free, soy free, fish free, shellfish free, and sesame free
- freeform ingredient exclusions captured from phrases like `no aubergines` or `without coriander`
- cuisine / meal-style preferences such as Italian, Chinese, Mexican, Indian, Thai, Vietnamese, Japanese, Korean, Mediterranean, pub food, 15 to 30 minute quick meals, BBQ and grill, slow cooker, one pot, and explicit `no cuisine preference`

Dietary requirements, allergens, and ingredient exclusions are treated as **strict requirements** in both plan-generation and recipe-generation prompts. Protein selections are checked against the active dietary rules; incompatible protein choices are cleared and the user is prompted for a compatible replacement instead of silently generating an invalid plan. Cuisine preferences are plan-wide soft guidance that shape both plan and recipe generation.

#### 4.3.4 Generation guardrails and projections

The LLM is used only for bounded structured output. Kotlin owns enforcement:
- JSON-first parsing for plan days and recipes, with fenced-block fallback only when needed
- quantity sanity checks and cooking-measure normalization so absurd amounts are rejected instead of being projected into lists
- deterministic grocery normalization and merge-key generation before shopping projection writes, with aggregated normalized shopping-list lines
- parse-time New Zealand wording normalization for generated titles, ingredients, and method text
- recent-plan history retrieval from completed plans only, plus bounded self-repair loops to reduce exact repeats and obvious same-protein/same-shape duplication without making soft variety preferences block generation entirely

Recipe projections now write lightweight cooking checklists: each recipe list contains an `Ingredients` section followed by a `Method` section with numbered steps and defaults to `Manual` order; an explicitly selected per-list item sort remains in effect when the canonical projection is replaced. Shopping and recipe lists are derived artifacts only; the planner can rebuild or delete them from canonical planner rows.

#### 4.3.5 Chat UX and status surface

Chat is the primary meal-planner UI. `MealPlannerCoordinator.activeSessionActivity()` exposes a user-facing activity model, and `ChatViewModel` binds that into the `InputBar` as a pinned status surface.

Two activity tones exist:
- `WORKING` — e.g. `Generating meal plan`, `Generating recipe 2 of 5`, `Updating Day 3`
- `WAITING` — e.g. `Review your meal plan`, `Meal planner paused`, `Meal plan ready`

That surface also publishes planner-smart-reply commands such as:
- `generate recipes`
- `show current plan`
- `replace day N` / `replace days N and M`
- `regenerate day N` / `regenerate days N-M`
- `change preferences`
- `done meal planning`

`shouldKeepChatScreenAwake(...)` treats planner `WORKING` activity the same as active generation so the device does not sleep mid-run while the planner is doing foreground-visible work.

#### 4.3.6 Meal plans browser and favourites management

Post-cook browsing and favourite management live outside chat in a dedicated **Meal plans** screen reachable from the navigation drawer.

The screen has two tabs:
- **Recent plans** — completed meal plans with expandable day cards and recipe details
- **Favourites** — canonical favourite recipes derived from planner-owned recipe identity keys

Key behaviour:
- Recent-plan recipe search filters by recipe name and auto-expands matching plans so the matching day cards are immediately visible
- Favourite search filters canonical favourite recipes by recipe name
- Favourite / unfavourite actions update the canonical `meal_plan_favourite_recipes` store outside the chat planner flow
- Recipe actions can either recreate a standalone recipe checklist in Lists or append the recipe's ingredient lines into an existing user-managed list
- Planner-managed projection lists are excluded from the ingredient target picker so users do not accidentally append back into generated planner artifacts

This browser intentionally reuses the planner's canonical Room state instead of introducing a second source of truth or reviving chat-only favourite management.

### 4.4 Extensible Skills (WebAssembly — Phase 5)

Community-extensible skills are **deferred**: Wasm was deferred on 13 Nov 2026 (#706), and the runtime engine is not chosen (ADR-0006, ADR-0018). The design below is the intended one for a future runtime.

- **Sandboxing:** Wasm modules have no direct OS access; all capabilities via explicit Kotlin bridge functions
- **Resource limits:** 5s wall-clock timeout (coroutine), 16MB memory cap, 1MB output limit
- **Authoring:** Rust → Wasm via `wasm-pack` / `cargo-component`
- **Network:** Domain-scoped bridge functions only (e.g. `fetchHomeAssistant(path)` with URL allowlist) — never a generic `fetch()`
- **Sideloading:** Import section audit + mandatory "Accept Risk" dialog for unsigned skills

---

## 5. Security & Trust Model

| Area | Requirement |
|------|-------------|
| **Intents** | SMS and email open a user-mediated composer (`ACTION_SENDTO` with `smsto:` or `mailto:`). Jandal never sends SMS or email silently, and does not declare `SEND_SMS` (Play-restricted, #1822) |
| **Wasm sandboxing** | Non-negotiable: no direct OS capabilities in Wasm modules |
| **Network in Wasm** | Domain-scoped bridge functions with URL allowlist validation |
| **Email exfiltration guard** | No silent send: the recipient, subject and body open in the user's mail app (`ACTION_SENDTO`, `mailto:`), and the user reviews them and taps Send there. The recipient is either an address in the model's `contact` parameter or one resolved from Contacts by name, so the review step is the guard. Jandal does not use `EXTRA_EMAIL` |
| **Prompt injection** | All tool call output validated against `SkillRegistry` schema before execution; `run_intent` params validated before OS dispatch |
| **Sideloaded skills** | Wasm import section audited; user must acknowledge "Accept Risk" |
| **LeakCanary** | Integrated from day one — model weight leaks caught early |
| **Nextcloud credentials** | Credentials use the existing Android-backed encrypted credential store and are never emitted to logs or public evidence. |
| **Nextcloud transport** | HTTPS only (#1678): `http://` addresses, Login Flow endpoints and redirects are refused, and a previously saved `http://` account must be reconfigured (local lists kept). Redirects that leave the credential origin (host/port) are refused before credentials can be sent. |
| **Network transport** | The app's network security config denies cleartext for every host; model and voice-pack downloads require HTTPS for the URL and every redirect hop (#1678). |
| **Private integration identifiers** | Private server identifiers and credentials are excluded from logs and public validation evidence. |
| **Externally supplied prompts** (#1604) | `MainActivity` is exported (launcher). Its `chat_input`, `quick_action_input[_encoded]` and `slot_reply_input` extras run directly only when the platform-reported caller uid (`launchedFromUid` / `ComponentCaller.uid`) is Jandal's own, or — in debug builds only — the launch comes from adb: shell (2000) / root (0) uid, or a token that only `adb shell run-as` can write into the app's private files dir (`am start` cannot share the shell uid). Any other caller's text is pre-filled into the existing Chat composer, Quick Action sheet or pending slot field, labelled as coming from another app, and runs only when the user sends it; Discard / dismissing discards it, and recreation never resubmits it. `quick_action_is_voice` is ignored for untrusted callers. `profile_text` is a debug-build, trusted-caller-only hook. Release builds have no external auto-run path. |

---

## 6. UI/UX

- **Framework:** Jetpack Compose, Material 3 Dynamic Color
- **Theme:** Dark default (AMOLED-friendly), supports light/dark toggle
- **Navigation:** Bottom nav bar — Chats tab (conversations list) + Actions tab (quick commands)
- **Chat:** Streaming token display, thinking mode indicator, markdown rendering, multi-conversation
- **Model initialization recovery:** after the app is foregrounded and the shared init lock is
  acquired, a 150s watchdog covers GPU initialization, CPU fallback, and cleanup (not foreground
  or lock waits). It shows a retryable error; late success clears it. If it persists, restart the app,
  because retry cannot interrupt a blocked native initialization. Lifecycle cancellation remains
  distinct from failure.
- **Actions tab:** History list, FAB (⚡) for new commands, bottom sheet input, Room-persisted history
- **Voice:** Quick Actions push-to-talk with offline STT, spoken QIR responses, and streaming spoken chat replies; wake word remains future work
- **Conversation search (#151, PR #156):** A search bar on the conversations list screen filters by conversation title. The query applies a `LIKE` wildcard match against the title column; a `NULL` guard prevents crashes for conversations that have not yet been auto-titled. Wildcard characters in the search input are escaped to avoid accidental SQL injection via the LIKE pattern.

### 6.0 Conversation Management (#905, PR #924)

Full lifecycle management for conversations. `KernelDatabase` is at **v45** (migrations 41→42, 42→43, 43→44, 44→45).

#### Data layer

| Field | Type | Purpose |
|-------|------|---------|
| `archivedAt` | `Long?` | Epoch ms when archived; `null` = active |
| `pinned` | `Boolean` | Sticky ordering above unpinned rows |
| `sortOrder` | `Int` | Manual drag position within the active list |

`ConversationDao.observeActive` orders by `pinned DESC, sort_order ASC, updated_at DESC`.

`ConversationRepository` exposes archive/restore/pin/reorder/bulk methods. On bulk delete, `sqlite-vec` embedding entries are cleaned up first to avoid orphaned RAG vectors.

`ChatPreferences` (DataStore) stores `archiveRetentionDays` (default 7, −1 = Never). `ArchiveCleanupWorker` is a `@HiltWorker` `CoroutineWorker` scheduled daily (battery-not-low constraint) that deletes archived conversations past the retention cutoff, cleaning sqlite-vec entries before the bulk DELETE.

#### Turn lifecycle and interrupted-reply notice (#2389)

A user turn saves its user message and an in-flight marker (`pendingReplyUserMsgId` and `pendingReplyProcessToken` on `conversations`, DB v61) in one transaction. `ChatViewModel` generates the message id first, so it tracks the turn before the save. The repository registers the turn in `LiveTurnRegistry` inside that transaction.

- A turn ends when its reply saves, fails, or the user stops it. It clears its marker, then leaves the registry. A user Stop is not a cut-off turn: its marker clears when the turn ends, or at once if the chat closes before the turn stops.
- Closing the chat mid-reply cancels the turn and saves no reply. The marker stays, so the next restore shows the notice. Partial text already streamed is saved as the reply on teardown, so no notice shows; partial replies are out of scope for this rule.
- Process death leaves the marker with no live turn. When the chat reopens, `ConversationRepository.recoverInterruptedTurn` saves one interrupted-reply notice ("Jandal was closed before it could answer. Ask again to retry.") and clears the marker. It runs only when the marker's user message is the last message.
- The notice is excluded from the model prompt, from history replay, from episodic distillation and from the embedding index.
- Each notice logs `turn_interrupted` with `same_process`: `false` for a process death, `true` when the chat closed while its turn was running in the same process.

#### Conversation list UI

| Gesture / Element | Behaviour |
|-------------------|-----------|
| Trailing `IconButton` (pushpin) | Filled = pinned; outline = unpinned. Pinned conversations appear in a sticky section above unpinned ones. |
| Swipe left | Swipe-to-archive with green background + archive icon. Snap-back on cancel; confirmation dialog before commit. |
| Swipe right | Swipe-to-delete with confirmation dialog. |
| Long-press | Enters multi-select mode. Dedicated `TopAppBar` with Archive/Restore + Delete icon buttons. |
| ⋮ icon per row | Context menu (Archive/Restore, Rename, Delete) — consistent with Lists UX. |
| Drag handle | Drag-to-reorder via `sh.calvin.reorderable:2.4.3`; new `sortOrder` persisted on drop. |
| Overflow menu (top-right) | "Show Archived" / "Show Active" toggle. |

#### Archived chat screen behaviour

- **"Archived · Read-only" banner** shown at top when `isArchived = true`.
- **Input bar fully hidden** — no text entry, no send button.
- `.navigationBarsPadding()` applied to content column (Scaffold uses `contentWindowInsets = WindowInsets(0)` for archived chats).
- `initEngineWhenReady()` and eviction re-init skipped — no wasteful Gemma-4 E4B load for read-only history.

#### Settings

New **Chat Preferences** screen (Settings → Chat Preferences) with an archive retention picker: 1 day / 3 days / 7 days (default) / 14 days / 30 days / Never.

**Chat TTS speech normalisation (`ChatTextUtils.normalizeChatTextForSpeech`):** Before TTS
input, the text passes through a chain of `SpeechPronunciationRule` entries that rewrite
non-standard spellings into phonetic forms the TTS engine can pronounce correctly:

| Pattern | Replacement | Purpose |
|---------|-------------|---------|
| `\bKia ora\b` → `Keeorah` | Māori greeting pronunciation |
| `\bm(?:ō|o)rena\b` → `moh-reh-nah` | Māori greeting pronunciation |
| `(?<![a-zA-Z-])aye(?![a-zA-Z-])` → `A` | Standalone "aye" → letter A (#843, PR #845) |

The aye rule uses negative lookbehind/lookahead to avoid rewriting "aye" when it's part of
a hyphenated compound ("aye-aye") or a plural ("ayes"). Only standalone occurrences are
normalised to the spoken letter "A".
- **Skill results:** Inline rich cards in the conversation stream, with expandable list previews and link surfacing for fallback/plain-text results
- **Persona:** Friendly, concise, dry-humoured Kiwi — see §7 for full identity details

**Tool call debugging chip (`ToolCallChip`):** Tool calls appear as collapsible chips in the
chat stream. Tapping expands to show the full request JSON and result string. An icon button
copies `[Tool: name]\nRequest: <json>\nResult: <result>` to the clipboard via
`LocalClipboardManager` (Compose API — no system service boilerplate). Added in PR #325
closing #229 and #260.

**Smart chat titles (`#15`, PR #80/#83):** Conversations are auto-titled using the
`generateOnce()` API with a directive system prompt that instructs the model to produce
a concise, descriptive title from the conversation content. The title is captured via
`.lines().first()` cleanup with a mutex leak fix. Titles are editable by the user.

### 6.1 Button Layout Standards (Material 3)

All buttons follow Material 3 guidelines as implemented via `androidx.compose.material3`. No
custom sizing tokens — default component sizes from the M3 library apply:

| Component | Spec | Usage |
|-----------|------|-------|
| `Button` (filled) | min height 40dp, horizontal padding 24dp | Primary actions (confirm, send) |
| `OutlinedButton` | min height 40dp, horizontal padding 24dp | Secondary actions (cancel, dismiss) |
| `TextButton` | min height 40dp, horizontal padding 12dp | Tertiary/dialog actions |
| `IconButton` | 48dp touch target (40dp icon area) | Toolbar actions (copy, back, new conversation) |
| `FloatingActionButton` | 56dp standard / 40dp small | Primary screen action (⚡ new command) |

**Alignment:** Action buttons within dialogs use `TextButton` for cancel and `TextButton`/`Button`
for confirm, laid out by M3's `AlertDialog` composable (trailing-aligned by default).
Toolbar `IconButton`s in `TopAppBar` follow M3's 48dp minimum touch target guideline.

**Spacing tokens (ad-hoc, from codebase):** Vertical padding between chat bubbles: 6dp.
Input bar top padding: 8dp. Spacers between inline UI elements: 4dp.

- **Semaine** (`#817`, PR #818): 4 speakers — Prudence, Spike, Obadiah, Poppy — selected
  via Settings → Voice. Note: Semaine exposes different *speakers*, not emotional variants;
  the emotion detection approach was abandoned (`#781` closed).

**Streaming TTS pipeline (`#755`, PR #780):** Two-coroutine producer/consumer pattern
(`runStreamingPlayback()`) enables incremental, low-latency spoken responses during LLM
generation. The TTS begins playback as soon as the first sentence is available, rather
than waiting for the full response.

**TTS quality fixes (PR #780):**
- URL colon preservation in `cleanTextForSpeech()` — prevents URLs like
  `https://example.com:8080` from being read as "eight zero eight zero"
- Speech rate clamping — prevents unnaturally fast or slow playback
- Abbreviation-aware sentence splitting in `truncateForSpeech()` via `KNOWN_ABBREV` set and `INITIALS_REGEX` — prevents sentences from being incorrectly split at abbreviations like "Dr.", "Mr.", "U.S.", "vs.", and initials such as "J.K."
- Sherpa voice quality evaluation performed on Samsung Galaxy S23 Ultra (`#770`)

**TTS normalisation (PR #930):**
- Fractions to words: "1/2" → "a half", "1/4" → "a quarter", "3/4" → "three quarters"
- Ordinals: "1st" → "first", "2nd" → "second", "3rd" → "third"
- Number ranges: "10-20" spoken as "10 to 20"
- Kiwi corpus improvements for NZ-specific phonetics
- Closes #876 (fractions), #912 (ordinals), #736 (ranges)

**TTS settings (PR #789):** Expanded settings include pitch control, auto-speak toggle,
and max spoken sentences limit. `autoSpeakEnabled` is a cached field in `ChatViewModel`,
fully decoupled from the Quick Actions `spokenResponsesEnabled` toggle. The auto-speak toggle (Settings › Voice › "Speak replies to voice questions", #2258) applies only to turns submitted by voice; typed turns stay silent and use the per-message "Speak message" button. With the toggle off, a voice query handed off from Quick Actions or the meal planner speaks "Sending to Jandal. The answer will be in chat." in place of its usual hand-off line; the reply stays in chat and no error notice is shown (#2290).

**Per-message speaker button (PR #789):** Each chat message has a speaker icon to replay
its TTS playback with the selected speaker.

**Verbal stop command (PR #789):** Users can say "stop" or "quiet" to halt TTS playback
mid-sentence.

**TTS pronoun normalisation (`#828`, PR #830):** Converts first-person pronouns
(my/I → your/you) in TTS output so the assistant speaks in third person when reading
LLM responses that reference the user.

### 6.2 Voice I/O

#### 6.2.1 TTS Engine — Piper, Kokoro, Inflect Micro and Android TTS

Speech output is selected through `VoiceOutputEngine`. Piper (the Sherpa-ONNX VITS engine, #729, #759, #764)
is the default on mid-range and flagship devices. Android `TextToSpeech` is the default on low-power devices
and the final fallback.

**Engines and fallbacks:**

- **Piper** (`SherpaExperimental`, shown as "Piper"): Cori is the default voice (#1810). Falls back to Android TTS
  while the voice downloads or if playback fails.
- **Kokoro-82M** (`KokoroExperimental`): an optional, experimental download (#2117). Falls back to Inflect Micro,
  then Android TTS.
- **Inflect Micro** (`InflectMicroExperimental`): opt-in on any arm64 phone (#1485, #1510, #2494). It is selected
  only after a passing speed and memory check, the same kind of check as Kokoro's (#2117, #2174); a refused or failed
  check keeps the previous engine. A setup pick runs the check in the background (#2494). A reply-time load is refused
  on low memory and falls back to Android TTS, as Kokoro's does (#2170).
- **Android TTS**: works without a download.

**Key properties:**

- **Voice packs are download-only** — voices are not bundled in the APK. `:core:voice` packages no assets; voice packs are fetched on demand from the voice pack server and cached on-device.
- **Release visibility** — Cori is the only Piper voice visible in release builds (`releaseVisible`, restored by #2024). Other Piper voices, including the VCTK and Semaine speaker banks, are debug-only.
- **Sound controls** — pitch (0.5–2.0×), speech rate (0.5–1.5×) and volume boost (0.5–3.0×, steps of 0.25) sliders appear in Settings → Voice when Piper or Kokoro is selected (`SpeakingSection.kt`). Inflect and Android TTS have no sliders.

#### 6.2.2 STT Engine — Sherpa-ONNX Family (#1022, PR #1044)

Current speech input includes Android native recognition, Automatic routing (offline
asr4all when downloaded, then Android native), and selectable Sherpa-ONNX SenseVoice,
Whisper tiny.en and Paraformer. asr4all runs on the shared ExecuTorch runtime (#2004) and is
the Automatic offline default once downloaded (#1980, #2044). Zipformer was removed in #1982.
Whisper tiny.en is the only wake-word verifier.

**Sherpa STT family:**

| Engine | Mode | Size | Latency (estimate, not measured) | Quality Notes |
|--------|------|------|---------|---------------|
| **Zipformer** (removed in #1982) | Removed | — | — | Removed from Jandal; Whisper tiny.en is now the only wake-word verifier |
| **SenseVoice** | Offline (final only) | ~100 MB | ~500ms after stop | Good multilingual coverage (ZH/EN/JA/KO/YUE); public (not gated) HF downloads from `csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17` |
| **Whisper tiny.en** | Offline (final only) | ~117 MB | ~1s after stop | Strong single-shot accuracy; pauses until speech ends or timeout |
| **Paraformer** | Streaming (online) | ~220 MB | ~200ms | Continuous decoding; largest footprint |

**VAD (voice activity detection):** Offline engines (SenseVoice, Whisper) use a local
silence-based endpointing scheme: audio is buffered in 100ms chunks, speech is detected
via RMS threshold (0.02), and capture stops after 2.5s of sustained trailing silence.
The 15s timeout remains as a fallback guard. The asr4all engine does not use this scheme.

**asr4all VAD (#2078):** the asr4all capture uses the bundled Silero VAD v4 (MIT; `silero_vad.onnx`, see
`docs/VOICE_MODEL_ATTRIBUTION.md`) on onnxruntime, not RMS. Speech starts at probability 0.5 and ends below 0.35
(hysteresis). An utterance arms after 300 ms of consecutive speech and ends after 700 ms of trailing silence, so a
pause of 700 ms or more ends the capture. Without armed speech the capture ends after 10 s (no speech); the cap is 20 s
of captured audio, and a 30 s wall-clock limit bounds the capture against a stalled mic or decode.

**Transcription normalisation:** All engines pass their raw output through a common
normalisation pipeline:
- Trailing punctuation (`?.!,:;`) is stripped so QIR (QuickIntentRouter) patterns match
- Case is lowered via `Locale.ROOT`
- Whisper's trailing `?` insertion (e.g. "what's the weather?" → "what's the weather")
  is handled by the punctuation-strip rule above
- asr4all emits streaming partial results; SenseVoice and Whisper emit one final result

**Wake-word verification:** Whisper tiny.en is the only wake verifier. It is separate
from the selected interactive STT engine and does not follow the user's engine selection.
The verifier implementation is described in the current voice controller documentation.
- `VoiceInputEngine` maps the user-selectable engines: Android native, Auto, SenseVoice, Whisper and Paraformer; legacy `"SherpaOnnx"` and `"SherpaZipformer"` storage values resolve to Auto
- `SherpaSttModelSpec` data class maps each engine to its file paths, Sherpa class names, and `RecognizerKind` (Online / Offline)
- `SherpaOnnxVoiceInputController` creates recognizer instances via reflection, caching method handles per recognizer kind
- `SelectableVoiceInputController` routes all Sherpa variants through the shared controller
- Settings → Voice shows per-engine download state via `VoiceViewModel.SherpaSttDownloadState` with independent progress/cancel/delete controls

**Model files:** Downloaded to app-managed model storage. Required files are engine-specific:
- asr4all files (M or L, the effective size for the phone) for the default offline Automatic route
- Encoder, decoder and joiner (Paraformer), or unified model (SenseVoice and Whisper tiny.en)
- Tokens files for the Sherpa-ONNX engines
All speech-model downloads and deletion are managed from Voice settings.

#### 6.2.3 Quick Actions Voice

**Push-to-talk:** Offline STT captures voice input; QIR (QuickIntentRouter) matches the
transcript to device actions; responses are spoken via TTS.

**Slot-fill retry on no-speech (PR #825, `#790`):** When the STT detects no speech,
the system retries the slot-fill prompt instead of failing. Cancel phrases (e.g. "cancel",
"never mind") are recognised and abort the slot-fill flow.

**Start-listening audio cue (PR #825, `#791`):** A brief audio beep signals that voice
capture has started, giving the user confidence the mic is active.

#### 6.2.4 Chat Voice

**Conversational push-to-talk (`#727`, PR #731; `#728`, PR #735):** Chat voice supports
turn-taking controls — the user speaks, the assistant responds with streaming TTS, then
the user can speak again.

**Mode switch (`#741`, PR #744):** Users can choose between one-shot mode (single question
and answer) and back-and-forth mode (continuous conversation) from the chat voice controls.

**Voice-friendly spoken response rendering (`#763`, PR #771):** LLM responses are
preprocessed for natural speech: markdown is stripped, lists are verbalised, and
punctuation is normalised for TTS.

#### 6.2.5 Remaining Voice Research

- **Kokoro-82M / VoxSherpa + expressiveness (`#783`):** Research into alternative TTS
  engines with emotional expressiveness and tone control
- **Kiwi language corpus tuning (`#784`):** Tuning TTS pronunciation for Māori words
  and Kiwi slang used by Jandal
- **VITS noise_scale expressiveness (`#788`):** Fine-tuning the noise scale parameter
  for more natural-sounding VITS voices
  model with Jandal's Kiwi character
- **VoiceSession architecture (`#588`):** Unified voice session management for slot-fill
  and follow-on assistant mode
- **QA gate (`#824`):** Real-device voice validation for the current stack on Samsung
  Galaxy S23 Ultra
- **Translator skill (`#659`):** Multilingual translation with TTS output
- **Live mode (`#64`):** Real-time streaming interaction (future)
### 6.3 Homescreen Glance Widget (issue #617, PR #847)

A Glance-based (`androidx.glance`) homescreen widget that surfaces voice and text Quick Actions
directly from the Android homescreen, without requiring the user to open the app.

**Module:** `:feature:widget`

#### Widget UI (`KernelWidget` / `KernelWidgetReceiver`)

The widget is a `GlanceAppWidget` that renders a single-row card via `provideContent()`:

| Element | Behaviour |
|---------|-----------|
| Text pill ("Ask Jandal…") | Fills available width. Tapping opens `WidgetTextInputActivity`. Background uses `DayNightColorProvider` for automatic light/dark theming. |
| Mic button (48dp circle, M3 primary colour) | Tapping opens `VoiceCommandActivity`. Uses `DayNightColorProvider` (purple day / light-purple night). |

`KernelWidgetReceiver` registers the widget with the metadata declared in
`@xml/kernel_widget_info`.

#### Voice flow

```
Mic button tap
  → VoiceCommandActivity (translucent overlay, taskAffinity="", excludeFromRecents, noHistory)
        Plays a brief 200ms boop (ToneGenerator) to signal listening started
        Displays pulsing mic icon + live partial transcript via VoiceInputController
        Tap outside card or ✕ → cancel and finish()
        On VoiceInputEvent.Transcript (final STT result; normalised — trailing punctuation stripped, case lowered):
  → WidgetNavigator.navigateToActions(context, transcript, isVoice=true)
        Fires explicit Intent to MainActivity:
          extra "quick_action_input"    = <transcript>
          extra "quick_action_is_voice" = true
  → MainActivity.onNewIntent → KernelNavHost LaunchedEffect(initialQuickActionQuery)
        navController.navigate("actions?widgetQuery=<encoded>&widgetVoice=true")
  → ActionsScreen(initialQuery=<transcript>, initialQueryIsVoice=true)
        viewModel.executeAction(transcript, InputMode.Voice)
        Shows result card + speaks TTS reply
```

#### Text flow

```
Text pill tap
  → WidgetTextInputActivity (translucent overlay, taskAffinity="", excludeFromRecents, noHistory)
        Keyboard appears immediately (FocusRequester + KeyboardController.show())
        User types; IME Send or keyboard action triggers submit()
  → WidgetNavigator.navigateToActions(context, text, isVoice=false)
        Fires explicit Intent to MainActivity:
          extra "quick_action_input"    = <text>
          extra "quick_action_is_voice" = false
  → same nav arg path as voice, with widgetVoice=false
  → ActionsScreen(initialQuery=<text>, initialQueryIsVoice=false)
        viewModel.executeAction(text, InputMode.Text)
        Shows result card only (no TTS)
```

#### Routing

All widget queries target the **Actions screen** (`ROUTE_ACTIONS`), never Chat.
`QuickIntentRouter` is **not** called from widget activities — `ActionsViewModel.executeAction()`
handles all routing internally (Tier 2 regex → Tier 3 Gemma-4 E4B), producing a result card
with an optional TTS reply.

#### Consume-once guard

`widgetQuery` is baked into the route URL as a nav argument. A `savedStateHandle` boolean
(`widgetQueryConsumed`, constant `STATE_WIDGET_QUERY_CONSUMED`) prevents re-execution on
recompose or after process-death restore:

```kotlin
val widgetQuery = backStackEntry.arguments?.getString(ARG_WIDGET_QUERY)
    ?.takeIf { it.isNotBlank() }
    ?.takeIf { backStackEntry.savedStateHandle.get<Boolean>(STATE_WIDGET_QUERY_CONSUMED) != true }
```

`ActionsScreen.onInitialQueryConsumed` sets this flag in `savedStateHandle` immediately after
`executeAction()` is called.

#### Task isolation

Both widget activities declare `android:taskAffinity=""` and `android:excludeFromRecents="true"`.
This places them in their own task, isolated from `MainActivity`'s task. Tapping a widget button
always opens the Actions screen — it never resurfaces whatever screen `MainActivity` was last
showing. `android:noHistory="true"` ensures the overlay activities are not retained in the
back stack.

#### Manifest entries

```xml
<!-- Widget receiver -->
<receiver android:name="com.kernel.ai.feature.widget.KernelWidgetReceiver"
          android:exported="true">
    <intent-filter>
        <action android:name="android.appwidget.action.APPWIDGET_UPDATE"/>
    </intent-filter>
    <meta-data android:name="android.appwidget.provider"
               android:resource="@xml/kernel_widget_info"/>
</receiver>

<!-- VoiceCommandService — foundational seam for widget + future wake word -->
<service android:name="com.kernel.ai.feature.widget.VoiceCommandService"
         android:exported="false"/>

<!-- Widget overlay activities (taskAffinity="" for task isolation) -->
<activity android:name="com.kernel.ai.feature.widget.VoiceCommandActivity"
          android:theme="@style/Theme.Kernel.Translucent"
          android:noHistory="true"
          android:taskAffinity=""
          android:excludeFromRecents="true"/>
<activity android:name=".feature.widget.WidgetTextInputActivity"
          android:theme="@style/Theme.Kernel.Translucent"
          android:noHistory="true"
          android:taskAffinity=""
          android:excludeFromRecents="true"/>
```

---

## 7. Jandal Persona & Cultural Identity

Jandal's character is encoded in `DEFAULT_SYSTEM_PROMPT` in `core/inference/src/main/java/com/kernel/ai/core/inference/ModelConfig.kt`. The prompt is long and changes often, so read the code rather than this section. In summary, it sets the Kiwi persona from Aotearoa New Zealand, states that data stays on the device, asks for concise replies and step-by-step working for maths, enforces New Zealand (not Australian) language, and carries IMPORTANT rules for the date and time tool, `saveMemory`, `run_intent` actions, literal facts from grounding, and `[NZ Context]` and `[Memory]` blocks.

**Key identity rules:**
- Jandal is culturally Kiwi — from Aotearoa New Zealand
- Named after jandals: simple, practical, unpretentious
- Direct, warm and dry-humoured, without trying too hard
- New Zealand, not Australian: no Australian phrases ("fair dinkum", "G'day"), never "down under"
- When asked about origin, culture, or name → own Kiwi identity with pride; NEVER say "just code" or "I have no culture"
- Kiwi expressions must feel natural, not forced
- No hollow affirmations ("certainly!", "absolutely!", "great question!")

### 7.1 Kiwi Vocabulary Rotation

`JandalPersona` loads `jandal_vocab.json` from assets — a pool of 44 Kiwi slang phrases and te reo Māori words. Each session, 2 phrases are picked (1 in `PersonaMode.HALF`) at random and injected into the system prompt via `getSessionVocab()`:

```
Session vocab hint injected into prompt:
"Today's Kiwi flavour: 'stoked' (thrilled, really pleased), 'wop-wops' (the middle of nowhere)"
```

**LRU cooldown:** Phrases are tracked in SharedPreferences (`last_vocab_indices`). Already-used phrases are excluded from the pick pool, ensuring variety across sessions. When all phrases have been used, the pool resets.

**Full vocab pool covers:**
- Common Kiwi slang: `sweet as`, `chur`, `yeah nah`, `nah yeah`, `hard out`, `keen as`, `stoked`, `gutted`, `mint`, `munted`, `knackered`, `dodgy`, `mean`, `crack up`, `not even`, `as if`, `bugger`, `wop-wops`, etc.
- Cultural terms: `jandals`, `togs`, `bach`, `dairy`, `section`, `arvo`, `bro`, `cuz`
- Te reo Māori: `kia ora`, `ka pai`, `whānau`, `aroha`, `haere rā`, `mahi`

### 7.2 NZ Truth Memory System

`JandalPersona` seeds a structured corpus of 138 NZ cultural knowledge entries into the core memory store on first launch. These are loaded from `nz_truth_memories.json` in the `core/inference` assets.

**Seed guard:** The key `truths_seeded_v29` in SharedPreferences (`jandal_persona` prefs file) prevents repeated seeding. If this key is absent (new install or key was bumped), all 138 entries are seeded. **Convention: bump the version suffix every time the corpus changes materially** (e.g. `truths_seeded_v28` → `truths_seeded_v29`). This forces a full re-seed on existing installs the next time the app launches, without requiring a DB wipe. The current key is `truths_seeded_v29`.

**JSON entry structure:**
```json
{
  "id": "nz_095",
  "term": "Pavlova",
  "category": "food",
  "definition": "A meringue-based dessert with a crisp crust and soft, light inside, typically topped with kiwifruit and whipped cream. The source of an eternal, fierce debate with Australia over its invention (it was definitely NZ).",
  "trigger_context": "When discussing Christmas, desserts, or the trans-Tasman rivalry.",
  "vibe_level": 3,
  "vector_text": "Pavlova. Meringue dessert. Christmas food. Trans-Tasman rivalry. Anna Pavlova. Kiwi dessert.",
  "metadata": { "tags": ["dessert", "rivalry", "christmas"], "era": "timeless" }
}
```

**Field roles:**
- `vector_text` — what gets embedded into the vector store (dense keyword format for better similarity matching). This becomes the `content` field in the DB.
- `definition` — stored separately; injected into the prompt at retrieval as `[NZ Context: term] definition`
- `trigger_context` — human documentation of intended use; not stored in DB
- `vibe_level` — controls retrieval sensitivity (see §3.3.3)
- `metadata` — stored as JSON string in `metadataJson`; not currently used in retrieval but available for future filtering (e.g. filter by tag or era)

**Categories in the corpus (138 entries total):**
| Category | Count | Examples |
|----------|-------|---------|
| `slang` | 35 | Sweet as, chur, yeah nah, hard out, munted, stoked, gutted |
| `history` | 15 | Kate Sheppard, Treaty of Waitangi, Ernest Rutherford, Gallipoli |
| `pop_culture` | 10 | Lucy Lawless, Karl Urban, Antony Starr, Lorde, Flight of the Conchords |
| `sports` | 9 | All Blacks, Black Caps, Silver Ferns, America's Cup |
| `meme` | 8 | Nek minnit, yeah nah, she'll be right, no. 8 wire, sweet as bro |
| `music` | 5 | Lorde, Crowded House, Flight of the Conchords |
| `maori` | 5 | Te reo basics, haka, tangi, whānau |
| `te_ao_maori` | 4 | Māori cosmology, tikanga, whakapapa |
| `food` | 6 | Pavlova, Flat White, Feijoa, Kiwifruit, Hokey Pokey, Marmite |
| `fauna` | 6 | Kiwi bird, Kererū, Tūī, Pīwakawaka |
| `daily_life` | 6 | Bach, dairy, section, togs, jandals, arvo |
| `politics` | 6 | MMP, Jacinda Ardern, Winston Peters, Treaty settlements |
| `culture` | 5 | No. 8 wire mentality, she'll be right, tall poppy syndrome |
| `other` | 12 | science, philosophy, social_code, attitude, linguistics, clothing, drink, safety, 2026_culture, 2026_tech, sports_history, social_structure, identity, joke |

### 7.3 Verbose Logging Convention

**Verbose logging** is enabled via the "Verbose Logging" toggle in the About screen (Settings → About). This is stored in the app's DataStore preferences (`verbose_logging` key in the "about" DataStore).

**Design decision:** All verbose logging throughout the codebase must respect this centralized toggle rather than using Android's system-level `Log.isLoggable()` or `adb shell setprop log.tag.X V` approach. This ensures:
1. Users can enable/disable verbose logs directly in the app without `adb`
2. Verbose logs are included in "Export Logs" function (which captures logcat output)
3. Consistent logging UX across all debug instrumentation

**Pattern for adding verbose logging:**
1. Inject the appropriate repository or service that needs verbose logging (e.g., `RagRepository`)
2. Add a `setVerboseLogging(enabled: Boolean)` method to the component
3. Store the boolean locally: `private var verboseLoggingEnabled = false`
4. In the logging method, check the local flag: `if (verboseLoggingEnabled) { Log.v(TAG, msg) }`
5. In `ChatViewModel` (or similar high-level VM that has datastore access), observe the `verbose_logging` preference and call `setVerboseLogging()` on init

**Exception (content-bearing debug logs):** lines that carry user content are gated by `DebugVerboseLog`, which is `BuildConfig.DEBUG` and a launch with the adb harness token. They do not read the `verbose_logging` preference, so release and default debug builds never log content regardless of that setting. See `docs/testing/llm-tools-harness.md`.

**Example (RagRepository):**
```kotlin
private var verboseLoggingEnabled = false

fun setVerboseLogging(enabled: Boolean) {
    verboseLoggingEnabled = enabled
}

private fun logVerbose(msg: String) {
    if (verboseLoggingEnabled) {
        Log.v(TAG, msg)
    }
}
```

Then in ChatViewModel init:
```kotlin
viewModelScope.launch {
    dataStore.data
        .map { prefs -> prefs[KEY_VERBOSE_LOGGING] ?: false }
        .collect { enabled ->
            ragRepository.setVerboseLogging(enabled)
        }
}
```

---

## 8. Development Prerequisites

| Requirement | Detail |
|-------------|--------|
| Machine RAM | 32GB minimum (LiteRT builds + Android Emulator) |
| Android Studio | Ladybug (2024.2.1) or newer |
| Android NDK | Required for sqlite-vec JNI bridge |
| JDK | 17 |
| Min SDK | API 35 (Android 15) |
| Target SDK | 36 |
| Test device | Samsung Galaxy S23 Ultra (Snapdragon 8 Gen 2, 12GB RAM, Android 16); S21 Exynos (Mali-G78, 8GB RAM) — GPU inference enabled (#1089) |

**Backend note:** Current dev/test guidance assumes the Samsung Galaxy S23 Ultra uses the
Hexagon NPU path when the required delegate and models are present, with GPU fallback still
supported for first-run delegate warm-up or unsupported devices.

---

## 8.1 Cross-Module Wiring Checklist

When adding dependencies or features that span multiple modules (especially feature modules):

1. **Add dependency to build.gradle.kts** of the consuming module
   - Example: Adding DataStore to feature:chat for settings wiring requires `implementation(libs.datastore.preferences)`

2. **Add all required imports** to the consuming Kotlin file
   - If using flow operations (`.map()`, `.collect()`, etc.), explicitly import from `kotlinx.coroutines.flow`
   - Do not rely on IDE auto-import — verify imports in source before pushing

3. **Compile locally before pushing**
   - Run `./gradlew :module:compileDebugKotlin` for the specific module
   - Build full debug variant if modifying shared types: `./gradlew assembleDebug`
   - Do NOT push without a successful local build — CI is for validation, not discovery

**Rationale:** Cross-module wiring errors (missing deps, unresolved references) are 100% preventable with a local compile. Catching them in CI wastes ~2–3 min per attempt and blocks iteration. Always build locally first.

---

## 9. Build & Test

```bash
./gradlew assembleDebug              # Build debug APK
./gradlew test                       # Unit tests (JUnit 5 + MockK)
./gradlew testDebugUnitTest          # Unit tests, debug variant only
./gradlew connectedDebugAndroidTest  # Compose UI tests (API 35 emulator only; phones: .docs/agents/validation.md)
./gradlew lint                       # Android lint
./gradlew assembleDebug                # Build debug APK; install: adb -s <serial> install -r app/build/outputs/apk/debug/app-debug.apk
./gradlew :core:inference:test       # Single-module test
python3 scripts/adb_skill_test.py    # Device routing/profile regression harness
python3 scripts/adb_skill_test.py --phases llm_tools  # E2E model tool-call generation harness
```

**CI:** Runs lint + unit tests + debug build. No real model inference in CI — `InferenceEngine`
is behind an interface and mocked in all tests. Models (~3GB) are never downloaded in CI.

See [`docs/automated-testing.md`](./automated-testing.md) for the current automation overview,
[`docs/adb-testing.md`](./adb-testing.md) for device bring-up/logcat workflows, and
[`docs/testing/automated-test-specification.md`](./testing/automated-test-specification.md)
for the larger planned coverage matrix.

---

## 10. Roadmap Summary

Work is planned as themed builds, each with a GitHub milestone. See [`ROADMAP.md`](./ROADMAP.md) for the build plan,
what comes later and what the earlier phases delivered.
