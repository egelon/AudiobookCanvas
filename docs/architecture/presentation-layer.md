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
| `NewProjectFragment` | Create project, pick a document | `views/NewProjectFragment.java` |
| `TextChunkingFragment` | Extract + language detect + chunk progress | `views/TextChunkingFragment.java` |
| `TextPreparationFragment` | Processing (cast/NER/scene) progress + review list | `views/TextPreparationFragment.java` |
| `CharacterLinesFragment` | Per‑line review + audio/soundscape generation | `views/CharacterLinesFragment.java` |
| `ProjectSetupFragment` | Existing‑project metadata/actions | `views/ProjectSetupFragment.java` |
| `CharacterSettingsFragment` | Per‑character voice picker | `views/CharacterSettingsFragment.java` |
| `CharactersFragment` | Character roster + merge | `views/CharactersFragment.java` |
| `SoundBundlesFragment` | Sound‑pack store (catalog, buy, restore) | `views/SoundBundlesFragment.java` |
| `ConfirmationDialogFragment` | Reusable yes/no dialog (Fragment Result API) | `views/ConfirmationDialogFragment.java` |
| `SettingsFragment` | Preferences (API key, voice, chunking, soundscape) | `views/SettingsFragment.java` |
| `AboutFragment` | Static about screen | `views/AboutFragment.java` |
| `ProjectAdapter` / `TextBlockAdapter` / `CharactersAdapter` / `SoundBundlesAdapter` | RecyclerView adapters | `views/*.java` |

## How it works / data flow

### `MainActivity`

Inflates `ActivityMainBinding`, finds the `NavController` from `R.id.nav_host_fragment`, sets the layout's `MaterialToolbar` as the support action bar, and wires `setupActionBarWithNavController` with an `AppBarConfiguration` built from the graph root. The toolbar's navigation icon calls `onBackPressed()`. The Activity uses `Theme.AudiobookCanvas.NoActionBar` (the toolbar *is* the app bar).

`onCreate` also fires a **silent, grant‑only entitlement sync** — `new BillingRepository(getApplication()).refreshEntitlements(null, false)`. This is what **acknowledges purchases that completed while the app was closed** (slow/`PENDING` payment methods): Play auto‑refunds unacknowledged purchases after 3 days, so waiting until the user happens to open the store screen would lose sales. Being non‑authoritative it can never revoke against a possibly stale Play cache — see [Repository Layer](repository-layer.md).

### Screen flow

```mermaid
flowchart LR
    PL["ProjectListFragment (start)"] -->|actionProjectAdded| NP["NewProjectFragment"]
    PL -->|actionProjectSelected + projectID| PS["ProjectSetupFragment"]
    PL -.menu.-> SB["SoundBundlesFragment"]
    PL -.menu.-> SET["SettingsFragment"]
    PL -.menu.-> AB["AboutFragment"]
    NP -->|actionStartProcessing| TC["TextChunkingFragment"]
    NP -->|actionCancelNewProject| PL
    TC -->|actionTextChunked| TP["TextPreparationFragment"]
    TC -->|actionStopTextChunking| PL
    PS -->|actionContinueProcessing| TP
    PS -->|actionChangeCharacterVoices| CS["CharacterSettingsFragment"]
    PS -->|actionOpenCharacters| CH["CharactersFragment"]
    PS -->|actionBackToProjectList / actionCancelProjectSetup| PL
    TP -->|actionProcessedTextBlockSelected| CL["CharacterLinesFragment"]
    TP -->|actionBackFromTextProcessing| PS
```

Arguments pass through `Bundle`s with string keys (`projectID`, `isNewProject`, `txtFileUri`, `textblockID`). Most fragments register an `OnBackPressedCallback` to control back navigation explicitly. `SoundBundlesFragment`/`SettingsFragment`/`AboutFragment` are reached from the options menu (`res/menu/settings_menu.xml`: `action_sound_packs`/`action_settings`/`action_about`) — plain destinations navigated by id, no graph action.

### Fragment ↔ ViewModel binding & scope

Fragments obtain their ViewModel through `ViewModelProvider`. Several scope the ViewModel to the **navigation graph** (`getViewModelStoreOwner(R.id.nav_graph)`) so it survives within the flow; others scope to the fragment. ViewModels needing constructor args use a factory (see [ViewModel Layer](viewmodel-layer.md)).

| Fragment | ViewModel | Scope |
|----------|-----------|-------|
| `ProjectListFragment`, `ProjectSetupFragment` | `ProjectWithMetadataViewModel` | nav‑graph |
| `NewProjectFragment` | `ProjectWithMetadataViewModel` | fragment |
| `TextChunkingFragment` | `TextChunkingViewModel` | fragment |
| `TextPreparationFragment` | `ProcessTextFileViewModel` | nav‑graph |
| `CharacterLinesFragment` | `CharacterLinesViewModel` | fragment |
| `CharacterSettingsFragment` | `CharacterSettingsViewModel` | nav‑graph |
| `CharactersFragment` | `CharactersViewModel` | nav‑graph |
| `SoundBundlesFragment` | `SoundBundlesViewModel` | fragment |

### Notable screens

- **`ProjectListFragment`** — if `hasApiKey()` is false it shows the API‑key prompt card + tutorial arrow and hides the list/FAB. Otherwise a `RecyclerView` + `ProjectAdapter` shows projects with an empty‑state view; the FAB triggers `actionProjectAdded`. Hosts the options menu (Sound packs/Settings/About).
- **`NewProjectFragment`** — picks a file via `ACTION_OPEN_DOCUMENT` (now accepting TXT/EPUB/PDF/DOCX, not just `text/*`), takes a **persistable URI permission**, mirrors text fields into the ViewModel via `TextWatcher`s, and on "process" inserts the project then navigates to chunking.
- **`TextChunkingFragment`** — drives `TextChunkingViewModel`, which **extracts** the document (via `DocumentImportRepository`), detects language, chunks, and writes the immutable `BookSource`. It observes the project's text blocks to auto‑advance once blocks are inserted, and surfaces extraction failures (including DRM‑protected files) via the ViewModel's `extractionError`.
- **`TextPreparationFragment`** — `RecyclerView` + `TextBlockAdapter`; buttons enqueue/stop/retry the processing pass. The pass now runs under the foreground `ProcessingService`, so the screen shows **live progress** (chunk N of M), an **ETA**, a **cast‑change feed**, and a **halted/error** state when retries are exhausted. Tapping a `NOT_REVIEWED`/`REVIEWED` block opens `CharacterLinesFragment`.
- **`CharacterLinesFragment`** — a chain of observers (`projectMetadata` → `ttsInitStatus` → `allCharacters` → `textBlockWithData`) then **dynamically inflates** one `character_line_item` per line into a `LinearLayout`: a `Spinner` (reassign character → `updateCharacter`) plus the line text. The "generate audio" button drives `recordAllCharacterLines` (on‑device or OpenAI per `VoicePreferences`); `processedUtterances`/`wavFilesStitched` observers chain stitching → soundscape baking. A **Play** button previews the stitched block audio.
- **`CharacterSettingsFragment`** — per character, a voice `Spinner` populated from on‑device voices (friendly names via a hardcoded map) or OpenAI voices; selection persists through `updateCharacterVoice`. Gender drives a chip background; the sample button plays a voice preview.
- **`CharactersFragment`** — backs `CharactersViewModel`: a `RecyclerView` + `CharactersAdapter` of `CharacterRow`s (canonical character + its aliases) with multi‑select and a **merge** action (reversible). Reached from `ProjectSetupFragment`.
- **`SoundBundlesFragment`** — the sound‑pack store (`sound_bundles_fragment.xml`): a `RecyclerView` + `SoundBundlesAdapter` over the Room bundle catalog, with a **"Restore purchases"** text‑button footer (`refreshEntitlements(true)` — the *authoritative* sync that may also revoke refunds). Opening the screen fires a *silent grant‑only* sync so ownership is current without a tap. Billing feedback is the ViewModel's one‑shot `billingMessage`, shown as a `Toast` then consumed (`consumeBillingMessage()`) so rotation can't re‑fire it. A Buy tap calls `viewModel.buy(requireActivity(), bundle)`; the purchase **result** never reaches the fragment directly — ownership flips in Room and the observed list re‑renders (prices are re‑queried on every list emission). Reached from `ProjectListFragment`'s overflow menu (`action_sound_packs`).
- **`SettingsFragment`** — `PreferenceFragmentCompat` over `res/xml/root_preferences.xml`: OpenAI key, voice mode (on‑device vs OpenAI HQ), chunking token budget / retry cap, and soundscape master/volume toggles. **`AboutFragment`** — a near‑empty generated scaffold.

### Adapters

- **`ProjectAdapter`** (`project_item.xml`) — id/name + a status telltale colored by completion.
- **`TextBlockAdapter`** (`text_block_item.xml`) — a snippet whose text/telltale color vary by `BlockState` (e.g. `WAITING_RESPONSE` → "AI is thinking…", `ERROR` → failure message).
- **`CharactersAdapter`** (`characters_item.xml`) — a `CharacterRow` (canonical name + aliases + gender chip) with selection state for merges.
- **`SoundBundlesAdapter`** (`sound_bundle_item.xml`) — a card per bundle (display name falling back to `bundle_id`, genre caption) in one of **four states**: non‑`IAP` tier → status **"Included with the app"**; owned `IAP` → **"Owned"**; unowned with a loaded Play price → enabled **"Buy · \<price\>"** tonal button; unowned without a price (query pending or billing unavailable) → the same button disabled as **"Unavailable"**. Bundles and the sku‑keyed price map arrive separately (`setBundles`/`setPrices`), each triggering a full rebind.

### Design system — "Indigo" Material 3

`Theme.AudiobookCanvas` extends `Theme.Material3.DayNight`. Tokens live in `res/values/` (with `values-night/` dark overrides):

- **Color** (`colors.xml`): brand seed `brand_indigo #6366F1`, a full M3 scheme (`md_primary #4F46E5`, secondary/tertiary/error, surfaces, tonal `md_surface_container_*`, outline, inverse, scrim), semantic **status colors** (`status_idle/in_progress/processing/review/done/error`) with legacy `textblock_*` aliases used by the adapters, translucent **voice chip** tints, and the **character‑role chip** colors (`role_protagonist/villain/background_background`).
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
- The processing screen depends on the foreground `ProcessingService` for survival — see [Build, Config & Tooling](build-and-tooling.md) / [Concurrency & Async Model](concurrency-and-async.md).
- Theme/resource setup is part of [Build, Config & Tooling](build-and-tooling.md).

## Gotchas & tech debt

- **`CharacterLinesFragment` builds the line list by manual view inflation** into a `LinearLayout` (not a `RecyclerView`), re‑inflating every line on each data change — costly for large blocks.
- **`setCurrentTextblockDone()` can be called more than once** for a finished block (across the stitch/soundscape `onEnd` callbacks).
- The **friendly voice‑name map is hardcoded** (English + a little Bulgarian); a voice not in the map yields a `null` friendly name in the spinner.
- `MainActivity` overrides the deprecated `onBackPressed()`.
- `AboutFragment` is an unused generated template; `SettingsFragment` reads `skipGetStarted` but does nothing with it.
- `nav_graph.xml` mixes id casing and uses literal `android:label` strings for a couple of destinations.
- The **`feature_project/` package is empty** — reserved for a future feature‑module refactor, currently unused.
- Mixed ViewModel scoping (`ProjectWithMetadataViewModel`) — see [ViewModel Layer](viewmodel-layer.md).

## Related docs

- [ViewModel Layer](viewmodel-layer.md)
- [System Overview & Pipeline](overview.md)
- [Audio Pipeline (TTS, Mixing, Storage)](audio-pipeline.md)
- [Build, Config & Tooling](build-and-tooling.md)
</content>
