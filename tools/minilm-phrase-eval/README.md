# MiniLM fast-path label measurement (#2256)

Host harness for the intent phrase corpus `app/src/main/assets/intent_phrases.json`. It reproduces the leave-one-out (LOO) method from #2253 with the shipped int8 MiniLM model through LiteRT on CPU. No device is needed for measurement.

```bash
uv sync --project tools/minilm-phrase-eval
uv run --project tools/minilm-phrase-eval python tools/minilm-phrase-eval/measure.py --out build/minilm-phrase-eval/after.json
uv run --project tools/minilm-phrase-eval pytest tools/minilm-phrase-eval -q -p no:cacheprovider
```

- `measure.py`: LOO over every phrase, fast-path hits at the router gate (`similarityThreshold`, read from `QuickIntentRouter.kt`), the 0.75-to-gate band, the probe files (default: all three), and the non-calendar corpus. `--phrases` measures a different corpus; `--probe` (repeatable) selects probe files; `--out` writes JSON to `build/` (gitignored).
- `probe_fast_path.json`, `probe_fast_path_2.json`, `probe_fast_path_3.json`: paraphrases with intended labels. Probe 1 was used for diagnosis in #2256 and is no longer held out. Probe 2 was measured and used only as a regression check. Probe 3 was written before any tuning and is the held-out probe for the final numbers; do not copy probe text into the corpus, and do not tune phrases against probe 3 once it has been measured. Write a new held-out probe for the next phrase change.
- `parity.py`: compares the host encoding with the committed `intent_phrase_vectors.bin`. Exits 1 when the committed vectors are stale.
- `test_fast_path_labels.py`: LOO hits must have zero wrong labels; probe wrong-label hits must be a subset of `KNOWN_PROBE_RESIDUALS`.

Regenerating the committed vectors requires the instrumented generator on a device; see `docs/minilm-intent-phrase-vectors.md`.
