# Thinking mode

To turn thinking on, set both:

1. `Channel("thought", "<|think|>", "<|/think|>")` registered in `ConversationConfig.channels` (with the thinking instruction that `buildConversationConfig` appends to the system prompt)
2. `extraContext = mapOf("enable_thinking" to true)` in `sendMessageAsync`

To turn thinking off, build the conversation without the channel and the instruction (`thinkingEnabled = false`). Withholding `enable_thinking` alone does **not** stop chain-of-thought. On Gemma-4 E-4B (S23U, #2419), a send without the flag on a conversation built with thinking still opened a thought block.

The thought does not arrive in `message.channels`: the callbacks have `channels=[]`, and `message.toString()` carries `<|channel>thought\n…<channel|>` as raw text. `ThinkingStreamStateMachine` parses that wrapper out of the stream. With thinking off for the send, it drops the thought without showing it, so a pass can look blank while the model is still thinking.

The blank-response and overflow retries call `generateWithoutThinking(finalRetry = true)`, which installs `chatConfig.copy(thinkingEnabled = false)` for that send. The next normal send rebuilds back (`installedConfigMismatch`). A low-room pass only withholds the flag, so it can still think, and the thinking cuts apply to it.

**Background `generateOnce()` calls (title gen, episodic distillation, profile extraction) must explicitly pass `thinkingEnabled = false`.**
