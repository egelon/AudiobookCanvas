# bgtts — Bulgarian voice engine (release library)

Module contract for `:bgtts` (namespace `com.nimbusbg.bgtts`), consumed by `:app` as
`implementation project(':bgtts')` (used only when the user turns on "Use a dedicated Bulgarian voice model"). It runs [bgmtts2](https://huggingface.co/monydochev/bgmtts2)
0.4.1 ("Глас БГ" by BRAIN++, MIT) on the phone's CPU: a TTS model tuned for Bulgarian, with five
voices (`woman`, `man`, `woman2`, `man2`, `woman3`). Rail: root [CLAUDE.md](../CLAUDE.md).

## Public surface

- `BgTtsSupport.isDeviceSupported()`: true on an arm64-v8a or x86_64 ABI. Unlike `:kittentts`, there is
  NO CPU gate. The native code is plain C++ with no `-march` flags.
- `BgTtsEngine`:
  - Loading: `loadData(AssetManager)` reads the frontend's word tables from the module's assets. Load them once and share them.
  - `load(dir, threads, data)` opens the three graphs.
  - `synthesize(text, voiceIndex)` returns 24 kHz mono float audio (`SAMPLE_RATE`).
  - `VOICES`, `voiceIndex(name)`, `MODEL_FILES`, `looksLikeModelDir(dir)`, `close()`.
  - `withoutVoiceTags(text)` turns a text's voice tags into plain words. Use it for text the caller did not write (a book's line), so the text never switches the voice (`VoiceTagTest`).
  - `stressText(text)`, `ipa(text)` are diagnostics.
  - The engine is NOT thread-safe: confine an instance to one thread.
- `OnnxModel` / `NativeOnnxModel`: the graph runner seam. `load` takes an `OnnxModel.Factory`, so tests
  can stub the graphs.

## Pipeline

The text side is a 1:1 Java port of the Python package's frontend. Only the three graphs run natively.

1. **Normalizer** (`BgNormalizer`, port of `frontend/normalize.py`):
   - spells out numbers, dates, times, units, currencies, phone numbers, Roman numerals, acronyms and Latin-script words
   - handles `[en]…[/en]` spans
   - reads a text that is only symbols, or a single letter, by name
2. **Stress** (`BgStress`, port of `frontend/stress.py`):
   - WordPiece over `vocab.txt` feeds `stress_small.onnx` (per-word vowel logits, argmax).
   - A user's own grave accent (U+0300) on a vowel wins.
   - Number words take their stress from the closed `NumStress` table.
3. **Grapheme-to-phoneme** (`BgText`, port of `frontend/text.py` + `g2p_bg` / `g2p_en`): IPA, then symbol ids
   from `symbols.json`.
4. **Acoustics**:
   - Text is cut into sentences (`BgTtsEngine.sentences`, each merged up to at least 20 characters).
   - For each sentence, `text.onnx` (tokens, voice) gives durations plus the hidden and text-encoder
     states. `BgDsp.frames` turns durations into an alignment. `decoder.onnx` gives the waveform.
   - Post-processing (`BgDsp`): de-essing, then the voice's gain. The pause at the sentence end is fitted
     to the punctuation.
   - Voice tags in the text (`[жена]`, `[мъж2]`, …) switch the voice mid-text.

The graphs run on the **ONNX Runtime that sherpa-onnx already ships in the APK** (`libonnxruntime.so`,
1.28.2). `bgtts_jni.cpp` is a generic float/int64/bool tensor runner over ORT's C API:
- It compiles against the ORT headers vendored in `:kittentts` (`kittentts/src/main/cpp/third_party/onnxruntime/`, same SHA-256 pins). There is one copy, so bump them only together.
- It `dlopen`s the resident library. `BgTtsSupport.loadNative()` loads `onnxruntime` before `bgttsjni`.
- If the headers are ever newer than the APK's ORT, loading fails with a version mismatch.

The decoder contains `RandomNormalLike`, so two runs of the same line are not bit-identical. This is also
true upstream.

### Deliberate deviations from the Python package

Each deviation turns a Python crash into speech. Elsewhere the port matches Python byte for byte (see Parity).
- A number of 10^12 or more is read digit by digit. Python's `_cardinal` raises on it.
- A letter outside both g2p alphabets is skipped. Python raises `ValueError`.
- English g2p recursion is capped at depth 4. Python recurses until `RecursionError`, e.g. on `café`.

## Model folder

`BgTtsEngine.looksLikeModelDir` needs the three graphs. They are downloaded in-app and **never committed**.
They come from `monydochev/bgmtts2` at revision `b5385e1f0ed732bcff7d3172445de6f0f3650787`. The upstream
author squashes the repo's history on release, so a pinned revision can vanish and its URLs 404 (it happened on
2026-12-08 and again on 2026-12-11). The installer then takes the same file from the repo's current revision
(`main`). The SHA-256 pins are what guarantee the bytes, whichever address answered. If the graphs themselves
change upstream, both addresses fail and the model needs a new pin (with the frontend checked against the new
package). Otherwise just re-pin to the current revision when its files keep their sizes and hashes.

| File | Size (bytes) | SHA-256 |
|---|---|---|
| `text.onnx` | 7 832 219 | `b142c5e6d345ea62fd8f7e3773a36f14c9fdfbf58e57679345b3d979cf6e7a2d` |
| `decoder.onnx` | 37 139 846 | `4c12ed692698bbd3beec27059e1a59f02a3d9e0f3b53b6cad4d0820da3d57e39` |
| `stress_small.onnx` | 18 430 612 | `608529df8a9050bb18e2c2ba586b0d5bc7aa095ad91cf0c470b20d3cfef6f5c8` |

The fp16 text graph and the `decoder.mix` variant are not used.

The frontend's data files ARE in the module. They are copied byte for byte from the 0.4.1 wheel into
`src/main/assets/bgtts/` and kept exact through `.gitattributes`:

| File | SHA-256 |
|---|---|
| `vocab.txt` | `3e96eb31…` |
| `symbols.json` | `fd0ab544…` |
| `acronyms_bg.tsv` | `97a2e59f…` |
| `acronyms_latin.tsv` | `f0e88d3a…` |
| `en_bg.tsv` (unpacked from `en_bg.tsv.gz`) | `ef4bf840…` |

`en_bg.tsv` is committed unpacked because AAPT strips a `.gz` asset's extension.

`BgTables.java` (the `NUM_STRESS` and spoken-number tables) is GENERATED, so never edit it by hand. To
regenerate it, run `python -I tools/gen_tables.py <wheel dir> src/main/java/com/nimbusbg/bgtts/BgTables.java`.

## Parity

The unit tests (`./gradlew :bgtts:testDebugUnitTest`) replay fixtures from the Python package itself:
- `FrontendParityTest` replays `src/test/resources/parity/frontend.json`, generated by `tools/gen_fixtures.py` over `tools/corpus/`. It checks normalizer output, stress features and stressed text, sentences, IPA, symbol ids, frames, voice jobs and every DSP step.
- `NormalizerFuzzParityTest` replays `fuzz.json`, generated by `tools/gen_fuzz.py`: 1500 seeded random token soups through the normalizer and the g2p.

To regenerate, use a Python venv with `onnxruntime numpy` and the unpacked 0.4.1 wheel, and run with `python -I`:

```
python -I tools/gen_fixtures.py <wheel dir> <model dir> src/test/resources/parity/frontend.json tools/corpus/*.txt
python -I tools/gen_fuzz.py <wheel dir> src/test/resources/parity/fuzz.json 1500
```

The tests also take `-Dbgtts.fixture=` / `-Dbgtts.fuzz=` to point at a bigger local fixture.

End-to-end results (2026-12-07): the JNI runner on desktop vs. the Python package, real graphs, 158 corpus lines:
- 0 stress differences.
- 148 audio lengths match exactly; the rest are within one 240-sample pause block.
- Log-spectrum correlation: median 0.999, minimum 0.970. Python against itself scores 0.999 run to run.
- Real-time factor 0.09 on 4 threads; load time 0.34 s.

## Build

NDK `27.2.12479018`, CMake `3.22.1`, `-DANDROID_STL=c++_static`, `-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON`.
ABIs are arm64-v8a and x86_64; the emulator runs it too. The build needs no network.

## Licence

bgmtts2 (code, weights, data) is MIT, © Mony Dochev. The copy is in `src/main/assets/bgtts/LICENSE`.
Credit "Глас БГ / BRAIN++ (bgmtts2)" where the app lists its voice engines.
