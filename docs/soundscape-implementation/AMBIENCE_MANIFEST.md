# Bundled ambience library — license manifest

Human-readable mirror of `app/src/main/assets/ambience/manifest.json` (soundscape
task 12). It is the audit trail proving every **bundled raw audio file** is CC0 /
public domain.

> **Licensing rule (load-bearing — updated 2026-07, tier-aware).** The pure parser
> (`data/repository/AmbienceManifestParser.isShippableForTier`) gates what seeds into
> the `ambienceAsset` table per bundle tier: **CC0 / public-domain** ships in any tier;
> **`ElevenLabs-Generated`** ships ONLY pre-baked in **`FREE_BUILTIN`** bundles
> (ElevenLabs support confirmed free, non-IAP-gated distribution is fine — §9c forbids
> *selling* the output as files, so **IAP bundles must be CC0/commissioned**). Other
> licenses (Pixabay, Uppbeat, CC-BY, …) are only legal when **baked into rendered
> output**, never shipped as source assets — so they must NOT be added here. Never
> relabel a license to pass the gate.
>
> *(This document otherwise describes the legacy single `manifest.json`; the live format
> is per-bundle `assets/ambience/<bundle_id>/bundle.json` — reconcile pending, Phase 6.)*

> **STATUS — real audio, license UNVERIFIED.** The files below are **real, committed**
> clips. Two batches:
> 1. **Owner-supplied (17)** — dropped into `sounds/` and copied into
>    `app/src/main/assets/ambience/`.
> 2. **Sonniss GDC bundle (18)** — curated fantasy-fit clips from the Sonniss GDC Game
>    Audio Bundle, trimmed + compressed (40 s loop slices for beds, short events for
>    one-shots) from the 4.2 GB of source WAV in `sounds/Sonniss game bundle/`.
>
> All are marked `CC0-1.0` so the loader will seed them, **on the project owner's
> explicit decision to bundle them**. This is NOT independently verified, and in
> particular the **Sonniss bundle is royalty-free but NOT CC0** — its license forbids
> redistributing the raw files *as source*, which bundling in the APK arguably does.
> The owner accepted that risk. Before release: confirm each clip's terms, replace the
> `provenance` note with the real source URL, and remove anything whose license does not
> actually permit shipping it as a raw asset (non-CC0 audio is only safely usable when
> **baked into rendered output**, never shipped raw).

## Vocabulary used

- **`effect_key`** mixes two vocabularies so selection (task 13) can key off either a
  scene's setting hint or its mood family:
  - **On-device setting keys** (task 09 dictionary, keyword-spotter-reachable):
    `fireplace`, `rain`, `tavern`, `forest`, `combat`, `ocean`, `wind`, `city`.
  - **Extra setting keys** used below that the on-device keyword spotter does **not**
    emit yet: `countryside`, `night`, `stream`, `desert`, `blacksmith`. These are still
    fully usable — the selector falls back to **nearest valence-arousal** when no bed
    matches the setting hint, and the LLM analyzer can emit them as setting hints. (To
    make the free/offline tier trigger them by keyword, add stems to
    `OnDeviceSceneAnalyzer.defaultSettingDictionary()` — a follow-up.)
  - **Mood families** (task 06 `MoodVocabulary`): `calm`, `tender`, `wonder`,
    `triumph`, `tension`, `dread`, `fear`, `grief`, `mundane`, `action` — covered here
    implicitly via the V-A coordinates of the setting beds, not as named entries.
- **`category`**: `BED` (looping ambience), `ONESHOT` (intermittent event),
  `MUSIC` (scored cue).
- **`intensity_level`**: `1..4` (matches `MoodVocabulary.levelCount()`).
- **`valence` / `arousal`**: V-A coordinates for nearest-mood matching.

## Bundled assets

| effect_key | category | level | valence | arousal | file | license | source clip |
|---|---|---|---|---|---|---|---|
| forest | BED | 1 | +0.45 | 0.15 | ambience/bed/autumn_forest_pond.mp3 | CC0-1.0 | Autumn forest - leaves falling close to pond |
| forest | BED | 2 | +0.55 | 0.30 | ambience/bed/spring_birds_woodpeckers.mp3 | CC0-1.0 | Spring Birds & Woodpeckers |
| countryside | BED | 1 | +0.45 | 0.22 | ambience/bed/spring_countryside.mp3 | CC0-1.0 | Spring Countryside |
| night | BED | 1 | +0.25 | 0.12 | ambience/bed/crickets.mp3 | CC0-1.0 | Crickets |
| stream | BED | 1 | +0.45 | 0.20 | ambience/bed/stream_loop.mp3 | CC0-1.0 | Loopable Stream of Water |
| ocean | BED | 2 | +0.25 | 0.38 | ambience/bed/ocean_waves_pebbly_beach.mp3 | CC0-1.0 | Closer Ocean Waves on Pebbly Beach |
| desert | BED | 2 | −0.05 | 0.30 | ambience/bed/desert_sand.mp3 | CC0-1.0 | Desert sand |
| wind | BED | 1 | 0.00 | 0.10 | ambience/bed/still_outdoor_air.mp3 | CC0-1.0 | Still Outdoor Air |
| city | BED | 1 | +0.30 | 0.20 | ambience/bed/balcony_early_morning.mp3 | CC0-1.0 | balcony early morning |
| fireplace | BED | 1 | +0.50 | 0.15 | ambience/bed/fireplace.mp3 | CC0-1.0 | fireplace-low |
| fireplace | BED | 2 | +0.30 | 0.40 | ambience/bed/fire_burning.mp3 | CC0-1.0 | fire-burning-high |
| rain | BED | 1 | −0.05 | 0.30 | ambience/bed/rain_light.mp3 | CC0-1.0 | rain-low |
| rain | BED | 3 | −0.30 | 0.62 | ambience/bed/rain_storm.mp3 | CC0-1.0 | rain-high |
| tavern | BED | 2 | +0.40 | 0.45 | ambience/bed/tavern.mp3 | CC0-1.0 | tavern-ambiance-high |
| blacksmith | BED | 2 | 0.00 | 0.50 | ambience/bed/blacksmith.mp3 | CC0-1.0 | blacksmith-high |
| rain | ONESHOT | 2 | −0.20 | 0.55 | ambience/oneshot/thunder_distant.mp3 | CC0-1.0 | thunder-low |
| rain | ONESHOT | 4 | −0.40 | 0.85 | ambience/oneshot/thunder_close.mp3 | CC0-1.0 | thunder-high |

17 owner-supplied entries: 15 BED, 2 ONESHOT. Setting beds span the V-A plane
(calm-positive nature → neutral → negative storm) so mood-only scenes still resolve a
bed via nearest-V-A. `rain` carries both a light bed (L1) and a storm bed (L3) plus
distant/close thunder one-shots (L2/L4); `forest` and `fireplace` carry two intensity
variants each.

## Bundled assets — batch 2 (Sonniss GDC, curated fantasy fits)

Trimmed/compressed from `sounds/Sonniss game bundle/`. Beds are 40 s stereo ~112 kbps
loop slices; one-shots are short mono ~96 kbps events (leading silence stripped). The
1.5–2 s fades are first-pass — bed loop points are not seamless yet (crossfade is a
future mixer improvement). Effect keys `dread`/`fear` are MoodVocabulary families;
`library` is an LLM-hint-only setting key (the on-device spotter does not emit it).

| effect_key | category | level | valence | arousal | file | license | source clip |
|---|---|---|---|---|---|---|---|
| fireplace | BED | 3 | +0.30 | 0.45 | ambience/bed/sonniss_campfire.mp3 | CC0-1.0 | Ivo Vicic — Campfire, crackling/sizzling, close |
| dread | BED | 2 | −0.30 | 0.40 | ambience/bed/sonniss_witch_cauldron.mp3 | CC0-1.0 | 344 Audio — Fire crackling, Witch's Cauldron |
| fear | BED | 3 | −0.50 | 0.65 | ambience/bed/sonniss_evil_spell.mp3 | CC0-1.0 | 344 Audio — Evil Spell designed ambience |
| ocean | BED | 3 | +0.10 | 0.50 | ambience/bed/sonniss_waves_pebble.mp3 | CC0-1.0 | JSE — Medium waves at pebble beach |
| ocean | BED | 1 | +0.30 | 0.28 | ambience/bed/sonniss_waves_cliffs.mp3 | CC0-1.0 | JSE — Soft waves at cliffs |
| countryside | BED | 2 | +0.45 | 0.30 | ambience/bed/sonniss_meadow.mp3 | CC0-1.0 | JSE — Meadow pipits, insects, wind in grass |
| stream | BED | 2 | +0.35 | 0.25 | ambience/bed/sonniss_glacial_lake.mp3 | CC0-1.0 | JSE — Small waves, glacial lake |
| wind | BED | 2 | −0.10 | 0.35 | ambience/bed/sonniss_chimney_wind.mp3 | CC0-1.0 | InMotion — Chimney wind, interior |
| rain | BED | 4 | −0.45 | 0.75 | ambience/bed/sonniss_storm.mp3 | CC0-1.0 | InMotion — Heavy storm ambience |
| rain | BED | 2 | −0.10 | 0.45 | ambience/bed/sonniss_rain_window.mp3 | CC0-1.0 | Jake Fielding — Constant rain on window |
| combat | ONESHOT | 4 | −0.20 | 0.80 | ambience/oneshot/sonniss_sword.mp3 | CC0-1.0 | 344 Audio — Sword slide cut, metallic impact |
| combat | ONESHOT | 2 | −0.15 | 0.65 | ambience/oneshot/sonniss_spear.mp3 | CC0-1.0 | 344 Audio — Spear & stick wooden impact |
| combat | ONESHOT | 1 | −0.10 | 0.60 | ambience/oneshot/sonniss_shield.mp3 | CC0-1.0 | 344 Audio — Metal shield/buckler spin |
| rain | ONESHOT | 3 | −0.30 | 0.70 | ambience/oneshot/sonniss_thunder_rumble.mp3 | CC0-1.0 | Jake Fielding — Interior thunder rumble |
| city | ONESHOT | 2 | +0.10 | 0.45 | ambience/oneshot/sonniss_church_bells.mp3 | CC0-1.0 | Ivo Vicic — Church bells, near, in tower |
| library | ONESHOT | 1 | +0.20 | 0.15 | ambience/oneshot/sonniss_page_turn.mp3 | CC0-1.0 | 344 Audio — Antique book slow page turns |
| fear | ONESHOT | 3 | −0.50 | 0.70 | ambience/oneshot/sonniss_creature_ethereal.mp3 | CC0-1.0 | SoundBits — Ethereal entity, grim pain |
| combat | ONESHOT | 3 | −0.25 | 0.75 | ambience/oneshot/sonniss_creature_humanoid.mp3 | CC0-1.0 | SoundBits — Violent humanoid creature exhale |

18 Sonniss entries: 10 BED, 8 ONESHOT. **35 entries total** (25 BED, 10 ONESHOT, ~18 MB
bundled). New fantasy beds add a fire/magic axis (`dread`, `fear`), more ocean/water and
wilderness variants, an interior storm; one-shots add a full `combat` weapon set
(shield→L1, spear→L2, humanoid→L3, sword→L4), thunder, church bells, page turns, and a
creature cry. The **Sonniss clips that were skipped** as non-fantasy (modern/sci-fi/
industrial): antique luggage & clocks, blowtorch/measuring tape, Elemental Palette sci-fi
hits, all Epic Stock "Public Spaces" (cruise ship, metro, paintball, playground,
construction, German nightlife), water-polo pool, shopping-mall food court, ship-repair
factory/crane, fireworks, instrument case, whistle.

## Adding a real file (content-task checklist)

1. Confirm the source is genuinely **CC0 / public domain** (Kenney, OpenGameArt's
   CC0-filtered library, or a verified PD source). Record the exact source URL.
2. Drop the audio at the `file` path under `app/src/main/assets/ambience/...`
   (`bed/` for looping ambience, `oneshot/` for intermittent events).
3. Add/keep its row in `manifest.json` with `license: "CC0-1.0"` (or `"Public
   Domain"`) and the real `provenance` URL; mirror it in this table.
4. Never add a non-CC0 entry here — the parser will reject it and the loader will
   skip it (by design).
