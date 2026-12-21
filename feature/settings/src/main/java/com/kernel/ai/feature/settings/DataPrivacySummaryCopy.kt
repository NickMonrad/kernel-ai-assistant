package com.kernel.ai.feature.settings

/**
 * Plain-English Data & Privacy Summary shown in Settings → About → Legal & privacy.
 * Must agree with the hosted policy (PRIVACY.md). Lines starting with "- " render as bullets.
 */
internal data class PrivacySummarySection(
    val heading: String,
    val lines: List<String>,
)

internal val DATA_PRIVACY_SUMMARY: List<PrivacySummarySection> = listOf(
    PrivacySummarySection(
        heading = "On your phone",
        lines = listOf(
            "Jandal's AI runs on your phone. Your chats, memories, notes, lists and settings are stored in Jandal on this phone and aren't backed up by Android. Jandal has no account and no analytics, advertising or crash-reporting tools.",
        ),
    ),
    PrivacySummarySection(
        heading = "What goes online, and when",
        lines = listOf(
            "- Weather: your approximate location (rounded to about 1 km), or a place you type, goes to OpenStreetMap and Open-Meteo, or MET Norway as a fallback.",
            "- Country lookups: the country name goes to REST Countries.",
            "- Wikipedia: your search goes to Wikipedia, sometimes with your home country added to find the right page.",
            "- Currency: only the currency codes go to Frankfurter. The amount stays on your phone.",
            "- Downloads: models and voices come from Hugging Face and GitHub. They see your IP address, not your chats.",
            "- Nextcloud (optional): only the lists you choose, only to your own server. Once on, sync runs in the background about every 15 minutes.",
            "- Online speech recognition (optional, off by default): your phone's speech service may send audio over the network.",
            "Jandal makes all of these connections over encrypted HTTPS. Online speech recognition is the exception: your phone's speech service handles that connection itself.",
        ),
    ),
    PrivacySummarySection(
        heading = "Permissions",
        lines = listOf(
            "Microphone, contacts, calendar, location and phone are used only for the feature you ask for, such as voice input, calling a contact, adding a calendar event or local weather. Allowing a permission doesn't mean Jandal uploads that data.",
        ),
    ),
    PrivacySummarySection(
        heading = "Sharing with other apps",
        lines = listOf(
            "Texts and emails open in your own messaging or email app, and you decide whether to send them. Maps, calls, music, web searches and the share sheet pass only what that action needs.",
        ),
    ),
    PrivacySummarySection(
        heading = "Support emails",
        lines = listOf(
            "Email support opens your email app with a diagnostic log, redacted by default. Nothing is sent unless you press Send. We keep support emails for up to 12 months after the last message, and delete them sooner if you ask.",
        ),
    ),
    PrivacySummarySection(
        heading = "Deleting your data",
        lines = listOf(
            "Delete chats, memories, notes and lists in the app, or clear Jandal's storage in Android settings. This doesn't remove anything already sent to the services above. For Nextcloud, use your server's controls.",
        ),
    ),
)
