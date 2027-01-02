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

A supported memory is then refused in only two cases (`SavedMemoryTurn`, #3422). One: the turn is a few words that go on with an action ("and eggs too" after adding milk), it answers no question of Jandal's, and the memory says more than those words. Two: the memory joins a fact that only an older memory has to what was said ("I bought eggs" → "allergic to shellfish and eggs"), and the user did not say that something is not for them. In every other case the memory is saved. Do not add a list of what counts as a fact: people tell them in too many ways. The rows are in `core/skills/src/test/resources/memory`: `said_this_turn.txt` for what is refused, and `facts_as_before.txt` for ordinary facts that must stay saved.

Codes, PINs, passwords, card and ID numbers are saved only when the user asks for it, in the same message, right after it, or later by name (`UnaskedSecrets`, #2981). They are taken out of what the model saves, of chat summaries (`SummaryFilter`) and of the intro reply for the profile. The rest of the text stays. "My X is Y" does not route to `save_memory` when X is one of these; the message goes to the model. `KeepRequest` reads whether the words ask: a clear request counts whatever follows it, and it must be about that code, by name, by value or by "that". A sentence that only shares the value (a birth year, a street number) stays.

When the user asks to keep something ("my sister is allergic to nuts, keep that in mind") and the model called no action and no save, the chat saves the user's own statement at the end of the turn (`AskedFact`, `SaveMemorySkill.saveAsked`, #3135). It goes through the same checks as the model's call. The statement needs its own subject: "I", "we", "my sister", a name or a thing ("the bins go out on Tuesday"). "She", "he", "it" and "they" are never worked out. If there is no clear fact, the reply says that nothing is saved, and asks for the name when one is missing. When an action ran instead, the reply says that the fact is not saved, unless its words went into that action or the action made a reminder, event, note or list item.

A chat summary leaves out a turn that only asked for an action (`StoredRequestTurns`, #2922). What the chat stored decides: an action's tool call on the reply, or a message the app answered itself (`index_excluded` with no tool call). A turn without either is read as before. A turn that holds more than the request, or may do so, stays whole. The words of a text or an email are part of the request. A reply about a text or an email always stores that call, also without a card: when it ran, failed, or waits for an answer.

A question, a clear request or a statement beside "remember X" no longer stops the save (#2951, `besideRefusedSave`): X is saved with the statements and number corrections straight after it, and the model answers the rest. The old refusal stays beside a second save, a command the router runs, a request to forget, a "don't", and any sentence that would be neither kept nor clearly asked. This adds no way to save a code that is told beside a fact about something else. A call for help comes first, and the reply names the rest.

Beside "note that X", "make a note", "don't forget X" and "save that X" the note is saved whole, with the other sentences in it (#2990, `BesideSave`). The model also answers a question or words about a danger (`EmergencyCall.mayBeDanger`), and may only read. No other sentence gets an answer. A whole sentence that is a call for help runs alone, and the reply names the note that is not saved. A quick action saves the note before it hands the rest to chat (`SavedInPlace`), so the note is kept when no screen is open.

Speech has no full stops, and where a question or a call for help starts can't be told. So "remember …" in speech is saved whole (#2986 is open).

A take-back ("actually, don't save that") also counts after "note that …" and "don't forget …", and at the end of a sentence or of speech when it can be no part of the fact (`SpokenTakeBack`): "don't save that" with a lead word, a comma or a number before it, or "actually, never mind" after a comma. Never where the text quotes, names a title or tells what someone said. For a birthday or a to-do it counts only when nothing follows it. After two requests it is about the last one (#2956). "Don't save the code" (or PIN, password, number) straight after a fact that names one is the same take-back (#3229); after any other fact, the fact is saved. When the model answers the rest of the turn, voice says after the answer whether the fact was saved.

"Forget my old address. My new one is 5 Kea Street." saves "my new address is 5 Kea Street" and asks about the old one (`ForgetReplacement`, #3051). Only a number or a street address counts as a value, and only with nothing else beside the two sentences. The search without "old" runs only after the new one is stored. Anything else, and a new code, is a plain forget request. A take-back at the end means that nothing is saved or forgotten.

"Aroha's birthday is 14 May", "Our son's birthday is …" and "Our anniversary is …" are saved as an important date when that is the whole message: one name with "'s" or "our", a real day and month, nothing before or after (#2844). A full stop does not change where "My birthday is …", "Remember … birthday is …" or "Add … birthday on …" goes. "It's Aroha's birthday on 14 May" and "by the way" before any of them read the same. Every other form goes to the model. When the model then says that it noted the birthday and nothing was saved, that sentence goes and the reply ends with "I haven't saved that yet. …" (`withDroppedSave`).
