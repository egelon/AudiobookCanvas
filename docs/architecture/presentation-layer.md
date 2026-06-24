# Presentation Layer (Views & Navigation)

The UI is a **single Activity** (`MainActivity`) hosting a stack of Fragments driven by the AndroidX **Navigation component** (`res/navigation/nav_graph.xml`). Fragments use **view binding**, observe `LiveData` from their ViewModels, and navigate by triggering graph actions. The visual language is the custom Material 3 **"Indigo"** design system.

## Responsibilities

- Host navigation and the app bar (`MainActivity`).
- Render each screen, collect input, and observe ViewModel `LiveData`.
- Drive screen transitions via navigation actions and argument `Bundle`s.
- Bind list data through `RecyclerView.Adapter`s.

## Key types & files

| Type | Role | Path |
|------|------|------|
| `MainActivity` | Single activity, `NavController`, action bar | `views/MainActivity.java` |
| `nav_graph.xml` | Destinations + actions | `res/navigation/nav_graph.xml` |
| `ProjectListFragment` | Project list, API‑key gating, menu | `views/ProjectListFragment.java` |
| `NewProjectFragment` | Create project, pick `.txt` | `views/NewProjectFragment.java` |
| `TextChunkingFragment` | Language detect + chunk progress | `views/TextChunkingFragment.java` |
| `TextPreparationFragment` | NER per block, review list | `views/TextPreparationFragment.java` |
| `CharacterLinesFragment` | Per‑line review + audio generation | `views/CharacterLinesFragment.java` |
| `ProjectSetupFragment` | Existing‑project metadata/actions | `views/ProjectSetupFragment.java` |
| `CharacterSettingsFragment` | Per‑character voice picker | `views/CharacterSettingsFragment.java` |
| `SettingsFragment` | Preferences (API key) | `views/SettingsFragment.java` |
| `AboutFragment` | Static about screen | `views/AboutFragment.java` |
| `ProjectAdapter` / `TextBlockAdapter` | RecyclerView adapters | `views/*.java` |

## How it works / data flow

### `MainActivity`

Inflates `ActivityMainBinding`, finds the `NavController` from `R.id.nav_host_fragment`, sets the layout's `MaterialToolbar` as the support action bar, and wires `setupActionBarWithNavController` with an `AppBarConfiguration` built from the graph root. The toolbar's navigation icon calls `onBackPressed()`. The Activity uses `Theme.AudiobookCanvas.NoActionBar` (the toolbar *is* the app bar).

### Screen flow

```mermaid
flowchart LR
    PL["ProjectListFragment (start)"] -->|actionProjectAdded| NP["NewProjectFragment"]
    PL -->|actionProjectSelected + projectID| PS["ProjectSetupFragment"]
    PL -.menu.-> SET["SettingsFragment"]
    PL -.menu.-> AB["AboutFragment"]
    NP -->|actionStartProcessing| TC["TextChunkingFragment"]
    TC -->|actionTextChunked| TP["TextPreparationFragment"]
    TC -->|actionStopTextChunking| PL
    PS -->|actionContinueProcessing| TP
    PS -->|actionChangeCharacterVoices| CS["CharacterSettingsFragment"]
    PS -->|actionBackToProjectList| PL
    TP -->|actionProcessedTextBlockSelected| CL["CharacterLinesFragment"]
```

Arguments pass through `Bundle`s with string keys (`projectID`, `isNewProject`, `txtFileUri`, `textblockID`). Most fragments register an `OnBackPressedCallback` to control back navigation explicitly.

### Fragment ↔ ViewModel binding & scope

Fragments obtain their ViewModel through `ViewModelProvider`. Three fragments scope the ViewModel to the **navigation graph** (`getViewModelStoreOwner(R.id.nav_graph)`) so it survives within the flow; others scope to the fragment. ViewModels needing constructor args use a factory (see [ViewModel Layer](viewmodel-layer.md)).

| Fragment | ViewModel | Scope |
|----------|-----------|-------|
| `ProjectListFragment`, `ProjectSetupFragment` | `ProjectWithMetadataViewModel` | nav‑graph |
| `NewProjectFragment` | `ProjectWithMetadataViewModel` | fragment |
| `TextChunkingFragment` | `TextChunkingViewModel` | fragment |
| `TextPreparationFragment` | `ProcessTextFileViewModel` | nav‑graph |
| `CharacterLinesFragment` | `CharacterLinesViewModel` | fragment |
| `CharacterSettingsFragment` | `CharacterSettingsViewModel` | nav‑graph |

### Notable screens

- **`ProjectListFragment`** — if `hasApiKey()` is false it shows the API‑key prompt card + tutorial arrow and hides the list/FAB. Otherwise a `RecyclerView` + `ProjectAdapter` shows projects with an empty‑state view; the FAB triggers `actionProjectAdded`. Hosts the options menu (`settings_menu` → Settings/About).
- **`NewProjectFragment`** — picks a file via `ActivityResultContracts`‑style `ACTION_OPEN_DOCUMENT` (`text/*`), takes a **persistable URI permission**, mirrors text fields into the ViewModel via `TextWatcher`s, and on "process" inserts the project then navigates to chunking.
- **`TextChunkingFragment`** — calls `getTextFileLanguage()` (which detects language, chunks, and inserts blocks), and observes the project's text blocks to auto‑advance once `areTextBlocksInserted()`.
- **`TextPreparationFragment`** — `RecyclerView` + `TextBlockAdapter`; buttons enqueue/stop/retry NER; gates the enqueue button on TTS init. Tapping a `NOT_REVIEWED`/`REVIEWED` block opens `CharacterLinesFragment`.
- **`CharacterLinesFragment`** — a chain of observers (`projectMetadata` → `ttsInitStatus` → `allCharacters` → `textBlockWithData`) then **dynamically inflates** one `character_line_item` per line into a `LinearLayout`: a `Spinner` (reassign character → `updateCharacter`) plus the line text. The "generate audio" button drives `recordAllCharacterLines`; `processedUtterances`/`wavFilesStitched` observers chain stitching → background music.
- **`CharacterSettingsFragment`** — per character, a voice `Spinner` populated from on‑device voices mapped to friendly names (e.g. `en-us-x-tpf-local` → "US Female 1") via a hardcoded map; selection persists through `updateCharacterVoice`. Gender drives a chip background drawable; the sample button calls `requestOnlineVoiceSampleText`.
- **`SettingsFragment`** — `PreferenceFragmentCompat` over `res/xml/root_preferences.xml` (where the OpenAI key is entered). **`AboutFragment`** — a near‑empty generated scaffold.

### Adapters

- **`ProjectAdapter`** (`project_item.xml`) — shows id/name and a status telltale colored by completion (`status_done`/`status_idle`/`status_in_progress`); `setProjects` + `notifyDataSetChanged`.
- **`TextBlockAdapter`** (`text_block_item.xml`) — renders a snippet whose text and telltale color vary by `BlockState` (e.g. `WAITING_RESPONSE` → "AI is thinking...", `ERROR` → failure message).

### Design system — "Indigo" Material 3

`Theme.AudiobookCanvas` extends `Theme.Material3.DayNight`. Tokens live in `res/values/` (with `values-night/` dark overrides):

- **Color** (`colors.xml`): brand seed `brand_indigo #6366F1`, a full M3 scheme (`md_primary #4F46E5`, secondary/tertiary/error, surfaces, tonal `md_surface_container_*`, outline, inverse, scrim), semantic **status colors** (`status_idle/in_progress/processing/review/done/error`) with legacy `textblock_*` aliases used by the adapters, and translucent **voice chip** tints (male/female/general).
- **Theme/shape/components** (`themes.xml`, `styles.xml`): maps M3 color attrs, sets `shapeAppearance{Small,Medium,Large}Component` → `ShapeAppearance.Audiobook.*`, and default component styles (`Widget.Audiobook.Button/Card/TextInputLayout/Fab/Toolbar/AppBarLayout`). System bars blend with `colorSurface`.
- **Spacing/flags** (`dimens.xml`, `bools.xml` e.g. `is_light_system_bars`).

## Conventions & patterns

- One Fragment per screen; inflate a `…Binding` in `onCreateView`, null it in `onDestroyView`.
- Observe ViewModel `LiveData` with `getViewLifecycleOwner()`.
- Navigate with `Navigation.findNavController(...)` + a graph action id, passing args in a `Bundle`.
- Use the theme's component styles/tokens — don't hardcode colors or shapes in layouts.

## Interactions / dependencies

- Each Fragment talks only to its [ViewModel](viewmodel-layer.md); no direct repository access.
- The flow and arguments mirror the pipeline in [System Overview](overview.md).
- Theme/resource setup is part of [Build, Config & Tooling](build-and-tooling.md).

## Gotchas & tech debt

- **`CharacterLinesFragment` builds the line list by manual view inflation** into a `LinearLayout` (not a `RecyclerView`), re‑inflating every line on each data change — costly for large blocks.
- **`setCurrentTextblockDone()` is called twice** for a finished block (in both the stitch `onEnd` and the background‑music `onEnd`).
- The **friendly voice‑name map is hardcoded** (English + a little Bulgarian); a voice not in the map yields a `null` friendly name in the spinner.
- `MainActivity` overrides the deprecated `onBackPressed()`.
- `AboutFragment` is an unused generated template (`param1`/`param2`); `SettingsFragment` reads `skipGetStarted` but does nothing with it.
- `nav_graph.xml` mixes id casing (`characterLinesFragment` vs PascalCase elsewhere) and uses literal `android:label` strings for a couple of destinations.
- Mixed ViewModel scoping (`ProjectWithMetadataViewModel`) — see [ViewModel Layer](viewmodel-layer.md).

## Related docs

- [ViewModel Layer](viewmodel-layer.md)
- [System Overview & Pipeline](overview.md)
- [Audio Pipeline (TTS, Mixing, Storage)](audio-pipeline.md)
- [Build, Config & Tooling](build-and-tooling.md)
