# Audio Pipeline (TTS, Mixing, Storage)

This is the back half of the production pipeline: turning attributed `CharacterLine`s into a finished, scene‑aware **soundscaped** audiobook page on disk. It spans three repositories (`TtsRepository`, `PageBakeRepository`, `MediaStorageRepository`), the soundscape support repos (`AmbienceLibraryRepository`, `AmbienceRenderRepository`, `SoundscapeInput`), the `TtsSingleton`, and the orchestration methods of `CharacterLinesViewModel`. Synthesis is **selectable per project**: on‑device Android TTS or OpenAI network TTS.

## Responsibilities

- Synthesize each `CharacterLine` to a per‑line `.mp3` using that character's assigned voice (on‑device or OpenAI).
- Render the block's **scene‑aware ambience bus** (beds + scheduled one‑shots) as one page‑length WAV (when soundscape is enabled).
- Supply that bus with sounds from one of two **sound sources**: the pre‑made packs, or sounds **generated on the phone** for this book (Stable Audio 3 small‑sfx).
- **Bake the page in ONE streaming pass**: decode each line clip once, mix the streamed ambience underneath, encode the page once.
- Manage the on‑disk layout and publish the finished file to the device Music directory.

## Key types & files

| Type | Role | Path |
|------|------|------|
| `CharacterLinesViewModel` | Orchestrates record → render ambience → bake → publish | `viewmodels/CharacterLinesViewModel.java` |
| `TtsRepository` | On‑device `TextToSpeech` synthesis + voice filtering | `data/repository/TtsRepository.java` |
| `TtsSingleton` | Shared `TextToSpeech` engine | `data/singletons/TtsSingleton.java` |
| `LocalTtsRepository` | On-device Supertonic 3 synthesis (sherpa-onnx) on one engine thread | `data/repository/LocalTtsRepository.java` |
| `SupertonicModelRepository` | Model download → SHA-256 verify → tar.bz2 unpack → atomic install | `data/repository/SupertonicModelRepository.java` |
| `WavWriter` | Float samples → 16-bit mono WAV (atomic) | `data/repository/WavWriter.java` |
| `SupertonicVoices` | Supertonic voice catalog, sid mapping, language mapping | `util/SupertonicVoices.java` |
| `KittenTtsRepository` | On-device KittenTTS 2 synthesis (`:kittentts`) on one engine thread | `data/repository/KittenTtsRepository.java` |
| `KittenTextChunker` | Splits long lines into engine-sized pieces (mood re-prefixed, never inside markup) | `data/repository/KittenTextChunker.java` |
| `KittenVoices` | Kitten voice catalog (`kit:` ids), English-only language gate | `util/KittenVoices.java` |
| `GptApiRepository.getSpeech` | OpenAI `gpt-4o-mini-tts` synthesis | `data/repository/GptApiRepository.java` |
| `PageBakeRepository` | Single‑pass decode → mix → AAC‑encode of the page | `data/repository/PageBakeRepository.java` |
| `PcmSupport` | Shared MediaCodec decode + linear resample/upmix + WAV header | `data/repository/PcmSupport.java` |
| `WavStreamReader` | Streams the rendered ambience WAV during the bake | `data/repository/WavStreamReader.java` |
| `AmbienceRenderRepository` | Composes the page's ambience bus into one WAV | `data/repository/AmbienceRenderRepository.java` |
| `AmbienceLibraryRepository` | Resolves bundled ambience assets to files | `data/repository/AmbienceLibraryRepository.java` |
| `SoundscapeInput` | One placed bed/one‑shot for the ambience render | `data/repository/SoundscapeInput.java` |
| `SceneSoundSource` | The scene job's sound step: packs or generation, then the scene's layers | `data/repository/SceneSoundSource.java` |
| `SoundGenRepository` | Generates a book's missing sounds on ONE engine thread; owns the per‑book sound files and rows | `data/repository/SoundGenRepository.java` |
| `BigModelGate` | Process‑wide lease: generation never runs beside the on‑device analysis model or Kitten | `data/repository/BigModelGate.java` |
| `SoundGenModelRepository` | Sound model download → SHA‑256 verify → install / delete | `data/repository/SoundGenModelRepository.java` |
| `SoundGenActivity` | Process‑wide live status of the generator (card + notification) | `data/repository/SoundGenActivity.java` |
| `SoundGenKeys` / `SoundGenPrompts` / `SoundGenAudio` | Pure helpers: effect key, tier and generator id; cue → prompt; loop / trim / loudness | `data/analysis/*.java` |
| `Sa3Engine` | The Stable Audio 3 engine itself (release library `:soundgen`) | [`soundgen/`](../../soundgen/README.md) |
| `MediaStorageRepository` | File/folder mgmt + MediaStore publish | `data/repository/MediaStorageRepository.java` |
| `VoicePreferences` / `SoundscapePreferences` | Voice mode + soundscape settings | `util/*.java` |
| `MixingProcessListener` / `TtsUtteranceListener` / `TtsInitListener` | Progress callbacks | `data/listeners/*.java` |

## How it works / data flow

### End‑to‑end — one scene job

```mermaid
sequenceDiagram
    participant JOB as SceneAudioOrchestrator job
    participant SND as SceneSoundSource
    participant GEN as SoundGenRepository engine thread
    participant GATE as BigModelGate
    participant SYN as Voice engine
    participant REN as AmbienceRenderRepository
    participant BAKE as PageBakeRepository
    JOB->>JOB: translate the scene, only when translation is on
    JOB->>JOB: page exists and force is false, then stop here
    opt soundscape enabled
        JOB->>SND: prepare(scene, useGeneration)
        opt generation mode
            SND->>GEN: ensureGeneratedSync(wants, genre)
            opt a wanted sound is missing
                GEN->>GATE: acquireGenerator
                GATE-->>GEN: lease, once the analysis model and Kitten left memory
                GEN->>GEN: one Sa3Engine batch, then WAV files and GENERATED rows
                GEN->>GATE: releaseGenerator
            end
            GEN-->>SND: Outcome with assets, generated, reused, failed
        end
        SND->>SND: writeLayersForSource replaces the scene layers
    end
    JOB->>JOB: read the scene's lines again, the sound step may have lasted hours
    JOB->>JOB: gcOrphanClips
    loop each line without a cached clip
        JOB->>SYN: synthesize to a content-addressed clip
    end
    JOB->>REN: renderAmbienceTrack, under bakeLock
    JOB->>BAKE: bakePage with clips and the ambience WAV
    BAKE-->>JOB: onEnd, line clips are kept as the cache
    JOB->>JOB: publish the page and copy it to Music
```

The voice engine is Android TTS, Supertonic, Kitten or OpenAI (next section). The sound step is described under "Sound source" below.

### Synthesis — four selectable modes

`recordAllCharacterLines` reads `VoicePreferences.getVoiceMode(...)` and branches per line; **both modes resolve the character's assigned voice** via `getVoiceByCharacterName` (no more random‑per‑line voices), and both increment an `AtomicInteger` published as `processedUtterances`:

- **ON_DEVICE** — `recordCharacterLine` → `TtsRepository.speakCharacterLine` using the character's on‑device voice (fallback `en-us-x-tpd-network`) via `TtsSingleton.getTts().synthesizeToFile(...)`. `TtsRepository.initTTS` filters voices to the book's `Locale`.
- **OPENAI** — `recordOpenAiVoiceCharacterLine` → `GptApiRepository.getSpeech(line, voice, emotion, …)` against `gpt-4o-mini-tts` (`response_format mp3`). The stored voice is used if it's a valid OpenAI voice, otherwise `VoicePreferences.defaultOpenAiVoice()`; OpenAI voices are gender‑pooled and round‑robined when assigned (see `VoicePreferences`). `CharacterLine.emotion` — the short per‑line performance direction NER emits for **dialogue** lines (always null for Narrator lines) — is sent as the request's `instructions` field, so character speech is acted (emotion/pacing/tone) while narration stays undirected; null/blank emotion omits the field. The response bytes are streamed to `getExternalFilesDir()/<audiobookName>/<fileName>` and the listener fires once.

- **LOCAL_NEURAL** — on-device Supertonic 3 (~99M params, int8, via sherpa-onnx `OfflineTts`) → `LocalTtsRepository.synthesizeToFile` → float samples at 44.1 kHz → `WavWriter.writePcm16Mono` (atomic tmp-then-rename). ONE static single-thread executor owns the engine: every load/generate/release (scene jobs AND character-settings previews) runs on it, which makes the non-thread-safe engine safe and serializes CPU-bound synthesis. Fixed `numSteps = 8` and `seed = 42` (the engine is random per call otherwise). Voices are the 10 presets `st3:F1…F5` / `st3:M1…M5` (`util/SupertonicVoices`, sid = catalog index); a character whose stored voice belongs to another engine gets a STABLE name-hashed gender-pool preset (Narrator → `st3:M5`), shown identically in the voice picker. Language = the speech language mapped to one of 31 ISO-639-1 codes (incl. `bg`). **Emotion is not used:** Supertonic's `<laugh>/<sigh>/<breath>` tags had no audible effect in the Phase-0 device test. The model (~130 MB `.tar.bz2`, SHA-256 pinned) is downloaded from Settings by `SupertonicModelRepository` into `filesDir/tts_models/<bundle>/` (process-wide download state; resumable via HTTP `Range` with automatic retries; own plain OkHttp client, never the GPT client or its key-attaching builders). Picking the engine in Settings without the model shows a toast that Android voices will be used; a hand-pushed bundle under `<external files>/tts_models/` is also accepted (dev). **Per-job fallback:** if the model is missing or the speech language is unsupported, the whole job runs ON_DEVICE (`SceneAudioOrchestrator.effectiveMode`); a model that fails to load aborts the job without a page.
- **KITTEN** — on-device KittenTTS 2 (`:kittentts`: llama.cpp speech LM + ONNX decoder, CPU only) → `KittenTtsRepository.synthesizeToFile` → 24 kHz float samples → `WavWriter.writePcm16Mono`. Same threading contract as LOCAL_NEURAL (ONE static single-thread executor owns the native engine; lazy load, released before the model is deleted and — after a Kitten job — once the orchestrator's queue goes idle, via `runWhenIdle`, so the ~1.9 GB engine isn't held between books; the next job reloads it). Offered only on devices passing `KittenSupport.isDeviceSupported` (arm64 dotprod + i8mm, ≥ 8 GB RAM) — the native library is never loaded before that check. Fixed seed 42, 8 threads. **Expressive input:** the line is rendered as `PerformanceTags.kittenText` = optional `[mood] ` prefix + the sanitized `performance` markup (`<sigh>`-style events, `(((emphasis)))`), or `[mood] ` + the plain translation for translated lines; Narrator lines carry neither. Lines longer than 380 chars are split by `KittenTextChunker` (sentence → clause → space, never inside markup, mood re-prefixed per piece) and joined with 120 ms of silence into ONE clip; each finished piece fires `TtsUtteranceListener.OnUtteranceProgress`, which the orchestrator maps to `touchSynthesis()` so a multi-minute line never trips the 5-min stall timeout. Voices are `kit:<Name>` catalog ids (`util/KittenVoices`; Narrator → `kit:AudiobookNarratorFemale`; other-engine voices map to a stable name-hashed gender-pool voice); the bare name is a file path, so only catalog names matching `[A-Za-z0-9_-]+` reach the engine. Each piece's exact text is logged at debug level (tag `KittenTts`). **English books only** — any other speech language, a missing model or an unsupported device runs the whole job ON_DEVICE (`resolveEffectiveMode`) — without evicting the cached Kitten clips (see the GC live set below); a model that fails to load aborts the job without a page.

Voice mode is chosen in Settings → **Voice engine** (`voice_engine` ListPreference: `system` / `local_neural` / `kitten` / `openai` → `VoicePreferences.VoiceMode = ON_DEVICE | LOCAL_NEURAL | KITTEN | OPENAI`). While `voice_engine` is unset, the legacy `useHighQualityVoices` boolean decides (on → OPENAI); `SettingsFragment` writes the migrated value back once.

### Per-line clip cache — CONTENT-ADDRESSED (Phase 4 of the scene-anchored plan)

The per-line clips are a **persistent synthesis cache**: they survive the page bake, and the scene job skips synthesis for any line whose clip file already exists non-empty. A re-generation therefore only pays (money + latency, in OPENAI mode) for clips whose **key changed**.

The cache is **content-addressed** (`util/AudioFileNames.clipFileName`, JVM-tested): the filename is `clip_<sha256/16B>.mp3` over `voiceMode | resolvedVoice | lang | text | instructions`, where `text`/`instructions` are **exactly what the engine receives** (`SceneAudioOrchestrator.renderFor` → `SpokenInput`; ON_DEVICE/LOCAL_NEURAL: plain spoken text, no instructions — emotion no longer keys their clips; OPENAI: text + `PerformanceTags.openAiInstructions(emotion, performance)`, or the bare `emotion` for translated lines; KITTEN: `PerformanceTags.kittenText(mood, performance, text, translated)`, no instructions). Synthesis and the GC live set both call `renderFor`, so the keys cannot diverge (the voiceMode component comes from `SceneAudioOrchestrator.clipModeKey`: the bare mode name, except LOCAL_NEURAL which appends the model bundle, step count and seed — `LocalTtsRepository.CLIP_KEY` — and KITTEN which appends `KittenTtsRepository.CLIP_KEY` (decoder SHA-256 prefix, seed, thread count, chunk length, inter-piece gap), so changing any of them re-keys that engine's clips; the SAME helper must feed both the synthesis path and the GC live set). Clip files may hold MP3 or WAV bytes under the `.mp3` name — the bake sniffs content — everything that changes what the clip *sounds like* and nothing that doesn't (speaker identity is deliberately excluded: two characters sharing a voice saying the same words share one clip). **Invalidation is automatic by construction** — a voice change, speaker reassignment, text/engine-input edit, speech-language switch, or the on-device/OpenAI mode flip simply yields a different key; nothing purges anything. Stale files become **orphans**, swept by `SceneAudioOrchestrator.gcOrphanClips` → `LineClipSweeper.sweep` (Robolectric-tested, `LineClipSweeperTest`) before every scene job. The live key set is **every project's and MULTI-LANGUAGE**. The clip folder is `<external files>/<output_audiobook_path>/`, which every project imported without changing the audiobook name shares (`New Audiobook`), and a clip's name carries no project, so a clip is an orphan only when NO project produces it; the sweep therefore asks all projects (also those stored under another folder name), the job's own first, and stops reading as soon as every clip in the folder is claimed. Per project and line the set holds the original-language key (that project's book lang + the line's own text) plus, for each supported translation target (`bg_BG`, `fr_FR`), the translated key wherever a `lineTranslation` row exists, so every language's clips stay warm across translation toggles; voices/mode resolve as usual from that project's own roster and scenes (incl. the per-scene Narrator→POV redirect), and the set is built for BOTH the effective mode and the user's preferred mode (`gcLiveModes`, JVM-tested; the job's captured pair for its own project, the same rule for each other project's speech language) — a job that fell back to ON_DEVICE (Kitten/Supertonic model missing or re-downloading, unsupported language) never evicts the preferred engine's clips; a deliberate engine switch in Settings still orphans the old engine's clips, in every project. Content-keyed files outside the set, ALL legacy `textBlock_*_Line_*.mp3` clips, and the obsolete `.voice_mode` marker are deleted; scene pages are never touched. The old coupled purge machinery (`purgeLineClips*`, `sameLines` cache-warm check, `ensureClipCacheMatchesVoiceMode`) was deleted in Phase 5. The user-facing **Clear audio cache** button (`ProjectSetupFragment` → `AudiobookRepository.clearLineClipCache`) clears the OPEN book's clips only: the same sweep, in which that project keeps nothing live and every other project keeps its clips under every voice engine (`ProjectAudioCleanup.sweepClipsNoOtherProjectNeeds`, the rule a project delete uses; `ClearAudioCacheTest`). So another book's clips in the shared folder stay, also a clip both books speak, and the clips no project produces go with it as in any sweep.

Failure hygiene keeps existence == validity: the OpenAI path writes the body only when `response.isSuccessful()` (an error JSON written to a clip path would poison the cache) and deletes half-written files on mid-write IO errors before reporting `OnError`; the on-device path deletes the partial file on utterance error or stop. The TTS progress listener is engine-global, so `TtsRepository` installs ONE static router and dispatches each callback to the listener registered for that utterance id (ids are unique per request — two scenes can share a content-addressed clip name); replacing the listener per call would hand every in-flight utterance's callbacks to whichever caller registered last. A request the engine refuses to queue fails immediately instead of never calling back.

### The per-scene job chain (`SceneAudioOrchestrator`, Phase 4)

Audio production is orchestrated per SCENE by a process-wide singleton with a small job pool (`SCENE_JOB_PARALLELISM = 2`) — several scenes' network-bound synthesis overlaps, while every ambience render + page bake serializes on one lock (MediaCodec instances are the scarce device resource; the lock also keeps the soundscape-resolution self-heal race-free). **Rate limiting:** OpenAI TTS requests draw from a global fair semaphore (`MAX_CONCURRENT_TTS = 4` in flight across all jobs), and a 429/5xx response releases its permit and retries up to 3 attempts honoring `Retry-After` (exponential 2·2^n s fallback, capped at 30 s) — so batch generation can't stampede the API. What each ACTIVELY-running scene is doing is observable (`getSceneStatus`: a 0..1 fraction at whole-percent granularity, the phase SOUNDS / VOICES / MIXING, a worded caption and a `waiting` flag; queued-but-waiting scenes deliberately show nothing) and drives the per-row progress bar and caption on the scene list; `enqueueReadyScenes` pre-filters pages already baked **for the active language** before queueing so finished scenes never re-enter the queue. Chain per scene: **translate (when enabled) → page check (`force=false` stops here when the page exists) → sounds (generate what the book lacks in generation mode; re-resolve the scene's layers in both modes) → GC orphans → synthesize missing content-addressed clips → render this scene's ambience → `bakePage` → publish**. The bar's shares follow the phases (`jobProgress`): SOUNDS 0–0.2, VOICES 0.2–0.6, MIXING 0.6–1 when the engine made sounds for this job, otherwise the old halves (VOICES 0–0.5, MIXING 0.5–1). **Translation (Phase 6, amendment D) lives only here:** each job captures the active target language ONCE (`TranslationPreferences`; null = off). When active and the scene isn't fully translated (`TranslationRepository.isRangeFullyTranslatedSync`), the job's first step is one blocking `GptApiRepository.translateScene` call (glossary carried forward per language, awaited ≤240 s) parsed by `SceneTranslationParser` under the **all-or-nothing** contract — HTTP failure, timeout, or an incomplete parse aborts the job persisting nothing (the translated page never appears, so the auto path naturally retries on the next chunk); success persists the scene's `LineTranslation` rows and merges its `glossary_additions` (first rendering wins). Downstream the job speaks the translation rows (`resolveSpokenText`; a missing row aborts rather than baking a mixed-language page), keys clips on the active lang + spoken text, initializes on-device TTS with the TARGET locale, and bakes to the lang-suffixed page name — original and translated pages coexist on disk. Emotion directions are never translated (model instructions, sent verbatim). Two drivers share the queue, so a scene can never bake twice concurrently: the processing pass auto-enqueues every READY scene after each chunk's tiling and once at end-of-extraction (`enqueueReadyScenes`, gated on `GenerationPreferences.isAutoGenerateAudio`, `force=false` skips already-baked pages; when the jobs would generate their sounds on the phone, this automatic path queues nothing until the genre has settled — `util/SoundGenPolicy`: 3 chunks processed, or extraction finished — and then queues every READY scene at once), and the review screen's Generate button re-bakes explicitly, without that wait (`force=true`; warm clips make post-review re-bakes cheap). Voice resolution applies the **Narrator→POV redirect**: in a first-person scene (`scene.pov_character_name`) narration is spoken in the POV character's voice — resolved dynamically per job, never copied, so changing that character's voice re-keys the narration clips automatically. Clip inputs are collected **in line order by their computed names** (no directory globbing); a line whose synthesis FAILED (terminal error) is skipped, matching the old bake-what-exists behavior. An INCOMPLETE scene is never baked: synthesis gives up only after `SYNTHESIS_STALL_TIMEOUT_SECONDS` (5 min) with no line starting, finishing, being dispatched, or retried in ANY job — measured from the last activity, never from queue time, so a job whose lines wait behind another job's on a slow on-device engine isn't timed out — and a stall or an utterance dropped before finishing (e.g. by a `QUEUE_FLUSH` voice preview) aborts the job without a page, so the next enqueue retries it with the finished clips still cached.

### The single‑pass bake

The job captures each clip's real duration, renders the ambience bus (below), then calls `PageBakeRepository.bakePage(clips, ambienceWav, bakedFile, listener)` on the orchestrator's job thread (the bake is synchronous by contract; the listener fires on that thread).

`bakePage` walks the clips in order: `PcmSupport.decode` (one MediaCodec decode per clip), `PcmSupport.convert` to the bake target (44.1 kHz stereo — mono narration is upmixed, other rates linearly resampled), sums each chunk against the ambience WAV streamed via `WavStreamReader` (narration at FULL loudness; int accumulate + `clampToPcm16` saturation), and feeds the mixed PCM straight into a `MediaCodec` AAC‑LC encoder (128 kbps) draining into a `MediaMuxer` (MP4 container, the block's `generatedAudioPath` name `<projectID>_textBlock_<i>.mp3` — the extension is historical). The page's length is exactly the narration's; a long ambience bus is truncated, a short one padded with silence. On `onEnd` the per‑line clips are **kept** (they are the synthesis cache, see above).

This replaced the old two‑pass `android_audio_mixer` flow (sequential stitch to an intermediate page, then a parallel re‑decode + re‑encode soundscape mix): the page is now encoded once instead of twice, the intermediate page file and its extra decode are gone, and the library's divide‑by‑input‑count behaviour — which halved the narration's amplitude even in the 2‑input mix — is gone with it (the JitPack dependency is removed).

Failure paths (the bake reports through the app's `MixingProcessListener`; `onError(String)` fires instead of `onEnd` and the fragment paints the progress bar `textblock_error`):

- **Self‑input truncation** — constructing the `MediaMuxer` TRUNCATES the output file before any input is read, so a stale copy of an output page matched into the input list would be destroyed and read back as a zero‑byte input. `PageBakeRepository.excludeOutputFile` (pure, JVM‑tested in `PageBakeInputFilterTest`) drops any input at the output's absolute path; `bakePageAudio` applies it for both the canonical preview path and the bake target.
- **Empty input list** — when no line clips exist (e.g. every TTS request failed; error callbacks still advance the processed counter, so the stage fires anyway), both `bakePageAudio` and `bakePage` bail with `onError` before the muxer exists.
- **Undecodable clip / codec stall / write failure** — `bakePage` never throws (it runs on the shared `databaseWriteExecutor`): it deletes the partial output, keeps the line clips for a retry, and reports `onError`.

### Soundscape render & publish

When `SoundscapePreferences.isEnabled()`, `SceneAudioOrchestrator.renderAmbienceForScene` maps THIS scene's `SceneLayer`s to assets (`AmbienceLibraryRepository.resolveBundledFile`: a bundled row resolves to its cached asset copy, any other row to its absolute `file_path`; in pack mode with the idempotent resolution self‑heal when layers are missing but owned assets exist, in generation mode with the job's own layers written again first — see "Sound source"), builds ONE window spanning the whole page (page == scene, so the byte→time mapping is trivially exact) with **closed edges** — `BedSegmentPlanner` therefore fades the beds in and out at the page boundaries (the true cross‑scene crossfade is deferred; see `future-edits.md`) — schedules the one‑shots deterministically, and composes everything into ONE page‑length 44.1 kHz stereo WAV (`AmbienceRenderRepository.renderAmbienceTrack`). That WAV is what the bake streams under the narration; `null` (no layers / nothing audible / render failure) simply means a narration‑only page. When soundscape is disabled the same bake runs with no ambience input.

On success the baked page is copied over the scene's canonical page file (the Play‑button preview, `getGeneratedAudioFile`) and published to `Music/AudiobookCanvas/<audiobookName>` via `MediaStorageRepository.moveFileToMusicDirectory` (`MediaStore`), which deletes the baked temp copy. The library never overwrites: a page baked again gets a numbered sibling (`baked_8_scene_327 (3).mp3`).

**Deleting a project** (`AudiobookRepository.deleteProjectsAndTheirAudio` → `ProjectAudioCleanup`, after the rows are gone) removes what the rows do not own: the project's pages and left-over bake output in its app folder, its copies in `Music/AudiobookCanvas/<audiobookName>/` (through `MediaStore`, numbered siblings included; a copy the app may no longer delete is skipped), the line clips no remaining project needs (the all-projects sweep, every voice engine kept live for the remaining projects) and its generated sounds. Files are matched by the project id in the whole name (`AudioFileNames` recognizers), in the project's own folder only. The copy of the imported book (`filesDir/book_<projectId>.txt`) is deliberately left on the device.

**A scene job whose project is deleted while it runs** is not cancelled by the delete; it finds out by itself and leaves nothing (`SceneJobOfDeletedProjectTest` runs the real chain against the real delete, in each order). "Deleted" is the project's row being gone. The job asks before each step that would write for the project (before the sound step, with the bake lock in hand, before the publish) and stops with an error instead of a page; a queued job stops at its first read. And as its LAST step, whatever way it ended, it asks once more and runs the delete's own cleanup (`ProjectAudioCleanup.removeAudioOfDeletedProjects`) for a deleted project. The two orders are both clean because the delete removes the rows before it looks for files and the job's last check comes after its last write: either the rows were still there, so the job's files were all on disk before the delete looked, or they were gone, and the job removes what it wrote (a page and a Music copy that landed after the delete's cleanup included).

```mermaid
sequenceDiagram
    participant D as Delete (DB write executor)
    participant J as Scene job (job thread)
    Note over J: voicing / baking
    D->>D: 1. delete the rows
    D->>D: 2. remove pages, Music copies,<br/>unshared clips, generated sounds
    J->>J: bake ends, row gone, so no publish
    Note over J: or, when the row went after that check
    J->>J: publish page and Music copy
    J->>J: LAST step, row gone,<br/>so the same cleanup again
```

The sound generator does the same on its side: a call that waited (another scene's batch, the lease, a hot phone) asks with the lease in hand and starts no batch for a deleted project, and a store that fails because the project went during the batch removes the folder it had made again. Lines already handed to a voice engine are still voiced to the end of the scene (see `future-edits.md`).

**Playback** queues the scene pages in book order: `PlayerViewModel` observes the project's scenes and `PlaybackQueue.buildPlayableScenes` resolves them to existing page files ordered by `start_offset` **in the active language** (translation on = only that language's suffixed pages qualify — a scene whose translated page isn't baked yet is simply not playable, never a cross-language fallback; resume points key on scene ids).

The scene‑aware soundscape replaces the old hardcoded single bundled track (`R.raw.enchanted_duel` at 20%); the three `res/raw/*.wav` cues plus the `MusicTrack` entity remain from that era (schema only — no code path).

### Sound source — pre‑made packs or on‑device generation

Settings → Soundscape → **Sound source** (`sound_source`: `packs`, the default, or `generate`) chooses where a scene's beds and one‑shots come from. The binding rules live in the data‑layer contract ([`data/CLAUDE.md`](../../app/src/main/java/com/nimbusbg/audiobookcanvas/data/CLAUDE.md)) and the engine's in [`soundgen/README.md`](../../soundgen/README.md); this is the map.

- **One decision per job.** `SceneAudioOrchestrator.resolveUseGeneration(soundscapeEnabled, prefersGeneration, deviceSupported, modelInstalled)`: generation only when all four hold (`SoundGenSupport.isDeviceSupported` is Kitten's gate: arm64 with dotprod + i8mm, at least 7.5 GB RAM). Anything else is packs. It is decided BEFORE the generator is asked, because a call into it would still wait for, and unload, the other big models.
- **Same selection rules, different lookup.** Both sources run `SoundscapeSelector.resolveLayers` (vocabulary/role filter, `MAX_BEDS` / `MAX_ONESHOT_POOLS` caps, bed bus budget, one‑shot volume and rate on the 1–10 cue scale). Packs answer from the owned catalog; generation answers from the book's own generated sounds. Scene layers are derived data, so EVERY job writes its scene's `sceneLayer` rows again for the source it uses. That is what makes a source switch heal by itself. A page already baked keeps its sound until it is baked again.
- **One sound per book and effect key.** A generated sound is keyed `gen:<role>:<semantic key>:<tier>` (tier = the cue's 1–10 intensity in three buckets: 1–3, 4–6, 7–10) and shared by every scene of the book that asks for it. It is a `GENERATED` `ambienceAsset` row of the project plus one WAV. A row is reused only while it was made by the current `SoundGenKeys.GENERATOR_ID` (model build, step count, prompt version `pN`) and its file exists. The genre flavours the prompt and is recorded in `provenance`, but never keys or invalidates a sound.
- **Prompts** come from a table: one short single‑idea phrase per `SemanticVocabulary` key (`SoundGenPrompts`), wrapped by a bed or one‑shot template with an intensity word and the genre, e.g. `moderate open desert wind over dunes, blowing sand hiss, continuous ambience, no music, no voices, science fiction`. Changing a phrase or a template means bumping `pN`.
- **One batch per job, stage by stage.** The missing sounds of a job are ONE `Sa3Engine.generateBatch` call on `SoundGenRepository`'s single static engine thread (4 threads, or 2 when another scene job is queued or running; 8 steps), plus at most one more for beds that came out with no steady part (see "Clips"): the text encoder for all prompts, then the DiT for all, then the decoder for all, each model opened once and closed straight after. Nothing heavy is resident between batches. Two jobs that want the same new sound generate it once. A job whose sounds the book already has never goes to that thread: `ensureGeneratedSync` answers it on the job's own thread from a read-only look at the rows, so it never stands behind another scene's batch, cooling or lease wait.
- **Clips.** A bed is generated at 65.38 s (an exact DiT rung, 704 latents), much longer than a loop needs, because the model often fades a sound in and lets it die away inside the requested length. Only its steady part is kept: the longest run of whole seconds whose level is within ±3 dB of the clip's plateau level, which is its 80th‑percentile second (`SoundGenAudio.steadyRegion`). A bed with less than 12 s of it is generated once more with the next seed, and counts as a failed sound only if that take has none either; under 20 s it is used and the log warns. That part is folded into a loop by a 2 s equal‑power crossfade of its tail into its head (`SoundGenAudio.makeLoop`, so the renderer's hard loop wrap is continuous) and normalized to −21 dBFS RMS. So every bed has its own loop length, at most 63 s. A one‑shot is 4.45 s, with trailing silence trimmed, a short fade‑out, and active RMS at −13 dBFS. The peak ceiling is −1 dBFS. The two targets are the medians of the bundled packs, so the layer volumes behave the same in both modes.
- **Never costs the page.** A sound that cannot be made (engine error, unusable or near‑silent output, failed write) simply has no layer in this job and is tried again by the next one. A batch that produced nothing at all sends this scene to the packs (logged, and shown as a failure line on the generator card). The generator never throws at the job.
- **Memory (`BigModelGate`).** The generator's text stage peaks at about 2 GB, the on‑device analysis model holds about 5 GB and Kitten about 1.9 GB. So generation takes a process‑wide lease before each batch: it WAITS while the analysis model is loaded (a book analysed on the phone gets its sounds, and so its pages, after extraction has released the model), and it asks a loaded Kitten to release (Kitten reloads at its next line). While the lease is held, those two models wait to load. Supertonic, Android TTS and the cloud paths take no lease.
- **Heat pacing** (`util/SoundGenPacing`). Unpaced automatic generation beside cloud analysis took the phone to thermal status 4 (critical) within 30 s (2026‑11‑29). So the generator never starts, and never goes on, while Android reports thermal status 3 (severe) or worse; that safety floor applies to everybody and no setting turns it off. The contract is "pause at status 3", not "never above 3": the status can still pass 3 for a short while after the generator has paused (other work heats the phone too; on the test phone it read 4 for about 10 s and 27 s), and the owner accepts such short spikes. The floor is looked at in three places: before the job asks for the big‑model lease (a generator that only cools down keeps no other model out of memory); again once the lease is held, because the wait for it has no time limit (hot by then, the lease is given back, the job cools and asks again; the two share ten minutes of cooling per job, after which the batch starts anyway); and before every unit of work inside the batch (each prompt, each diffusion step, each decode), where the engine is held until the phone drops; those pauses share ten minutes per job in all, over both takes of a bed, after which the batch goes on without pausing. Before a batch the wait also follows the cool‑down setting of the on‑device analysis model (`CooldownPolicy`: a fixed pause since the last batch, while warm, or battery temperature), but only while that model is the selected provider: its Settings rows are shown only then. Reuse never waits: a call with nothing to generate is answered before the heat is even read. The batch gets 2 engine threads instead of 4 when another scene job is busy, by the owner's rule: "A scene is busy if there's still work to be done on it, and the work is queued." So every other job counts from the moment it is queued until it ends, done or failed, in any phase, waiting or not (`SceneAudioOrchestrator.anotherJobBusy`, over the set of queued-or-running scene ids, never over the scenes' statuses). The generator asks the orchestrator once, as the batch starts, so while several scenes are queued the batches run on 2 threads.
- **Automatic generation waits for the genre** (`util/SoundGenPolicy`): the processing pass queues no automatic scene audio until 3 chunks are processed or extraction has finished. A manual Generate never waits.
- **Feedback.** While a job is in its sound step, its scene row says "Creating sounds n of m · <cue>", or shows the Waiting pill with the reason (a hot phone, before a batch or in the middle of one: "Waiting for the phone to cool down"; the card and the notification say "Cooling down before creating sounds"). A scene that needs nothing generated shows neither: its sound step is over at once. `SoundGenActivity` feeds the generator card on the Preparing screen and one line of the processing notification (see [Presentation Layer](presentation-layer.md)).
- **Model.** Four files (about 1.2 GB, plus LiteRT's `*.xnnwc` weight caches of about the same size, written on first load), installed by `SoundGenModelRepository` from Settings into `filesDir/sound_models/sa3-sm-sfx-v1/`. Settings shows the licence (Stability AI Community License + Gemma Terms).

Measured on a Galaxy SM‑F971B (Snapdragon SM8850, 11 GB) on 2026‑11‑28: a scene's four new sounds (two beds, two one‑shots) took 11.4 s (text 1.5 s, DiT 6.2 s, decoder 3.4 s; a bed is about 2.5 s of DiT, a one‑shot about 0.6 s), one new one‑shot alone 1.5 s, and the app's PSS peaked at about 2.1 GB during the text stage. More numbers are in [`soundgen/README.md`](../../soundgen/README.md).

### File naming (ONE home: `util/AudioFileNames`)

| Artifact | Pattern | Source |
|----------|---------|--------|
| Per‑line clip (content‑addressed) | `clip_<sha256/16B‑hex>.mp3` over `voiceMode\|voice\|lang\|text\|instructions` (engine input via `renderFor`) | `AudioFileNames.clipFileName` / `isClipFileName` |
| Per‑scene page (derived, never stored) | `<projectId>_scene_<sceneId>.mp3` (original language) / `<projectId>_scene_<sceneId>_<lang>.mp3` (translated, Phase 6 — null/empty lang = unsuffixed) | `AudioFileNames.scenePageFileName` / `isScenePageFileName` |
| Bake output, and its published copy | `baked_<page name>` next to the page while it is baked, then moved to `Music/AudiobookCanvas/<audiobookName>/` (the library may add ` (n)` before the extension) | `AudioFileNames.bakedPageFileName` / `isBakedPageFileName` / `isPublicPageCopyName`; `MediaStorageRepository.musicSubDir` + `moveFileToMusicDirectory` |
| Generated sound (per book; not an `AudioFileNames` name) | `filesDir/ambience_gen/<projectId>/<effect key with ':' as '_'>.wav`, e.g. `gen_bed_desert_2.wav`: 16‑bit stereo 44.1 kHz, written as `.wav.tmp` and renamed before its row is inserted; deleted with the project (`SoundGenRepository.deleteProjectFiles`) | `SoundGenRepository` / `SoundGenKeys.effectKey` |
| *(legacy, GC'd)* | `textBlock_<blockId>_Line_<index>.mp3` / `<projectID>_textBlock_<i>.mp3` | `TextBlock.lineAudioFileName` — pending Phase‑5 removal |

### Bundled ambience library

The soundscape draws on a CC0 ambience library under `app/src/main/assets/ambience/` — `manifest.json` (V‑A coordinates, `category` BED/ONESHOT/MUSIC, `intensity_level`, license/provenance) plus `bed/` (looping ambience, ~17 MB) and `oneshot/` (short events). `AmbienceLibraryRepository` seeds the catalog into the `ambienceAsset` table on first run (CC0‑only) and resolves assets to cached files at mix time. See [Repository Layer](repository-layer.md) and `docs/soundscape-implementation/AMBIENCE_MANIFEST.md`.

### Playback — the audiobook player

The consumer of the baked pages: `PlayerFragment` → `PlaybackService` (`services/PlaybackService.java`, a Media3 `MediaSessionService` owning an `ExoPlayer`). The queue is the project's baked block pages in ascending‑block‑id order, filtered to files that exist non‑empty (`util/PlaybackQueue.buildPlayableBlocks` — pure, JVM‑tested), built by `PlayerViewModel` and submitted as `MediaItem`s whose `mediaId` is the block id and whose metadata extras carry the project id.

Service contract (see the class javadoc for the authoritative version):

- **Background/foreground:** playback runs in the service (survives rotation/screen‑off/app‑switch) under a `mediaPlayback` foreground notification (id **2001** — `ProcessingService` owns 1001). While playing, the notification is ongoing: not swipeable, immune to clear‑all. Its buttons are play/pause plus three custom session commands: `CMD_REWIND_10`, `CMD_FORWARD_10`, and `CMD_STOP_PLAYBACK` (the **X**) — the only sanctioned stop, which saves the resume point, stops the player, removes the notification, and stops the service. Prev/next player commands are stripped from the media‑notification controller only.
- **Wake locks:** `C.WAKE_MODE_LOCAL` — ExoPlayer holds a partial wake lock only while playing; `onDestroy`'s `player.release()` guarantees no wake lock survives the notification's removal.
- **Resume point:** `util/PlaybackPositionStore` (SharedPreferences, per project: block id + position + speed) — written every 5 s while playing and on every pause/transition, cleared when the book plays to the end; read back by `PlayerFragment` when it (re)submits a queue. Deliberately not Room — device‑local ephemera tied to this install's files.
- A queue rebuilt while the same project's session is live is NOT resubmitted (a block baked mid‑listen appears next time the queue is submitted).

## Conventions & patterns

- Synthesize to per‑line files, then bake by globbing the block id; never assume an in‑memory list survives the async hops.
- The per‑line clips are a persistent cache whose validity is their existence: never delete them after baking and never write a non‑audio/partial body to a clip path. A DB write that changes what a clip should sound like needs no purge: the key changes and the orphan sweep removes the old file. A clip is removed only when NO project produces it (the sweep before a scene job, and a project delete).
- The bake is synchronous and blocking by contract — the ViewModel owns the thread hop (one `databaseWriteExecutor` task runs capture → render → bake). It reports through the app's `MixingProcessListener` (`onProgress`/`onEnd`/`onError` — exactly one of `onEnd`/`onError` fires per call) and never throws on the executor.
- Never feed the bake an input at its own output path (constructing the `MediaMuxer` truncates the output — use `PageBakeRepository.excludeOutputFile`) and never start it with an empty input list.
- The bake target format (`PageBakeRepository.TARGET_SAMPLE_RATE`/`TARGET_CHANNELS`) and the ambience render's output format are THE SAME constants by construction — change them together or the bake drops the ambience (format mismatch is a graceful skip, not an error).
- `TtsSingleton.getTts()` throws if the engine isn't initialised — gate on‑device synthesis on `TtsInitListener` success.
- Resolve a character's voice consistently via `getVoiceByCharacterName`; never pick a fresh voice per line.
- Soundscape layer selection, timeline mapping, and one‑shot scheduling stay in pure helpers; the repositories only do IO/codec work around them.

## Interactions / dependencies

- Consumes OpenAI TTS from the [Network Layer](network-layer.md) (`getSpeech`, `gpt-4o-mini-tts`).
- Reads `CharacterLine`s, `TextBlock` state, and `Scene`/`SceneLayer`/`AmbienceAsset` rows from [Data Persistence](data-persistence.md).
- Driven by `CharacterLinesViewModel` — see [ViewModel Layer](viewmodel-layer.md).
- Decode/encode is all platform `MediaCodec`/`MediaMuxer` — no third‑party audio library (the former `android_audio_mixer` JitPack dependency is removed).

## Gotchas & tech debt

- **No dynamic ducking** of ambience under speech — the ambience bus is mixed at its planned gains regardless of narration content.
- **Only the steady part of a generated bed is looped** (generator `p2`, 2026‑11‑30). Why: of 13 beds generated at 38.6 s (2026‑11‑28/29), 7 faded in over their first seconds and fell by 13 dB or more over their last 4–9 s (one of them to silence). Looped whole (`p1`), such a bed nearly disappeared for several seconds every 36.6 s: in a baked page the ambience floor fell from about −40 to −53…−59 dBFS for about 8 s per loop. Now a bed is generated at 65.38 s and only the longest run of seconds within ±3 dB of its plateau level is kept. What is measured:
  - **On the phone** (with the first form of the rule, which measured from the median second): a tension bed became a 53 s loop with every second within 1.2 dB of its median, and the page of the scene measured before, re‑baked with it, has a floor of −43 dBFS in the narration pauses and no 4 s window more than 6 dB under it (the `p1` page: 19 of 81 windows).
  - **Why the plateau and not the median.** A longer clip does not simply have a longer level middle. Dune's `desert` wind at 65.38 s fades in for 13 s, holds for 27 s and dies away over 25 s. More than half of it is fade, so its median second lies on the slope, 4–7 dB under the plateau, and the median rule kept 7 s of the decay and rejected the bed (identically in every job, the seed being fixed). A fade is always quieter than the sound it leads to, so the 80th‑percentile second is the plateau however long the fades are. That clip's per‑second levels are a test fixture.
  - **Offline, on the 11 raw 65.38 s beds pulled from the phone** (the plateau rule; not yet re‑run on the phone): all 11 are kept at the first take, as loops of 20–63 s (desert: 27 s) in which every second is within about 3 dB of the loop's median, and the level changes by at most 1.5 dB across the wrap.
  - **Still open.** ±3 dB allows a slow drift: four of those loops span about 4 dB from their quietest to their loudest second. A 65.38 s bed takes about 7 s of DiT and 2.3 s of decoding, about 2.4 times a 38.6 s bed (the DiT step grows faster than the length: about 875 ms against 300; measured with the screen off), and a bed taken again costs that twice. A bed with no steady part in both takes fails the same way in every later job (the takes are deterministic), each time after taking the big‑model lease; its scene has no such bed, and a scene that wanted nothing else is a batch that produced nothing, so it is sent to the packs with a failure line.
  - Pack beds do none of this.
- **Narration resampling is linear interpolation** (`PcmSupport.convert`): fine for 24 kHz TTS speech upsampled to 44.1 kHz, but not a band‑limited resampler — revisit if a hi‑fi source ever feeds the bake.
- **`MediaCodec` paths are device‑only**: `PcmSupport.decode` and the bake's encode loop cannot run under JVM tests (the pure parts — convert, WAV header/reader, input filter, clamp — are JVM‑tested in `PcmSupportConvertTest`/`WavStreamReaderTest`/`PageBakeInputFilterTest`).
- The `MusicTrack` entity / `TextBlock.background_track_*` columns and the `res/raw/*.wav` cues remain from the pre‑soundscape era (schema only — no code path).
- **`TtsRepository.ttsOperationExecutor` (single‑thread pool) is declared but unused** — synthesis runs on the TTS engine's own callback threads.
- The orchestration reads `LiveData.getValue()` synchronously (e.g. `currentTextBlockWithData.getValue()`), assuming the Fragment already populated it — see [Concurrency & Async Model](concurrency-and-async.md).
- The bundled ambience adds ~17 MB to the APK and ships under an asserted (not independently verified) CC0 license — see [Build, Config & Tooling](build-and-tooling.md).

## Related docs

- [ViewModel Layer](viewmodel-layer.md)
- [Network Layer (OpenAI)](network-layer.md)
- [Data Persistence (Room)](data-persistence.md)
- [Repository Layer](repository-layer.md)
- [Concurrency & Async Model](concurrency-and-async.md)
</content>
