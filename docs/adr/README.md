# Architecture decision records

An ADR records that a decision was made and why. Specs say how the system behaves now; an ADR says why it is
shaped that way, so nobody "fixes" a deliberate choice or re-proposes an alternative that was already rejected.

## When to write one

Write an ADR only when all three are true:

1. **Hard to reverse.** Changing your mind later costs real work (a runtime, a storage format, a licence position).
2. **Surprising without context.** A reader of the code would ask "why did they do it this way?"
3. **A real trade-off.** There were genuine alternatives, and one was picked for specific reasons.

If any is missing, skip the ADR. Behaviour contracts go in the specs listed in [`../SPEC_INDEX.md`](../SPEC_INDEX.md),
and work tracking stays in GitHub issues. An ADR links to the issue, PR and evidence that support it; it does not
copy them.

## Format

File name: `NNNN-short-slug.md`, numbered from the highest existing number plus one. Numbers are never reused.

```md
---
status: accepted            # proposed | accepted | deprecated | superseded by ADR-NNNN
date: YYYY-MM-DD            # the day the decision was made, not the day it was written up
decided-by: owner           # or the PR / issue where it was agreed
---

# {Short title of the decision}

{1–3 sentences: the context, what was decided, and why.}

## Considered options        <!-- optional: only when the rejected options are worth remembering -->

## Consequences              <!-- optional: only for non-obvious downstream effects -->

## References                <!-- issues, PRs, evidence, the spec section that implements it -->
```

An ADR can be one paragraph. Do not edit an accepted ADR's decision. To change it, write a new ADR and set the old
one's status to `superseded by ADR-NNNN`. Fixing typos and adding references is fine.

## Index

| ADR | Decision | Status |
|---|---|---|
| [0001](0001-executorch-shared-runtime.md) | asr4all STT runs on ExecuTorch INT8 through one shared `:core:executorch` runtime | accepted |
