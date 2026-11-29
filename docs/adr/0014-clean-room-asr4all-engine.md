---
status: accepted
date: 2026-11-21
decided-by: owner (#2007 decision 3; #1999 option 2); engine merged in PR #2011
---

# The asr4all speech engine is a clean-room implementation

The asr4all model weights carry the FUTO Model Weights License (Restricted Use) 1.0. That covers the weights,
not FUTO's Python reference drivers (`onnx/asr4all_onnx.py`, `executorch/asr4all_executorch.py`), and no licence
was found for those (#1999). FUTO's app, `futo-org/voice-input`, is under the non-commercial FUTO Source First
licence (#1977). The first engine (PR #1987) ported the ONNX driver. Rather than ship code with no clear licence,
the owner chose a clean-room implementation for the ExecuTorch engine (#2004).

How clean-room was enforced ([`../evidence/2004/CLEANROOM.md`](../evidence/2004/CLEANROOM.md)):

- A fresh implementer with no prior asr4all context, working from an explicit list of allowed inputs: the model
  card, config, preprocessor and tokenizer files, benchmarks, and the `.pte` treated as a black box. Model
  revisions were pinned.
- A forbidden list: FUTO's scripts, `futo-org/voice-input`, transcribe.cpp, PR #1987, PR #2002, #1988 and others.
- A separate verifier agent checked parity. Round 1 failed (125 of 168 finals matched). After fixes, round 2
  matched all 504 final texts, with three partials differing. The owner accepted it on 21 Nov (PR #2011).

## Consequences

- Nothing from FUTO's driver code may be copied into the engine. Changes keep to the same rule, and the parity
  record is in [`../VOICE_MODEL_ATTRIBUTION.md`](../VOICE_MODEL_ATTRIBUTION.md).
- Porting transcribe.cpp's vocabulary biasing (#1983) was stopped on 22 Nov. transcribe.cpp is MIT, and it has no
  asr4all biasing code to port (#1983 closing comment, 22 Nov).
- The runtime choice is [ADR-0001](0001-executorch-shared-runtime.md).

## References

#1977, #1999, #2004, PR #2011, #2007, PR #1987 (closed unmerged), #1983.
