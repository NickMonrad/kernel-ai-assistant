# Jandal AI roadmap

> **Last updated:** 2027-01-01

This page says what we plan to build next, in what order, and what is already done. Got an idea? [Open an issue](https://github.com/NickMonrad/kernel-ai-assistant/issues/new).

## How builds work

Each build has one theme and one GitHub milestone. The milestone holds the full issue list, so if this page and a milestone disagree, the milestone is right. The current build also takes serious bugs as they turn up. [BUILD_PROCESS.md](BUILD_PROCESS.md) covers planning, bug triage and releases.

## Where things stand

- Version 0.1.31 is on Google Play. 0.1.29 was Jandal's first public release, on 26 December 2026. [#1014](https://github.com/NickMonrad/kernel-ai-assistant/issues/1014) and [#2678](https://github.com/NickMonrad/kernel-ai-assistant/issues/2678) track the launch.
- Build 15 is out in 0.1.31. Build 16 is being worked on now.
- Builds 17 to 26 are planned in the order below. The order can change, and there are no release dates. The only fixed date is Google's deadline of 15 February 2027 for two items in Build 18. The lists below are goals, not what the app does today.

---

## Build 15 — memory foundations

[Milestone](https://github.com/NickMonrad/kernel-ai-assistant/milestone/19)

> “Jandal remembers what I told it, forgets what I ask it to, and doesn’t say it did something it didn’t.”

- **Forgetting that works.** A forgotten fact also goes from old messages ([#2939](https://github.com/NickMonrad/kernel-ai-assistant/issues/2939)), Jandal's own replies ([#3050](https://github.com/NickMonrad/kernel-ai-assistant/issues/3050)) and your profile ([#3009](https://github.com/NickMonrad/kernel-ai-assistant/issues/3009)). You see what will be hidden and can undo it ([#2960](https://github.com/NickMonrad/kernel-ai-assistant/issues/2960)).
- **Safer saving.** Codes, PINs and passwords are saved only when you ask ([#2981](https://github.com/NickMonrad/kernel-ai-assistant/issues/2981)). Jandal checks before it keeps a memory the model wrote after reading outside text ([#2452](https://github.com/NickMonrad/kernel-ai-assistant/issues/2452)).
- **Long chats.** Jandal keeps the most recent turns that fit its window and leaves older ones out of what the model sees. They stay in the chat, and same-chat search can bring back relevant ones. Exact recall is not guaranteed ([#2875](https://github.com/NickMonrad/kernel-ai-assistant/issues/2875)). Summarising older turns inside a long chat was considered and dropped ([#1594](https://github.com/NickMonrad/kernel-ai-assistant/issues/1594), 29 Dec 2026). Memories made from past chats stay. See [ADR-0025](adr/0025-chat-context-sliding-window-then-compaction.md).
- **Calls to the right person.** Jandal asks first when a name is only similar ([#2980](https://github.com/NickMonrad/kernel-ai-assistant/issues/2980), [#2975](https://github.com/NickMonrad/kernel-ai-assistant/issues/2975)). A call for help joined to another command isn't lost ([#3064](https://github.com/NickMonrad/kernel-ai-assistant/issues/3064), [#2990](https://github.com/NickMonrad/kernel-ai-assistant/issues/2990)).
- **Times and answers.** "In 20 minutes" and "half 5" are read correctly ([#2982](https://github.com/NickMonrad/kernel-ai-assistant/issues/2982), [#2999](https://github.com/NickMonrad/kernel-ai-assistant/issues/2999)).
- **Under the hood:** the new way memories are stored ([#1828](https://github.com/NickMonrad/kernel-ai-assistant/issues/1828)), a memory test suite ([#1813](https://github.com/NickMonrad/kernel-ai-assistant/issues/1813)) and pinned model downloads ([#3023](https://github.com/NickMonrad/kernel-ai-assistant/issues/3023)).

**Depends on:** nothing later in this list. Build 17 builds on its memory storage. [MEMORY_PLAN.md](MEMORY_PLAN.md) says where memory is going.

## Build 16 — understands how you talk

[Milestone](https://github.com/NickMonrad/kernel-ai-assistant/milestone/28)

> “I can say it my way, and Jandal gets it the first time.”

- **Kiwi and everyday words.** Chilly bin, dairy, servo and togs ([#2655](https://github.com/NickMonrad/kernel-ai-assistant/issues/2655)), "chuck on" and "bung" ([#2656](https://github.com/NickMonrad/kernel-ai-assistant/issues/2656)), everyday weather talk ([#2661](https://github.com/NickMonrad/kernel-ai-assistant/issues/2661)), "me alarm" ([#2660](https://github.com/NickMonrad/kernel-ai-assistant/issues/2660)), and "bin" not heard as "ban" ([#2836](https://github.com/NickMonrad/kernel-ai-assistant/issues/2836)).
- **Lists.** "Cross milk off the list" ([#2617](https://github.com/NickMonrad/kernel-ai-assistant/issues/2617)), "delete the camping list" ([#2845](https://github.com/NickMonrad/kernel-ai-assistant/issues/2845)) and "don't forget to add party pies" ([#2822](https://github.com/NickMonrad/kernel-ai-assistant/issues/2822)).
- **Reminders and times.** "Remind us later" ([#2694](https://github.com/NickMonrad/kernel-ai-assistant/issues/2694)), "this arvo" ([#2826](https://github.com/NickMonrad/kernel-ai-assistant/issues/2826)), "the 5th of March" ([#2996](https://github.com/NickMonrad/kernel-ai-assistant/issues/2996)), "how about 7" ([#3036](https://github.com/NickMonrad/kernel-ai-assistant/issues/3036)) and missing or extra words ([#2899](https://github.com/NickMonrad/kernel-ai-assistant/issues/2899)). "One thirty" isn't always a time ([#893](https://github.com/NickMonrad/kernel-ai-assistant/issues/893)).
- **Better follow-up questions.** Jandal asks again when the answer isn't a time ([#3012](https://github.com/NickMonrad/kernel-ai-assistant/issues/3012)), shows dates when it asks "which one?" ([#2847](https://github.com/NickMonrad/kernel-ai-assistant/issues/2847)), and offers "did you mean…?" for a misheard place ([#2848](https://github.com/NickMonrad/kernel-ai-assistant/issues/2848)).
- **Other questions.** "What alarms do I have?" ([#2658](https://github.com/NickMonrad/kernel-ai-assistant/issues/2658)), "how long until my birthday?" ([#856](https://github.com/NickMonrad/kernel-ai-assistant/issues/856)).
- **Short commands.** The last sound isn't cut off ([#2167](https://github.com/NickMonrad/kernel-ai-assistant/issues/2167)).
- **Under the hood:** one shared way to read the start of a sentence and to tell a command from a question or a statement ([#2640](https://github.com/NickMonrad/kernel-ai-assistant/issues/2640), [#2632](https://github.com/NickMonrad/kernel-ai-assistant/issues/2632), [#2634](https://github.com/NickMonrad/kernel-ai-assistant/issues/2634)).

**Depends on:** Build 15, which set up the phrase tests. Each fix covers a kind of sentence, not one phrase.

## Build 17 — memory you can see

[Milestone](https://github.com/NickMonrad/kernel-ai-assistant/milestone/20)

> “I can see what Jandal remembers, why, and undo it.”

- Back up and restore everything in Jandal ([#1532](https://github.com/NickMonrad/kernel-ai-assistant/issues/1532)). This comes first, so that nothing is lost while the way memories are stored changes.
- Tidy up memories while Jandal is idle, with a short list to review ([#1829](https://github.com/NickMonrad/kernel-ai-assistant/issues/1829)).
- See every change to memory, undo it, and ask "why do you know this?" ([#1830](https://github.com/NickMonrad/kernel-ai-assistant/issues/1830)).
- Your profile becomes facts you can check, change and forget, like any other memory ([#1831](https://github.com/NickMonrad/kernel-ai-assistant/issues/1831)). Setup can fill it in ([#2014](https://github.com/NickMonrad/kernel-ai-assistant/issues/2014)).
- Find the right memory more often ([#1818](https://github.com/NickMonrad/kernel-ai-assistant/issues/1818)).
- Say "remember that" about something Jandal said ([#1824](https://github.com/NickMonrad/kernel-ai-assistant/issues/1824)).
- Show the date of each fact, and use the new one when you say something changed ([#2942](https://github.com/NickMonrad/kernel-ai-assistant/issues/2942)).
- **Under the hood:** test whether the model can run while the phone is idle ([#2943](https://github.com/NickMonrad/kernel-ai-assistant/issues/2943)), and check whether thinking fills up a chat's memory ([#3033](https://github.com/NickMonrad/kernel-ai-assistant/issues/3033)).

**Depends on:** Build 15. If Android won't let the model run with the screen off, tidying happens only between your chats. [MEMORY_PLAN.md](MEMORY_PLAN.md) holds the design and the order of the steps.

## Build 18 — a newer engine and faster models

[Milestone](https://github.com/NickMonrad/kernel-ai-assistant/milestone/21)

> “Same Jandal, but quicker, and it still gets everything right.”

**Two Google Play requirements in this build have a deadline of 15 February 2027:**

- use less memory in the background ([#2674](https://github.com/NickMonrad/kernel-ai-assistant/issues/2674), with the last checks in [#2690](https://github.com/NickMonrad/kernel-ai-assistant/issues/2690));
- make the app code smaller ([#2675](https://github.com/NickMonrad/kernel-ai-assistant/issues/2675)).

The rest of the build:

- Update the libraries the app is built on ([#1078](https://github.com/NickMonrad/kernel-ai-assistant/issues/1078), in seven steps: [#3072](https://github.com/NickMonrad/kernel-ai-assistant/issues/3072), [#3073](https://github.com/NickMonrad/kernel-ai-assistant/issues/3073), [#3074](https://github.com/NickMonrad/kernel-ai-assistant/issues/3074), [#3075](https://github.com/NickMonrad/kernel-ai-assistant/issues/3075), [#3076](https://github.com/NickMonrad/kernel-ai-assistant/issues/3076), [#3077](https://github.com/NickMonrad/kernel-ai-assistant/issues/3077) and [#3078](https://github.com/NickMonrad/kernel-ai-assistant/issues/3078)).
- Update the engine that runs the model ([#3025](https://github.com/NickMonrad/kernel-ai-assistant/issues/3025)).
- Retest the faster Gemma files ([#1610](https://github.com/NickMonrad/kernel-ai-assistant/issues/1610)) and keep an eye on new model versions ([#1104](https://github.com/NickMonrad/kernel-ai-assistant/issues/1104)).
- Start spoken answers sooner ([#2265](https://github.com/NickMonrad/kernel-ai-assistant/issues/2265)).
- Ease off when the phone gets hot ([#2324](https://github.com/NickMonrad/kernel-ai-assistant/issues/2324)).
- **Under the hood:** a first test of answers in a fixed format ([#975](https://github.com/NickMonrad/kernel-ai-assistant/issues/975)), starting after a reboot the way Google wants ([#2931](https://github.com/NickMonrad/kernel-ai-assistant/issues/2931)), and a speed-test fix ([#2903](https://github.com/NickMonrad/kernel-ai-assistant/issues/2903)).

**Depends on:** the memory work in Builds 15 and 17 being finished, so we can tell which change caused what. Libraries come first, then the engine, then the models. If answers get worse, we go back to the old version.

## Build 18.5 — ask about a photo

[Milestone](https://github.com/NickMonrad/kernel-ai-assistant/milestone/36)

> “I can show Jandal a photo and ask about it.”

- Ask about a photo you pick or take ([#713](https://github.com/NickMonrad/kernel-ai-assistant/issues/713)).

**Depends on:** the newer engine in Build 18. Picture support is chosen when the model loads and may need more memory, so we measure that on a phone with 8 GB first.

## Build 19 — Hey Jandal: fewer false wakes, less battery

[Milestone](https://github.com/NickMonrad/kernel-ai-assistant/milestone/22)

> “It wakes when I call it, not when I don’t, and I can leave it on all day.”

- Measure how much battery listening uses on a newer phone ([#1527](https://github.com/NickMonrad/kernel-ai-assistant/issues/1527)).
- Use less battery ([#1395](https://github.com/NickMonrad/kernel-ai-assistant/issues/1395)): pick the fastest way to run it ([#1396](https://github.com/NickMonrad/kernel-ai-assistant/issues/1396)), remove wasted work ([#1397](https://github.com/NickMonrad/kernel-ai-assistant/issues/1397)), and sleep while it's quiet ([#1398](https://github.com/NickMonrad/kernel-ai-assistant/issues/1398)).
- Retune when it wakes ([#1399](https://github.com/NickMonrad/kernel-ai-assistant/issues/1399)).
- Retrain it to ignore things that only sound like "Hey Jandal" ([#1669](https://github.com/NickMonrad/kernel-ai-assistant/issues/1669)).

**Depends on:** Build 18, which updates the software Hey Jandal runs on ([#3077](https://github.com/NickMonrad/kernel-ai-assistant/issues/3077)). Sleeping while it's quiet could miss the start of "Hey Jandal", so it gets a design and a review first. The retrain needs many more good recordings.

## Build 20 — lists and reminders

[Milestone](https://github.com/NickMonrad/kernel-ai-assistant/milestone/29)

> “My lists and reminders just work.”

- Backups that run by themselves, and backups to your own Nextcloud ([#3382](https://github.com/NickMonrad/kernel-ai-assistant/issues/3382)).
- Repeating reminders ([#2924](https://github.com/NickMonrad/kernel-ai-assistant/issues/2924)).
- Open a list straight from an answer ([#1776](https://github.com/NickMonrad/kernel-ai-assistant/issues/1776)) or from its reminder ([#1004](https://github.com/NickMonrad/kernel-ai-assistant/issues/1004)).
- Move items to another list ([#2732](https://github.com/NickMonrad/kernel-ai-assistant/issues/2732)), and add items in a smaller panel ([#1648](https://github.com/NickMonrad/kernel-ai-assistant/issues/1648)).
- "Sync now" on the list screens ([#3045](https://github.com/NickMonrad/kernel-ai-assistant/issues/3045)). Renaming a list in Nextcloud also renames it in Jandal ([#1735](https://github.com/NickMonrad/kernel-ai-assistant/issues/1735)), and a sync can't lose your edit ([#3028](https://github.com/NickMonrad/kernel-ai-assistant/issues/3028)).
- Undo or open an event Jandal just made ([#1900](https://github.com/NickMonrad/kernel-ai-assistant/issues/1900)).
- A ringing timer can always be stopped ([#2300](https://github.com/NickMonrad/kernel-ai-assistant/issues/2300)), and reminders stay right when the clock or time zone changes ([#3038](https://github.com/NickMonrad/kernel-ai-assistant/issues/3038)).
- **Under the hood:** alarms and timers that vibrate ([#2866](https://github.com/NickMonrad/kernel-ai-assistant/issues/2866)), daylight saving ([#2995](https://github.com/NickMonrad/kernel-ai-assistant/issues/2995)), adding the same item twice ([#2915](https://github.com/NickMonrad/kernel-ai-assistant/issues/2915)), and a YouTube Music design with no build work yet ([#596](https://github.com/NickMonrad/kernel-ai-assistant/issues/596)).

**Depends on:** the backup in Build 17, for the scheduled and Nextcloud backups.

## Build 21 — easier to use, with more Kiwi in it

[Milestone](https://github.com/NickMonrad/kernel-ai-assistant/milestone/30)

> “I can find what Jandal does, change it, and have a laugh.”

- A tidier voice settings screen ([#1054](https://github.com/NickMonrad/kernel-ai-assistant/issues/1054)) that you can reach from the microphone ([#1097](https://github.com/NickMonrad/kernel-ai-assistant/issues/1097)).
- "What can you do?" ([#1073](https://github.com/NickMonrad/kernel-ai-assistant/issues/1073)), and a screen that shows it ([#261](https://github.com/NickMonrad/kernel-ai-assistant/issues/261)).
- A try again button on answers ([#1246](https://github.com/NickMonrad/kernel-ai-assistant/issues/1246)), and a tap to open an answer's source ([#2457](https://github.com/NickMonrad/kernel-ai-assistant/issues/2457)).
- Jokes ([#819](https://github.com/NickMonrad/kernel-ai-assistant/issues/819)), children's stories ([#820](https://github.com/NickMonrad/kernel-ai-assistant/issues/820)), and a Jandal that joins in when you're playful ([#1781](https://github.com/NickMonrad/kernel-ai-assistant/issues/1781)).
- More New Zealand history ([#1597](https://github.com/NickMonrad/kernel-ai-assistant/issues/1597)), how New Zealand is run ([#1598](https://github.com/NickMonrad/kernel-ai-assistant/issues/1598)), and a check of the Kiwi facts and words we already have ([#1596](https://github.com/NickMonrad/kernel-ai-assistant/issues/1596)).
- A listening animation in the widget ([#850](https://github.com/NickMonrad/kernel-ai-assistant/issues/850)), and text that fits on narrow screens ([#1326](https://github.com/NickMonrad/kernel-ai-assistant/issues/1326)).
- **Under the hood:** Android 17 ([#1380](https://github.com/NickMonrad/kernel-ai-assistant/issues/1380)), clearer setup ([#2928](https://github.com/NickMonrad/kernel-ai-assistant/issues/2928), [#2929](https://github.com/NickMonrad/kernel-ai-assistant/issues/2929)), and research into small models ([#2336](https://github.com/NickMonrad/kernel-ai-assistant/issues/2336), [#1641](https://github.com/NickMonrad/kernel-ai-assistant/issues/1641)), a larger Gemma ([#3027](https://github.com/NickMonrad/kernel-ai-assistant/issues/3027)), translation ([#659](https://github.com/NickMonrad/kernel-ai-assistant/issues/659)) and a voice of our own ([#756](https://github.com/NickMonrad/kernel-ai-assistant/issues/756)).

**Depends on:** nothing. It can swap places with Build 20 or 22.

## Build 22 — messages and the web, with your say

[Milestone](https://github.com/NickMonrad/kernel-ai-assistant/milestone/31)

> “Jandal can go online or send a text, but only when I say so.”

- Jandal asks before it goes online, reads something private or acts for you. For low-risk things you can allow it once, for this chat or always; riskier ones, such as sending a message, ask every time. A screen lets you take it back ([#1811](https://github.com/NickMonrad/kernel-ai-assistant/issues/1811)), and a log shows what was allowed or blocked ([#1837](https://github.com/NickMonrad/kernel-ai-assistant/issues/1837)).
- Web search through SearXNG ([#407](https://github.com/NickMonrad/kernel-ai-assistant/issues/407)).
- Maps in chat ([#258](https://github.com/NickMonrad/kernel-ai-assistant/issues/258)).
- Send texts hands-free ([#1822](https://github.com/NickMonrad/kernel-ai-assistant/issues/1822)), reply to a notification ([#885](https://github.com/NickMonrad/kernel-ai-assistant/issues/885)) and text a group ([#886](https://github.com/NickMonrad/kernel-ai-assistant/issues/886)).
- Phones with 4 GB of memory or less get quick commands only, with a clear message that chat needs more ([#2456](https://github.com/NickMonrad/kernel-ai-assistant/issues/2456)).
- **Under the hood:** use less memory on 8 GB phones ([#1088](https://github.com/NickMonrad/kernel-ai-assistant/issues/1088), [#430](https://github.com/NickMonrad/kernel-ai-assistant/issues/430), [#429](https://github.com/NickMonrad/kernel-ai-assistant/issues/429), [#2392](https://github.com/NickMonrad/kernel-ai-assistant/issues/2392)).

**Depends on:** its own permission question, which comes first. Web search, maps, Home Assistant and online recipes all need it. Google may not allow hands-free texts; today you send every text yourself ([ADR-0010](adr/0010-user-mediated-sms-and-email.md)). If the build gets too full, maps moves on first.

## Build 23 — your home, on time

[Milestone](https://github.com/NickMonrad/kernel-ai-assistant/milestone/32)

> “Turn the TV off in half an hour, and give me a summary at 7 every morning.”

- Control your home through your own Home Assistant ([#3044](https://github.com/NickMonrad/kernel-ai-assistant/issues/3044), [#311](https://github.com/NickMonrad/kernel-ai-assistant/issues/311)).
- "Turn the TV off in 30 minutes" ([#1834](https://github.com/NickMonrad/kernel-ai-assistant/issues/1834)).
- Tasks on a schedule ([#1832](https://github.com/NickMonrad/kernel-ai-assistant/issues/1832)) that you set up and change by talking ([#1833](https://github.com/NickMonrad/kernel-ai-assistant/issues/1833)).

**Depends on:** the permission question from Build 22 and the overnight work from Build 17. Android limits what an app may do in the background. Delayed actions don't need the model, so they can ship even if schedules slip.

## Build 23.5 — your own skills

[Milestone](https://github.com/NickMonrad/kernel-ai-assistant/milestone/37)

> “I can teach Jandal something new.”

- Teach Jandal a skill by describing it in plain words, then change it, turn it off or delete it ([#177](https://github.com/NickMonrad/kernel-ai-assistant/issues/177)).
- Connect outside tools through MCP ([#944](https://github.com/NickMonrad/kernel-ai-assistant/issues/944)).
- **Under the hood:** compare the ways to extend Jandal first, and what each is allowed to do ([#2244](https://github.com/NickMonrad/kernel-ai-assistant/issues/2244)).

**Depends on:** the permission question from Build 22, and the Home Assistant work in Build 23, which uses MCP first. A skill can only use what Jandal can already do. There is no skill store, and other people's code doesn't run in Jandal ([ADR-0018](adr/0018-extension-strategy.md)).

## Build 24 — private and secure

[Milestone](https://github.com/NickMonrad/kernel-ai-assistant/milestone/33)

> “Nobody else can read my chats, even with my phone in their hand.”

- Lock Jandal with your fingerprint ([#1815](https://github.com/NickMonrad/kernel-ai-assistant/issues/1815)).
- Decide whether to encrypt what Jandal stores, beyond what Android already does, and plan it ([#1816](https://github.com/NickMonrad/kernel-ai-assistant/issues/1816)).
- Temporary chats that are never remembered ([#1814](https://github.com/NickMonrad/kernel-ai-assistant/issues/1814)).
- One switch that keeps Jandal offline ([#1836](https://github.com/NickMonrad/kernel-ai-assistant/issues/1836)).
- **Under the hood:** keep personal details out of the technical log ([#1875](https://github.com/NickMonrad/kernel-ai-assistant/issues/1875)).

**Depends on:** a working backup from Build 17, because encrypting existing data would be risky. The offline switch also needs the permission work from Build 22.

## Build 25 — meals you can trust

[Milestone](https://github.com/NickMonrad/kernel-ai-assistant/milestone/34)

> “Jandal plans dinners from real recipes and sticks to what we eat.”

- Real recipes, not made-up ones ([#43](https://github.com/NickMonrad/kernel-ai-assistant/issues/43)).
- Swapping a meal respects your preferences ([#1090](https://github.com/NickMonrad/kernel-ai-assistant/issues/1090)).
- Offer the meal planner when you ask about cooking ([#1076](https://github.com/NickMonrad/kernel-ai-assistant/issues/1076)).
- Your own shops for each list ([#1775](https://github.com/NickMonrad/kernel-ai-assistant/issues/1775)).
- Uses the allergies you saved, and checks each recipe against them ([#3314](https://github.com/NickMonrad/kernel-ai-assistant/issues/3314)).
- The wider meal planner ([#1139](https://github.com/NickMonrad/kernel-ai-assistant/issues/1139)).

**Depends on:** answers in a fixed format from Build 18, and the permission question from Build 22 if recipes come from the web. We don't have a recipe source with a suitable licence yet.

## Build 26 — sees and makes pictures

[Milestone](https://github.com/NickMonrad/kernel-ai-assistant/milestone/35)

> “I can find a picture again, and make a new one.”

- Remember pictures by what is in them ([#287](https://github.com/NickMonrad/kernel-ai-assistant/issues/287)).
- **A first trial:** find photos on the phone from a description ([#3292](https://github.com/NickMonrad/kernel-ai-assistant/issues/3292)). Google Play may not allow it, so we check that first.
- **A second trial:** find out whether Jandal can make and edit pictures on the phone ([#3284](https://github.com/NickMonrad/kernel-ai-assistant/issues/3284)). The [research](research/3280-image-models.md) says some top-end phones can make pictures, and editing isn't reliable yet.

Both trials end in a decision, not a feature.

**Depends on:** photo questions in Build 18.5 come first, because most of the rest reuses the photo picker and the way pictures show in a chat.

---

## Later, no build yet

We want these, but they have no build and no order. They sit in the [Tech Debt & Research](https://github.com/NickMonrad/kernel-ai-assistant/milestone/8) milestone.

- **Email and other services:** read your email ([#1812](https://github.com/NickMonrad/kernel-ai-assistant/issues/1812)), a daily summary of important email ([#1835](https://github.com/NickMonrad/kernel-ai-assistant/issues/1835)), other messaging apps ([#638](https://github.com/NickMonrad/kernel-ai-assistant/issues/638)), and notes sync with Nextcloud ([#1552](https://github.com/NickMonrad/kernel-ai-assistant/issues/1552)).
- **Talking more naturally:** driving mode and Android Auto ([#1759](https://github.com/NickMonrad/kernel-ai-assistant/issues/1759)), interrupting Jandal ([#1381](https://github.com/NickMonrad/kernel-ai-assistant/issues/1381), [#1874](https://github.com/NickMonrad/kernel-ai-assistant/issues/1874)), teaching it your words ([#1862](https://github.com/NickMonrad/kernel-ai-assistant/issues/1862)), live conversation ([#64](https://github.com/NickMonrad/kernel-ai-assistant/issues/64)), and Hey Jandal with the screen off or the phone locked ([#1027](https://github.com/NickMonrad/kernel-ai-assistant/issues/1027), [#2098](https://github.com/NickMonrad/kernel-ai-assistant/issues/2098), [#1003](https://github.com/NickMonrad/kernel-ai-assistant/issues/1003)).
- **Pictures and media:** making and editing pictures on your own computer ([#3280](https://github.com/NickMonrad/kernel-ai-assistant/issues/3280)), podcasts ([#587](https://github.com/NickMonrad/kernel-ai-assistant/issues/587)), and Plex if it can work ([#594](https://github.com/NickMonrad/kernel-ai-assistant/issues/594)).
- **More voices:** Scylla's Band ([#2050](https://github.com/NickMonrad/kernel-ai-assistant/issues/2050)), LinnetTTS ([#2103](https://github.com/NickMonrad/kernel-ai-assistant/issues/2103)), a smaller Kokoro ([#2105](https://github.com/NickMonrad/kernel-ai-assistant/issues/2105)), newer Piper voices ([#2019](https://github.com/NickMonrad/kernel-ai-assistant/issues/2019)), voice cloning ([#1556](https://github.com/NickMonrad/kernel-ai-assistant/issues/1556)), and real te reo Māori pronunciation ([#2277](https://github.com/NickMonrad/kernel-ai-assistant/issues/2277)).
- **Small extras:** full-screen list reminders ([#1328](https://github.com/NickMonrad/kernel-ai-assistant/issues/1328)), time zones for a future time ([#1515](https://github.com/NickMonrad/kernel-ai-assistant/issues/1515)), reminders at a place ([#1520](https://github.com/NickMonrad/kernel-ai-assistant/issues/1520)), birthdays in your calendar ([#2649](https://github.com/NickMonrad/kernel-ai-assistant/issues/2649)), unit converter improvements ([#860](https://github.com/NickMonrad/kernel-ai-assistant/issues/860), [#866](https://github.com/NickMonrad/kernel-ai-assistant/issues/866)), learning something new ([#949](https://github.com/NickMonrad/kernel-ai-assistant/issues/949)), progress during a long task ([#1247](https://github.com/NickMonrad/kernel-ai-assistant/issues/1247)), nicer result cards ([#1249](https://github.com/NickMonrad/kernel-ai-assistant/issues/1249)), a better thinking bubble ([#964](https://github.com/NickMonrad/kernel-ai-assistant/issues/964)), saved documents ([#235](https://github.com/NickMonrad/kernel-ai-assistant/issues/235)), and reusing an earlier answer when you ask much the same question ([#49](https://github.com/NickMonrad/kernel-ai-assistant/issues/49)).
- **Smaller models:** a chat model of about 0.6B for small phones, once a good one exists ([#699](https://github.com/NickMonrad/kernel-ai-assistant/issues/699)), and LFM3 on another engine ([#1755](https://github.com/NickMonrad/kernel-ai-assistant/issues/1755)).
- **Skill store:** a store ([#29](https://github.com/NickMonrad/kernel-ai-assistant/issues/29)) and the whole plan ([#706](https://github.com/NickMonrad/kernel-ai-assistant/issues/706)). Making your own skill is in Build 23.5. Running other people's code in a Wasm sandbox is deferred. See [ADR-0018](adr/0018-extension-strategy.md).

## Not planned

- A llama.cpp backend. LiteRT-LM stays the engine for chat ([ADR-0004](adr/0004-resident-gemma-on-litert-lm.md)).
- Google Home ([#312](https://github.com/NickMonrad/kernel-ai-assistant/issues/312)) and Donetick ([#314](https://github.com/NickMonrad/kernel-ai-assistant/issues/314)).
- The first "dreaming" design, with light, REM and deep sleep stages and automatic pruning. [MEMORY_PLAN.md](MEMORY_PLAN.md) replaces it, and [#1831](https://github.com/NickMonrad/kernel-ai-assistant/issues/1831) replaces the self-healing profile ([#47](https://github.com/NickMonrad/kernel-ai-assistant/issues/47)).

---

## Done

Earlier versions of this page used phases instead of builds. This is what they delivered. The [specification](SPECIFICATION.md) says how it works now, and the [decision records](adr/README.md) say why.

- **Chat on the phone (Phase 1):** Gemma-4 running on the device, streamed answers, thinking mode and model downloads that resume.
- **Memory (Phase 2):** Jandal finds saved facts and past chats by meaning. It keeps core memories, which stay, apart from episodic memories, which are summaries of past chats. You can view, search and delete both. Arctic Embed replaced the first embedding model, EmbeddingGemma ([#1559](https://github.com/NickMonrad/kernel-ai-assistant/issues/1559)).
- **Quick commands (Phase 3):** a fast router handles alarms, timers, the torch, media and more without the model ([#353](https://github.com/NickMonrad/kernel-ai-assistant/issues/353)). Jandal asks for missing details, and asks you to confirm when it isn't sure what you meant ([#708](https://github.com/NickMonrad/kernel-ai-assistant/issues/708)).
- **Tools for the model:** native tool calling ([#372](https://github.com/NickMonrad/kernel-ai-assistant/issues/372)), instructions loaded only when needed ([#341](https://github.com/NickMonrad/kernel-ai-assistant/issues/341)), and speculative decoding on by default for faster answers ([#1613](https://github.com/NickMonrad/kernel-ai-assistant/issues/1613)).
- **Everyday skills:** weather, calendar, important dates, notes, Wikipedia, sums, and unit and currency conversion.
- **Lists:** two-level lists, a home-screen widget ([#1489](https://github.com/NickMonrad/kernel-ai-assistant/issues/1489)), and sync and sharing with Nextcloud Tasks ([#1539](https://github.com/NickMonrad/kernel-ai-assistant/issues/1539), [#1548](https://github.com/NickMonrad/kernel-ai-assistant/issues/1548)).
- **Meal planner:** plans you approve, recipes, favourites, cuisine choices ([#971](https://github.com/NickMonrad/kernel-ai-assistant/issues/971)), New Zealand food words such as capsicum and kumara ([#932](https://github.com/NickMonrad/kernel-ai-assistant/issues/932)), and swapping several days at once ([#931](https://github.com/NickMonrad/kernel-ai-assistant/issues/931)).
- **Voice:** offline speech recognition ([#1980](https://github.com/NickMonrad/kernel-ai-assistant/issues/1980)), local voices ([#2024](https://github.com/NickMonrad/kernel-ai-assistant/issues/2024), [#2117](https://github.com/NickMonrad/kernel-ai-assistant/issues/2117)), New Zealand place names ([#1852](https://github.com/NickMonrad/kernel-ai-assistant/issues/1852)), chat by voice, and "Hey Jandal" ([ADR-0011](adr/0011-wake-word-openwakeword-whisper-verifier.md)).
- **Look and feel:** Jandal's own colours and Kiwi personality ([#226](https://github.com/NickMonrad/kernel-ai-assistant/issues/226), [#225](https://github.com/NickMonrad/kernel-ai-assistant/issues/225)), and archiving, pinning and reordering chats ([#905](https://github.com/NickMonrad/kernel-ai-assistant/issues/905)).
- **Setup:** a first-run guide that asks before it downloads anything ([#1855](https://github.com/NickMonrad/kernel-ai-assistant/issues/1855)).

Web search is not on this list. Older versions of this page marked it done, but [#313](https://github.com/NickMonrad/kernel-ai-assistant/issues/313) was closed as a duplicate of [#407](https://github.com/NickMonrad/kernel-ai-assistant/issues/407), which is planned for Build 22. Today Jandal can't search the web.

---

## Technical stack

| Component | Technology |
|-----------|-----------|
| **Language** | Kotlin |
| **UI** | Jetpack Compose + Material 3 |
| **Min SDK** | API 35 (Android 15) |
| **Dependency injection** | Hilt |
| **Storage** | Room, plus sqlite-vec 0.1.9 on bundled SQLite 3.49.2 for vector search |
| **Chat model** | Gemma-4 E-4B / E-2B on LiteRT-LM |
| **Embeddings** | Arctic Embed M v1.5 (INT8) on LiteRT |
| **Quick commands** | `QuickIntentRouter` (regex, then a MiniLM classifier), then `IntentRecoveryOrchestrator` |
| **Tool calling** | LiteRT-LM native `@Tool` calls |
| **Speech recognition** | asr4all on ExecuTorch (offline), or Android's own |
| **Voices** | Piper, Inflect Micro, Kokoro (experimental) or Android's own |
| **Wake word** | openWakeWord on ONNX Runtime; Whisper tiny.en checks borderline detections |
| **Web search** | Not built yet ([#407](https://github.com/NickMonrad/kernel-ai-assistant/issues/407)) |
| **Wasm runtime** | None. Deferred by [ADR-0018](adr/0018-extension-strategy.md) |
| **Test phones** | Samsung Galaxy S23 Ultra (Snapdragon 8 Gen 2, 12 GB) and Galaxy S21 (Exynos, 8 GB). Both are dedicated, full test phones; the S23 Ultra is the default. |

[ADR-0020](adr/0020-release-scope-for-models-and-voices.md) lists which models and voices are in release builds. [`models/README.md`](../models/README.md) lists model files, sizes and sources.
