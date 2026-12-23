# Thinking mode

To turn thinking on, set both:

1. `Channel("thought", "<|think|>", "<|/think|>")` registered in `ConversationConfig.channels` (with the thinking instruction that `buildConversationConfig` appends to the system prompt)
2. `extraContext = mapOf("enable_thinking" to true)` in `sendMessageAsync`

To turn thinking off, build the conversation without the channel and the instruction (`thinkingEnabled = false`). Withholding `enable_thinking` alone does **not** stop chain-of-thought. On Gemma-4 E-4B (S23U, #2419), a send without the flag on a conversation built with thinking still opened a thought block.

The thought does not arrive in `message.channels`: the callbacks have `channels=[]`, and `message.toString()` carries `<|channel>thought\n…<channel|>` as raw text. `ThinkingStreamStateMachine` parses that wrapper out of the stream. With thinking off for the send, it drops the thought without showing it, so a pass can look blank while the model is still thinking.

The blank-response and overflow retries call `generateWithoutThinking(finalRetry = true)`, which installs `chatConfig.copy(thinkingEnabled = false)` for that send. The next normal send rebuilds back (`installedConfigMismatch`). A low-room pass only withholds the flag, so it can still think, and the thinking cuts apply to it.

**Background `generateOnce()` calls (title gen, episodic distillation, profile extraction) must explicitly pass `thinkingEnabled = false`.**

## Thinking cap near the context limit (#2884)

`chooseThinkingPlan` (`ThinkingTokenPlan.kt`) picks one of three choices per pass from the window headroom (`promptFitHeadroom`):

- **ON**: headroom at or above 2,048. Thinking is on, with no budget.
- **CAPPED**: headroom under 2,048 but at least 512. The initial send carries `ThinkingConfig(true, safeTokenCount(budget))` per send (`sendMessageAsync(..., thinkingConfig = ...)`). It does not rebuild the conversation, and a tool continuation carries no config, as on dev.
- **OFF**: headroom under 512, a blank-response retry, or the user's setting is off. `generateWithoutThinking(finalRetry = false)`, no rebuild.

**Production runs CAPPED as OFF** until a phone run proves the cap: `THINKING_CAP_VERIFIED = false` in `ThinkingTokenPlan.kt`. The log line is `thinking_plan choice=CAPPED applied=OFF`. Flip the constant only after the phone check passes (3 of 3 uncapped thoughts clearly over 500 tokens, then 3 of 3 stop near the budget with a full reply, no `watchdog_cut`, no `CONV_REBUILD`).

**Delimiters.** LiteRT-LM 0.19.1 takes the budget's delimiters from the conversation's first `Channel`. Production registers `Channel("thought", "<|think|>", "<|/think|>")`, which do not match Gemma-4's real thought block (`<|channel>thought` … `<channel|>`). Per the 0.19.1 source, the native cap therefore never engages on those delimiters, so the thought is never cut at the budget. The debug-only switch below uses the real ones.

**Debug-only switch (never in a release build).** Global settings, read by `LiteRtInferenceEngine` only when `BuildConfig.DEBUG`:

- `pr2884_thinking_cap = 1`: turns the cap on (`thinkingCapDebugOverride`) and registers `Channel("thought", "<|channel>thought", "<channel|>")`. Thoughts then arrive through `message.channels`.
- `pr2884_thinking_cap_budget = 512`: forces the budget, so a short chat can exercise the cap without a long one.

The engine logs `thinking_cap budget=… thought_chars=…` once per capped pass with the final thought length (length only, never content).
