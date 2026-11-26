# kittentts — KittenTTS 2 voice engine (release library)

Module contract for `:kittentts` (namespace `com.nimbusbg.kittentts`), consumed by `:app` as
`implementation project(':kittentts')`. It runs [KittenTTS 2](https://huggingface.co/KittenML/kitten-tts-2)
on the phone's CPU: 115 voices, emotion tags, vocal events and emphasis. Rail: root
[CLAUDE.md](../CLAUDE.md).

## Public surface

- `KittenSupport` — the device gate. `cpuSupports(procCpuinfo)` (a `Features` line has BOTH the
  `asimddp` and `i8mm` tokens), `isDeviceSupported(ctx)` (arm64-v8a ABI + that CPU check + total
  RAM ≥ 7.5e9 bytes; cached).
- `KittenEngine` — `load(dir, threads)`, `synthesize(text, voiceName, seed)` → 24 kHz mono float
  audio (`SAMPLE_RATE`), `hasMarkup(text)`, `looksLikeModelDir(dir)`, `close()`. NOT thread-safe:
  confine an instance to one thread.
- `KittenNative` is package-private JNI; nothing outside the module calls it.

## Pipeline

Both stages run in ONE JNI call (`nativeSynthesize`) inside `libkittenjni.so`:

1. **Speech language model** — KittenML's llama.cpp fork
   [kitten-tts-2-cpp](https://github.com/KittenML/kitten-tts-2-cpp) (MIT), pinned by commit in
   `src/main/cpp/CMakeLists.txt` and fetched at CMake configure time; built statically, always
   `Release`, CPU only (`n_gpu_layers = 0`). `kitten_jni.cpp` ports upstream's `main.cpp`
   generation loop: speaker-embedding prefill, reference + emotion prompt, penalised sampling.
   Markup in the text (`KittenEngine.hasMarkup`) selects the `expressive` preset, else `stable`.
   **Flash attention must stay OFF** (`LLAMA_FLASH_ATTN_TYPE_DISABLED`): llama.cpp's CPU
   flash-attention kernel accumulates V in fp16 for the fp16 KV cache, which overflows on long
   lines (~750+ positions, data-dependent) and turns every logit NaN; the non-FA path
   accumulates in f32 at the same decode speed. Independently, an all-non-finite logit row
   fails the line with an exception — upstream's top-p would otherwise read `back()` of an
   empty vector and SIGSEGV the whole app.
2. **Waveform decoder** — `onnx_decoder.cpp` runs `decoder.onnx` (tokens + 3 × pad `4299`,
   the voice's `prompt_token`/`prompt_feat`/`embedding` → `audio`) on the **ONNX Runtime that
   sherpa-onnx already ships in the APK** (`libonnxruntime.so`, 1.28.2). The module only compiles
   in ORT's C API headers (v1.28.2, vendored in `src/main/cpp/third_party/onnxruntime/` with their MIT
   LICENSE and checked against SHA-256 pins at configure time) and `dlopen`s the library at runtime —
   `KittenSupport.loadNative()` loads `onnxruntime` before `kittenjni` so the `dlopen` just
   returns the resident handle. If sherpa-onnx is ever bumped to an ORT whose API version is
   OLDER than the headers, `GetApi` returns NULL and loading fails with "ONNX Runtime version
   mismatch" — keep the header version ≤ the APK's ORT.

There is **no PyTorch** anywhere (the spike's TorchScript decoder was replaced by the ONNX export).
Not ported: upstream's English text normalizer, long-text chunking (callers keep lines under
~380 characters) and voice cloning.

## NEON patch and the `-march` caveat

Upstream has no ARM kernel for its `TQ2_1` weights (scalar fallback, ~10x slower than real time).
`patch_tq2_1_arm.cmake` (FetchContent `PATCH_COMMAND`) adds one: stock `TQ2_0` NEON with one scale
per 128 weights. `KittenEngine.load` runs `nativeKernelSelfTest` once per process (patched kernel
vs upstream's reference, must match bit for bit) and refuses to load unless it reports `PASSED`.

GGML is built with `-march=armv8.6-a+dotprod+i8mm+fp16`, which can SIGILL on CPUs without those
extensions. Hence the **CPU gate**: `libkittenjni.so` is loaded ONLY by `KittenSupport.loadNative()`
(called from `KittenEngine.load`), which throws `IllegalStateException` unless
`isDeviceSupported(ctx)` has already been called and returned true. There is no static initializer
that loads the library. The app hides the Kitten option on unsupported devices.

## Model folder

`KittenEngine.looksLikeModelDir` needs: `config.json`, `model-tq2_1.gguf`, `decoder.onnx`,
`voices/<Name>.json` (one voice per file — the 41–97 MB `voices.json` must never be parsed whole on
the phone). Source: `KittenML/kitten-tts-2` (`config.json`, `cpp/model-tq2_1.gguf`, and the
`cpp/student_w4/` voices matching the decoder below).

## Decoder conversion (PC) and parity

The decoder `.onnx` is **hosted by the user and never committed** (`*.onnx` / `*.onnx.data` are
gitignored). Regenerate it from `cpp/student_w4/decoder.pt` with the tools in `tools/`
(Python 3.13, `pip install -r tools/requirements.txt`, run with `python -I`):

```
python -I tools/convert_decoder.py decoder.pt voices/Kiki.json raw.onnx [--deterministic]
python -I tools/onnx_postprocess.py raw.onnx decoder.onnx            # fp32
python -I tools/onnx_postprocess.py raw.onnx decoder.onnx --int8     # int8 weights
python -I tools/check_parity.py decoder.pt decoder.onnx voices/
```

`convert_decoder.py` rewrites STFT/ISTFT as DFT-basis Conv/ConvTranspose (opset 17, IR 8);
`onnx_postprocess.py` turns weight constants into initializers and optionally quantizes
MatMul/Gemm to int8; `check_parity.py` zeroes the decoder's 3 random-noise ops in both graphs
(ONNX in memory only) and compares log-magnitude spectra against torch.

Results (2026-10-29, ORT 1.31.1 on PC; worst of Kiki/Bruno/Claire):

| Export | Size (bytes) | SHA-256 | vs torch | Limit |
|---|---|---|---|---|
| fp32 | 313 147 936 | `d6853ea13a7a7c8c…` | 0.285 | baseline 0.276 + 0.1 |
| int8 | 177 192 741 | `1742293928cebff9…` | 0.310 | 0.35 |

The baseline is torch itself at 1 vs 8 threads (0.245–0.276). The exports are byte-reproducible.

## Build

NDK `27.2.12479018`, CMake `3.22.1`, `-DANDROID_STL=c++_static`, `-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON`
(16 KB page-size compatible ELF: Android 15+ devices and the Play requirement), arm64-v8a only (the debug app
also packages x86_64 for the emulator, where the ABI gate keeps this library unloaded). The first
configure needs network access (FetchContent: kitten-tts-2-cpp). The ORT headers are vendored because the
upstream GitHub repo stopped serving them (404 since 2026-11-26). Bump them only together with their pins.

## Licence

- Model weights: **Stellon Labs Community License** — copy in `model-notice/LICENSE.md` (sha256
  `3be75a42…01212`, kept byte-exact via `.gitattributes`). Commercial use only while revenue and
  funding are both under US$1M, with registration; no training on outputs. §IV(a) requires the
  attribution in a Notice file (`src/main/assets/kitten/NOTICE.txt`, verbatim) and
  **"Powered by KittenML"** shown in the UI or docs.
- kitten-tts-2-cpp / llama.cpp and ONNX Runtime: MIT.
