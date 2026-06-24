# 07 — Text-to-Speech & Audio Pipeline

Producing the final audiobook is a three-stage audio pipeline: **synthesize each line → stitch lines into a book track → (optionally) mix in background music → publish**. This file covers the speech-synthesis options, the mixing library wrapper, and file/storage conventions. The repositories involved are detailed in **[05-repository-layer.md](05-repository-layer.md)**.

## Three interchangeable TTS paths

A line of dialogue can be voiced by any of three engines; the choice is a user preference (network voice provider) plus a high-quality-voices toggle:

1. **On-device Android `TextToSpeech`** — via `TtsRepository` + `TtsSingleton`. Free, offline, synthesizes straight to a file. Voice quality/locale depends on the device's TTS engine.
2. **OpenAI TTS** (`tts-1`) — via `GptApiRepository.getSpeech(...)`.
3. **ElevenLabs TTS** — via `ElevenlabsApiRepository.getSpeech(...)`, the highest-quality networked option, with per-voice stability/similarity settings.

### `TtsSingleton`
Wraps a single shared Android `TextToSpeech` instance with an `isTtsInitialised` flag.
- `initTTS(TtsInitListener)` — async init; `OnInitSuccess` sets the flag, `OnInitFailure` clears it.
- `getTts()` — returns the engine, throwing `IllegalStateException` if not initialized.
- Voice selection helpers: `getVoicesForCurrentLocale()`, `getVoicesForLocale(locale, quality, isNetworkRequired)`, and `getExtendedHQVoicesForEnglish(isNetworkRequired)` (aggregates HQ voices across US/UK/Canada/generic English).

### `TtsRepository`
The feature-level API over `TtsSingleton` (see [05](05-repository-layer.md)): `initTTS(isoLocale, …)`, `speakCharacterLine(... TtsUtteranceListener)` (synthesize to file, utterance id `utterance_{fileName}`), `playVoiceSample(...)` (preview to speaker), `getExtendedLocaleVoiceNames()`, `getRandomVoiceName()`, `destroyTTS()`.

## Stitching & mixing — `AudioMixingRepository`
Wraps the third-party `android_audio_mixer` (`zeroonezero`) library. All operations are asynchronous (`processAsync()`), reporting through `AudioMixer.ProcessingListener`.

- **Stitch (sequential):** `stitchAudioFiles(outputPath, orderedInputs, output, listener)` concatenates the per-line audio files in order using `MixingType.SEQUENTIAL`, inheriting bitrate/sample-rate from the first input and emitting stereo.
- **Background music (parallel):** `addBackgroundMusic(bookAudio, musicTrack, output, volume, listener)` overlays a `MusicTrack` under the narration using `MixingType.PARALLEL`; `mapVolume(0..100)` → `0.0..1.0` float gain.

The ViewModel drives these two stages back-to-back: stitch completes → start background-music mix → mark the block `REVIEWED`. Both stages are protected by one-shot guards against rotation re-entry (see [10](10-concurrency-and-lifecycle.md)).

## File & storage conventions — `MediaStorageRepository`
- Working files live under `context.getExternalFilesDir(...)`, organized into per-project subfolders (`makeFolderInAppStorage`, `createChild`).
- **Per-line filenames** are derived deterministically from the block id and line index: `TextBlock.getLineAudioPath(i)` → `textBlock_{id}_Line_{i}.mp3`. Block-level generated audio is named `{projectID}_textBlock_{index}.mp3`.
- **Ordering for stitching:** `getMatchingFilesForId(dir, projectId, fileType)` gathers a project's audio files and sorts them by the trailing numeric index (`extractNumber`), guaranteeing lines are concatenated in reading order regardless of filesystem listing order.
- **Publishing the result:** `moveFileToMusicDirectory(file, displayName)` inserts the finished audiobook into the shared MediaStore `Music/` collection (MIME `audio/*`) via `ContentResolver`, then deletes the working copy. `copyResourceToFile(rawResId, name)` stages bundled assets (e.g. sample/background tracks) into app storage.

## Format notes
- On-device TTS and the stitched/mixed output are WAV/PCM-oriented; OpenAI/ElevenLabs return compressed audio (mp3-style) — naming uses `.mp3`. There is no explicit transcoding step in the codebase; the mixer infers format from the source files, so be careful mixing inputs of differing encodings.
- Channel count is hardcoded to stereo (2) in the mixer setup.

See the end-to-end sequence in **[09-processing-pipeline.md](09-processing-pipeline.md)**.
