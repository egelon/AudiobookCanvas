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

**Run on a phone with a Snapdragon SM8850 (Hexagon v81) on 2027-01-02, with the pruned analysis model: PASS, far above the rule.**

| Tokens a second | Processor | AI chip |
|---|---|---|
| Reading, cool | 95 | 1,470 (batch 256), 1,766 (512), 1,745 (1,024) |
| Reading after minutes without a break | 37 | 1,400 |
| Writing | 10.8 | 18.5 to 23.4 |

- Same next word at 61 of 64 places (95%), mean difference 0.0007.
- The battery went from 31 to 40 °C and the heat level to 4 of 6 in the 5 minutes without a break. The speed settled at about 1,400.
- Free memory stayed at 1.4 GB or more. The model loads in 3 s.

The app's debug builds can use the chip since then (`:llamaspike`, "The AI chip" in its [README](../llamaspike/README.md)); they check its answers on the phone before the first use.

Not measured yet: LoRA add-ons on the chip (its code accepts their F16 multiplications, the speed is unknown), JSON-bound writing, the app's 16,384-token window, other phones.
