---
status: accepted
date: 2026-11-21
decided-by: owner (recorded in #2007, decisions 1 and 2)
---

# asr4all STT runs on ExecuTorch INT8 through one shared `:core:executorch` runtime

asr4all, the new default offline speech input (#1977), runs on ExecuTorch 1.5.1 with FUTO's XNNPACK INT8 exports,
not on the ONNX Runtime FP32 engine built first (#1978, PR #1987). In the #1988 retest on the S23U and S21,
ExecuTorch matched ONNX on word error rate. It also used 34–57% less memory, computed 1.2–3× faster and loaded
1.4–5× faster, and tuning ONNX Runtime recovered only 1.04–1.27× of throughput. ExecuTorch is integrated exactly
once, in `:core:executorch`. Every ExecuTorch consumer, including the LLM spike (#1755), goes through that module.
Nothing may add a second ExecuTorch artifact or version.

## Considered options

- **ONNX Runtime FP32 for asr4all (#1978 / PR #1987).** It was already in the app and was built and reviewed first.
  The #1988 retest showed it was slower and used more memory at the same accuracy. PR #1987 was closed unmerged.
- **ONNX Runtime, tuned.** It closed little of the speed gap and raised peak memory to 1.58–1.80× of the shipped
  configuration (#1988 §3.1).
- **FUTO's transcribe.cpp as the runtime.** Ruled out in #1977 before the comparison because its licence was not
  confirmed (owner, 29 Nov 2026). The same check still gates porting its vocabulary biasing (#1983).
- **Separate ExecuTorch copies per feature** (one for STT, one for the LLM). Rejected. ExecuTorch has one XNNPACK
  thread pool per process, and changing its size while another model is open is a use-after-free, so two owners
  cannot coordinate safely. Two copies would also double the APK cost of about 9 MB of native libraries per ABI.

## Consequences

- ONNX Runtime stays for now. openWakeWord, Inflect TTS and sherpa-onnx (Piper, Kokoro, Whisper tiny.en and the
  other sherpa STT engines) all depend on it. Whether to keep it overall is a separate, pending owner decision
  (#2007). The app ships two neural runtimes side by side. They share only `libc++_shared.so`.
- Every ExecuTorch consumer must agree on one thread count while any model is open. The 1.5.1 `LlmModule` forces
  (performant cores − 1), so STT must use that count or close its models before an LLM loads.
- ExecuTorch 1.5.1 can abort or hang the process on bad input instead of throwing. Consumers validate files and
  tensor shapes in Kotlin before native code, and check each model's SHA-256 before loading it.
- The 1.5.1 arm64 library needs Armv8.2 or later, so ExecuTorch features do not run on Armv8.0 CPUs.
- Play downloads grow by about 3.4 MB (arm64) and universal APKs by about 21.6 MB. The x86_64 packaging choice is
  still open.

## References

- How the module works, its constraints and the packaging rules: [`../architecture/executorch-runtime.md`](../architecture/executorch-runtime.md)
- Benchmark evidence: [`../evidence/1988/README.md`](../evidence/1988/README.md) (PR #2002)
- Decision record and ordered plan: #2007. Epic: #1977. Module: #2003. Clean-room engine: #2004. LLM spike: #1755.
