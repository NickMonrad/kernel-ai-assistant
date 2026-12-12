# Router golden phrase table

`golden.jsonl` holds one router phrase per line, with the route it should give. Both runners read it:

- JVM: `RouterGoldenTableTest` (`:core:skills`), run with `./gradlew :core:skills:testDebugUnitTest --tests '*RouterGoldenTable*'`.
- Device: `RouterGoldenTableDeviceTest` (`:app` androidTest), run with `am instrument`.

## Add a row

Add one line per phrase, keep the file sorted by `id`, and use a stable dotted id (`<area>.<shape>.<case>`). Never reuse an id.

```json
{"id":"lists.dont_forget_add.milk","phrase":"don't forget to add milk","expect":{"route":"intent","intent":"add_to_list","slots":{"item":"milk"}},"status":"pass","source":"owner","tags":[],"config":"regex"}
```

`phrase` is exactly what the user says. Keep curly apostrophes.

## Routes

| `expect.route` | Passes when |
|---|---|
| `intent` | `RegexMatch` with `intent`; each key in `slots` matches (trimmed, lower-cased) |
| `slot` | `NeedsSlot` for `intent`, missing slot `missing` |
| `classifier` | `ClassifierMatch` for `intent` (needs a fake-classifier config; none yet) |
| `fallthrough` | `FallThrough`, or an intent listed in `allowed`. `"bestGuess":null` also requires no best guess |
| `not` | any result except the `forbidden` intents |

## Statuses

- `pass`: must route as expected. A failure fails the build.
- `known_fail`: a measured failure with an `issue`. If it starts passing, the build fails until you change it to `pass`.
- `decision`: waits for an owner ruling. Reported, not scored.

`config` is `regex` (`QuickIntentRouter()`, no classifier). That is the only config the runners support so far.
