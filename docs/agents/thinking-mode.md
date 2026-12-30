# Thinking mode

To turn thinking on, set both:

1. `Channel("thought", "<|think|>", "<|/think|>")` registered in `ConversationConfig.channels` (with the thinking instruction that `buildConversationConfig` appends to the system prompt)
2. `extraContext = mapOf("enable_thinking" to true)` in `sendMessageAsync`

To turn thinking off, build the conversation without the channel and the instruction (`thinkingEnabled = false`). Withholding `enable_thinking` alone does **not** stop chain-of-thought. On Gemma-4 E-4B (S23U, #2419), a send without the flag on a conversation built with thinking still opened a thought block.

The thought does not arrive in `message.channels`: the callbacks have `channels=[]`, and `message.toString()` carries `<|channel>thought\n…<channel|>` as raw text. `ThinkingStreamStateMachine` parses that wrapper out of the stream. With thinking off for the send, it drops the thought without showing it, so a pass can look blank while the model is still thinking.

The blank-response and overflow retries call `generateWithoutThinking(finalRetry = true)`, which installs `chatConfig.copy(thinkingEnabled = false)` for that send. The next normal send rebuilds back (`installedConfigMismatch`). A low-room pass only withholds the flag, so it can still think, and the thinking cuts apply to it.

**Background `generateOnce()` calls (title gen, episodic distillation, profile extraction) must explicitly pass `thinkingEnabled = false`.**

## Thinking cap near the context limit (#2884)

**Status, 29 Dec 2026: the cap stays off.** Owner decision; #2884 is closed as not planned. In 40-message chats on the S23U the cap did not improve recall, and the first word on thinking turns came after 31 to 41 s instead of 16 to 17 s. Release builds never apply it. The code below is still in the app, for device tests only.

`chooseThinkingPlan` (`ThinkingTokenPlan.kt`) picks one of three choices per pass from the window headroom (`promptFitHeadroom`) and the blank-response retry only. The user's thinking setting is not an input: the engine applies it, as on dev.

- **ON**: headroom at or above 2,048. Thinking is on, with no budget.
- **CAPPED**: headroom under 2,048 but at least 512. The initial send carries `ThinkingConfig(true, safeTokenCount(budget))` per send (`sendMessageAsync(..., thinkingConfig = ...)`). The conversation is not rebuilt, and a tool continuation carries no thinking config and no `enable_thinking` extra, as on dev.
- **OFF**: headroom under 512, a blank-response retry, or the user's setting is off. `generateWithoutThinking(finalRetry = false)`, no rebuild.

**One decision for the cap and the delimiters.** `thinkingCapState(debugOverride)` in `ThinkingTokenPlan.kt` returns `capped = THINKING_CAP_VERIFIED || debugOverride`. The ViewModel applies CAPPED only when `capped` is true. The engine registers the real delimiters only when `capped` is true. Both read the same function, so they cannot disagree. A test checks the flag and the delimiters for every combination.

**Production runs CAPPED as OFF.** `THINKING_CAP_VERIFIED = false`. The log line is `thinking_plan choice=CAPPED applied=OFF`. Flipping the constant would turn on the cap and the real delimiters together. Don't flip it: the owner decided on 29 Dec 2026 that the cap stays off (#2884).

**Delimiters.** LiteRT-LM 0.19.1 takes the budget's delimiters from the conversation's first `Channel` (read from the source, not measured). Production registers `Channel("thought", "<|think|>", "<|/think|>")`, which do not match Gemma-4's real thought block (`<|channel>thought` … `<channel|>`). From the source, the native cap therefore never engages on production. Reading the source also suggests thoughts may stay in the KV cache; that is not measured. Tracked in #3033.

**Debug-only switch (never in a release build).** Global settings, read by `LiteRtInferenceEngine` only when `BuildConfig.DEBUG`:

- `pr2884_thinking_cap = 1`: turns the cap on, and so the real delimiters.
- `pr2884_thinking_cap_budget = 512`: forces the budget, so a short chat can exercise the cap without a long one.

The delimiters are fixed when the conversation is created. After changing either setting, force-stop the app and reopen it.

The engine logs `thinking_cap budget=… delimiters=real|production thought_chars=…` once per capped pass, with the final thought length (length only, never content).
