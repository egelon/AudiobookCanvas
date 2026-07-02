# Layered Soundscape — Multi-Source Scene Graph, Genre Bundles & Seamless Transitions

> **SUPERSEDED (2026-07-02).** This proposal was consolidated — with all decisions
> resolved and several mechanisms revised (single-track ambience bus, tier-aware
> licensing gate) — into
> [`2026-07-02-unified-extraction-and-layered-soundscape-final.md`](2026-07-02-unified-extraction-and-layered-soundscape-final.md),
> which is what the `music` branch actually implements. Read that first; this document
> remains as historical design rationale only.

**Status:** design proposal / plan (basis for product-owner discussion — NOT yet approved to build)
**Branch:** `music` · **DB:** currently `version = 8`
**Date:** 2026-06-30
**Supersedes the selection model of:** `docs/superpowers/plans/2026-06-29-scene-aware-soundscapes.md`

## Why this exists

The current soundscape collapses each scene to **one (valence, arousal) mood point** and
`SoundscapeSelector` picks **exactly one bed + ≤2 one-shots** by mood nearest-neighbor. That
is structurally incapable of the target: a videogame-style **layered** soundscape where a
single scene overlays several concurrent sound sources (rain bed + fireplace bed + banquet
bed + far/near thunder one-shots), each with its own intensity and loudness.

**Crucial finding:** the downstream plumbing already supports layering. `SceneLayer` is a
per-scene *list*; `mixSoundscape` already overlays **every** input as a parallel source;
`OneShotScheduler`/`TimelineMapper`/`SoundscapeInputBuilder` are pure and reusable. The fix
is the **selection funnel** (analyzer → representation → selector), plus genre **bundles**
and a few bounded **mixer** upgrades. No teardown.

This plan is grounded in a research sweep across game-audio middleware (FMOD/Wwise), film
sound + acoustic ecology, procedural game audio, audio-scene-graph standards, AudioSet /
text-to-audio ontologies, and commercial TTRPG soundscape products (Syrinscape et al.).

---

## 0. Is there a "scene graph / sound graph" standard to adopt? (the user's question)

**Conceptually yes; as a turnkey LLM-emittable format, no.** Every surveyed standard was
built for a different job:

| Standard | What it is | Verdict |
|---|---|---|
| **Web Audio API graph** | DSP node+edge graph (AudioNodes/connections) | Right mental model for the *mixer's* internals; wrong for LLM output (invites invalid topology — cycles, dangling edges). |
| **ADM (ITU-R BS.2076) / MPEG-H** | Object-based audio: content-vs-format split, per-object `{start, duration, gain, importance}` | Closest *conceptual* match (intent vs realization ≈ our scene-graph vs mix). XML 6-element reference chain = broadcast overkill. **Borrow field names.** |
| **iXMF (IASIG)** | Interactive cue + transition container | The *cue + transition* concept is exactly right. Binary container + scripting is a dead spec. **Borrow nouns only.** |
| **OpenAL** | Flat source/listener model | Flat shape is LLM-friendly. **Borrow the flat layout.** |
| **AudioSet ontology** | 632-class hierarchical env-sound vocabulary | Excellent *closed vocabulary* anchor, but detection-oriented (no intensity/perspective) and too big to inline. **Borrow a curated subset as effect-key grounding.** |
| **FMOD/Wwise** | Node tree + named parameters (RTPC) + states/snapshots | Proves "intensity = one continuous parameter automating layer volumes" (vertical layering) and "scatterer = randomized one-shot pool." Pattern reference. |

**Decision: a purpose-built flat JSON "scene graph" — OpenAL-flat in shape, ADM-named in
fields, iXMF-cued in transitions, AudioSet-grounded in vocabulary.** It satisfies both hard
constraints: (a) an LLM emits it reliably (flat arrays, numbers + short enums, keys
constrained by strict JSON-schema — the same mechanism `CharacterLinesResponseSchema`
already uses); (b) a simple parallel mixer consumes it (each node → one `SceneLayer` row).

The film/game two-tier ontology is universal and is our backbone: **continuous BED**
(atmos / room tone / Schafer "keynote") vs **discrete ONE-SHOT** (signal / hard SFX /
stinger). ReelWave's `layout: foreground|background` field *is* this split.

---

## 1. Bundle model

### 1.1 What a bundle is
A **bundle** = a genre-scoped sound-pack: a named set of `AmbienceAsset` rows (beds +
one-shots, optionally one music track) + a manifest. This is the converged industry unit
(Syrinscape *SoundSet*, Tabletop Audio *SoundPad*, RPG Sounds *World*). **Genre does double
duty:** store-SKU boundary *and* an LLM selection hint.

Today's `assets/ambience/manifest.json` (v3) becomes **Bundle "core"** — free, always-owned,
genre-neutral. Every other bundle is an additive manifest of the same shape. Each
`AmbienceAsset` gains a `bundle_id`.

### 1.2 Per-genre starter taxonomy (sound *types*, not files; 4 intensity tiers 1=calm→4=climactic)

- **Core (free, shipped):** beds `rain, fireplace, forest, countryside, night, stream,
  ocean, wind, city, desert, tavern, blacksmith, dread, fear`; one-shots `thunder, combat,
  church_bells, page_turn, creature`.
- **Fantasy (free built-in — the hook):** beds `tavern_crowd, castle_hall, dungeon,
  forest_enchanted, village_market, throne_room, cave_drip, campfire, battlefield_distant,
  magic_hum, swamp`; one-shots `sword_clash, arrow, spell_cast, dragon_roar, horse_gallop,
  chains, tavern_laugh, gold_coins, door_creak_wood, bell_toll, wolf_howl`.
- **Sci-Fi (IAP):** beds `spaceship_engine, bridge_hum, space_vacuum, alien_jungle, lab_hum,
  cyberpunk_street, reactor, cryo_bay, derelict_creak, crowd_spaceport`; one-shots `blaster,
  airlock, console_beep, teleport, alarm_klaxon, robot_servo, explosion_sci, comm_static,
  force_field, creature_alien`.
- **Modern (free or IAP — open Q):** beds `office, traffic, subway, cafe,
  apartment_room_tone, crowd_street, nightclub, hospital, airport, suburb_night`; one-shots
  `car_horn, phone_ring, gunshot_modern, siren, door_slam, glass_break, keyboard_typing,
  elevator_ding, helicopter, text_chime`.
- **Western (IAP):** beds `saloon, prairie, ranch, mine, campfire_night, frontier_town,
  canyon, river_crossing`; one-shots `revolver, spurs, horse_whinny, cart_wheels,
  saloon_piano, coyote, whip, train_steam, rattlesnake`.
- **Romantasy (IAP, niche example):** beds `ballroom, garden_night, candlelit_room,
  enchanted_forest, rainy_window_intimate, seaside_cliff, fae_court`; one-shots `heartbeat,
  string_swell, whisper, magic_shimmer, dress_rustle, wine_pour, bell_distant`.

A bundle need not fill every tier for every key — the existing `nearestIntensityVariant`
falls back. Cross-bundle keys resolve to the project-genre bundle first, then any owned.

### 1.3 Manifest shape (additive header over today's manifest)
```json
{ "bundle_id": "fantasy_core", "display_name": "Fantasy Essentials",
  "genre": "FANTASY", "version": 1, "tier": "FREE_BUILTIN", "sku": null,
  "assets": [ /* AmbienceAsset rows — today's schema, no per-row change */ ] }
```
Built-ins live under `assets/ambience/<bundle_id>/`, parsed at first run by
`AmbienceManifestParser` (extended to read the header + stamp `bundle_id`). CC0/PD license
gate stays.

### 1.4 Ownership tracking — new Room entity `SoundBundle`
```
SoundBundle { bundle_id PK, display_name, genre, tier(FREE_BUILTIN|IAP),
              sku, version, owned bool, installed bool }
```
FREE_BUILTIN seeded `owned=true`; IAP seeded `owned=false`, flipped on a verified Play
Billing entitlement. This is the **store/entitlement layer** (not LLM-emitted). It defines
*what catalog the LLM may reference*.

### 1.5 Scoping selection to owned bundles
Resolver catalog = `AmbienceAsset WHERE bundle_id IN (owned bundles)`. The LLM prompt is
given the **owned-bundle key vocabulary** + the **project genre**, and emits keys only from
that closed enum. An unowned key (model wants `blaster`, Sci-Fi unowned) → nearest **owned**
asset by V-A (never-empty mix) + an **upsell signal** ("this scene wanted Sci-Fi sounds").

---

## 2. The LLM-emitted scene graph

### 2.1 Schema (per scene) — flat `sources[]` + `transition`
```jsonc
{
  "scene_uid": "ch3_castle_banquet",
  "span": { "start_char": 48210, "end_char": 51980 },   // byte offsets (Scene.start/end_offset)
  "intensity": 2,                                        // 1..4 scene-global tension dial
  "valence": 0.30, "arousal": 0.40,                      // kept for V-A fallback + dedupe
  "sources": [
    { "effect_key": "rain",      "role": "BED", "intensity": 2, "prominence": 55,
      "source_noun": "rain", "action_verb": "patter" },
    { "effect_key": "fireplace", "role": "BED", "intensity": 1, "prominence": 30,
      "source_noun": "fire", "action_verb": "crackle" },
    { "effect_key": "tavern",    "role": "BED", "intensity": 2, "prominence": 45,
      "source_noun": "crowd", "action_verb": "murmur" },   // "medieval banquet"
    { "effect_key": "thunder",   "role": "ONESHOT", "intensity": 2, "prominence": 35,
      "density_per_min": 1, "distance": "far",  "source_noun": "thunder", "action_verb": "rumble" },
    { "effect_key": "thunder",   "role": "ONESHOT", "intensity": 3, "prominence": 50,
      "density_per_min": 2, "distance": "mid",  "source_noun": "thunder", "action_verb": "crack" }
  ],
  "transition": { "carry_over": ["rain"], "fade_in_ms": 2000, "fade_out_ms": 2500,
                  "curve": "equal_power" }
}
```
The worked example **is** the castle banquet scene: 3 concurrent beds + 2 one-shot pools —
the multi-source result the old selector could never express.

### 2.2 Per-source fields → existing model
| field | role | maps to |
|---|---|---|
| `effect_key` | both | `AmbienceAsset.effect_key` (closed enum over owned bundles) |
| `role` | both | `SceneLayer.role` (BED \| ONESHOT) |
| `intensity` | both | `nearestIntensityVariant` (picks the file) |
| `prominence` 0..100 | both | `SceneLayer.volume` after bus normalization (§3.2) |
| `density_per_min` | oneshot | `SceneLayer.oneshot_frequency_per_min` → `OneShotScheduler` |
| `distance` far/mid/near | oneshot | volume attenuation now; pan/LP after mixer upgrade |
| `source_noun`+`action_verb` | both | free-text retrieval aid (Audiocards), not selection |

### 2.3 Generation — two-pass "spotting session" (per existing TextBlock, for budget)
1. **Segment** the block into scenes `{start_char, end_char, setting, mood, intensity}` →
   yields transition points + the `carry_over` set.
2. **Emit** the `sources[]` graph per scene.
This is the film *spotting session*. Timing anchored to **char offsets, not seconds**
(line durations unknown until TTS); `TimelineMapper` resolves offsets→µs at bake time.

### 2.4 Vocabulary — our own enum, grounded in AudioSet/UCS (not adopted wholesale)
LLM-facing enum = union of `effect_key`s over owned bundles. Each key carries an AudioSet
leaf + UCS CatID in the manifest as *grounding metadata* (improves the model's prior; sets
the on-disk filing convention) — the LLM never sees the 632-class tree, only the curated
subset. `is_bed` flag validates BED uses a continuous-class key.

---

## 3. Layering & mixing rules

- **Caps:** max **3 concurrent beds + 3 one-shot pools** per scene (narrator TTS is itself a
  foreground layer eating headroom — keep ambience sparse so voice reads as figure over
  ground, Schafer hi-fi). Drop lowest-`prominence` past the cap (ADM `importance`). At most
  **one MUSIC** track (preserves today's single-background concept).
- **Volume:** `prominence` → `SceneLayer.volume`, **normalized so concurrent beds sum to a
  fixed ambience-bus budget** (all beds together ≤ old `BED_VOLUME≈15`, split by relative
  prominence) — prevents three beds becoming mud. One-shots a notch above (pool ceiling
  ≈`ONESHOT_VOLUME≈25`).
- **Ducking (engine-side, not LLM):** narrator TTS is always the sidechain trigger. v1 has
  no real-time sidechain → approximate with a **fixed −6…−9 dB ambience-bus offset** vs the
  page audio (page stays 1.0). Dialogue-clearance EQ on beds = later feature.
- **One-shot density:** `density_per_min` → `OneShotScheduler.schedule(window, freq, seed)`
  (deterministic). Non-repetition from small libraries: per-fire jitter (pitch/vol/pan, as
  mixer gains them), weighted sample pools per key (Syrinscape "Element Playlist"), the
  existing `seed`. Add an engine-side **polyphony cap**.
- **Intensity → vertical layering:** scene `intensity` is the single dial — per-source
  `intensity` picks variants; scene `intensity` **gates pools** (high-tier one-shot pools
  only at `scene.intensity ≥ tier`).

---

## 4. Seamless transitions

- **Crossfade beds:** outgoing beds fade out / incoming fade in over `fade_*_ms`,
  `equal_power` default. Realized as per-input volume ramps.
- **Carry-over:** `transition.carry_over` = keys in *both* adjacent scenes (rain persists
  across a cut). A carried bed is **not** re-faded — same asset instance continues, target
  prominence just eases. Deterministic selection guarantees the same file both sides.
- **Sound bridge (optional):** next scene's signature one-shot (soundmark, e.g. a bell)
  pre-enters before the boundary.

### 4.1 The "bake per block" complication (the hard part)
Scene spans straddle block boundaries.
- **Boundary inside a block** → both scenes in one `mixSoundscape` call; crossfade = two
  overlapping ramped inputs. Easy once per-input fade exists.
- **Boundary at a block edge** → tail in block N, head in N+1, baked separately. Each block
  bake takes a **boundary context** = `{effect_key, prominence}` active at its start/end
  (from the neighbor's trailing scene). Carried beds start at full prominence at the head
  (no fade-in pop). Because selection is deterministic, both sides use the same file → a
  block join is gapless if start prominences match. Boundary context is computed once at
  project level (scenes are project-scoped, offsets absolute).

### 4.2 Mixer gaps & minimal v1 changes
`mixSoundscape` (`AudioMixingRepository.java:228`) today: parallel inputs, **mixer-wide**
loop (so one-shots wrongly repeat), per-input start + static volume only. The zeroonezero
lib has no per-input loop/end/fade/duck/pan.

**v1 strategy — pre-render each per-window bed clip** (loop-to-fill + head/tail fade + duck
gain baked in) using the stitch primitives the app already has, then hand **static** inputs
to an essentially unchanged `mixSoundscape`. This avoids forking the library and confines
the change to `AudioMixingRepository` + `SoundscapeInputBuilder`. (v2: patch the lib for
true per-input loop / time-varying gain / sidechain.)

| Need | Now | v1 change |
|---|---|---|
| Per-input loop-to-fill | mixer-wide only → one-shots repeat | pre-render bed to window length; stop mixer-wide loop |
| Per-input end/trim | none | same pre-render trims beds; one-shots already point sources |
| Crossfade ramp | static volume | bake head/tail gain envelope into the per-window bed clip |
| Duck under narration | none | fixed −N dB bus gain on every non-narration input at render |
| Pan / pitch jitter | none | defer; distance = volume only in v1 |

---

## 5. Mapping to existing code

**Flow:** LLM scene graph → `Scene`/`SceneLayer` (+ new bundle tables) → resolver rewrite →
`SoundscapeInputBuilder` → `mixSoundscape`.

### Reused as-is
- `Scene` — byte span + V-A + atmosphere + intensity + uid; scalar mood fields persist here.
- `SceneLayer` — **already a per-scene list**; the multi-source fix is just *inserting more
  rows per scene*. No schema change.
- `OneShotScheduler`, `TimelineMapper` — pure, unchanged.
- `SoundscapeInput` — reused; `SoundscapeInputBuilder.build(...)` extended to take boundary
  context + mark carried-over beds.

### Changes
- **`AmbienceAsset`** +column `bundle_id` (FK → `SoundBundle`); existing rows backfill to
  `core`.
- **New `SoundBundle` entity + DAO**; new **`BundleRepository`** (reads `SoundBundle` +
  Play Billing entitlement) → owned catalog.
- **`SoundscapeSelector` — rewritten:** `selectLayers(SceneMood)` (1 bed + ≤2 one-shots) →
  `resolveLayers(SceneGraph, ownedCatalog)` (N beds + N pools, one spec per source).
  Keeps the pure/deterministic contract + the `nearestByVa`/`nearestIntensityVariant`
  helpers; removes the "exactly one bed" arity; adds caps + pool-thresholding + prominence
  normalization.
- **`SceneMood` → `SceneGraph`** value type (gains `List<SourceSpec>`).
- **New `LlmSceneGraphAnalyzer`** (sibling of `LlmSceneAnalyzer`) + **new strict schema
  POJO `SoundscapeGraphResponseSchema`** in `data/network/` (modeled on
  `CharacterLinesResponseSchema`; `effect_key` enum built at request time from owned bundles).
- **`AmbienceManifestParser`** extended for bundle headers.
- **`AudioMixingRepository`** — add per-window bed pre-render (loop-to-fill + fade + duck);
  wire boundary context.
- **DB → `version = 9`, real `MIGRATION_8_9`** (codebase writes additive migrations; do not
  rely on destructive fallback).

### Key files
`data/analysis/SoundscapeSelector.java` (rewrite) ·
`data/local/entities/{Scene,SceneLayer,AmbienceAsset}.java` ·
`data/analysis/{SoundscapeInputBuilder,OneShotScheduler,TimelineMapper}.java` ·
`data/repository/{SoundscapeInput,AmbienceManifestParser,AmbienceLibraryRepository,AudioMixingRepository}.java` ·
`data/local/AudiobookProjectDatabase.java` (v9 + `MIGRATION_8_9`) ·
`assets/ambience/manifest.json` → Core `bundle.json` ·
new `data/network/SoundscapeGraphResponseSchema.java`, new `data/repository/BundleRepository.java`,
new entity `data/local/entities/SoundBundle.java`.

---

## 6. Open questions / risks (need product-owner decisions)

1. **Monetization:** per-pack buy-forever IAP (Play Billing only, no backend) vs per-genre
   subscription (higher LTV, needs the planned backend). Gates who writes `owned`.
2. **IAP packaging:** bundled-but-locked (simple, inflates APK per expansion) vs
   download-on-purchase (lean APK, needs CDN+backend). Acceptable install-size ceiling?
3. **Free vs paid genres:** proposed Core+Fantasy free; Sci-Fi/Western/Romantasy IAP. Is
   **Modern** free (broadest funnel) or paid?
4. **Project genre source:** user-picked at creation, auto-detected (extra LLM classify
   call), or both-with-override? The LLM needs it to scope keys.
5. **Asset sourcing/licensing:** §1.2 lists *types*; real CC0/PD (or licensed) files must be
   sourced + provenance-verified per the manifest gate. Who curates each pack; licensing
   budget? (Licensing-hygiene memory makes this load-bearing.)
6. **Mixer depth for v1:** accept the pre-render-per-window approach (extra render pass +
   temp files per bake) or invest now in patching `android_audio_mixer` for true per-input
   loop/fade/duck?
7. **Block-join seamlessness for v1:** do the full boundary-context machinery, or accept a
   small seam at block joins (crossfade only within-block) and defer? How audible is it?
8. **Loudness validation:** 3 beds + 2 pools + narrator is a lot; the −N dB bus offset is a
   guess. Needs a real listening test before locking §3.2 numbers.
9. **One-shot variant pools:** non-repetition assumes several files per key; today most keys
   have one. Author variant pools or accept repetition in v1?

---

## Appendix — separate immediate bug (silence)

Independent of this redesign, the current bake is reportedly silent (only voices). Most
likely the `inputs` list is empty: **no scenes persisted** for the project under test (scene
detection is a separate pass in `ProcessTextFileViewModel.runSceneDetection`; a project
chunked before it, or `bookSourceId < 0` at persist, yields zero layers), or bed volume
15/100 is buried under speech. Confirm via logcat (`mixSoundscape: added narration` with no
bed `addDataSource`) before fixing. The redesign subsumes this once selection produces
layers, but a quick confirmation is worth doing first.
