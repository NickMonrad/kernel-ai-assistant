# Quality Rules

Load this when writing or fixing code, router work especially. These rules stop the repeats seen in #2699, #2701 and #2697: #2699 and #2701 took four to five review rounds each, and #2697 failed CI in tests the author never ran.

## Positive checks, not exclusion lists

- Define what a thing IS, not what it is NOT.
  - Good: a food word or a quantity; a contact-like recipient; a subject followed by a verb.
  - Bad: "any word that is not on this list".
- #2699 (grocery check) and #2701 (recipient check) failed this way. Exclusion lists miss the next name, food or phrase.

## Test the pattern, not the examples

- The issue's example phrases are not enough. Before you open the PR, probe fresh names and wordings that the issue did not list.
- Probe the cases that must NOT match, as well as the ones that must.

## Standard probes for router work

Run these before you open the PR, and again before each push that changes a pattern:

- lower-case names (voice transcripts are often all lower case; Sherpa lowercases everything);
- polite wrappers ("if you can", "please", "could you");
- adverbs and settings words that look like names ("text reminders on");
- NZ names;
- phone numbers;
- a framed payload never runs its command (a quoted, reported or hypothetical phrase, such as "if Sarah calls please cancel the alarm", must not run "cancel the alarm").

Report the probe results in the PR body: each probe, the phrases tried, and whether each matched.

## When you loosen a rule, test what it now over-matches

- Re-run every earlier review round's probes before you push a fix.
- #2701's "please anywhere" fix let "if Sarah calls please cancel the alarm" run. The fix broke an earlier round's rule: a framed conditional never runs its command.

## Run every module the behaviour reaches

- Do not stop at the module you edited.
- Grep the tests for the phrase, intent or function you changed, and run the modules that hold those tests. Example: a reminder slot change means running `:feature:chat`'s `ActionsViewModelTest`.
- Before you claim "passes locally", run the tests on the exact commit you pushed. `git rev-parse HEAD` must match the PR head.

## Merge the PR base before you push

- The router golden gate compares against the PR base (`dev`, or `main` for a hotfix). A branch that is behind fails on rows it never touched.
- Merge `origin/dev` (or `origin/main` for a hotfix) into the branch, then run the gate, then push.

## Owner decisions need a source

- An owner decision must link to its source: an issue comment, or a board thread recorded on the issue.
- Never invent a ruling or a quote.
- If no ruling exists, take the safe default and list it under open questions in the PR body.

## Speed

- Work in the foreground.
- If a choice is unclear after a short look, take the safe option, note it in the PR body, and move on.

## Logging (#3000)

- Never log other people's details (contact names, numbers, emails, nicknames) in release code: log a count or outcome such as "Contact resolved: 1 match".
- Never put a name, number or address in an exception message either: log the exception class only.
- Own content (chats, memories, places, transcripts) may be logged only where `DiagnosticLogPersonalContentTest` covers it: add the new format there with made-up content, and extend `DiagnosticLogRedactor` if it gets through.
- Debug-only detail goes behind `DebugVerboseLog.active()`.
