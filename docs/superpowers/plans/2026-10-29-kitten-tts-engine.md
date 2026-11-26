# KittenTTS 2 Voice Engine + Performance Tags Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add KittenTTS 2 as a fourth, CPU-gated "Voice engine" for overnight generation of new books, and make the NER pass emit per-line mood + performance markup that Kitten performs, OpenAI follows as acting notes, and Supertonic/Android ignore.

**Architecture:** A new release library `:kittentts` (built from the spike's native code; the spike is deleted) (llama.cpp speech LM + ONNX decoder run through the APK's existing ONNX Runtime, all in one JNI call). The app gets `KittenTtsRepository` / `KittenModelRepository` as siblings of `LocalTtsRepository` / `SupertonicModelRepository`, a `VoiceMode.KITTEN` dispatched by `SceneAudioOrchestrator`, and a pure `PerformanceTags` helper that validates and renders tags per engine.

**Tech Stack:** Java 11, Android SDK 35/min 29, NDK 27.2.12479018 + CMake 3.22.1, KittenML llama.cpp fork (commit `2b9912e72245f5597c664d2be44a6e7ba0a3f293`), ONNX Runtime C API 1.28.2 (from sherpa-onnx v2.0.1's `libonnxruntime.so`), Room, OkHttp, JUnit/Robolectric.

**Spec:** `docs/superpowers/specs/2026-10-29-kitten-tts-engine-design.md`

## Global Constraints

- CPU only: `n_gpu_layers = 0`. No GPU backend work.
- Kitten is offered ONLY when the CPU reports `asimddp` AND `i8mm` and total RAM ≥ 8 GB; otherwise the option is hidden and a stored Kitten choice resolves to `ON_DEVICE`. The native library is NEVER loaded before that check passes (it is built `-march=armv8.6-a+dotprod+i8mm+fp16`).
- No PyTorch dependency anywhere.
- The decoder `.onnx` is NEVER committed. `*.onnx` is gitignored; its URL is a constant left empty until the user hosts the file.
- The model download uses its own OkHttp client; never the OpenAI client or key.
- Kitten engine: ONE static single-thread executor owns the native engine; results via `TtsUtteranceListener`; output 24 kHz mono 16-bit WAV through `WavWriter.writePcm16Mono` (existence == validity).
- HuggingFace source pinned to revision `c93cb7c271baa51d9ae8204d5277988906f235a2` of `KittenML/kitten-tts-2`.
- Kitten v1 speaks English books only (`en*`); other languages fall back like Supertonic does.
- Narration lines get no mood and no performance (matching today's empty `emotion`).
- Translated lines: Kitten gets `[mood]` only, OpenAI gets `emotion` only.
- DB: bump `AudiobookProjectDatabase` version 13 → 14 with NO migration (pre-release destructive stance).
- DOX: each task updates the contract docs its change touches (named in the task).
- Tests may use Java 11 APIs (`List.of`, `String.repeat`) — they run on the JVM; app code must stay within minSdk 29.
- Commits: the user has not authorised commits on this branch. Each "Commit" step = `git add` the listed files and STOP; run `git commit` only once the user says so.
- Build: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew …` from the repo root (Git Bash). adb: `/f/Programs/Android_SDK/platform-tools/adb.exe` (prefix shell paths with `MSYS_NO_PATHCONV=1`). Ask before installing on the phone if someone else may be using it.

## Review Focus

1. **The LLM changes a word, drops punctuation, or emits unbalanced/unknown markup in `performance`** → the line keeps its mood but is spoken from the plain text; nothing from a bad `performance` reaches any engine. (Task 2 tests.)
2. **The book text itself contains `<…>`, `[…]` or `(((…)))`** (HTML-ish leftovers, editorial brackets) → the original line is never altered, and its literal brackets are not misread as Kitten tags in the plain path. (Task 2 test `literalBracketsInBookTextAreNotTags`.)
3. **Long narration paragraphs (> 380 chars)** → Kitten speaks the whole paragraph (split at sentence boundaries, each chunk carrying the same `[mood]`), never truncated at the token cap. (Task 6 tests on `KittenTextChunker`.)
4. **Kitten selected but unusable** (model missing, partial download, unsupported CPU, non-English book) → the job falls back to Android voices and Settings explains why; no crash, no SIGILL. (Task 6 `resolveEffectiveMode` tests, Task 7 manual check.)
5. **Interrupted or unconfigured download** (network drop mid-gguf, app killed, decoder URL still empty) → resumes per file from where it stopped; with no decoder URL the status is `ERROR` with a clear message and nothing is marked installed. (Task 5 tests.)

---

### Task 1: Build the release `:kittentts` module (ONNX decoder, CPU gate) and delete the spike

The spike proved the model runs; only its native pieces carry over: the llama.cpp JNI generation loop (`kittenspike/src/main/cpp/kitten_jni.cpp`), the NEON `TQ2_1` patch (`patch_tq2_1_arm.cmake`) with its self-test, and the CMake setup. Everything else of the spike is deleted.

**Files:**
- Create: `kittentts/build.gradle` (`com.android.library`, namespace `com.nimbusbg.kittentts`, compileSdk 35, minSdk 29, ndkVersion `27.2.12479018`, abiFilters `arm64-v8a`, `-DANDROID_STL=c++_static`, CMake 3.22.1; NO PyTorch), `kittentts/.gitignore` (`/build`, `/.cxx`)
- Create: `kittentts/src/main/cpp/CMakeLists.txt`, `patch_tq2_1_arm.cmake`, `kitten_jni.cpp` (moved from the spike), plus `onnx_decoder.h/.cpp`; FetchContent the ONNX Runtime v1.28.2 **headers only** (`onnxruntime_c_api.h`); link `dl`, no ORT library
- Create: `kittentts/src/main/java/com/nimbusbg/kittentts/KittenNative.java`, `KittenEngine.java`, `KittenSupport.java`
- Create: `kittentts/tools/convert_decoder.py`, `onnx_postprocess.py`, `check_parity.py`, `requirements.txt` (from scratchpad `ox/convert.py` keeping `--deterministic`, `ox/c2i.py` + `ox/q.py` as `--int8`, `ox/chaos.py` + `ox/final.py`; all paths as arguments; Python 3.13, CPU `torch`, `onnx`, `onnxscript`, `onnxruntime`, `numpy`)
- Create: `kittentts/model-notice/LICENSE.md` (upstream LICENSE.md, sha256 `3be75a42ccf71515b18094f116a2f271ac599334fed980ede7021b4636d01212`), `kittentts/src/main/assets/kitten/NOTICE.txt` (the attribution text required by §IV(a) of the licence, verbatim)
- Create: `kittentts/README.md` (module contract: pipeline, NEON patch + `-march` caveat, CPU gate, decoder conversion + parity numbers, decoder hosted by the user and never committed, licence)
- Delete: `kittenspike/` (whole module), `app/src/debug/java/com/nimbusbg/audiobookcanvas/debug/KittenSpikeActivity.java`, its `<activity>` + launcher icon in `app/src/debug/AndroidManifest.xml` and any Kitten-only debug resources
- Modify: `settings.gradle` (`include ':kittentts'` replacing `:kittenspike`), `app/build.gradle` (`implementation project(':kittentts')` replacing `debugImplementation project(':kittenspike')`), `.gitignore` (`*.onnx`, `*.onnx.data`)
- Test: `app/src/test/java/com/nimbusbg/audiobookcanvas/util/KittenSupportTest.java`
- Modify: root `CLAUDE.md` (Child DOX Index: `kittentts/README.md` — release module, CPU-gated; remove the kittenspike line), `app/CLAUDE.md` (drop the Kitten spike from the debug-spikes paragraph), `docs/architecture/build-and-tooling.md`

**Interfaces:**
- Produces (native): `OnnxDecoder(const std::string& path, int threads)` — `dlopen("libonnxruntime.so", RTLD_NOW)` (sherpa-onnx's copy, already in the APK), `dlsym("OrtGetApiBase")`, `GetApi(ORT_API_VERSION)`; a NULL api is a clear "ONNX Runtime version mismatch" error. Intra-op threads = `threads`, graph optimisation ALL. `std::vector<float> decode(const std::vector<int64_t>& tokens, const json& voice)` appends 3 × `4299` and feeds `tokens:int64[1,T]`, `prompt_token:int64[1,P]` (voice `prompt_token[0]`), `prompt_feat:float32[1,F,80]` (`prompt_feat[0]`), `embedding:float32[1,192]` (`embedding[0]`); output `audio:float32[1,S]`.
- Produces (JNI, `KittenNative`): `static native long nativeLoad(byte[] modelPathUtf8, byte[] decoderPathUtf8, byte[] configJsonUtf8, int threads)`; `static native float[] nativeSynthesize(long handle, byte[] textUtf8, byte[] voiceJsonUtf8, int seed, boolean expressive, int maxTokens)` (LM then decoder, both native; 24 kHz mono); `static native void nativeFree(long handle)`; `static native String nativeKernelSelfTest()`.
- Produces (Java): `KittenEngine.load(File dir, int threads) throws IOException` (calls `KittenSupport.loadNative()`, then runs the kernel self-test once per process and throws `IllegalStateException` unless it contains `PASSED`); `float[] synthesize(String text, String voiceName, int seed)` (expressive preset iff `KittenEngine.hasMarkup(text)`); `static boolean looksLikeModelDir(File dir)` (needs `config.json`, `model-tq2_1.gguf`, `decoder.onnx`, `voices/`); `SAMPLE_RATE = 24_000`; `close()`. Not thread-safe.
- Produces: `public static boolean KittenSupport.cpuSupports(String procCpuinfo)` — true iff a `Features` line contains both the `asimddp` and `i8mm` tokens; `public static boolean isDeviceSupported(Context ctx)` — `arm64-v8a` in `Build.SUPPORTED_ABIS`, `cpuSupports(/proc/cpuinfo)` (read once, cached), `MemoryInfo.totalMem >= 7_500_000_000L`; `static synchronized void loadNative()` — `System.loadLibrary("kittenjni")`, throws `IllegalStateException` when unsupported. No static initializer loads the library.
- Produces (tools): `python -I convert_decoder.py <decoder.pt> <voice.json> <out.onnx> [--deterministic]`; `python -I onnx_postprocess.py <in.onnx> <out.onnx> [--int8]`; `python -I check_parity.py <decoder.pt> <onnx> <voices_dir>`.

- [ ] **Step 1: Failing tests** (`KittenSupportTest`):

```java
@Test public void needsBothDotprodAndI8mm() {
    assertTrue(KittenSupport.cpuSupports("processor\t: 0\nFeatures\t: fp asimd asimddp i8mm sve2\n"));
    assertFalse(KittenSupport.cpuSupports("Features\t: fp asimd asimddp sve2\n"));
    assertFalse(KittenSupport.cpuSupports("Features\t: fp asimd i8mm\n"));
    assertFalse(KittenSupport.cpuSupports(""));
}
@Test public void tokenMatchNotSubstring() {
    assertFalse(KittenSupport.cpuSupports("Features\t: asimddpx i8mmx\n"));
}
```

- [ ] **Step 2:** `./gradlew :app:testDebugUnitTest --tests '*KittenSupportTest'` → FAIL (class missing).
- [ ] **Step 3:** Create the module, move the native pieces, write `OnnxDecoder` + `nativeSynthesize`, `KittenEngine`, `KittenSupport`; delete the spike module and activity; move the conversion tools.
- [ ] **Step 4:** Tests pass. `./gradlew :app:assembleDebug` succeeds; `unzip -l app/build/outputs/apk/debug/app-debug.apk | grep -c -i pytorch` → `0`; `grep -rn kittenspike --include=*.gradle --include=*.xml --include=*.java --include=CLAUDE.md .` → nothing.
- [ ] **Step 5 (PC):** regenerate both decoders with the tools (fp32 ≈ 313 MB, int8 ≈ 177 MB) and run `check_parity.py`: ONNX-vs-torch log-spectral distance within 0.1 of torch-1-vs-8-thread (≈ 0.22–0.28), int8 ≤ 0.35. `git status` shows no `.onnx`.
- [ ] **Step 6:** Commit (stage only).

---

### Task 2: `PerformanceTags` — validate and render markup (pure)

**Files:**
- Create: `app/src/main/java/com/nimbusbg/audiobookcanvas/util/PerformanceTags.java`
- Test: `app/src/test/java/com/nimbusbg/audiobookcanvas/util/PerformanceTagsTest.java`

**Interfaces:**
- Produces:
  - `public static final List<String> MOODS` = `angry, contemplative, excited, joyful, mundane, nervous, sad, stern, surprised, tender`
  - `public static final List<String> EVENTS` = `pause, sigh, gasp, laugh, giggle, sob, scoff, growl, um, gulp`
  - `@Nullable static String normalizeMood(@Nullable String mood)` — lower-cased member of `MOODS`, else null
  - `static String strip(String markup)` — removes `<event>` for events in `EVENTS` and unwraps `(((x)))` → `x`; collapses the whitespace a removed event leaves
  - `@Nullable static String sanitize(@Nullable String performance, String line)` — null if blank; removes unknown `<…>` tags first; returns the markup iff `ws(strip(markup)).equals(ws(line))` (ws = trim + collapse runs of whitespace), AND every `(((` has a matching `)))` with no nesting; else null
  - `static String kittenText(@Nullable String mood, @Nullable String performance, String spokenText, boolean translated)` — `"[" + mood + "] "` prefix when mood non-null; body = `performance` when non-null and not translated, else `spokenText`
  - `@Nullable static String openAiInstructions(@Nullable String emotion, @Nullable String performance)` — emotion (trimmed) followed by one sentence per cue, in order: event → `"<Event> after '<last ≤3 words before it>'."` (or `"Start with a <event>."` at line start), emphasis → `"Stress '<word(s)>'."`; null when both inputs give nothing. Event words: `pause`→"Pause", `um`→"Hesitate ('um')", others capitalised.

- [ ] **Step 1: Failing tests** (`PerformanceTagsTest`):

```java
@Test public void acceptsMarkupThatStripsToTheLine() {
    assertEquals("I suppose <sigh> we have no choice.",
        PerformanceTags.sanitize("I suppose <sigh> we have no choice.", "I suppose we have no choice."));
}
@Test public void rejectsChangedWords() {
    assertNull(PerformanceTags.sanitize("I guess <sigh> we have no choice.", "I suppose we have no choice."));
}
@Test public void rejectsUnbalancedEmphasis() {
    assertNull(PerformanceTags.sanitize("I told you (((never to open it.", "I told you never to open it."));
}
@Test public void unknownTagsAreRemovedNotFatal() {
    assertEquals("Fine. <sigh> Go.", PerformanceTags.sanitize("Fine. <shrug> <sigh> Go.", "Fine. Go."));
}
@Test public void literalBracketsInBookTextAreNotTags() {
    String line = "He typed <b> and [sic] into the box.";
    assertEquals("[sad] " + line, PerformanceTags.kittenText("sad", null, line, false));
    assertNull(PerformanceTags.sanitize("He typed and [sic] into the box.", line));
}
@Test public void kittenTranslatedGetsMoodOnly() {
    assertEquals("[sad] Предполагам.", PerformanceTags.kittenText("sad", "I suppose <sigh>.", "Предполагам.", true));
}
@Test public void kittenNoMoodNoPrefix() {
    assertEquals("Hello.", PerformanceTags.kittenText(null, null, "Hello.", false));
}
@Test public void openAiNotesDescribeCues() {
    assertEquals("weary. Sigh after 'I suppose'. Stress 'never'.",
        PerformanceTags.openAiInstructions("weary", "I suppose <sigh> I said (((never)))."));
}
@Test public void moodNormalisation() {
    assertEquals("sad", PerformanceTags.normalizeMood(" Sad "));
    assertNull(PerformanceTags.normalizeMood("melancholy"));
    assertNull(PerformanceTags.normalizeMood(""));
}
```

- [ ] **Step 2:** Run `--tests '*PerformanceTagsTest'` → FAIL (class missing).
- [ ] **Step 3:** Implement with precompiled `Pattern`s; no Android imports (plain JUnit).
- [ ] **Step 4:** Tests pass.
- [ ] **Step 5:** Commit (stage only).

---

### Task 3: NER emits `mood` + `performance`; store them on `CharacterLine`

**Files:**
- Modify: `app/src/main/java/com/nimbusbg/audiobookcanvas/data/network/ChunkExtractionResponseSchema.java` (ner item: add `mood` `{"type":"string","enum":[…10 moods…, ""]}` and `performance` `{"type":"string"}`, both in `required`; Javadoc)
- Modify: `data/network/GptCharacterLine.java` (fields `mood`, `performance` + getters/setters)
- Modify: `data/repository/GptApiRepository.java` `[ner_block]` prompt (after the `emotion` paragraph)
- Modify: `data/local/entities/CharacterLine.java` (nullable `@ColumnInfo(name="mood") String mood`, `@ColumnInfo(name="performance") String performance` + accessors)
- Modify: `data/local/AudiobookProjectDatabase.java` (`version = 14`; no migration)
- Modify: `data/repository/AudiobookRepository.java:463-469` (ingest)
- Test: extend the existing NER/schema parser test class that covers `ChunkExtractionResponseSchema` (find with `grep -l ChunkExtraction app/src/test -r`) — or create `ChunkExtractionSchemaPerformanceTest.java`
- Modify: `app/src/main/java/com/nimbusbg/audiobookcanvas/data/CLAUDE.md` (line fields contract), `docs/architecture/data-persistence.md`, `docs/architecture/network-layer.md`

**Interfaces:**
- Consumes: `PerformanceTags.normalizeMood`, `PerformanceTags.sanitize` (Task 2).
- Produces: `CharacterLine.getMood()/setMood(String)`, `getPerformance()/setPerformance(String)` — both null for Narrator lines and for lines without valid data.

Prompt text to add (exact copy): `"'mood' is the single best match for the DIALOGUE line's delivery from: angry, contemplative, excited, joyful, mundane, nervous, sad, stern, surprised, tender; empty string for narration. 'performance' is the dialogue line copied EXACTLY (every word and punctuation mark unchanged) with optional voice-acting markup inserted: vocal events <sigh> <laugh> <gasp> <sob> <giggle> <scoff> <growl> <gulp> <um> <pause> placed where they would be heard, and (((word))) around at most one or two words that carry the stress. Use markup sparingly - only where a performer clearly would. Empty string for narration and when no markup fits.\n"`

- [ ] **Step 1: Failing test** — schema JSON contains `"mood"` with the 11-value enum and `"performance"`, both listed in the ner item's `required`; a parsed `GptCharacterLine` from a sample JSON exposes `getMood()`/`getPerformance()`.
- [ ] **Step 2:** Run → FAIL.
- [ ] **Step 3:** Implement schema, POJO, prompt, entity, version bump. Ingest: for non-Narrator lines `cl.setMood(PerformanceTags.normalizeMood(gl.getMood()))` and `cl.setPerformance(PerformanceTags.sanitize(gl.getPerformance(), gl.getLine()))`.
- [ ] **Step 4:** Test passes; `./gradlew :app:testDebugUnitTest` all green; `:app:compileDebugJavaWithJavac` exports schema v14 (`app/schemas/.../14.json` appears).
- [ ] **Step 5:** Commit (stage only), including the new schema JSON.

---

### Task 4: Engine-specific rendering + clip keys in the orchestrator

**Files:**
- Modify: `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/SceneAudioOrchestrator.java` (synthesis loop ~`:586-603`, `synthesizeOpenAi` `:808`, GC live-set `:1225-1242`)
- Test: `app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/SpokenInputTest.java`
- Modify: `docs/architecture/audio-pipeline.md`, `data/CLAUDE.md` (clip key = exactly what the engine receives)

**Interfaces:**
- Consumes: `PerformanceTags.kittenText`, `openAiInstructions` (Task 2); `CharacterLine.getMood/getPerformance` (Task 3).
- Produces: `static final class SpokenInput { final String text; @Nullable final String instructions; }` and `static SpokenInput SceneAudioOrchestrator.renderFor(VoiceMode mode, CharacterLine line, String spokenText, boolean translated)`:
  - `OPENAI` → `(spokenText, translated ? line.getEmotion() : openAiInstructions(line.getEmotion(), line.getPerformance()))`
  - `KITTEN` (added in Task 6; leave a `default` branch now) → `(kittenText(mood, performance, spokenText, translated), null)`
  - `ON_DEVICE`, `LOCAL_NEURAL` → `(spokenText, null)`
  - Clip name at BOTH sites = `AudioFileNames.clipFileName(clipModeKey(mode), voice, lang, input.text, input.instructions)`. (One-time re-key of Android/Supertonic clips, whose key previously included `emotion` — acceptable pre-release.)
  - `synthesizeOpenAi` sends `input.instructions`; local engines receive `input.text`.

- [ ] **Step 1: Failing tests** — `openAiUntranslatedGetsCueNotes`, `openAiTranslatedGetsEmotionOnly`, `supertonicAndAndroidGetPlainTextNoInstructions`, each building a `CharacterLine` with emotion `"weary"`, mood `"sad"`, performance `"I suppose <sigh> so."`, line `"I suppose so."` and asserting the `SpokenInput` fields.
- [ ] **Step 2:** Run → FAIL.
- [ ] **Step 3:** Implement `renderFor`; thread `SpokenInput` through the synthesis lists (replace `spokenTexts` with `inputs`) and the GC live set (translated = the overlay branch).
- [ ] **Step 4:** Tests + full unit suite pass.
- [ ] **Step 5:** Commit (stage only).

---

### Task 5: Shared resumable download + `KittenModelRepository`

**Files:**
- Create: `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/ResumableDownload.java` (moved from `SupertonicModelRepository`: `fetchResumable`, `bodyOffset`, `verifySha256`, `FatalDownloadException`, `toHex`)
- Modify: `SupertonicModelRepository.java` (delegate; behaviour unchanged) and move the matching tests from `SupertonicModelRepositoryTest` into `ResumableDownloadTest`
- Create: `data/repository/KittenModelRepository.java`
- Create: `data/repository/KittenVoiceSplitter.java`
- Test: `app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/KittenModelRepositoryTest.java`, `KittenVoiceSplitterTest.java`, `ResumableDownloadTest.java`
- Modify: `data/CLAUDE.md` (model repos share `ResumableDownload`; Kitten files + no API key), `app/CLAUDE.md`

**Interfaces:**
- Produces: `static void ResumableDownload.fetch(OkHttpClient client, String url, File partial, long expectedBytes) throws IOException`; `static void verifySha256(File f, String expectedHex) throws IOException` (deletes on mismatch, throws `FatalDownloadException`); `static long bodyOffset(int code, long requestedFrom, @Nullable String contentRange)`.
- Produces: `KittenModelRepository(Context)` with the same public surface as `SupertonicModelRepository` (`Status`, `State`, `getState()`, `getModelDir()`, `isInstalled()`, `download()`, `delete()`), process-wide static executor + LiveData. Files (`static final ModelFile[] FILES`, each `{url, fileName, bytes, sha256}`):
  - `config.json` — 2 435 B — `1b9ec1e0fe936b6233c0f25a984af52b1860f1704a7ad725f1d6aaa114a52599`
  - `model-tq2_1.gguf` (`cpp/model-tq2_1.gguf`) — 1 029 076 832 B — `c6ad7ee1dbda3fd7a2b3dc3b8b1689f4687f761b7bd6509569b5592f543548f7`
  - `voices.json` (`cpp/student_w4/voices.json`) — 41 084 348 B — `5aa77686471a5fedfb6452322bce06d8bfdec8af33329aa24f450b9d71918d8b`
  - `LICENSE.md` — 12 462 B — `3be75a42ccf71515b18094f116a2f271ac599334fed980ede7021b4636d01212`
  - `decoder.onnx` — `DECODER_URL = ""`, `DECODER_BYTES`/`DECODER_SHA256` from Task 9 Step 1
  - HF URLs: `https://huggingface.co/KittenML/kitten-tts-2/resolve/c93cb7c271baa51d9ae8204d5277988906f235a2/<path>`
  - Install dir `filesDir/kitten_models/kitten-tts-2/`; dev side-load dir `getExternalFilesDir(null)/kitten_models/kitten-tts-2/` accepted when complete (like Supertonic). Free-space check ≥ 2.6 GB. Each file downloads to `<name>.part`, verified, renamed; finished files are skipped on resume. After `voices.json` verifies, `KittenVoiceSplitter.split(voicesJson, voicesDir)` runs, then `voices.json` is deleted. `NOTICE.txt` is copied from the `:kittentts` asset `kitten/NOTICE.txt`.
  - Empty `DECODER_URL` → before any network: `State(ERROR, 0, "Kitten decoder download is not configured yet")`.
- Produces: `static int KittenVoiceSplitter.split(File voicesJson, File outDir) throws IOException` — streams with `com.google.gson.stream.JsonReader` (Gson is already a dependency and runs in plain JUnit, unlike `android.util.JsonReader`); writes each top-level member to `outDir/<Name>.json` atomically; returns the count; names must match `[A-Za-z0-9_-]+` (others skipped).

- [ ] **Step 1: Failing tests:** `ResumableDownloadTest` (moved resume/offset tests, unchanged assertions); `KittenVoiceSplitterTest.splitsEachVoiceToItsOwnFile` (2-voice JSON → 2 files whose content parses back to the same objects), `skipsUnsafeNames` (`"../x"` skipped); `KittenModelRepositoryTest.emptyDecoderUrlReportsNotConfigured`, `completenessNeedsAllFilesAndVoicesDir`.
- [ ] **Step 2:** Run → FAIL.
- [ ] **Step 3:** Extract `ResumableDownload` (Supertonic tests still pass untouched apart from the move), implement splitter and repository.
- [ ] **Step 4:** Full unit suite passes.
- [ ] **Step 5:** Commit (stage only).

---

### Task 6: `KittenTtsRepository`, voices, `VoiceMode.KITTEN`, orchestrator dispatch

**Files:**
- Create: `app/src/main/java/com/nimbusbg/audiobookcanvas/util/KittenVoices.java`
- Create: `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/KittenTextChunker.java`
- Create: `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/KittenTtsRepository.java`
- Modify: `util/VoicePreferences.java` (`VoiceMode.KITTEN`, `ENGINE_KITTEN = "kitten"`, `resolveMode`/`engineValueFor`)
- Modify: `data/repository/SceneAudioOrchestrator.java` (dispatch branch, `effectiveMode`, `clipModeKey`, `resolveVoice`, `renderFor` KITTEN branch, engine-load guard like LOCAL_NEURAL)
- Modify: `viewmodels/ProcessTextFileViewModel.java` (voiceNameProvider KITTEN → `KittenVoices.voiceForGender`)
- Test: `KittenVoicesTest`, `KittenTextChunkerTest`, extend `VoicePreferencesModeTest`, `SceneAudioOrchestratorModeTest` (new, pure statics)
- Modify: `data/CLAUDE.md`, `docs/architecture/audio-pipeline.md`, root `CLAUDE.md` (TtsRepository paragraph: four engines)

**Interfaces:**
- Consumes: `KittenModelRepository.getModelDir()/isInstalled()` (Task 5), `KittenSupport.isDeviceSupported` (Task 1), `KittenEngine.load/synthesize` (Task 1), `PerformanceTags.kittenText` (Task 2).
- Produces:
  - `KittenVoices`: `PREFIX = "kit:"`; `FEMALE_VOICES` = `kit:Kiki, kit:Bella, kit:Claire, kit:Diana, kit:Eleanor, kit:Grace, kit:Iris, kit:Luna`; `MALE_VOICES` = `kit:Bruno, kit:Alfred, kit:Dante, kit:Elliot, kit:Frank, kit:Hugo, kit:Marcus, kit:Victor`; `NARRATOR_VOICE = "kit:AudiobookNarratorFemale"` (the implementer confirms genders by ear on the phone and may swap names within the same list sizes); `isKittenVoice`, `voiceName(String voice)` (strips prefix), `displayName`, `voiceForGender(gender, index)`, `defaultVoiceFor(name, gender, isNarrator)` (same contract as `SupertonicVoices`), `boolean supportsLanguage(@Nullable String appLang)` → true iff it starts with `en`.
  - `static List<String> KittenTextChunker.split(String text, int maxChars)` with `maxChars = 380`: split at sentence ends (`.!?…` + space), then at `,;:` if a sentence is still longer, then at spaces; never inside `<…>` or `(((…)))`; a leading `[mood] ` is removed first and re-prefixed to every chunk.
  - `KittenTtsRepository(Context)`: `CLIP_KEY = "kitten-tts-2/" + decoderSha256.substring(0,12) + "/seed42/t8"`; `isReady(appLang)` = device supported && model installed && `KittenVoices.supportsLanguage`; `boolean awaitEngineLoaded()`; `void synthesizeToFile(String text, String voice, String appLang, File out, TtsUtteranceListener listener)` (chunks via `KittenTextChunker`, concatenates samples with 120 ms silence between chunks, one WAV); `static void releaseEngine(@Nullable Runnable then)`. Threads = 8, seed 42, maxTokens 1000 per chunk.
  - `static VoiceMode SceneAudioOrchestrator.resolveEffectiveMode(VoiceMode preferred, boolean localReady, boolean kittenReady)` — LOCAL_NEURAL without `localReady` → ON_DEVICE; KITTEN without `kittenReady` → ON_DEVICE; else preferred. `effectiveMode` delegates to it.
  - `clipModeKey(KITTEN) = "KITTEN/" + KittenTtsRepository.CLIP_KEY`.

- [ ] **Step 1: Failing tests:**

```java
@Test public void longParagraphSplitsAtSentencesAndKeepsMood() {
    String s = "[sad] " + "This is a sentence that goes on. ".repeat(20).trim();
    List<String> parts = KittenTextChunker.split(s, 380);
    assertTrue(parts.size() > 1);
    for (String p : parts) { assertTrue(p.startsWith("[sad] ")); assertTrue(p.length() <= 380 + 6); }
    assertEquals(PerformanceTags.strip(s.substring(6)), String.join(" ", parts).replace("[sad] ", "").trim());
}
@Test public void neverSplitsInsideMarkup() { /* a 400-char line whose only spaces near the cut are inside (((two words))) → cut lands outside */ }
@Test public void shortTextIsOneChunk() { assertEquals(List.of("Hi."), KittenTextChunker.split("Hi.", 380)); }
@Test public void kittenFallsBackWhenNotReady() {
    assertEquals(VoiceMode.ON_DEVICE, SceneAudioOrchestrator.resolveEffectiveMode(VoiceMode.KITTEN, true, false));
    assertEquals(VoiceMode.KITTEN, SceneAudioOrchestrator.resolveEffectiveMode(VoiceMode.KITTEN, false, true));
}
@Test public void kittenEngineValueRoundTrips() {
    assertEquals(VoiceMode.KITTEN, VoicePreferences.resolveMode("kitten", false));
    assertEquals("kitten", VoicePreferences.engineValueFor(VoiceMode.KITTEN));
}
@Test public void kittenEnglishOnly() { assertTrue(KittenVoices.supportsLanguage("en_US")); assertFalse(KittenVoices.supportsLanguage("bg_BG")); }
@Test public void kittenClipKeyDiffersFromOtherModes() { assertNotEquals(SceneAudioOrchestrator.clipModeKey(VoiceMode.KITTEN), SceneAudioOrchestrator.clipModeKey(VoiceMode.LOCAL_NEURAL)); }
```

- [ ] **Step 2:** Run → FAIL.
- [ ] **Step 3:** Implement the classes and orchestrator branches (mirror every `LOCAL_NEURAL` branch; KITTEN engine load failure → return null, no bake). `KittenModelRepository.delete()` calls `KittenTtsRepository.releaseEngine` first.
- [ ] **Step 4:** Full unit suite passes; `:app:assembleDebug` succeeds.
- [ ] **Step 5:** Commit (stage only).

---

### Task 7: Settings + Character Settings UI

**Files:**
- Modify: `res/xml/root_preferences.xml` (`kitten_model` Preference after `supertonic_model`), `res/values/arrays.xml` (engine entries/values gain `kitten`), `res/values/strings.xml`
- Modify: `views/SettingsFragment.java`, `viewmodels/SettingsViewModel.java` (download/resume/delete dialogs, status summaries, toasts — mirror Supertonic; on unsupported devices remove the `kitten` entry from the ListPreference at runtime and hide `kitten_model`)
- Modify: `viewmodels/CharacterSettingsViewModel.java`, `views/CharacterSettingsFragment.java` (KITTEN voice list via `KittenVoices`, preview to `voice_sample.wav` with an English sample, per-character default preselection)
- Modify: `docs/architecture/presentation-layer.md`

Copy (exact):
- `voice_engine_option_kitten`: `Kitten expressive voices (on-device, high-end phones, slow — best overnight)`
- `kitten_model_title`: `Kitten voice model`
- summaries: MISSING `Not downloaded (~1.4 GB)`; DOWNLOADING `Downloading… %d%%`; PAUSED `Paused at %d%% — tap to resume`; INSTALLING `Preparing voices…`; INSTALLED `Installed — tap to delete`; ERROR `Download failed: %s — tap to retry`
- toast when picking Kitten without the model: `Kitten voices need the model download first — using Android voices until then`
- licence line under the model preference: `Powered by Stellon Labs. Model licence: Stellon Labs Community License.`

- [ ] **Step 1:** Implement; `./gradlew :app:compileDebugJavaWithJavac` passes.
- [ ] **Step 2 (phone):** install; Settings shows the Kitten option on the SM-F971B; Character Settings lists Kitten voices and previews one; selecting Kitten with no model shows the toast. (On an emulator / unsupported device the option is absent.)
- [ ] **Step 3:** Commit (stage only).

---

### Task 8: Keep the phone awake until queued scene audio finishes

**Files:**
- Modify: `data/repository/SceneAudioOrchestrator.java` (idle callbacks)
- Modify: `viewmodels/ProcessTextFileViewModel.java` (end-of-extraction path `:446-462`)
- Modify: `services/ProcessingService.java` (`WAKELOCK_TIMEOUT_MS = 12 h`; `updateIntent` text variant "Generating audio — scene %d of %d" optional)
- Test: `app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/IdleNotifierTest.java`
- Create: `data/repository/IdleNotifier.java`
- Modify: `docs/architecture/concurrency-and-async.md`, `data/CLAUDE.md`

**Interfaces:**
- Produces: `final class IdleNotifier { void jobStarted(); void jobFinished(); void runWhenIdle(Runnable r); }` — `runWhenIdle` runs `r` immediately (caller thread) if no jobs are running, else once when the count returns to 0; callbacks run once and are cleared. Orchestrator calls `jobStarted()` where a scene id enters `pending` and `jobFinished()` where it leaves; exposes `public void runWhenIdle(Runnable r)`.
- At end of extraction: if auto-generate audio is ON, `SceneAudioOrchestrator.getInstance(app).runWhenIdle(this::stopProcessingService)` instead of stopping immediately (error/stop paths keep stopping immediately).

- [ ] **Step 1: Failing tests:** `runsImmediatelyWhenIdle`, `runsOnceWhenLastJobFinishes` (start 2, register, finish 1 → not run, finish 2 → run exactly once), `laterJobsDoNotRerunCallback`.
- [ ] **Step 2:** Run → FAIL.
- [ ] **Step 3:** Implement `IdleNotifier` (synchronized), wire orchestrator + view model + service cap.
- [ ] **Step 4:** Unit suite passes.
- [ ] **Step 5:** Commit (stage only).

---

### Task 9: End-to-end on-device verification + deferred items

**Files:**
- Modify: `future-edits.md` (entries: GPU offload via upstream `ternary-q4_0` export + OpenCL/Vulkan; re-voicing already-baked books with Kitten; non-English Kitten voices; deterministic decoder noise)
- Modify: `docs/research/2026-10-29-on-device-tts-models.md` (§ implementation status: Kitten integrated, ONNX decoder, NEON results)

- [ ] **Step 1 (phone, user checkpoint — decoder choice):** side-load the model folder to `files/kitten_models/kitten-tts-2/` (gguf, config, `voices/` split on the PC with the same `KittenVoiceSplitter` logic, fp32 `decoder.onnx`), select Kitten, generate one dialogue-heavy scene; swap in the int8 `decoder.onnx` and force-regenerate that scene. The user listens and picks one. Set `KittenModelRepository.DECODER_BYTES`/`DECODER_SHA256` to the chosen file's size and SHA-256 (current exports: fp32 313 147 936 B `d6853ea1…`, int8 177 192 741 B `17422939…` — recompute if re-exported); `DECODER_URL` stays empty until the user hosts it.
- [ ] **Step 1b (phone, overnight path):** with the chosen decoder in place, enable auto-generate, import a short English EPUB/TXT with dialogue (~3 scenes), lock the screen.
- [ ] **Step 2:** Expected: analysis finishes, the notification stays until the last scene page is baked, then disappears; the player plays the pages; logcat `KittenTts` shows tagged inputs (e.g. `[sad] … <sigh> …`) for dialogue and plain narration.
- [ ] **Step 3:** Switch the engine to Supertonic and OpenAI on the same book (force-regenerate one scene each): Supertonic speaks no tags; OpenAI request `instructions` contain the cue sentences (log the request body in debug).
- [ ] **Step 4:** Full `./gradlew :app:testDebugUnitTest` and `:app:assembleRelease` (report the pre-existing lint error if still present).
- [ ] **Step 5:** Commit (stage only) the docs.
