# Jandal AI Privacy Policy

Jandal AI is an Android assistant that runs its language-model inference on the device. Some features you choose to use connect to online services or pass information to another app. This policy describes those code paths; it does not claim that every voice, location, or third-party service operates offline.

## Information kept on your device

Jandal stores app data in its local database and app storage. This can include conversations and messages, memories, notes, lists and their items, meal-planning data, contact nicknames you set up (with the contact's name, Android contact ID and phone number), preferences, and settings you create or change. Downloaded model and voice files are stored in app-specific storage. The app manifest disables Android app backup (`allowBackup=false`). This is not a promise that information already sent to another service or app is removed there.

Jandal's language-model inference uses models running on your device; the app does not send conversation prompts to a Jandal-operated cloud language-model endpoint. If you invoke a feature that uses an online service, the specific inputs needed for that feature may be sent as described below.

## Features that connect to services

### Speech, microphone, and wake word

Speech features require microphone access. Sherpa-ONNX speech recognition processes audio with local models, and Jandal can also use a local asr4all model, downloaded on demand, for offline speech recognition. Android native speech recognition uses the device's on-device recognizer. By default, Jandal does not fall back to the recognition provider configured on the device. If you turn on **Use online speech recognition** in Settings › Voice, Jandal uses Android speech recognition: voice commands retry with that provider when on-device recognition fails, and Hey Jandal and alarm commands use it directly. The provider may send audio over the network; the actual backend and processing then depend on the device and provider, and Jandal does not control or verify that provider's processing, retention, or deletion practices.

If you enable **Listen for Hey Jandal**, the app keeps a microphone foreground service active and analyses audio on-device to detect the wake phrase. When the wake phrase is detected, Jandal starts a voice command using the selected speech-recognition engine. The selected engine therefore determines whether command audio may be handled by an Android-provided recognition service. You can turn off the wake-word feature in the app and revoke microphone permission in Android settings.

On HONOR BKQ-N49, wake-word listening also requires the special Usage Access that you grant in Android settings. Jandal reads recent app-foreground events through Android to detect the stock HONOR Camera and release its microphone capture while the camera is in front. On other devices Jandal never asks for Usage Access. If you grant it there in Android settings, Jandal reads the same foreground events to detect a voice-recorder app in front and release the wake microphone while that app is open. Jandal processes those events in memory, retains only the resolved foreground package, and does not persist or transmit the usage-event history. You can revoke Usage Access in Android settings.

Spoken responses use the output engine selected in Settings. Android TTS delegates text to the Android text-to-speech engine selected on the device. Sherpa Piper and Inflect Micro use downloaded local voice/model files and can fall back to Android TTS when their local runtime or files are unavailable. Jandal does not control an Android speech engine's processing or retention practices.

### Weather, location, currency, and Wikipedia

For a user-invoked current-location weather request, Jandal obtains coarse location through Google Play services' Fused Location Provider and rounds latitude and longitude to 2 decimal places before sending them to OpenStreetMap Nominatim for reverse geocoding and Open-Meteo for weather and air-quality data. This is approximate location (about 1 km), not precise GPS coordinates. For a typed place, the native weather skill sends the place name to Nominatim search; the `get-weather-city` skill uses Open-Meteo geocoding. When Open-Meteo is unavailable, the native weather skill sends the same coordinates, truncated to 4 decimal places, to MET Norway (api.met.no) for the forecast and does not send air-quality requests there. MET Norway receives your IP address and a Jandal identifying User-Agent. A country-capital lookup sends the typed country name to REST Countries. Weather responses are cached locally. These requests use HTTPS. Jandal does not control or verify provider retention or deletion practices.

When you request a currency conversion, Frankfurter receives currency codes for its catalog and rate requests; the amount is calculated locally and is not sent in the request. When you request a Wikipedia lookup, Jandal sends the search text to Wikipedia over HTTPS. If the first search is ambiguous, Jandal may search again with your home country added (for example "Christchurch, New Zealand"). These requests are feature-specific and are not used to run the on-device language model. Jandal does not control provider retention or deletion. All of these requests use HTTPS.

### Model and voice downloads

After you choose a download network in setup (Wi-Fi only, or Wi-Fi and mobile data), Jandal downloads the files it needs without asking again: the chat model for your phone and the required embedding model, a speech recognition model once you accept the Terms of Use, and a Piper voice when that is your phone's default spoken voice. On a phone that is slow to speak with that voice, Jandal also downloads a medium-quality Piper voice. Choosing the Inflect Micro or Kokoro voice in setup downloads that voice's files. Turning on Hey Jandal also downloads a speech model it uses to check the wake phrase. Other models and voices download when you start them in Settings. Downloads use the network you chose, unless you choose **Use mobile data** for a single download.

Files come from Hugging Face (huggingface.co) and GitHub (github.com) over HTTPS, and Jandal rejects insecure download redirects. No account or sign-in is needed. These hosts, and the download servers they redirect to, receive your IP address and the file request. Downloaded model and voice files can be removed through the app's storage controls. Jandal does not control or verify file-host retention of request metadata.

### Optional Nextcloud list sync

If you configure a Nextcloud server and enable sync for a list, Jandal exchanges that list and its task items with the server using CalDAV. The server URL, username, and app password are saved in encrypted preferences backed by Android Keystore. Jandal can create, update, and delete corresponding remote list/task resources for those lists. Once a server is set up, Jandal syncs the lists that have sync turned on in the background about every 15 minutes when the phone has a network connection, when the app starts, and soon after you change one of those lists. If you share a synced list with other Nextcloud users, the name you search for is sent to your server, and the people you share with can see and edit that list. The Nextcloud server operator controls server-side access and retention.

Nextcloud login and CalDAV sync require HTTPS. Explicit HTTP is rejected before a connection is opened. Redirects are followed only to the same HTTPS origin (same host and effective port); redirects to HTTP or another origin are refused. The app's network security policy denies cleartext traffic.

### Actions handed to other apps

When you ask Jandal to use a device capability, it may pass the relevant text or destination to an Android app or service. Email and SMS actions open a composer with the chosen recipient and content; you decide whether to send. A Report response action opens an email composer containing the selected assistant reply, app version, model, and an editable reason. You choose whether to send it through your email app; Jandal does not send or retain the report. The report is addressed to jandal.ai.support@gmail.com. Map actions pass a destination or search query to Google Maps or another compatible maps app. A call action can hand a resolved number to Android's call action; media actions may pass a search query to a media app or browser. A podcast request, and a weather request handled as a device action, open a Google search in your browser with the show or place name. Those apps and their service providers handle information they receive under their own policies. When you ask Jandal to open an app, or to play something in a music app, it may look through the names of the apps in your phone's app list to find the right one. This happens on your phone, and Jandal does not save the list or send it anywhere.

### Files and sharing

The chat attachment picker can select an image, audio item, or file. In the current chat flow, Jandal reads the selected item's display name and adds its type and name to the chat text; it does not read the selected file's contents through that chat picker. Other user-selected file flows are separate: a wallpaper image can be copied into app storage, and Lists can import a Jandal list package selected through Android's document picker. When you export or share a list, note, or diagnostic bundle, Jandal passes the chosen content to the Android share sheet and the app you select.

Some features can read contacts or calendar entries when you grant the corresponding Android access and invoke the feature that needs them. When you ask Jandal to schedule something and you have granted calendar read and write access (`READ_CALENDAR` and `WRITE_CALENDAR`), Jandal adds the event through Android's calendar provider to the first calendar on your phone that is switched on and that Jandal can write to. The event contains the title, date and time, and any description or location you gave. If that calendar syncs with an online account, the account's sync service handles the event under its own policy. This access does not, by itself, mean that Jandal uploads your contacts or calendar.

### Logs and sharing

Jandal writes diagnostic messages while features run. Logs can contain request parameters and results, including text you entered, message recipients and contents, and assistant replies. Logs stay on your device unless you export them. The About screen offers a user-triggered **Export logs** action that can include recent process-exit information and current-process logs. Before export, Jandal redacts what it recognises as user content in the log (chat and message text, speech transcripts, list items, memory text, assistant replies, locations, account names, email addresses, and phone numbers), replacing it with `[redacted]`; technical details such as timings, feature names, and error codes remain. Redaction is pattern-based and may be incomplete, so review the contents before sharing. If you choose an app from Android's share sheet, that app receives the export and handles it under its own policy. The retained last-uncaught-exception file is installed only in debuggable builds, not release builds.
Jandal also keeps, on the device only, a summary of Hey Jandal wake-word counts, listening time and battery use for the last 7 days. It appears in Export logs, and in the log file attached to a support email that you choose to send; nothing else sends it. Its battery figures are for the whole phone, not Jandal alone.

The current release dependency inventory contains no analytics, advertising, or crash-reporting SDKs. This does not describe data handling by the Android speech provider or other external services.

### Support emails

Settings › About › **Email support** helps you report a problem. It opens your own email app with a message addressed to jandal.ai.support@gmail.com. Nothing is sent unless you choose to press Send in your email app, and you can edit or delete anything before then. The message contains:

- your phone's manufacturer and model, Android version, and the Jandal version, build type, and commit;
- what you type in the "What happened?" box;
- an attached log file, the same diagnostic export described above.

By default, the attached log is redacted as described above (pattern-based, so it may be incomplete). If you tick **Include my chats and messages**, that redaction is skipped, and the log can contain recent chat and message text, speech transcripts, list items, memory text, and assistant replies that were written to the log. The box is unticked each time you open the sheet.

Support emails are received in a Gmail inbox operated by the Jandal developer and are used only to investigate and fix the problem you report and to reply to you. They are not used for advertising or shared with anyone else, except where Google, as the email provider, processes them under its own policy. We keep a support email and its attachment only as long as needed to resolve your report and follow up, and delete it no later than 12 months after the last message in the conversation. To ask us to delete a support email sooner, email **[jandal.ai.support@gmail.com](mailto:jandal.ai.support@gmail.com)** from the same address. Your email app and provider keep their own copy of what you send under their own policies.

## Retention and deletion

Conversation history, notes, lists, and other saved local content remain in app storage until you delete them, use a feature-specific cleanup control, or an automatic cleanup described below applies. Archived conversations are automatically deleted according to the retention option in Chat preferences: 1, 3, 7, 14, or 30 days, or **Never**. The default is 7 days; cleanup runs periodically, so deletion may not happen at the exact cutoff time. Deleting a conversation also deletes its episodic memories, and so does this cleanup. Core memories are kept, including any saved from the conversation. For each memory saved from a chat, Jandal also stores which of your messages it came from and when you sent them, as internal IDs and times without the message text. A core memory keeps this record after its conversation is deleted. The record is deleted with the memory, and forgetting a message in chat removes that message from it. If you forget a message but the memory itself stays, the time you told Jandal the fact can stay with that memory. After you ask Jandal to forget something in chat, you can undo it for 10 minutes. For that, the app keeps a copy of what it forgot in its working memory only, not in storage. After 10 minutes it can't be brought back, and the copy is removed then, or as soon as the app next runs if your phone had paused it. It is removed sooner if you undo it, forget something else, delete a memory or a chat, or the app closes. Forgetting something hides the chat messages about it from Jandal but leaves them visible in the chat. Jandal then offers to delete those of them that state it, and deletes them only if you say yes. Your request to forget and Jandal's replies about it are deleted as well. A message deleted this way can't be brought back. A chat's title can still mention what you deleted until you rename or delete that chat. Archiving a conversation deletes nothing; restoring it before the cutoff keeps it and its memories. Jandal does not delete episodic memories because of their age or number. When a new memory is saved, it archives episodic memories that were saved more than 30 days ago and have not been used in the last 30 days, and any beyond the 500 most recently saved or used. An archived memory stays on your device and is still listed on the Memory screen, marked as archived, but Jandal does not use it in answers or memory search. The chat messages it came from are kept separately and can still be found. An archived memory stays until you delete it, ask Jandal to forget it, or its conversation is deleted, by you or by the cleanup above. Core memories are never archived or deleted automatically: they stay until you delete them. Meal plans and the shopping and recipe lists they create are deleted automatically 30 days after the plan is completed (up to 90 days in some cases) or 7 days after it is cancelled. Deletion controls are feature-specific; there is no single retention period for every category.

Deleting local app data does not delete content already sent to a speech, weather, lookup, maps, messaging, or other provider. For Nextcloud, use the server's controls to remove remote copies.

## Provider practices

Jandal does not control third-party services' or user-selected apps' collection, retention, or deletion practices. Their own policies govern information they receive. Provider-specific retention periods have not been verified and are not stated here.

## Changes to this policy

This policy may be updated when Jandal's features or the services it connects to change. The current version is published at this page with its effective date. Significant changes will be noted in the app's release notes.

## Your rights and how we use support emails

Jandal-AI, the developer named on our Google Play listing, is the data controller for the support and report emails described above. You can contact us at jandal.ai.support@gmail.com. We use a support or report email, and anything attached to it, only to answer you and to fix the problem you report. Our lawful basis is our legitimate interest in supporting and improving the app. We are based in New Zealand, which the European Commission and the UK recognise as giving adequate protection to personal data. Our email is hosted by Google (Gmail), so it may also be stored and processed in the United States and other countries. Google protects those transfers with safeguards such as the European Commission's Standard Contractual Clauses and the EU-U.S. Data Privacy Framework.

We do not run any server that receives your chats, memories, location or other app data. Some features send specific information, such as your approximate location for weather or your search text for Wikipedia, directly from your phone to the third-party services described above. We do not receive or keep that information. Apart from support and report emails, we hold no personal data about you.

Wherever you live, you can ask us to access, correct or delete a support or report email, to restrict how we use it, or to object to how we use it. Email jandal.ai.support@gmail.com and we will reply within one month. You can also complain to your local data-protection authority. In New Zealand that is the Office of the Privacy Commissioner, in the UK it is the Information Commissioner's Office, and in the EU it is the supervisory authority in your country.

## Children

Jandal AI is not directed at children. Its Google Play target audience is 18 and over. It does not knowingly collect personal information from children. The app has no accounts, and we receive no data from it except a support or report email that someone chooses to send. If we find that we hold personal information about a child under 18, we will delete it as soon as we become aware of it. If you believe a child has sent us personal information, email jandal.ai.support@gmail.com and we will delete it.

## Contact

Jandal AI is open-source software developed at [github.com/NickMonrad/kernel-ai-assistant](https://github.com/NickMonrad/kernel-ai-assistant). For privacy questions or requests, email **[jandal.ai.support@gmail.com](mailto:jandal.ai.support@gmail.com)**.

_Effective date: 21 December 2026._
