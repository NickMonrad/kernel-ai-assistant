# Data Safety pre-audit: release manifest and network hosts

Refs #1679. Docs-only pre-audit of the merged **release** manifest against `PRIVACY.md` and
`docs/permissions/capability-registry.md`. No app code changed.

- Audited commit: `86e3443afea6aa48b4a62ead42694c07ecfb6890` (branch `docs/1679-data-safety-preaudit`).
- Merged release manifest: `app/build/intermediates/merged_manifest/release/processReleaseMainManifest/AndroidManifest.xml`, produced by `:app:processReleaseMainManifest` (BUILD SUCCESSFUL). Package `ai.jandal.assistant`, minSdk 35, targetSdk 36 (manifest lines 4-5, 7-8). The manifest reports versionCode 1 / versionName 0.1.1; that is the **local build default** (`app/build.gradle.kts:241-242`, `versionCode` property defaults to 1), not the shipped version. Release outputs use the Play-assigned versionCode at upload time.
- Dependency evidence: `:app:dependencies --configuration releaseRuntimeClasspath` output, 1533 lines.
- Facts only; each row cites a file:line source. Anything not verified from source is marked UNVERIFIED.

> **Update, 19 December 2026:** #2796 removed the Hugging Face sign-in, so the OAuth flow described below no longer exists. #2799 fixed the PRIVACY.md and capability-registry gaps this audit found (calendar writes, Nextcloud background sync, automatic downloads). The rest of this audit is left as written.

## (a) Permissions in the merged release manifest

Source manifest declarations: `app/src/main/AndroidManifest.xml` (line numbers below). Merged-manifest-only additions noted.

| Permission | Declared at | Feature that uses it (code) | PRIVACY.md | capability-registry.md |
|---|---|---|---|---|
| `INTERNET` | app/src/main/AndroidManifest.xml:6 | All network features: model/voice downloads, weather, currency, Wikipedia, Hugging Face OAuth, Nextcloud sync | Yes (throughout, "Features that connect to services") | No |
| `FOREGROUND_SERVICE` | :8 | `InferenceLoadingService`, `InferenceGenerationService`, `ClockAlertService`, `SpeechPlaybackService`, `WakeWordService`, WorkManager `SystemForegroundService` (merged manifest `<service>` entries) | Partial (wake-word foreground service described) | Yes ("Foreground microphone service") |
| `FOREGROUND_SERVICE_DATA_SYNC` | :9 | Model downloads via WorkManager (`SystemForegroundService` `foregroundServiceType="dataSync"`, merged manifest); also Play Asset Delivery `ExtractionForegroundService` (`foregroundServiceType="dataSync"`, `enabled="false"` in the merged manifest), contributed transitively by `com.google.android.play:ai-delivery:0.1.1-alpha01` (dependency output line 467) | No | No |
| `FOREGROUND_SERVICE_SPECIAL_USE` | :10 | `InferenceLoadingService`, `InferenceGenerationService` (`foregroundServiceType="specialUse"`, merged manifest) | No | No |
| `FOREGROUND_SERVICE_MEDIA_PLAYBACK` | :11 | `ClockAlertService`, `SpeechPlaybackService` (`foregroundServiceType="mediaPlayback"`, merged manifest) | No | No |
| `POST_NOTIFICATIONS` | :13 | Notifications incl. download progress, alarms/timers (`core/ui/.../DownloadNotificationGate.kt`, alarm receivers) | No | Yes (capability table, alarms row) |
| `ACCESS_NETWORK_STATE` | :15 | Metered-connection detection for downloads (#1855, comment at :14) | No | No |
| `ACCESS_COARSE_LOCATION` | :17 | GPS weather fallback (`core/skills/.../natives/GetWeatherSkill.kt`) | Yes (weather/location section) | Yes (capability table, weather row) |
| `com.android.alarm.permission.SET_ALARM` | :19 | Deprecated permission some OEM clock apps check (comment at :18); no Kotlin reference found | No | No (registry's `set_alarm` is the skill name, not this permission) |
| `USE_EXACT_ALARM` | :21 | Exact alarm scheduling (`app/src/main/java/com/kernel/ai/alarm/AlarmManagerClockScheduler.kt`). Play requires a separate exact-alarm declaration in App content (runbook §8.3) | No | Yes ("exact alarm scheduling", alarms row) |
| `USE_FULL_SCREEN_INTENT` | :23 | Full-screen alarm/timer takeover (`ClockAlertActivity`, merged manifest; `core/permissions/.../SystemSettingsRoutes.kt`) | No | Yes ("full-screen intent") |
| `RECEIVE_BOOT_COMPLETED` | :25 | Re-schedule alarms after reboot (`BootCompletedReceiver`, merged manifest) | No | Yes ("boot restore") |
| `VIBRATE` | :26 | Alarm/timer alerts (no direct Kotlin reference found; used by alert path) | No | No |
| `READ_CONTACTS` | :28 | Contact lookup for SMS/email/call by name (`core/skills/.../natives/NativeIntentHandler.kt`) | Yes ("read contacts or calendar entries") | Yes (capability table, contact lookup row) |
| `READ_CALENDAR` | :30 | Birthday lookup (`core/skills/.../natives/CalendarBirthdayLookup.kt`) | Yes (same sentence as contacts) | Yes (capability table, calendar lookup row) |
| `WRITE_CALENDAR` | :32 | Calendar event creation for "schedule ..." requests (`core/skills/.../natives/CalendarEventStore.kt`; added by commit `8ac614026`, #942/#1897) | **No** (policy mentions calendar reads only) | **No** (registry lists `READ_CALENDAR` only) |
| `RECORD_AUDIO` | :34 | Voice input, wake word (`app/src/main/java/com/kernel/ai/assistant/WakeWordService.kt`, `JandalVoiceInteractionSession.kt`) | Yes (speech/microphone section) | Yes (capability table, voice input + Hey Jandal rows) |
| `ACCESS_NOTIFICATION_POLICY` | :36 | Do Not Disturb control (`feature/settings/.../AppPermissionsViewModel.kt:209,247-248`) | No | Yes (special access, DND row) |
| `WRITE_SETTINGS` | :38 | Screen brightness changes (`feature/chat/.../ActionsScreen.kt:461,492,971`) | No | Yes (special access, modify-system-settings row) |
| `CALL_PHONE` | :39 | Hands-free calling (`NativeIntentHandler.kt:1659,1680`; `ActionsScreen.kt:249,253`) | Yes ("call action can hand a resolved number") | Yes (capability table, hands-free calling row) |
| `FOREGROUND_SERVICE_MICROPHONE` | :41 | Wake-word foreground service (`WakeWordService.kt`) | Yes (wake-word section) | Yes (Hey Jandal row) |
| `PACKAGE_USAGE_STATS` | :49 (AppOps, special access) | HONOR BKQ-N49 camera coexistence (`core/voice/.../HonorCameraCoexistence.kt`) | Yes (HONOR paragraph) | **No** (registry special-access row lists only notification policy and write settings) |
| `WAKE_LOCK` | merged manifest :96 only | Not declared in app source; contributed by `androidx.work:work-runtime` library manifest (verified in Gradle transform cache) | No | No |
| `ai.jandal.assistant.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` | merged manifest :98-103 only | Signature-level AndroidX permission for dynamic receivers; not declared in app source | No | No |

No `AD_ID`, advertising-ID, or broad storage permission appears in the merged release manifest.

## (b) Network hosts the app contacts

App-initiated HTTPS clients (single shared OkHttp client: `core/skills/.../di/NetworkModule.kt:16`; downloads via `HttpsDownload.kt`):

| Host | Feature | Initiation | Data sent | PRIVACY.md |
|---|---|---|---|---|
| `huggingface.co` | Model/voice downloads (`core/inference/.../download/KernelModel.kt:65,76,125,156,196,235-366`); OAuth authorize/token (`app/src/main/java/com/kernel/ai/auth/HuggingFaceAuthManager.kt:102-103`) | Downloads are **not only user-started in Settings**: after the user picks a download network, the app queues required models itself — `ModelDownloadManager.queueAutoDownloads` (`ModelDownloadManager.kt:133,148,230`), `WakeWordService.ensureWakeVerifierModels` (`WakeWordService.kt:905,1518`), `VoiceDefaultsProvisioner` (`core/voice/.../VoiceDefaultsProvisioner.kt`), and the setup wizard (`feature/chat/.../setup/SetupDownloadRows.kt`). OAuth: **dead code** — AppAuth and the exported `RedirectUriReceiverActivity` still ship in the release manifest, but no catalog model is gated (`KernelModel.kt:31-37` gated flag; no gated model in the catalog), so sign-in cannot be reached. Mark for removal or declaration | Download requests (no user data); OAuth code/token exchange; account name stored locally | Yes |
| `github.com` | Arctic Embed model download (`KernelModel.kt:87,97`); Piper voice packs from `github.com/k2-fsa/sherpa-onnx` releases (`core/voice/.../SherpaPiperVoice.kt:134`) | Downloads per the row above (user-started and auto-queued) | Download requests (no user data) | Yes ("Hugging Face or GitHub host") |
| Provider CDN hosts (download redirects) | Hugging Face and GitHub release downloads redirect to the provider's CDN (e.g. GitHub release assets, Hugging Face LFS CDN). Exact CDN hostnames are **not hardcoded in source** — they arrive in redirect `Location` headers; each hop is required to be HTTPS and redirects are followed one hop at a time (`core/inference/.../download/HttpsDownload.kt:15-23,57`). Specific hostnames: UNVERIFIED from source | Same as downloads | Download requests (no user data) | Partially ("rejects insecure download redirects"; CDN hosts not named) |
| `api.open-meteo.com` | Weather forecast + air quality (`GetWeatherSkill.kt:1338,1364,1559,1713`) | User-invoked weather request | Coordinates rounded to 2 dp | Yes |
| `air-quality-api.open-meteo.com` | Air quality (`GetWeatherSkill.kt:1682`) | User-invoked weather request | Coordinates rounded to 2 dp | Yes ("weather and air-quality data") |
| `geocoding-api.open-meteo.com` | `get-weather-city` skill (`core/skills/src/main/assets/skills/get-weather-city/index.html`) | User-invoked, typed place | Place name | Yes |
| `nominatim.openstreetmap.org` | Reverse geocoding + place search (`GetWeatherSkill.kt:1181,1269`) | User-invoked weather request | Coordinates (2 dp) / place name | Yes |
| `api.met.no` | MET Norway forecast fallback (`core/skills/.../natives/MetNorwayWeather.kt:30`) | User-invoked, only when Open-Meteo unavailable | Coordinates truncated to 4 dp; IP address received by provider | Yes |
| `api.frankfurter.dev` | Currency conversion (`core/skills/.../natives/CurrencyConversionService.kt:43-44`) | User-invoked conversion | Currency codes only; amount stays local | Yes |
| `en.wikipedia.org` | Wikipedia lookup (`core/skills/src/main/assets/skills/query-wikipedia/index.html:47,54,65,76`) | User-invoked lookup | Search text | Yes |
| `restcountries.com` | Country-capital lookup (`GetWeatherSkill.kt:1157`) | User-invoked weather flow | Country name | Yes ("REST Countries") |
| User-configured Nextcloud server | Optional list/task CalDAV sync (`core/memory/.../nextcloud/NextcloudCalDavClient.kt:235`; HTTPS-only, :214). Sync runs **in the background every 15 minutes** once enabled (`core/memory/.../worker/NextcloudSyncWorker.kt:76`, `PeriodicWorkRequestBuilder(15, TimeUnit.MINUTES)`), not only on user action | Optional, user-configured; background periodic once enabled | List/task content, username + app password (Basic auth) | Partially — PRIVACY.md says sync exchanges data "as you use sync"; it does not mention the 15-minute background worker |
| `nickmonrad.github.io` | Privacy Policy / Terms links (`feature/settings/.../LegalPrivacyScreen.kt:36-37`) | User-tapped links | None (page loads) | n/a (the policy itself) |

Handed to other apps via intents (not app-initiated requests; the chosen app/provider processes the data):

| Host | Feature | Source |
|---|---|---|
| `www.youtube.com`, `music.youtube.com` | Media search hand-off | `NativeIntentHandler.kt:1396,1470,1478` |
| `open.spotify.com` | Media search hand-off | `NativeIntentHandler.kt:1418` |
| `www.netflix.com` | Media search hand-off | `NativeIntentHandler.kt:1500` |
| `www.google.com/search` | Web search hand-off | `NativeIntentHandler.kt:1515,2865` |

PRIVACY.md covers these generically ("media actions may pass a search query to a media app or browser").

Not network calls (verified, listed to avoid false positives):

- `maoridictionary.co.nz`: prompt text (`core/inference/.../ModelConfig.kt:40,62,79`) and bundled memory asset source attributions (`core/inference/src/main/assets/nz_truth_memories.json`); no HTTP client.
- `data.linz.govt.nz`: attribution text only (`app/src/main/assets/legal/NOTICE.txt:200-201`).
- `sabredav.org`, `owncloud.org`: CalDAV XML namespace strings (`NextcloudCalDavClient.kt:33-34`).
- `example.com`: documentation sample in `MarkdownRenderer.kt:1430`.
- Android speech recognition / TTS: system services selected on device; no hardcoded host. PRIVACY.md covers provider behavior.
- **Optional online speech recognition**: when the user enables "Use online speech recognition" (Settings › Voice), voice audio is sent to the device's configured Android speech-recognition provider. The provider host is device- and provider-dependent and is not visible in app source (UNVERIFIED from source). PRIVACY.md covers this.
- **Support and report emails**: the in-app report response and Settings › About › Email support open the user's email app addressed to `jandal.ai.support@gmail.com` with device details (manufacturer, model, Android version, Jandal version/build/commit), the user's text, and an attached diagnostic log (redacted by default). Jandal does not send these itself; the chosen mail app/provider transmits them. PRIVACY.md covers both.

## (c) Analytics, crash-reporting, ads, advertising-ID dependencies

`./gradlew :app:dependencies --configuration releaseRuntimeClasspath` (1533 lines) grepped case-insensitively for `firebase`, `crashlytics`, `analytics`, `ads`, `sentry`, `play-services-ads`, `ad_id`, `mediation`: **zero matches**.

Google Play services components present (not analytics/ads): `play-services-location:21.3.0`, `play-services-base:18.5.0`, `play-services-basement:18.4.0`, `play-services-tasks:18.2.0` (dependency output lines 468-477, 1003-1010), used for Fused Location. Play Asset Delivery components present in the merged manifest. No advertising-ID permission in the manifest.

## (d) Debug-only components in the release manifest

None. `grep -c 'com.kernel.ai.debug'` on the merged release manifest: **0**. No `acoustic`, `stimulus`, or `journal` matches. The debug-only components in `app/src/debug/AndroidManifest.xml` (DUMP-gated receivers, sample renderer, wake rearm, and two exported providers) do not appear in the release manifest.

## (e) Discrepancies

| # | Item | Evidence | Severity |
|---|---|---|---|
| 1 | `WRITE_CALENDAR` declared in release manifest but mentioned by neither PRIVACY.md (calendar reads only) nor capability-registry.md (`READ_CALENDAR` only). Used for "schedule ..." event creation. Added after the Nov #1679 audit (commit `8ac614026`, #942/#1897), which is why that audit's permission list lacks it. | app/src/main/AndroidManifest.xml:32; `CalendarEventStore.kt`; PRIVACY.md "read contacts or calendar entries"; registry calendar row | **High** — Data Safety form and both docs must cover calendar writes |
| 2 | `PACKAGE_USAGE_STATS` covered by PRIVACY.md but absent from capability-registry.md special-access row (lists only notification policy and write settings). | app/src/main/AndroidManifest.xml:49; `HonorCameraCoexistence.kt`; registry "Special access" row | Low — doc gap in registry |
| 3 | `com.android.alarm.permission.SET_ALARM` declared; not mentioned in PRIVACY.md or registry (registry's `set_alarm` is the skill name). Deprecated OEM permission. | app/src/main/AndroidManifest.xml:19 | Low |
| 4 | `ACCESS_NETWORK_STATE` declared; not mentioned in either doc. No prompt; metered-connection detection for downloads. | app/src/main/AndroidManifest.xml:15 | Low |
| 5 | `WAKE_LOCK` and `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` enter the release manifest from AndroidX/WorkManager library manifests; not mentioned in either doc. | merged manifest :96, :98-103; work-runtime library manifest | Informational |
| 6 | Foreground-service types `DATA_SYNC`, `SPECIAL_USE`, `MEDIA_PLAYBACK` not mentioned in PRIVACY.md or registry (registry covers microphone FGS only). Play App content form requires FGS-type declarations (runbook §8.2). | app/src/main/AndroidManifest.xml:9-11 | Medium — Play declaration item |
| 7 | Media/search hand-off hosts are hardcoded (YouTube, Spotify, Netflix, Google search) while PRIVACY.md describes hand-offs generically. Generic wording covers the behavior. | `NativeIntentHandler.kt:1396,1418,1470,1478,1500,1515,2865` | Informational |
| 8 | Nextcloud sync runs in the background every 15 minutes once enabled (`NextcloudSyncWorker.kt:76`), but PRIVACY.md describes exchange as happening "as you use sync" and does not mention the periodic background worker. | `NextcloudSyncWorker.kt:76`; PRIVACY.md "Optional Nextcloud list sync" | **High** — policy wording understates background transmission |
| 9 | Hugging Face OAuth is dead code in release: AppAuth and the exported `RedirectUriReceiverActivity` ship in the release manifest, but no catalog model is gated, so sign-in is unreachable. Either remove the code or declare it. | merged manifest `RedirectUriReceiverActivity`; `HuggingFaceAuthManager.kt:102-103`; `KernelModel.kt:31-37` | Medium — unused exported component + undeclared flow |

No reverse discrepancy found: every network host and data flow in PRIVACY.md was confirmed present in code (section b). No analytics/crash/ads SDK contradicts the policy statement "no analytics, advertising, or crash-reporting SDKs" (section c).

## Owner changes before launch

- **PRIVACY.md and the capability registry**: document calendar WRITE (`WRITE_CALENDAR`, event creation for "schedule ..." requests); the Nextcloud 15-minute background sync; and automatic required downloads queued after the user picks a download network (`ModelDownloadManager.queueAutoDownloads`, `WakeWordService.ensureWakeVerifierModels`, `VoiceDefaultsProvisioner`, setup wizard).
- **Data Safety form**: approximate location shared with Open-Meteo, Nominatim and MET Norway; search text sent to Wikipedia and REST Countries; how to declare Nextcloud data (user-chosen server) and support emails (sent by the user's mail app to the developer).
- **Play declarations**: full-screen intent; exact alarms (`USE_EXACT_ALARM`); foreground-service types `dataSync`, `specialUse`, `mediaPlayback` and `microphone`.
- **Remove the Hugging Face OAuth code** (AppAuth, `HuggingFaceAuthManager`, exported `RedirectUriReceiverActivity`) or declare the flow; no catalog model is gated, so it is unreachable dead code.