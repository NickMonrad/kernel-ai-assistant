package com.kernel.ai.core.permissions

/** Destination id for Jandal's App Permissions screen. The app's nav host maps it to a route. */
const val APP_PERMISSIONS_DESTINATION = "app_permissions"

private const val APP_PERMISSIONS_TAIL = "Turn it on in Jandal Settings, under App Permissions."

/**
 * Plain-language reply when this capability is missing. Chat, the widget and Quick Actions all
 * speak or show this text, so it must read cleanly aloud: no ids, underscores or symbols.
 */
fun CapabilityKey.requiredReply(): String = when (this) {
    CapabilityKey.WeatherCurrentLocation ->
        "I need Location access for local weather. $APP_PERMISSIONS_TAIL Or ask for weather in a named city."
    CapabilityKey.DoNotDisturbControl -> "I need Do Not Disturb access to do that. $APP_PERMISSIONS_TAIL"
    CapabilityKey.ModifySystemSettings -> "I need permission to change settings to do that. $APP_PERMISSIONS_TAIL"
    CapabilityKey.ContactLookup -> "I need contact access to do that. $APP_PERMISSIONS_TAIL"
    CapabilityKey.HandsFreeCalling -> "I need phone access to make calls. $APP_PERMISSIONS_TAIL"
    CapabilityKey.CalendarLookup, CapabilityKey.CalendarWrite ->
        "I need calendar access to do that. $APP_PERMISSIONS_TAIL"
    CapabilityKey.VoiceInput, CapabilityKey.HeyJandal ->
        "I need microphone access to do that. $APP_PERMISSIONS_TAIL"
    CapabilityKey.DefaultAssistant -> "I need to be your default assistant to do that. Choose Jandal in Android Settings."
    CapabilityKey.JandalAlarmsTimers -> "I need permission to set alarms and timers. Allow it in Android Settings."
}

/**
 * True when the repair for this capability is a row on the App Permissions screen, so
 * [requiredReply] points there. Keys that are repaired elsewhere in Android Settings return false.
 */
val CapabilityKey.repairsInAppPermissions: Boolean
    get() = when (this) {
        CapabilityKey.WeatherCurrentLocation,
        CapabilityKey.DoNotDisturbControl,
        CapabilityKey.ModifySystemSettings,
        CapabilityKey.ContactLookup,
        CapabilityKey.HandsFreeCalling,
        CapabilityKey.CalendarLookup,
        CapabilityKey.CalendarWrite,
        CapabilityKey.VoiceInput,
        CapabilityKey.HeyJandal,
        -> true
        CapabilityKey.DefaultAssistant,
        CapabilityKey.JandalAlarmsTimers,
        -> false
    }
