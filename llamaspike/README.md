# llamaspike — on-device LLM spike (debug-only library)

Module contract for `:llamaspike` (namespace `com.nimbusbg.llamaspike`). Rail: root
[CLAUDE.md](../CLAUDE.md).

## Purpose

Answer one question on a real phone: can a small local chat model (Gemma 4 E4B, Qwen 3.5 4B, any
GGUF) do the book extraction that currently needs `gpt-6.2-sol`? It is test equipment, not a feature.

## Contracts

- **Never ships.** `:app` consumes it as `debugImplementation` only. Only debug code uses it:
  - `app/src/debug/.../debug/LlmSpikeActivity`;
  - `debug/LocalGemmaFactory`, the debug builds' "On-device Gemma" analysis model behind main's `LocalLlm`
    registry. It shares one instance and serialises `generate` calls.

  Nothing under `app/src/main` may reference it.
  Promoting on-device extraction to a feature means a new release module with its own contract,
  not flipping this dependency.
- **CPU gate.** The native library is built with `-march=armv8.6-a+dotprod+i8mm+fp16` (same as
  `:kittentts`) and will SIGILL elsewhere. Callers must pass `KittenSupport.isDeviceSupported`
  before the first `LlamaSpike.load` / `systemInfo` (which is what loads `libllamaspike.so`).
- **Upstream llama.cpp, pinned.** Tag + SHA-256 in `src/main/cpp/CMakeLists.txt`, fetched at CMake
  configure time (first configure needs network), built statically, always `Release`, CPU only.
  It is deliberately NOT the KittenML fork `:kittentts` pins — that fork predates these model
  architectures. Both `.so` files carry their own llama.cpp; `-Bsymbolic` + `--exclude-libs,ALL`
  keep them from interposing each other.
- **Models are never committed or bundled.** Add one on the phone (Settings → Book analysis → "On-device
  model file") or `adb push <model>.gguf
  /sdcard/Android/data/com.nimbusbg.audiobookcanvas/files/llm_models/`. Which file the app uses is
  `util/LocalModelFiles`' rule (see [app/CLAUDE.md](../app/CLAUDE.md)); the spike lists them all.
- **Add-ons (LoRA).** They are loaded between the model and its context, kept in memory beside it, and at most one
  is on at a time. Each `generate` starts from an empty context, so switching between two calls is safe and costs
  nothing. Nothing here checks that an add-on belongs to the model: llama.cpp refuses only wrong shapes. The
  caller must (`util/ModelAddOn` in `:app`).

## Public surface

`LlamaSpike` (not thread-safe; confine to one thread, `cancel()` excepted):

- `pinCurrentThread(cpuMask)`: `sched_setaffinity` on the calling thread (bit n = cpu n, 0 = all CPUs).
  ggml's worker threads are spawned from the thread that loads and generates and inherit its affinity.
  So call it on that thread before `load` and before `generate`, e.g. to keep the work on the cooler
  core cluster.

- `load(gguf, contextTokens, threads[, threadsBatch[, addOns]])` / `close()` — `threadsBatch` reads the prompt
  (compute-bound), `threads` generates (memory-bound); one value sets both. An add-on that cannot be read is
  logged and does not fail the load.
- `useAddOn(index)` — the add-on (its place in `addOns`) for the following `generate` calls, -1 = the model
  alone, which is also the state after `load`. False when that add-on did not load; the model then answers alone.
- `generate(roles, contents, schemaJson, thinking, maxTokens, temperature, seed, progress)` — one
  chat completion. The model's own chat template (GGUF metadata, jinja) renders the messages. A
  JSON Schema, when given, is compiled to a grammar the sampler cannot leave, so a reply that ends
  with `stop == "eos"` always matches the schema; any other stop reason (`max_tokens`,
  `context_full`, `cancelled`) means truncated JSON. With `thinking == false` the grammar applies from the FIRST token (the
  chat handler's own Gemma 4 grammar is lazy and lets the model open a thought channel first, which
  ran unconstrained); with thinking on, the chat handler's lazy grammar is kept.
- All text crosses JNI as UTF-8 byte arrays (a token can end mid-character; `NewStringUTF` would
  mangle Cyrillic).

## Build

NDK `27.2.12479018`, CMake `3.22.1`, `-DANDROID_STL=c++_static`, `-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON` (16 KB page-size compatible ELF), arm64-v8a only. Bumping
llama.cpp means updating the tag and hash together and re-checking `llama_spike_jni.cpp` against
`common/chat.h` + `common/sampling.h`, whose APIs move between releases.
