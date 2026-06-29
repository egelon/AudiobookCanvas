# Bundled ambience library — license manifest

Human-readable mirror of `app/src/main/assets/ambience/manifest.json` (soundscape
task 12). It is the audit trail proving every **bundled raw audio file** is CC0 /
public domain.

> **Licensing rule (load-bearing).** Only **CC0 / public-domain** audio may ship as a
> raw file inside the APK. The pure parser
> (`data/repository/AmbienceManifestParser`) enforces this: any entry whose `license`
> is not CC0/PD is **rejected** and never seeded into the `ambienceAsset` table. Other
> licenses (Pixabay, Uppbeat, CC-BY, …) are only legal when **baked into rendered
> output**, never shipped as source assets — so they must NOT be added here.

> **STATUS — placeholder audio.** The `.ogg` paths below are **placeholders**: the
> actual audio files are **not yet committed**. Sourcing/curating the real CC0 clips
> (and verifying each license at its source) is a **separate content task**. The
> manifest, the parser, and the first-run seeding loader are complete and tested;
> dropping the real files into `app/src/main/assets/ambience/...` (matching these
> paths) is all that remains for shipping audio.

## Vocabulary used

- **`effect_key`** mixes two vocabularies so selection (task 13) can key off either a
  scene's setting hint or its mood family:
  - **Setting keys** (task 09 on-device setting dictionary): `fireplace`, `rain`,
    `tavern`, `forest`, `combat`, `ocean`, `wind`, `city`.
  - **Mood families** (task 06 `MoodVocabulary`): `calm`, `tender`, `wonder`,
    `triumph`, `tension`, `dread`, `fear`, `grief`, `mundane`, `action`.
- **`category`**: `BED` (looping ambience), `ONESHOT` (intermittent event),
  `MUSIC` (scored cue).
- **`intensity_level`**: `1..4` (matches `MoodVocabulary.levelCount()`).
- **`valence` / `arousal`**: V-A coordinates for nearest-mood matching. Mood-family
  beds use the `MoodVocabulary` anchors; setting beds use plausible placeholder V-A.

## Bundled assets

| effect_key | category | level | valence | arousal | file | license | provenance |
|---|---|---|---|---|---|---|---|
| calm | BED | 1 | +0.6 | 0.15 | ambience/bed/calm_l1.ogg | CC0-1.0 | OpenGameArt (CC0 placeholder) |
| tender | BED | 2 | +0.7 | 0.35 | ambience/bed/tender_l2.ogg | CC0-1.0 | OpenGameArt (CC0 placeholder) |
| wonder | BED | 3 | +0.5 | 0.60 | ambience/bed/wonder_l3.ogg | CC0-1.0 | OpenGameArt (CC0 placeholder) |
| triumph | MUSIC | 4 | +0.7 | 0.85 | ambience/music/triumph_l4.ogg | CC0-1.0 | OpenGameArt (CC0 placeholder) |
| tension | BED | 2 | −0.4 | 0.40 | ambience/bed/tension_l2.ogg | CC0-1.0 | OpenGameArt (CC0 placeholder) |
| tension | BED | 3 | −0.4 | 0.60 | ambience/bed/tension_l3.ogg | CC0-1.0 | OpenGameArt (CC0 placeholder) |
| tension | BED | 4 | −0.4 | 0.80 | ambience/bed/tension_l4.ogg | CC0-1.0 | OpenGameArt (CC0 placeholder) |
| dread | BED | 3 | −0.7 | 0.50 | ambience/bed/dread_l3.ogg | CC0-1.0 | OpenGameArt (CC0 placeholder) |
| fear | BED | 4 | −0.6 | 0.90 | ambience/bed/fear_l4.ogg | CC0-1.0 | OpenGameArt (CC0 placeholder) |
| grief | MUSIC | 1 | −0.7 | 0.20 | ambience/music/grief_l1.ogg | CC0-1.0 | OpenGameArt (CC0 placeholder) |
| mundane | BED | 2 | 0.0 | 0.30 | ambience/bed/mundane_l2.ogg | CC0-1.0 | OpenGameArt (CC0 placeholder) |
| action | BED | 4 | −0.1 | 0.95 | ambience/bed/action_l4.ogg | CC0-1.0 | OpenGameArt (CC0 placeholder) |
| fireplace | BED | 1 | +0.5 | 0.15 | ambience/bed/fireplace_l1.ogg | CC0-1.0 | Kenney (CC0 placeholder) |
| rain | BED | 2 | −0.1 | 0.40 | ambience/bed/rain_l2.ogg | CC0-1.0 | Kenney (CC0 placeholder) |
| rain | BED | 3 | −0.3 | 0.60 | ambience/bed/rain_storm_l3.ogg | CC0-1.0 | Kenney (CC0 placeholder) |
| tavern | BED | 2 | +0.4 | 0.40 | ambience/bed/tavern_l2.ogg | CC0-1.0 | OpenGameArt (CC0 placeholder) |
| forest | BED | 1 | +0.4 | 0.20 | ambience/bed/forest_l1.ogg | CC0-1.0 | Kenney (CC0 placeholder) |
| combat | BED | 4 | −0.2 | 0.90 | ambience/bed/combat_l4.ogg | CC0-1.0 | OpenGameArt (CC0 placeholder) |
| ocean | BED | 2 | +0.2 | 0.35 | ambience/bed/ocean_l2.ogg | CC0-1.0 | Kenney (CC0 placeholder) |
| wind | BED | 2 | −0.2 | 0.40 | ambience/bed/wind_l2.ogg | CC0-1.0 | Kenney (CC0 placeholder) |
| city | BED | 2 | 0.0 | 0.45 | ambience/bed/city_l2.ogg | CC0-1.0 | OpenGameArt (CC0 placeholder) |
| rain | ONESHOT | 3 | −0.3 | 0.70 | ambience/oneshot/thunder.ogg | CC0-1.0 | Kenney (CC0 placeholder) |
| combat | ONESHOT | 4 | −0.1 | 0.95 | ambience/oneshot/sword_clash.ogg | CC0-1.0 | Kenney impact-sounds (CC0 placeholder) |
| forest | ONESHOT | 1 | +0.2 | 0.25 | ambience/oneshot/owl_hoot.ogg | CC0-1.0 | OpenGameArt (CC0 placeholder) |

24 entries: 19 BED, 3 ONESHOT, 2 MUSIC. All 10 mood families covered; all 8 task-09
setting keys covered; intensity variants present for `tension` (2/3/4) and `rain`
(2/3).

## Adding a real file (content-task checklist)

1. Confirm the source is genuinely **CC0 / public domain** (Kenney, OpenGameArt's
   CC0-filtered library, or a verified PD source). Record the exact source URL.
2. Drop the audio at the `file` path under `app/src/main/assets/ambience/...`.
3. Add/keep its row in `manifest.json` with `license: "CC0-1.0"` (or `"Public
   Domain"`) and the real `provenance` URL; mirror it in this table.
4. Never add a non-CC0 entry here — the parser will reject it and the loader will
   skip it (by design).
