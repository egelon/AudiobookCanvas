# sa3spike — Stable Audio 3 on-device spike (standalone test app)

Module contract for `:sa3spike` (application `com.nimbusbg.sa3spike`). Rail: root [CLAUDE.md](../CLAUDE.md).

## Purpose

Answer one question on a real phone: can **Stable Audio 3 small-sfx** generate sound effects and ambience
beds on the device's CPU, fast enough and at acceptable quality and memory, for the soundscape feature?
It is test equipment, not a feature.

## Contracts

- **Never ships, and the main app never references it.** It is its own APK with its own package. `:app` does
  not depend on it, and nothing under `app/` may import from it. Promoting on-device SFX generation to a
  feature means a new release module with its own contract (licensing, CPU/RAM gate, thermal pacing,
  model download). Do not promote this app.
- **Official runtime, ported 1:1.** The pipeline is a Java port of Stability's
  `Stability-AI/stable-audio-3` `optimized/tflite` (`scripts/sa3_tflite.py`, `rung_dit.py`,
  `rung_decoder.py`, `models/defs/tflite_pipeline.py`). It runs on LiteRT `CompiledModel`, CPU/XNNPACK with
  a weight cache (`com.google.ai.edge.litert:litert`, which must be ≥ 2.2.0 for the rung models).
  - Stages: T5Gemma → rung DiT (8-step rectified-flow pingpong, cfg 1) → SAME-S rung decoder →
    44.1 kHz stereo WAV.
  - When the upstream scripts change, re-port from them; do not improvise.
- **Tensors are bound by name, never by position.** Signature keys, input names and shapes are recorded
  in `Sa3Engine` and were dumped from the real files with `pc_reference/dump_sigs.py`. Positional buffer
  order differs from `args_N` order. Re-dump the files before trusting a new model build.
- **`pc_reference/sa3_port_ref.py` mirrors `Sa3Engine` exactly.** That includes the SplitMix64/Box-Muller
  noise, so a seed renders the same clip on the PC and the phone. Change both together. PARITY mode (in the
  app and in the script) prints identical lines for comparison. `pc_reference/upstream_check.py` proves the
  mirror equals Stability's unmodified upstream classes and that the SAME-S tile stitch is lossless; both
  were bit-exact (max |Δ| = 0) on 2026-11-27. Re-run it after any change to the pipeline.
- **The tokenizer is pure Java.** `GemmaTokenizer` reproduces `sentencepiece.Encode` for this one model
  (BPE, byte fallback, no BOS/EOS). `GemmaTokenizerTest` checks it against 41 official vectors in
  `src/test/resources/tokenizer_vectors.tsv`, which `pc_reference/tok_vectors.py` regenerates.
- **Model files are side-loaded and never committed** (including `tokenizer.model`). They live in
  `getExternalFilesDir("sa3")` = `/sdcard/Android/data/com.nimbusbg.sa3spike/files/sa3/` with this layout:
  - `tokenizer.model`
  - `t5gemma/encoder_fp16.tflite`
  - `sa3-sm-sfx/dit_w8a8.tflite`
  - `same-s/dec_w8a8.tflite`

  Get them from the ungated HF repo `stabilityai/stable-audio-3-optimized` (`tflite/…`). The tokenizer
  comes from the GitHub repo `optimized/tflite/models/`. The total is about 1.2 GB. The `*.xnnwc` cache files
  are written next to each model on first load; delete them whenever you replace a model.
- **Licensing gate for any promotion.** The weights are under the Stability AI Community License (free
  commercial use below $1M annual revenue, with registration) plus the Gemma Terms (T5Gemma). Clear both,
  and the [soundscape licensing rules](../tools/soundscape/CLAUDE.md), before generated audio reaches users.

## Run

Under Git Bash, prefix the `adb` commands with `MSYS_NO_PATHCONV=1`, or `/sdcard/...` gets rewritten to a
Windows path.

```bash
./gradlew :sa3spike:installDebug        # then open "SA3 Spike" once, so its files dir exists
adb push tokenizer.model /sdcard/Android/data/com.nimbusbg.sa3spike/files/sa3/   # same for the 3 .tflite (keep subdirs)
# drive it from the PC (results go to logcat tag SA3Spike, files/sa3_runs.log, and files/out/*.wav):
adb shell am start -n com.nimbusbg.sa3spike/.MainActivity --es mode gen --es seconds 17.8 --es threads 4 \
    --es seed 42 --es prompts "'rain on a tin roof|sword clash, single hit'"
adb shell am start -n com.nimbusbg.sa3spike/.MainActivity --es mode parity
```

Verify:
- `SA3_TOKENIZER=<path>/tokenizer.model ./gradlew :sa3spike:testDebugUnitTest` checks the tokenizer.
- PARITY on the phone, then `pc_reference/parity_cos.py`, checks the phone against the PC; it needs the
  fp32 models on the PC.
- `pc_reference/upstream_check.py` checks the mirror against upstream.

DiT rung lengths in latents are 8, 48, 96, 192, 416, 704, 1056 and 1292, where L = ceil(s·44100/4096). A
length between rungs pads up to the next one, so 17.8 s (192) and 38.6 s (416) are exact rungs.

## Findings — 2026-11-27, Galaxy SM-F971B (Snapdragon SM8850, 11 GB RAM), w8a8 DiT + codec

- **Correct.** The PC mirror is bit-exact with Stability's unmodified upstream classes. On PARITY, phone
  int8 vs PC fp32 gives DiT cos 0.992 and decoder cos 0.990. That is the same distance as PC int8 vs PC
  fp32, so the remaining gap is int8 kernel noise. A same-seed render on
  the phone matches the PC render (log-spectrum correlation 1.00). Three prompts on one seed came out
  spectrally distinct and on-prompt. Quality was judged from spectra only, not yet by ear. Loop seams for
  beds are untested.
- **Fast.**
  - 17.8 s of audio in 2.3 s with 4 threads (7.7× realtime): T5 0.6 s, DiT 8 steps × 128 ms, decoder 0.45 s.
  - 38.6 s in 4.2 s (9.3×).
  - 120 s, the model maximum, in 15.1 s (7.9×).
  - 4 threads is the sweet spot; 2 threads gives 6.5× and 8 threads no gain. The cold first load (which
    builds the weight cache) adds about 1 s per model.
- **Memory.** Peak RSS (VmHWM) is about 1.9 GB in the T5Gemma stage, likely from XNNPACK repacking its
  fp16 weights; the cause is not measured. The DiT stage peaks at 0.9–1.2 GB and the decoder stage at
  about 0.5–0.7 GB. Models load one at a time, so the process peak is the T5 stage. RSS also counts
  mmapped model and cache pages, so it overstates what a RAM gate would actually need.
- **Heat.** Back-to-back runs ending in a 2-min clip took the thermal status to 4 (critical) while the
  phone was charging. Single short clips stayed at 0. A product version needs pacing, like the local-LLM
  heat controls.
