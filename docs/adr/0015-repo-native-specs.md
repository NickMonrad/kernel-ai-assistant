---
status: accepted
date: 2026-06-29
decided-by: owner (PR #1334, refs #1333)
---

# Specs stay as repo-native Markdown with an authority index, not OpenSpec

The repo had useful specs, guides, review gates and research documents, but nothing said which were binding.
Agents and reviewers could not tell a contract from a draft. PR #1334 added
[`../SPEC_INDEX.md`](../SPEC_INDEX.md). It sorts documents by authority (authoritative spec, subsystem spec,
operational guide, review gate, research draft, evidence schema) and sets the rule that a PR changing a contract
updates its spec in the same PR. Migrating to OpenSpec-style change folders was considered and deliberately not
done: the lighter, repo-native approach was tried first, to be revisited "only if this lightweight process does
not reduce agent drift enough".

## Consequences

- GitHub issues track work and discussion. Specs hold durable contracts. ADRs (this log, added 29 Nov 2026) hold
  the reasons behind hard-to-reverse choices.
- Drift is caught by review, not tooling. A currency pass on 29 Nov 2026 found the main spec several months
  behind in places, which is evidence for the revisit condition above.

## References

PR #1334, #1333; [`../SPEC_INDEX.md`](../SPEC_INDEX.md) ("OpenSpec note").
