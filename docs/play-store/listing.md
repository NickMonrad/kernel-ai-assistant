# Play Store listing copy (#1262)

**Status: DRAFT for owner review.** Nothing here is published or entered into Play Console. Copy only.
Screenshots and the feature graphic are planned in [`screenshot-plan.md`](screenshot-plan.md).

The voice and structure follow the website (`site/index.html`): its headline, tagline and opening line, its
Brain / Memory / Action framing, and its "What it can do" items. Every factual claim was checked against the code,
PRIVACY.md, TERMS.md or the README. The sources are in the internal **Claim sources** section at the end. Do not
paste that section into Play Console.

## Character counts

Limits are from Play Console (app name 30, short description 80, full description 4,000).

| Field | Chars | Limit | Status |
|---|---:|---:|---|
| App title | 9 | 30 | OK |
| Short description (chosen) | 42 | 80 | OK |
| Short description alt 1 | 49 | 80 | OK |
| Short description alt 2 | 66 | 80 | OK |
| Short description alt 3 | 67 | 80 | OK |
| Full description | 3810 | 4000 | OK |

Counts are Python `len()` on the text in the code blocks (Unicode code points, no trailing newline). The full
description count includes the two URL placeholders; the real URLs will change it a little. Re-check after any edit.

## App title

```
Jandal AI
```

## Short description

Chosen (the website headline; the owner can still swap it):

```
The AI assistant that stays on your phone.
```

Alternatives:

1. `A good yarn. A helping hand. Right on your phone.` (the website tagline)
2. `Chat, lists, timers and memory, with the AI running on your phone.`
3. `Kiwi-style AI assistant. Chat runs on your phone, not in the cloud.` (the earlier draft's pick)

## Full description

Plain text for Play Console: no markdown, no emoji, no ALL CAPS, no superlatives or rankings, no keyword lists.
Section heads are plain lines, and lists use "- ". The first three sentences carry the pitch, because Play
truncates the description behind "About this app".

```
Most AI assistants send what you say to the cloud. Jandal runs on your phone, so your chats and memories stay with you. It has a Kiwi personality and handles the everyday stuff: alarms, lists, messages and more.

A good yarn. A helping hand. Right on your phone. No sign-in, no account. Download the models once and the thinking happens on your phone.

Brain, memory, action
- Brain: the chat model runs on your phone, not in a cloud.
- Memory: what you tell Jandal stays on your phone, where you can see it.
- Action: alarms, lists, navigation, and messages drafted for you to check.

What it can do
- Pick its personality. Full Jandal for all the slang, Half a Jandal (the default) for a lighter touch, or Boring AI Mode for plain replies.
- Knows its Kiwiana. Over 140 NZ sayings and cultural references, from "she'll be right" to "yeah, nah".
- Memory you can see. Search, review and add to what Jandal remembers. Tell it about yourself once and it keeps that in mind.
- Lists and notes. Shopping lists, to-dos and quick notes. Sync the lists you pick with your own Nextcloud.
- Meal planning. Plan the week's dinners and turn the plan into a shopping list.
- Alarms, timers and a built-in clock.
- Important dates. Birthdays and other dates that matter, including birthdays in your calendar if you allow it.
- Calendar events from a sentence. Say what's on and Jandal adds it to your calendar.
- Maps and places. Start navigation or find a coffee nearby.
- Messages and email. Jandal drafts them and opens them in your app. You check and send them yourself.
- Contact nicknames. In People & Contacts, save what you call someone, like "Mum" or "my wife". Then say "text Mum" or "call my wife". Calls dial straight away.
- Weather, Wikipedia and country facts.
- Conversions. Cups to millilitres, flour to grams, and currency.
- Torch and music controls.
- Voice. Talk to Jandal and hear replies read aloud, in a choice of voices. Speech recognition runs on your phone by default. "Hey Jandal" is optional and off by default.
- Make it yours. Use your phone's colours or the Jandal theme, set the text size, and add a chat wallpaper.

What goes online
A few features use the internet, only when you use them or turn them on:
- Weather: your approximate location (rounded to about 1 km) or a place you type goes to OpenStreetMap and Open-Meteo, or MET Norway as a fallback.
- Country lookups: the country name goes to REST Countries.
- Wikipedia: your search goes to Wikipedia.
- Currency: the currency codes go to Frankfurter for exchange rates. The amount stays on your phone.
- Downloads: models and voices come from Hugging Face and GitHub.
- Nextcloud (optional): only the lists you pick, and only to your own server. Once on, sync runs in the background every 15 minutes.
- Online speech recognition (optional, off by default).
On a locked phone, Jandal only reads personal information if you turn that on.

What your phone needs
- Android 15 or newer.
- Works best with 8 GB of RAM or more. Phones with less can still run it, just more slowly.
- The first download is about 2.9 GB, or about 4 GB on phones with 12 GB of RAM or more, including a voice and a speech model. Use Wi-Fi.

Good to know
Jandal can get things wrong, so check anything important. Don't rely on it for medical, legal or financial decisions. In an emergency, call your local emergency number, not Jandal.

Privacy policy: [PRIVACY POLICY URL]
Terms of use: [TERMS URL]

Credits
Jandal's source code is open source (Apache 2.0). Some models and voices have their own licences. The chat model is Gemma 4 from Google, run with LiteRT-LM. Gemma is a trademark of Google LLC.

Support
Email jandal.ai.support@gmail.com, use Email support in the app's About screen, or long-press a reply and tap Report response to email us that reply.
```

## Owner decisions and open items

1. **Short description.** The website headline is chosen. Swap in an alternative if you prefer.
2. **Download size threshold.** `HardwareTier.kt` gives the larger model to phones reporting 10 GiB or more of
   total RAM. Phones sold as 12 GB report about 11 GiB, and phones sold as 8 GB report under 8 GiB, so "12 GB of
   RAM or more" is the marketed figure people will recognise. The site uses the same wording.
3. **"Works best with 8 GB of RAM or more".** A recommendation, not a requirement. Phones with less still run it,
   more slowly. This matches the site.
4. **Speech recognition wording.** "Runs on your phone by default" follows PRIVACY.md. Verify on the release
   candidate (open item #1260).
5. **Kokoro.** Experimental and for high-end phones only (owner, 16 Dec), so it is left out.
6. **Placeholders.** The privacy policy and terms URLs are not set yet.
7. **Calendar events.** The site says you "confirm it in your calendar app", but the code writes the event
   straight to the default calendar (after calendar permission) and confirms in chat. The copy says Jandal adds
   it to your calendar. The site line may need the same fix under #2676.
8. **Known launch limitations** (for the owner, not the listing): Android 15 only; replies can be slow on
   low-memory phones; the model can be wrong; some features need a network.

## Claim sources

Internal only. Do not paste into Play Console.

| Claim in the copy | Source |
|---|---|
| Opening line, tagline, Brain / Memory / Action, "What it can do" items | `site/index.html` (hero, "A simple idea", "What it can do") |
| Chat model runs on the phone, no cloud LLM | `.omp/AGENTS.md` hard constraints ("No cloud LLM inference"); PRIVACY.md "Information kept on your device"; README "Brain" |
| Chats and memories stored on the phone | PRIVACY.md "Information kept on your device" and "Retention and deletion" |
| No sign-in, no account | PRIVACY.md "Model and voice downloads; Hugging Face sign-in" (sign-in optional; no model in the current catalogue is gated); no Jandal account exists in the app |
| Personality modes: Full Jandal, Half a Jandal (default), Boring AI Mode | `feature/settings/.../ModelManagementScreen.kt` (`PersonaMode` labels; "Half a Jandal is the default") |
| Over 140 NZ sayings and cultural references | `core/inference/src/main/assets/nz_truth_memories.json` (170 entries); `jandal_vocab.json` (sayings such as "sweet as"); site "Knows its Kiwiana" |
| Memory you can see: search, review, add | site "Memory you can see"; `docs/play-store/screenshots/README.md` (`05-memory.png`); README "Memory" |
| Lists, notes; chosen lists sync to your own Nextcloud | README "Feature areas"; PRIVACY.md "Optional Nextcloud list sync" |
| Meal planning to a shopping list | README "Feature areas" (meal planning, ingredient export to lists) |
| Alarms, timers, built-in clock | README "Action" and "Feature areas"; screenshots `02`, `03` |
| Important dates, birthdays from calendar if allowed | `core/skills/.../natives/CalendarBirthdayLookup.kt`; `AndroidManifest.xml` (`READ_CALENDAR`, `READ_CONTACTS`); owner decision on PR #2792 (19 Dec) |
| Calendar event from a sentence, added to the calendar | `core/skills/.../natives/NativeIntentHandler.kt` (`create_calendar_event` inserts through `CalendarEventStore.insertEvent` after calendar permission, then replies with a confirmation). The site's "then confirm it in your calendar app" does not match the code, so the copy does not repeat it |
| Navigation, coffee nearby | site "Maps and places"; `core/skills/.../QuickIntentRouter.kt` and `AppLaunchIntents.kt` (`find_nearby`) |
| Messages and email open in the user's app; user checks and sends | TERMS.md section 4; PRIVACY.md "Actions handed to other apps"; `.omp/AGENTS.md` (ACTION_SENDTO rule) |
| Contact nicknames: saved in People & Contacts; "text Mum", "call my wife"; calls dial straight away | `feature/settings/.../ContactAliasesScreen.kt` ("Add contact alias", "What do you call them?", e.g. mum, wife, boss); `core/memory/.../ContactAliasRepository.kt`; `NativeIntentHandler.kt` (alias resolved first, strips "my"/"the"; `ACTION_CALL` dials at once, by design); `ContactLookupRecovery.kt` (an unknown relationship word offers the add-alias flow) |
| Weather, Wikipedia, country facts; conversions incl. currency | site "Weather and facts", "Conversions"; README "Feature areas" |
| Torch and music controls | README "Feature areas" (media controls); `RunIntentSkill.kt` and `IntentPolicyContracts.kt` (torch) |
| Voice; speech recognition on the phone by default | PRIVACY.md "Speech, microphone, and wake word" ("Use online speech recognition" off by default) |
| A choice of voices | `feature/settings/.../SpeakingSection.kt` (voice list); `screenshot-plan.md` shot 7 (Cori, Northern English Male, Jenny). Kokoro is high-end only, so the copy names no voice |
| "Hey Jandal" optional, off by default | `core/voice/.../WakeWordPreferences.kt` (`heyJandalEnabled` defaults to false) |
| Make it yours: phone colours or Jandal theme, text size, chat wallpaper | `core/ui/.../theme/Theme.kt` (`dynamicColor`); `core/memory/.../prefs/ChatPreferences.kt` (`fontSize`, `wallpaperType`) |
| Weather: location rounded to about 1 km or typed place; OpenStreetMap, Open-Meteo, MET Norway fallback | PRIVACY.md "Weather, location, currency, and Wikipedia"; `GetWeatherSkill.kt` (`roundDeviceLocationCoordinate`, 2 dp) |
| Country lookups via REST Countries | PRIVACY.md (country-capital lookup); `GetWeatherSkill.kt` (`restcountries.com`) |
| Wikipedia search text sent | PRIVACY.md "Weather, location, currency, and Wikipedia" |
| Currency: codes go to Frankfurter for rates; amount stays local | `core/skills/.../natives/CurrencyConversionService.kt` (`api.frankfurter.dev/v1/latest` and `/v1/currencies`; "ECB reference rate via Frankfurter"); PRIVACY.md (Frankfurter: currency codes only) |
| Model and voice downloads from Hugging Face and GitHub | PRIVACY.md "Model and voice downloads"; README "Models and downloads" |
| Nextcloud: chosen lists, own server, background sync every 15 minutes once on | PRIVACY.md "Optional Nextcloud list sync"; `core/memory/.../worker/NextcloudSyncWorker.kt` (periodic work) |
| Online speech recognition optional, off by default | PRIVACY.md "Speech, microphone, and wake word" |
| Locked phone: personal reads need opt-in | `core/skills/.../intent/LockedActionGate.kt` (`personalReadsAllowed`); `LockedActionPreferences.kt` (defaults to false); #2673 |
| Android 15 or newer | Min SDK 35 (`.omp/AGENTS.md`; version catalogue) |
| Works best with 8 GB of RAM or more (recommendation) | `HardwareTier.kt` (MID_RANGE at 6 GiB reported, which phones sold as 8 GB meet); site "What your phone needs" |
| About 2.9 GB first download, about 4 GB on 12 GB+ phones, incl. a voice and a speech model | `KernelModel.kt` (E-2B or E-4B, Arctic Embed, vocab) plus the default voice and speech model (`DownloadConsent.firstRunEstimateBytes`); `HardwareTier.kt` FLAGSHIP; Opus review on PR #2792 |
| Use Wi-Fi | `DownloadConsent.kt` (Wi-Fi only is the default download choice) |
| Can get things wrong; not for medical, legal, financial decisions or emergencies | TERMS.md sections 2 and 3 |
| Source code open source (Apache 2.0); models and voices have their own licences | README "Licence"; TERMS.md sections 1 and 7; `docs/LEGAL_AND_ATTRIBUTION.md`; `NOTICE` |
| Gemma 4 from Google, LiteRT-LM; Gemma trademark | README "Tech stack"; `docs/LEGAL_AND_ATTRIBUTION.md` |
| Support email; Email support on the About screen | `feature/settings/.../AboutScreen.kt` ("Email support" row and sheet); `SupportEmail.kt`; PRIVACY.md "Support emails"; TERMS.md section 9 |
| Report response: long-press a reply, tap Report response, email that reply | `feature/chat/.../ChatScreen.kt` (`combinedClickable(onLongClick)` and `MarkdownContent(onLongPress)` open the message menu; "Report response" item on finished assistant replies); `ReportResponse.kt` (`buildReportResponseIntent`, pre-filled email the user sends); PRIVACY.md "Actions handed to other apps"; README "Privacy model" |

Not in the copy, and why:

- "Fully offline": not claimed. Several features use the network.
- "Free and open source" for the whole app: not claimed. Only the source code is Apache 2.0; models and voices
  have their own licences.
- Kokoro voice: experimental, high-end only (owner, 16 Dec).
- No analytics or crash-reporting SDKs (PRIVACY.md "Logs and sharing"): true, but left out to keep the copy short.
