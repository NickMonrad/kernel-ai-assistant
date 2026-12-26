# Thinking mode

To turn thinking on, set both:

1. `Channel("thought", "<|think|>", "<|/think|>")` registered in `ConversationConfig.channels` (with the thinking instruction that `buildConversationConfig` appends to the system prompt)
2. `extraContext = mapOf("enable_thinking" to true)` in `sendMessageAsync`

To turn thinking off, build the conversation without the channel and the instruction (`thinkingEnabled = false`). Withholding `enable_thinking` alone does **not** stop chain-of-thought. On Gemma-4 E-4B (S23U, #2419), a send without the flag on a conversation built with thinking still opened a thought block.

The thought does not arrive in `message.channels`: the callbacks have `channels=[]`, and `message.toString()` carries `<|channel>thought\n…<channel|>` as raw text. `ThinkingStreamStateMachine` parses that wrapper out of the stream. With thinking off for the send, it drops the thought without showing it, so a pass can look blank while the model is still thinking.

The blank-response and overflow retries call `generateWithoutThinking(finalRetry = true)`, which installs `chatConfig.copy(thinkingEnabled = false)` for that send. The next normal send rebuilds back (`installedConfigMismatch`). A low-room pass only withholds the flag, so it can still think, and the thinking cuts apply to it.

**Background `generateOnce()` calls (title gen, episodic distillation, profile extraction) must explicitly pass `thinkingEnabled = false`.**

## Thinking cap near the context limit (#2884)

`chooseThinkingPlan` (`ThinkingTokenPlan.kt`) picks one of three choices per pass from the window headroom (`promptFitHeadroom`), the blank-response retry, and the room that a tool turn needs for `load_skill`:

- **ON**: headroom at or above 2,048. Thinking is on, with no budget.
- **CAPPED**: less headroom, but at least 512 (`THINKING_CAP_TOKENS`). A tool turn needs 1,390: the 512 plus the 878 tokens of the compact `load_skill` instructions. The budget is always 512. The initial send carries `ThinkingConfig(true, safeTokenCount(512))` per send (`sendMessageAsync(..., thinkingConfig = ...)`). The conversation is not rebuilt, and a tool continuation carries no thinking config and no `enable_thinking` extra. The `load_skill` result budget of the pass is the headroom less the 512.
- **OFF**: less headroom than that, or a blank-response retry. `generateWithoutThinking(finalRetry = false)`, no rebuild.

**The user's thinking setting** is not part of that choice. While it is off, a CAPPED plan is applied as OFF, and an ON plan does not think because the engine applies the setting.

**Why only 512.** The watchdog cuts a silent thought at 4,608 characters or 100 seconds, and a cut costs a blank retry with a rebuild. A budget of 1,536 tokens is about 4,500 to 6,900 characters, so the cut could come first. 512 is the only budget proven on a phone. The 100 seconds can still come first on a phone that decodes fewer than about 5 tokens a second.

**One decision for the cap and the delimiters.** `thinkingCapState(debugOverride)` in `ThinkingTokenPlan.kt` returns `capped = debugOverride ?: THINKING_CAP_VERIFIED`. The ViewModel applies CAPPED only when `capped` is true. The engine registers the real delimiters only when `capped` is true, and then the system prompt names no `<|think|>` tags. Both read the same function, so they cannot disagree. A test checks the flag and the delimiters for every combination.

**Delimiters.** LiteRT-LM 0.19.1 takes the budget's delimiters from the conversation's first `Channel` (read from the source, not measured). With the cap off, the app registers `Channel("thought", "<|think|>", "<|/think|>")`, which does not match Gemma-4's real thought block (`<|channel>thought` … `<channel|>`). From the source, the native cap therefore never engages with these. Reading the source also suggests thoughts may stay in the KV cache; that is not measured. Tracked in #3033.

**Debug-only switch (never in a release build).** Global settings, read by `LiteRtInferenceEngine` only when `BuildConfig.DEBUG`:

- `pr2884_thinking_cap`: `1` forces the cap and the real delimiters on, `2` forces them off. Unset follows `THINKING_CAP_VERIFIED`.
- `pr2884_thinking_cap_budget = 512`: forces the budget, so a short chat can exercise the cap without a long one.

The delimiters are fixed when the conversation is created. After changing either setting, force-stop the app and reopen it.

The engine logs `thinking_cap budget=… delimiters=real|production thought_chars=…` once per capped pass, with the final thought length (length only, never content).
