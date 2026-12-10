---
status: accepted
date: 2026-04-13
decided-by: owner (#220, PR #221); runtime adopted in PR #5 (8 Apr 2026)
---

# Gemma-4 E4B/E2B is the one resident language model, on the GPU through LiteRT-LM

Chat and tool calling use Gemma-4 E4B (E2B on smaller devices), run on the GPU through Google's LiteRT-LM. The
model loads once and stays loaded, so a request doesn't pay to load the model again. LiteRT-LM was adopted when
the app started (PR #5). No runtime comparison was recorded at that time. The
"resident agent" shape came on 13 Apr (#220, PR #221), after a second GPU model caused out-of-memory kills (see
[ADR-0008](0008-drop-functiongemma.md)). E4B measured 2.37 s to first token at a 4,000-token prompt on the S23U
(#219).

## Considered options (later bake-offs, which kept this decision)

- **llama.cpp (CPU):** prefill at 4K+ tokens was not interactive (#1725). #702 (19 Oct) kept "LiteRT-LM as the
  production chat/tool default".
- **Other models:** on 1 Nov the owner scoped #691 as a research bake-off, with "No v0.1 change, no production model
  swap" and E4B named as the capability bottleneck. #691 is still open, so this is not a final verdict on the model.
- **LFM3 on ExecuTorch (CPU, 8K context):** an open spike (#1755). It must reuse
  [ADR-0001](0001-executorch-shared-runtime.md)'s runtime, and it doesn't commit the app to a third inference stack.
- **Dedicated GPU-only model packages:** rejected in #1451. E4B lost literal details over several turns, and E2B
  failed to reload under memory pressure.

## Consequences

- "Resident" holds in normal use only. The engine is released on critical memory pressure or in the background
  (`KernelAIApplication.onTrimMemory`, #557, #609), so a cold start can still happen.
- Token counts go through `safeTokenCount()` to avoid GPU alignment faults (PR #221).
- Until #1703 each turn re-sent the conversation as a prompt, so app-visible time to first token was 34–104 s
  against 5.6–9 s for the engine itself (#1618). Since #1703 the conversation is re-sent only after a reset, and
  the replay is sized to the reset trigger. The prompt size at a reset is the cost to watch.
- Model files: E4B about 3.7 GB, E2B about 2.6 GB (`KernelModel.approxSizeBytes`).

## References

PR #5, #6, #18, #219, #220, PR #221, #557, #609, #691, #702, #1451, #1618, #1725, #1755; spec §1–2.5 in
[`../SPECIFICATION.md`](../SPECIFICATION.md).
