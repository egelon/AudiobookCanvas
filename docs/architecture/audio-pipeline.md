# Audio Pipeline (TTS, Mixing, Storage)

This is the back half of the production pipeline: turning attributed `CharacterLine`s into a finished, scene‑aware **soundscaped** audiobook page on disk. It spans three repositories (`TtsRepository`, `AudioMixingRepository`, `MediaStorageRepository`), the soundscape support repos (`AmbienceLibraryRepository`, `SoundscapeInput`), the `TtsSingleton`, and the orchestration methods of `CharacterLinesViewModel`. Synthesis is **selectable per project**: on‑device Android TTS or OpenAI network TTS.

## Responsibilities

- Synthesize each `CharacterLine` to a per‑line `.mp3` using that character's assigned voice (on‑device or OpenAI).
- Stitch a block's per‑line clips into one sequential "page" file.
- Optionally bake a **scene‑aware soundscape** (ambience beds + scheduled one‑shots) under the narration.
- Manage the on‑disk layout and publish the finished file to the device Music directory.

## Key types & files

| Type | Role | Path |
|------|------|------|
| `CharacterLinesViewModel` | Orchestrates record → stitch → soundscape → publish | `viewmodels/CharacterLinesViewModel.java` |
| `TtsRepository` | On‑device `TextToSpeech` synthesis + voice filtering | `data/repository/TtsRepository.java` |
| `TtsSingleton` | Shared `TextToSpeech` engine | `data/singletons/TtsSingleton.java` |
| `GptApiRepository.getSpeech` | OpenAI `gpt-4o-mini-tts` synthesis | `data/repository/GptApiRepository.java` |
| `AudioMixingRepository` | `android_audio_mixer` wrapper (stitch / soundscape mix) | `data/repository/AudioMixingRepository.java` |
| `AmbienceLibraryRepository` | Resolves bundled ambience assets to files | `data/repository/AmbienceLibraryRepository.java` |
| `SoundscapeInput` | One placed bed/one‑shot for the mix | `data/repository/SoundscapeInput.java` |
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
    participant MIX as AudioMixingRepository
    VM->>VM: recordAllCharacterLines()  (VoiceMode = ON_DEVICE | OPENAI)
    loop each CharacterLine
        VM->>SYN: synthesize(line, getVoiceByCharacterName(char))
        SYN-->>VM: per-line .mp3 written
        VM->>VM: processedUtterances = processedCount.incrementAndGet()
    end
    VM->>VM: combineVoices()
    VM->>MS: getMatchingFilesForId(folder, blockId)
    VM->>MIX: stitchAudioFiles(files, page) [SEQUENTIAL]
    MIX-->>VM: onEnd -> delete line files, wavFilesStitched=true
    VM->>VM: addBackgroundMusic()  (soundscape entry point)
    alt SoundscapePreferences.isEnabled()
        VM->>VM: buildSoundscapeInputs() (scenes -> layers -> placed inputs)
        VM->>MIX: mixSoundscape(page, out, inputs) [PARALLEL]
    else disabled
        VM->>VM: export stitched narration as-is
    end
    MIX-->>VM: onEnd -> moveFileToMusicDirectory()
```

### Synthesis — two selectable modes

`recordAllCharacterLines` reads `VoicePreferences.getVoiceMode(...)` and branches per line; **both modes resolve the character's assigned voice** via `getVoiceByCharacterName` (no more random‑per‑line voices), and both increment an `AtomicInteger` published as `processedUtterances`:

- **ON_DEVICE** — `recordCharacterLine` → `TtsRepository.speakCharacterLine` using the character's on‑device voice (fallback `en-us-x-tpd-network`) via `TtsSingleton.getTts().synthesizeToFile(...)`. `TtsRepository.initTTS` filters voices to the book's `Locale`.
- **OPENAI** — `recordOpenAiVoiceCharacterLine` → `GptApiRepository.getSpeech(line, voice, …)` against `gpt-4o-mini-tts` (`response_format mp3`). The stored voice is used if it's a valid OpenAI voice, otherwise `VoicePreferences.defaultOpenAiVoice()`; OpenAI voices are gender‑pooled and round‑robined when assigned (see `VoicePreferences`). The response bytes are streamed to `getExternalFilesDir()/<audiobookName>/<fileName>` and the listener fires once.

Voice mode is chosen in settings (`VoicePreferences.VoiceMode = ON_DEVICE | OPENAI`, keyed off the "use HQ" switch).

### Stitching

`combineVoices` (guarded by `combineVoicesStarted` against rotation re‑entry) gathers the block's per‑line clips via `MediaStorageRepository.getMatchingFilesForId(folder, blockId)` (sorted by the number embedded in the name) and calls `AudioMixingRepository.stitchAudioFiles` — sequential concatenation via the mixer's `processAsync()`. On `onEnd` the per‑line files are deleted, `wavFilesStitched` is set, and the mixer is released. The output filename is the block's `generatedAudioPath` (`<projectID>_textBlock_<i>.mp3`).

Two failure paths are guarded explicitly (the stitch path reports through the app's `MixingProcessListener`, whose `onError(String)` fires instead of `onEnd` — the fragment paints the progress bar `textblock_error` rather than the pipeline hanging on a never-set `wavFilesStitched`):

- **Self‑input truncation** — constructing `AudioMixer(outputPath)` opens a `MediaMuxer` that TRUNCATES the output file before any input is read, so a stale copy of the output page matched into the input list (a re‑bake into the same folder) would be destroyed and then fail `MediaExtractor.setDataSource`. `AudioMixingRepository.excludeOutputFile` (pure, JVM‑tested in `StitchInputFilterTest`) drops any input at the output's absolute path; `combineVoices` applies it too so the post‑stitch `deleteFiles` can never delete the fresh output.
- **Empty input list** — when no line clips exist (e.g. every TTS request failed; error callbacks still advance the processed counter, so the stage fires anyway), `combineVoices` bails with `onError` before touching the executor, and `stitchAudioFiles` independently refuses to construct the mixer (starting it with zero inputs throws an unchecked `UnsupportedOperationException`, which on `databaseWriteExecutor` would kill the process). `stitchAudioFiles` also catches `RuntimeException` around mixer setup/start for the same reason. On error the per‑line clips are kept for a retry.

### Soundscape baking & publish

`addBackgroundMusic` is the publish entry point and is gated on `SoundscapePreferences.isEnabled()`:

- **Enabled** → `buildSoundscapeInputs` (on the DB write executor) loads the scenes overlapping this block (`SceneDao.getScenesOverlapping`), selects ambience layers for each scene's mood/intensity (`SoundscapeSelector`, dedup‑aware), resolves each chosen `AmbienceAsset` to a playable file (`AmbienceLibraryRepository.resolveBundledFile`), and computes per‑scene time windows + deterministic one‑shot firing times (the timeline/scheduler helpers) into a `List<SoundscapeInput>`. `AudioMixingRepository.mixSoundscape(page, out, inputs)` then mixes the narration at full volume with the beds and one‑shots in **parallel**.
- **Disabled** → the stitched narration is exported unchanged.

Either way the result is published to `Music/AudiobookCanvas/<audiobookName>` via `MediaStorageRepository.moveFileToMusicDirectory` (`MediaStore`).

This replaces the old hardcoded single bundled track (`R.raw.enchanted_duel` at 20%). A **legacy** `AudioMixingRepository.addBackgroundMusic(page, music, volume, …)` still exists for the single‑track path, and the three `res/raw/*.wav` cues plus the `MusicTrack` entity remain from that era.

### File naming (deterministic)

| Artifact | Pattern | Source |
|----------|---------|--------|
| Per‑line clip | `textBlock_<blockId>_Line_<index>.mp3` | `TextBlock.getLineAudioPath` |
| Per‑block page | `<projectID>_textBlock_<i>.mp3` | `AudiobookRepository.insertTextBlocks` |
| Published file | `Music/AudiobookCanvas/<audiobookName>/…` | `MediaStorageRepository.moveFileToMusicDirectory` |

### Bundled ambience library

The soundscape draws on a CC0 ambience library under `app/src/main/assets/ambience/` — `manifest.json` (V‑A coordinates, `category` BED/ONESHOT/MUSIC, `intensity_level`, license/provenance) plus `bed/` (looping ambience, ~17 MB) and `oneshot/` (short events). `AmbienceLibraryRepository` seeds the catalog into the `ambienceAsset` table on first run (CC0‑only) and resolves assets to cached files at mix time. See [Repository Layer](repository-layer.md) and `docs/soundscape-implementation/AMBIENCE_MANIFEST.md`.

## Conventions & patterns

- Synthesize to per‑line files, then stitch by globbing the block id; never assume an in‑memory list survives the async hops.
- Mixing is async (`processAsync`). The stitch path reports through the app's `MixingProcessListener` (`onProgress`/`onEnd`/`onError` — exactly one of `onEnd`/`onError` fires per job); the soundscape/publish mixes still take the library's `AudioMixer.ProcessingListener`, bridged to `MixingProcessListener` in the ViewModel.
- Never feed the mixer an input at its own output path (constructing `AudioMixer` truncates the output — use `AudioMixingRepository.excludeOutputFile`) and never start it with zero inputs (unchecked throw).
- `TtsSingleton.getTts()` throws if the engine isn't initialised — gate on‑device synthesis on `TtsInitListener` success.
- Resolve a character's voice consistently via `getVoiceByCharacterName`; never pick a fresh voice per line.
- Soundscape layer selection, timeline mapping, and one‑shot scheduling stay in pure helpers; the repository only does IO/mixing around them.

## Interactions / dependencies

- Consumes OpenAI TTS from the [Network Layer](network-layer.md) (`getSpeech`, `gpt-4o-mini-tts`).
- Reads `CharacterLine`s, `TextBlock` state, and `Scene`/`SceneLayer`/`AmbienceAsset` rows from [Data Persistence](data-persistence.md).
- Driven by `CharacterLinesViewModel` — see [ViewModel Layer](viewmodel-layer.md).
- `android_audio_mixer` is a JitPack dependency — see [Build, Config & Tooling](build-and-tooling.md).

## Gotchas & tech debt

- **Soundscape mixing is "v1"**: mixer‑wide looping only (no per‑input loop control), so a one‑shot can repeat when the bed loops; no crossfades, no per‑input end times, and no dynamic ducking of ambience under speech. Missing asset files are skipped gracefully. These are documented follow‑ups from the soundscape task‑16 handoff.
- **`addBackgroundMusic` legacy path** is retained alongside `mixSoundscape`; the `MusicTrack` entity / `TextBlock.background_track_*` columns and the `res/raw/*.wav` cues are now superseded by the `AmbienceAsset` model.
- **`TtsRepository.ttsOperationExecutor` (single‑thread pool) is declared but unused** — synthesis runs on the TTS engine's own callback threads.
- `getMatchingFilesForId` matches/orders by digits embedded in the filename — fragile if other files in the folder share those digits.
- The orchestration reads `LiveData.getValue()` synchronously (e.g. `currentTextBlockWithData.getValue()`), assuming the Fragment already populated it — see [Concurrency & Async Model](concurrency-and-async.md).
- The bundled ambience adds ~17 MB to the APK and ships under an asserted (not independently verified) CC0 license — see [Build, Config & Tooling](build-and-tooling.md).

## Related docs

- [ViewModel Layer](viewmodel-layer.md)
- [Network Layer (OpenAI)](network-layer.md)
- [Data Persistence (Room)](data-persistence.md)
- [Repository Layer](repository-layer.md)
- [Concurrency & Async Model](concurrency-and-async.md)
</content>
