# save_memory routing

Do not add patterns without checking.

| Input | Tier | Reason |
|-------|------|--------|
| `save/store/keep [to/in memory [that] \| that] <content>` | **Tier 2** | Direct intercept |
| `save/store/keep this/it …` | **Tier 3** | Anaphoric — needs LLM context |
| `remember [that] <content>` — not starting with this/that/it | **Tier 2** | Direct intercept; first-person normalised by `normaliseSaveContent()` |
| `remember that this/that/it …` | **Tier 3** | True anaphoric — needs LLM context |

`normaliseSaveContent()` handles full first-person conjugation: `I'm`/`I am` → `Name is`, `I have` → `Name has`, `I prefer/like/…` → conjugated third-person, bare `I` → `Name` (catch-all), `my` → `Name's`. Applied on both Tier 2 and Tier 3 code paths.

Text that the model writes (Tier 3) is saved only when the user's own messages in this chat support it, with Jandal's previous reply added after "yes, remember that" (`SavedMemoryGrounding`, #2452). A person or pet that only an older memory names is refused. Tier 2 saves are not checked.

Codes, PINs, passwords, card and ID numbers are saved only when the user asks for it, in the same message, right after it, or later by name (`UnaskedSecrets`, #2981). They are taken out of what the model saves, of chat summaries (`SummaryFilter`) and of the intro reply for the profile. The rest of the text stays. "My X is Y" does not route to `save_memory` when X is one of these; the message goes to the model. `KeepRequest` reads whether the words ask: a clear request counts whatever follows it, and it must be about that code, by name, by value or by "that". A sentence that only shares the value (a birth year, a street number) stays.

When the user asks to keep something ("my sister is allergic to nuts, keep that in mind") and the model called no action and no save, the chat saves the user's own statement at the end of the turn (`AskedFact`, `SaveMemorySkill.saveAsked`, #3135). It goes through the same checks as the model's call. The statement needs its own subject: "I", "we", "my sister", a name or a thing ("the bins go out on Tuesday"). "She", "he", "it" and "they" are never worked out. If there is no clear fact, the reply says that nothing is saved, and asks for the name when one is missing. When an action ran instead, the reply says that the fact is not saved, unless its words went into that action or the action made a reminder, event, note or list item.

A request to Jandal is not a fact about the user (`RequestTurns`, #2922). A chat summary is written from what the user said, without the requests. What the chat stored about the turn decides first: an action's tool call on the reply, or a message the app answered itself (`index_excluded` with no tool call). A turn without either is judged by a short rule on its words, and stays whole when in doubt. Only the request goes. The rest stays, and when it says "she" or "it" the request goes along, marked as no fact: "Add my sister to the list, she's vegan". Words dictated into a text, an email or a note are part of the request. The check of what the model saves refuses a memory that rests only on a request, but only after a forget request or an action that never means "save" (a text, an alarm, music).
