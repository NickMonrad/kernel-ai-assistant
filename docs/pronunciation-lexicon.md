# Pronunciation lexicon (#1852)

Whole-word respellings applied to text before the Piper, Inflect and Kokoro voices speak it. Inflect (#2685) uses the same eSpeak data as Piper but its phonemizer is set to `en-us`, so Piper respellings are read as American English there.

## Where it lives

- Data: `core/voice/src/lexicon/assets/pronunciation_lexicon.json`. The module keeps the
  `#769` override that clears `src/main/assets`, and adds this directory as an extra asset source.
- Code: `core/voice/src/main/java/com/kernel/ai/core/voice/PronunciationLexicon.kt`.
  Applied in `SherpaSpeechText.prepare` (`Engine.PIPER`), `KokoroTextFrontend.phonemizerInput` (`Engine.KOKORO`, with the accent of the voice locale) and `InflectMicroTextFrontend.normalize` (`Engine.INFLECT`, #2685), after `SpeechCardText` and before number and date expansion. The built-in Android TTS voice (`Engine.ANDROID`, #2274) applies it to the text it speaks only, after the written text has been recorded for events and traces. It reads only `"android"` entries; untagged entries do not reach it. Inflect reads untagged, `"piper"` and `"inflect"` entries; an `"inflect"` entry beats a `"piper"` one for the same word, and `"kokoro"` entries and accents never reach Inflect. Inflect takes `phonemes` only from its own `"inflect"` entries (#3362).
- R8: `core/voice/consumer-rules.pro` keeps the Gson-read `RawFile` / `RawEntry` fields. Without
  it, release builds rename the fields and every entry parses as null.

## Format

```json
{ "entries": [ { "word": "Petone", "say": "Pih-toe-nee", "verify": false, "engine": "piper" } ] }
```

- `word`: the written form. Matched case-insensitively.
- `say`: the respelling the voice reads. Must be non-blank.
- `verify`: `true` marks an entry the owner has not listened to yet. It is still applied.
- `engine`: `"piper"`, `"inflect"`, `"kokoro"` or `"android"`. Absent means the first three. `"android"` entries are read only by the built-in Android TTS voice, and untagged entries never reach it. Use it where the voices need different spellings. Inflect reads untagged and `"piper"` entries; an `"inflect"` entry beats a `"piper"` one for the same word.
- `accent`: `"gb"` or `"us"`. Absent means both. Matched against the Kokoro voice's locale: Emma and Daniel are `en-gb`, Heart is `en-us`. Piper has no accent, so an accent entry never applies to Piper. Rounds 5-6 use `us` for Heart only. Round 8 (#2226) adds `us` phonemes for Heart on Jandal, Jandals, Rotorua, Tokoroa and whānau, and a `gb` phonemes entry for Tokoroa. Round 9 (#2226) adds `gb` phonemes on Jandal, Jandals, Taumarunui and whānau: gb (Emma and Daniel; picked on Emma). Round 10 (#2226, 2026-12-01) adds tēnā and koe: untagged `say` for Piper (te-nah, kweh) plus `us` and `gb` phonemes (`tˈenɑː`, `kwˈe`) for Kokoro, taken from eSpeak NG `-v mi` IPA (eː to e, aː to ɑː). Round 11 and round 14 (#2226, 2026-12-01) add katoa and koutou: untagged `say` for Piper (kah-taw-ah, koh-toh) plus `us` and `gb` phonemes for Kokoro: Heart koutou `kˈOtO` and katoa `kɑtˈoːə` (round 14 take 3); Emma koutou `kˈQtQ` and katoa `kɑːtˈɔːə` (round 11 take 4).
- An unknown `engine` or `accent` value fails the whole file, as a missing `say` does: the lexicon is empty and speech falls back to the written words.
- When entries for the same word and voice differ in specificity, the most specific wins: an entry with `accent` beats one with `engine`, which beats an untagged entry. For Kokoro, a `phonemes` entry counts as `engine`; for Piper it ranks as untagged, so its `say` competes like any other entry. Two entries of the same rank: the first in file order wins.
- `"engine": "piper"` or `"engine": "inflect"` together with `"accent"` is rejected: accent is Kokoro-only. The file fails like an unknown value. `phonemes` with `"piper"` is rejected the same way.
- `phonemes` (#2226): optional Kokoro-only IPA override for one word, written in the Kokoro symbol table (`KokoroTts`). Kokoro speaks these phonemes in place of the word, and the written word stays in the text so phonemis still locates it. Piper ignores the override and speaks `say`. An override is one word of letters, marks and digits (no spaces, hyphens, apostrophes or slashes), with Kokoro sound symbols only: punctuation, spaces, the stand-alone combining tilde and intonation arrows fail. A blank value, any other symbol, or `"engine": "piper"` fails the file. A possessive `'s` after the word reads as `z` after the phonemes. Plurals are separate words and need their own entry.
- Inflect `phonemes` (#3362): `"engine": "inflect"` with one IPA string, no spaces, for the whole written span (a phrase such as `haere rā` is one string). Each symbol must be one Inflect can speak: lowercase ASCII or an IPA symbol in `InflectMicroOnnxRunner`'s vocabulary. Capitals (A–Z), digits, spaces, punctuation and the apostrophe fail the strict parse. The app loads the file leniently: a bad phoneme entry, for Inflect or Kokoro, is skipped and drops only its own override, so the word speaks as its respelling or as written. Inflect phonemes are checked after NFD, so a precomposed `ç` is refused. The whole reply is phonemized as usual; each override word is phonemized alone, found in that output, and replaced (`InflectMicroTextFrontend.phonemizeWithOverrides`). A word not found keeps eSpeak's own sounds. The entry's own spelling is written, so `AOTEAROA` and `Aotearoa` match. Matching ignores macrons and case.
- Phrases (#2498): `word` may be a phrase such as `tēnā koutou`. Its `phonemes` then take one space-separated token for each word, in order, and Kokoro speaks the phrase with them. Words of the phrase keep their own entries elsewhere (`koutou` in `kia ora koutou` is unchanged). A phrase entry needs a `say`. Piper speaks the `say` of an untagged or `engine: "piper"` phrase; accent-tagged phrase entries never reach Piper. Phrase entries win over single words, longest first.
  - A phrase's phonemes apply only when phonemis locates its words. If it locates none, the words fall back to their word entries.
  - The phrase must not be followed by a letter or digit. `tēnā koutou's` and `koutou.com` skip the phrase and take the word entries, so nothing is cut off. Punctuation before the phrase (a bracket or quote) is kept.
  - `phonemesFor` returns null for a phrase. Read a phrase's run with `phonemeRuns`.
  - In `phonemes`, the token `_` sends that word down the normal per-word path, so a word override still applies (phrases only). `kia kaha` takes the round-3 pick for `kia` and keeps Kokoro's own `kaha`. There is no bare `kia` entry, so other `kia` phrases such as `kia orana` are unchanged.
  - Comma variants are separate entries: `nau mai, haere mai` (Piper) for the written form "Nau mai, haere mai".

## Matching rules

- Whole words only. A letter or digit on either side blocks a match, so `Ōtaki` does not match
  inside `xŌtaki`.
- Macrons and case are folded: `Taupo`, `Taupō`, `TAUPO` and the decomposed `Tau\u0304po` all match
  one entry. Input is NFC-normalised; output is NFC text.
- Acronym guard (#2274): a 2–3-letter word written entirely in capitals (KOE, MAI, NAU, RĀ, WĀ, ANŌ, and acronyms such as MA, PO and ATA) skips the lexicon for every engine, and Kokoro phonemes are not applied to it. Longer all-caps words (PETONE, TAUPO) are still respelled.
- Punctuation is kept: `Petone, Lower Hutt.` becomes `Pih-toe-nee, Lower Hutt.`
- One combined pattern, longest word first. Multi-word entries (`Te Awamutu`) match as one unit,
  across any whitespace between their words (several spaces, a tab, a line break or a no-break
  space), and a longer entry wins over a shorter one that starts the same way.
- Replaced text is not re-scanned.
- A missing or malformed asset leaves the lexicon empty and logs a warning. Speech still works,
  with words spoken as written.

## Status of seed entries

All NZ place-name entries are owner picks and `verify: false`. The 2026-11-14 set was picked by ear. The 2026-11-29 set (#2193) was picked by ear on the S23U with Kokoro Emma, one rendered sentence per name, and supersedes the candidate doc in #2200. Rounds 5-6 (#2193, same date) changed Hokitika, Aotearoa, Rotorua and Ruapehu for both voices, and added Heart (`us`) entries for Aotearoa, Invercargill, Kāpiti, Matamata, Ruapehu and Whakatāne. `Jandal` and `Jandals` (#1942) follow the 2026-11-29 pick, `Jandle` and `Jandles`. Round 7 (#2226, 2026-11-30) picked Tamra-nwee for Taumarunui on Kokoro (Heart and Emma); Piper keeps Toe-mah-ruh-noo-ee. Round 8 (#2226): Heart phonemes for Jandal, Jandals, Rotorua, Tokoroa and whānau; Emma phonemes for Tokoroa. Round 9 (#2226, 2026-11-30): Emma phonemes for Jandal, Jandals, Taumarunui and whānau (macron and plain); the gb entries also apply to Daniel (`en-gb`), picked on Emma. Rotorua stays as it was for Emma, and Heart keeps Tamra-nwee for Taumarunui.

**Policy for future place-name entries:** use common NZ English pronunciations, not attempted Māori pronunciations. The full method for any entry, including te reo words, is in [Method](#method), step 1. Set `verify: true` only for an entry with no owner pick yet. Candidate clips are in `nz-names-audio/`, `round2/` and `round3/`.

| Name | Say | verify | Basis |
|---|---|---|---|
| Aotearoa | Ow-tee-a-ro-a (Heart: Ow-tee-a-ro-wa) | false | Owner pick, Kokoro Emma/Heart, 2026-11-29 (#2193 rounds 5-6). Replaces Ow-tee-ah-row-ah |
| Coromandel | Corra-mandul | false | Owner pick, Kokoro Emma, 2026-11-29 (#2193) |
| Hāwera | Hah-wer-a | false | Owner pick, Kokoro Emma, 2026-11-29 (#2193) |
| Hokitika | Hocky-ticka | false | Owner pick, Kokoro Emma/Heart, 2026-11-29 (#2193 rounds 5-6). Untagged, so Piper says it too. Replaces Hoh-ki-ti-ka |
| Invercargill | Invercargill (Heart: Inver car gill) | false | Owner pick, Kokoro Emma/Heart, 2026-11-29 (#2193 rounds 5-6). Emma and Piper say it as written; the `us` entry is Heart only |
| Jandal, Jandals | Jandle, Jandles (Heart: phonemes `ʤˈændəl`, `ʤˈændəlz`; Emma: phonemes `ʤˈandəl`, `ʤˈandəlz`) | false | #1942: owner heard Cori say "jun-DALL". Owner pick, Kokoro Emma, 2026-11-29 (#2193). In eSpeak, `Jandle` is `dʒˈandəl`, like `handle`. Round 8 (#2226, 2026-11-30): Heart speaks phonemes `ʤˈændəl` and `ʤˈændəlz` in place of the respelling. Round 9 (#2226, 2026-11-30): gb (Emma and Daniel; picked on Emma) phonemes `ʤˈandəl` and `ʤˈandəlz`, plural to match |
| Kaikōura | Kye-kora | false | Owner pick, Kokoro Emma, 2026-11-29 (#2193) |
| Kaitaia | Kye-tie-a | false | Owner pick, Kokoro Emma, 2026-11-29 (#2193) |
| Kāpiti | Car-pity (Heart: Kah-pitty) | false | Owner pick, Kokoro Emma/Heart, 2026-11-29 (#2193 rounds 5-6). Heart's `us` entry; Emma and Piper keep Car-pity |
| Kerikeri | Kerry-kerry | false | Owner pick, Kokoro Emma, 2026-11-29 (#2193) |
| Kia ora, Kiaora | Kee-ora | false | Owner, by ear, 2026-11-16 (#1936; the plain spelling sounded clipped, like "kyora"). Same pick in #2193 |
| mahi | ma-hee | false | Owner, by ear, 2026-11-22 (#1993); same pick in #2193. Cori said "ma-high". The respelling is TTS only, so the reply text still reads "mahi". `mahimahi` is not matched (whole words only) |
| Manawatū | Manna-wa-too | false | Owner pick, Kokoro Emma, 2026-11-29 (#2193) |
| Mangawhai | Mong-a-wye | false | Owner pick, Kokoro Emma, 2026-11-29 (#2193) |
| Māori | Mao-ree | false | Owner pick, Kokoro Emma, 2026-11-29 (#2193) |
| Matamata | Mat-a-mat-a (Heart: Matta-matta) | false | Owner pick, Kokoro Emma/Heart, 2026-11-29 (#2193 rounds 5-6). Replaces Mah-tah-mah-tah for Kokoro; Piper keeps it |
| Mataura | Mah-tow-rah | false | Owner pick, Kokoro Emma, 2026-11-29 (#2193) |
| Mount Maunganui | Mount Mong-a-noo-ee | false | Owner pick, Kokoro Emma, 2026-11-29 (#2193) |
| Ngāruawāhia | Nah-roo-wah-hee-ah | false | Owner pick, Kokoro Emma, 2026-11-29 (#2193) |
| Ōamaru | Oh-a-ma-roo | false | Owner pick, Kokoro Emma, 2026-11-29 (#2193) |
| Ohakune | Oh-ah-koo-nee | false | Owner pick, Kokoro Emma, 2026-11-29 (#2193) |
| Ōhope | Oh-hoe-pee | false | Owner pick, Kokoro Emma, 2026-11-29 (#2193) |
| Ōpōtiki | Oh-puh-ticky | false | Owner pick, Kokoro Emma, 2026-11-29 (#2193) |
| Ōtaki | Oh-tacky | false | Owner pick, Kokoro Emma, 2026-11-29 (#2193) |
| Ōtautahi | Oh-toe-ta-hee | false | Owner pick, Kokoro Emma, 2026-11-29 (#2193) |
| Paekākāriki | Pie-ka-ka-ree-kee | false | Owner pick, Kokoro Emma, 2026-11-29 (#2193) |
| Pāpāmoa | Papper-moa | false | Owner pick, Kokoro Emma, 2026-11-29 (#2193) |
| Paraparaumu | Para-puh-ram | false | Owner, by ear, 2026-11-14; same pick in #2193 |
| Petone | Pit-oh-nee | false | Owner pick, Kokoro Emma, 2026-11-29 (#2193). Replaces Pih-toe-nee for Kokoro; Piper keeps it |
| Porirua | Pory-roo-ah | false | Owner pick, Kokoro Emma, 2026-11-29 (#2193). Replaces Pore-ee-roo-uh for Kokoro; Piper keeps it |
| Pūkekohe | Pooky-co-hee | false | Owner pick, Kokoro Emma, 2026-11-29 (#2193). Replaces Pook-ee-koh-ee for Kokoro; Piper keeps it |
| Rangiora | Rangee-ora | false | Owner pick, Kokoro Emma, 2026-11-29 (#2193) |
| Rangitīkei | Rangee-ticky | false | Owner pick, Kokoro Emma, 2026-11-29 (#2193) |
| Remutaka | Reh-moo-ta-ka | false | Owner pick, Kokoro Emma, 2026-11-29 (#2193) |
| Rotorua | Roe-tuh-rua | false | Owner pick, Kokoro Emma/Heart, 2026-11-29 (#2193 rounds 5-6). Untagged, so Piper says it too. Replaces Roe-tuh-roo-ah. Round 8 (#2226, 2026-11-30): Heart speaks phonemes `ɹˌOɾəɹˈuːə` |
| Ruapehu | Rua-pay-hoo (Heart: Roo-a-pay-hoo) | false | Owner pick, Kokoro Emma/Heart, 2026-11-29 (#2193 rounds 5-6). Untagged for Emma and Piper; Heart's `us` entry. Replaces Roo-ah-pay-hoo |
| Taihape | Tie-happy | false | Owner, by ear, 2026-11-14; same pick in #2193 |
| Tāmaki Makaurau | Tah-ma-kee mah-ka-row | false | Owner pick, Kokoro Emma, 2026-11-29 (#2193) |
| Taranaki | Tarra-nacky | false | Owner pick, Kokoro Emma, 2026-11-29 (#2193) |
| Taumarunui | Emma: phonemes `tˈɑːmɹənˈuːɪ` (Heart: Tamra-nwee; Piper: Toe-mah-ruh-noo-ee) | false | Owner pick, Kokoro Heart/Emma, 2026-11-30 (#2226 round 7). Replaces Toe-mah-ruh-noo-ee for Kokoro; Piper keeps it. Round 9 (#2226, 2026-11-30): gb (Emma and Daniel; picked on Emma) phonemes replace Tamra-nwee for those two voices |
| Taupō | Tau-po | false | Owner pick, Kokoro Emma, 2026-11-29 (#2193). Replaces Toe-paw for Kokoro; Piper keeps it |
| Tauranga | Tau-ronga | false | Owner pick, Kokoro Emma, 2026-11-29 (#2193). Replaces Toe-rung-ah for Kokoro; Piper keeps it |
| Te Awamutu | Tee Ah-wah-moo-too | false | Owner pick, Kokoro Emma, 2026-11-29 (#2193). Replaces Tee Ah-wa-moo-too for Kokoro; Piper keeps it |
| Te Papa | Tee Pah-pah | false | Owner pick, Kokoro Emma, 2026-11-29 (#2193) |
| Te Puke | Tee Pu-key | false | Owner pick, Kokoro Emma, 2026-11-29 (#2193) |
| Tokoroa | Toe-kah-row-ah (Heart: phonemes `tˈOkəɹˌOə`; Emma: phonemes `tˈQkɐɹˈQə`) | false | Owner pick, Kokoro Emma, 2026-11-29 (#2193). Round 8 (#2226, 2026-11-30): Heart phonemes, and gb (Emma and Daniel; picked on Emma) phonemes. Piper keeps the respelling |
| Tongariro | Tong-a-ree-roe | false | Owner pick, Kokoro Emma, 2026-11-29 (#2193) |
| Tūrangi | Too-rangi | false | Owner pick, Kokoro Emma, 2026-11-29 (#2193) |
| Waiheke | Why-heh-kee | false | Owner pick, Kokoro Emma, 2026-11-29 (#2193) |
| Waikato | Why-ka-toe | false | Owner pick, Kokoro Emma, 2026-11-29 (#2193). Replaces Why-kat-o for Kokoro; Piper keeps it (owner, by ear, 2026-11-14) |
| Waiouru | Why-oo-roo | false | Owner pick, Kokoro Emma, 2026-11-29 (#2193) |
| Waipukurau | Why-pook-a-rao | false | Owner pick, Kokoro Emma, 2026-11-29 (#2193) |
| Wairoa | Why-row-a | false | Owner pick, Kokoro Emma, 2026-11-29 (#2193) |
| Waitākere | Why-tak-a-ree | false | Owner pick, Kokoro Emma, 2026-11-29 (#2193) |
| Waitaki | Why-tacky | false | Owner pick, Kokoro Emma, 2026-11-29 (#2193) |
| Whakarewarewa | Fah-ka-ray-wah-ray-wah | false | Owner pick, Kokoro Emma, 2026-11-29 (#2193) |
| Whakatāne | Fukka-tarn-ay (Heart: Fukka-ta-nay) | false | Owner pick, Kokoro Emma/Heart, 2026-11-29 (#2193 rounds 5-6). Replaces Fukka-tarn-ee for Kokoro; Piper keeps it |
| whānau | Far-noe (Heart: phonemes `fˈɑːnoʊ`; Emma: phonemes `fˈɑːnQ`) | false | Owner pick, Kokoro Emma, 2026-11-29 (#2193). Round 8 (#2226, 2026-11-30): Heart speaks phonemes for both the macron and plain spellings. Round 9 (#2226, 2026-11-30): gb (Emma and Daniel; picked on Emma) phonemes for both spellings |
| Whanganui, Wanganui | Wonga-noo-ee | false | Owner, by ear, 2026-11-14; same pick in #2193 |
| Whangārei | Fong-a-ray | false | Owner pick, Kokoro Emma, 2026-11-29 (#2193) |

Not in the lexicon: Waikanae (not listened to yet). Invercargill is spoken as written by Piper, Emma and Daniel; Heart has a `us` entry (see the table).

The ten names above have two engine entries: `engine: "piper"` keeps the Piper spelling (Matamata, Petone, Porirua, Pūkekohe, Taumarunui, Taupō, Tauranga, Te Awamutu, Waikato, Whakatāne), and `engine: "kokoro"` carries the table's say. Matamata and Whakatāne also have an `accent: "us"` entry for Heart, and Aotearoa, Kāpiti and Ruapehu have one beside their untagged entry. Round 8 adds `accent` phonemes entries for Jandal, Jandals, Rotorua, Tokoroa and whānau. Round 9 adds `accent: "gb"` phonemes entries for Jandal, Jandals, Taumarunui and whānau. The `gb` entries from rounds 8 and 9 apply to Daniel too: gb (Emma and Daniel; picked on Emma). The table shows the Emma say, with Heart's say in brackets where it differs.

## Method

Use this to add or fix a spoken pronunciation. Steps 1-3 and 6 are edits; 4-5 are owner listening; 7 gates merge.

1. **Set the target form and record it** in the issue or PR before rendering.
   - Place names: common NZ English form (owner policy, 14 Nov 2026, #1852 / PR #1882).
   - Te reo Māori words and phrases (greetings such as `tēnā koe`, `tēnā koutou katoa`; words such as `whānau`): te reo pronunciation for Kokoro, judged by ear (owner, 30 Nov 2026).
   - Piper cannot take phonemes, so it gets the nearest NZ English respelling. Inflect takes phonemes only from `"inflect"` entries (#3362).
2. **Get a reference before guessing**, in this order:
   - Te Aka Māori Dictionary audio (maoridictionary.co.nz), to hear the word.
   - `espeak-ng -v mi -q --ipa "<text>"` for a te reo IPA baseline. Example: `tēnā koe` gives `tˈeːnaː kwˈe`.
   - Wikipedia "Māori phonology" and Wiktionary IPA for the sound rules: long vowels, `wh` = f, tapped r, `ng`, diphthongs, stress.
   - Never invent a pronunciation with no reference.
3. **Map IPA to Kokoro symbols, per voice.** Heart is accent `us`; Emma and Daniel are `gb`. Kokoro is English-trained, so use the nearest symbol the voice's vocabulary has. Check every string against `KokoroTts` VOCAB: the lexicon loader rejects symbols that are not sounds, and Kokoro silently drops any symbol outside its vocabulary. The vocabulary includes `ɾ` (U+027E) and `ː` (U+02D0). Mapping used so far (from the #2273 entries):

   | Reference sound | Kokoro symbol | Voice | Used in |
   |---|---|---|---|
   | "oh" diphthong | `O` | Heart (us) | Rotorua, Tokoroa |
   | "oh" diphthong | `Q` | Emma, Daniel (gb) | Tokoroa, whānau |
   | "oh" as two sounds | `oʊ` | Heart (us) | whānau |
   | long a /ɑː/ | `ɑː` | both | whānau, Taumarunui |
   | trap vowel /æ/ | `æ` | Heart (us) | Jandal, Jandals |
   | trap vowel | `a` | Emma, Daniel (gb) | Jandal, Jandals |
   | tapped r | `ɾ` | Heart (us) | Rotorua only; picked for Heart's Rotorua and no other word |
   | r | `ɹ` | both | Rotorua, Tokoroa, Taumarunui |
   | long u /uː/ | `uː` | Heart, Emma | Rotorua, Taumarunui |
   | schwa | `ə` | both | Jandal, Rotorua, Tokoroa, Taumarunui |
   | schwa (gb) | `ɐ` | Emma, Daniel (gb) | Tokoroa |
   | short i /ɪ/ | `ɪ` | Emma, Daniel (gb) | Taumarunui |
   | stress | `ˈ`, `ˌ` | both | all |
   | long e /eː/ (eSpeak) | `e` | both | tēnā (round 10) |
   | long a /aː/ (eSpeak) | `ɑː` | both | tēnā (round 10) |

   - Round 10 (#2226): the eSpeak baseline won for `tēnā`; see the worked example below. `katoa` has no accepted take yet (round 11).
4. **Render candidates on a device.** Take 1 is the current shipped pronunciation. Add 3-5 exact phoneme takes, and for te reo words one "eSpeak Māori baseline" take from step 2. Render the carrier sentence on the S23U first, under the device rules and lock protocol in `.docs/agents/risk-based-evidence-policy.md`. Confirm each override reached the Kokoro chunk log: the `<label>.json` report from `KokoroChunkWavReceiver` records the `lexicon` extra, and the override phonemes must appear in its chunks.
5. **Owner picks by ear.** Ask the owner for the private Voice Trials page link (one section per round; Pick buttons save to the page's db). Never put audio in git, PRs or issue comments; it stays under `~/private-acoustic-fixtures/`.
6. **Add the pick to `core/voice/src/lexicon/assets/pronunciation_lexicon.json`:**
   - Kokoro entry: `word`, `say` (required and non-blank; the respelling the voices outside this entry's scope speak), `phonemes`, `accent`, `"verify": false`, and a `source` naming the round, the owner and the date, e.g. `#2226 round 9: owner pick by ear, 2026-11-30 (Kokoro Emma)`.
   - Piper and Inflect entry: the nearest NZ English respelling in `say`, with `"engine": "piper"` and no `accent` or `phonemes`. Accent-tagged entries never reach Piper. Do not tag a Piper-and-Inflect entry `"inflect"`: that changes only Inflect, and an `"inflect"` tag on a Cori entry would stop Cori from speaking it. Use `"inflect"` only for a separate Inflect-only spelling, which the owner picks by ear.
   - Add unit tests for the new entry and for any new matching behaviour.
7. **Final check before merge.** Render the shipped build on the S23U and the S21. Publish a "Final check before merge" section on the Voice Trials page (ask the owner for the link). The owner marks each voice right or not right; the agent never marks a voice. Merge only when the owner has marked every changed voice right.

### Worked example: tēnā koe (round 10)

- Reference (step 2): `espeak-ng -v mi -q --ipa "tēnā koe"` gives `tˈeːnaː kwˈe`.
- Substitutions (step 3): `eː` → `e`, `aː` → `ɑː`; `koe` unchanged. Result: `tēnā` → `tˈenɑː`, `koe` → `kwˈe`.
- Takes (step 4): on Heart, take 1 is the current pronunciation, takes 2-6 are hand-made respellings (`te-NAH kway`, `te-NAH kweh`, `TEN-ah kway`, `te-NAH kwuh`, run together as `tenakwe`), and take 7 is the eSpeak Māori baseline. All hand-made respellings lost.
- Owner pick (round 10): take 7, the eSpeak Māori baseline, for both Heart and Emma.
- This supports step 2: the reference, not a guessed respelling, won.
- `tēnā koutou katoa`: no take accepted. `katoa` needs a longer vowel closer to "car door"; round 11 pending.

## Not done here

Hotwords for the Zipformer STT were investigated (#1852) and are not enabled in this PR. The
conclusion and the blocker are recorded at the `createStream` call in
`SherpaOnnxVoiceInputController.kt`, and a follow-up issue tracks enabling them.

## STT glossary (#2063)

The reverse direction lives in `core/voice/src/lexicon/assets/stt_glossary.json` and `SttGlossary`. It
corrects known recogniser mis-hearings of NZ place names, Māori words and "Jandal" after every engine
returns a final or partial transcript. `SelectableVoiceInputController` applies it once, so Android
native, Sherpa and asr4all all get the same correction.

- Entries are `{correct, wrong[]}`. Add a wrong form only when it is unambiguous: never a common English
  word (for example "gal", "gender", "gentle", "in", "set").
- Matching is whole-word, case-insensitive and macron-insensitive, using `PronunciationLexicon.fold`.
  Any whitespace between the words of a wrong form matches.
- Each final logs `STT glossary raw="…" corrected="…"` under `SelectableVoiceInput`. The diagnostics
  redactor drops everything from the first quote, so the text stays out of exports.
- Only the text changes. Engine state, the journal and the wake path are unaffected.
