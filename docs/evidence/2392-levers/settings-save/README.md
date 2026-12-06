# Settings save test (#2392 item 5): E-4B context window on S23U

Device: S23U (SM-S918B), `192.168.31.248:5555`, build debug `ai.jandal.assistant.debug`.
Start state each run: `cfgB` snapshot restored (`model_settings.gemma_4_e4b` = 8000), app relaunched via `am start` (monkey launches LeakCanary's launcher in this debug build, which was fixed for the runs). Focus checked as `ai.jandal.assistant.debug/com.kernel.ai.MainActivity` before every tap. DB read after force-stop by copying `kernel_db` + `-wal` + `-shm` off the device and querying on the host. Restored to cfgB after the tests.

## Results

| Case | Input path | Save enabled? | Tap result | DB `gemma_4_e4b` after | Persisted |
|---|---|---|---|---|---|
| a | Typed 4000, IME hidden with Back (no Done) | **No** (`enabled=false`, verified twice) | Tap on the disabled button did nothing | 8000 | No |
| b | Typed 4000, IME Done (label "4000 tokens"), Save & Restart | Yes | Save & Restart | **4000** | Yes |
| c | Dragged knob to far left (min, label "4000 tokens"), Save & Restart | Yes | Save & Restart | **4000** | Yes |
| d | Next engine load uses the saved value (`app_context_window`) | n/a | n/a | n/a | **Pending**: needs generation; battery 48%, gate is 50% |

`gemma_4_e2b` stayed at 8000 in every run. Save writes `topP` as float32 (0.95 becomes 0.949999988); that is a side effect of Save, not an edit.

## What this says about the hypothesis

- The hypothesis "typing a value and tapping Save without Done loses it" is **not** what happens. In case a, Save is disabled while the typed value is uncommitted, so it cannot be tapped at all. The uncommitted value is never written, which matches "lost", but the mechanism is a disabled button, not a lost tap.
- Pressing IME Done commits the value and enables Save (case b). The slider commits on drag (case c) without Done.
- The earlier `40002` value was not a Save bug: a swipe started on the open keypad at (540,1700) typed a stray digit. The field was clean 4000 in every later run (checked with the UI dump before any scroll).
- Save & Restart is not reproduced as a bug in these runs.

## Files

- `a-00-before.png`: first attempt, LeakCanary launcher (monkey launch). Not part of the test result.
- `a-01-typed-no-done.png`: case a, value typed, no Done.
- `a-02-after-scroll.png`: keypad covering Save; 40002 artefact from my swipe.
- `a-03-save-disabled.png`, `a-05-after-disabled-tap.png`: case a, Save disabled and the tap after it.
- `a-b1-typed4000-ime-hidden.png`: clean 4000, IME hidden, Save still disabled.
- `b-01-done-save-enabled.png`: case b, after Done, Save enabled.
- `c-00-before-slider.png`, `c-01-after-drag.png`: case c, before and after the drag.

Pending: case d (budget line `app_context_window` after the first generation with the saved E-4B value; battery gate).

Do not merge — wait for review.
