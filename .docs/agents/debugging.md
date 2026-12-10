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
