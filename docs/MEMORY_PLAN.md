# Memory plan

> **Status:** draft, 29 December 2026, for the owner's review. This is the design to work towards. [SPECIFICATION.md](SPECIFICATION.md) §3 says how memory works today. Where an older issue disagrees with this page, this page wins once it is merged.

## 1. What memory is for

- Jandal remembers what you told it about yourself and your people, in later chats too.
- When something changes, it uses the new fact and still knows the old one.
- It knows whose fact it is, and says so when it doesn't know.
- You can see what it remembers and why, change it, and make it forget.

**Example:** in March you say "my partner's allergic to shellfish". In May, in a new chat, you ask for a dinner for two. Jandal leaves out the shellfish, and doesn't say that you are the one with the allergy.

## 2. The design

```mermaid
flowchart TD
    A["Your messages<br/>kept until you delete the chat"] -->|"after a chat: the model picks out facts, code checks them"| B["Chat memories<br/>short facts, linked to their messages"]
    A -->|"remember that ..."| C["Core memories<br/>lasting facts"]
    B -->|"Jandal suggests, you accept"| C
    C -->|"name, home, job"| D["Profile<br/>always in the prompt"]
    B --> E["The few facts that fit the question"]
    C --> E
    A -->|"search"| E
    D --> F["Jandal's answer"]
    E --> F
```

| Layer | What it holds | Who may change it |
|---|---|---|
| Messages | Everything said. The safety net when the model missed a fact. | Only you: delete the chat, or "forget". |
| Chat memories | Short facts from one chat. | Jandal adds them. Later it may replace one, with undo. They go when the chat is deleted. |
| Core memories | Facts that should last. | You decide. Jandal only suggests. |
| Profile | The few facts every answer needs, and how you like to be spoken to. | You decide. Jandal only suggests. |

- **Two labels per fact** (proposed): **who** it is about (me, partner, sister, Moss) and its **type** from one short, fixed list. They pick which facts to compare and to look up. The text stays the fact.
- **Two steps at most:** a fact to the message it came from, a fact to the one that replaced it, or a person to their facts. These are plain joins in Room.
- **Replacing:** code picks the pair by who and type, and only for facts with one answer (home, job, relationship, phone). The model answers one question: is the old one no longer true? Only a clear yes replaces. The old fact stays, dated and out of normal answers.
- **Finding:** vectors find similar meaning, words find names. Room keeps only facts in use. The model sees a handful of dated lines.

**Limits of the safety net.** Search across chats runs only when Jandal decides to search, or when you ask "what did I say about …". Some messages are left out of the index. Forgetting one fact hides the whole message, with anything else in it.

## 3. Principles

1. Only your own words become memories, or something Jandal said that you confirmed. Never web pages, email or tool results.
2. Nothing is deleted unless you do it. Old chat memories are archived, not removed.
3. Unsure keeps both.
4. You decide about core memories and the profile.
5. Codes, PINs and passwords are saved only when you ask.
6. Vectors and labels suggest. They never decide on their own.
7. Measured on both phones before it is switched on. Made-up facts, lost facts and forgotten facts that come back must not rise.
8. Small models will miss facts, and won't always replace old ones. Dates, messages and the review list cover for that.

## 4. The steps

Numbers are for one run of the 22 [test chats](testing/memory-eval.md): S23U (E-4B) / S21 (E-2B). **Bold** targets come from an issue or decision. The others are proposals.

| # | Step | Build, issue | What you get | Before the next step starts |
|---|---|---|---|---|
| ✓ | Learn only from you; forget everywhere; archive, don't delete; status, dates and sources on each memory; search inside a long chat; the test chats | 14 and 15: [#1823](https://github.com/NickMonrad/kernel-ai-assistant/issues/1823), [#2939](https://github.com/NickMonrad/kernel-ai-assistant/issues/2939), [#1828](https://github.com/NickMonrad/kernel-ai-assistant/issues/1828) (storage part), [#2875](https://github.com/NickMonrad/kernel-ai-assistant/issues/2875), [#1813](https://github.com/NickMonrad/kernel-ai-assistant/issues/1813) (first part) | Forgetting works, and old facts aren't thrown away | Done. Start: 26 of 33 facts stored on both phones |
| 1 | Keep true facts worded another way | 15: [#3307](https://github.com/NickMonrad/kernel-ai-assistant/issues/3307) | Allergies stop going missing | **The five sentences in the issue are kept, made-up facts don't rise.** Take a new baseline |
| 2 | Ask the test questions through the real chat | 15: [#1813](https://github.com/NickMonrad/kernel-ai-assistant/issues/1813) | Nothing yet. Today we measure what is stored, not what is answered | Right, out-of-date and wrong-person answers counted on both phones |
| 3 | Show dates and whose fact it is | 17: [#2942](https://github.com/NickMonrad/kernel-ai-assistant/issues/2942), [#3158](https://github.com/NickMonrad/kernel-ai-assistant/issues/3158) | The newest fact is used, and your allergy isn't given to someone else | **Newest fact used in 90% of runs. 0 of 10 runs give a fact to the wrong person** |
| 4 | Better instructions, then a second look at statements that no memory comes close to | 17: [#3309](https://github.com/NickMonrad/kernel-ai-assistant/issues/3309) | Fewer missed facts, less small talk | **More facts than the step 1 baseline, unwanted ones below 4 / 8**. The second look ships only if it adds more facts than junk |
| 5 | Try the two labels in the test app, storing nothing | 17: [#1829](https://github.com/NickMonrad/kernel-ai-assistant/issues/1829) | Nothing yet | Who right for 95% and type for 90%, and no allergy on the wrong person |
| 6 | Tidy up while Jandal is idle: first only record, then replace chat memories with undo, and suggest core memories in a short list | 17: [#1829](https://github.com/NickMonrad/kernel-ai-assistant/issues/1829), [#2943](https://github.com/NickMonrad/kernel-ai-assistant/issues/2943) | The old home stops coming up. A repeated fact is stored once | **No true fact replaced** (0 today). At least 2 of the 3 old homes and jobs replaced |
| 7 | See and undo: review list, "why do you know this?", clear profile, "remember that" | 17: [#1830](https://github.com/NickMonrad/kernel-ai-assistant/issues/1830), [#1831](https://github.com/NickMonrad/kernel-ai-assistant/issues/1831), [#2014](https://github.com/NickMonrad/kernel-ai-assistant/issues/2014), [#1824](https://github.com/NickMonrad/kernel-ai-assistant/issues/1824) | You see and control all of it | Every change can be undone. Step 2 answers no worse |
| 8 | Better search: exact repeats, cut-offs, word search, dates, archived and replaced facts | 17: [#1818](https://github.com/NickMonrad/kernel-ai-assistant/issues/1818), [#3087](https://github.com/NickMonrad/kernel-ai-assistant/issues/3087) | A name you said once is found | Each part: more right answers, no more wrong facts shown |

- Step 8 needs only step 2, so it can run beside steps 3 to 7. Its ranking by mentions waits for step 6.
- If step 5 fails, Jandal uses only labels you set or accept, and tidying stays with suggestions.
- Asking and forgetting get better on their own track in Build 16: [#3084](https://github.com/NickMonrad/kernel-ai-assistant/issues/3084) and [#3114](https://github.com/NickMonrad/kernel-ai-assistant/issues/3114).
- **Later:** a safe copy in Build 20 ([#1532](https://github.com/NickMonrad/kernel-ai-assistant/issues/1532)), temporary chats and encryption in Build 24 ([#1814](https://github.com/NickMonrad/kernel-ai-assistant/issues/1814), [#1816](https://github.com/NickMonrad/kernel-ai-assistant/issues/1816)). The word index is one more copy of your words, so forgetting, backup and encryption must cover it.
- **Database:** the labels need one more small migration, because [#1828](https://github.com/NickMonrad/kernel-ai-assistant/issues/1828) left the fact type out: two empty columns on both memory tables, with the undo and suggestion tables. It comes after step 5 passes, and rebuilds no vectors.

## 5. What we won't build

- **Summaries inside a chat, or endless chats:** Jandal found the planted facts in long chats without them ([#1594](https://github.com/NickMonrad/kernel-ai-assistant/issues/1594)).
- **A graph database, or records for people and things:** too much computing and memory for one phone ([#419](https://github.com/NickMonrad/kernel-ai-assistant/issues/419)).
- **More than two or three steps between facts:** each wrong label makes the next step wrong too.
- **Automatic deletion, or silent changes to core memories and the profile:** you decide.
- **Fast approximate vector search (ANN):** one person's data is small. *Estimate:* a vector is 3 KB, so 700 memories take about 2 MB. 40 messages a day take about 45 MB a year. Checked only as a size, not timed on a phone. Look again if search alone passes 0.2 s on the S21.
- **A separate model for memory:** only if the tests show a clear gain ([#1813](https://github.com/NickMonrad/kernel-ai-assistant/issues/1813)).
- **A cache of old answers:** it could bring back forgotten or out-of-date facts ([#49](https://github.com/NickMonrad/kernel-ai-assistant/issues/49)).

## 6. Open decisions

1. **Keep your name, home and job in one place?** Today the profile and core memories can both hold your home, and disagree. *Recommendation: yes.* The profile screen shows and edits the same saved facts, so there is one value, one history and one "forget". This changes how [#1831](https://github.com/NickMonrad/kernel-ai-assistant/issues/1831) stores it, not what you see.
2. **When the chat model saves something you didn't ask it to keep, should it ask first?** Today it goes straight into core memories. *Recommendation: yes.* Keep it as a chat memory and suggest it.
3. **Go ahead with the two labels?** *Recommendation: yes, in two stages.* Measure first (step 5), and change the database only if the labels are right often enough.
