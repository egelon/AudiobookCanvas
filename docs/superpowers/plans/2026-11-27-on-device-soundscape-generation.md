# On-device Soundscape Generation Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Let a user choose on-device generation (Stable Audio 3 small-sfx) instead of the pre-made audio
packs. Each scene job then generates the scene's missing beds and one-shots once per book, before
voices, and bakes them under the narration as today.

**Architecture:**
- **Engine module.** The spike's LiteRT engine moves into a release library module `:soundgen`, which
  `:app` and `:sa3spike` both use.
- **Generation repository.** `SoundGenRepository` (one engine thread, load/unload on demand, behind a
  process-wide `BigModelGate`) generates cues into per-project `GENERATED` `ambienceAsset` rows.
- **Scene job.** `SceneAudioOrchestrator` gains a generation step and resolves each scene's layers for
  the active sound source through a shared selection core in `SoundscapeSelector`. The render, bake and
  one-shot scheduling are unchanged.

**Tech Stack:** Java 11, Android (minSdk 29), LiteRT `com.google.ai.edge.litert:litert:2.4.1` (CPU /
XNNPACK), Room, JUnit 4 + Robolectric 4.11.1.

**Spec:** `docs/superpowers/specs/2026-11-27-on-device-soundscape-generation-design.md` (approved). Read
it first: this plan argues from it.

## Global Constraints

**Build, models and files**
- Build: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew …` from the repo root (Git Bash).
- On-device adb commands are prefixed `MSYS_NO_PATHCONV=1`, with adb at
  `/f/Programs/Android_SDK/platform-tools/adb.exe`.
- The LiteRT dependency must be ≥ 2.2.0, and is pinned to `2.4.1`.
- Model files are pinned to HF `stabilityai/stable-audio-3-optimized` commit
  `30cb2644da54bfa63275d1bc7f1fa67fc718680f`. URL:
  `https://huggingface.co/stabilityai/stable-audio-3-optimized/resolve/30cb2644da54bfa63275d1bc7f1fa67fc718680f/tflite/<path>`.

  | file | bytes | sha256 |
  |---|---|---|
  | `t5gemma/encoder_fp16.tflite` | 563818608 | `8530d0b3e6b9b9dcf1239145c2a853fb749708eaddbb472ff8f0802b50059372` |
  | `sa3-sm-sfx/dit_w8a8.tflite` | 539350360 | `d3f99409f446eff9a625768ba2ee09a2347ea90c4897c1662fbcd8837fae3045` |
  | `same-s/dec_w8a8.tflite` | 94092016 | `2fc31cdc42a54342233fb8c6da636565b1191d97002665e21812e981490434a6` |
  | `tokenizer.model` (GitHub `Stability-AI/stable-audio-3` @ `06e64184c8a07214453aae489d6d7cb464a8eca1`, `optimized/tflite/models/tokenizer.model`) | 4241003 | `61a7b147390c64585d6c3543dd6fc636906c9af3865a5548f27f31aee1d4c8e2` |

- Model files and `*.xnnwc` caches are never committed. Book text never enters git.

**Device and memory**
- Device gate = Kitten's criteria: arm64-v8a, `asimddp` + `i8mm`, total RAM ≥ 7.5 GB (8 GB phones are in
  scope).
- Generation never runs while the on-device analysis model or Kitten is loaded (`BigModelGate`).
  Generation waits for the analysis model, and releases an idle Kitten.

**Generation parameters**
- 8 steps, 4 threads, cfg 1.
- Bed 38.6 s (DiT rung 416), one-shot 4.45 s (rung 48), 44.1 kHz stereo 16-bit WAV.
- Loudness targets, measured from the bundled packs:
  - beds: −21 dBFS RMS;
  - one-shots: −13 dBFS active-RMS (frames ≥ 10 % of max), peak ceiling −1 dBFS.
- Intensity tiers: low 1–3, mid 4–6, high 7–10. Cue intensity and prominence are on a 1–10 scale.
- Dedup key: `(project, role, semantic_key, tier, GENERATOR_ID)`. Genre and distance are not in the key.

**Storage**
- Generated files go in `filesDir/ambience_gen/<projectId>/`.
- Generated rows carry `source = "GENERATED"` and `license = "SA3-Generated"`.
- No DB schema change and no migration.

**Behaviour**
- Pack mode is the default (`sound_source = packs`). Pack-mode layers must be identical to before,
  apart from the cue-scale fix.
- Genre settled = `lastProcessedChunkIndex >= 2` or extraction finished.
- Source switches never invalidate baked pages. There is no cancel path for scene jobs.

## Review Focus

1. **A cue key with no phrase in the prompt table** (all 150 `SemanticVocabulary` keys must have one) →
   the job must not crash. Pinned in Task 5: every vocabulary key maps to a non-empty phrase.
2. **A generated file deleted under a still-existing row** (user cleared storage, partial delete) →
   regenerate, never render a missing file silently forever. Pinned in Task 9: a row whose file is
   missing counts as not generated.
3. **The model is deleted, or the device turns unsupported, while generation mode is still stored** →
   the job falls back to packs, and Settings resets an unsupported device to `packs`. Pinned in Tasks 7
   and 10.
4. **Two scene jobs needing the same new cue at once** → generated once, not twice (one engine thread
   plus a re-check after acquiring it). Pinned in Task 9.
5. **Malformed or empty `sound_cues_json`, or every cue outside the vocabulary** → no generation, no
   layers, and the page still bakes. Pinned in Task 10.

---

### Task 1: `:soundgen` release module (engine + tokenizer), spike switched to it

**Files:**
- Create the module:
  - `soundgen/build.gradle`
  - `soundgen/README.md` (contract, modelled on `kittentts/README.md`)
  - `soundgen/src/main/AndroidManifest.xml`
- Move into it from `sa3spike/src/main/java/com/nimbusbg/sa3spike/` (package `com.nimbusbg.soundgen`):
  - `soundgen/src/main/java/com/nimbusbg/soundgen/GemmaTokenizer.java`
  - `soundgen/src/main/java/com/nimbusbg/soundgen/Sa3Engine.java`
- Move the test and its vectors:
  - `soundgen/src/test/java/com/nimbusbg/soundgen/GemmaTokenizerTest.java`
  - `soundgen/src/test/resources/tokenizer_vectors.tsv`
- Create `soundgen/src/test/java/com/nimbusbg/soundgen/Sa3MathTest.java`.
- Modify:
  - `settings.gradle` (include `:soundgen`)
  - `sa3spike/build.gradle` (`implementation project(':soundgen')`, drop its own LiteRT line)
  - `sa3spike/src/main/java/com/nimbusbg/sa3spike/MainActivity.java` (use the module's engine)
  - `sa3spike/README.md` (point at the module)
  - root `CLAUDE.md` Child DOX Index (add `soundgen/README.md`)

**Interfaces:**
- Produces (package `com.nimbusbg.soundgen`, all public):
  - `final class Sa3Engine implements AutoCloseable`
    - `Sa3Engine(File modelDir, int threads, Log log)`, where `interface Log { void line(String s); }`
    - `static final String[] FILES = {"tokenizer.model","t5gemma/encoder_fp16.tflite","sa3-sm-sfx/dit_w8a8.tflite","same-s/dec_w8a8.tflite"}`
    - `static final class Request { final String prompt; final float seconds; final long seed; Request(String, float, long) }`
    - `interface Progress { void onStage(Stage stage, int requestIndex, int requestCount, int step, int steps); }`
      with `enum Stage { TEXT, DIFFUSION, DECODE }`
    - `List<float[][]> generateBatch(List<Request> requests, int steps, Progress progress) throws Exception`
      returns, per request, `[2][round(seconds·44100)]` floats.
      **Stage-major:** open T5 → encode all → close; open DiT → sample all (rung per request) → close;
      open decoder → decode all → close.
    - `void parity(int threads) throws Exception` (unchanged lines, for the spike)
    - `static int latents(float seconds)`, `static int ditRung(int L)`, `static float[] schedule(int steps)`
    - `static final class Noise { Noise(long seed); float[] gauss(int n); }`
    - `static void writeWav(File f, float[][] audio, int frames) throws IOException`
    - `close()` is a no-op guard; nothing heavy stays resident.
  - `GemmaTokenizer(File modelFile)`, `int[] encode(String text)` (unchanged)

- [ ] **Step 1: Create the module.**
  - Copy `sa3spike/build.gradle`'s android block as a `com.android.library` with namespace
    `com.nimbusbg.soundgen`, abiFilters `arm64-v8a`, and `api 'com.google.ai.edge.litert:litert:2.4.1'`.
  - Move the two classes and the tokenizer test plus its vectors there. Make the engine and its nested
    types public.
- [ ] **Step 2: Write `Sa3MathTest`.**
  - `schedule(8)`: length 9, `[0]==1f`, `[8]==0f`, strictly decreasing.
  - `latents(17.8f)==192` and `ditRung(192)==192`; `latents(38.6f)==416`; `latents(4.45f)==48`.
  - `ditRung(1293)` throws `IllegalArgumentException`.
  - `new Noise(42).gauss(8)[0]` is within 1e-6 of `0.414720f`, and `[2]` within 1e-6 of `1.729593f`.
    These are the PC reference values in `sa3spike/pc_reference` parity output.
- [ ] **Step 3:** Run `./gradlew :soundgen:testDebugUnitTest` (with `SA3_TOKENIZER=<path>` for the
  tokenizer test). Expected: FAIL to compile until `generateBatch`/public API exist, then PASS.
- [ ] **Step 4: Refactor `generate` into `generateBatch`.**
  - Stage-major, as above. The DiT inner class binds buffers per rung signature.
  - Keep the per-request noise order identical to today: x0, then the step noise. A one-request batch
    must reproduce the spike's single-clip output bit-for-bit.
  - Remove the spike's file-writing from the engine; the spike's activity writes WAVs via `writeWav`.
- [ ] **Step 5: Verify on the phone.**
  - Install the spike: `./gradlew :sa3spike:installDebug`.
  - Run PARITY: `adb shell am start -n com.nimbusbg.sa3spike/.MainActivity --es mode parity`.
  - Pull the dumps, then run
    `python -I sa3spike/pc_reference/parity_cos.py <models> sa3spike/pc_reference <dumps>`.
  - Expected: phone-vs-PC-fp32 cos ≥ 0.99 for the DiT and the decoder (spike levels 0.992 / 0.990).
  - Also generate 17.8 s, seed 42, "Heavy rain on a tin roof, distant thunder": rms within 2 % of
    0.0427.
- [ ] **Step 6: Commit.**
  `git commit -m "refactor(soundgen): move SA3 engine into release module, stage-major batch API"`

### Task 2: Wire `:soundgen` into `:app` and prove the natives coexist

**Files:**
- Modify `app/build.gradle`:
  - `implementation project(':soundgen')`;
  - a `packaging { jniLibs { useLegacyPackaging false } }` block, only if the build needs it.
- Create `app/src/androidTest/java/com/nimbusbg/audiobookcanvas/SoundGenCoexistenceTest.java`.

**Interfaces:**
- Consumes `Sa3Engine` from Task 1.

- [ ] **Step 1: Write `SoundGenCoexistenceTest`** (instrumented; skipped via `assumeTrue` unless the
  four model files exist under `getExternalFilesDir("sound_models")/sa3-sm-sfx-v1/`):
  - load sherpa-onnx's natives (construct nothing heavy, just `System.loadLibrary` as the app does);
  - then, if `KittenSupport.isDeviceSupported`, load `libkittenjni`;
  - then `generateBatch` one 4.45 s request;
  - assert the result is non-NaN and non-silent (rms > 1e-4).
- [ ] **Step 2: Run it.** Push the models first:
  `adb push <models>/... /sdcard/Android/data/com.nimbusbg.audiobookcanvas/files/sound_models/sa3-sm-sfx-v1/`.
  Then run
  `./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.nimbusbg.audiobookcanvas.SoundGenCoexistenceTest`.
  Expected: PASS, and no `UnsatisfiedLinkError` or duplicate-`.so` merge error.
- [ ] **Step 3: Check the release build and APK size.** Run `./gradlew :app:assembleRelease`.
  Expected: it builds. Note the APK size delta in the commit message.
- [ ] **Step 4: Commit.**
  `git commit -m "build: add :soundgen to the app; LiteRT coexists with sherpa-onnx and kitten natives"`

### Task 3: Cue-scale fix (1–10) in `SoundscapeSelector`, both modes

**Files:**
- Modify `app/src/main/java/com/nimbusbg/audiobookcanvas/data/analysis/SoundscapeSelector.java`:
  - `oneshotVolume`
  - `oneshotFrequencyFor`
  - `nearestIntensityVariant` call sites
  - the class/`SoundCue` javadoc
- Modify `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/GptApiRepository.java:355`:
  prompt text says "an 'intensity' (1-10), a 'prominence' (1-10)".
- Test (update the existing expectations that assumed 0–100 / 1–4):
  - `app/src/test/java/com/nimbusbg/audiobookcanvas/data/analysis/ResolveLayersTest.java`
  - `app/src/test/java/com/nimbusbg/audiobookcanvas/data/analysis/SoundscapeSelectorTest.java`

**Interfaces:**
- Produces, in `SoundscapeSelector`:
  - `static int packIntensityLevel(int cueIntensity)`: 1–2→1, 3–5→2, 6–8→3, 9–10→4; clamps out of
    range.
  - `static int oneshotVolume(int prominence)` = `clampVolume(round(ONESHOT_VOLUME · clamp(prominence,0,10) / 10.0))`.
  - `oneshotFrequencyFor(int cueIntensity)` uses `packIntensityLevel`.

- [ ] **Step 1: Failing tests** in `SoundscapeSelectorTest`:
  - `prominenceFiveOneshotIsAudible`: `assertEquals(13, oneshotVolume(5))`.
  - `prominenceTenOneshotIsFullOneshotVolume`: `assertEquals(25, oneshotVolume(10))`.
  - `prominenceOneOneshotNotDropped`: `assertEquals(3, oneshotVolume(1))`.
  - `packIntensityLevelMap`: inputs 1,2,3,5,6,8,9,10,0,11 map to 1,1,2,2,3,3,4,4,1,4.
  - `defaultFrequencyUsesPackLevel`: `assertEquals(8, oneshotFrequencyFor(10))`.
- [ ] **Step 2:** Run `./gradlew :app:testDebugUnitTest --tests '*SoundscapeSelectorTest'`. Expected: FAIL.
- [ ] **Step 3: Implement the maps.**
  - `resolveOne` passes `packIntensityLevel(cue.intensity)` to `nearestIntensityVariant`.
  - Bed volumes are unchanged; they are relative prominence shares.
  - Update the `GptApiRepository` prompt sentence.
- [ ] **Step 4:** Run `./gradlew :app:testDebugUnitTest --tests '*Soundscape*' --tests '*ResolveLayers*'`.
  Expected: PASS. Fix only the expectations that encoded the old scale, and say which in the commit.
- [ ] **Step 5: Commit.** `git commit -m "fix(soundscape): treat cue intensity/prominence as 1-10 (one-shots were near-silent)"`

### Task 4: Shared selection core with pluggable asset lookup

**Files:**
- Modify `app/src/main/java/com/nimbusbg/audiobookcanvas/data/analysis/SoundscapeSelector.java`.
- Test: `app/src/test/java/com/nimbusbg/audiobookcanvas/data/analysis/ResolveLayersTest.java` (add
  cases).

**Interfaces:**
- Produces, in `SoundscapeSelector`:
  - `public interface AssetLookup { @Nullable AmbienceAsset find(SoundCue cue, String category, Set<String> unownedOut); }`
  - `public static ResolveResult resolveLayers(List<SoundCue> cues, AssetLookup lookup)`. This holds
    the vocabulary/role filter, the caps, the bed budget, the one-shot volume and the frequency.
  - `public static AssetLookup packLookup(String genre, List<AmbienceAsset> ownedCatalog)`, which wraps
    today's `resolveOne`.
  - The existing `resolveLayers(cues, genre, ownedCatalog)` delegates to
    `resolveLayers(cues, packLookup(genre, ownedCatalog))`.
  - `public static final String CATEGORY_BED = "BED", CATEGORY_ONESHOT = "ONESHOT"` (make public if
    not already).

- [ ] **Step 1: Failing test** `lookupDrivenResolveMatchesPackResolve`: for an existing multi-cue
  fixture in `ResolveLayersTest`, the `resolveLayers(cues, packLookup(g, cat))` layers equal
  `resolveLayers(cues, g, cat)` element-wise (asset id, role, volume, frequency).
- [ ] **Step 2: Failing test** `lookupReturningNullDropsCueOnly`: a lookup that returns null for
  `wind` and an asset for `desert` yields exactly one bed layer.
- [ ] **Step 3:** Run `./gradlew :app:testDebugUnitTest --tests '*ResolveLayersTest'`. Expected: FAIL.
- [ ] **Step 4: Extract the core.** Pure refactor plus the interface; no behaviour change for packs.
- [ ] **Step 5:** Run `./gradlew :app:testDebugUnitTest`. Expected: PASS (the whole suite, since pack
  behaviour must be unchanged).
- [ ] **Step 6: Commit.** `git commit -m "refactor(soundscape): selection core with pluggable asset lookup"`

### Task 5: Pure generation helpers — keys, prompts, post-processing

**Files:**
- Create in `app/src/main/java/com/nimbusbg/audiobookcanvas/data/analysis/`:
  - `SoundGenKeys.java`
  - `SoundGenPrompts.java`
  - `SoundGenAudio.java`
- Test in `app/src/test/java/com/nimbusbg/audiobookcanvas/data/analysis/`:
  - `SoundGenKeysTest.java`
  - `SoundGenPromptsTest.java`
  - `SoundGenAudioTest.java`

**Interfaces:**
- `final class SoundGenKeys`
  - `static final String GENERATOR_ID = "sa3-sm-sfx-w8a8@30cb264/steps8/p1"`. `p1` is the prompt
    template version; bump it when the table changes.
  - `static int tier(int cueIntensity)` → 1 for 1–3, 2 for 4–6, 3 for 7–10 (clamped).
  - `static String effectKey(String role, String semanticKey, int tier)` →
    `"gen:" + role + ":" + semanticKey + ":" + tier`. This is stored in `AmbienceAsset.effect_key`.
  - `static String provenance(String genre)` → `GENERATOR_ID + "|genre=" + (genre == null ? "" : genre)`.
  - `static boolean isCurrent(AmbienceAsset a)` → `a.getProvenance()` starts with `GENERATOR_ID + "|"`.
  - `static long seed(int projectId, String effectKey)` → a stable 63-bit hash (e.g. FNV-1a 64 of
    `projectId + "|" + effectKey`, masked `& Long.MAX_VALUE`).
- `final class SoundGenPrompts`
  - `static String phrase(String semanticKey)`: the per-key English phrase table covering every
    `SemanticVocabulary` key. Mood keys map to "ambient drone/texture" phrasing, never "music".
  - `static String build(String role, String semanticKey, int tier, @Nullable String genre)`.
    - Bed: `"<soft|moderate|intense> <phrase>, continuous ambience, no music, no voices" + (genre != null ? ", " + genre : "")`.
    - One-shot: `"single short <soft|moderate|loud> <phrase> sound effect, isolated" + genre suffix`.
- `final class SoundGenAudio` (pure float math, stereo `[2][n]` at 44.1 kHz)
  - `static float[][] makeLoop(float[][] clip, int crossfadeFrames)`: returns length
    `n - crossfadeFrames`. Its head is the equal-power crossfade of the clip's tail into its head, so
    sample `out[len-1]` → `out[0]` is continuous.
  - `static float[][] trimTrailingSilence(float[][] clip, float thresholdDb, int fadeOutFrames)`.
  - `static float[][] normalizeRms(float[][] clip, float targetDbfs, float peakCeilingDbfs)`: whole-clip
    RMS, used for beds.
  - `static float[][] normalizeActiveRms(float[][] clip, float targetDbfs, float peakCeilingDbfs, int frameSize)`:
    RMS over frames ≥ 10 % of the max frame, used for one-shots.
  - Constants: `BED_TARGET_DBFS = -21f`, `ONESHOT_TARGET_DBFS = -13f`, `PEAK_CEILING_DBFS = -1f`,
    `LOOP_CROSSFADE_FRAMES = 88200` (2 s), `ONESHOT_FADE_FRAMES = 2205` (50 ms),
    `SILENCE_DB = -50f`.

- [ ] **Step 1: Failing tests.**
  - **`SoundGenKeysTest`:**
    - `tier(1)==1`, `tier(3)==1`, `tier(4)==2`, `tier(6)==2`, `tier(7)==3`, `tier(10)==3`,
      `tier(0)==1`, `tier(42)==3`;
    - `effectKey("bed","desert",3).equals("gen:bed:desert:3")`;
    - `seed` is equal for equal inputs, differs across projects, and is non-negative;
    - `isCurrent` is false for a provenance starting with another generator id.
  - **`SoundGenPromptsTest`:**
    - `everyVocabularyKeyHasAPhrase`: loop over `SemanticVocabulary`'s key set; each `phrase(k)` is
      non-blank.
    - `bedPromptShape`: `build("bed","desert",3,"science fiction")` starts with `"intense "`, contains
      `"no music"`, ends with `", science fiction"`.
    - `nullGenreOmitsSuffix`.
    - `moodKeysNeverSayMusicWithoutNo`: for `dread`/`tension`/`wonder`, the phrase does not contain
      `"music"`.
  - **`SoundGenAudioTest`:**
    - `loopSeamIsContinuous`: for a 10 s noise clip with a −6 dB level step halfway, after
      `makeLoop(…, 88200)` the RMS of the last 100 ms vs the first 100 ms differs by < 1.5 dB.
    - `normalizeRmsHitsTarget`: within 0.2 dB of −21 dBFS.
    - `peakCeilingRespected`: max |x| ≤ 10^(−1/20) + 1e-6.
    - `trimRemovesTrailingSilence`: a 1 s tone followed by 3 s of zeros gives length ≈ 1 s + fade
      (± one frame block).
    - `silentClipStaysSilent`: normalizing all-zeros returns zeros and doesn't blow up (no NaN).
- [ ] **Step 2:** Run `./gradlew :app:testDebugUnitTest --tests '*SoundGen*'`. Expected: FAIL.
- [ ] **Step 3: Implement the three classes.** Equal-power crossfade:
  `out[i] = head[i]·sin(π/2·i/X) + tail[i]·cos(π/2·i/X)` for `i < X`, where
  `tail = clip[n−X+i]`, then `clip[X .. n−X)` follows.
- [ ] **Step 4:** Run the same command. Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "feat(soundgen): pure keys, prompt table and loop/loudness post-processing"`

### Task 6: Model download repository and device gate

**Files:**
- Create `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/SoundGenModelRepository.java`
  (mirror `KittenModelRepository`'s structure and states).
- Create `app/src/main/java/com/nimbusbg/audiobookcanvas/util/SoundGenSupport.java`.
- Create `app/src/main/assets/soundgen/NOTICE.txt` (Stability AI Community License + Gemma Terms
  notice and links).
- Test:
  - `app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/SoundGenModelRepositoryTest.java`
  - `app/src/test/java/com/nimbusbg/audiobookcanvas/util/SoundGenSupportTest.java`

**Interfaces:**
- `public class SoundGenModelRepository`
  - `MODEL_DIR_NAME = "sa3-sm-sfx-v1"`.
  - `FILES` = the four pinned entries from Global Constraints: relative path, URL, bytes and sha256.
  - `REQUIRED_FREE_BYTES = 3_000L * 1024 * 1024` (models plus the XNNPACK caches).
  - `enum Status { MISSING, DOWNLOADING, PAUSED, INSTALLING, INSTALLED, ERROR }` and
    `static final class State { Status status; int percent; String detail; }`.
  - Methods: `SoundGenModelRepository(Context)`, `LiveData<State> getState()`, `File getModelDir()`,
    `boolean isInstalled()`, `void download()`, `void delete()`.
    - `getModelDir()` returns `filesDir/sound_models/sa3-sm-sfx-v1`, or the dev side-load
      `getExternalFilesDir("sound_models")/sa3-sm-sfx-v1` when complete there.
    - `delete()` first calls `SoundGenRepository.unloadBlocking()` (Task 9), then removes the files
      and `*.xnnwc`.
  - Uses `ResumableDownload.fetch`, `verifySha256` and `newClient`, with process-wide static state
    exactly like Kitten.
- `public final class SoundGenSupport`
  - `static boolean isDeviceSupported(Context)`: delegates to `KittenSupport.isDeviceSupported`, with
    the same criteria.
  - `static boolean isSupported(String[] abis, String cpuinfoFeatures, long totalMemBytes)`: pure and
    tested.

- [ ] **Step 1: Failing tests.**
  - **`SoundGenModelRepositoryTest` (JVM):**
    - `filesPinned`: 4 entries; every URL contains `30cb2644da54bfa63275d1bc7f1fa67fc718680f` or
      `06e64184c8a07214453aae489d6d7cb464a8eca1`; every sha256 is 64 hex chars; every byte count
      matches the table.
    - `totalBytesSum`: the sum of `FILES` bytes is `1_201_501_987L`.
  - **`SoundGenSupportTest`:**
    - `isSupported({"arm64-v8a"}, "fp asimd asimddp i8mm", 8_000_000_000L)` is true;
    - missing `i8mm` gives false;
    - 7_000_000_000L gives false;
    - `{"x86_64"}` gives false.
- [ ] **Step 2:** Run `./gradlew :app:testDebugUnitTest --tests '*SoundGen*'`. Expected: FAIL.
- [ ] **Step 3: Implement both.** Copy Kitten's download/verify/install flow.
- [ ] **Step 4:** Run the same command. Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "feat(soundgen): pinned model download repository and device gate"`

### Task 7: Sound-source preference and Settings UI

**Files:**
- Modify `app/src/main/java/com/nimbusbg/audiobookcanvas/util/SoundscapePreferences.java`.
- Modify `app/src/main/res/xml/root_preferences.xml`, in the Soundscape category after
  `soundscape_enabled`.
- Modify `app/src/main/res/values/strings.xml` and `app/src/main/res/values/arrays.xml` (or wherever
  `voice_engine_entries` lives).
- Modify `app/src/main/java/com/nimbusbg/audiobookcanvas/views/SettingsFragment.java`: a new
  `setUpSoundSource()`, mirroring `setUpKitten`.
- Modify `app/src/main/java/com/nimbusbg/audiobookcanvas/viewmodels/SettingsViewModel.java`
  (pass-throughs).
- Test: `app/src/test/java/com/nimbusbg/audiobookcanvas/util/SoundscapePreferencesTest.java` (extend).

**Interfaces:**
- `SoundscapePreferences`:
  - `KEY_SOUND_SOURCE = "sound_source"`, `SOURCE_PACKS = "packs"`, `SOURCE_GENERATE = "generate"`,
    `DEFAULT_SOUND_SOURCE = SOURCE_PACKS`;
  - `static boolean prefersGeneration(Context)`.
- XML:
  - ListPreference `sound_source`, entries "Pre-made audio packs" / "On-device generation",
    `app:dependency="soundscape_enabled"`;
  - non-persistent rows `soundgen_model` (title "Sound generation model") and `soundgen_licence`.
- `SettingsViewModel`: `LiveData<SoundGenModelRepository.State> getSoundGenModelState()`,
  `downloadSoundGenModel()`, `deleteSoundGenModel()`, `boolean isSoundGenSupported()`.

- [ ] **Step 1: Failing tests** in `SoundscapePreferencesTest` (Robolectric):
  - the default is packs (`prefersGeneration` false);
  - after `putString("sound_source","generate")`, `prefersGeneration` is true;
  - an unknown stored value is treated as packs.
- [ ] **Step 2:** Run `./gradlew :app:testDebugUnitTest --tests '*SoundscapePreferencesTest'`.
  Expected: FAIL.
- [ ] **Step 3: Implement the preference, XML and strings, plus `setUpSoundSource()`.**
  - On an unsupported device, remove the `generate` entry, reset a stored `generate` to `packs`, and
    hide both model rows.
  - The model row's summary and click dialog follow the Kitten switch on `Status`.
  - Choosing `generate` without an installed model toasts "Pre-made packs will be used until the sound
    model is downloaded".
  - The licence row opens `assets/soundgen/NOTICE.txt` the way `kitten_licence` does.
- [ ] **Step 4:** Run the same command, then `./gradlew :app:compileDebugJavaWithJavac`. Expected: PASS.
- [ ] **Step 5: Verify manually on the phone.** The Settings entry appears on the Fold. Download
  progress, pause/resume and delete all work. The rows are hidden when `isSoundGenSupported` is forced
  false (temporary debug check, reverted).
- [ ] **Step 6: Commit.** `git commit -m "feat(settings): sound source choice + on-device sound model download"`

### Task 8: `BigModelGate` and hooks in the analysis-model and Kitten loads

**Files:**
- Create `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/BigModelGate.java`.
- Modify `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/CloudLlmRepository.java`
  (`clientFor`, around the `LocalLlm.Factory` load at :88/:109).
- Modify `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/KittenTtsRepository.java`:
  - around `KittenEngine.load` at :251;
  - add `static boolean isEngineLoaded()`;
  - add `static void releaseEngineBlocking()`, which posts `releaseEngine` and waits on a latch, ≤ 30 s.
- Test: `app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/BigModelGateTest.java`.

**Interfaces:**
- `public final class BigModelGate` (static, one monitor)
  - `interface Probe { boolean analysisModelLoaded(); boolean kittenLoaded(); void releaseKittenBlocking(); }`
  - `interface WaitListener { void onWaiting(WaitReason reason); }` with
    `enum WaitReason { ANALYSIS_MODEL, OTHER_MODEL_LOADING }`
  - `static void acquireGenerator(Probe probe, WaitListener listener) throws InterruptedException`
    1. Wait (with `listener.onWaiting`, re-checking every 2 s) while `probe.analysisModelLoaded()` or
       another model is mid-load.
    2. Then mark the generator active.
    3. Then, if `probe.kittenLoaded()`, call `probe.releaseKittenBlocking()`.
  - `static void releaseGenerator()`: clears the active flag and `notifyAll`.
  - `static void beforeOtherModelLoad() throws InterruptedException`: waits while the generator is
    active, then counts a load in progress.
  - `static void afterOtherModelLoad()`: decrements and `notifyAll`. Always call it in `finally`.
  - `static Probe defaultProbe()`, wired to `LocalLlm.get().isLoaded()` (null-safe),
    `KittenTtsRepository.isEngineLoaded()` and `KittenTtsRepository.releaseEngineBlocking()`.
  - `static boolean isGeneratorActive()`, for UI.

- [ ] **Step 1: Failing tests** (JVM, threads and latches, fake `Probe`; each test ≤ 5 s):
  - `waitsWhileAnalysisModelLoaded`: the probe says loaded → the acquire thread is still blocked after
    300 ms; flip it to false → acquired within the re-check interval. Tests call the package-private
    `BigModelGate.setRecheckMillisForTest(50)` (production default 2000). `onWaiting(ANALYSIS_MODEL)` fired at least once.
  - `releasesIdleKittenOnAcquire`: `kittenLoaded` is true → `releaseKittenBlocking` is called exactly
    once, and the generator is active afterwards.
  - `otherLoadWaitsForGenerator`: the generator is active → `beforeOtherModelLoad` blocks;
    `releaseGenerator` → it returns.
  - `generatorWaitsForInFlightOtherLoad`: `beforeOtherModelLoad` was entered but
    `afterOtherModelLoad` not yet → acquire blocks until `afterOtherModelLoad`.
  - `afterOtherModelLoadBalancesOnException`: an imbalance never goes negative.
- [ ] **Step 2:** Run `./gradlew :app:testDebugUnitTest --tests '*BigModelGateTest'`. Expected: FAIL.
- [ ] **Step 3: Implement the gate.**
  - Wrap the analysis-model load in `CloudLlmRepository.clientFor` with
    `beforeOtherModelLoad()/afterOtherModelLoad()` (only on the actual load path, not when already
    loaded). Do the same for `KittenEngine.load`.
  - Add the two Kitten statics.
- [ ] **Step 4:** Run `./gradlew :app:testDebugUnitTest`. Expected: PASS, with no regressions in
  `KittenTtsRepositoryTest` or `CloudCompletionAdapterTest`.
- [ ] **Step 5: Commit.** `git commit -m "feat: BigModelGate - sound generation never co-resident with analysis model or Kitten"`

### Task 9: `SoundGenRepository` — generate missing cues into GENERATED assets

**Files:**
- Create in `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/`:
  - `SoundGenRepository.java`
  - `SoundGenActivity.java` (process-wide status LiveData for the card and the notification)
- Modify `app/src/main/java/com/nimbusbg/audiobookcanvas/data/local/dao/AmbienceAssetDao.java`: add
  `@Query("DELETE FROM ambienceAsset WHERE id = :id") void deleteById(int id)` if absent.
- Modify `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/AudiobookRepository.java:164-185`:
  project delete also removes `filesDir/ambience_gen/<id>/`.
- Test: `app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/SoundGenRepositoryTest.java`
  (Robolectric + in-memory Room, fake engine).

**Interfaces:**
- `public final class SoundGenRepository`
  - `interface ClipEngine { List<float[][]> generate(List<Sa3Engine.Request> reqs, Sa3Engine.Progress p) throws Exception; }`.
    The production implementation wraps `new Sa3Engine(modelDir, 4, log).generateBatch(reqs, 8, p)`.
  - `static final class Want { final String role; final String semanticKey; final int tier; }` with
    `equals`/`hashCode`.
  - `static final class Outcome { final Map<Want, AmbienceAsset> assets; final int generated; final int reused; final int failed; }`
  - `interface Listener { void onWaiting(BigModelGate.WaitReason r); void onCue(int done, int total, Want current, Sa3Engine.Stage stage, int step, int steps); }`
  - `SoundGenRepository(Context ctx, AudiobookProjectDatabase db, ClipEngine engine, BigModelGate.Probe probe)`
    and `static SoundGenRepository get(Context)` (the production singleton).
  - `Outcome ensureGeneratedSync(int projectId, Collection<Want> wants, @Nullable String genre, Listener l) throws InterruptedException`
    - **Thread:** runs its body on the repository's ONE static single-thread executor and blocks the
      caller (an orchestrator job thread) on the result.
    - **Sequence:**
      1. Read the project's GENERATED rows and drop the stale ones: `!SoundGenKeys.isCurrent`, or the
         file is missing. Delete the row and the file.
      2. The `wants` already present are `reused`.
      3. If any are missing: `BigModelGate.acquireGenerator(probe, l::onWaiting)`; re-read the rows,
         since another job may have generated meanwhile; build requests (prompt
         `SoundGenPrompts.build`, seconds 38.6 bed or 4.45 one-shot, seed `SoundGenKeys.seed`); one
         `engine.generate` call.
      4. Post-process each clip: bed `makeLoop` + `normalizeRms`; one-shot `trimTrailingSilence` +
         `normalizeActiveRms`.
      5. Write `<dir>/<effectKey>.wav.tmp` → rename to `.wav`, then insert the row.
      6. `releaseGenerator` in `finally`.
    - **Failure:** a clip that fails (exception, NaN or silent output) counts as `failed` and is
      absent from `assets`.
    - **Rows:** `project_id = projectId`, `effect_key = effectKey(...)`, `semantic_key = key`,
      `category = BED|ONESHOT`, `intensity_level = tier`, `file_path` absolute, `source = "GENERATED"`,
      `license = "SA3-Generated"`, `provenance = SoundGenKeys.provenance(genre)`,
      `bundle_id = "generated"`, valence/arousal 0.
  - `static void unloadBlocking()`: no-op today (nothing resident); it exists so model delete has one
    call site.
- `public final class SoundGenActivity`: static `LiveData<State> get()`.
  - `State` fields: `phase` (`IDLE|WAITING|LOADING|GENERATING|FAILED`), `waitReason`, `sceneId`,
    `cueLabel` (e.g. "'desert' bed (intense)"), `done`, `total`, `step`, `steps`,
    `secondsPerSound`.
  - Static post methods: `waiting(..)`, `generating(..)`, `idle()`, `failed(..)`.

- [ ] **Step 1: Failing tests** (fake `ClipEngine` returns deterministic stereo noise and counts
  calls; fake `Probe` with nothing loaded):
  - `generatesMissingOnceThenReuses`: `ensureGeneratedSync(p, {desert bed t3, footsteps oneshot t2})`
    gives `generated==2` and the files exist with a RIFF header; a second call gives `generated==0,
    reused==2` and no new engine call.
  - `rowFields`: the inserted row has `source=="GENERATED"`, `semanticKey=="desert"`,
    `category=="BED"`, `intensityLevel==3`, provenance starting with `GENERATOR_ID`.
  - `missingFileRegenerates` (Review Focus 2): delete the bed's file → the next call regenerates it.
  - `staleGeneratorIdRegenerates`: set the provenance to `"old|genre="` → the old row and file are
    deleted and the cue is regenerated.
  - `concurrentCallsGenerateOnce` (Review Focus 4): two threads asking for the same want → the engine
    is called once in total.
  - `engineFailureCountsFailedNoRow`: the engine throws → `failed==2`, no rows, no `.tmp` files left.
  - `releasesGateOnFailure`: after an engine exception, `BigModelGate.isGeneratorActive()==false`.
- [ ] **Step 2:** Run `./gradlew :app:testDebugUnitTest --tests '*SoundGenRepositoryTest'`. Expected:
  FAIL.
- [ ] **Step 3: Implement the repository and `SoundGenActivity`.** Also add the project-delete cleanup.
- [ ] **Step 4:** Run the same command. Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "feat(soundgen): SoundGenRepository generates and caches a book's cues"`

### Task 10: Orchestrator integration — source resolution, generation step, layers per mode, progress

**Files:**
- Modify `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/SceneAudioOrchestrator.java`:
  - `runSceneJob` (419-590): add the step after the page short-circuit (:466) and before
    `gcOrphanClips` (:502);
  - `renderAmbienceForScene` (1495-1595): the self-heal must not overwrite generated layers;
  - progress helpers (:326-353, :1086-1094).
- Test:
  - `app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/SceneAudioOrchestratorModeTest.java`
    (extend; pure helpers)
  - `app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/SoundSourceLayersTest.java`
    (Robolectric, in-memory Room)

**Interfaces:**
- **Pure statics on `SceneAudioOrchestrator`:**
  - `static boolean resolveUseGeneration(boolean soundscapeEnabled, boolean prefersGeneration, boolean deviceSupported, boolean modelInstalled)`.
  - `static Collection<SoundGenRepository.Want> wantsFor(List<SoundscapeSelector.SoundCue> cues)`. It
    applies the same vocabulary, role and cap filter as the core (`MAX_BEDS` / `MAX_ONESHOT_POOLS`,
    highest prominence kept; ties → earlier cue in the list, since there are no asset ids yet), so only
    cues that survive the caps are generated.
  - `static double jobProgress(Phase phase, double withinPhase)`, with
    `enum Phase { SOUNDS, VOICES, MIXING }`. Mapping: SOUNDS 0–0.2, VOICES 0.2–0.6, MIXING 0.6–1.0.
    When the scene generates nothing, use the old split: VOICES 0–0.5, MIXING 0.5–1. To allow that,
    use the overload `jobProgress(Phase, double, boolean generatedSounds)`.
- **Per-scene status:** `public static final class SceneStatus { final double fraction; final Phase phase; @Nullable final String caption; final boolean waiting; }`.
  - `LiveData<Map<Integer, SceneStatus>> getSceneStatus()` sits alongside the existing
    `getSceneProgress()`, which stays and is derived from it.
  - Captions come from string resources: `scene_caption_sounds` "Creating sounds %1$d of %2$d · %3$s",
    `scene_caption_voices` "Voices %1$d of %2$d", `scene_caption_mixing` "Mixing",
    `scene_caption_wait_analysis` "Waiting for the book analysis to finish (on-device model in use)".
- **Generation step**, when `resolveUseGeneration(...)`:
  1. Parse cues and compute `wantsFor`.
  2. Run `SoundGenRepository.get(app).ensureGeneratedSync(projectId, wants, genreLabel, listener)`.
     The listener updates `SceneStatus` and `SoundGenActivity`.
  3. Build layers with
     `SoundscapeSelector.resolveLayers(cues, lookup → outcome.assets.get(new Want(role, key, tier(cue.intensity))))`,
     seeded as `SoundscapeResolutionRepository` does: `(31*sceneId + assetId)*31 + layerIndex`.
  4. `sceneLayerDao().replaceLayersForScene(sceneId, rows)`.
- **Pack mode:** if any of the scene's layers points at a GENERATED asset, re-resolve the scene with
  `packLookup` and replace them.
- `renderAmbienceForScene`'s self-heal still triggers only on "no rows".

- [ ] **Step 1: Failing pure tests** in `SceneAudioOrchestratorModeTest`:
  - `resolveUseGeneration`: (true,true,true,true) is true; flipping any one flag makes it false
    (Review Focus 3: model deleted → false).
  - `wantsForDedupsAndTiers`: two `desert` bed cues with intensity 7 and 9 give ONE want, tier 3; an
    unknown key and role `music` are dropped; malformed or empty cues give an empty set (Review
    Focus 5).
  - `wantsForRespectsCaps`: 5 one-shot cues give 3 wants (the highest prominence).
  - `jobProgress(SOUNDS,0.5,true)==0.1`, `jobProgress(VOICES,0.0,true)==0.2`,
    `jobProgress(MIXING,1.0,true)==1.0`, `jobProgress(VOICES,0.5,false)==0.25`.
- [ ] **Step 2: Failing Robolectric test** `SoundSourceLayersTest`:
  - Seed a project, a scene with `[desert bed i7 p5, footsteps oneshot i4 p4]` and generated asset rows
    for both wants (no engine).
  - Then call the package-private `writeLayersForSource(projectId, scene, useGeneration=true, outcome)`:
    layers point at the generated asset ids, and the one-shot volume is 10 (prominence 4 under the
    Task 3 scale).
  - Calling `writeLayersForSource(..., useGeneration=false, null)` re-resolves to bundled assets.
- [ ] **Step 3:** Run
  `./gradlew :app:testDebugUnitTest --tests '*SceneAudioOrchestratorModeTest' --tests '*SoundSourceLayersTest'`.
  Expected: FAIL.
- [ ] **Step 4: Implement the statics, `SceneStatus`, `writeLayersForSource` and the generation step.**
  - Fall back to packs if `ensureGeneratedSync` throws or the engine cannot load. Log it, never abort
    the page.
  - Map the existing progress reports onto `jobProgress`.
- [ ] **Step 5:** Run `./gradlew :app:testDebugUnitTest`. Expected: PASS (the full suite).
- [ ] **Step 6: Commit.** `git commit -m "feat(audio): scene jobs generate missing sounds on-device before voices"`

### Task 11: Genre-settled deferral for automatic generation

**Files:**
- Modify `app/src/main/java/com/nimbusbg/audiobookcanvas/viewmodels/ProcessTextFileViewModel.java`:
  `autoEnqueueSceneAudio()` (:930) and its callers at :818 (per chunk) and :893 (end of extraction).
- Create `app/src/main/java/com/nimbusbg/audiobookcanvas/util/SoundGenPolicy.java`.
- Test: `app/src/test/java/com/nimbusbg/audiobookcanvas/util/SoundGenPolicyTest.java`.

**Interfaces:**
- `final class SoundGenPolicy`
  - `static final int SETTLE_CHUNKS = 3`
  - `static boolean genreSettled(int lastProcessedChunkIndex, boolean extractionFinished)` →
    `extractionFinished || lastProcessedChunkIndex >= SETTLE_CHUNKS - 1`.
- `autoEnqueueSceneAudio(boolean extractionFinished)`: when
  `SceneAudioOrchestrator.resolveUseGeneration(...)` is true and `!genreSettled(...)`, return without
  enqueueing. It reads `ProjectProcessingState` via `ProjectProcessingStateDao.getByProjectId` on the
  write executor.
- `ProcessTextFileViewModel` exposes `LiveData<Integer> getSoundsDeferredUntilChunk()`: null when not
  deferred, else `SETTLE_CHUNKS`. It feeds Task 12's Waiting caption ("Sounds start after the genre is
  settled (chunk %1$d of %2$d)").

- [ ] **Step 1: Failing test** `SoundGenPolicyTest`:
  - `genreSettled(-1,false)`, `(0,false)` and `(1,false)` are false;
  - `(2,false)` is true;
  - `(0,true)` is true.
- [ ] **Step 2:** Run `./gradlew :app:testDebugUnitTest --tests '*SoundGenPolicyTest'`. Expected: FAIL.
- [ ] **Step 3: Implement the policy and the gate in `autoEnqueueSceneAudio`.** Manual Generate
  (`CharacterLinesViewModel:172`) is NOT gated.
- [ ] **Step 4:** Run the same command, then `./gradlew :app:compileDebugJavaWithJavac`. Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "feat(audio): defer automatic sound generation until the genre settles"`

### Task 12: Visual feedback — scene captions, Waiting pill, generator card, notification line

**Files:**
- Modify `app/src/main/java/com/nimbusbg/audiobookcanvas/views/SceneAdapter.java` (:100-128
  `statusStyle`/bind; add a caption TextView).
- Modify `app/src/main/res/layout/scene_item.xml` (add `scene_caption` under `generatingProgress`).
- Modify `app/src/main/res/values/colors.xml`: `status_waiting`, `status_waiting_container`,
  `status_waiting_on_container`. Base them on the mock's amber `#f8ead2` / `#8a5a12`, adjusted to the
  Bookcloth theme tokens.
- Modify `app/src/main/res/values/strings.xml`: `review_scene_status_waiting` "Waiting", captions from
  Tasks 10/11, `soundgen_card_headline` "Sound generator · creating %1$s", `soundgen_card_detail`
  "Step %1$d of %2$d · %3$.1f s per sound · scene %4$d · %5$d of %6$d new sounds",
  `notification_sounds_generating` "Creating sounds for scene %1$d (%2$d of %3$d)",
  `notification_sounds_waiting` "Sounds wait for the analysis model (%1$d scenes queued)".
- Modify `app/src/main/java/com/nimbusbg/audiobookcanvas/views/TextPreparationFragment.java`: observe
  `getSceneStatus()`, `getSoundsDeferredUntilChunk()` and `SoundGenActivity.get()`; render the card
  above the list (reuse the analysis status card's view style).
- Modify `app/src/main/res/layout/text_preparation_fragment.xml` (the card).
- Modify `app/src/main/java/com/nimbusbg/audiobookcanvas/services/ProcessingService.java`
  (`buildNotification` :200-260; also observe `SoundGenActivity`, like `modelObserver`).
- Create `app/src/main/java/com/nimbusbg/audiobookcanvas/util/SoundGenActivityText.java`.
- Test: `app/src/test/java/com/nimbusbg/audiobookcanvas/util/SoundGenActivityTextTest.java`
  (Robolectric for strings).

**Interfaces:**
- `final class SoundGenActivityText`
  - `static @Nullable String headline(Context, SoundGenActivity.State)`
  - `static @Nullable String detail(Context, SoundGenActivity.State)`
  - `static @Nullable String notificationLine(Context, SoundGenActivity.State, int queuedScenes)`
  - All return null when IDLE.
- `SceneAdapter.setSceneStatus(Map<Integer, SceneAudioOrchestrator.SceneStatus>)` replaces
  `setGeneratingProgress`.
- `SceneAdapter.setDeferredUntilChunk(@Nullable Integer settleChunks, int processedChunks)`.
- Not built: the spec's optional "Sounds ready: n reused, m new" caption on finished scenes. The spec
  allows dropping it, and finished scenes carry no job status to show it from.

- [ ] **Step 1: Failing tests** `SoundGenActivityTextTest`:
  - idle → all null;
  - GENERATING with cue "'desert' bed (intense)", step 5/8, 2.1 s, scene 12, 2 of 4 → the headline
    equals "Sound generator · creating 'desert' bed (intense)" and the detail equals
    "Step 5 of 8 · 2.1 s per sound · scene 12 · 2 of 4 new sounds";
  - WAITING(ANALYSIS_MODEL) with 5 queued → the notification line equals "Sounds wait for the
    analysis model (5 scenes queued)".
- [ ] **Step 2:** Run `./gradlew :app:testDebugUnitTest --tests '*SoundGenActivityTextTest'`. Expected:
  FAIL.
- [ ] **Step 3: Implement the text helper.** Then the adapter:
  - Waiting style and caption.
  - An indeterminate bar for `waiting`.
  - The deferred caption for READY scenes when deferred.
  - Then the card (visible only for non-IDLE), and the notification line. Collapsed: the line replaces
    the step text when the generator is active. Expanded: it is added as its own line.
- [ ] **Step 4:** Run `./gradlew :app:testDebugUnitTest` and `./gradlew :app:assembleDebug`. Expected:
  PASS and a successful build.
- [ ] **Step 5: Commit.** `git commit -m "feat(ui): sound generation progress, waiting states, generator card and notification line"`

### Task 13: End-to-end device verification and the DOX pass

**Files:**
- Modify `docs/architecture/audio-pipeline.md`: a new "On-device sound generation" section, the job
  chain diagram step, and file naming for `ambience_gen`.
- Modify `docs/architecture/repository-layer.md`: soundscape repositories (`SoundGenRepository`,
  `SoundGenModelRepository`, `BigModelGate`).
- Modify `docs/architecture/data-persistence.md`: GENERATED rows' fields, and the DAO list including
  `deleteById`.
- Modify `app/src/main/java/com/nimbusbg/audiobookcanvas/data/CLAUDE.md`, adding a contract bullet:
  sound generation engine-thread rules, the BigModelGate contract, the cue scale 1–10, generated-asset
  invalidation by `GENERATOR_ID`.
- Modify root `CLAUDE.md`: the Architecture summary mentions the sound source; the Child DOX Index
  already has `soundgen` (Task 1).
- Modify `soundgen/README.md` (final contract) and `sa3spike/README.md` (it now uses `:soundgen`).

- [ ] **Step 1: Device run in generation mode** on the Fold, with the model downloaded via Settings.
  1. Open the Dune project and press Generate on scene 327 (sandworm):
     - the card and caption show "Creating sounds n of m";
     - the page plays with a looped desert bed fading in and out, and audible one-shots;
     - logcat shows the generated count.
  2. Generate another desert scene: `reused ≥ 1`, and no generation for the shared cues.
  3. Switch to packs and force Generate on scene 327: the layers point at bundled assets again.
- [ ] **Step 2: Memory and gate run.** Enable automatic generation with on-device Gemma and Kitten on
  a fresh small book.
  - The scene rows show Waiting ("analysis model") until extraction ends, then sounds generate.
  - Kitten is released before each generation batch (logcat).
  - No process death: check `adb shell dumpsys activity exit-info com.nimbusbg.audiobookcanvas`.
- [ ] **Step 3: Genre deferral.** With generation on, auto scene audio does not start before chunk 3
  (the deferred caption is visible), then starts.
- [ ] **Step 4:** `./gradlew :app:testDebugUnitTest :soundgen:testDebugUnitTest` → PASS. Update the docs
  listed above.
- [ ] **Step 5: Commit.** `git commit -m "docs: on-device sound generation across architecture + DOX contracts"`

---

## Amendment tasks (2026-11-29, from the owner's decisions — spec "Amendments" section)

### Task 14: Longer beds cropped to their steady part

**Files:**
- Modify `app/src/main/java/com/nimbusbg/audiobookcanvas/data/analysis/SoundGenAudio.java` (new pure
  helpers).
- Modify `app/src/main/java/com/nimbusbg/audiobookcanvas/data/analysis/SoundGenKeys.java`
  (`GENERATOR_ID` → `…/p2`).
- Modify `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/SoundGenRepository.java` (bed
  length, post-processing chain, failure rule).
- Test: `SoundGenAudioTest`, `SoundGenKeysTest`, `SoundGenRepositoryTest` (extend).
- Docs:
  - `data/CLAUDE.md` SoundGenRepository bullet;
  - `docs/architecture/audio-pipeline.md`;
  - `soundgen/README.md` and `sa3spike/README.md`, wherever they state the bed length or the "bed dip"
    note.

**Interfaces:**
- `SoundGenAudio` constants:
  - `STEADY_BLOCK_FRAMES = 44100` (1 s)
  - `STEADY_TOLERANCE_DB = 3f`
  - `STEADY_MIN_FRAMES = 12 * 44100`
  - `STEADY_WARN_FRAMES = 20 * 44100`
- `static int[] steadyRegion(float[][] clip, int blockFrames, float toleranceDb)`
  - Returns `{startFrame, endFrame}`: the longest run of consecutive whole blocks whose RMS (channels
    pooled) is within ±toleranceDb of the MEDIAN block RMS. Ties go to the earliest run.
  - A silent clip, or a clip shorter than one block, returns `{0, 0}`.
- `static float[][] crop(float[][] clip, int start, int end)`
- `SoundGenRepository`:
  - `BED_SECONDS = 65.38f`, so `latents == 704`, an exact DiT rung (assert it in a test).
  - Bed chain: `steadyRegion` → if shorter than `STEADY_MIN_FRAMES`, FAILED (counted, no file/row) →
    `crop` → `makeLoop(LOOP_CROSSFADE_FRAMES)` → `normalizeRms(BED_TARGET_DBFS, PEAK_CEILING_DBFS)`.
  - Log (`Log.i`) the kept region, and warn when it is shorter than `STEADY_WARN_FRAMES`.
  - One-shots unchanged.
- `SoundGenKeys.GENERATOR_ID = "sa3-sm-sfx-w8a8@30cb264/steps8/p2"`.

- [ ] **Step 1: Failing tests.**
  - `SoundGenAudioTest`:
    - `steadyRegionSkipsFadeInAndDecay`: 60 s of noise at −20 dBFS whose first 2 s ramp up from −40 dB
      and whose last 9 s decay linearly to −50 dB → the region starts within 1 block after 2 s and ends
      within 1 block before 51 s.
    - `steadyRegionWholeClipWhenLevel`: a level 30 s clip → `{0, 30·44100}`.
    - `steadyRegionPicksLongestRun`: level 10 s, a 6 dB dip for 3 s, then level 20 s → the 20 s run.
    - `steadyRegionSilentOrTiny` → `{0,0}`.
    - `crop` keeps both channels in sync.
  - `SoundGenKeysTest`: `GENERATOR_ID` ends with `/p2`.
  - `SoundGenRepositoryTest`:
    - a fake bed with a 9 s decay → stored loop length = steady length − 88200, and the last second's
      RMS is within 1.5 dB of the middle's;
    - a fake bed steady for only 8 s → counted failed, no row;
    - requests carry 65.38 s for beds (rung 704) and 4.45 s for one-shots.
- [ ] **Step 2:** Run
  `./gradlew :app:testDebugUnitTest --tests 'com.nimbusbg.audiobookcanvas.data.analysis.SoundGen*' --tests 'com.nimbusbg.audiobookcanvas.data.repository.SoundGenRepositoryTest' --console=plain`.
  Expected: FAIL.
- [ ] **Step 3: Implement**; run the same, then the full `:app:testDebugUnitTest`. Expected: PASS.
- [ ] **Step 4: Device check.** The phone is connected, and the owner may use it: check for touches
  before every input.
  - With the side-loaded model, force Generate on Dune scene 327 in generation mode.
  - Pull `files/ambience_gen/8/gen_bed_*.wav`: the per-second level of each new bed stays within ±3 dB
    from end to end.
  - The baked page's ambience floor in narration pauses has no ~8 s periodic dip (compare with the
    Task 13 measurement).
  - Restore any setting you change.
- [ ] **Step 5: Commit** `feat(soundgen): generate 65 s beds and loop only their steady part (generator p2)`.

### Task 15: Heat pacing for sound generation

**Files:**
- Modify `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/SoundGenRepository.java` (wait
  before a batch; thread count).
- Modify `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/BigModelGate.java`
  (`WaitReason.COOLING` only — no gate logic change).
- Modify `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/SceneSoundSource.java` and
  `SceneAudioOrchestrator.java` (pass "another job busy"; captions).
- Modify `app/src/main/java/com/nimbusbg/audiobookcanvas/util/SoundGenActivityText.java` plus strings
  (Cooling caption, card, notification).
- Create `app/src/main/java/com/nimbusbg/audiobookcanvas/util/SoundGenPacing.java` (pure).
- Test: `app/src/test/java/com/nimbusbg/audiobookcanvas/util/SoundGenPacingTest.java`; extend
  `SoundGenRepositoryTest` and `SoundGenActivityTextTest`.

**Interfaces:**
- `SoundGenPacing` (pure, JVM-tested):
  - `static final int SAFETY_THERMAL_STATUS = 3` (severe)
  - `static final long MAX_WAIT_MS = 10 * 60 * 1000L`
  - `static boolean keepWaiting(CooldownPolicy.Settings s, long nowMs, long lastBatchEndMs, long waitStartMs, int thermalStatus, double tempC, double tempAtStartC)`
    returns
    `nowMs - waitStartMs < MAX_WAIT_MS && (thermalStatus >= SAFETY_THERMAL_STATUS || CooldownPolicy.keepWaiting(s, nowMs, lastBatchEndMs, waitStartMs, thermalStatus, tempC, tempAtStartC))`.
  - `static int threads(boolean anotherJobBusy)` → 2 if busy, else 4.
- `BigModelGate.WaitReason.COOLING` (a UI reason only).
- `SoundGenRepository` heat wait:
  - Applies before acquiring the gate, and only for a batch that has something to generate.
  - Loop while `SoundGenPacing.keepWaiting(...)` holds, re-checking every 2 s (interruptible). Inputs:
    `CooldownPolicy.read(ctx)`, `PhoneThermal.status(ctx)`, `PhoneThermal.batteryCelsius(ctx)`, and a
    process-wide `lastBatchEndMs` that is set when a generating batch ends.
  - Call `listener.onWaiting(COOLING)` on each check.
  - The thermal and temperature readers are injected (a constructor seam) so JVM tests control them.
- Thread count: the batch's engine thread count comes from the caller, via an
  `ensureGeneratedSync(..., boolean anotherJobBusy, ...)` overload or a field on the call, through
  `SoundGenPacing.threads`.
- `SceneSoundSource` / orchestrator:
  - "Another job busy" means another scene job is currently running (the orchestrator's running set
    holds another id).
  - COOLING maps to the Waiting pill plus caption `scene_caption_wait_cooling` "Waiting for the phone to
    cool down", and to the card/notification text "Cooling down before creating sounds".

- [ ] **Step 1: Failing tests.**
  - `SoundGenPacingTest`:
    - severe status (3) waits even with the cooldown setting disabled;
    - status 2 with the cooldown setting disabled → no wait;
    - FIXED mode waits until `lastBatchEndMs + seconds`;
    - it never waits past `MAX_WAIT_MS`;
    - `threads(true)==2`, `threads(false)==4`.
  - `SoundGenRepositoryTest`:
    - `waitsWhileHotThenGenerates`: injected thermal 3 for the first checks, then 1 →
      `onWaiting(COOLING)` is seen, the engine is called after it, and the gate is acquired only after
      the wait;
    - `pureReuseNeverWaitsForHeat`;
    - `threadsTwoWhenAnotherJobBusy` (the fake engine records the thread count).
  - `SoundGenActivityTextTest`: COOLING headline, detail and notification strings.
- [ ] **Step 2:** Run the focused tests (fully-qualified patterns). Expected: FAIL.
- [ ] **Step 3: Implement**; run the focused tests, then the full `:app:testDebugUnitTest` and
  `:app:assembleDebug`. Expected: PASS.
- [ ] **Step 4: Device check:** automatic generation on a ≥3-chunk English test book with cloud analysis
  (the owner's provider), on battery if possible. Pass criteria:
  - the thermal status during generation never exceeds 3;
  - the Cooling waits appear when the phone is hot;
  - a thread count of 2 is logged when two jobs overlap.

  Delete the test project and restore settings.
- [ ] **Step 5: Commit** `feat(soundgen): pace generation by heat; 2 threads beside another scene job`.
