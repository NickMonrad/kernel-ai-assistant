# Glossary

Domain terms used in Jandal's code, specs, issues and agent docs. Each entry gives the canonical term, what it means in the product, what it is not, and names to avoid.

Update terms inline when a decision settles them. Propose an ADR only when a decision is hard to reverse, surprising without context, and the result of a real trade-off (see `docs/adr/README.md`).

Definitions name no classes or constants; doc references are allowed. The `In code:` line is the one exception: it maps a term to the code that implements it, so agents can find it.

## Routing

### Tier 1 / Tier 2 / Tier 3

The three-tier request path in `docs/SPECIFICATION.md` §2. Tier 1 is the on-device "Hey Jandal" wake word, which starts a voice turn. Tier 2 is the intent router, which handles simple device actions without a language model. Tier 3 is the LLM route, where the resident Gemma model reasons and calls tools. A request the intent router does not handle moves to Tier 3.

- Not to be confused with: the memory tiers in older notes and issues (current conversation, episodic, core memories), which use the same numbers for something else.
- Avoid: "Tier 1 regex". An older research note puts regex in Tier 1; regex is the first stage of Tier 2.
- In code: Tier 2 is `QuickIntentRouter`; Tier 3 is `LiteRtInferenceEngine`.

### Intent router

The deterministic part of Tier 2. It maps the user's text to a native device action without the language model: a regex route first, then a classifier route. When neither matches, it returns a fallthrough.

- Not to be confused with: the model's own tool calling on the LLM route, where the model chooses the tool.
- Also called: QIR (in comments, docs and tests). Avoid "fast intent layer", the older name.
- In code: `QuickIntentRouter`.

### Regex route

The first stage of the intent router. Priority-ordered patterns match the utterance, and a match runs the action directly with no confirmation. Smart-home patterns are tried last, because they are the most generic.

- Not to be confused with: "Stage 1" in the wake-word detector, which is an unrelated model stage.
- Avoid: "Stage 1" when you mean the router's regex pass.
- In code: `RouteResult.RegexMatch`.

### Classifier route

The second stage of the intent router. It runs when no regex route matches. A sentence-embedding classifier scores the utterance against intent phrases; a score at or above the router gate dispatches the intent, which may first need confirmation. Below the gate, the best guess goes to the fallthrough.

- Not to be confused with: the wake verifier, which checks a "Hey Jandal" detection by speech recognition.
- Avoid: "BERT-tiny route" and "MiniLM route". Those are model names from the plans and code history; the term is classifier route.
- In code: `RouteResult.ClassifierMatch`.

### Fast path

The set of intents that run with no confirmation once their classifier route clears the router gate. Other classifier matches at the same score ask the user first.

- Not to be confused with: the wake-word fast path, where a detection at or above a high score is accepted without the verifier.
- Avoid: "fast intent", "Tier 2 fast path".
- In code: `QuickIntentRouter.FAST_PATH_INTENTS`.

### Fallthrough

The router's result when neither route matches with enough confidence. It carries the best guess, if there is one. The request then goes to intent recovery, which tries deterministic slot extraction on the best guess; if recovery does not produce an action, the request goes to the LLM route.

- Not to be confused with: an error. A fallthrough is a normal outcome.
- Avoid: "fall-through" (hyphenated), and "fallback" for routing. "Fallback" means the TTS fallback voice elsewhere.
- In code: `RouteResult.FallThrough`; intent recovery is `IntentRecoveryOrchestrator`.

### LLM route

Tier 3. The request is handled by the resident Gemma model on the GPU, with retrieved context and native tool calling. It takes requests the intent router does not handle.

- Not to be confused with: generation. The LLM route is the path; a generation is one run of the model on that path.
- Also called: Tier 3.
- Avoid: "E4B path", a model name.
- In code: `LiteRtInferenceEngine`.

## Voice input

### Wake word

The phrase "Hey Jandal", detected on-device by a detector that is opt-in and listens only while enabled. A detection starts a voice turn. Scores in the middle band go to the verifier before they are accepted.

- Not to be confused with: the verifier, which is a second check, or the detector's internal model stages.
- Avoid: "hotword", "trigger phrase".
- In code: `OnnxWakeWordDetector`, `WakeWordService`.

### Verifier

The second check on a wake detection whose score falls between the lower band and the fast-path score. It runs speech recognition over the recent audio and accepts the detection only if the transcript contains the phrase. The speech recognition model is the one chosen in ADR-0011.

- Not to be confused with: the release-build verifier scripts, or the classifier route.
- Avoid: "keyword verifier" (a candidate, not adopted, ADR-0011), "second stage".
- In code: `WakeFrameDecision`, `SherpaOnnxVoiceInputController`.

### Endpointing

Deciding that an utterance has ended. The capture ends after speech has started and then stays quiet for a fixed window. The endpointer records why the capture ended.

- Not to be confused with: VAD, which decides per frame whether audio is speech. Endpointing uses VAD's output.
- Avoid: "end-of-speech detection", "silence timeout" (used for other timeouts too).
- In code: `UtteranceEndpointer`, `EndpointReason`.

### VAD

Voice activity detection: a per-frame decision on whether audio contains speech. Speech input uses a hysteresis threshold, so a dip inside a word does not split an utterance.

- Not to be confused with: endpointing, which uses VAD to decide when an utterance is over.
- Avoid: "speech detector" for this.
- In code: `SileroVad`.

### STT glossary

The post-recognition correction table. It maps known mis-hearings of NZ place names, Māori words and "Jandal" to the spelling Jandal uses. It applies to every transcript before routing and display, whichever engine produced it. Only unambiguous wrong forms are listed.

- Not to be confused with: the lexicon entry, which changes how text is spoken, not how speech is written down.
- Avoid: "STT lexicon", "mishearing list".
- In code: `SttGlossary`.

### Voice turn

One assistant interaction started by voice: the Side key, the "Hey Jandal" wake word, or a voice widget. It covers listening, recognition, routing and any spoken reply.

- Not to be confused with: a single capture of audio. A voice turn contains one or more captures.
- Avoid: "voice session" (the name of the Android session class), "assistant session".
- In code: `JandalVoiceInteractionSession`, `VoiceCommandActivity`.

### Typed turn

An interaction whose request is entered as text in the app rather than spoken. A question asked in a typed turn is shown as a card in the Actions tab.

- Not to be confused with: a voice turn that happens to show text on screen.
- Avoid: "text turn", "chat turn" (chat can be voice too).
- In code: `InputMode`, `ActionsViewModel`.

### Voice handoff hold

A transcript that the wake-word path could not deliver to the open overlay in time. It is held in memory for a tap on the overlay notification, and it expires after a time window. Expiry is journaled.

- Not to be confused with: speech hold, which keeps the service running while Jandal speaks.
- Avoid: "held wake transcript" (the class name), "handoff buffer".
- In code: `WakeWordHandoff`, `HeldWakeTranscript`, `handOffWakeTranscript`.

## Speech output

### Chunk

A piece of a reply sent to the speech engine as one unit. Chunks play in order, split at sentence or clause boundaries, with a maximum length for some voices. A chunk gap is the silence between two chunks' audio.

- Not to be confused with: an audio capture chunk, the 100 ms frame of speech input.
- Avoid: "segment", "sentence" (a chunk is not always a sentence), "partial".
- In code: `VoiceReplyStream`, `InflectMicroTextFrontend`, `PhonemizedChunk`.

### Time to first audio

The time from a reply being queued for speech to the first audible sound. Speech preparation prioritises the opening of a reply to keep this short.

- Not to be confused with: time to first token (TTFT), which measures the language model.
- Also called: TTFA.
- In code: `KokoroTts` (initial TTFA priority).

### Lexicon entry

A whole-word respelling record in the pronunciation lexicon. It changes the text the voice reads, not the text on screen. An entry can apply to one speech engine or one accent. Entries flagged for verification are for owner review.

- Not to be confused with: the STT glossary, which corrects recognised speech.
- Avoid: "pronunciation rule", "dictionary entry".
- In code: `PronunciationLexicon.Entry`.

### Respelling

The `say` form of a lexicon entry: the spelling the voice reads in place of the word. Respellings are chosen by ear for NZ English (ADR-0013) and are per voice; a form chosen for one voice may need another round for a different voice.

- Not to be confused with: phoneme override, which corrects sounds rather than spelling.
- Avoid: "phonetic spelling", "pronunciation" on its own for this.
- In code: `PronunciationLexicon.Entry.say`.

### Phoneme override

A fixed correction applied to the phoneme string that the Inflect voice receives, after phonemes are produced and before synthesis. It fixes sounds that a respelling cannot reach. Only the Inflect voice applies overrides.

- Not to be confused with: a lexicon entry, which works on text for all voices.
- Avoid: "phoneme patch", "sound fix".
- In code: `InflectMicroTextFrontend.applyPhonemeOverrides`.

## Generation and speech holds

### Generation

One run of the on-device model that produces a reply on the LLM route. The generation service is the foreground service that keeps the process at foreground priority while a generation runs, and while any speech hold or linger applies.

- Not to be confused with: inference in general, or the LLM route, which is the path a request takes.
- Avoid: "inference job", "LLM call".
- In code: `InferenceGenerationService` (the service), `LiteRtInferenceEngine` (the run).

### Speech hold

The hold that keeps the generation service promoted while a reply is spoken, so speech keeps foreground priority with the screen off (ADR-0002). It is bounded: after a cap of five minutes from the latest speech start, the hold is released if speech end was never reported. The cap releases only the service hold, never the speech.

- Not to be confused with: linger, which covers the gap before speech starts, or held speech session, which is the span of speech itself.
- Avoid: "speech lock", "keep-alive".
- In code: `InferenceGenerationService.setSpeechHeld`, `SpeechStopSessionManager`.

### Linger

The 30-second hold that keeps the generation service promoted after a reply finishes normally with the screen off or locked, so that speech can start. A new reply cancels it. Speech that starts during a linger is covered by a speech hold.

- Not to be confused with: speech hold, which covers speech while it plays.
- Avoid: "grace period", "reply tail".
- In code: `ReplyLingerGate`.

### Held speech session

The span from speech starting to speech stopping. During it, Jandal shows the system Stop controls and holds the generation service (speech hold). The session opens once when speech starts and closes once when it ends, and its controls are released on close.

- Not to be confused with: voice turn, which covers the whole interaction, or voice handoff hold.
- Avoid: "speech stop session" (the class name).
- In code: `SpeechStopSessionManager`, `SpeechStopSessionLifecycle`.

### Interrupted-reply notice

The assistant message saved in place of a reply that process death cut off. When a chat reopens and its last user message still has a reply marked in flight, restore saves this notice and clears the marker. Its text is "Jandal was closed before it could answer. Ask again to retry." It is not a reply: the model never sees it, history replay skips it, and it is not distilled, embedded or sent to the model again.

- Not to be confused with: a partial reply, the text streamed before a close, which is saved as the reply and shows no notice.
- Avoid: "interrupted-turn notice", "interrupted notice", "closed-app message".
- In code: `INTERRUPTED_TURN_NOTICE` and `recoverInterruptedTurn` (`ConversationRepository`); the live-turn check is `LiveTurnRegistry`.

## Actions and alerts

### Quick action

A one-off request run from the quick action sheet on the Actions tab, typed or spoken. The request goes through the intent router first. Each run is recorded as a history row.

- Not to be confused with: the Actions tab itself, which is the screen, or a skill action.
- Avoid: "shortcut", "quick command", bare "action" (it also means a skill action).
- In code: `ActionsViewModel`, `QuickActionEntity`.

### Alert

A ringing alarm or countdown timer, from the moment it starts ringing until it is stopped or snoozed. Alerts are app-owned (ADR-0019), not handed to the system clock app.

- Not to be confused with: a notification, which can show an alert but is not the alert, or a reminder, which is a scheduled prompt rather than a ringing alarm.
- Avoid: "alarm" for a timer, "notification" for the ringing state.
- In code: `ClockAlertService`.

### Full-screen alert

An alert shown full-screen, over the lock screen, with stop and snooze actions. It needs full-screen intent access. Without that access, the alert appears as a high-priority notification with the same actions.

- Not to be confused with: the "Full-screen alerts" settings page, which is where the access is granted.
- Avoid: "full-screen notification", "takeover".
- In code: `ClockAlertActivity`.

## Memory

### Truth memory

A curated NZ cultural knowledge entry (a term, its definition and when to use it). Truth memories are seeded into core memory on first launch and retrieved into the prompt by relevance. The seed is versioned, so a changed corpus is re-seeded on existing installs.

- Not to be confused with: user memories, which the user asked to keep. Those are core memories without truth fields.
- Avoid: "curated entry", "NZ truth" on its own, "knowledge base entry".
- In code: `JandalPersona` (seeding), `CoreMemoryEntity` (truth fields).

### Archived memory

An episodic memory that Jandal keeps but no longer recalls, because it was not used for 30 days or is beyond the 500 used last. It stays on the Memory screen until the user deletes or forgets it, or its conversation is deleted.

- Not to be confused with: an archived conversation, which the user archives and which is deleted after the time set in Chat preferences.
- In code: `MemoryStatus.ARCHIVED`, set by `MemoryRepositoryImpl.prune()`.

## Testing and release

### Internal track

The Play test track every build goes to first. The owner smoke-tests the build there on the Honor phone. The owner then promotes the same build to production with Play promote (internal → production, staged rollout). Closed testing is no longer on the release path (owner decision, 21 Dec 2026).

- Not to be confused with: test device, or a PR preview APK.
- Avoid: "alpha track", "alpha" in prose. Alpha is the Play track ID and a CI input value only. Do not call the internal track "closed testing".
- In code: the `track` input of `play-release.yml` (`alpha` = closed testing), passed to Gradle as `-PplayTrack`.

### Test device

A phone the project owns and keeps connected for on-device evidence. The S23 Ultra is the primary test device. The S21 is a second dedicated device, used for parallel runs, overflow, and second-SoC comparison, and for the gates that name it.

- Not to be confused with: the owner's personal phone, which is never a test device.
- Avoid: "phone" on its own, "the device" in evidence (name the device).
- In code: none; policy is in `.docs/agents/risk-based-evidence-policy.md`.
