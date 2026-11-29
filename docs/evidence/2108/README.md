# #2108 evidence: Hey Jandal yields the mic to other recorders

Build: debug APK from `fix/2108-wake-yield-mic` (WakeMicContentionGate + AudioRecordingCallback), installed with `adb -s <serial> install -r`.
No personal data: test recordings were deleted from the phones after their audio tracks were checked. Logs are filtered to KernelAI/WakeRearm/AudioService lines.

## Verified on device

| Check | S21 (R5CR605B71K) | S23U (RFCW11265XH) |
|---|---|---|
| Wake service foreground, VOICE_RECOGNITION capture open before test | yes | yes |
| Camera video (camcorder intent) starts while Jandal listens | yes | yes |
| Jandal releases the mic when the camcorder starts | yes: silenced 20:59:54.495, release 54.499/54.523 | yes: silenced 21:02:30.090, release 30.105/30.161 |
| Camcorder records with a sound track | yes: AAC 48 kHz stereo, RMS about -26.7 dBFS | yes: AAC 48 kHz stereo, RMS about -30.7 dBFS |
| Jandal re-arms after the camcorder stops | yes: camcorder stop 21:00:45.695, Jandal capture 45.862 (167 ms) | yes: camcorder stop 35.348, Jandal capture 35.400 (52 ms) |
| Detector generation starts after re-arm | yes (`recording started` 21:00:45.859) | yes (`recording started` 35.399) |

Timeline lines: `s21-audio-recording-events.txt`, `s23u-audio-recording-events.txt`; service lines: `*-logcat-filtered.txt`.

## Not verified

- **Samsung Voice Recorder (S21):** covered only with the notification Pause action; see "Pause action run" below.
- **Wake phrase after re-arm:** one synthetic clip was detected after Resume (section 10 of `s21-pause-resume-run.txt`). No human speaker, distance or room test.
- **Phone call:** not tested.

## Other contender found

On the S21 at 20:59:33 `com.samsung.android.bixby.wakeup` (uid 1000) captured MIC for about 10 s. Its start silenced Jandal's capture, and Jandal paused until Bixby stopped (release 20:59:33.189, re-arm 20:59:43.868). If a system listener like this one stays open continuously, Jandal stays paused. Long-lived system captures need a policy decision before this ships.

## Known flap

Camera run on this build (section 7 of `s21-pause-resume-run.txt`) shows one release, not a flap. The 10 s silence hold removes the flap for a silence-caused release; the re-measured camera-start timing on the S21 is not separately recorded.

## Update: source filter and Samsung Voice Recorder (S21)

### Always-on source filter (owner rule, #2109)
Other apps' clients on `VOICE_RECOGNITION` do not pause Jandal by their presence (`WakeMicContentionGate.ALWAYS_ON_SOURCES`). If the audio server silences Jandal's capture while such a client is open, Jandal releases and probes again after a hold: 10 s, doubling to a 120 s cap while the silence repeats. Recorders on MIC/CAMCORDER and calls on VOICE_COMMUNICATION still pause it.

Limit: `AudioRecordingConfiguration` exposes the client's source, session id and silenced flag publicly. It does not expose the client uid or package (no public getter in the API 35 reference). The system listener `com.samsung.android.bixby.wakeup` (uid 1000) captured on **MIC**, so the source filter does not exclude it. Excluding it needs the uid, which needs a hidden API or a different signal. This is not built.
The filter also ignores the hidden HOTWORD source (1999), which is not a public constant.

### Samsung Voice Recorder on S21 with Hey Jandal on (`s21-recorder-*`)
- Granted RECORD_AUDIO and READ_MEDIA_AUDIO to `com.sec.android.app.voicenote` (owner-approved test-phone grant). Without READ_MEDIA_AUDIO it showed "allow permission in Settings".
- Attempts with Jandal listening (VOICE_RECOGNITION, uid 10649, not silenced):
  - 22:40:19 and 22:40:35: recorder reaches `prepareRecord`, then `AnotherRecordActive: true` at 21.216 and 36.468. It shows `ANOTHER_RECORDER_ALREADY_RUNNING` and cancels. No recorder capture is created in the audio server.
- Control with Jandal force-stopped (22:41:00): `AnotherRecordActive: false`, `RECORD_START` at 22:41:01, audio server shows MIC session for `com.sec.android.app.voicenote`.
- **Result: the recorder refuses before it opens a capture. Jandal never sees a recorder client, so it cannot yield in time.** The gate's callback path is not enough for this recorder.
- Built (#2109): a Pause action on the Hey Jandal notification releases the mic until the user taps Resume. The pause is in memory: it survives screen-off, not reboot or service restart. See "Pause action run".
- No recording file was saved (the control and attempts were force-stopped before save). Test data is not on the phone from this run.

Files: `s21-recorder-app-filtered.txt` (recorder's own log), `s21-recorder-kernelai-filtered.txt`, `s21-recorder-audio-events.txt`.

## Pause action run (S21, #2109)

Build: this branch, installed on the S21 (`s21-pause-resume-run.txt` has the log lines).

| Step | Result |
|---|---|
| Pause tapped | Jandal releases the mic (`paused by user — releasing wake mic`, 07:36:31.785). Notification: "Paused. Tap Resume to listen for Hey Jandal." |
| Samsung Voice Recorder records while paused | Yes. `AnotherRecordActive: false`, `setRecorderState - state : 2`. A 57.96 s clip saved (not kept on the device). Waveform shown in the recorder screen. |
| Recorder stop | The recorder logs `Enable System Sound` and `isSaveEnable`, but its MIC session stays open after stop (riid 91946991, uid 10279, still active 40 s later; no `rec stop`). Jandal stays paused. Notification: user-pause text ("Paused. Tap Resume to listen for Hey Jandal.") until Resume. |
| Resume tapped | Jandal re-syncs and stays paused, because the recorder still held the mic. This is correct behaviour for that state. |
| Recorder released (`am force-stop`) | Jandal re-arms: VOICE_RECOGNITION session for uid 10649 at 07:39:19; notification "Listening for wake word…". |

Camcorder and voice session on this build (`s21-pause-resume-run.txt` sections 7–8): camcorder start releases the mic once (no thrash) and Jandal re-arms after the camcorder stops (07:41:53). Voice session: yield 07:42:17.165, re-arm 07:42:22.165, the same second as Back. The 5 s is the session length, not a re-arm delay.

Recorder normal flow, no force-stop (`s21-pause-resume-run.txt` section 9): Stop, Home, Back and a Recents swipe do not close the recorder's MIC session. Windows tested: 118 s+ (Home), 97 s+ (Back), 75 s+ after the swipe (about 3.5 min after Stop in total). Only `am force-stop` closed it. Jandal stays paused until the mic is free, then re-arms on Resume (07:58:47, immediate). Documented as expected: Jandal waits for the mic.

Wake phrase after re-arm (section 10): one espeak-ng "Hey Jandal" clip played on the S23U (VLC, media volume 10, restored to 4). S21 logged `WakeWordDetector: detected (high confidence=0.792)` at 07:59:24.112 and yielded to the voice session. Synthetic voice, one playback, distance not measured.

Not verified in this run:
- Human speaker and distance or room tests; the wake rate.
- Phone call. Camcorder and voice session were run earlier (sections 7–8).
- Stream volumes 1, 2 and 5 changed by the recorder's start (`Disable System Sound`); pre-run values not recorded, so restoration is not verified. Current: stream 1 = 0, stream 2 = 11, stream 3 = 2, stream 4 = 11, stream 5 = 11. `mode_ringer` = 2 and `zen_mode` = 0 (unchanged). `stay_on_while_plugged_in` = 2 (unchanged).

## Run 2026-11-26: both phones, build 984707d0

Full filtered log lines and timestamps: `run-2026-11-26-both-phones.txt`. Pause and Resume were sent through the notification's own action buttons. No screenshots were taken or committed.

| Check | S21 (R5CR605B71K) | S23U (RFCW11265XH) |
|---|---|---|
| Pause from the notification releases the mic | yes, 18:19:26.385 | yes, 18:23:01.584 |
| Camcorder while paused: Jandal stays off | yes, 18:19:52.428 contention release; `not re-arming` 18:20:23.633 | yes, 18:23:21.399; `not re-arming` 18:23:33.496 |
| Resume from the notification re-arms | yes, 18:20:49.200 (detector 18:20:49.262) | yes, 18:23:55.706 (detector 18:23:55.722) |
| Camcorder while listening: silence-caused release and re-arm | yes: release 18:22:06.841 with the new message `audio server silenced wake capture — releasing wake mic`; re-arm 18:22:16.891 (10.05 s) | yes: release 18:24:12.698; re-arm 18:24:22.725 (10.03 s) |
| Spoken wake after Resume, clip from the other phone at media stream 15 | no. S23U clip, two playbacks: maxConfidence 0.0999 and 0.3033, threshold 0.65 | yes. S21 clip: detected 18:25:54.228 (high confidence 0.7936), yielded 18:25:54.336, re-armed 18:26:04.487 after Back |

Not verified:

- Human speaker and distance or room tests. One clip per direction, so no wake rate.
- Phone call.
- Samsung Voice Recorder on this build. Its results are from the earlier build (sections above).
- The S21 missed the clip played from the S23U in both attempts. The cause is not established (speaker placement, volume, or the clip). The result is asymmetric, so treat it as a real gap.

Incident: for one playback attempt I granted VLC storage access on the S21. VLC then scanned shared storage (about 280 "cannot open DVD" log lines). No file in that scan was opened by this run. The permission was revoked and VLC force-stopped. VLC's media library may hold entries from that scan.

Stream volumes, ringer, zen mode and stay-on were restored and checked against the values recorded before the run on both phones.

### Owner decisions (not decided in this run)

- Samsung Voice Recorder holds the mic after Stop until its process dies. Accept, or change?
- The user pause is memory-only. It survives screen-off, not reboot or a service restart. Accept?
- Bixby (`com.samsung.android.bixby.wakeup`) and other system MIC listeners have no uid in the public API, so the source filter cannot exclude them. Jandal pauses while they are open. Accept?
- Silence-caused release probes again after a 10 s hold, doubling to a 120 s cap while the silence repeats. Accept, or change the cap?
- Both phones now have evidence, but the S21-hears-S23U wake miss is open. Accept this PR with that gap, or block on it?
- Clear VLC's media-library data on the S21 after the scan incident?

## Phone-call check and S21 re-run (build versionCode 2406)

Filtered logs: `s21-callcheck-filtered-logcat.txt` (KernelAI, WakeRearm, AudioService, VR#Recorder lines only). Test recordings were deleted from the phone. Do Not Disturb was turned on for the run and set back to off.

| Check | Result |
|---|---|
| Phone call (MODE_IN_CALL) pauses and re-arms the wake mic | Unit-tested only (`WakeMicContentionGateTest`, 3 new cases). Not run on a real call. |
| Camcorder with Jandal listening | Released at 08:32:54.156 (`audio server silenced wake capture`), re-armed at 08:33:23.168 after the camera stopped. |
| Samsung Voice Recorder with Jandal listening | Refused: `AnotherRecordActive: true` at 08:29:06 and 08:34:51. |
| Samsung Voice Recorder after Jandal's notification Pause (08:29:43) | Recorded: `AnotherRecordActive: false` at 08:29:54, 20.7 s AAC mono saved, MIC for uid 10279. |
| Hey Jandal after Resume (08:31:00) | Not verified. Detector re-armed (`recording started` 08:31:00.428), but no `detected` line followed. The clip could not be played: opening it from the Voice Recorder shows an app chooser. |

Open questions for the PR:
- Samsung Voice Recorder refuses to start while Jandal listens. The recorder checks its own `AnotherRecordActive` before it opens a capture. A third-party app gets no signal to pause first, so Jandal's callback design cannot make the recorder start while Jandal listens. Only a user pause does that.
- Jandal logged `another app is recording — releasing wake mic` at 08:29:55 while the user pause was active. The gate re-ran its release during the pause. Not investigated.
- The S21 wake-after-Resume check is still open: the clip must be played through a player that starts on its own.

## Recorder watcher check (build versionCode 4951, S21 `R5CR605B71K`)

Filtered logs: `s21-recorder-watch-logcat.txt` (KernelAI, WakeRearm, AudioService, VR#Recorder, ForegroundMonitor lines, from `logcat -c` at 09:33). Usage Access was granted for the run with `appops set ai.jandal.assistant.debug GET_USAGE_STATS allow` and set back to `default` at cleanup (the baseline was "No operations"). No recording from this run was saved: the save dialog was cancelled. One recording from the fallback test (`Voice 261129_095222.m4a`, 09:52) was saved and deleted at cleanup. Do Not Disturb (`zen_mode`) was 1 at the start of the session and read 0 at cleanup. `settings put global zen_mode 1` did not stick. `cmd notification set_dnd priority` restored it to 1. The cause of the change is not established.

| Check | Result |
|---|---|
| Voice recorder in foreground releases the wake mic | 09:33:15.713 `WakeWordService: voice recorder in foreground — releasing wake mic`; detector stopped 09:33:15.728. |
| Samsung Voice Recorder records with Jandal listening | 09:33:22.771 `rec update … src:MIC not silenced pack:com.sec.android.app.voicenote` (uid 10279). `AnotherRecordActive: false` at 09:33:22.488. Recorded 13.8 s before Cancel. |
| Re-arm after the recorder leaves the foreground | Not at Home. The recorder kept its MIC session open after Stop, save dialog, Cancel and Home (no `rec stop` for riid 91964071). Jandal stayed paused, as the spec requires while another app records. `am force-stop com.sec.android.app.voicenote` closed the session at 09:34:32.044. The detector re-armed at 09:34:32.234 (`recording started`, VOICE_RECOGNITION uid 10649). This matches the earlier run: Stop, Home, Back and Recents do not close the MIC session. |
| Hey Jandal after the recorder closes | Re-arm proven, wake not detected. The recorder was closed by `am force-stop` at 09:34:32, and the detector re-armed then. Later clips were played through the debug `AcousticStimulusReceiver` on the S21 speaker. `natural_wake` (1.0 s) played 09:50:12, no `detected` and no gate summary captured. `hey_jandal` (1.21 s) played 09:51:20, `maxConfidence` 0.354 (threshold 0.65). `hey_jandal_pad` (3.21 s, volume 15) played 09:51:48, `maxConfidence` 0.038, `episodePeakRms` 13842. Not verified. The debug fixture `manifest.json` on the S21 was overwritten during these runs, so it lists only this run's clips. |
| Stray log at 08:29:55 during a user pause | Explained: the detector was already stopped by the user pause, and the gate's release logged a stop on a stopped detector. The log now says `wake mic already off (user pause)`. The message change is not device-verified in this run. |
| Usage Access fallback (no grant) | Verified on the S21. With the grant revoked and the service restarted (09:52:18), Samsung Voice Recorder was refused at 09:52:28 (`AnotherRecordActive: true`), with no `voice recorder in foreground` line. After Jandal's notification Pause (09:53:16 `paused by user — releasing wake mic`), the recorder got the mic at 09:53:32 (`AnotherRecordActive: false`, `rec update … MIC … pack:com.sec.android.app.voicenote`). It was stopped and cancelled at 09:53:48. Notification Resume (09:54:32) re-armed the detector (`recording started` 09:54:32.421). |

Gaps for the PR:
- The S23U has no evidence for this change. `.docs/agents/review-gates-voice.md` requires S23U evidence for voice changes.
- The wake-after-recorder detection is open. The S21 speaker playback did not reach the wake threshold, and the S23U route (VLC) failed earlier. Re-arm is proven, detection is not.
- The 1 s recorder poll (`RECORDER_FOREGROUND_POLL_INTERVAL_MS`) has no battery measurement.
- The watcher starts in `onStartCommand`. Granting Usage Access while the service runs needs a service restart.

Locks: `/tmp/jandal-s21.lock` (this run's second lock, 09:49) and `/tmp/jandal-s23u.lock` were released at cleanup. The S21 still runs the 4951 debug build.

## Recorder watcher check with Usage Access granted while running (build versionCode 4952, S21 `R5CR605B71K` and S23U `RFCW11265XH`)

The watcher now starts when Usage Access is granted while the service runs. It no longer waits for `onStartCommand`. Filtered log lines are from `logcat -c` before each step, with the `KernelAI`, `VR#Recorder` and audio-server `rec start`/`rec stop` lines (`dumpsys audio`) as the source of truth. Fixtures come from the owner's own recordings (local only, not in git). Clip IDs are neutral: `owner_hey_5` (4928 ms, from the owner's S21 recording `5. Hey jandal s21.m4a`) and `natural_wake`. The owner's recordings are not committed.

| Check | Result |
|---|---|
| Usage Access granted while running (S21) | 10:00:51.900 `WakeWordService: usage access present — voice recorder watcher running`. The grant came after the service started with access `default`. The service was not restarted. |
| Usage Access granted while running (S23U) | 10:02:16.060 same line. Not restarted. |
| Run A: S23U plays `owner_hey_5` (volume 8), S21 listens with Voice Recorder on the S21 | Recorder recording with Jandal released: `voice recorder in foreground — releasing wake mic` 10:01:01.978, detector stopped 10:01:02.004, `AnotherRecordActive: false` 10:01:05.157, MIC uid 10279 at 10:01:05.443. Recorder MIC session closed by `am force-stop` at 10:01:25.458. Detector re-armed 10:01:26.277. Playback started after re-arm. `WakeWordDetector: detected (high confidence=0.93)` at 10:01:43.405, then `yielding mic to voice session`. |
| Run B: S21 plays `natural_wake` (volume 8), S23U listens with Voice Recorder on the S23U | Recorder recording with Jandal released. The first attempt released at 10:02:24.126, which the audio server confirms (`rec stop` riid 7495). Its `KernelAI` log line was cleared by my own `logcat -c`. The MIC session opened at 10:02:36.916 (uid 10279). A repeat with a fresh recorder launch logged `voice recorder in foreground — releasing wake mic` at 10:03:14.382. The recorder recorded at 10:03:37.724 (`AnotherRecordActive: false`). Recorder MIC session closed by `am force-stop` at 10:04:18.681. Detector re-armed 10:04:18.822. Playback at 10:04:40.249 (S21 `completed`). `WakeWordDetector: detected (high confidence=0.80)` at 10:04:40.278. |
| Samsung Voice Recorder on the S23U records with Jandal listening | Yes, at 10:02:36.916 and 10:03:37.724 (`src:MIC not silenced`, uid 10279). The S23U Voice Recorder is the recorder for the voice-gate evidence. |
| Recorder close with a wake clip after the recorder closes | Met on both phones: S21 run A (`detected` 0.93) and S23U run B (`detected` 0.80). The recorder was closed with `am force-stop`. Stop, Cancel and Home do not close the MIC session. This was seen before in these runs. |

Caveats:
- Peak confidence is one clip per phone. The S21 `natural_wake` playback from the earlier run gave no detection. The clip, volume and placement all matter.
- The S21 `natural_wake.wav` was overwritten during an earlier push. It was restored from the S23U copy (sha256 `c144131e…`, 190542 bytes, 1984 ms). That copy matches the S23U manifest entry, and the restored file's sha was verified on the S21. The S21 `manifest.json` was rebuilt from the four files it lists, so it is not byte-identical to the original.
- The S23U recording screen is not idle during recording, so `uiautomator dump` fails there. The recorder was closed with `am force-stop`, not Stop/Save.
- The S21 Voice Recorder opened the debug app's `LeakLauncherActivity` at 10:01:25. Not investigated.
- S23U DND (`zen_mode`) reads 0. This run did not change it.

Cleanup: test recordings `Voice 261129_100314.m4a` (S23U) and `Voice 261129_100101.m4a` (S21) were created in this run and deleted. The owner's `Voice 261129_083443.m4a` was not touched. The S23U fixture `manifest.json` was restored (sha256 `55604882…`), and `owner_hey_5.wav` was removed from its fixture dir. Usage Access on the S21 is `default`. DND on the S21 reads 1. Both locks were released.

Open after this run: battery impact of the 1 s recorder poll is unmeasured. Each phone has one detection clip, so these peaks are not a rate.
