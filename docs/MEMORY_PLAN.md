# Memory plan

> **Status:** agreed with the owner on 29 December 2026. This is the design to work towards. [SPECIFICATION.md](SPECIFICATION.md) §3 says how memory works today. Where an older issue disagrees with this page, this page wins.

## 1. What memory is for

- Jandal remembers what you told it about yourself and your people, in later chats too.
- When you say something changed, it uses the new fact and still knows the old one.
- It knows whose fact it is, and says so when it doesn't know.
- You can see what it remembers and why, change it, and make it forget.

**Example:** in March you say "my partner's allergic to shellfish". In April, in a new chat, you ask for a dinner for two. Jandal leaves out the shellfish, and doesn't say that you are the one with the allergy.

## 2. The design

```mermaid
flowchart TD
    A["Your messages<br/>kept until their chat is deleted"] -->|"after a chat: the model picks out facts, code checks them"| B["Chat memories<br/>short facts, with date and source"]
    A -->|"remember that ..."| C["Core memories<br/>lasting facts"]
    B -->|"worth keeping?"| S["Suggestions<br/>keep, replace or dismiss"]
    P["Profile, setup, import<br/>you check the list first"] --> C
    S -->|"you tap Keep"| C
    B --> E["A handful of facts that fit the question"]
    C --> E
    C -->|"name, how to answer, your own allergies"| F["Jandal's answer"]
    A -->|"search"| E
    E --> F
```

| Layer | What it holds | Who may change it |
|---|---|---|
| Messages | Everything said. The safety net when the model missed a fact. | You: delete the chat, or "forget". If you archive a chat, Jandal deletes it after 7 days, unless you pick another time, or never, in Chat preferences. |
| Chat memories | Short facts from one chat. | Jandal adds them. Later it may replace one, with undo. They go when their chat is deleted, archived chats included. |
| Core memories | Facts that should last. Your profile is the ones you typed there. | You decide. Jandal only suggests. |

**Labels.** Each fact gets **who** it is about (me, or one short word you used, such as partner, sister or Moss) and a **type**: home, job, person, pet, allergy, food, name or other. A type only groups facts. It never means there can be just one. Phone numbers are not memories: they belong in your contacts.

**People.** A fact about a person can also say who they are to you, in your words: "best friend", "flatmate". Any number of people can share a word. It always starts from you, and Jandal never works out the reverse. "Frankie's wife is Mel" stays a plain fact about Frankie. You pick the contact a person is linked to. This takes over from today's nickname list, which allows one contact per word.

**Two steps at most:** a fact to its message, a fact to the one that replaced it, or a person to their facts. These are plain joins in Room.

**Replacing.** An old fact is replaced only when your own words say something ended ("moved", "left", "not any more"). Code finds facts with the same who and type, and the model answers one question: is this the one that ended? Only a clear yes replaces. Otherwise both stay, so two homes, jobs or partners are fine. Being newer is not enough. A fact with no clear type is "other", and Jandal never replaces it by itself; you still can, from the memory list. A replaced fact is kept, out of normal answers, and can be brought back.

**Finding.** Vectors find similar meaning, words find names, and who and type find facts about one person. Room filters out facts not in use. If nothing is close enough, the model is shown nothing. Your name, how you like answers and your own allergies are always there. Everything else comes only when it fits the question.

**Profile, setup and import** share one path. You write, say or paste something, the model splits it into facts, and you check the list. What you keep becomes core memories, marked with where they came from. The text isn't kept as a second copy. An old profile works as it does now until you have checked its list.

**Limits of the safety net.** Search across chats runs only when Jandal decides to search, or when you ask "what did I say about …". Some messages are left out of the index. Forgetting one fact hides the whole message, with anything else in it ([#3312](https://github.com/NickMonrad/kernel-ai-assistant/issues/3312)).

## 3. Principles

1. Memories come only from your own words, something Jandal said that you confirmed, or a list you checked. Never web pages, email or tool results.
2. Jandal deletes no memory because of its age. Old chat memories are set aside, not removed. The one automatic deletion is a chat you archived: it goes after the time you set, with its chat memories. Core memories stay.
3. Unsure keeps both.
4. You decide about lasting facts. If you didn't ask Jandal to keep something, it asks first. "Remember that …" saves at once.
5. Codes, PINs and passwords are saved only when you ask, and never from an import.
6. Vectors and labels suggest. They never decide on their own.
7. Measured on both phones before it is switched on. Made-up facts, lost facts and forgotten facts that come back must not rise.
8. Small models will miss facts, and won't always replace old ones. Dates, messages and the review list cover for that.

## 4. The steps

Numbers are for one run of the 22 [test chats](testing/memory-eval.md): S23U (E-4B) / S21 (E-2B). **Bold** checks come from an issue or a decision. The others are proposals.

| # | Step | Build, issue | What you get | Check before moving on |
|---|---|---|---|---|
| ✓ | Learn only from you, forget everywhere, keep dates and sources, and the test chats | 14 and 15: [#1823](https://github.com/NickMonrad/kernel-ai-assistant/issues/1823), [#2939](https://github.com/NickMonrad/kernel-ai-assistant/issues/2939), [#1828](https://github.com/NickMonrad/kernel-ai-assistant/issues/1828), [#2875](https://github.com/NickMonrad/kernel-ai-assistant/issues/2875), [#3091](https://github.com/NickMonrad/kernel-ai-assistant/pull/3091) | Forgetting works, and old facts aren't thrown away | Done. Start: 26 of 33 facts stored on both phones |
| 1 | Keep true facts worded another way | 15: [#3307](https://github.com/NickMonrad/kernel-ai-assistant/issues/3307) | Allergies stop going missing | **The dropped sentences are kept, made-up facts don't rise.** Take a new baseline |
| 2 | Ask the test questions through the real chat | 17: [#1813](https://github.com/NickMonrad/kernel-ai-assistant/issues/1813) | Nothing yet. Today we measure what is stored, not what is answered | A first score on both phones: right, out of date, wrong person |
| 3 | Show dates and whose fact it is | 17: [#2942](https://github.com/NickMonrad/kernel-ai-assistant/issues/2942), [#3158](https://github.com/NickMonrad/kernel-ai-assistant/issues/3158) | Jandal can tell old from new, and your allergy stays yours | **After you say something changed, the new fact is used in 9 of 10 runs. 0 of 10 give a fact to the wrong person** |
| 4 | Better instructions, then a second look for missed facts | 17: [#3309](https://github.com/NickMonrad/kernel-ai-assistant/issues/3309) | Fewer missed facts, less small talk | **More facts and less junk than after step 1** |
| 5 | Try the labels, storing nothing | 17: [#1829](https://github.com/NickMonrad/kernel-ai-assistant/issues/1829) | Nothing yet | Who right for 95% and type for 90%, no allergy on the wrong person |
| 6 | Tidy up while Jandal is idle: first only record, then replace chat memories and suggest core ones | 17: [#1829](https://github.com/NickMonrad/kernel-ai-assistant/issues/1829), [#2943](https://github.com/NickMonrad/kernel-ai-assistant/issues/2943) | The old home stops coming up | **No true fact replaced**, second homes, jobs and partners included. At least 2 of 3 replaced when you said it ended |
| 7 | Your memory list, with undo, "why do you know this?" and "remember that" | 17: [#1830](https://github.com/NickMonrad/kernel-ai-assistant/issues/1830), [#1824](https://github.com/NickMonrad/kernel-ai-assistant/issues/1824) | You see and control all of it | **Every change can be undone** |
| 8 | Word search, cut-offs, and finding old facts | 17: [#1818](https://github.com/NickMonrad/kernel-ai-assistant/issues/1818), [#3087](https://github.com/NickMonrad/kernel-ai-assistant/issues/3087) | A name you said once is found | More right answers, no more wrong facts |
| 9 | People and contacts in one list | 17: [#3316](https://github.com/NickMonrad/kernel-ai-assistant/issues/3316) | "Ring my best friend" and "what does my best friend like?" use the same person | Saved nicknames still work. Two matches always ask |
| 10 | Your profile becomes core memories | 17: [#1831](https://github.com/NickMonrad/kernel-ai-assistant/issues/1831) | One place for facts about you | **Same questions both ways: answers as good as with the whole profile in the chat** |
| 11 | Setup uses the same path | 17: [#2014](https://github.com/NickMonrad/kernel-ai-assistant/issues/2014) | Jandal knows the basics from the first day | Every question can be skipped. Nothing is saved before you check the list |
| 12 | Import from another assistant | 17: [#3317](https://github.com/NickMonrad/kernel-ai-assistant/issues/3317) | You don't start from nothing | A made-up 40-line list comes in with no wrong person. Orders and codes in it are ignored |
| 13 | The meal planner uses saved allergies and code checks the recipes | 25: [#3314](https://github.com/NickMonrad/kernel-ai-assistant/issues/3314) | It asks "is that still right?", then sticks to it | **A recipe with a food you avoid is made again before you see it** |

- Step 8 needs only step 2, so it can run beside steps 3 to 7. Three parts wait: search by who and type for the labels, and ranking by mentions and "where did I live before?" for step 6.
- **If step 5 fails,** the labels the model would add are left out. Tidying then only suggests, and steps 9 to 13 need another look (11 and 12 because they build on 10).
- **Database:** one small migration after step 5 passes: three empty columns on both memory tables (who, type, who they are to you), and tables for undo and suggestions. It rebuilds no vectors.
- **Beside these steps:** asking and forgetting get better ([#3084](https://github.com/NickMonrad/kernel-ai-assistant/issues/3084) and [#3114](https://github.com/NickMonrad/kernel-ai-assistant/issues/3114) in Build 16, [#3312](https://github.com/NickMonrad/kernel-ai-assistant/issues/3312) in Build 17). Backup and restore ([#1532](https://github.com/NickMonrad/kernel-ai-assistant/issues/1532)) comes first in Build 17. Later come temporary chats and encryption ([#1814](https://github.com/NickMonrad/kernel-ai-assistant/issues/1814), [#1816](https://github.com/NickMonrad/kernel-ai-assistant/issues/1816)). The word index is one more copy of your words, so forgetting, backup and encryption must cover it.

## 5. What we won't build

- **Summaries inside a chat, or endless chats:** Jandal found the planted facts in 40-message chats without them ([#1594](https://github.com/NickMonrad/kernel-ai-assistant/issues/1594)).
- **A graph database, records for people and things, or links between two other people:** too much for one phone ([#419](https://github.com/NickMonrad/kernel-ai-assistant/issues/419)).
- **More than two or three steps between facts:** each wrong label makes the next step wrong too.
- **Fast approximate vector search (ANN):** one person's data is small. *Estimate:* 700 memories take about 2 MB. Look again if search alone passes 0.2 s on the S21.
- **A separate model for memory:** only if the tests show a clear gain ([#1813](https://github.com/NickMonrad/kernel-ai-assistant/issues/1813)).
- **A cache of old answers:** it could bring back forgotten facts ([#49](https://github.com/NickMonrad/kernel-ai-assistant/issues/49)).

## 6. Decisions

**29 December 2026**

- The profile becomes core memories, and is no longer added whole to every chat. Setup and import use the same path.
- Jandal asks before it keeps something you didn't ask it to keep.
- The labels are tested first, and added only if they are right often enough.
- Nothing is limited to one. An old fact is replaced only when you say it ended.
- Relationships start from you, and a person can be linked to a contact.
- The recipe check stays with the meal planner work in Build 25.
- No summaries inside a chat, and no graph database.

**22 December 2026**

- Tidying runs while Jandal is idle. Overnight is only for catching up, and only if [#2943](https://github.com/NickMonrad/kernel-ai-assistant/issues/2943) shows it works.
- Core memories always ask. Home, job, family, pets and allergies are suggested straight away, anything else after you mention it in two separate chats.
- A mention counts when you say the fact again, never when Jandal looks it up.
