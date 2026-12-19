# Play Store listing copy (#1262)

**Status: DRAFT for owner review.** Nothing here is published or entered into Play Console. Copy only.
Screenshots and the feature graphic are planned in [`screenshot-plan.md`](screenshot-plan.md).

Every factual claim below was checked against the code, PRIVACY.md, TERMS.md or the README at the commit this
branch was cut from. The sources are in the hidden **Claim sources** section at the end. Do not paste that section
into Play Console.

## Character counts

Limits are from Play Console (app name 30, short description 80, full description 4,000).

| Field | Chars | Limit | Status |
|---|---:|---:|---|
| App title | 9 | 30 | OK |
| Short description (chosen) | 67 | 80 | OK |
| Full description | 3068 | 4000 | OK |

Counts are Python `len()` on the text in this file (Unicode code points), with the three alternatives at 73, 66 and 75, in that order. Re-check after any edit.

## App title

```
Jandal AI
```

## Short description

Chosen (recommended):

```
Kiwi-style AI assistant. Chat runs on your phone, not in the cloud.
```

Alternatives for the owner to choose from:

1. `On-device AI helper with a Kiwi attitude: lists, timers, chat and memory.`
2. `Chat, lists, timers and memory, with the AI running on your phone.`
3. `A friendly AI helper for lists, timers and chat. The AI runs on your phone.`

## Full description

Plain text, no emoji, no ALL CAPS, no superlatives or rankings, no keyword lists.

```
Jandal AI is a friendly assistant for Android with a Kiwi attitude. It helps with everyday things like lists, timers and quick questions, and it chats in plain, relaxed English.

The AI runs on your phone. Jandal's chat model is downloaded once and then runs on your device. Jandal does not send your chats to a cloud AI service to get answers.

Chat and memory
- Chat with Jandal in as many conversations as you like. Conversations are stored on your phone.
- Ask Jandal to remember things. Memories are stored on your phone. You can view and delete them in the app.
- Jandal finds memories by meaning, so you do not need the exact words.

Everyday tools
- Lists with groups and sub-items, for shopping, packing or anything else.
- Notes.
- Alarms, timers and the built-in clock.
- Date calculations, and unit and currency conversions.
- Meal plans: plan your meals, keep recipes and favourites, and send ingredients to a list.
- Media controls and the torch.
- Important dates, such as birthdays from your calendar, if you allow calendar access.

Messages, email and maps
Jandal can open a message, an email or a map for you in the app you choose. You check it and send it yourself.

Voice
Press to talk and hear spoken replies. Speech recognition uses models on your phone by default. Choose a voice in Settings. "Hey Jandal" is optional and off by default.

Features that use the internet
Once the models are downloaded, most of Jandal works without a connection. These features use the internet, and only when you use them:
- Weather: uses your approximate location (rounded to about 1 km), or a place name you type. These are sent to OpenStreetMap and Open-Meteo.
- Wikipedia: your search text is sent to Wikipedia.
- Currency: exchange rates are fetched from a network service. The amount stays on your phone.
- Downloads: the chat model and voice files come from Hugging Face and GitHub.
- Nextcloud (optional): connect your own Nextcloud server to sync the lists you choose. Other lists stay on your phone.
- Online speech recognition, if you turn it on in Settings.

Phone and downloads
Jandal needs Android 15 or newer. The first download is about 2.7 GB, or about 3.8 GB on phones with 10 GB or more of RAM. Use Wi-Fi. Optional voices and speech models are extra.
Jandal works best with 6 GB RAM or more. Phones with less memory can still run it, but replies may be slower.

Good to know
Jandal can get things wrong, including facts, times and conversions. Check anything important.
Do not rely on Jandal for medical, legal or financial decisions, or in an emergency. In an emergency, call your local emergency number.
On a locked phone, Jandal only reads personal information if you turn that on in Settings.

Privacy and terms
Read the privacy policy: [PRIVACY POLICY URL]
Read the terms of use: [TERMS URL]

Credits
Jandal AI is free and open source, under the Apache 2.0 licence. The chat model is Gemma 4 from Google, run with LiteRT-LM.

Support
Email jandal.ai.support@gmail.com, or use Report response in the app to email an assistant reply to us.
```

## Owner decisions and open items

1. **Download size threshold.** The code's flagship tier starts at 10 GB of RAM (`HardwareTier.kt`), and the larger model is used there. The site and the earlier draft say 12 GB+. The copy uses 10 GB to match the code. Confirm the wording.
2. **"Works best with 6 GB RAM or more".** Written as a recommendation, not a requirement, per the owner decision on #2678 (17 Dec 2026). The site still says "8 GB+ RAM recommended" and must be updated under #2676.
3. **Model sign-in.** README says some models are gated, but PRIVACY.md says no model in the current catalogue is gated. The copy says nothing about Hugging Face sign-in. The old draft's "does not ask you to create an account" line is left out, since nothing in the repo confirms it for the release build.
4. **Speech recognition wording.** The copy says models are used "by default". Online recognition is off by default. Verify on the release candidate (open item #1260).
5. **Kokoro.** Kokoro is experimental and optional, and is for high-end phones only (owner, 16 Dec). It is left out of the listing. Mention it only if the owner wants it.
6. **Wake word.** "Hey Jandal" is named, and is off by default (`WakeWordPreferences.heyJandalEnabled` defaults to false). The owner should confirm it is in the release build before this line stays.
7. **Calendar.** The copy says birthdays come from calendar access, which is requested at runtime (`READ_CALENDAR`). The old draft left calendar reads out. Confirm the owner wants them named.
8. **Placeholders.** The privacy policy URL, terms URL and support address are not yet set in Play Console. The support address is the one in PRIVACY.md and TERMS.md.
9. **Blocker from the old draft.** #1680 (in-app reporting of inappropriate responses) was marked `launch:blocking`. The copy mentions "Report response", which PRIVACY.md describes as shipped. Confirm #1680 status before publishing.
10. **Known launch limitations** (for the owner, not the listing): Android 15 only; replies can be slow on low-memory phones; the model can be wrong; Kokoro is experimental; some features need a network.

## Claim sources

Internal only. Do not paste into Play Console.

| Claim in the copy | Source |
|---|---|
| Chat model runs on the phone, no cloud LLM | `.omp/AGENTS.md` hard constraints ("No cloud LLM inference"); PRIVACY.md "Information kept on your device"; README "Brain" |
| Chats, memories, notes and lists stored on the phone | PRIVACY.md "Information kept on your device" and "Retention and deletion" |
| Memory found by meaning | README "Memory" (semantic recall, Arctic Embed sqlite-vec); site "Memory you can see" |
| View and delete memories | `docs/play-store/screenshots/README.md` (`05-memory.png`: delete buttons); site "Memory you can see" |
| Multiple conversations | README "Feature areas" (multi-conversation management) |
| Lists with groups and sub-items | README "Feature areas" (two-level parent/child groups) |
| Notes | README "Feature areas" (notes) |
| Alarms, timers, clock | README "Action" and "Feature areas"; screenshots `02`, `03` |
| Date calculations; unit and currency conversions | README "Feature areas" (date arithmetic, unit/currency conversion) |
| Meal plans, favourites, ingredients to lists | README "Feature areas" (meal planning, ingredient export to lists) |
| Media controls, torch | README "Feature areas" (media controls); `core/skills/.../RunIntentSkill.kt` and `IntentPolicyContracts.kt` (torch) |
| Birthdays from calendar, needs calendar access | `core/skills/.../natives/CalendarBirthdayLookup.kt`; `app/src/main/AndroidManifest.xml` (`READ_CALENDAR`); `core/permissions/.../CapabilityRegistry.kt` |
| Messages, email, maps open for the user to send | TERMS.md section 4; PRIVACY.md "Actions handed to other apps"; `.omp/AGENTS.md` (ACTION_SENDTO rule) |
| Push-to-talk, spoken replies, voice choice | README "Feature areas" (push-to-talk, TTS voices); PRIVACY.md "Speech, microphone, and wake word" |
| Speech recognition on the phone by default | PRIVACY.md "Speech, microphone, and wake word" (no fallback to device provider by default; "Use online speech recognition" is off by default) |
| "Hey Jandal" optional, off by default | `core/voice/.../WakeWordPreferences.kt` (`heyJandalEnabled` defaults to false); PRIVACY.md "Speech, microphone, and wake word" |
| Locked phone: personal reads need opt-in | `core/skills/.../intent/LockedActionGate.kt` (`personalReadsAllowed`); `LockedActionPreferences.kt` (opt-in defaults to false); #2673 |
| Weather: device location rounded to about 1 km; sent to Nominatim and Open-Meteo; place name typed | PRIVACY.md "Weather, location, currency, and Wikipedia"; `core/skills/.../natives/GetWeatherSkill.kt` (`roundDeviceLocationCoordinate`, 2 dp) |
| Weather fallback to MET Norway | PRIVACY.md (not in the listing, to keep it short) |
| Wikipedia search text sent | PRIVACY.md "Weather, location, currency, and Wikipedia" |
| Currency rates fetched; amount stays local | PRIVACY.md (Frankfurter: currency codes only; amount calculated locally) |
| Model and voice downloads from Hugging Face and GitHub | PRIVACY.md "Model and voice downloads"; README "Models and downloads" |
| Nextcloud sync for chosen lists only; own server | PRIVACY.md "Optional Nextcloud list sync"; README "Feature areas" |
| Online speech recognition is optional | PRIVACY.md "Speech, microphone, and wake word" |
| First download about 2.7 GB | `core/inference/.../download/KernelModel.kt`: E-2B 2,583,085,056 B + Arctic Embed 113,850,784 B + vocab 231,508 B = 2,697,167,348 B (about 2.7 GB); `DownloadConsent.autoQueueModels` queues E-2B on non-flagship tiers |
| About 3.8 GB on phones with 10 GB or more RAM | `KernelModel.kt`: E-4B 3,654,467,584 B + Arctic Embed + vocab = 3,768,549,876 B (about 3.8 GB); `HardwareTier.kt` FLAGSHIP at 10 GB. The site and old draft say 12 GB; see owner item 1 |
| Optional voices and speech models are extra | `DownloadConsent.firstRunEstimateBytes` (voice bytes added separately); README "Models and downloads" (Sherpa STT 72-220 MB, voices 64-116 MB) |
| Use Wi-Fi | `DownloadConsent.kt` (Wi-Fi only is the default download choice) |
| Works best with 6 GB RAM or more (recommendation) | `HardwareTier.kt` (MID_RANGE at 6 GB, LOW_POWER below); owner decision, #2678 comment (17 Dec 2026, corrected) |
| Android 15 or newer | `.omp/AGENTS.md` (Min SDK 35); `app/build.gradle.kts` (minSdk from version catalogue) |
| Jandal can get things wrong; not for medical, legal, financial, emergencies | TERMS.md sections 2 and 3 |
| Free and open source, Apache 2.0 | TERMS.md section 1 and 7; README "Licence" |
| Chat model is Gemma 4 from Google, LiteRT-LM | README "Tech stack" (Gemma-4 E-2B / E-4B LiteRT-LM); `docs/LEGAL_AND_ATTRIBUTION.md` |
| Email support and Report response | PRIVACY.md "Support emails" and "Actions handed to other apps"; TERMS.md section 9 |
| No telemetry or analytics SDKs | PRIVACY.md "Logs and sharing" (no analytics, advertising or crash-reporting SDKs). Not stated in the copy |

Not in the copy, and why:

- "Fully offline": not claimed. Several features use the network.
- Kokoro voice: experimental, high-end only (owner, 16 Dec). Not in the copy.
- "Works offline once downloaded" is worded as "most of Jandal", because weather, Wikipedia, currency and Nextcloud need a connection.
- Sign-in to Hugging Face and account creation: see owner item 3.
