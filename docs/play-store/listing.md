# Play Store listing copy (#1262)

**Status: live.** The app has been live on Google Play since 26 December 2026; 0.1.31 went to everyone on 30 December 2026. The short description below was entered in Play Console on 31 December 2026. This file does not say that any other field is live.
The copy was written for the first production release, 0.1.27 (main `3539d4121`). Screenshots, the feature graphic and the video
come later from a device; see [`screenshot-plan.md`](screenshot-plan.md).

The voice and structure follow the website (`site/index.html`). Every factual claim was checked against the code
on main, PRIVACY.md, TERMS.md or the README. The sources are in the internal **Claim sources** section at the end.
Do not paste that section into Play Console.

## Character counts

Limits are from Play Console (app name 30, short description 80, full description 4,000). Counts are `wc -m` on
the text in each code block, without a trailing newline. Re-check after any edit: the full description has only
6 characters to spare.

| Field | Chars | Limit |
|---|---:|---:|
| App name | 9 | 30 |
| Short description | 77 | 80 |
| Full description | 3994 | 4000 |

## App name

```
Jandal AI
```

Confirmed: it matches the website, the in-app name and the Play app already used for testing.

## Short description

Entered in Play Console on 31 December 2026. It replaces the earlier draft, "The AI assistant that stays on your phone." (the website headline, which is not the short description).

```
An offline AI assistant with Kiwi personality. Your chats stay on your phone.
```

## Full description

Plain text for Play Console: no markdown, no emoji, no ALL CAPS, no superlatives, no keyword lists. Section heads
are plain lines and lists use "- ". The first paragraph carries the pitch, because Play cuts the description off
behind "About this app".

```
Most AI assistants send what you say to the cloud. Jandal runs on your phone, so your chats and memories stay with you. It has a Kiwi personality and handles the everyday stuff: alarms, lists, messages and more.

A good yarn. A helping hand. Right on your phone. No sign-in, no account. Download the models once and the thinking happens on your phone.

What it can do
- Pick its personality. Full Jandal for all the slang, Half a Jandal (the default) for a lighter touch, or Boring AI Mode for plain replies.
- Knows its Kiwiana. Over 140 NZ sayings and cultural references, from "she'll be right" to "yeah, nah".
- Memory you can see. Search, review and add to what Jandal remembers.
- Lists and notes. Shopping lists, to-dos and quick notes. Sync the lists you pick with your own Nextcloud.
- Meal planning. Plan the week's dinners and turn the plan into a shopping list.
- Alarms, timers, reminders and a built-in clock.
- Important dates. Birthdays and other dates that matter, including birthdays in your calendar if you allow it.
- Calendar. Ask what's on, or say what's coming up and Jandal adds it to your calendar.
- Maps and places. Start navigation or find a coffee nearby.
- Messages and email. Jandal drafts them and opens them in your app. You check and send them yourself.
- Contact nicknames. Save what you call someone, like "Mum", then say "text Mum" or "call Mum". Calls dial straight away.
- Weather, Wikipedia and country facts.
- Conversions. Cups to millilitres, flour to grams, and currency.
- Torch and music controls.
- Make it yours. Use your phone's colours or the Jandal theme, set the text size, and add a chat wallpaper.

Voice and Hey Jandal
- Talk to Jandal and hear replies read aloud, with a selection of voices. Speech recognition runs on your phone by default.
- "Hey Jandal" is optional and off by default. Turn it on to start talking hands-free. Listening for it happens on your phone.
- Make Jandal your default assistant and Hey Jandal also works with the screen off or locked.

On a locked phone
Jandal sets timers and saves things, but it won't make calls, send messages, remove saved items or read out personal details. You can turn those on in Settings. Even then, Jandal reads a call, message or delete back to you and only goes ahead when you say yes.

What goes online
A few features use the internet, only when you use them or turn them on:
- Weather: your approximate location (rounded to about 1 km) or a place you type goes to OpenStreetMap and Open-Meteo, or MET Norway as a fallback.
- Country lookups: the country name goes to REST Countries.
- Wikipedia: your search goes to Wikipedia, sometimes with your home country added.
- Currency: the currency codes go to Frankfurter for exchange rates. The amount stays on your phone.
- Downloads: models and voices come from Hugging Face and GitHub.
- Nextcloud (optional): only the lists you pick, and only to your own server. Once on, sync runs in the background every 15 minutes.
- Online speech recognition (optional, off by default).

Good to know
- Needs Android 15 or newer.
- Works best with 8 GB of RAM or more.
- The first download is about 2.9 GB, or about 4 GB on phones with 12 GB of RAM or more, including a voice and a speech model. Make sure you have the space, and use Wi-Fi.
- English only.
- Hey Jandal keeps the microphone listening while it's on, which uses extra battery.
- Jandal can get things wrong, so check anything important. Don't rely on it for medical, legal or financial decisions. In an emergency, call your local emergency number, not Jandal.

Privacy policy: https://nickmonrad.github.io/kernel-ai-assistant/privacy/
Terms of use: https://nickmonrad.github.io/kernel-ai-assistant/terms/

Credits
Jandal's source code is open source (Apache 2.0). Some models and voices have their own licences. The chat model is Gemma 4 from Google. Gemma is a trademark of Google LLC.

Support
Email jandal.ai.support@gmail.com, or use Email support in the app's About screen.
```

## Owner decisions and open items

1. **Short description.** Entered in Play Console on 31 December 2026 (see the Short description section). The website headline is a different line.
2. **Download sizes.** Worked out from `KernelModel.kt` and the setup wizard's plan (decimal GB, as Android shows
   sizes): chat model E-2B 2.58 + embeddings 0.11 + speech model (asr4all M) 0.06 + Cori voice 0.12 = 2.87 GB,
   "about 2.9 GB". Flagship tier swaps in E-4B 3.65: 3.94 GB, "about 4 GB". Low-power phones use the built-in
   voice, so they download about 2.76 GB. The brief quoted 2.7 / 3.8 GB, but those figures leave out the voice and
   speech model; the site already says 2.9 / 4 GB (#2800).
3. **RAM wording.** "12 GB of RAM or more" is the marketed figure for the `HardwareTier` FLAGSHIP cut (10 GiB
   reported). "Works best with 8 GB" matches the MID_RANGE cut (6 GiB reported, which 8 GB phones meet; 6 GB
   phones report less and run on the CPU). `production-runbook.md` section 7 now says 8 GB to match the site and
   this listing.
4. **Under 8 GB.** The copy makes no claim about phones under 8 GB. The low-power tier has only been tested as a
   forced mode on the S21, not on a real phone with under 6 GB.
5. **English only.** The app has only default (English) resources and the router matches English phrasing.
6. **Gemma credit.** The site names Gemma 4, so the credit line keeps it with the trademark notice. Drop the
   line if you want no third-party marks in the description; the licences are in the app either way.
7. **Calendar events.** The code writes the event to the default calendar (after calendar permission) and
   confirms in chat. The copy says "Jandal adds it to your calendar", matching the site after #2800.
8. **Kokoro.** Experimental and for high-end phones only, so it is left out.

## Claim sources

Internal only. Do not paste into Play Console.

| Claim in the copy | Source |
|---|---|
| Opening paragraph, tagline, "What it can do" items | `site/index.html` (hero, "What it can do"), updated for the launch build in #2800 |
| Chat model runs on the phone, no cloud LLM | `.omp/AGENTS.md` hard constraints; PRIVACY.md "Information kept on your device" |
| Chats and memories stored on the phone | PRIVACY.md "Information kept on your device" and "Retention and deletion" |
| No sign-in, no account | No Jandal account exists; no model is gated (`KernelModel.kt`: every entry `isGated = false`), so no Hugging Face sign-in or token is needed |
| Personality modes: Full Jandal, Half a Jandal (default), Boring AI Mode | `feature/settings/.../ModelManagementScreen.kt` (`PersonaMode` labels) |
| Over 140 NZ sayings and cultural references | `core/inference/src/main/assets/nz_truth_memories.json` (170 entries) |
| Memory you can see: search, review, add | site "Memory you can see"; README "Memory" |
| Lists, notes; chosen lists sync to your own Nextcloud | README "Feature areas"; PRIVACY.md "Optional Nextcloud list sync" |
| Meal planning to a shopping list | README "Feature areas" |
| Alarms, timers, reminders, built-in clock | README "Action"; `QuickIntentRouter.kt` and `NativeIntentHandler.kt` (reminder intents; 0.1.27 notes, #2907, #2911) |
| Important dates, calendar birthdays if allowed | `core/skills/.../natives/CalendarBirthdayLookup.kt`; manifest `READ_CALENDAR` |
| Calendar event from a sentence | `NativeIntentHandler.kt` (`create_calendar_event` via `CalendarEventStore.insertEvent`) |
| Navigation, coffee nearby | `QuickIntentRouter.kt`; `AppLaunchIntents.kt` (`find_nearby`) |
| Messages and email drafted, user sends | `.omp/AGENTS.md` (ACTION_SENDTO rule); TERMS.md section 4; PRIVACY.md "Actions handed to other apps" |
| Contact nicknames; calls dial straight away | `ContactAliasesScreen.kt`; `ContactAliasRepository.kt`; `NativeIntentHandler.kt` (`ACTION_CALL`, by design) |
| Weather, Wikipedia, country facts; conversions incl. currency | `GetWeatherSkill.kt`; `CurrencyConversionService.kt`; site "Weather and facts", "Conversions" |
| Torch and music controls | `RunIntentSkill.kt`, `IntentPolicyContracts.kt`; README "Feature areas" |
| Make it yours: dynamic colour, text size, wallpaper | `core/ui/.../theme/Theme.kt` (`dynamicColor`); `ChatPreferences.kt` (`fontSize`, `wallpaperType`) |
| A choice of voices; speech recognition on the phone by default | `SherpaPiperVoice.kt` (release-visible voices); `VoiceInputPreferences.kt` (`allowOnlineSpeechFallback` defaults to false); default input uses on-device asr4all (`VoiceDefaultsProvisioner.needsAsr4all`) |
| "Hey Jandal" optional, off by default; hands-free | `core/voice/.../WakeWordPreferences.kt` (`heyJandalEnabled` defaults to false); `VoiceScreen.kt` ("Say \"Hey Jandal\" to start talking, hands-free.") |
| Wake-word listening happens on the phone | `OnnxWakeWordDetector.kt`; Hey Jandal classifier bundled in the app (`ReleaseAssetAttributionCatalog.kt`) |
| Default assistant: Hey Jandal works with the screen off or locked | `SetupWizardScreen.kt` "Default assistant" card text |
| Locked phone: timers and saves run; calls, messages, deletes and personal reads are off until turned on; HIGH actions then need a spoken yes | `core/skills/.../intent/LockedActionGate.kt` (`LockedActionPolicy.decide`, `PERSONAL_READS`, `questionFor`); `LockedActionPreferences.kt` (opt-in defaults to false); `LockedActionSettingsRowTest.kt` (Off text); #2673; 0.1.27 release notes |
| What goes online: weather, country lookups, Wikipedia, currency, downloads, Nextcloud, online speech | PRIVACY.md; site "Private by design"; hosts in code: `nominatim.openstreetmap.org`, `api.open-meteo.com`, `api.met.no`, `restcountries.com`, `en.wikipedia.org` (search text, sometimes home-country qualified: `QueryWikipediaSkill.kt` `homeQualifiedQuery`), `api.frankfurter.dev`, `huggingface.co`, `github.com` |
| Currency amount stays on the phone | `CurrencyConversionService.kt` (only rates are fetched) |
| Weather location rounded to about 1 km | `GetWeatherSkill.kt` (`roundDeviceLocationCoordinate`, 2 dp) |
| Nextcloud sync every 15 minutes once on | `NextcloudSyncWorker.kt` (periodic work); PRIVACY.md |
| Android 15 or newer | `gradle/libs.versions.toml` (`minSdk = "35"`) |
| 8 GB / 12 GB RAM wording | `core/inference/.../hardware/HardwareTier.kt` (FLAGSHIP at 10 GiB, MID_RANGE at 6 GiB, LOW_POWER on CPU) |
| About 2.9 GB, or about 4 GB, incl. a voice and a speech model | `KernelModel.kt` sizes; `DownloadConsent.autoQueueModels` and `firstRunEstimateBytes`; `SetupWizardViewModel.plannedVoicesFor` (Cori, 115.6 MB); `Asr4AllInstall.defaultSize` (M) |
| Use Wi-Fi | `DownloadConsent.kt` (Wi-Fi only is the default choice) |
| English only | `app/src/main/res` has only `values/` (no translations) |
| Hey Jandal uses extra battery | It runs an always-on microphone foreground service (`WakeWordService.kt`) |
| Can get things wrong; not for medical, legal, financial decisions or emergencies | TERMS.md sections 2 and 3 |
| Privacy policy and terms URLs | `LegalPrivacyScreen.kt` (`PRIVACY_POLICY_URL`, `TERMS_OF_USE_URL`) |
| Apache 2.0 source; models and voices have their own licences; Gemma credit | README "Licence"; `NOTICE`; `docs/LEGAL_AND_ATTRIBUTION.md` |
| Support email; Email support on the About screen | `AboutScreen.kt`; `SupportEmail.kt`; TERMS.md section 9 |

Not in the copy, and why:

- "Fully offline" or "100% private": not claimed. Several features use the network.
- "Free and open source" for the whole app: only the source code is Apache 2.0.
- Report response (long-press a reply): true, but cut for length.
- No analytics or crash-reporting SDKs (PRIVACY.md): true, but cut for length.
