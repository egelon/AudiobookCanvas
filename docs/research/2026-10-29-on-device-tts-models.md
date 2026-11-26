# On-device open-source TTS for Audiobook Canvas — research report

**Date:** 2026-10-29 · **Branch context:** `local-models` · **Status:** research only. No code has been changed, and every integration step below depends on the Phase-0 device spike.

**Method.** A 14-agent research workflow ran 6 web tracks: Dia2, VibeVoice, Kokoro, Android runtimes, expressive alternatives, and lightweight/Bulgarian alternatives. A separate verifier re-opened each track's sources and marked every load-bearing claim CONFIRMED, REFUTED or UNVERIFIABLE. An evaluator built the requirement matrix from the verified dossier. An adversary then tried to refute that matrix, and its challenges were adjudicated in the main loop (§7). Two of the adversary's high-severity claims were re-checked by hand before they were allowed to change a verdict: the Kokoro OOV drop in sherpa-onnx source, and the orchestrator timeout and publish behaviour in this repo. The raw dossier (~350 KB, every claim with a URL) is the workflow output of run `wf_ee887d3e-ed0`. It is not copied here.

---

## TL;DR

| Model | Verdict | One-line reason |
|---|---|---|
| **Dia2-2B** (requested) | ❌ Reject | Not phone-viable: even the 1B sibling took ~190 s for 4 s of audio on a Pixel 8a (~47× slower than real time, 4.6 GB RSS). English only. No preset voices, only 2 speaker slots, and emotion cues are undocumented. |
| **VibeVoice-1.5B** (requested) | ❌ Reject | Really 2.7B params. Desktop CPU runs ~15–22× slower than real time. The model card says research use only. Microsoft **removed the TTS code** on 2025-09-05. English and Chinese only. No emotion control. |
| **Kokoro-82M** (requested) | ⚠️ Fails the emotion requirement | Excellent phone speed and 28 English voices (15F/13M), Apache-2.0. But it has **no emotion control at all** and **no Bulgarian**. Through GPL-free sherpa-onnx 2.x it **silently drops out-of-vocabulary words** such as fictional names. |
| **Supertonic 3** (found in research) | ✅ Best fit, subject to a device spike | ~99M params, ONNX, **31 languages including Bulgarian**, **5 male + 5 female presets**, inline `<laugh>/<breath>/<sigh>` tags (**no audible effect on-device, see §5.1**), **native 44.1 kHz 16-bit WAV**. Has an Android API through sherpa-onnx. Caveats: the vendor has dissolved, the weights are OpenRAIL-M, Bulgarian quality was unmeasured until the Phase-0 test (now passed by ear, §5.1), and there is no working emotion control on-device. |

**Recommendation.** Use **sherpa-onnx v2.0.1** as the single native runtime and **Supertonic 3** as the local neural engine for English and Bulgarian. Keep **OpenAI `gpt-4o-mini-tts`** as the "directed" tier, because no phone-viable model honours free-text acting direction such as "angry, shouting". Keep **platform TextToSpeech** as the zero-download fallback. Do not adopt Kokoro through sherpa-onnx 2.x unless the app supplies phonemes from a non-GPL G2P (grapheme-to-phoneme converter).

**No open model available as of 2026-10 meets all 8 requirements on a phone.** The gap is requirement 6: real emotion guidance. Models that take emotion instructions (Qwen3-TTS, IndexTTS-2, Zonos, Chatterbox, KittenTTS 2, Maya1) are all too slow or too large for a phone today.

---

## 1. What "usable output format" means for this app

From the code:

- **Online TTS:** `GptApiRepository.getSpeech` (`app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/GptApiRepository.java:460`) requests `gpt-4o-mini-tts` with format `"mp3"`. An optional free-text `instructions` field carries the per-line emotion direction from the NER pass.
- **Local TTS:** `TtsRepository` → `TextToSpeech.synthesizeToFile` (`TtsRepository.java:184`) writes 16-bit PCM WAV.
- **Page bake:** `PageBakeRepository` (`TARGET_SAMPLE_RATE = 44_100`, line 48) decodes every clip with MediaExtractor/MediaCodec via `PcmSupport` and resamples it to 44.1 kHz stereo.

**Consequence:** any model that produces PCM samples, at any sample rate, is usable once its float samples are written as a 16-bit PCM WAV with a 44-byte RIFF header (`PcmSupport.wavHeader` already exists). Every model in this report meets requirement 8. Supertonic's native 44.1 kHz even avoids the resample.

---

## 2. The three requested models against the requirements

### 2.1 nari-labs/Dia2-2B — reject

| Req | Finding |
|---|---|
| 1 English | ✅ English only, at most ~2 min per generation (README: *"The model only supports up to 2 minutes of generation in English."*) |
| 2 Multilingual / bg | ❌ |
| 3 On-device | ❌ **Measured:** the Dia2-**1B** LiteRT port on a Pixel 8a took ~190 s for 4 s of audio, with a 3.0 GB model and 4.6 GB peak RSS; the GPU delegate gave no speedup. Dia2-2B is 1.92B F32 params (~7.7 GB). The official code expects CUDA 12.8+. A community GGUF Q4_0 (1.08 GB) needs a custom `audio.cpp-dia2` runtime and reached only RTF ~1.0 on a *desktop GPU*, with ASR errors at Q4_0. |
| 4 Life-like | Expressive dialogue, but the README says *"Quality and voices vary per generation"*. |
| 5 Multiple distinct M/F voices | ❌ No presets. Only `[S1]`/`[S2]` per generation. A stable voice needs a Whisper-transcribed audio prefix per speaker or a fine-tune. |
| 6 Emotion | ⚠️ Undocumented. The parser handles only `[S1]/[S2]` and `<break>`. The Gradio default text uses `(laughs)`, and the GGUF card says such cues are sample-dependent and can hurt intelligibility. (Dia **1.6B** documented ~21 nonverbal tags, but it is also GPU-only.) |
| 7 Output | ✅ 24 kHz mono (Mimi codec). The earlier "44.1 kHz" claim was REFUTED. |
| License | Apache-2.0 (Mimi codec CC-BY-4.0). GitHub inactive since 2025-11-29. |

### 2.2 microsoft/VibeVoice-1.5B — reject

| Req | Finding |
|---|---|
| 1 English | ✅ |
| 2 Multilingual / bg | ❌ English and Chinese only (*"trained only on English and Chinese data"*). `bg` appears only on the separate VibeVoice-ASR models. |
| 3 On-device | ❌ 2.70B params in total; "1.5B" is only the Qwen2.5 LLM. 5.4 GB in BF16. Community GGUF Q4_K (1.9 GB) and ONNX exports exist, but none has run on Android. The only CPU datapoint (ONNX fp32) is 2–3 s per 133 ms frame, ~15–22× slower than real time. |
| 4 Life-like | Expressive long-form speech; background music in a voice prompt leaks into the output. |
| 5 Voices | Clones from 24 kHz reference clips, so the voice count is in principle unlimited. At most 4 speakers per generation. Microsoft removed the official voice presets; only mirrors remain. |
| 6 Emotion | ❌ No tag or instruction field. Community workaround: record one voice at several intensities and map them to speaker slots. |
| 7 Output | ✅ 24 kHz. |
| License | Tagged MIT, but the card says *"limited to research purpose use"*. On 2025-09-05 Microsoft *"removed the VibeVoice-TTS code from this repository"* after misuse. The card also claims an audible AI disclaimer and a watermark in every output; this is UNVERIFIABLE in the open code, and it would block audiobook use if real. |

Its sibling **VibeVoice-Realtime-0.5B** has 61 presets (English 11M/6F), but the community LiteRT port takes ~30 s per short sentence on a Pixel 8a, has no emotion mechanism, and is research-only. Reject it too.

### 2.3 hexgrad/Kokoro-82M — good engine, fails emotion

| Req | Finding |
|---|---|
| 1 English | ✅ American and British English, its strongest language. |
| 2 Multilingual / bg | ⚠️ 8 languages (en-US, en-GB, ja, zh, es, fr, hi, it, pt-BR). **No Bulgarian** and no Bulgarian fine-tune exists. Under sherpa-onnx 2.x only the English and Chinese lexicon front-ends ship. |
| 3 On-device | ✅ Strongest phone evidence of any model, but **on Google's LiteRT package**: Galaxy S26 GPU RTF 0.12 and CPU 0.26, Pixel 10 Pro GPU 0.50 and CPU 0.93, peak memory 340–945 MB (`litert-community/Kokoro-82M`, which needs the C++/NDK runtime). Phone speed through the **sherpa-onnx** path is *unmeasured*; a Kokoro-architecture model ran at RTF ~0.67 on Snapdragon 865/870. |
| 4 Life-like | Uneven. Female voices are good (af_heart A, af_bella A-). The best male voices are only C+ (am_fenrir, am_michael, am_puck) and many are D/F. Weak on utterances under 10–20 tokens, and most dialogue lines are that short. |
| 5 Voices | ✅ 54 voices in total (29F/25M). **English: 15F/13M.** About 10 female and 5 male voices are graded C or better. Style-vector blending can create more voices on the raw ONNX Runtime path; sherpa-onnx exposes speaker ids only. |
| 6 Emotion | ❌ **None (CONFIRMED).** The only controls are speed, voice choice and phoneme overrides. "Emotion tags" in apps such as VoxSherpa are app-level DSP. |
| 7 Output | ✅ 24 kHz float PCM, written as WAV and resampled by the bake. |
| License | Weights Apache-2.0. `ff_siwis` and `jf_*` voices need CC-BY attribution. Some training audio was synthetic output from closed TTS providers (legal review advised). Upstream has been dormant since 2025. |

**Front-end problem (verified in source):** sherpa-onnx v2.0.0 removed GPL espeak-ng. Kokoro now tokenizes through a lexicon only, and in `offline-tts-kokoro-impl.h` (`TokenizeFromLexiconStr`) any word missing from the lexicon is **dropped** with `SHERPA_ONNX_LOGE("OOV word skipped: '%s'", ...)`. Fictional names and rare words would silently vanish from the audio. The only non-dropping path is to pass `GenerationConfig.phonemeCodepoints` from an external G2P, and sherpa's own engine app gets those from `piper-phonemize`, which is GPL espeak-ng. The upstream Python `misaki` path also falls back to espeak-ng. In short: GPL-free Kokoro cannot pronounce unknown words unless the app brings its own non-GPL English G2P.

---

## 3. How to run TTS models on an Android phone

| Runtime | Android form | TTS families | Notes for this app |
|---|---|---|---|
| **sherpa-onnx v2.0.1** (k2-fsa, Apache-2.0, released 2026-10-26) | **JitPack `com.github.k2-fsa:sherpa-onnx:v2.0.1`** (POM resolves) or the GitHub release AAR (49.4 MB for 4 ABIs, ships its own JNI libs plus ONNX Runtime). AAR `minSdk = 21`. Maven Central coordinates could not be verified. | Supertonic (`OfflineTtsSupertonicModelConfig`), Kokoro, Kitten, Matcha, VITS/Piper, Pocket TTS, ZipVoice | **Recommended.** No C++ in the app. Kotlin API: `OfflineTts`, `OfflineTtsConfig`, `GenerationConfig(sid, speed, numSteps, extra)` → `GeneratedAudio{float[] samples, int sampleRate}`. The data classes default every parameter, so Java gets no-arg constructors plus setters. Since v2.0.0 it is GPL-free (espeak-ng and piper-phonemize removed); **do not pin anything below 2.0**. Use the plain CPU execution provider: on an S24 FE, XNNPACK was 2× slower and NNAPI fell back to CPU (NNAPI is deprecated in Android 15). `consumer-rules.pro` is empty, so enabling R8 later needs keep rules. |
| **ONNX Runtime Mobile** (`com.microsoft.onnxruntime:onnxruntime-android`) | AAR, Java API | Anything exported to ONNX | Raw path: you write the front-end, sampling loop and style handling yourself. Required for Kokoro voice blending. |
| **LiteRT / MediaPipe TTS Task** (Google) | `litert-community` bundles; MediaPipe TextToSpeech Task (Kotlin, minSdk 26) | Kokoro, Pocket TTS, Matcha, Qwen3-TTS-0.6B | Source of the best published phone benchmarks. The LiteRT-LM runtime is C++/NDK (Bazel). |
| **ExecuTorch** | Via React Native ExecuTorch, among others | Kokoro (332 MB per language), Supertonic 3 (398 MB, Vulkan on Android) | No latency figures published; it also needs a JS/RN or C++ bridge. |
| **llama.cpp / GGUF** | NDK build | OuteTTS, Orpheus (with a SNAC decoder), Dia2 GGUF (custom fork), VibeVoice GGUF | Built for 0.5–3B autoregressive TTS, which is far too slow on phones today (Qwen3-TTS 1.7B runs at RTF 5–6 on Galaxy phones). |
| **Android `TextToSpeechService`** | Wraps a neural engine as a system TTS engine (for example sherpa's `SherpaOnnxTtsEngine` APKs) | Any | Allows a zero-code check through the app's current `synthesizeToFile` path. **But** sherpa's engine implements no `onGetVoices` and uses one global speaker id, so it **cannot** select a voice per character. Its source uses GPL piper-phonemize, so don't copy it. |

**Practical limits for big models on phones.** Autoregressive codec TTS needs roughly 50–100 audio tokens per second for real time. 0.5–3B models at int4 reach ~20 tok/s on mid-range phones (for example the NeuTTS Air LM on a Galaxy A25) and use 2–5 GB of RAM. For a whole book, sustained background CPU work also runs into Samsung moving the process to little cores within ~25 s, and into lmkd kills at ~2.5 GB RSS even inside a foreground service (both reported by the maxfridbe TTS Runner). Phone-class means non-autoregressive models of roughly 100M parameters or fewer: Supertonic, Kokoro, Kitten, Piper, Matcha, Pocket.

**Model delivery.** Never bundle models in the APK. Download them on demand (Wi-Fi or explicit consent), check SHA-256, and unpack atomically into `getFilesDir()/tts_models/<id>/`. Play Asset Delivery on-demand packs are an alternative that was not researched.

---

## 4. Alternatives matrix (requirements 1–8)

| Model | Params | EN | bg | Phone evidence | M/F presets | Emotion | Out | License | Verdict |
|---|---|---|---|---|---|---|---|---|---|
| **Supertonic 3** | ~99M | ✅ | ✅ (quality unmeasured) | RTF 0.3 on an Onyx Boox Go 6 (Android e-reader, vendor); S24 FE fp32 RTF ~0.47 (community) | **5M / 5F** (M1–M5, F1–F5) | 10 inline nonverbal tags (`<laugh>`, `<breath>`, `<sigh>` named) + speed | 44.1 kHz | MIT code / **OpenRAIL-M** weights; vendor dissolved | **Meets most** |
| Kokoro-82M | 82M | ✅ | ❌ | Best (LiteRT) | 13M / 15F (EN) | ❌ | 24 kHz | Apache-2.0 | Fails emotion |
| Kitten TTS 0.8 | 15/40/80M | ✅ | ❌ | Size-class only; Pi 5 RTF 0.19–0.30 | 4M / 4F | ❌ | 24 kHz | Apache-2.0 | Fails emotion |
| Kyutai Pocket TTS | ~100M | ✅ | ❌ | ~1.0× real time on Pixel 8a (LiteRT) | 26 presets, genders unverified | Reference-audio only (unverified) | 24 kHz | CC-BY-4.0, but some presets come from **non-commercial** expresso/EARS data | Fails |
| Phonon 31M (Gradium, 2026-10-19) | 41M | ✅ | ❌ | Android lib (Rust + NDK build), no published RTF | 12M / 13F (+12 character voices) | ❌ | 24 kHz | Apache-2.0 | Watch list (English voice bank) |
| Piper `bg_BG-dimitar` / sherpa `vits-coqui-bg-cv` | ~60M | – | ✅ | Yes | 1 voice | ❌ | 22 kHz | MIT / unverified | Bulgarian narrator fallback only; Piper needs the espeak `bg` front-end that sherpa 2.x removed |
| Qwen3-TTS-0.6B CustomVoice | ~0.9B | ✅ | ❌ | **RTF 2.6–8.5** on S26 / Pixel 10 Pro | 5M / 4F, only 2 native-English (both male) | ✅ **natural-language instruction** | PCM | Apache-2.0 | Not on-device yet (best emotion fit, watch list) |
| KittenTTS 2 | 1.7B ternary | ✅ | ❌ | Android port exists; emulator 4 s of audio in 30 s | 115 voices | ✅ `[emotion]` tag with 10 values | 24 kHz | Stellon community license (<$1M revenue) | Not on-device |
| Chatterbox / Multilingual / Turbo | 0.35–0.5B | ✅ | ❌ | Desktop CPU only, RTF ~0.95 | Cloning only | Exaggeration knob; Turbo tags | PCM | MIT + Perth watermark | Not on-device |
| NeuTTS Air / 2E | 0.75B / 236M | ✅ | ❌ | Slower than real time on Galaxy A25 (inferred) | Cloning / 4 voices | 2E: 7 emotions | 24 kHz | Apache / revenue-capped | Fails |
| Orpheus 3B | 3.8B | ✅ | ❌ | None | 8 English voices | 8 tags (`<laugh>`, `<sigh>`, …) | 24 kHz | Apache (gated) | Not on-device |
| OmniVoice (k2-fsa) | 0.6B | ✅ | ✅ | None | Voice design | Nonverbal tags | 24 kHz | **CC-BY-NC** | Blocked by license |
| MMS-TTS-bul | 36M | – | ✅ | Not packaged | 1 voice | ❌ | 16 kHz | **CC-BY-NC** | Blocked |
| BgTTS-38M-V2 | 38M (+2 GB stack) | ✅ | ✅ | None (PyTorch) | Cloning | ❌ | 24 kHz | Apache-2.0 | Not on-device |
| GPU-class: IndexTTS-2, Zonos, Maya1, Step-Audio-EditX, Higgs v2, Fish S1-mini, Spark-TTS, CosyVoice3, XTTS-v2, VoxCPM, Sesame CSM-1B | 0.5–6B | ✅ | ❌ | None (6–16 GB VRAM) | Mostly cloning | Strong in several | PCM | Mixed; several non-commercial | Not on-device |

---

## 5. Recommendation (after the adversarial review)

1. **Runtime:** sherpa-onnx v2.0.1 (JitPack or vendored AAR), arm64-v8a (+ x86_64 for the emulator), plain CPU execution provider.
2. **Local neural engine:** **Supertonic 3** for English and Bulgarian, **one engine per book** (no per-line engine mixing; see §7). Voice ids `st3:F1…F5` = sid 0–4 and `st3:M1…M5` = sid 5–9 (from `generate_voices_bin.py`'s sorted glob). M5 is described as a warm storytelling voice, so it suits the Narrator.
3. **Directed tier:** keep OpenAI `gpt-4o-mini-tts`. It is the only option that honours the NER pass's free-text emotion direction.
4. **Fallback:** keep platform TextToSpeech for languages Supertonic lacks and when no model is downloaded.
5. **Kokoro:** do not adopt it through sherpa-onnx 2.x as specified (it drops OOV words). Reconsider only with a non-GPL Java G2P feeding `phonemeCodepoints`, or through raw ONNX Runtime with your own front-end. To widen the voice pool, first evaluate offline-minted Supertonic styles (community style inversion, from consented or CC0 voices) or Phonon for English.
6. **Reject** Dia2-2B and VibeVoice-1.5B (and VibeVoice-Realtime-0.5B).

**Go/no-go: the Phase-0 spike (1–2 days, no app code).** On the developer's phone and on one mid-range phone, run sherpa's `test_supertonic_tts.kt` equivalent and record:

- (a) **fp32 vs int8** quality and speed. Do *not* assume int8 is better: a 2026 study found Supertonic quantization-sensitive, and full dynamic int8 was 2× *slower* than fp32 on an M4 Pro. Sherpa's recipe differs, so this is unproven either way.
- (b) RTF and peak RSS at `numSteps` 5 and 8. Quality collapses at 2 steps (UTMOS 1.53 vs 4.32 at 5).
- (c) A Bulgarian listening test of all 10 presets, including numerals, abbreviations and stress-ambiguous words.
- (d) Whether `<laugh>/<sigh>/<breath>` are actually *audible*. Passthrough is resolved: sherpa's `SupertonicUnicodeProcessor` leaves `<…>` untouched, so the tags reach the model.
- (e) Determinism with a fixed `extra["seed"]`.

Pass criteria: RTF ≤ 1 on the mid-range phone, and acceptable Bulgarian. If Bulgarian fails: use Supertonic for English, and OpenAI or platform TTS for Bulgarian.

### 5.1 Phase-0 results so far (2026-10-29, Samsung SM-F971B, Android 17, 11 GB RAM)

Run on the debug spike (`debug/SupertonicSpikeActivity`) with the sherpa **int8** bundle, 4 threads, CPU execution provider, `numSteps = 8`, seed 42:

| Suite | Result |
|---|---|
| All 10 voices × en/bg (~105-char sentence, 7–10 s of audio each) | **RTF 0.20–0.71, median ~0.38.** Developer listening verdict: **all 10 voices sound great in both English and Bulgarian.** |
| Expression tags (en + bg, F5) | RTF 0.34–0.38. **Tags have no audible effect.** `<laugh>`, `<sigh>` and `<breath>` are silently swallowed: the model doesn't speak the tag text, and produces no laugh, sigh or breath. This matches the third-party report that tags are not available in the free local weights. |
| Short lines ("Stop! Don't move." / "Спри! Не мърдай.") | RTF 0.63 (en) / 0.33 (bg); fixed per-call overhead shows on very short lines. |
| Numbers (en) | RTF 0.25. Pronunciation of numerals still to be judged; the Bulgarian numbers line is not in the CSV yet. |
| Memory | Peak RSS of the whole app process **~590 MB** with the model loaded. |

Against the go/no-go: **speed passes comfortably on this phone** (every line was faster than real time at 8 steps), and **Bulgarian quality passes the developer's listening test**. **Expression tags fail**, so on-device emotion is limited to speed and voice choice. Still open: numerals, determinism (suite 5 not run yet), an fp32-vs-int8 A/B (no fp32 sherpa bundle is published; only needed if int8 artefacts show up), and a mid-range phone run.


**Tag follow-up (same day): official fp32 vs sherpa int8.** The same tagged lines were run through Supertone's own Python pipeline (`helper.py`, onnxruntime 1.31, CPU) with the official fp32 weights from `Supertone/supertonic-3`. Result: a line-leading `<laugh>`, `<sigh>` or `<breath>` renders as **about 0.4–0.5 s of silence**, then normal speech. A mid-line `<laugh>` gives a short pause, and only a bare `<laugh>` with no other text yields ~0.3 s of sound. The phone's int8 clips show the *same* durations and the same leading silence, so neither the int8 compression nor sherpa's text front-end is to blame: **the free weights treat these tags as pauses.**

Bundle facts confirmed by byte comparison: sherpa's "int8" bundle is the official release with only `vector_estimator` (257 → 78 MB) and `vocoder` (101 → 26 MB) quantized. `text_encoder`, `duration_predictor`, `tts.json`, `unicode_indexer.bin` and `voice.bin` are identical to an fp32 build made with sherpa's `generate_indexer_bin.py` / `generate_voices_bin.py`. That also confirms the voice order: F1–F5 = sid 0–4, M1–M5 = sid 5–9. An fp32 sherpa bundle (399 MB) was pushed to the dev phone for a quality and speed A/B in the spike screen.

**Format sweep + "instruction mode" check.** Official sources (archived GitHub README: "10 inline tags (e.g. `<laugh>`, `<breath>`, `<sigh>`) … without prompt engineering or reference audio"; HF card; supertonic-py package; the official web demo) document angle-bracket inline tags only. None list all ten, and none show a tag in a real sentence; the demo's preset texts contain no tags at all. The ONNX graphs accept only `text_ids`, `style_ttl`/`style_dp` (the preset voice vectors), masks, the noise latent and step counters. **There is no instruction or emotion input.** A fp32 sweep of 39 variants × 2 voices (leading, trailing, mid, no-space, `<laugh>…</laugh>` wrapping, self-closing, `<laughs>`, uppercase, `[laugh]`, `(laughs)`, `*laughs*`, doubled, bare, plus 19 other tag names) behaved the same way for documented tags (`<laugh>`, `<sigh>`, `<breath>`) as for made-up ones (`<happy>`, `<clear_throat>`, `<smile>`): +0.3–0.9 s, scaling with the tag's character count, mostly silence. Only spoken text such as "Haha!" adds clearly voiced time. **Conclusion: the open weights don't know the tags; they're read as unpronounceable characters.**
---

## 6. Integration plan for this codebase

Fits the existing listener + `ExecutorService` async model (no coroutines) and the existing clip cache and bake.

> **Implementation status (2026-10-29):** implemented as `VoiceMode.LOCAL_NEURAL` with these decisions: in-app download from the sherpa-onnx GitHub release (SHA-256 pinned, unpacked with commons-compress); a three-way "Voice engine" setting; **Supertonic only, no Kokoro**; **no emotion handling** (the tags failed, see §5.1); a whole job falls back to Android TTS when the model is missing or the language is unsupported. Steps 1–7 and 10–11 below are done in spirit. Step 8 (emotion) and step 9 (text normalization), plus the mirror and the licence file, are parked in `future-edits.md`. The current contract lives in `data/CLAUDE.md` and `docs/architecture/audio-pipeline.md`; the steps below are the original plan, kept for the record.

0. **Prerequisite: fix orchestrator partial publishing.** *(Update, same day: already addressed in the working tree. The orchestrator now uses a `SYNTHESIS_STALL_TIMEOUT_SECONDS` inactivity timeout, measured from line start, and never bakes an incomplete scene; see `data/CLAUDE.md`. The original finding is kept below for the record.)* In `SceneAudioOrchestrator`, each job's latch timeout is `min(MAX_JOB_TIMEOUT_SECONDS, 60 + PER_LINE_TIMEOUT_SECONDS * n)` (lines 608–609), and the clock starts when the job is dispatched. On timeout the job logs *"baking what exists"* (line 613) and publishes the page. `enqueueReadyScenes` without `force` skips pages already baked for the active language, so a page with missing lines stays final. With a CPU-bound local engine behind `SCENE_JOB_PARALLELISM = 2` (line 105), the second job's lines queue behind the first while its clock runs, which leads to spurious timeouts and pages with holes. Fix: measure timeouts from when each line starts executing (or serialize LOCAL_NEURAL scene jobs), and never publish an incomplete page in LOCAL_NEURAL mode (mark it incomplete so the auto path retries).
1. **Dependency:** `implementation 'com.github.k2-fsa:sherpa-onnx:v2.0.1'` (+ the JitPack repo) or `files('libs/sherpa-onnx-2.0.1.aar')`. Add `ndk { abiFilters 'arm64-v8a', 'x86_64' }`.
2. **Model download:** self-hosted mirror (Supertone has dissolved and the GitHub repo is archived; sherpa's `tts-models` release and `supertone-oss-archive` are the upstream copies). Repackage as `.zip` for `java.util.zip`, check SHA-256, unpack atomically, report progress through LiveData, gate on Wi-Fi or consent. Ship the OpenRAIL-M licence text in-app.
3. **Engine wrapper:** `data/singletons/LocalTtsSingleton` (one lazily built `OfflineTts`, released on `onTrimMemory`) and `data/repository/LocalTtsRepository`, which owns a single-thread `ExecutorService` like `TtsRepository`. `synthesizeToFile(text, voiceId, lang, emotion, File, TtsUtteranceListener)` builds a `GenerationConfig` (sid, speed, numSteps, `extra{lang, seed}`), calls the blocking `generate()` off the main thread, writes the WAV, and reports through the listener. Use 2–4 threads.
4. **Orchestrator wiring:** add `VoiceMode.LOCAL_NEURAL`. Replace the boolean `KEY_USE_HQ` (`VoicePreferences.java:30`) with a `voice_engine` list preference (system / local_neural / openai), migrating `true` to openai. Add a LOCAL_NEURAL branch in `synthesizeMissingClips` and `resolveVoice`. Do **not** take `ttsPermits` (that is the network budget).
5. **Clip cache keys:** use a versioned mode key, e.g. `LOCAL_NEURAL/st3-fp32/steps8/seed42/emap1`, in `AudioFileNames.clipFileName`. Use the **same** string in the `gcOrphanClips` live-set builder (line 1076ff), or it will delete fresh clips.
6. **WAV writing:** `util/WavWriter.writePcm16Mono(File, float[], int)`: clamp, scale to int16 little-endian behind a 44-byte header (reuse `PcmSupport.wavHeader`), write to `.tmp`, then rename. The bake needs no change (44.1 kHz matches `TARGET_SAMPLE_RATE`).
7. **Voice catalog:** `util/LocalVoiceCatalog` mirroring `VoicePreferences.openAiVoiceForGender`. `StoryCharacter.voice` stays a free string with an engine prefix (no Room change). Give major characters unique voices; minor characters share. Supertonic's styles are language-agnostic, so a character keeps its voice across translations.
8. **Emotion mapping:** `util/EmotionDirectionMapper` (pure, JVM-tested) maps NER keywords to a **speed only** (angry/urgent/excited → 1.10–1.15; sad/tired/whisper → 0.85–0.9; otherwise 1.0). *No tag injection:* the Phase-0 listening test (§5.1) showed Supertonic's `<laugh>/<sigh>/<breath>` tags have no audible effect on the open weights. The UI should say that local mode does not perform acting directions and that the OpenAI tier does.
9. **Text normalization:** a per-language stage before synthesis that expands numbers, dates, abbreviations and Roman numerals. Neither Supertonic's helper nor sherpa does this, and Supertonic is grapheme-level with no G2P.
10. **Robustness:** disable local_neural on `isLowRamDevice()` or devices under ~4 GB of RAM. Keep one model loaded at a time. Run under the existing foreground `ProcessingService`. Plan for Samsung little-core demotion and lmkd kills: offer generation while charging, and rely on resume through the per-line clip cache. Fall back to ON_DEVICE when the model is missing, fails to init or runs out of memory.
11. **Tests and DOX:** JVM tests for WavWriter, the mapper, the catalog and the clip keys; one instrumented English + Bulgarian smoke test. Update `docs/architecture/audio-pipeline.md` and `app/.../data/CLAUDE.md`, and record Kokoro + G2P and Qwen3-TTS instruction emotion as deferred items in `future-edits.md`.

---

## 7. Adversarial challenges — adjudication

| Challenge | Severity | Ruling |
|---|---|---|
| Orchestrator publishes partial pages on timeout; the shared executor causes spurious timeouts | high | **Accepted.** Verified in `SceneAudioOrchestrator.java:105, 608–613`. Now step 0 of the plan. |
| Kokoro through sherpa 2.x drops OOV words | high | **Accepted.** Verified in `offline-tts-kokoro-impl.h`. Kokoro demoted from secondary engine. |
| int8 Supertonic is not a safe default (quantization sensitivity) | medium | **Accepted.** Phase 0 A/Bs fp32 vs int8. |
| Samsung little-core demotion and lmkd kills during background generation | medium | **Accepted.** Step 10. |
| Use plain CPU EP, not XNNPACK | low | **Accepted.** |
| Tags pass through sherpa; Better Stack says tags are "paywalled" | medium | **Accepted in part.** Passthrough is resolved by reading the source; whether the open weights *honour* the tags remains a listening-test item. |
| 5+5 voice cap is not hard (style inversion) | medium | **Accepted as an option**, with caveats: the Mimocro repo has no licence, and OpenRAIL-M bars impersonation without consent. |
| Text normalization missing | medium | **Accepted.** Step 9. |
| Hybrid Supertonic+Kokoro per line contradicts one-model-at-a-time | medium | **Accepted. Resolved: one engine per book.** |
| Kokoro phone numbers are LiteRT, not sherpa | medium | **Accepted.** Labelled in §2.3. |
| Pocket TTS presets partly non-commercial; reference-audio emotion possible | medium | **Accepted.** Matrix updated; still no Bulgarian. |
| KittenTTS 2 does have an Android port; licence only conditional | low | **Accepted.** Verdict unchanged (too slow). |
| JitPack resolves; AAR minSdk 21; Java can use no-arg constructors | low | **Accepted.** §3 and step 1. |
| System-TTS-engine spike cannot pick per-character voices | low | **Accepted.** §3. |
| sid mapping F1–F5 = 0–4, M1–M5 = 5–9; output stochastic unless `seed` is set | low | **Accepted.** Seed goes into the clip key. |

---

## 8. Risks (highest first)

1. **Supertone has dissolved** (shareholder vote 2026-07-15) and its repo was archived 2026-09-09. There will be no fixes or new voices. Mirror the weights yourself.
2. **OpenRAIL-M** is not OSI open source. Its use restrictions must flow down to users, the licence must ship with the app, and it requires disclosing AI-generated content, so audiobooks need AI-narration labelling. Note: the sherpa-onnx bundle's `LICENSE` file is the MIT *code* licence, and the bundle does **not** include the OpenRAIL-M model licence. Fetch that from `Supertone/supertonic-3/LICENSE` and ship it yourself.
3. **Supertonic's Bulgarian quality is unmeasured**: `bg` is absent from the README WER table and no independent test exists. It is the main reason Supertonic is recommended.
4. **No on-device emotion direction:** the tags are nonverbal events (one user found only `<laugh>` reliable). The OpenAI tier stays necessary for directed performance.
5. **Phone performance evidence is thin** (an e-reader and one community S24 FE number). Budget phones may run at RTF 1–3, and a full book means hours of CPU, heat and battery drain.
6. **Memory:** fp32 ~0.6–1 GB RSS. Out-of-memory risk on 4 GB phones.
7. **Only 5 voices per gender**, so large casts reuse voices.
8. **GPL contamination:** do not copy VoxSherpa, the F-Droid Supertonic app or sherpa's TTS-engine app code (GPL-3.0 or GPL-dependent). Do not use sherpa-onnx < 2.0.
9. **Download size:** ~130 MB (int8) to ~400 MB (fp32) per user, plus mirror hosting costs.

## 9. Open questions

- Real RTF and peak RSS of Supertonic fp32 vs int8 on the developer's phone and a mid-range phone (Phase 0).
- Is Bulgarian acceptable across all 10 presets, and are the presets distinct enough for a cast?
- What are all 10 Supertonic tags, and which are audible?
- Does OpenRAIL-M's disclosure clause require an *audible* disclosure, or is metadata or in-app labelling enough?
- Play Asset Delivery vs a self-hosted download?
- Revisit Qwen3-TTS-0.6B (instruction emotion) when a phone build reaches RTF < 1.

## 10. Key sources

- Dia2: https://huggingface.co/nari-labs/Dia2-2B · https://github.com/nari-labs/dia2 · https://github.com/nari-labs/dia
- VibeVoice: https://huggingface.co/microsoft/VibeVoice-1.5B · https://github.com/microsoft/VibeVoice · https://huggingface.co/mlboydaisuke/VibeVoice-Realtime-0.5B-LiteRT
- Kokoro: https://huggingface.co/hexgrad/Kokoro-82M (+ `VOICES.md`) · https://huggingface.co/litert-community/Kokoro-82M · https://raw.githubusercontent.com/k2-fsa/sherpa-onnx/master/sherpa-onnx/csrc/offline-tts-kokoro-impl.h
- Supertonic: https://github.com/supertone-inc/supertonic · https://huggingface.co/Supertone/supertonic-3 (+ `LICENSE`, `onnx/tts.json`) · https://k2-fsa.github.io/sherpa/onnx/tts/supertonic.html · https://raw.githubusercontent.com/k2-fsa/sherpa-onnx/master/sherpa-onnx/csrc/offline-tts-supertonic-impl.cc · https://en.edaily.co.kr/news/eda202607275504/ · https://arxiv.org/html/2609.28974
- sherpa-onnx: https://github.com/k2-fsa/sherpa-onnx/releases (v2.0.0, v2.0.1) · https://github.com/k2-fsa/sherpa-onnx/pull/4055 · https://raw.githubusercontent.com/k2-fsa/sherpa-onnx/master/android/SherpaOnnxAar/sherpa_onnx/build.gradle.kts · https://jitpack.io/com/github/k2-fsa/sherpa-onnx/v2.0.1/sherpa-onnx-v2.0.1.pom
- Android field reports: https://raw.githubusercontent.com/maxfridbe/vibe_android_tts_runner/main/README.md · https://github.com/maxfridbe/vibe_supertonic_voice_cloner
- Others: https://huggingface.co/litert-community/pocket-tts · https://huggingface.co/kyutai/tts-voices · https://huggingface.co/gradium/phonon-31m-en · https://docs.swmansion.com/react-native-executorch/docs/extensions/text-to-speech
