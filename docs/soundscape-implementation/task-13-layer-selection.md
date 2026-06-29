# Task 13 — Scene→layer selection + atmosphere dedup

**Phase:** C · **Depends on:** 06, 11 · **State:** Open

## Goal
Given a scene's mood + setting and the available `AmbienceAsset` catalog, pick the
`SceneLayer`s (which bed, which one-shots, volumes), reusing assets across scenes
that share an atmosphere (dedup). Pure decision logic.

## Scope
`data/analysis/SoundscapeSelector.java` (pure; takes plain lists/POJOs, no DB):
- `List<SceneLayerSpec> selectLayers(SceneMood scene, List<AmbienceAsset> catalog)`
  where `SceneMood = {valence, arousal, intensityLevel, settingEffectKey?,
  primaryAtmosphere, secondaryAtmosphere}` and `SceneLayerSpec = {assetId, role,
  volume, oneshotFrequencyPerMin?}`.
- **Bed selection:** among catalog BED assets, pick the one whose `effect_key`
  matches the scene's setting hint if present, else the nearest by V-A distance
  (reuse `MoodVocabulary.anchorOf` / Euclidean on (valence,arousal)); choose the
  variant at the scene's `intensity_level` (fallback to nearest available level).
- **One-shot selection:** 0–2 ONESHOT assets matching the setting/atmosphere;
  assign `oneshot_frequency_per_min` scaled by intensity (higher intensity → more
  frequent).
- **Volumes:** bed low (default ~15), one-shots a bit higher; clamp 0–100.
- **Dedup:** selection is deterministic on `(effect_key, intensity_level)`, so two
  scenes with the same atmosphere resolve to the SAME `assetId` → callers reuse the
  asset (the dedup is implicit in deterministic selection; document it).

## RED (`app/src/test/java/.../SoundscapeSelectorTest.java`, pure JUnit)
1. A calm scene (low arousal) selects a low-intensity bed; a high-arousal scene
   of the same setting selects a higher-intensity-level bed.
2. With an explicit `settingEffectKey="rain"`, the chosen bed's `effect_key` is
   `rain` even if another atmosphere is V-A-closer.
3. Without a setting hint, selection falls back to nearest-V-A bed.
4. **Determinism/dedup:** two `SceneMood`s with identical atmosphere+intensity
   return the SAME `assetId`(s).
5. Missing exact intensity variant → nearest available level chosen, never null.
Confirm RED.

## GREEN / REFACTOR
Implement; keep it pure and total (always returns at least a bed if the catalog
has any BED asset).

## Done when
Unit tests green; compile gate green; index row → Closed; handoff log appended
(record the volume defaults + intensity→frequency scaling chosen; task 16 mixer
consumes `SceneLayerSpec`).
