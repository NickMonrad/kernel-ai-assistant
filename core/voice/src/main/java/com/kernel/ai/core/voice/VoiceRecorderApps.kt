package com.kernel.ai.core.voice

/**
 * Packages of the system voice-recorder apps (#2108). While one of these is in the foreground Jandal
 * releases the wake mic, so the record press in the recorder is not refused. The only list to edit.
 *
 * Confirmation status:
 * - `com.sec.android.app.voicenote` (Samsung Voice Recorder): confirmed on the S21 (`VR#Recorder` logs).
 * - `com.google.android.apps.recorder` (Google Recorder): Play listing.
 * - `com.hihonor.soundrecorder` (Honor Recorder): APKMirror listing.
 * - `com.huawei.soundrecorder` (Huawei Sound Recorder): Uptodown listing and debloat list.
 * - `com.android.soundrecorder` (Xiaomi Recorder): APKMirror listing.
 * - `com.miui.soundrecorder`: NOT CONFIRMED. No listing checked names it. Kept so a MIUI build is
 *   covered if it uses this name; remove it if a device shows another package.
 */
object VoiceRecorderApps {
    val PACKAGES: Set<String> = setOf(
        "com.sec.android.app.voicenote",
        "com.google.android.apps.recorder",
        "com.hihonor.soundrecorder",
        "com.huawei.soundrecorder",
        "com.android.soundrecorder",
        "com.miui.soundrecorder",
    )
}
