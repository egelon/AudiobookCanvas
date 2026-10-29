# app — Android application module

Local DOX contract (auto-loaded when working under `app/`). Rail: root [CLAUDE.md](../CLAUDE.md). Architecture deep-dives: [docs/architecture/index.md](../docs/architecture/index.md).

## Purpose

The single Android app module (`com.nimbusbg.audiobookcanvas`): imports a book (TXT/EPUB/PDF/DOCX) and turns it into a multi-voice audiobook with optional background music / ambience.

## Ownership

Everything under `app/` except the data layer (own contract, see index below). Bundled ambience under `src/main/assets/ambience/` is produced by [tools/soundscape](../tools/soundscape/CLAUDE.md) — its licensing gate applies.

## Local Contracts

- **All source is Java** (Java 11 level). No Kotlin, despite the applied Kotlin plugin.
- **MVVM:** non-trivial Fragments get an `AndroidViewModel` + matching factory (factories exist for constructor args like `projectId`/`sceneId`). ViewModels own repositories and orchestrate async work.
- **Scene-anchored review + audio (Phases 3–5, 2026-07-04 plan):** the review AND audio unit is the SCENE — `TextPreparationFragment` lists scenes (readiness derived via `util/SceneReadiness`; navigation passes `sceneID`), `CharacterLinesFragment` loads lines by byte-span overlap, stores the review decision on `scene.state` (`REVIEWED`), and drives per-scene generation via the shared `SceneAudioOrchestrator` job chain (auto mode: `GenerationPreferences`; the player queues scene pages by `start_offset`; in first-person books the Narrator's voice picker locks — narration follows each scene's POV character). The old block-keyed record/bake machinery, purge coupling, `TextBlockAdapter`, and `MusicTrack` were DELETED in Phase 5 — do not resurrect block-keyed audio.
- **Async:** repository-owned `ExecutorService` + listener interfaces → `LiveData.postValue`. No RxJava/coroutines — match this pattern.
- **Language drives everything:** the detected ISO code (e.g. `en_US`, `bg_BG`) selects dialogue chars for chunking and the TTS locale filter; stored on `AudiobookData`.
- **Secrets:** the OpenAI key comes from `SharedPreferences` (`openai_API_key`) via Settings — never hardcode or log keys. Endpoints live in `res/values/strings.xml`.
- **Validated-key gate:** project creation (the project list + FAB in `ProjectListFragment`) unlocks only when the CURRENT key has passed Settings' "Validate API key" check (`SettingsViewModel` → `GptApiRepository.validateApiKey`, `GET /v1/models`). `util/ApiKeyPreferences` owns this: validation is stored as a SHA-256 of the key that passed (never a bare boolean), so editing the key re-locks automatically; only 2xx validates, only 401 invalidates, anything else (429/5xx/network) is "could not verify" and changes nothing. A non-empty key alone never unlocks.
- **Audio file naming lives in ONE place** — `util/AudioFileNames` (Phase 4): per-line clips are content-addressed (`clip_<hash(voiceMode|voice|lang|text|emotion)>.mp3` — invalidation by key change + orphan GC, no coupled purges) and scene pages are derived (`<projectId>_scene_<sceneId>.mp3`, never stored; translated pages carry a lang suffix — `<projectId>_scene_<sceneId>_<lang>.mp3`, null/empty lang = the original unsuffixed name, Phase 6). Don't hand-build names anywhere else. `util/PlaybackQueue` resolves pages per language the same way — when translation is active the queue holds ONLY that language's pages, no cross-language fallback.
- **Playback vs. bake:** Media3 (ExoPlayer/MediaSession) is for PLAYBACK only — `services/PlaybackService` + `views/PlayerFragment`; the bake pipeline stays platform `MediaCodec`/`MediaMuxer`. Player resume points live in `util/PlaybackPositionStore` (SharedPreferences, not Room). Notification ids are app-global: `ProcessingService` owns 1001, `PlaybackService` owns 2001.
- AGP must stay ≥ 8.6.0 (`compileSdk 35` + navigation/lifecycle floor).

## Work Guidance

- UI uses the Material 3 Expressive "Bookcloth" theme tokens (color/type/shape/spacing) — no ad-hoc values. Per-project colour comes only from `util/BookCloth`, per-character colour only from `util/CastColor`; status pills use the `status_*_container`/`_on_container` pairs. Details: [presentation-layer.md § Design system](../docs/architecture/presentation-layer.md).
- **Responsive contract (foldables/tablets):** structure is driven by width qualifiers only (`-w600dp` medium, `-w840dp` expanded; never `sw`, never device-model checks). Card lists take `@integer/list_columns` via `GridLayoutManager`; form/reading screens cap at `@dimen/content_max_width`; alternate `layout-w*dp/` files must keep the base layout's view ids AND types (shared ViewBinding). Details: [presentation-layer.md § Responsive layout](../docs/architecture/presentation-layer.md).
- Views are not state: never read a TextView back as data (show `util/UriDisplayName` names; keep the URI in the ViewModel/field).

## Verification

- Fast check: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:compileDebugJavaWithJavac --console=plain`
- Unit tests: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --console=plain`

## Child DOX Index

- [data/](src/main/java/com/nimbusbg/audiobookcanvas/data/CLAUDE.md) — the data layer: repositories, Room, OpenAI POJOs, scene/soundscape analysis
