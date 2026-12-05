# MiniLM intent phrase vectors

## Bundled model provenance

The bundled `app/src/main/assets/minilm-l6-v2-int8.tflite` is the pre-converted INT8 TFLite asset from
`Nihal2000/all-MiniLM-L6-v2-quant.tflite`, introduced upstream by commit
`ad6c27c81b2c156925c1fb038d533f52f94ccd77`. Its SHA-256 is
`0aac5b0b76be23ab94f065a7fab6e0daead5e57f6ff7d55e19a2641d6a81f276`, matching the upstream
file identity and the asset bundled by Jandal in PR #409. The upstream repository records Apache-2.0
and identifies `sentence-transformers/all-MiniLM-L6-v2` as the source model.

`MiniLMIntentClassifier` uses the committed `app/src/main/assets/intent_phrase_vectors.bin` when its asset header matches the shipped `minilm-l6-v2-int8.tflite`, `vocab.txt`, and `intent_phrases.json`. The header binds the binary to the SHA-256 of each input; a payload SHA-256 detects corruption. A missing, stale, malformed, or corrupt vector file is logged and falls back to the existing runtime phrase builder.

The version-1 file uses big-endian integers and float32 values. Its 152-byte header contains the `JNDLMVEC` magic, format version, embedding dimension (384), intent and phrase counts, three 32-byte source hashes, and one 32-byte payload checksum. The payload stores each intent's UTF-8 name and phrase count, followed by that intent's row-major 384-float vectors. The current source has 39 intents and 538 phrases; the vector payload is about 807 KiB (538 × 384 × 4 bytes).

## Regenerate on an Android device

The opt-in instrumentation generator calls the production `MiniLMPhraseVectorizer`, computes all 538 vectors, then compares the output with the committed asset. Float vectors and scores can vary slightly across supported Interpreter runtime versions, so the generator uses bounded component/cosine/score checks (`0.014`, `0.9975`, `0.0025`, and `0.0085`). It requires exact top-one intent, confidence-threshold and ambiguity-margin decisions, classification intent, and router outcome; at most one second-ranked intent difference is allowed because the legacy TFLite 2.17 runtime already differed from the committed asset once in the measured 515-phrase corpus. The numeric bounds are rounded just above the observed TFLite 2.17 to LiteRT 2.1 deltas on API 35 x86_64. The generator is opt-in and not a CI gate; the host freshness test still enforces exact source hashes, asset shape, and payload integrity. It writes the generated artifact only to the target app's external files directory.

Build and install both debug APKs with a version code above the installed app. Use the approved device serial and direct instrumentation; do not run a Gradle `connected*` task, which can remove the target app after testing.

`3381` below is only an example; choose a value greater than the installed package's version code.

```sh
export ANDROID_SERIAL='DEVICE_SERIAL'
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest -PversionCode=3381
adb -s "$ANDROID_SERIAL" install -r app/build/outputs/apk/debug/app-debug.apk
adb -s "$ANDROID_SERIAL" install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
# Optional classifier readiness measurement; this does not open a chat or write conversation data.
adb -s "$ANDROID_SERIAL" shell am instrument -w \
  -e class com.kernel.ai.MiniLMIntentClassifierReadinessTest \
  ai.jandal.assistant.debug.test/com.kernel.ai.debug.inflect.InflectSpikeAndroidJUnitRunner
adb -s "$ANDROID_SERIAL" shell am instrument -w \
  -e class com.kernel.ai.MiniLMPhraseVectorAssetGeneratorTest \
  -e generate_minilm_phrase_vector_asset true \
  ai.jandal.assistant.debug.test/com.kernel.ai.debug.inflect.InflectSpikeAndroidJUnitRunner
```
Immediately pull the generated file from the debug app's external files directory, verify its inputs, then run the freshness test:

```sh
adb -s "$ANDROID_SERIAL" pull /sdcard/Android/data/ai.jandal.assistant.debug/files/intent_phrase_vectors.bin \
  app/src/main/assets/intent_phrase_vectors.bin
sha256sum app/src/main/assets/minilm-l6-v2-int8.tflite \
  app/src/main/assets/vocab.txt app/src/main/assets/intent_phrases.json \
  app/src/main/assets/intent_phrase_vectors.bin
./gradlew :app:testDebugUnitTest
```

`MiniLMPhraseVectorAssetFreshnessTest` fails when the generated asset is absent, its payload is damaged, its shape changes, or any source file changes without regenerating the vectors. Keep the bounded numeric, top-one, threshold, classification, and routing assertions enabled when regenerating; the host test validates staleness and format, not Interpreter output.

## Fast-path label measurement (#2256)

`tools/minilm-phrase-eval/` reproduces the leave-one-out (LOO) measurement from #2253 on the host with the shipped int8 model, without a device. The 0.85 router gate is unchanged. The phrase corpus goes from 515 to 538 phrases: on/off, flashlight, smart-home off, and silent/quiet mode siblings are added; `skip back one`, `skip backwards`, and `skip back a track` are removed because the router regex handles skip-back; `stop the music` moves to `stop_media`.

These numbers are classifier-only, with no router. Route-level results come from `QuickIntentRouter.route()` with a fixed classifier output (`QuickIntentRouterFastPathAmbiguityTest`, plus a host route harness that is not committed).

| Measure | origin/main (515) | This change (538) |
|---|---|---|
| LOO fast-path hits ≥ 0.85 / wrong label | 68 / 15 | 68 / 1 (`skip back`, router regex takes it first) |
| LOO band [0.75, 0.85): hits / wrong | 57 / 9 | 55 / 6 |
| All five probe sets (241 items) hits ≥ 0.85 / wrong label | not measured as one set | 66 / 6 (all six handled at route level, see the PR body) |
| Non-calendar corpus hits ≥ 0.85 | 25 | 26 |

Route-level residuals that predate this change and are not fixed here: `get_date` rows route to `get_time` (same handler in `NativeIntentHandler`, label mismatch only), and `quiet mode on or off` is caught by a smart-home regex. The #2292 residuals fixed in this PR (singular `the light` vs plural `the lights`, `deactivate/disable focus mode`, playlist/album captures, sound bar, DND negation and schedules) are listed in the PR body.

## Relabel "the light" (#2355)

The two singular "the light" rows that carried smart-home labels move to the flashlight intents: `can you turn off the light` -> `toggle_flashlight_off`, `can you turn on the light` -> `toggle_flashlight_on`. Plural "the lights" stays `smart_home_*`. Phrase count stays 538. Host measurement (`tools/minilm-phrase-eval/measure.py`), before -> after:

| Measure | Before | After |
|---|---|---|
| LOO top-1 accuracy | 0.6989 | 0.7007 |
| LOO fast-path hits ≥ 0.85 / wrong label | 68 / 1 | 70 / 3 |
| LOO band [0.75, 0.85): hits / wrong | 55 / 6 | 55 / 6 |
| Probe sets (241) hits ≥ 0.85 / wrong label | 66 / 6 | 66 / 6 |
| Probe band [0.75, 0.85) | 35 | 37 |
| Non-calendar corpus hits ≥ 0.85 / band | 26 / 13 | 27 / 13 |

The two new LOO wrong-label hits are each relabelled phrase matching its on/off sibling (0.888). The router takes both phrases first by regex (`RegexMatch toggle_flashlight_off` / `toggle_flashlight_on`, checked with a classifier-less `route()`), so they do not reach the classifier. They are listed in `ROUTE_HANDLED_LOO`.

Regeneration: the device generator (`MiniLMPhraseVectorAssetGeneratorTest`) ran on the S21 (`R5CR605B71K`) with `-PversionCode=6200` over installed 6016, `am instrument -w` with `InflectSpikeAndroidJUnitRunner`: `OK (1 test)`. The committed asset was stale (source hash mismatch), so the generator wrote a runtime-generated asset, which was pulled from `/sdcard/Android/data/ai.jandal.assistant.debug/files/intent_phrase_vectors.bin`. Source hashes: model `0aac5b0b…f276` (matches above), `intent_phrases.json` `0bee86ee…63bd`, `vocab.txt` `07eced37…38a3`, `intent_phrase_vectors.bin` `185f6675…db08` (827,320 bytes). `MiniLMPhraseVectorAssetFreshnessTest` passes. Host pytest in `tools/minilm-phrase-eval` passes (2 tests).
