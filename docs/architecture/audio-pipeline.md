# Audio Pipeline (TTS, Mixing, Storage)

This is the back half of the production pipeline: turning attributed `CharacterLine`s into a finished, optionally music‑backed audiobook page on disk. It spans three repositories (`TtsRepository`, `AudioMixingRepository`, `MediaStorageRepository`), the `TtsSingleton`, and the orchestration methods of `CharacterLinesViewModel`. **The active synthesis path is OpenAI network TTS**; the on‑device `TextToSpeech` path exists but is currently commented out.

## Responsibilities

- Synthesize each `CharacterLine` to a per‑line `.wav` (network TTS today; on‑device path retained).
- Stitch a block's per‑line WAVs into one sequential "page" file.
- Optionally mix a looping background track into the page.
- Manage the on‑disk layout and publish the finished file to the device Music directory.

## Key types & files

| Type | Role | Path |
|------|------|------|
| `CharacterLinesViewModel` | Orchestrates record → stitch → music → publish | `viewmodels/CharacterLinesViewModel.java` |
| `TtsRepository` | On‑device `TextToSpeech` synthesis + voice filtering | `data/repository/TtsRepository.java` |
| `TtsSingleton` | Shared `TextToSpeech` engine | `data/singletons/TtsSingleton.java` |
| `AudioMixingRepository` | `android_audio_mixer` wrapper (stitch/mix) | `data/repository/AudioMixingRepository.java` |
| `MediaStorageRepository` | File/folder mgmt + MediaStore publish | `data/repository/MediaStorageRepository.java` |
| `GptApiRepository.getSpeech` | OpenAI `tts-1` synthesis (active) | `data/repository/GptApiRepository.java` |
| `MixingProcessListener` / `TtsUtteranceListener` / `TtsInitListener` | Progress callbacks | `data/listeners/*.java` |

## How it works / data flow

### End‑to‑end

```mermaid
sequenceDiagram
    participant VM as CharacterLinesViewModel
    participant GR as GptApiRepository
    participant API as OpenAI tts-1
    participant MS as MediaStorageRepository
    participant MIX as AudioMixingRepository
    VM->>VM: recordAllCharacterLines()
    loop each CharacterLine
        VM->>GR: getSpeech(line, randomVoice, fileName)
        GR->>API: POST speech
        API-->>VM: wav bytes -> write per-line .wav
        VM->>VM: processedUtterances++
    end
    VM->>VM: combineVoices()
    VM->>MS: getMatchingFilesForId(folder, blockId, ".wav")
    VM->>MIX: stitchWavFiles(files, outputFile) [SEQUENTIAL]
    MIX-->>VM: onEnd -> delete line files, wavFilesStitched=true
    VM->>VM: addBackgroundMusic()
    VM->>MIX: addBackgroundMusic(page, enchanted_duel, vol=20) [PARALLEL, looping]
    MIX-->>VM: onEnd -> moveFileToMusicDirectory()
```

### Synthesis (active: network)

`recordAllCharacterLines` iterates the current block's `characterLines` and calls `recordNetworkVoiceCharacterLine` for each. That method derives the per‑line filename from `TextBlock.getLineAudioPath(startIndex)` → `textBlock_<blockId>_Line_<index>.wav`, **picks a random voice** from `{alloy, echo, fable, onyx, nova, shimmer}`, calls `gptApiRepository.getSpeech(line, voice, fileName, …)`, and streams the response bytes to `getExternalFilesDir()/<audiobookName>/<fileName>`. `processedUtterances` (a `MutableLiveData<Integer>`) is incremented per callback so the Fragment can show progress.

### Synthesis (inactive: on‑device)

`recordCharacterLine` → `TtsRepository.speakCharacterLine` uses the **character's assigned voice** (`getVoiceByCharacterName`, default `en-us-x-tpd-network`) and `TtsSingleton.getTts().synthesizeToFile(...)` with rate/pitch `1.0`. `TtsRepository.initTTS` splits the ISO code into a `Locale` and caches `TtsSingleton.getVoicesForLocale(locale, Voice.QUALITY_HIGH, false)` — i.e. high‑quality, non‑network voices for the book's language. This whole branch is commented out inside `recordAllCharacterLines`.

### Stitching

`combineVoices` builds the temp folder (named after the audiobook), gathers the block's per‑line WAVs via `MediaStorageRepository.getMatchingFilesForId(folder, blockId, ".wav")` (filtered by filename containing the id, sorted by the number embedded in the name), and calls `AudioMixingRepository.stitchWavFiles`. The mixer copies bit‑rate/sample‑rate from the first file, forces **stereo** and `MixingType.SEQUENTIAL`, then `processAsync()`. On `onEnd` the per‑line files are deleted, `wavFilesStitched` is set, and the mixer is released. The output filename is the block's `generatedAudioPath` (`<projectID>_textBlock_<i>.wav`).

### Background music & publish

`addBackgroundMusic` copies the bundled `R.raw.enchanted_duel` to a file, then calls `AudioMixingRepository.addBackgroundMusic(page, mergedAudio, music, backgroundVolume = 20, …)`: book audio at volume `1.0`, background at `mapVolume(20) = 0.2`, `setLoopingEnabled(true)`, `MixingType.PARALLEL`. The result is written to `<page>_bgAudio.wav`, and on completion `MediaStorageRepository.moveFileToMusicDirectory` publishes it to `Music/AudiobookCanvas/<audiobookName>` via `MediaStore` (MIME `audio/x-wav`) and deletes the temp original.

### File naming (deterministic)

| Artifact | Pattern | Source |
|----------|---------|--------|
| Per‑line WAV | `textBlock_<blockId>_Line_<index>.wav` | `TextBlock.getLineAudioPath` |
| Per‑block page | `<projectID>_textBlock_<i>.wav` | `AudiobookRepository.insertTextBlocks` |
| Page + music | `<page>_bgAudio.wav` | `CharacterLinesViewModel.appendToFileFilename` |

## Conventions & patterns

- Synthesize to per‑line files, then stitch by globbing the block id; never assume an in‑memory list survives the async hops.
- Mixing is async (`processAsync`) and reports through `AudioMixer.ProcessingListener`, bridged to the app's `MixingProcessListener`.
- `TtsSingleton.getTts()` throws if the engine isn't initialised — always gate synthesis on `TtsInitListener` success.

## Interactions / dependencies

- Consumes OpenAI TTS from the [Network Layer](network-layer.md) (`getSpeech`, `tts-1`).
- Reads `CharacterLine`s / `TextBlock` state from [Data Persistence](data-persistence.md) via `AudiobookRepository`.
- Driven by `CharacterLinesViewModel` — see [ViewModel Layer](viewmodel-layer.md).
- `android_audio_mixer` is a JitPack dependency — see [Build, Config & Tooling](build-and-tooling.md).

## Gotchas & tech debt

- **Random voice per line (active path)**: `recordNetworkVoiceCharacterLine` ignores the per‑character voice assignment and picks a random OpenAI voice for *every line*, so a character's voice is not consistent across the audiobook. The consistent path (`getVoiceByCharacterName`) is only used by the commented‑out on‑device branch.
- **`listener.OnResponse(...)` is called twice** inside `recordNetworkVoiceCharacterLine` (once before and once after writing the file), so `processedUtterances` is double‑counted.
- **Background music is hardcoded**: `R.raw.enchanted_duel` at volume `20`. The `MusicTrack` entity and `TextBlock.background_track_id`/`background_track_volume` (default 50) are **not consulted** by the active path; the other bundled tracks (`enchanted_forest.wav`, `symphony_of_shadows.wav`) are unused.
- In `addBackgroundMusic`, the `MixingProcessListener.onProgress`/`onEnd` forwarding is commented out and the mixer is **not released** after mixing music (`audioMixingRepository.Release()` is commented).
- **`TtsRepository.ttsOperationExecutor` (a single‑thread pool) is declared but never used** — `speakCharacterLine` calls `synthesizeToFile` directly.
- `getMatchingFilesForId` matches on `name.contains(id)` and orders by `extractNumber` (all digits concatenated) — fragile if other files in the folder contain the same digits.
- The orchestration reads `LiveData.getValue()` synchronously (e.g. `currentTextBlockWithData.getValue()`), assuming the Fragment already populated it — see [Concurrency & Async Model](concurrency-and-async.md).

## Related docs

- [ViewModel Layer](viewmodel-layer.md)
- [Network Layer (OpenAI)](network-layer.md)
- [Data Persistence (Room)](data-persistence.md)
- [Concurrency & Async Model](concurrency-and-async.md)
