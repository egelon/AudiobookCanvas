# Scene-aware soundscapes (full-book source-of-truth + offset spans + layered ambience)

**Branch:** `music`
**Status:** Planned — not started
**Related:** builds on the sequential-NER pass
(`2026-06-29-sequential-incremental-ner.md`); supersedes the single
hardcoded-track background-music path
(`CharacterLinesViewModel.addBackgroundMusic` → `R.raw.enchanted_duel` @ 20%).

---

## 1. Why

We want background audio that *fits what is happening* in the book, and we want
it on **both** product tiers (free on-device TTS, and bring-your-own-API-key).
Two findings from market + technical research reshape the original "~40 stitched
music tracks" idea:

1. **Ambience, not melody.** No incumbent mixes melodic music under narration
   because melody fights speech intelligibility. The winning model is the
   **tabletop-RPG soundscape** (Syrinscape / RPG Sounds / Ambient Mixer): a
   continuous **ambient bed** (rain, tavern, fire) + **one-shots** fired at
   randomized intervals (thunder, owl, door) + **named presets**, with
   **intensity** varied by layer-count / one-shot-frequency / variant samples,
   and **crossfade** transitions. Low-volume beds *elevate* a robotic TTS read
   instead of competing with it.

2. **One abstraction, two sources.** The only thing that should differ between
   tiers is the *source*: the **analysis** source (on-device windowed pass vs.
   LLM) and the **audio** source (bundled CC0 library vs. generated via the
   user's own ElevenLabs key). Everything downstream — scene model, mixing,
   baking — is shared.

A prerequisite makes both clean: stop copying chunk substrings around. Treat the
**full extracted book text as an immutable file** and make chunks *and* scenes
**byte-offset spans** into it. This decouples scenes from chunk boundaries
(scenes may span chunks freely) and dodges Android's ~2 MB `CursorWindow` row
limit, which would crash on reading a whole-book TEXT column
(`SQLiteBlobTooBigException: Row too big to fit into CursorWindow`).

### Non-goals (this plan)
- Re-working EPUB/PDF/DOCX *extraction* (we reuse the existing extracted text).
- A hosted/credits premium tier (ElevenLabs Music terms §3.A block reselling our
  key; BYO-key only here).
- A real-time in-app adaptive playback engine (we **bake** ambience into the
  rendered page audio, since output is a file moved to the Music directory).
- Dynamic sidechain ducking (v1 uses static low bed volume; see §6 risks).

---

## 2. Architecture overview

```mermaid
flowchart TD
    SRC["BookSource (immutable UTF-8 file)<br/>byte offsets are the universal coordinate"]
    SRC --> CH["TextBlock = (start_offset,end_offset)<br/>processing unit"]
    SRC --> SC["Scene = (start_offset,end_offset)<br/>musical unit (may span blocks)"]

    subgraph ANALYSIS["Scene/atmosphere analysis (one output shape, two impls)"]
      LLM["LlmSceneAnalyzer<br/>BYO-key / during NER pass"]
      DEV["OnDeviceSceneAnalyzer<br/>free: keyword setting + lexicon sentiment, windowed"]
    end
    CH --> ANALYSIS
    ANALYSIS --> SC
    SC --> VA["valence + arousal → intensity level + atmosphere pair"]

    subgraph SOURCEAUDIO["Audio source (two impls, same SceneLayer rows)"]
      LIB["Bundled CC0 AmbienceAssets<br/>(free, offline)"]
      GEN["Generated AmbienceAssets<br/>(BYO-key ElevenLabs SFX/Music)"]
    end
    VA --> SOURCEAUDIO
    SOURCEAUDIO --> MIX["Baking mixer:<br/>bed loop-to-fill + scheduled one-shots<br/>+ per-layer volume + crossfade"]
    MIX --> OUT["rendered page audio → Music dir"]
```

The universal key is the **UTF-8 byte offset into the immutable BookSource
file**. Chunks and scenes are both ranges in that coordinate; the soundscape for
a block is "the scene spans that overlap this block's offset range."

---

## 3. Phase A — Source-of-truth refactor (riskiest; lands first, behind tests)

### A.1 New entity `BookSource`
`data/local/entities/BookSource.java`:
`id` (PK), `project_id` (FK → `AudiobookProject`, CASCADE), `file_path` (internal
storage path to the immutable extracted-text file), `byte_length`, `encoding`
(`"UTF-8"`), `created_on`. One per project. The file is written **once** at
import and never mutated (the immutability invariant the offset index depends on).

### A.2 `TextBlock` gains offset spans
Add `@ColumnInfo(name="start_offset") long startOffset;` and `end_offset`
(**byte** offsets into the BookSource file). The existing `@NonNull text` column
becomes **derived/optional**:
- Keep it for now (non-destructive) but populate it lazily; long-term it can be
  dropped. New code reads block text via `BookSourceRepository.readSpan(...)`,
  not `TextBlock.getText()`.
- `getLineByIndex` / `getLineAudioPath` keep working off the in-memory
  `textLines` when text is present; the per-line audio naming
  (`textBlock_<id>_Line_<i>.mp3`) is unchanged.

### A.3 New `BookSourceRepository`
`data/repository/BookSourceRepository.java` (listener-based, runs on its own
executor like the others):
- `writeSource(projectId, fullText, listener)` — writes the UTF-8 file, inserts
  the `BookSource` row, returns the path + byte length.
- `readSpan(bookSourceId, startByte, endByte)` → `String` via
  `RandomAccessFile`/`FileChannel`; reads the byte range and decodes UTF-8.
  **Always slice on byte boundaries and decode the range** — never index a byte
  buffer as a String (a Cyrillic char is 2 bytes; multibyte split = corruption).
- Optional: `FileChannel.map` (mmap) for cheap random access.

### A.4 Chunking produces offsets, not strings
`TextFileRepository.GetSanitisedChunks` and the insert path change shape:
- Today `AudiobookRepository.insertTextBlocks(projectID, ArrayList<String>
  textChunks, …)` builds blocks from chunk strings and derives
  `<projID>_textBlock_<i>.mp3`.
- New: the chunker returns `List<long[]>` (byte start/end pairs) over the
  BookSource; `insertTextBlocks` stores spans. The chunk **string** is fetched
  on demand via `readSpan` when the NER pass needs it
  (`ProcessTextFileViewModel.processChunk` already holds `block.getText()` — it
  will call `readSpan` instead).
- `TextChunkingViewModel` (the chunk-preview screen) reads spans for display.

> **Invariant:** byte offsets are computed against the exact bytes written to the
> BookSource file. Compute offsets while writing the file (single pass) so they
> can never drift from a re-encode.

### A.5 Migration v5 → v6 (additive)
`AudiobookProjectDatabase`: bump `version = 6`, register `BookSource.class`, add
`MIGRATION_5_6` appended to `.addMigrations(...)`:
```sql
CREATE TABLE IF NOT EXISTS bookSource (
  id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
  project_id INTEGER NOT NULL,
  file_path TEXT NOT NULL,
  byte_length INTEGER NOT NULL,
  encoding TEXT NOT NULL DEFAULT 'UTF-8',
  created_on INTEGER,
  FOREIGN KEY(project_id) REFERENCES audiobookProject(id) ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS index_bookSource_project_id ON bookSource(project_id);
ALTER TABLE textBlock ADD COLUMN start_offset INTEGER NOT NULL DEFAULT 0;
ALTER TABLE textBlock ADD COLUMN end_offset INTEGER NOT NULL DEFAULT 0;
```
Keep `fallbackToDestructiveMigration()`. **Back-fill:** existing projects have no
BookSource; on first open of a legacy project, reconstruct the file by
concatenating existing `TextBlock.text` in id order and assign offsets (one-time
migration helper in `BookSourceRepository`). New projects get the file at import.

### A.6 Tests
`readSpan` round-trips ASCII + Cyrillic + emoji (surrogate) ranges; chunk offsets
reconstruct the original text exactly; legacy back-fill produces byte-identical
spans to the old `text` columns.

---

## 4. Phase B — Scene & atmosphere model + analysis

### B.1 Mood representation: valence–arousal (lightweight)
Each scene carries two floats, **valence** (unpleasant↔pleasant) and **arousal**
(calm↔intense), per the circumplex model of affect. Rationale: license-free
(unlike NRC), continuous (smoothable across a window), and **arousal maps
directly to the intensity level** (drizzle→monsoon). The named atmosphere pair
(`primary`/`secondary`, e.g. `tension`/`magic`) is a human-readable label
quantized from the V-A point over a small controlled vocabulary (~8–12 mood
families). Add a tiny `MoodVocabulary` util holding the families + their V-A
anchor points (used by both analyzers and by asset matching).

### B.2 `Scene` entity
`data/local/entities/Scene.java`: `id` (PK), `project_id` (FK CASCADE),
`book_source_id` (FK CASCADE), `start_offset`, `end_offset` (byte),
`scene_uid` (`scene_<id>_<atm1>_<atm2>`, built app-side after insert),
`description`, `primary_atmosphere`, `secondary_atmosphere`, `valence`,
`arousal`, `intensity_level` (1..N derived from arousal), `analysis_source`
(`ON_DEVICE | LLM`), `state` (`DETECTED | MIXED`).
Optional `SceneCharacterCrossRef(scene_id, character_id)` + `SceneWithCharacters`
relation for participants (BYO-key/LLM only; free tier may skip).

### B.3 One output shape, two analyzers
Interface `SceneAnalyzer { void analyze(projectId, listener<List<SceneDraft>>) }`
where `SceneDraft = {startOffset, endOffset, valence, arousal, primary,
secondary, description?, participants?}`. Both write `Scene` rows via
`SceneRepository.persistScenes` (idempotent: deletes scenes for the re-analyzed
offset range before inserting, so retries/re-runs don't duplicate).

**B.3a `OnDeviceSceneAnalyzer` (free, offline, no LLM).** Runs over the
BookSource file directly (independent of whether NER ran):
1. Slide a window of ~256–512 tokens with ~10–20% overlap across the text.
2. **Setting (which effect):** keyword/stem spotting against a curated
   dictionary (`res/raw` or assets JSON): `fire|hearth|campfire→fireplace`,
   `rain|storm|thunder→rain`, `tavern|inn|ale→tavern`, `forest|woods|birds→
   forest`, `sword|battle|clash→combat`, `sea|waves|ship→ocean`, … (per-language
   dictionaries keyed by the project's ISO code).
3. **Mood (valence/arousal):** lexicon sentiment — **VADER** (MIT) or AFINN for
   valence; arousal from charged-word density + punctuation (`!`, ALL-CAPS) +
   sentence-length cadence. Avoid NRC (license).
4. **Smooth** valence/arousal across windows (EMA); **segment** a new scene when
   smoothed mood crosses a threshold *or* the dominant setting changes — but
   **only at safe boundaries** (paragraph/block breaks), never mid-paragraph.

**B.3b `LlmSceneAnalyzer` (BYO-key).** Fold an `atmosphere`/`scenes` array into
the **existing per-chunk NER call** (cheapest — the chunk text is already sent),
or a dedicated 3rd call per chunk. Extend the strict schema with a `scenes`
array: `{start_line, end_line, primary, secondary, valence, arousal,
description, participants[], continues_open, open_at_end}`. The driver carries an
**open-scene** descriptor across chunks (like the cast roster) so a scene
continuing past a chunk boundary extends the same `Scene` (append offsets) rather
than creating a duplicate. Map returned line ranges → byte offsets via the
block's line/offset table.

> **Honesty constraint:** scene segmentation accuracy is low (BERT baselines
> ~24% F1). Switch ambience only at safe boundaries; market as "mood-matched
> ambiance," not "frame-accurate scene scoring."

### B.4 Migration v6 → v7
Add `Scene` (+ `SceneCharacterCrossRef`) tables; `genre` + `musical_world`
columns on `audiobookData` (one-shot "book profile" call before chunk 0,
idempotent on resume — drives library/genre consistency).

---

## 5. Phase C — Soundscape engine (the "copy the RPG apps" core)

### C.1 Asset catalog `AmbienceAsset`
`id` (PK), `project_id` (nullable — null = global bundled asset, set = generated
per-project), `effect_key` (`rain`, `tavern`, `fire`…), `category`
(`BED | ONESHOT | MUSIC`), `intensity_level` (1..N; e.g. rain L1 drizzle … L4
deluge), `file_path` (or bundled `raw`/assets reference), `valence`, `arousal`,
`source` (`BUNDLED | GENERATED`), `license`, `provenance` (CC0 source URL or
generation seed/params). Intensity is modeled as **distinct samples per level**
(simplest, best quality) and/or layering — not just volume.

### C.2 Bundled CC0 library
Curate ~24–36 seamless, loopable beds + a set of one-shots across the mood
families × intensity variants, **CC0 only** (Kenney, OpenGameArt-CC0) so we can
legally ship raw files; keep a `licenses/AMBIENCE_MANIFEST.md` (source + license
per file). Pre-render seamless loops at build time. Load as `AmbienceAsset`
rows (global) on first run. (Pixabay is *not* shippable as raw files — only OK
baked into output — so prefer CC0 for the bundle.)

### C.3 Scene → layers `SceneLayer`
`id` (PK), `scene_id` (FK CASCADE), `asset_id` (FK → `AmbienceAsset`), `role`
(`BED | ONESHOT | MUSIC`), `volume` (0–100), `oneshot_frequency` (per-minute,
one-shots only), `seed` (for reproducible one-shot scheduling). A scene stacks
several layers (rain bed + thunder one-shot + tension music). Selection:
nearest-V-A match within the scene's intensity level + setting `effect_key`.
**Dedup:** reuse the same `AmbienceAsset` across scenes sharing an atmosphere; in
BYO-key generation, generate once per distinct (atmosphere, level) per book and
cache — keeps a whole book to ~10–20 generations.

> `TextBlock.background_track_id` / `background_track_volume` and the global
> `MusicTrack` table become **legacy** (leave columns; stop writing). The new
> path is `AmbienceAsset` + `SceneLayer`. Note in `data-persistence.md`.

### C.4 Baking mixer (`AudioMixingRepository` extension)
Replace the hardcoded `addBackgroundMusic(... R.raw.enchanted_duel, 20 ...)` call
(`CharacterLinesViewModel:375`) with a soundscape mix per block:

1. **Timeline mapping.** During/after `stitchAudioFiles`, build a cumulative
   time index of the per-line mp3 durations → map each scene's covered offset
   sub-range *within this block* to `[startUs, endUs]` of the stitched page.
2. **Beds:** for each overlapping scene, **loop-and-crossfade-to-fill** its bed
   asset to the scene's `[startUs,endUs]` duration, placed via
   `setStartTimeUs`; mix `PARALLEL` at low `volume` (the existing mixer supports
   parallel + looping + per-input volume + start time).
3. **One-shots:** from `seed` + `oneshot_frequency` + duration, deterministically
   compute placement times; add each sample as a parallel input at its
   `startTimeUs` (optional pitch/pan jitter later).
4. **Scene crossfade:** overlap adjacent beds' fade-out/in at scene boundaries.
5. Move the final page to the Music dir (unchanged
   `moveFileToMusicDirectory`).

> **Library-capability risk:** `android_audio_mixer` (zeroonezero) is a simple
> mixer. Per-input **end/duration windowing**, **crossfade**, and **loop-to-fill**
> may need us to pre-process buffers ourselves (generate a per-scene bed wav of
> exact length with crossfaded loop points) rather than rely on the lib.
> **v1 fallback:** static low-volume bed per scene window + placed one-shots, no
> crossfade/ducking; crossfade + ducking are follow-ups.

### C.5 Settings
Add to `root_preferences.xml` + `strings.xml` + a `SoundscapePreferences` reader:
`soundscape_enabled` (default on), `bed_volume` (default ~15%),
`oneshot_volume`, `oneshots_enabled`.

---

## 6. Phase D — BYO-key generation (optional audio source)

When the user supplies an ElevenLabs key (reuse the SharedPreferences-key +
OkHttp + listener pattern already used for OpenAI):
- **Primary:** ElevenLabs **Sound Effects** API (`$0.12/min`, prompt-driven
  ambience like "crackling fireplace", "distant battle") for beds/one-shots; and
  **Eleven Music** (`force_instrumental`, length≈scene duration, `$0.15/min`) for
  an optional music bed.
- Build the prompt from `genre` + scene `description` + atmosphere + intensity.
- Persist results as `AmbienceAsset(source=GENERATED, project_id=…)` + store the
  seed/params in `provenance`; dedup by (atmosphere, level) so each generates
  once per book; cache the file.
- Licensing: BYO-key means the commercial license attaches to the *user*
  (their account) — clean. **Avoid** Suno/Udio (no official API, litigation),
  MusicGen weights (CC-BY-NC), AIVA (no output ownership).
- Latency ~30–60 s → run as a background job behind the executor/listener
  pattern; fall back to the bundled bed for that atmosphere while generating.

---

## 7. Data model summary (new/changed)

| Table | Change | Migration |
|---|---|---|
| `bookSource` | **new** (file path + byte length per project) | v5→v6 |
| `textBlock` | + `start_offset`, `end_offset` (byte); `text` → derived | v5→v6 |
| `scene` | **new** (offset span + V-A + atmosphere + uid + state) | v6→v7 |
| `sceneCharacterCrossRef` | **new** (optional participants) | v6→v7 |
| `audiobookData` | + `genre`, `musical_world` | v6→v7 |
| `ambienceAsset` | **new** (catalog: bundled CC0 + generated) | v7→v8 |
| `sceneLayer` | **new** (scene↔asset mix params) | v7→v8 |
| `musicTrack`, `textBlock.background_track_id` | **legacy** (stop writing) | — |

All migrations additive (explicit `ALTER`/`CREATE`), never destructive — existing
projects survive (the established discipline of `MIGRATION_2_3/3_4/4_5`).

---

## 8. Resolved decisions (from the design discussion)

1. **Full book as immutable file; chunks & scenes are byte-offset spans.**
   Forced by the ~2 MB `CursorWindow` row limit and the cross-chunk-scene need.
2. **Byte offsets, not character offsets**, are the canonical coordinate
   (multibyte safety for Cyrillic et al.).
3. **Scenes may span chunks** (offset spans make this free; LLM path carries an
   open-scene forward).
4. **Ambience (beds + one-shots), not melodic music**, mixed at low volume.
5. **Intensity = distinct samples / layering**, not just louder (arousal→level).
6. **One scene/atmosphere abstraction, two sources** (analysis: on-device vs LLM;
   audio: bundled CC0 vs generated). Free tier is fully offline.
7. **Reuse/dedup audio by atmosphere** (per project), cache generations.
8. **Bake** ambience into rendered output (we own the file) — no playback-time
   engine, no Booktrack platform dependency.

## 9. Open decisions / risks

- **`android_audio_mixer` capability** for crossfade/loop-to-fill/ducking (C.4
  risk) — may require self-managed buffer pre-processing or a small lib fork.
- **CC0 catalog breadth/quality per mood** — expect real curation + loop editing.
- **Atmosphere vocabulary**: free-text dedups poorly; a curated enum improves
  reuse + uid cleanliness (recommended). Confirm the family list.
- **Free-tier NER**: NER currently needs OpenAI; whether the free tier runs NER
  at all is a separate product call. The on-device analyzer is designed to work
  over raw text regardless, so soundscapes work even without NER.
- **Licensing landmines**: bundle CC0 only; VADER not NRC; ElevenLabs §3.A
  blocks a hosted tier (BYO-key only). Re-verify all vendor terms/prices
  (mid-2026 snapshots) before shipping copy.

## 10. Build & test

- Compile gate (warm ~14s):
  `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:compileDebugJavaWithJavac --console=plain`
- Unit + Room processor:
  `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --console=plain`
- New unit tests: `readSpan` multibyte round-trip; chunk-offset reconstruction;
  legacy back-fill byte-identity; `MoodVocabulary` V-A quantization; on-device
  analyzer windowing/segmentation on a fixture; one-shot scheduler determinism
  (same seed → same times); migration v5→v6→v7→v8 on a seeded legacy DB.
- Manual on-device: import a book → confirm BookSource file + offsets; run a
  project end-to-end with `soundscape_enabled` → verify beds change with scene
  mood and one-shots fire; BYO-key generation dedups per atmosphere.

## 11. Phased implementation (disjoint file sets, each compiles green)

- **Phase A — source-of-truth** (foundation, behind tests, lands first):
  `BookSource` entity + DAO, `BookSourceRepository`, `TextBlock` offsets,
  chunker→offsets, `MIGRATION_5_6`, legacy back-fill. *Highest risk — touches
  every offset/file-naming path.*
- **Phase B — scene model + analysis:** `Scene`(+xref) entity, `SceneRepository`,
  `MoodVocabulary`, `OnDeviceSceneAnalyzer`, `LlmSceneAnalyzer` (NER-schema
  extension + open-scene carry-forward), `genre`/`musical_world`,
  `MIGRATION_6_7`.
- **Phase C — soundscape engine:** `AmbienceAsset` + `SceneLayer` entities, CC0
  bundle + manifest + loader, timeline mapping, `AudioMixingRepository`
  soundscape mix (v1 static beds + one-shots), settings, `MIGRATION_7_8`; rip
  out the hardcoded `enchanted_duel` path.
- **Phase D — BYO-key generation:** ElevenLabs SFX/Music client + generation job
  + atmosphere dedup/cache.

Phase A unblocks B; B unblocks C; D is independent of C's mixer and can follow.
