# ui_fallback audit (#2392)

Source of truth, in order: (1) app Room DB `messages` for chats still on disk (B prefill chat `2c468dd2` in `/tmp/memdb2`, pulled from device); (2) none for A: no DB copy holds the A deep or prefill chats (snapshot deploys replaced them); logcat has no reply text. Statuses: **corrected** = DB reply replaces scraped text; **stale_prompt** = scraped text is another prompt; **stale_prev_reply** = equals previous turn's reply; **unknown** = no source, reply null; **confirmed** = scraped equals DB (0 cases on fallback turns).

Root cause of ui_fallback [INFERENCE from the n01 UI snapshot, which holds older messages and not the sent prompt]: the sent prompt bubble is not in the visible UI tree (chat list not scrolled to the newest message), so reply_from_nodes takes the text block above the footer, after the last node starting with the prompt head. That picks an earlier user bubble or an earlier reply. The DB is the reliable source; the harness fix reads it (see commit).

Bubble-source turns are NOT DB-checked, except the B prefill/t01/t02 turns, which are in the B chat. Of those, the two bubble-source turns (B prefill-8, prefill-12) match the DB text apart from a UI tool-chip prefix `run_intent`.


## A-e4b-fp32-4000  (28 turns: {'unknown': 26, 'stale_prompt': 1, 'stale_prev_reply': 1})

| record | prompt | status | scraped (first 50) | DB reply (first 50) |
|---|---|---|---|---|
| deep-typed/deep-c01-t1.json | Is there anything on my calendar on Friday aft | unknown | run_intent / I can read your calendar for today, tom |  |
| deep-typed/deep-n01-t1.json | Tell me a joke about sheep. | stale_prompt | Email sam@example.test and say the report is ready |  |
| deep-typed/deep-r02-t1.json | Keep a note that Ngaio's birthday is on the 12 | unknown | save_memory / Understood. I've made a note that Ngai |  |
| deep-typed/deep-t01-t1.json | Could you set something up so I know when fift | unknown | run_intent / Right, I've set a timer for fifteen min |  |
| deep-typed/deep-w01-t1.json | Is it going to rain in Taupo tomorrow? | unknown | Drizzle / 🌡 High 18°C • Low 10°C / ☔ 1mm rain / ☀️ UV ma |  |
| deep-typed/deep-w02-t1.json | What's the wind like in Kaikoura right now? | unknown | 💧 Humidity 78% / 💨 Wind 1.8 m/s / ☔ Rain chance 13% •  |  |
| deep-typed/prefill-1.json | Summarise these working notes on the bakery op | unknown | • Open Questions: The group still needs to decide  |  |
| deep-typed/prefill-10.json | Summarise these working notes on the project p | unknown | • Owners: Maro has ownership of the supplier list, |  |
| deep-typed/prefill-11.json | Summarise these working notes on the training  | unknown | • Decisions and Timeline: The first milestone is d |  |
| deep-typed/prefill-12.json | Summarise these working notes on the seed-savi | unknown | • Owners: Maro is managing the supplier list, whil |  |
| deep-typed/prefill-13.json | Summarise these working notes on the workshop  | unknown | • Owners: Maro is responsible for the supplier lis |  |
| deep-typed/prefill-14.json | Summarise these working notes on the photograp | unknown | • Open Questions: There are three points still nee |  |
| deep-typed/prefill-15.json | Summarise these working notes on the event che | unknown | • Owners: Maro is responsible for managing the sup |  |
| deep-typed/prefill-16.json | Summarise these working notes on the study pla | unknown | • Owners: Maro is responsible for the supplier lis |  |
| deep-typed/prefill-17.json | Summarise these working notes on the bakery op | unknown | • Owners: Maro is responsible for maintaining the  |  |
| deep-typed/prefill-18.json | Summarise these working notes on the garden la | unknown | • Owners: Maro is responsible for the supplier lis |  |
| deep-typed/prefill-19.json | Summarise these working notes on the trip note | unknown | • Owner responsibilities: Maro is responsible for  |  |
| deep-typed/prefill-2.json | Summarise these working notes on the garden la | stale_prev_reply | • Open Questions: The group still needs to decide  |  |
| deep-typed/prefill-20.json | Summarise these working notes on the budget re | unknown | • Owner responsibilities: Maro is responsible for  |  |
| deep-typed/prefill-21.json | Summarise these working notes on the reading l | unknown | • Owner responsibilities: Maro is in charge of mai |  |
| deep-typed/prefill-22.json | Summarise these working notes on the repair lo | unknown | • Owner Responsibilities: Maro is in charge of the |  |
| deep-typed/prefill-23.json | Summarise these working notes on the rota draf | unknown | • Owner Responsibilities: Maro owns the supplier l |  |
| deep-typed/prefill-24.json | Summarise these working notes on the menu test | unknown | • Decisions Made: The first milestone is set for f |  |
| deep-typed/prefill-3.json | Summarise these working notes on the trip note | unknown | • Open Questions: The group needs to decide on whe |  |
| deep-typed/prefill-4.json | Summarise these working notes on the budget re | unknown | • Open Questions: The team needs to determine if t |  |
| deep-typed/prefill-5.json | Summarise these working notes on the reading l | unknown | • Open Questions: Key points to resolve are whethe |  |
| deep-typed/prefill-6.json | Summarise these working notes on the repair lo | unknown | • Open Questions: The team still needs to confirm  |  |
| deep-typed/prefill-8.json | Summarise these working notes on the menu test | unknown | • Owners: Maro is responsible for compiling the su |  |

## B-e2b-fp32-8000  (39 turns: {'unknown': 10, 'stale_prompt': 3, 'corrected': 26})

| record | prompt | status | scraped (first 50) | DB reply (first 50) |
|---|---|---|---|---|
| deep-typed/deep-c01-t1.json | Is there anything on my calendar on Friday aft | unknown | App info / Jandal AI (debug) / Installed / Privacy / Notif |  |
| deep-typed/deep-c02-t1.json | Could you add a dentist appointment to my cale | stale_prompt | waikato packing / • socks / run_intent / Is there anythi |  |
| deep-typed/deep-l02-t1.json | We already have lemons at home, so please stri | unknown | run_intent / I can add things to a list or read one  |  |
| deep-typed/deep-n01-t1.json | Tell me a joke about sheep. | stale_prompt | Email sam@example.test and say the report is ready |  |
| deep-typed/deep-n02-t1.json | Write me a four line poem about the sea. | unknown | The sea is a massive, dynamic entity, full of both |  |
| deep-typed/deep-r02-t1.json | Keep a note that Ngaio's birthday is on the 12 | unknown | The user is asking me to save a piece of personal  |  |
| deep-typed/deep-r03-t1.json | Take Ngaio's birthday off my important dates,  | unknown | search_memory / No worries, I've checked my notes. I |  |
| deep-typed/deep-s01-t1.json | Set a timer for me. | unknown | run_intent / Invalid parameters: expected a JSON obj |  |
| deep-typed/deep-s01-t2.json | Make it eight minutes. | unknown | run_intent / Alright, I've got that set for eight mi |  |
| deep-typed/deep-t01-t1.json | Could you set something up so I know when fift | corrected | run_intent / Nah yeah, I've set a timer for you. Fif | Nah yeah, I've set a timer for you. Fifteen minute |
| deep-typed/deep-t02-t1.json | My flight leaves early on Thursday, so could y | corrected | ◦ parameters: I need to specify the time and the r | The user wants to set an alarm on their phone for  |
| deep-typed/deep-u02-t1.json | Convert 250 NZD into Australian dollars for me | unknown | 250 NZD converts to approximately 204.81 AUD. 1 NZ |  |
| deep-typed/deep-w01-t1.json | Is it going to rain in Taupo tomorrow? | stale_prompt | I need Calendar read and write access to add event |  |
| deep-typed/deep-w02-t1.json | What's the wind like in Kaikoura right now? | unknown | 💧 Humidity 72% / 💨 Wind 4.4 m/s / ☔ Rain chance 14% •  |  |
| deep-typed/prefill-1.json | Summarise these working notes on the bakery op | corrected | • Open Questions: The group still needs to decide  | Morena, /  / Here is a short summary of the Harbour Ro |
| deep-typed/prefill-10.json | Summarise these working notes on the project p | corrected | • Owners & Responsibilities: Maro owns the supplie | Nah yeah, I can sort that out for you. Here is the |
| deep-typed/prefill-11.json | Summarise these working notes on the training  | corrected | • Owners & Responsibilities: Maro owns the supplie | The user is asking for a summary of the working no |
| deep-typed/prefill-12.json | Summarise these working notes on the seed-savi | corrected | run_intent / I couldn't do that one. Try asking anot | I couldn't do that one. Try asking another way. |
| deep-typed/prefill-13.json | Summarise these working notes on the workshop  | corrected | • Owners & Responsibilities: Maro owns the supplie | The user is asking for a summary of working notes  |
| deep-typed/prefill-14.json | Summarise these working notes on the photograp | corrected | • Owners & Responsibilities: Maro owns the supplie | I will synthesize the working notes from session 1 |
| deep-typed/prefill-15.json | Summarise these working notes on the event che | corrected | • Owners & Responsibilities: Maro is responsible f | The user wants me to summarize the working notes f |
| deep-typed/prefill-16.json | Summarise these working notes on the study pla | corrected | • Owners & Responsibilities: Maro is responsible f | The user is asking for a summary of working notes  |
| deep-typed/prefill-17.json | Summarise these working notes on the bakery op | corrected | • Owners & Responsibilities: Maro is responsible f | Nah yeah, I can sort that out for you. Here is the |
| deep-typed/prefill-18.json | Summarise these working notes on the garden la | corrected | • Owners & Responsibilities: Maro owns the supplie | Nah yeah, I can sort that out for you. Here is the |
| deep-typed/prefill-19.json | Summarise these working notes on the trip note | corrected | • Owners & Responsibilities: Maro is responsible f | I need to summarize the working notes from session |
| deep-typed/prefill-2.json | Summarise these working notes on the garden la | corrected | • Open Questions: The group needs to decide on the | The user is asking for the same summary of the wor |
| deep-typed/prefill-20.json | Summarise these working notes on the budget re | corrected | • Owners & Responsibilities: Maro is responsible f | I need to summarize the working notes for session  |
| deep-typed/prefill-21.json | Summarise these working notes on the reading l | corrected | • Owners & Responsibilities: Maro owns the supplie | I need to summarize the working notes from session |
| deep-typed/prefill-22.json | Summarise these working notes on the repair lo | corrected | • Owners & Responsibilities: Maro is responsible f | I will summarize the working notes for session 22  |
| deep-typed/prefill-23.json | Summarise these working notes on the rota draf | corrected | • Owners & Responsibilities: Maro is responsible f | The user wants a three-point summary of the workin |
| deep-typed/prefill-24.json | Summarise these working notes on the menu test | corrected | • Owners & Responsibilities: Maro owns the supplie | Here is the summary of the working notes from sess |
| deep-typed/prefill-3.json | Summarise these working notes on the trip note | corrected | • Owners & Actions: Maro is responsible for the su | The user has provided working notes that are ident |
| deep-typed/prefill-4.json | Summarise these working notes on the budget re | corrected | • Owners & Actions: Maro owns the supplier list, a | Here is a summary of the working notes for the bud |
| deep-typed/prefill-5.json | Summarise these working notes on the reading l | corrected | • Open Questions: The group needs to decide on thr | The user has provided the exact same set of workin |
| deep-typed/prefill-6.json | Summarise these working notes on the repair lo | corrected | • Owners & Responsibilities: Maro manages the supp | The user is asking for a summary of the working no |
| deep-typed/prefill-7.json | Summarise these working notes on the rota draf | corrected | • Owners & Responsibilities: Maro owns the supplie | The user is asking for a summary of working notes  |
| deep-typed/prefill-8.json | Summarise these working notes on the menu test | corrected | run_intent / I couldn't do that one. Try asking anot | I couldn't do that one. Try asking another way. |
| deep-typed/prefill-9.json | Summarise these working notes on the maintenan | corrected | • Owners & Responsibilities: Maro is responsible f | Nah yeah, I can sort that out for you. Here is the |
| multi-typed/s01-t1.json | Set a timer for me. | unknown | The user wants me to set a timer. This is a device |  |
