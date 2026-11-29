---
status: accepted
date: 2026-11-13
decided-by: owner, design-review comment on #706 (13 Nov 2026)
---

# Extensions use MCP, bundled JS skills and prompt-only skills; Wasm is deferred

The 13 Nov 2026 design review deferred the Wasm skill store (#706). Its extension strategy is:

- **MCP** for outside integrations (#944; Home Assistant via #311).
- **Hardened bundled JS skills** with capability manifests, enforced by #1811, for built-ins.
- **Prompt-only custom skills** (#177) for user customisation.

Wasm is to be revisited when there is a concrete need for third-party code that MCP and JS cannot meet. When it is,
the capability rule in [ADR-0006](0006-wasm-skills-no-os-capabilities.md) binds that runtime. #2244 is the
extension-strategy options paper.

## Consequences

- Docs that describe `core/wasm` as implemented are wrong. The review asked for a small docs PR to fix
  `.docs/agents/repo-map.md`, `.omp/AGENTS.md` and `docs/SPECIFICATION.md`.

## References

#706 (13 Nov 2026 comment), #944, #311, #177, #1811, #2244, #29, #232; [ADR-0006](0006-wasm-skills-no-os-capabilities.md).
