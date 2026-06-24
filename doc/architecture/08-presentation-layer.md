# 08 — Presentation Layer (MVVM, Navigation, Views)

The UI is a **single-Activity** app: `MainActivity` hosts a `NavHostFragment`, and every screen is a `Fragment` swapped via the Navigation component. ViewModels (`AndroidViewModel`) hold `LiveData` and orchestrate repositories; Fragments observe and render. The threading/lifecycle rules these screens follow are in **[10-concurrency-and-lifecycle.md](10-concurrency-and-lifecycle.md)**.

## Host & navigation

### `MainActivity`
Pure navigation container (no ViewModel). Sets up `ActivityMainBinding`, the `NavController` from `R.id.nav_host_fragment`, an `AppBarConfiguration`, and the action bar via `NavigationUI`. Handles up/back navigation.

### `nav_graph.xml`
Start destination `ProjectListFragment`. The graph encodes two journeys — **create a new audiobook** and **open/continue an existing one**:

```
ProjectListFragment ──actionProjectAdded──▶ NewProjectFragment
   │                                            └actionStartProcessing─▶ TextChunkingFragment
   │                                                                        └actionTextChunked─▶ TextPreparationFragment
   │                                                                              └actionProcessedTextBlockSelected─▶ CharacterLinesFragment
   ├─actionProjectSelected─▶ ProjectSetupFragment
   │                            ├actionChangeCharacterVoices─▶ CharacterSettingsFragment
   │                            ├actionContinueProcessing────▶ TextChunkingFragment / TextPreparationFragment
   │                            └actionBackToProjectList─────▶ ProjectListFragment
   ├─(menu)─▶ SettingsFragment
   └─(menu)─▶ AboutFragment
```

Arguments (`projectID`, `textblockID`, file URIs, `isNewProject`) are passed as `Bundle` extras and read in `onViewCreated`.

## ViewModel scoping (important nuance)

There are two scoping strategies, chosen deliberately for state survival:
- **Nav-graph-scoped** (survive fragment recreation across the flow): `ProcessTextFileViewModel`, `CharacterSettingsViewModel`, `ProjectWithMetadataViewModel` — obtained via the `R.id.nav_graph` `ViewModelStoreOwner`. Because they outlive a single Fragment view, their cleanup (cancelling GPT requests, destroying TTS) happens in `onCleared()`, **not** the Fragment's `onDestroyView()`.
- **Fragment-scoped** (state for one task): `CharacterLinesViewModel`, `TextChunkingViewModel`.

Every ViewModel that needs constructor arguments has a matching `ViewModelProvider.Factory` in `viewmodelfactories/`.

## ViewModels

| ViewModel | Ctor args | Key repositories | Exposes / does |
|---|---|---|---|
| `ProjectWithMetadataViewModel` | `Application` | `AudiobookRepository` | `LiveData<List<ProjectWithMetadata>>` of all projects; holds an in-memory `newProject` being edited; `insertNewProject`, `updateProjectWithMetadata`, `deleteProjectWithMetadataById`; `hasApiKey()` (gates the project list); device/OS info helpers. |
| `TextChunkingViewModel` | `Application, projId, textFileUri` | `AudiobookRepository`, `TextFileRepository`, `GptApiRepository` | One-shot `getTextFileLanguage()` → detect language → set dialogue chars → chunk → insert `TextBlock`s. `cleanupProject()` deletes the project if the user backs out before blocks are saved (called from `onCleared`). Guards: `chunkingStarted`, `navigatedToProcessing`. |
| `ProcessTextFileViewModel` | `Application, projId` | `AudiobookRepository`, `TextFileRepository`, `GptApiRepository`, `TtsRepository` | `LiveData<ProjectWithTextBlocks>`; `fetchCharactersForUnprocessedTextBlocks()` runs NER on `NOT_REQUESTED` blocks, `retryErrorTextBlocks()` on `ERROR` blocks; parses GPT responses into `CharacterLine`/`StoryCharacter` (adds a `Narrator`); `stopCharacterRequests()`. Cancels queued requests in `onCleared`. |
| `CharacterLinesViewModel` | `Application, textblockId, projectId` | `AudiobookRepository`, `TtsRepository`, `MediaStorageRepository`, `AudioMixingRepository`, `GptApiRepository`, `ElevenlabsApiRepository` | `LiveData` for the block + its lines + project metadata; `MutableLiveData` for `ttsInitStatus`, `processedUtterances`, `wavFilesStitched`. Drives synthesis → `combineVoices()` (stitch) → `addBackgroundMusic()`; `updateCharacter`; marks block `REVIEWED`. Guards: `combineVoicesStarted`, `backgroundMusicStarted`. |
| `CharacterSettingsViewModel` | `Application, projectId` | `AudiobookRepository`, `TtsRepository`, `GptApiRepository`, `MediaStorageRepository` | `LiveData<MetadataWithCharacters>`; per-character voice assignment (`updateCharacterVoice`), voice previews (`playVoiceSampleForVoice`, `requestOnlineVoiceSampleText`), `getExtendedEnglishVoices()`. Destroys TTS in `onCleared`. |

## Fragments (roles in the flow)

- **`ProjectListFragment`** — home screen. Observes all projects into `ProjectAdapter` (RecyclerView). If `hasApiKey()` is false, hides the list/FAB and shows the "add API key" prompt + tutorial arrow. FAB → new project; item click → project setup. Menu: Settings, About.
- **`NewProjectFragment`** — collect project name/book/author/description and pick a `text/*` file via `ActivityResultLauncher`. Text watchers push edits into the ViewModel's in-memory `newProject`. On "process", inserts the project and navigates to chunking with the new id.
- **`TextChunkingFragment`** — a loading screen that runs language detection + chunking. Observes the project's text blocks; once inserted, navigates onward (guarded against double-navigation). Back press calls `cleanupProject()` to discard an unfinished project.
- **`TextPreparationFragment`** — lists all `TextBlock`s via `TextBlockAdapter`, color-coded by `BlockState`. Buttons enqueue NER, retry errors, or stop. Only becomes interactive once TTS is ready (observer registered once via a guard). A reviewed/not-reviewed block click opens its lines.
- **`CharacterLinesFragment`** — the per-block editor. Dynamically inflates a `character_line_item` (a speaker `Spinner` + the line text) for each `CharacterLine`; spinner changes call `updateCharacter`. "Generate audio" drives the synthesis→stitch→background-music pipeline, observing `processedUtterances` and `wavFilesStitched` to advance a 0–10000 progress bar.
- **`CharacterSettingsFragment`** — per-project cast voice config. Inflates a `character_settings_item` (voice `Spinner`, name with gender-colored background, play-sample button) per `StoryCharacter`. Maps internal voice codes to friendly names.
- **`ProjectSetupFragment`** — view/edit an existing project's metadata and read-only stats (version, % complete, timestamps, device). Buttons branch to voice settings, continue processing, or open the finished audiobook. Save/Delete via the options menu (change-detected updates; rotation-safe async delete).
- **`SettingsFragment`** (`PreferenceFragmentCompat`, `R.xml.root_preferences`) — app settings incl. the OpenAI API key. **`AboutFragment`** — static info.

## Adapters & view state
- **`ProjectAdapter`** binds `List<ProjectWithMetadata>` to `project_item`, with a colored telltale (green = completed, blue = new, red = in-progress) and an `OnProjectClickListener`.
- **`TextBlockAdapter`** binds `List<TextBlock>` (from `ProjectWithTextBlocks`) to `text_block_item`, mapping each `BlockState` to a status string + color (see [03](03-data-model.md)).
- **`CharacterLinesViewState`** (`ui_state/`) is a defined-but-unwired holder (`storyCharacterNames`, `textLines`, `characterLines`) — likely intended for future state preservation.

> Note: the per-line and per-character item rows in `CharacterLinesFragment` / `CharacterSettingsFragment` are inflated and bound **manually** into a `LinearLayout`, not through a RecyclerView adapter.
