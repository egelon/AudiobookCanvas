# Presentation Layer (Views & Navigation)

The UI is a **single Activity** (`MainActivity`) hosting a stack of Fragments driven by the AndroidX **Navigation component** (`res/navigation/nav_graph.xml`). Fragments use **view binding**, observe `LiveData` from their ViewModels, and navigate by triggering graph actions. The visual language is the custom Material 3 Expressive **"Bookcloth"** design system.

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
| `PlayerFragment` | Audiobook player UI over the background `PlaybackService` session | `views/PlayerFragment.java` |
| `ConfirmationDialogFragment` | Reusable yes/no dialog (Fragment Result API); its message is a string resource or a text made at run time, both kept in its arguments | `views/ConfirmationDialogFragment.java` |
| `SettingsFragment` | Preferences (API keys, voice, premium providers, chunking, soundscape) | `views/SettingsFragment.java` |
| `AboutFragment` | Static about screen | `views/AboutFragment.java` |
| `ProjectAdapter` / `SceneAdapter` / `CharactersAdapter` / `SoundBundlesAdapter` | RecyclerView adapters | `views/*.java` |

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
    PS -->|actionOpenPlayer + projectID| PLY["PlayerFragment"]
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
| `PlayerFragment` | `PlayerViewModel` | fragment |

### Notable screens

- **`ProjectListFragment`** — if `hasApiKey()` is false it shows the API‑key prompt card + tutorial arrow and hides the list/FAB. Otherwise a `RecyclerView` + `ProjectAdapter` shows projects with an empty‑state view; the FAB triggers `actionProjectAdded`. Hosts the options menu (Sound packs/Settings/About). A long press starts multi‑select (contextual bar); its **Delete** dialog names the selected projects — see *Delete dialogs* below.
- **`NewProjectFragment`** — picks a file via `ACTION_OPEN_DOCUMENT` (now accepting TXT/EPUB/PDF/DOCX, not just `text/*`), takes a **persistable URI permission**, mirrors text fields into the ViewModel via `TextWatcher`s, and on "process" inserts the project then navigates to chunking. **Picking a file names the project and the book after it** (`ProjectWithMetadataViewModel.namesForPickedFile` → pure `util/NewProjectAutoFill`, JVM‑tested): the project name AND the book title become the display name without its extension. The title is what the shelf card shows first (`BookCloth.displayTitle`), so this is what keeps several imports apart on the shelf. Each field is filled on its own (`util/ProjectNameAutoFill`), only while it holds nothing the user typed — it is empty, still its default (`defaultAudiobookProjName` / `defaultAudiobookTitle`), or still the name an earlier pick filled in, so picking another file updates it. The ViewModel keeps what was filled in, so a rotation or fold does not turn it into "typed".
- **`TextChunkingFragment`** — drives `TextChunkingViewModel`, which **extracts** the document (via `DocumentImportRepository`), detects language, chunks, and writes the immutable `BookSource`. It observes the project's text blocks to auto‑advance once blocks are inserted, and surfaces extraction failures (including DRM‑protected files) via the ViewModel's `extractionError`.
- **`TextPreparationFragment`** — `RecyclerView` + **`SceneAdapter`** (Phase 3 of the 2026‑07‑04 scene‑anchored plan): the review list shows **scenes** (description, atmosphere pair, POV caption, status telltale), not chunks. Readiness is **derived** on every emission of either the scenes or the block‑states LiveData via `util/SceneReadiness.readySceneIds` (ready = every chunk overlapping the scene's span finished extraction). Tapping a READY/REVIEWED scene opens `CharacterLinesFragment` with a `sceneID` bundle arg; PENDING rows toast. Buttons enqueue/stop/retry the processing pass (foreground `ProcessingService`) with **live progress** (chunk N of M), an **ETA**, and the **halted/error banner** (chunk‑level retry lives on the banner — errored chunks are not list rows). The cast‑change feed and `TextBlockAdapter` were removed (Phase 5). **Scene audio feedback:** a row whose audio job is running shows the Generating pill, a progress bar and the job's own worded caption (`SceneAudioOrchestrator.getSceneStatus()`: "Creating sounds 2 of 4 · desert bed", "Voices 14 of 31", "Mixing"); while the job waits for something else it shows the **Waiting** pill with a running bar and the reason (e.g. the on‑device analysis model is still in use). A READY scene whose automatic audio is held back until the book's genre has settled shows Waiting with "Sounds start after the genre is settled (chunk N of 3)" and no bar (nothing runs yet). A scene whose last premium job (Soniox / ElevenLabs) baked no page shows **Failed** (the `status_error*` pair) with its stored error as the caption (`scene.last_error`, e.g. "ElevenLabs: out of credits"), unless a job runs for it again. Which state a row shows is the pure `SceneAdapter.rowState` (running beats Failed, which beats the rest); the adapter has stable ids, so one row's update never restarts another's bar. Between the processing status and the cast panel sits the **sound‑generator card** (`soundGenCard`, in both layouts): visible only while the shared generator is loading, generating, waiting for its memory lease or reporting a failure, worded by `util/SoundGenActivityText` from `SoundGenActivity`. In the single-column layout it is part of the scrolling content, so it is in view only near the top of the list, and the rows below move by its height when it appears and disappears; in the `w840dp` layout it sits in the supporting pane. The same status gives the processing notification (`ProcessingService`) one line while the generator works or waits, e.g. "Processing chunk 1 of 1 · Creating sounds for scene 1 (2 of 5)"; it changes once per sound, not per diffusion step, and goes away with the batch. Below the halt banner sits the **premium pause banner** (`premiumPauseBanner`, in both layouts): while a premium provider the current settings need is paused for automatic generation (an account-level failure: no validated key, a rejected key, no credits, a missing permission), it says so and how it ends ("ElevenLabs is paused: out of credits. Fix it, then validate the key again or press Generate."); it is re-checked in `onResume` and on every scene-list or scene-status emission, and the processing notification adds the same words as one more expanded line. The binding rules for all of this are in [`app/CLAUDE.md`](../../app/CLAUDE.md) (Work Guidance).
- **`CharacterLinesFragment`** — scene‑keyed since Phase 3 (`sceneID` + `projectID` bundle args): a scene header (description/atmospheres/POV) binds to `getScene()`, and the observer chain (`projectMetadata` → `ttsInitStatus` → `allCharacters` → `getSceneLines()`) **dynamically inflates** one `character_line_item` per overlapping line into a `LinearLayout`: a `Spinner` (reassign speaker → `updateCharacterForLine`, addressed by the line's own legacy block identity so the single‑clip purge still works) plus the line text. A **Mark scene reviewed** button stores the user's decision (`scene.state = REVIEWED` — no longer a bake side effect). Since Phase 4 its Generate button queues the scene's job on the shared `SceneAudioOrchestrator` (`enqueueScene(force=true)`), with a stage label that follows the job's phase and a progress bar; Play previews the scene's page. A scene job that ends without a page shows its message under the stage label (`generationErrorText`, from `CharacterLinesViewModel.getGenerationError`; for a premium failure, the provider and the reason).
- **`ProjectSetupFragment`** — existing‑project metadata (auto‑saved on pause) + action buttons (voices, characters, **Open Audiobook** → `actionOpenPlayer`, always visible — the player shows its own empty state until pages exist). The **Progress card is a live whole‑audiobook snapshot** (`ProjectWithMetadataViewModel.getProjectStats` → pure `util/ProjectStats.compute`, recomputed on every blocks/scenes/characters/metadata emission): chunks processed/total, scenes detected (+reviewed), characters, scenes with original audio, and per‑language audio rows (shown only when that language has ≥1 baked page). The process button reads **"Start Processing" until the first scene lands, then "Continue Processing"** (scene count — the legacy `lastProcessedBlockId`/`isCompleted` fields are never written and no longer drive anything). Destructive actions go through the rotation‑safe `ConfirmationDialogFragment` (Fragment Result API): **Delete project** (its dialog names the project — see *Delete dialogs* below), and **Clear audio cache** (`clearAudioCacheBtn` → `ProjectWithMetadataViewModel.clearAudioCache`), which clears THIS book's cached voice lines only (other books sharing the folder keep theirs) and whose dialog warns that the next generation of its scenes re‑requests their voice lines (slower, and paid for network voices). Below it, **Regenerate ElevenLabs sounds** (`regenerateElevenLabsSoundsBtn`, the view-only `RegenerateElevenLabsSection` over `ProjectWithMetadataViewModel.getElevenLabsSoundCount` / `refreshElevenLabsSoundCount` / `forgetElevenLabsSounds`, a count LiveData per project that the button follows) is visible only while the book has stored ElevenLabs sounds; after a confirmation that names their count and cost it deletes them (rows and files, never another generator's), so the next scene audio buys them again.
- **Delete dialogs name what they delete** (the project screen's **Delete project** and the shelf's multi‑select **Delete**). Several shelf cards can carry the same name, so the message (`util/DeleteDialogMessage`, Robolectric‑tested against the real strings) puts each project's name, book file and scene count above the warning about what is removed. The name leads with what the shelf card shows (`BookCloth.displayTitle`: the book title, else the project name) and adds the project name when it differs, e.g. `“New Audiobook” (project “New Project”) — dune.epub, 42 scenes` for a project made before a picked file named it; a fresh import carries the file's name in both and reads `“dune” — dune.epub, 42 scenes`. One line for one project, a list of at most five closed by "and N more projects" for several, in shelf order. Flow: the screen asks `ProjectWithMetadataViewModel.requestProjectDeleteConfirmation` / `requestShelfDeleteConfirmation` → `AudiobookRepository.loadProjectDeleteSummaries` reads the three facts on the database executor → the ViewModel posts a `util/DeleteConfirmation` → the screen's observer opens the dialog with the built text.
  - **The answer is a one‑shot**, consumed as the screen takes it (`consume…DeleteConfirmation`), so a rotation does not reopen a dialog the user closed. The two screens share the nav‑graph ViewModel, so each has its own LiveData. An answer that arrives after a rotation is still shown; the open dialog survives rotation through its arguments, as before.
  - **A dialog opens only when it names exactly what its Delete button removes** (`DeleteConfirmation.names`, JVM‑tested): the shelf deletes the selection as it is at confirm time, so a selection that changed while the names were read is asked for again; the project screen drops an answer asked for another project, and one left over from an earlier visit. A second tap never stacks a second dialog (dialog tag check).
  - The delete itself is untouched by any of this.
- **`PlayerFragment`** — the audiobook player (`fragment_player.xml`): play/pause, ±10 s, stop, per‑block seek bar, a speed‑cycle button (0.75×–2×), and a **listening‑language dropdown** (shown when more than one language has baked pages; "" = original, else bg_BG/fr_FR labels). Picking a language persists per project (`PlaybackPositionStore.saveLanguage`), rebuilds the queue with that language's pages, and FORCE‑replaces the session's items even though it already holds this project (same scene, position 0 — durations differ across languages; playback resumes if it was playing). Playback itself lives in `PlaybackService` (a Media3 `MediaSessionService`), so it survives rotation, screen‑off, and leaving the app; the fragment is a thin `MediaController` UI that connects in `onStart` and releases in `onStop`. On connect it submits the queue `PlayerViewModel` built (baked block pages in text order) positioned at the `PlaybackPositionStore` resume point — unless the session is already playing this project, in which case it attaches without resetting. In‑app **Stop** sends the same `CMD_STOP_PLAYBACK` custom command as the notification's X button. Requests `POST_NOTIFICATIONS` on entry (the media notification is the point of background playback). **Fits the screen:** the book cover's height is set after every layout to whatever the controls leave of the screen (`util/PlayerCoverFit`, pure — JVM‑tested; full `player_cover_height` at most, `player_cover_min_height` at least) and its monogram auto‑sizes into what the title and author leave, so the player never scrolls on a phone, folded or unfolded; only a screen too short even for the smallest cover scrolls. See [Audio Pipeline](audio-pipeline.md) for the service contract.
- **`CharacterSettingsFragment`** — per character, a voice `Spinner` populated from on‑device voices (friendly names via a hardcoded map) or OpenAI voices; selection persists through `updateCharacterVoice`. Gender drives a chip background; the sample button plays a voice preview.
- **`CharactersFragment`** — backs `CharactersViewModel`: a `RecyclerView` + `CharactersAdapter` of `CharacterRow`s (canonical character + its aliases) with multi‑select and a **merge** action (reversible). Reached from `ProjectSetupFragment`.
- **`SoundBundlesFragment`** — the sound‑pack store (`sound_bundles_fragment.xml`): a `RecyclerView` + `SoundBundlesAdapter` over the Room bundle catalog, with a **"Restore purchases"** text‑button footer (`refreshEntitlements(true)` — the *authoritative* sync that may also revoke refunds). Opening the screen fires a *silent grant‑only* sync so ownership is current without a tap. Billing feedback is the ViewModel's one‑shot `billingMessage`, shown as a `Toast` then consumed (`consumeBillingMessage()`) so rotation can't re‑fire it. A Buy tap calls `viewModel.buy(requireActivity(), bundle)`; the purchase **result** never reaches the fragment directly — ownership flips in Room and the observed list re‑renders (prices are re‑queried on every list emission). Reached from `ProjectListFragment`'s overflow menu (`action_sound_packs`).
- **`SettingsFragment`** — `PreferenceFragmentCompat` over `res/xml/root_preferences.xml`: OpenAI key, voice engine (Android / on‑device neural Supertonic / Kitten expressive / OpenAI) + the Supertonic and Kitten model download/remove entries (Kitten mirrors Supertonic: process-wide `KittenModelRepository` state, resume/delete dialogs, not-downloaded toast at pick time; the Kitten engine option, `kitten_model` and its licence line are removed/hidden at runtime when `KittenSupport.isDeviceSupported` fails, so the native library is never touched), chunking token budget / retry cap, and the soundscape rows: master switch, **Sound source** (`sound_source`: pre‑made packs, on‑device generation or ElevenLabs on the user's own key, depends on the master switch), the sound model's download / resume / remove row and its licence row (tap opens the `soundgen/NOTICE.txt` asset), and the volume rows. The sound‑source rows mirror Kitten's: on a phone that fails `SoundGenSupport.isDeviceSupported` the `generate` entry is removed, a stored `generate` is rewritten to `packs` and the model and licence rows are hidden; choosing generation without the model toasts that the packs are used until it is downloaded. `elevenlabs` stays on every phone but is refused without a validated ElevenLabs key (toast `premium_needs_validated_key`, the stored choice stays). In builds with the on‑device analysis engine (debug), Book analysis also has the **On‑device model file** row: which `.gguf` is used, and adding one through the system file picker (contract in `app/CLAUDE.md`). `CharacterSettingsFragment` lists Kitten voices (`KittenVoices`, per-character default preselection) in KITTEN mode and previews them with an English sample regardless of book language (Kitten voices are English-only). **`AboutFragment`** — a near‑empty generated scaffold.

### Adapters

- **`ProjectAdapter`** (`project_item.xml`) — id/name + a status telltale colored by completion.
- **`TextBlockAdapter`** (`text_block_item.xml`) — a snippet whose text/telltale color vary by `BlockState` (e.g. `WAITING_RESPONSE` → "AI is thinking…", `ERROR` → failure message).
- **`CharactersAdapter`** (`characters_item.xml`) — a `CharacterRow` (canonical name + aliases + gender chip) with selection state for merges.
- **`SoundBundlesAdapter`** (`sound_bundle_item.xml`) — a card per bundle (display name falling back to `bundle_id`, genre caption) in one of **four states**: non‑`IAP` tier → status **"Included with the app"**; owned `IAP` → **"Owned"**; unowned with a loaded Play price → enabled **"Buy · \<price\>"** tonal button; unowned without a price (query pending or billing unavailable) → the same button disabled as **"Unavailable"**. Bundles and the sku‑keyed price map arrive separately (`setBundles`/`setPrices`), each triggering a full rebind.

### Design system — "Bookcloth" Material 3 Expressive

`Theme.AudiobookCanvas` extends `Theme.Material3Expressive.DayNight` (MDC **1.14.0**). Wallpaper Dynamic Color is deliberately **not** applied: the cloth/cast/status palettes are tuned against these exact roles. Tokens live in `res/values/` with `values-night/` overrides under the **same names**:

- **Color roles** (`colors.xml`): a full M3 scheme generated from HCT tonal palettes — bottle-green buckram primary (hue 168), low-chroma secondary from the same hue, **gilt** tertiary (hue 81), cool grey-green neutrals (never cream); all `md_surface_container_*`, dim/bright and the Fixed roles are mapped onto the theme attrs. `book_card` is the raised card ground (lowest in light, one step *up* in dark so cards never sink below the ground).
- **Book cloth** (`cloth_*`, `cloth_gilt`, `cloth_gilt_muted`): eight dark cloth colours, identical in both themes. `util/BookCloth.forProject(ctx, projectId)` picks one deterministically; it colours the shelf card spine (`project_item.xml`), the Project Setup cloth header, and the Player cover. Gilt lettering on every cloth.
- **Cast colours** (`cast_0..9`, `_container`, `_on_container`, `on_cast`): ten harmonised hues per theme. `util/CastColor` keys a character's colour on its **name** (no schema change): `solid/onSolid` for avatars, `container/onContainer` for per-character tints (speaker picker on a review line, cast chips). Don't introduce another mapping.
- **Status** (`status_*` ink for dots/bars, `status_*_container` + `status_*_on_container` for pill fill/text at ≥4.5:1): idle / in_progress / processing / review / done / error / waiting (copper; amber is "needs review", so a scene waiting for its sounds does not read as one to review). The status pill is `Widget.Audiobook.Pill` + `@drawable/status_dot_small`, tinted in code (`ProjectAdapter`, `SceneAdapter`).
- **Theme/shape/components** (`themes.xml`, `styles.xml`, plus per-area `styles_*.xml`): Expressive corner scale (12/20/28/32dp, pill controls, `ShapeAppearance.Audiobook.Book` squarer on the spine side), Roboto with Expressive weight contrast (`TextAppearance.Audiobook.Display/Headline/Title/BookTitle/Gilt…`), defaults for buttons (`Widget.Material3Expressive.Button*`), cards (filled tonal, no stroke), FAB/extended FAB in gilt (`colorTertiaryFixedDim`), Assist chips, wavy Expressive progress, dialogs with extra-large corners. System bars blend with `colorSurface`.
- **Spacing/flags** (`dimens.xml` + per-area `dimens_*.xml`, `bools.xml` e.g. `is_light_system_bars`).

The project list's destination label is blank on purpose: the shelf shows its own Display-weight title plus a pipeline summary under an empty toolbar. **Shelf status comes from chunk states, never the legacy `AudiobookProject.lastProcessedBlockId`/`isCompleted` fields (the pipeline doesn't write them):** `ProjectWithTextBlocksDao.getBlockStateSummaries()` groups chunk count + source bytes per project per `BlockState` (no chunk text loaded), and the pure `util/ShelfStatus` (JVM-tested) maps them to Not started / N of M chunks / Processing / N chunks failed / Text processed — driving each card's pill, its byte-scaled chunk strip, and the summary line.

### Responsive layout — phones, unfolded foldables, tablets

Structure follows the **window width**, via resource qualifiers only (never device-model or `sw` checks — an unfolded inner screen split to phone width must fall back to compact). Breakpoints are the M3 window size classes: compact = default, medium = `-w600dp`, expanded = `-w840dp` (a Galaxy Z Fold inner screen is ≈933×704dp → expanded in landscape, medium in portrait; the cover screen ≈475dp → compact).

- **Card lists become grids:** `ProjectList`, `TextPreparation` (scenes), `Characters`, `SoundBundles` use `GridLayoutManager` with `@integer/list_columns` (1 / 2 at w600 / 3 at w1240). Item cards use `@dimen/list_item_margin_h` and the RecyclerView `@dimen/list_padding_h`, which sum to the screen gutter and halve the inter-column gap.
- **Form / reading screens are column-capped**, not stretched: `NewProject`, `Player`, `CharacterSettings` constrain their content to `@dimen/content_max_width` (640dp) with `app:layout_constraintWidth_max`.
- **Alternate layouts for real restructuring** — each keeps the same view ids and types as the base layout so the shared ViewBinding stays valid: `layout-w600dp/project_setup_fragment.xml` (editable details + actions beside progress/history, capped at `two_column_max_width`), `layout-w840dp/text_preparation_fragment.xml` (progress/cast/actions supporting pane | scene grid; the extra `supportingPane`/`paneDivider` are nullable binding fields that `TextPreparationFragment.setContentVisibility` toggles with `contentScroll`), and `layout-w840dp/character_lines_fragment.xml` (scene header + review/generation controls pane | the lines). Both panes are `@dimen/supporting_pane_width` wide (340dp), declared in the base `values/dimens.xml`: the width is the same wherever a pane is shown, and a dimen declared only under a width qualifier fails the release build (lint `MissingDefaultResource`).
- Unfolding/folding is a normal config change (no `configChanges`); state lives in ViewModels. Don't keep state in views — e.g. the source-file rows display `util/UriDisplayName` names while the URI itself lives on the ViewModel/fragment field.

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
- **`setCurrentTextblockDone()`** is now called once, from the bake's `onEnd` callback.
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
