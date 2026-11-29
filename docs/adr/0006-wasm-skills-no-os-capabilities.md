---
status: accepted (not yet built)
date: 2026-04-08
decided-by: owner, in the original architecture (commit f0c94ca00)
---

# Community skills get no OS capabilities: only explicit, domain-scoped Kotlin host bridges

Third-party ("community") skills will run as WebAssembly modules in a sandbox. A module receives no Android or OS
capability directly. Everything it can do goes through an explicit Kotlin host function the app defines. Network
access is per domain against an allowlist. There is never a generic `fetch()`. Every skill declares a
`SkillSchema` before its logic is written. This rule binds any future skill runtime, whichever engine is chosen.

**Not built yet.** `:core:wasm` is a placeholder, and the Chicory dependency is commented out. The work is
Phase 5 (#706, store #29). The skills that ship today are native Kotlin, plus JS skills in a WebView
(`run_js`), which this ADR does not cover.

**The runtime engine is not decided by this ADR.** The original plan names Chicory, a pure-JVM interpreter. It
replaced Extism in an early planning commit (`b11e2b3c2`), and no reason for that switch was recorded. #232 notes
Chicory is safe and easy to bridge from Kotlin, but slower than JIT engines (Wasmtime, Wasmer) that need NDK
bindings. The owner asked for a fresh options analysis before committing to an engine (29 Nov 2026, #2244). Record that
choice in a new ADR.

## Consequences

- Sideloaded skills require an import-section audit and an explicit "Accept risk" dialog (spec §5).
- Limits in the current design: 5 s timeout, 16 MB memory, 1 MB output (spec §4.4). None is measured yet. #232
  flags the timeout for heavy parsing.
- An R8 keep rule for Chicory already exists (`app/proguard-rules.pro`, audit #2008). Revisit it with the engine
  choice.

## References

Commits `f0c94ca00`, `b11e2b3c2`; #29, #232, #706, #2008; spec §4.4 and §5 in
[`../SPECIFICATION.md`](../SPECIFICATION.md); `.docs/agents/decision-heuristics.md` (Wasm section).
