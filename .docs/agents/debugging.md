# Debugging Workflow

Load this when debugging issues on device or emulator.

## Standard debugging commands

```bash
# Build and deploy
./gradlew assembleDebug
adb -s "$ANDROID_SERIAL" install -r app/build/outputs/apk/debug/app-debug.apk   # never ./gradlew installDebug

# Tail app logs
adb logcat -s KernelAI

# Clear logcat before a test run
adb logcat -c

# Capture screenshot
adb exec-out screencap -p > screenshot.png

# Check connected devices
adb devices

# Launch specific activity
adb -s "$ANDROID_SERIAL" shell am start -n ai.jandal.assistant.debug/com.kernel.ai.MainActivity
```

## Force the LOW_POWER tier on a debug build (#2426)

The debug-only override is read from `filesDir/debug_force_hardware_tier` and is ignored unless the app is debuggable.
Read the side effects in `HardwareProfileDetector.kt` (`DEBUG_FORCE_TIER_FILE`) first. Restart the app after writing it.

```bash
# Force LOW_POWER (CPU, E-2B, thinking off, AndroidTts default, ASR size L files swept if stored size is L)
adb -s "$ANDROID_SERIAL" shell "run-as ai.jandal.assistant.debug sh -c 'echo LOW_POWER > files/debug_force_hardware_tier'"
# Remove it after the test
adb -s "$ANDROID_SERIAL" shell "run-as ai.jandal.assistant.debug rm -f files/debug_force_hardware_tier"
```

## Log filtering

All app logging uses the `KernelAI` tag:

```bash
# All KernelAI logs
adb logcat -s KernelAI

# KernelAI + system errors
adb logcat KernelAI:E SystemError:E *:S

# Follow in real-time
adb logcat -s KernelAI -v time
```

## GPU/NPU-specific debugging

- Prefer physical-device validation (S23 Ultra, Snapdragon 8 Gen 2) for GPU/NPU flows
- Emulator cannot test hardware delegates
- Verify quantization via LiteRT Metadata Extractor — accidental FP32 OOMs 8GB devices
- Monitor GPU memory with `adb shell dumpsys gpu`

## Permission flow debugging

- Use explicit activities/services for launch testing
- Check runtime permission grants in Settings → Apps → Jandal AI → Permissions, or `adb -s "$ANDROID_SERIAL" shell dumpsys package ai.jandal.assistant.debug | grep permission`
- Test SMS, email, flashlight, DND with real device actions

## Common issues

| Symptom | Likely cause | Fix |
|---------|-------------|-----|
| OOM during model load | Model size, active backend, or competing native allocations | Check the selected model/backend and concurrent memory use before changing load order |
| No thinking tokens | Missing `extraContext` or Channel registration | Check both are present |
| Tool call crashes | Malformed JSON from E4B | Verify `tryExecuteToolCall()` fallback |
| Weight leaks | Conversation not closed properly | Check LeakCanary scope |
| Adreno reshape errors | Powers-of-2 token counts | Verify `safeTokenCount()` guard |

## Synthetic chat seeder (#2878, debug build only)

Fills a test phone with fictional chats, so the long-chat recall run (#2878) can be tested with many other chats present. That is where the #2875 bug showed (fixed in #2976): message search took the top hits across all chats, then filtered to the current one. Seeded messages go through the production path (`ConversationRepository.addMessage`, then `RagRepository.indexMessage`), so their embeddings are real. Nothing writes vector rows by hand.

Receiver: `com.kernel.ai.debug.seed.DebugChatSeedReceiver` (DUMP-gated, explicit component). Use `-n` as below.

```bash
RX=ai.jandal.assistant.debug/com.kernel.ai.debug.seed.DebugChatSeedReceiver

# SEED: chats 1..200 (default 40), turns 1..50 (default 6; a turn is one user message and one reply),
# seed (default 1), topic similar|mixed|competing (default similar). Replies "started" and seeds in the background.
# Integers must be sent with --ei; a --el or --es value for them is an error, not a default.
adb -s "$ANDROID_SERIAL" shell am broadcast -n $RX -a com.kernel.ai.debug.action.SEED_DEBUG_CHATS \
  --ei chats 40 --ei turns 6 --ei seed 7 --es topic similar

# Wait for completion: keep Jandal open in the foreground until the done line appears.
adb -s "$ANDROID_SERIAL" logcat -s KernelAI | grep 'debug_chat_seed done'
# -> debug_chat_seed done chats=40 messages=480 embedded=480 missing=0 complete=true

# STATUS: counts as JSON in the broadcast result (and in logcat).
adb -s "$ANDROID_SERIAL" shell am broadcast -n $RX -a com.kernel.ai.debug.action.STATUS_DEBUG_CHATS

# CLEAR: deletes only the seeded chats (id prefix debugseed-), with their messages, embeddings and episodic memories
# (episodic rows whose chat is already gone are removed too).
adb -s "$ANDROID_SERIAL" shell am broadcast -n $RX -a com.kernel.ai.debug.action.CLEAR_DEBUG_CHATS
```

Ready to run a recall test only when the done line says `complete=true` AND `seeded_chats` in STATUS equals the number you asked for. If Jandal was killed mid-run, the seed is partial: run CLEAR, then SEED again.

- Topics. `similar` makes shed and workshop chats with fact turns (a lathe nickname, a side gate code, a planning folder, a cool store set point, a repair café lead, a depot cage code). It is the milder case. `mixed` alternates those with everyday chats. `competing` is a deliberate worst case, not a model of a real phone: every chat talks about the six recall subjects with other values, in statements and in question-shaped messages close to the probes, so the planted fact has to compete with about ten near matches. Ranking measured on the host with all-MiniLM-L6-v2 (not Arctic, not on a phone) is in the PR body; the ranking with the app's own Arctic model must be confirmed on a phone.
- Values are deterministic for a given seed. They never match a value the recall driver can generate (`DriverValueGuard`, unit-tested, case-insensitive). The driver's pools are mirrored there, so update the mirror if the driver's pools change.
- Seeded chats never run generation, title generation or distillation. Each gets a fixed title and a distillation marker set after its last message, so the idle sweep skips it.
- SEED refuses with `seeded_chats_exist` when seeded chats already exist. Run CLEAR first.
- SEED and CLEAR share one lock: a SEED or CLEAR sent while another is running replies `busy`. STATUS can run at any time, but counts taken mid-seed are partial.
- STATUS counts "with embedding" as a `message_embeddings` Room row existing for the message. The vectors themselves live in the separate sqlite-vec database (`kernel_vectors.db`, written through JNI), and STATUS does not count them. A row without a vector would not show here. The done line uses the same Room-row check.

### Judging a #2875 fix with the seeder

Run the recall driver at the same driver seed in three conditions: `competing` seeded with 40 chats, `competing` with 200 chats, and no seeded chats. A fixed over-fetch should pass at 40 and fail at 200 (rank 1 needs more candidates than the fix fetches). Judge retrieval first, from the `rag_trace` lines: `own_message_injected` and `rag_after_chat_filter`. Judge recall second, from the answers. If a probe used `search_memory`, score it separately: that tool searches all chats by design, so its hits say nothing about same-chat retrieval.
