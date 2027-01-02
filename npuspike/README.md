# npuspike — how fast the phone's AI chip reads (standalone test app)

Module contract for `:npuspike` (application `com.nimbusbg.npuspike`). Rail: root [CLAUDE.md](../CLAUDE.md).

## Purpose

Answer one question on a real phone: does the AI chip (Qualcomm's Hexagon NPU) read the analysis model's prompts
much faster than the processor? Reading takes more than half of a passage's time on the phone, and pruning the
model did not touch it. It is test equipment, not a feature.

**Decision rule, fixed before the first run:** the chip gives the processor's answers (same next word at 90% or more
of 64 places) and still reads 100 tokens a second or more after minutes without a break: worth building into the app.
Under 60: not worth it. The app prints this verdict itself.

## Contracts

- **Never ships, and the main app never references it.** Its own APK and package. Anything the product needs goes
  into a module of its own.
- **Not part of a normal build.** `settings.gradle` includes this module only when `native/out/` holds its native
  half, which `native/build.sh <hexagon sdk> <android sdk>` makes (Qualcomm's Hexagon SDK 6.7.0.0 for linux x86-64,
  NDK `27.2.12479018`, CMake 3.22.2 or newer). `native/out/` is never committed.
- **The same engine as `:llamaspike`.** The llama.cpp tag, its hash and the processor flags are the same in both, and
  the processor runs use the app's defaults (4 threads, the slower core group, batches of 512). Otherwise the two
  sides of the comparison are not the app's. Change them together.
- **The chip code is upstream's** (`ggml-hexagon`, marked experimental there). `libggml-htp-v*.so` run ON the chip and
  are opened by path, so the APK must be installed with its libraries unpacked (`useLegacyPackaging`), and the
  manifest must name the vendor library `libcdsprpc.so`.
- **The test runs in its own process** (`:bench`) and each line is on disk before the next step starts: a crash in the
  experimental driver costs the rest of the run, never what was measured.
- **The passage is made up in code**, always the same text. No book text here.
- **The model file is the user's**, read through the file chooser from where it is, never copied or committed.

## Check on a PC

`npu_bench_pc <model.gguf> [tokens] [seconds] [threads]` (the same `CMakeLists.txt`, without the Android toolchain)
runs the whole test with the processor playing the chip. The two sides must then agree at 64 of 64 places with
difference 0. This checks the measuring code; it says nothing about the chip.

## State

Built and checked on a PC on 2027-01-02. **Not run on a phone yet.**
