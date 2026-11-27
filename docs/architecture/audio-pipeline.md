# Audio Pipeline (TTS, Mixing, Storage)

This is the back half of the production pipeline: turning attributed `CharacterLine`s into a finished, scene‑aware **soundscaped** audiobook page on disk. It spans three repositories (`TtsRepository`, `PageBakeRepository`, `MediaStorageRepository`), the soundscape support repos (`AmbienceLibraryRepository`, `AmbienceRenderRepository`, `SoundscapeInput`), the `TtsSingleton`, and the orchestration methods of `CharacterLinesViewModel`. Synthesis is **selectable per project**: on‑device Android TTS or OpenAI network TTS.

## Responsibilities

- Synthesize each `CharacterLine` to a per‑line `.mp3` using that character's assigned voice (on‑device or OpenAI).
- Render the block's **scene‑aware ambience bus** (beds + scheduled one‑shots) as one page‑length WAV (when soundscape is enabled).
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
| `MediaStorageRepository` | File/folder mgmt + MediaStore publish | `data/repository/MediaStorageRepository.java` |
| `VoicePreferences` / `SoundscapePreferences` | Voice mode + soundscape settings | `util/*.java` |
| `MixingProcessListener` / `TtsUtteranceListener` / `TtsInitListener` | Progress callbacks | `data/listeners/*.java` |

## How it works / data flow

### End‑to‑end

```mermaid
sequenceDiagram
    participant VM as CharacterLinesViewModel
    participant SYN as TTS (on-device | OpenAI)
    participant MS as MediaStorageRepository
    participant REN as AmbienceRenderRepository
    participant BAKE as PageBakeRepository
    VM->>VM: recordAllCharacterLines()  (VoiceMode = ON_DEVICE | OPENAI)
    loop each CharacterLine
        alt clip already cached on disk (non-empty)
            VM->>VM: skip synthesis, count as processed
        else clip missing / invalidated
            VM->>SYN: synthesize(line, getVoiceByCharacterName(char))
            SYN-->>VM: per-line .mp3 written
        end
        VM->>VM: processedUtterances = processedCount.incrementAndGet()
    end
    VM->>VM: bakePageAudio()
    VM->>MS: getMatchingFilesForId(folder, blockId)
    VM->>VM: captureClipDurations() (real per-line timings)
    alt SoundscapePreferences.isEnabled()
        VM->>REN: renderAmbienceForBlock() (scenes -> layers -> ONE page-length WAV)
    else disabled
        VM->>VM: ambience = null
    end
    VM->>BAKE: bakePage(clips, ambienceWav, bakedFile)
    BAKE->>BAKE: per clip decode once -> mix streamed ambience -> AAC-encode once
    BAKE-->>VM: onEnd -> KEEP line clips (synthesis cache)
    VM->>VM: publishPreviewCopy() (canonical page file for the Play preview)
    VM->>MS: moveFileToMusicDirectory(bakedFile)
```

### Synthesis — four selectable modes

`recordAllCharacterLines` reads `VoicePreferences.getVoiceMode(...)` and branches per line; **both modes resolve the character's assigned voice** via `getVoiceByCharacterName` (no more random‑per‑line voices), and both increment an `AtomicInteger` published as `processedUtterances`:

- **ON_DEVICE** — `recordCharacterLine` → `TtsRepository.speakCharacterLine` using the character's on‑device voice (fallback `en-us-x-tpd-network`) via `TtsSingleton.getTts().synthesizeToFile(...)`. `TtsRepository.initTTS` filters voices to the book's `Locale`.
- **OPENAI** — `recordOpenAiVoiceCharacterLine` → `GptApiRepository.getSpeech(line, voice, emotion, …)` against `gpt-4o-mini-tts` (`response_format mp3`). The stored voice is used if it's a valid OpenAI voice, otherwise `VoicePreferences.defaultOpenAiVoice()`; OpenAI voices are gender‑pooled and round‑robined when assigned (see `VoicePreferences`). `CharacterLine.emotion` — the short per‑line performance direction NER emits for **dialogue** lines (always null for Narrator lines) — is sent as the request's `instructions` field, so character speech is acted (emotion/pacing/tone) while narration stays undirected; null/blank emotion omits the field. The response bytes are streamed to `getExternalFilesDir()/<audiobookName>/<fileName>` and the listener fires once.

- **LOCAL_NEURAL** — on-device Supertonic 3 (~99M params, int8, via sherpa-onnx `OfflineTts`) → `LocalTtsRepository.synthesizeToFile` → float samples at 44.1 kHz → `WavWriter.writePcm16Mono` (atomic tmp-then-rename). ONE static single-thread executor owns the engine: every load/generate/release (scene jobs AND character-settings previews) runs on it, which makes the non-thread-safe engine safe and serializes CPU-bound synthesis. Fixed `numSteps = 8` and `seed = 42` (the engine is random per call otherwise). Voices are the 10 presets `st3:F1…F5` / `st3:M1…M5` (`util/SupertonicVoices`, sid = catalog index); a character whose stored voice belongs to another engine gets a STABLE name-hashed gender-pool preset (Narrator → `st3:M5`), shown identically in the voice picker. Language = the speech language mapped to one of 31 ISO-639-1 codes (incl. `bg`). **Emotion is not used:** Supertonic's `<laugh>/<sigh>/<breath>` tags had no audible effect in the Phase-0 device test. The model (~130 MB `.tar.bz2`, SHA-256 pinned) is downloaded from Settings by `SupertonicModelRepository` into `filesDir/tts_models/<bundle>/` (process-wide download state; resumable via HTTP `Range` with automatic retries; own plain OkHttp client, never the GPT client or its key-attaching builders). Picking the engine in Settings without the model shows a toast that Android voices will be used; a hand-pushed bundle under `<external files>/tts_models/` is also accepted (dev). **Per-job fallback:** if the model is missing or the speech language is unsupported, the whole job runs ON_DEVICE (`SceneAudioOrchestrator.effectiveMode`); a model that fails to load aborts the job without a page.
- **KITTEN** — on-device KittenTTS 2 (`:kittentts`: llama.cpp speech LM + ONNX decoder, CPU only) → `KittenTtsRepository.synthesizeToFile` → 24 kHz float samples → `WavWriter.writePcm16Mono`. Same threading contract as LOCAL_NEURAL (ONE static single-thread executor owns the native engine; lazy load, released before the model is deleted and — after a Kitten job — once the orchestrator's queue goes idle, via `runWhenIdle`, so the ~1.9 GB engine isn't held between books; the next job reloads it). Offered only on devices passing `KittenSupport.isDeviceSupported` (arm64 dotprod + i8mm, ≥ 8 GB RAM) — the native library is never loaded before that check. Fixed seed 42, 8 threads. **Expressive input:** the line is rendered as `PerformanceTags.kittenText` = optional `[mood] ` prefix + the sanitized `performance` markup (`<sigh>`-style events, `(((emphasis)))`), or `[mood] ` + the plain translation for translated lines; Narrator lines carry neither. Lines longer than 380 chars are split by `KittenTextChunker` (sentence → clause → space, never inside markup, mood re-prefixed per piece) and joined with 120 ms of silence into ONE clip; each finished piece fires `TtsUtteranceListener.OnUtteranceProgress`, which the orchestrator maps to `touchSynthesis()` so a multi-minute line never trips the 5-min stall timeout. Voices are `kit:<Name>` catalog ids (`util/KittenVoices`; Narrator → `kit:AudiobookNarratorFemale`; other-engine voices map to a stable name-hashed gender-pool voice); the bare name is a file path, so only catalog names matching `[A-Za-z0-9_-]+` reach the engine. Each piece's exact text is logged at debug level (tag `KittenTts`). **English books only** — any other speech language, a missing model or an unsupported device runs the whole job ON_DEVICE (`resolveEffectiveMode`) — without evicting the cached Kitten clips (see the GC live set below); a model that fails to load aborts the job without a page.

Voice mode is chosen in Settings → **Voice engine** (`voice_engine` ListPreference: `system` / `local_neural` / `kitten` / `openai` → `VoicePreferences.VoiceMode = ON_DEVICE | LOCAL_NEURAL | KITTEN | OPENAI`). While `voice_engine` is unset, the legacy `useHighQualityVoices` boolean decides (on → OPENAI); `SettingsFragment` writes the migrated value back once.

### Per-line clip cache — CONTENT-ADDRESSED (Phase 4 of the scene-anchored plan)

The per-line clips are a **persistent synthesis cache**: they survive the page bake, and the scene job skips synthesis for any line whose clip file already exists non-empty. A re-generation therefore only pays (money + latency, in OPENAI mode) for clips whose **key changed**.

The cache is **content-addressed** (`util/AudioFileNames.clipFileName`, JVM-tested): the filename is `clip_<sha256/16B>.mp3` over `voiceMode | resolvedVoice | lang | text | instructions`, where `text`/`instructions` are **exactly what the engine receives** (`SceneAudioOrchestrator.renderFor` → `SpokenInput`; ON_DEVICE/LOCAL_NEURAL: plain spoken text, no instructions — emotion no longer keys their clips; OPENAI: text + `PerformanceTags.openAiInstructions(emotion, performance)`, or the bare `emotion` for translated lines; KITTEN: `PerformanceTags.kittenText(mood, performance, text, translated)`, no instructions). Synthesis and the GC live set both call `renderFor`, so the keys cannot diverge (the voiceMode component comes from `SceneAudioOrchestrator.clipModeKey`: the bare mode name, except LOCAL_NEURAL which appends the model bundle, step count and seed — `LocalTtsRepository.CLIP_KEY` — and KITTEN which appends `KittenTtsRepository.CLIP_KEY` (decoder SHA-256 prefix, seed, thread count, chunk length, inter-piece gap), so changing any of them re-keys that engine's clips; the SAME helper must feed both the synthesis path and the GC live set). Clip files may hold MP3 or WAV bytes under the `.mp3` name — the bake sniffs content — everything that changes what the clip *sounds like* and nothing that doesn't (speaker identity is deliberately excluded: two characters sharing a voice saying the same words share one clip). **Invalidation is automatic by construction** — a voice change, speaker reassignment, text/engine-input edit, speech-language switch, or the on-device/OpenAI mode flip simply yields a different key; nothing purges anything. Stale files become **orphans**, swept by `SceneAudioOrchestrator.gcOrphanClips` before every scene job: the live key set is computed **project-wide and MULTI-LANGUAGE** — per line the original-language key (book lang + the line's own text) plus, for each supported translation target (`bg_BG`, `fr_FR`), the translated key wherever a `lineTranslation` row exists, so every language's clips stay warm across translation toggles; voices/mode resolve as usual (incl. the per-scene Narrator→POV redirect), and the set is built for BOTH the job's effective mode and the user's preferred mode (`gcLiveModes`, JVM-tested) — a job that fell back to ON_DEVICE (Kitten/Supertonic model missing or re-downloading, unsupported language) never evicts the preferred engine's clips; a deliberate engine switch in Settings still orphans the old engine's clips. Content-keyed files outside the set, ALL legacy `textBlock_*_Line_*.mp3` clips, and the obsolete `.voice_mode` marker are deleted; scene pages are never touched. The old coupled purge machinery (`purgeLineClips*`, `sameLines` cache-warm check, `ensureClipCacheMatchesVoiceMode`) is **legacy pending Phase-5 deletion**. The user-facing **Clear audio cache** button (`ProjectSetupFragment`) remains the full manual wipe.

Failure hygiene keeps existence == validity: the OpenAI path writes the body only when `response.isSuccessful()` (an error JSON written to a clip path would poison the cache) and deletes half-written files on mid-write IO errors before reporting `OnError`; the on-device path deletes the partial file on utterance error or stop. The TTS progress listener is engine-global, so `TtsRepository` installs ONE static router and dispatches each callback to the listener registered for that utterance id (ids are unique per request — two scenes can share a content-addressed clip name); replacing the listener per call would hand every in-flight utterance's callbacks to whichever caller registered last. A request the engine refuses to queue fails immediately instead of never calling back.

### The per-scene job chain (`SceneAudioOrchestrator`, Phase 4)

Audio production is orchestrated per SCENE by a process-wide singleton with a small job pool (`SCENE_JOB_PARALLELISM = 2`) — several scenes' network-bound synthesis overlaps, while every ambience render + page bake serializes on one lock (MediaCodec instances are the scarce device resource; the lock also keeps the soundscape-resolution self-heal race-free). **Rate limiting:** OpenAI TTS requests draw from a global fair semaphore (`MAX_CONCURRENT_TTS = 4` in flight across all jobs), and a 429/5xx response releases its permit and retries up to 3 attempts honoring `Retry-After` (exponential 2·2^n s fallback, capped at 30 s) — so batch generation can't stampede the API. The ACTIVELY-running scenes' 0..1 progress is observable (`getSceneProgress`, whole-percent granularity; queued-but-waiting scenes deliberately show nothing) and drives the per-row determinate progress bar on the scene list; `enqueueReadyScenes` pre-filters pages already baked **for the active language** before queueing so finished scenes never re-enter the queue. Chain per scene: **translate (when enabled) → GC orphans → synthesize missing content-addressed clips → render this scene's ambience → `bakePage` → publish**. **Translation (Phase 6, amendment D) lives only here:** each job captures the active target language ONCE (`TranslationPreferences`; null = off). When active and the scene isn't fully translated (`TranslationRepository.isRangeFullyTranslatedSync`), the job's first step is one blocking `GptApiRepository.translateScene` call (glossary carried forward per language, awaited ≤240 s) parsed by `SceneTranslationParser` under the **all-or-nothing** contract — HTTP failure, timeout, or an incomplete parse aborts the job persisting nothing (the translated page never appears, so the auto path naturally retries on the next chunk); success persists the scene's `LineTranslation` rows and merges its `glossary_additions` (first rendering wins). Downstream the job speaks the translation rows (`resolveSpokenText`; a missing row aborts rather than baking a mixed-language page), keys clips on the active lang + spoken text, initializes on-device TTS with the TARGET locale, and bakes to the lang-suffixed page name — original and translated pages coexist on disk. Emotion directions are never translated (model instructions, sent verbatim). Two drivers share the queue, so a scene can never bake twice concurrently: the processing pass auto-enqueues every READY scene after each chunk's tiling and once at end-of-extraction (`enqueueReadyScenes`, gated on `GenerationPreferences.isAutoGenerateAudio`, `force=false` skips already-baked pages; when the jobs would generate their sounds on the phone, this automatic path queues nothing until the genre has settled — `util/SoundGenPolicy`: 3 chunks processed, or extraction finished — and then queues every READY scene at once), and the review screen's Generate button re-bakes explicitly, without that wait (`force=true`; warm clips make post-review re-bakes cheap). Voice resolution applies the **Narrator→POV redirect**: in a first-person scene (`scene.pov_character_name`) narration is spoken in the POV character's voice — resolved dynamically per job, never copied, so changing that character's voice re-keys the narration clips automatically. Clip inputs are collected **in line order by their computed names** (no directory globbing); a line whose synthesis FAILED (terminal error) is skipped, matching the old bake-what-exists behavior. An INCOMPLETE scene is never baked: synthesis gives up only after `SYNTHESIS_STALL_TIMEOUT_SECONDS` (5 min) with no line starting, finishing, being dispatched, or retried in ANY job — measured from the last activity, never from queue time, so a job whose lines wait behind another job's on a slow on-device engine isn't timed out — and a stall or an utterance dropped before finishing (e.g. by a `QUEUE_FLUSH` voice preview) aborts the job without a page, so the next enqueue retries it with the finished clips still cached.

### The single‑pass bake

The job captures each clip's real duration, renders the ambience bus (below), then calls `PageBakeRepository.bakePage(clips, ambienceWav, bakedFile, listener)` on the orchestrator's job thread (the bake is synchronous by contract; the listener fires on that thread).

`bakePage` walks the clips in order: `PcmSupport.decode` (one MediaCodec decode per clip), `PcmSupport.convert` to the bake target (44.1 kHz stereo — mono narration is upmixed, other rates linearly resampled), sums each chunk against the ambience WAV streamed via `WavStreamReader` (narration at FULL loudness; int accumulate + `clampToPcm16` saturation), and feeds the mixed PCM straight into a `MediaCodec` AAC‑LC encoder (128 kbps) draining into a `MediaMuxer` (MP4 container, the block's `generatedAudioPath` name `<projectID>_textBlock_<i>.mp3` — the extension is historical). The page's length is exactly the narration's; a long ambience bus is truncated, a short one padded with silence. On `onEnd` the per‑line clips are **kept** (they are the synthesis cache, see above).

This replaced the old two‑pass `android_audio_mixer` flow (sequential stitch to an intermediate page, then a parallel re‑decode + re‑encode soundscape mix): the page is now encoded once instead of twice, the intermediate page file and its extra decode are gone, and the library's divide‑by‑input‑count behaviour — which halved the narration's amplitude even in the 2‑input mix — is gone with it (the JitPack dependency is removed).

Failure paths (the bake reports through the app's `MixingProcessListener`; `onError(String)` fires instead of `onEnd` and the fragment paints the progress bar `textblock_error`):

- **Self‑input truncation** — constructing the `MediaMuxer` TRUNCATES the output file before any input is read, so a stale copy of an output page matched into the input list would be destroyed and read back as a zero‑byte input. `PageBakeRepository.excludeOutputFile` (pure, JVM‑tested in `PageBakeInputFilterTest`) drops any input at the output's absolute path; `bakePageAudio` applies it for both the canonical preview path and the bake target.
- **Empty input list** — when no line clips exist (e.g. every TTS request failed; error callbacks still advance the processed counter, so the stage fires anyway), both `bakePageAudio` and `bakePage` bail with `onError` before the muxer exists.
- **Undecodable clip / codec stall / write failure** — `bakePage` never throws (it runs on the shared `databaseWriteExecutor`): it deletes the partial output, keeps the line clips for a retry, and reports `onError`.

### Soundscape render & publish

When `SoundscapePreferences.isEnabled()`, `SceneAudioOrchestrator.renderAmbienceForScene` maps THIS scene's resolved `SceneLayer`s to assets (`AmbienceLibraryRepository.resolveBundledFile`, with the idempotent resolution self‑heal when layers are missing but owned assets exist), builds ONE window spanning the whole page (page == scene, so the byte→time mapping is trivially exact) with **closed edges** — `BedSegmentPlanner` therefore fades the beds in and out at the page boundaries (the true cross‑scene crossfade is deferred; see `future-edits.md`) — schedules the one‑shots deterministically, and composes everything into ONE page‑length 44.1 kHz stereo WAV (`AmbienceRenderRepository.renderAmbienceTrack`). That WAV is what the bake streams under the narration; `null` (no layers / nothing audible / render failure) simply means a narration‑only page. When soundscape is disabled the same bake runs with no ambience input.

On success the baked page is copied over the scene's canonical page file (the Play‑button preview, `getGeneratedAudioFile`) and published to `Music/AudiobookCanvas/<audiobookName>` via `MediaStorageRepository.moveFileToMusicDirectory` (`MediaStore`), which deletes the baked temp copy.

**Playback** queues the scene pages in book order: `PlayerViewModel` observes the project's scenes and `PlaybackQueue.buildPlayableScenes` resolves them to existing page files ordered by `start_offset` **in the active language** (translation on = only that language's suffixed pages qualify — a scene whose translated page isn't baked yet is simply not playable, never a cross-language fallback; resume points key on scene ids).

The scene‑aware soundscape replaces the old hardcoded single bundled track (`R.raw.enchanted_duel` at 20%); the three `res/raw/*.wav` cues plus the `MusicTrack` entity remain from that era (schema only — no code path).

### File naming (ONE home: `util/AudioFileNames`)

| Artifact | Pattern | Source |
|----------|---------|--------|
| Per‑line clip (content‑addressed) | `clip_<sha256/16B‑hex>.mp3` over `voiceMode\|voice\|lang\|text\|instructions` (engine input via `renderFor`) | `AudioFileNames.clipFileName` / `isClipFileName` |
| Per‑scene page (derived, never stored) | `<projectId>_scene_<sceneId>.mp3` (original language) / `<projectId>_scene_<sceneId>_<lang>.mp3` (translated, Phase 6 — null/empty lang = unsuffixed) | `AudioFileNames.scenePageFileName` / `isScenePageFileName` |
| Published file | `Music/AudiobookCanvas/<audiobookName>/…` | `MediaStorageRepository.moveFileToMusicDirectory` |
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
- The per‑line clips are a persistent cache whose validity is their existence: never delete them after baking, never write a non‑audio/partial body to a clip path, and pair every DB write that changes what a clip should sound like with the matching `AudiobookRepository.purgeLineClips*` call in the same executor task.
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
