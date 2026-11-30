# MiniLM fast-path label measurement (#2256)

Host harness for the intent phrase corpus `app/src/main/assets/intent_phrases.json`. It reproduces the leave-one-out (LOO) method from #2253 with the shipped int8 MiniLM model through LiteRT on CPU. No device is needed for measurement.

```bash
uv sync --project tools/minilm-phrase-eval
uv run --project tools/minilm-phrase-eval python tools/minilm-phrase-eval/measure.py --out build/minilm-phrase-eval/after.json
uv run --project tools/minilm-phrase-eval pytest tools/minilm-phrase-eval -q -p no:cacheprovider
```

- `measure.py`: LOO over every phrase, fast-path hits at the router gate (`similarityThreshold`, read from `QuickIntentRouter.kt`), the 0.75-to-gate band, the probe files (default: all five), and the non-calendar corpus. `--phrases` measures a different corpus; `--probe` (repeatable) selects probe files; `--out` writes JSON to `build/` (gitignored).
- `probe_fast_path.json`, `probe_fast_path_2.json`, `probe_fast_path_3.json`, `probe_fast_path_4.json`, `probe_fast_path_review.json`: paraphrases with intended labels. None is held out any more. Probe 1 was used for diagnosis. Probe 2 is a regression check. Probe 3 was cleaned in `3eab3e069` (copies of probe 1 removed) but was measured during tuning. Probe 4 was measured against the baseline route output before the track, DND, and flashlight changes. `probe_fast_path_review.json` is the reviewer's 88-item set and was seen. Write a new held-out probe for the next phrase change.
- `parity.py`: compares the host encoding with the committed `intent_phrase_vectors.bin`. Exits 1 when the committed vectors are stale.
- `test_fast_path_labels.py`: manual classifier-level check, not wired into CI. LOO wrong-label hits must be in `ROUTE_HANDLED_LOO`; probe wrong-label hits must be in `KNOWN_PROBE_RESIDUALS`. Route-level behaviour is covered by `QuickIntentRouterFastPathAmbiguityTest` and the route harness.

Regenerating the committed vectors requires the instrumented generator on a device; see `docs/minilm-intent-phrase-vectors.md`.
