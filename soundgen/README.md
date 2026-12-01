# soundgen — sound-effect generation engine (release library)

Module contract for `:soundgen` (namespace `com.nimbusbg.soundgen`). It runs **Stable Audio 3 small-sfx**
text-to-audio on the phone's CPU, to generate ambience beds and one-shots. Its consumers are `:app` and
the test app [`:sa3spike`](../sa3spike/README.md), each as `implementation project(':soundgen')`. Rail:
root [CLAUDE.md](../CLAUDE.md).

## Public surface

- `Sa3Engine(File modelDir, int threads, Log log)` — cheap to construct; it opens no model. NOT
  thread-safe: confine an instance to one thread.
  - `generateBatch(List<Request> requests, int steps, Progress progress)` returns one `float[2][n]` per
    request, in order, with `n = round(seconds · 44100)` (stereo, 44.1 kHz). `progress` may be null.
  - `Request(prompt, seconds, seed)`. The same request renders the same audio on a given device,
    whatever else is in the batch.
  - `Progress.onStage(stage, requestIndex, requestCount, step, steps)` is called on the generating
    thread as each unit of work starts. `requestIndex` is 0-based. In `Stage.DIFFUSION`, `step` is the
    1-based sampler step now starting, of `steps`. `Stage.TEXT` and `Stage.DECODE` are one unit per
    request and report `0, 0`.
  - `latents(seconds)`, `ditRung(L)`, `schedule(steps)`, `Noise` — the pure maths, public so callers can
    pick clip lengths and tests can pin the numbers.
  - `writeWav(file, audio, frames)` — 16-bit stereo WAV. The engine itself writes no audio files.
  - `FILES`, `missingFiles()` — the model files (below) and which of them are absent.
  - `parity(threads)` — the PARITY self-check, for the spike app (see "Verify").
  - `close()` drops the tokenizer and makes further calls throw. No model is ever resident between calls.
- `GemmaTokenizer(File modelFile)`, `encode(text)` — the pure-Java tokenizer the engine uses.

## Pipeline

T5Gemma text encoder → rung DiT (rectified-flow pingpong sampler, cfg 1; the product uses 8 steps) →
SAME-S rung decoder → float audio. It runs on LiteRT `CompiledModel`, CPU/XNNPACK with a weight cache.

- **Stage-major batches.** `generateBatch` opens the T5 model, encodes every prompt and closes it; opens
  the DiT, samples every clip and closes it; opens the decoder, decodes every clip and closes it. Peak
  memory is therefore the largest single stage (about 1.9 GB RSS, the T5 stage), and each model loads
  once per batch.
  - A request that cannot run (length over the largest rung, seconds ≤ 0) fails the whole batch before
    any model is opened.
  - The returned clips all sit on the Java heap at once (a 65.38 s bed is about 23 MB, a 38.6 s one
    13.6 MB), so the caller bounds the batch size.
- **Rungs.** The DiT has fixed lengths ("rungs") of 8, 48, 96, 192, 416, 704, 1056 and 1292 latents,
  where `L = ceil(seconds · 44100 / 4096)`. A length between rungs runs on the next rung up and pays for
  all of it. 17.8 s (192), 38.6 s (416), 65.38 s (704) and 4.45 s (48) are exact rungs; 4.46 s is already
  49 latents and runs on rung 96, at about twice the work.
- **Per-request state in a shared model.** One DiT instance serves requests on different rungs. Its
  buffers are created per rung signature, and every conditioning input (text states, mask, seconds, the
  length-dependent attention mask) is rewritten for each request. The global-conditioning cache is per
  request, because it depends on the request's seconds.

## Contracts

- **Official runtime, ported 1:1.** The engine is a Java port of Stability's
  `Stability-AI/stable-audio-3` `optimized/tflite` (`scripts/sa3_tflite.py`, `rung_dit.py`,
  `rung_decoder.py`, `models/defs/tflite_pipeline.py`). When the upstream scripts change, re-port from
  them; do not improvise.
- **LiteRT ≥ 2.2.0**, pinned to `com.google.ai.edge.litert:litert:2.4.1` and exported as `api` (the rung
  models need the multi-signature `CompiledModel`). arm64-v8a only.
  - This module's `abiFilters` does not limit LiteRT's natives (`libLiteRt.so`, `liblitert_jni.so`; the
    AAR ships several ABIs). The consuming app's `abiFilters` decides which are packaged.
  - Play `ai-delivery` (LiteRT's Play model delivery) is excluded from the dependency. The engine only
    opens models from file paths, and `ai-delivery` would bring Play asset-delivery and WorkManager into
    every consumer (a boot receiver, start-up init, `RECEIVE_BOOT_COMPLETED`). So never use LiteRT's
    `deployment.AiPackModelProvider`, the one class that needs it. The on-device check is `:app`'s
    `SoundGenCoexistenceTest` plus a spike run.
- **Tensors are bound by name, never by position.** Signature keys, input names and shapes are recorded
  in `Sa3Engine` and were dumped from the real files with `sa3spike/pc_reference/dump_sigs.py`.
  Positional buffer order differs from `args_N` order. Re-dump the files before trusting a new model build.
- **The PC mirror stays 1:1 with the engine.** `sa3spike/pc_reference/sa3_port_ref.py` implements the
  same pipeline, including the SplitMix64/Box-Muller noise, so a seed renders the same clip on the PC
  and the phone. Change both together. The noise order per request is fixed: x0, then one draw per
  sampler step, all from that request's own `Noise(seed)`.
- **The tokenizer is pure Java.** `GemmaTokenizer` reproduces `sentencepiece.Encode` for this one model
  (BPE, byte fallback, no BOS/EOS).
- **No device gate lives here.** The engine loads whatever it is given. Its callers decide whether the
  device may run it (CPU features, RAM) and that no other big model is resident.
- **One caller in `:app`.** `data/repository/SoundGenRepository` is the only main-code class that
  constructs an `Sa3Engine`: a fresh engine per batch, on its one static engine thread, behind
  `SoundGenSupport.isDeviceSupported` and the `BigModelGate` lease (contracts in the data-layer
  `CLAUDE.md`; map in `docs/architecture/audio-pipeline.md`). It chooses the clip lengths (65.38 s beds,
  4.45 s one-shots: exact rungs), the threads (4, or 2 when another scene job is queued or running) and
  8 steps, waits for a severely hot phone to cool before a batch and at any step inside it (from the
  progress callback, where an interrupted pause stops the engine by throwing), and does all post-processing (a bed's steady
  part, loop, trim, loudness) itself. The engine returns raw float audio and judges nothing.

## Model folder

Model files are **never committed** (including `tokenizer.model`). `modelDir` holds, as `Sa3Engine.FILES`:

- `tokenizer.model`
- `t5gemma/encoder_fp16.tflite`
- `sa3-sm-sfx/dit_w8a8.tflite`
- `same-s/dec_w8a8.tflite`

The `.tflite` files come from the ungated HF repo `stabilityai/stable-audio-3-optimized` (`tflite/…`),
and the tokenizer from the GitHub repo's `optimized/tflite/models/`. The total is about 1.2 GB. LiteRT
writes a `*.xnnwc` weight cache next to each model on first load, about as large again; delete the
caches whenever a model file is replaced.

## Verify

- **Unit tests:** `SA3_TOKENIZER=<path>/tokenizer.model ./gradlew :soundgen:testDebugUnitTest`.
  - `Sa3MathTest` pins the schedule, the rung lengths and the noise against the PC reference's numbers.
  - `GemmaTokenizerTest` checks the tokenizer against 41 official vectors in
    `src/test/resources/tokenizer_vectors.tsv` (regenerated by `sa3spike/pc_reference/tok_vectors.py`).
    It is skipped when `SA3_TOKENIZER` is not set.
- **On a device:** the models cannot run in a JVM test, so the engine is verified through the spike app.
  Run its PARITY mode, pull the two dumps and compare them with `sa3spike/pc_reference/parity_cos.py`
  (steps in [`sa3spike/README.md`](../sa3spike/README.md)).
  - **PARITY passes when** phone-int8 vs PC-fp32 cos is ≥ 0.990 for the DiT velocity and ≥ 0.989 for the
    decoder audio, each within 0.002 of the PC's own int8-vs-fp32 cos (measured 2026-11-27: DiT 0.99217
    vs 0.99199; decoder 0.98996 vs 0.98997). `parity_cos.py` prints all four numbers.
  - `parity(threads)` writes `parity_dit_v.f32` and `parity_dec.f32` into `<modelDir>/../out`, which
    must exist.
- **After any pipeline change:** re-run `sa3spike/pc_reference/upstream_check.py`, which proves the PC
  mirror equals Stability's unmodified upstream classes.

## Measured in the product (2026-11-28, Galaxy SM-F971B, SM8850, 11 GB, 4 threads, 8 steps)

Batches run by `:app`'s scene jobs, read from the engine's own log lines:

| Batch | Wall | Text | DiT (load + sample) | Decoder | Peak RSS in the text stage |
|---|---|---|---|---|---|
| 2 beds + 2 one-shots | 11.4 s | 1.5 s | 0.3 + 6.2 s | 3.4 s | 2.2 GB |
| 1 bed + 2 one-shots | 6.3 s | 1.1 s | 0.3 + 3.5 s | 1.3 s | 2.1 GB |
| 1 one-shot | 1.5 s | 0.7 s | 0.1 + 0.5 s | 0.2 s | 2.5 GB |
| 3 beds + 2 one-shots, phone at thermal status 4 | 25.5 s | 2.6 s | 0.5 + 15.9 s | 6.3 s | 1.9 GB |
| 2 beds of 65.38 s + 2 one-shots (2026-11-30, screen off) | 23.0 s | 1.9 s | 0.4 + 15.7 s | 5.0 s | 1.9 GB |
| 1 bed of 65.38 s (2026-11-30, screen off) | 11.9 s | 1.6 s | 0.3 + 7.4 s | 2.5 s | 1.9 GB |

- The beds of the first four rows are 38.6 s, the length `:app` asked for until 2026-11-30.
- A 38.6 s bed costs about 2.4–2.6 s of DiT (about 300 ms a step) and 1.0–1.5 s of decoding; a 4.45 s
  one-shot about 0.5–0.6 s and 0.1–0.2 s. A 65.38 s bed (rung 704, what `:app` asks for now) costs about
  7.0–7.3 s of DiT (about 875–910 ms a step) and 2.3–2.4 s of decoding: about 2.4 times a 38.6 s bed, not
  1.7 times, because a DiT step grows faster than the length. Those two rows were measured with the
  screen off, where the one-shots of the same batch were about 20% slower than in the rows above. The
  weight caches make a model load 0.1–0.3 s. On a phone that is already hot (thermal status 4, straight
  after a long on-device analysis run) everything takes about twice as long.
- The peak RSS figure is the process high-water mark, so it also counts whatever else the app holds.
- **A raw clip's level is not flat.** Six 38.6 s beds were measured, each from a different prompt. Every
  one starts 5–19 dB down in its first second. Five of them fall by 13–22 dB over their last 4–9 s (the
  sixth by about 6 dB), as if the model ended the sound inside the requested length. The cause is not
  investigated. The port passes PARITY against Stability's runtime, so this is how the model renders
  these prompts at this length, not a port defect. It depends on the prompt: seven more beds, measured on
  2026-11-29 as `:app` stored them, gave five that are level over the whole loop (rain, river, fire,
  frogs, a room tone) and two with the fade-in and the falling tail (birdsong, which ends in 5 s of
  silence, and an eerie texture). A caller that loops a clip must deal with it: a 2 s tail-into-head
  crossfade makes the wrap continuous but leaves a dip once per loop, so `:app` asks for 65.38 s
  and loops the steady part of the clip when that is 20 s or longer, and the whole clip otherwise
  (see the audio-pipeline doc's gotchas for what that solves and what it does not).
- **A longer clip does not simply have a longer level middle.** Eleven raw beds of 65.38 s were measured
  on 2026-11-30 (per-second level): six stay within about 3 dB from end to end (two room tones, rain,
  river, fire, frogs); three have a level body with a 3–5 s fade-in and a 7–12 s dying tail (a tension
  drone, a mystery texture, birdsong); and two are one slow swell: an eerie texture (rises for about 30
  s, falls over its last 14 s) and a desert wind (13 s fade-in, a 27 s plateau, 25 s of decay, where the
  38.6 s clip of the same prompt had held its level for 24 s). In those two the median second lies on a
  slope, which is why `:app` measures a bed's level from its loud part (the 80th-percentile second).
- Raw output is quiet and varies a lot between prompts: whole-clip RMS from 0.002 (about −54 dBFS, a
  fabric rustle and cicadas) to 0.173 (a storm bed). The caller normalizes loudness.

## Licence

The weights are under the **Stability AI Community License** (free commercial use below US$1M annual
revenue, with registration) plus the **Gemma Terms** (T5Gemma). Clear both, and the
[soundscape licensing rules](../tools/soundscape/CLAUDE.md), before generated audio reaches users.
LiteRT is Apache-2.0.
