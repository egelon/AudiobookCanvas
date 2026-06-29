# Task 06 — MoodVocabulary util

**Phase:** B · **Depends on:** none · **State:** Open

## Goal
A pure, dependency-free representation of mood: the valence–arousal (V-A) space,
a small controlled vocabulary of atmosphere families anchored in that space,
quantization of an arbitrary V-A point to the nearest family, and a mapping from
arousal to a discrete intensity level. Used by both scene analyzers and by asset
selection.

## Background (enough to implement)
- **Valence** = unpleasant(−1) ↔ pleasant(+1). **Arousal** = calm(0) ↔ intense(1).
- A scene's mood is a `(valence, arousal)` point. An **atmosphere family** is a
  named region with an anchor point, e.g. (tune names/anchors as constants):
  `calm`(v+0.6,a0.15), `tender`(v+0.7,a0.35), `wonder`(v+0.5,a0.6),
  `triumph`(v+0.7,a0.85), `tension`(v−0.4,a0.6), `dread`(v−0.7,a0.5),
  `fear`(v−0.6,a0.9), `grief`(v−0.7,a0.2), `mundane`(v0.0,a0.3),
  `action`(v−0.1,a0.95). (~8–12 families.)
- **Intensity level** 1..N (default N=4) is bucketed from arousal: e.g. arousal
  `[0,0.25)→1, [0.25,0.5)→2, [0.5,0.75)→3, [0.75,1]→4`.

## Scope
`util/MoodVocabulary.java` (pure Java, no Android imports):
- `enum`/constants for the families with their `(valence, arousal)` anchors.
- `String nearestFamily(double valence, double arousal)` — Euclidean nearest
  anchor.
- `String[] atmospherePair(double v, double a)` — primary = nearest family,
  secondary = 2nd-nearest (for the `primary/secondary` atmosphere columns).
- `int intensityLevel(double arousal)` (and a configurable `levelCount`, default 4).
- `double[] anchorOf(String family)` (for reverse lookups in selection task 13).

## RED (`app/src/test/java/.../MoodVocabularyTest.java`, pure JUnit)
1. A point at a family's exact anchor → `nearestFamily` returns that family.
2. A point clearly in the high-arousal-negative-valence quadrant → returns
   `action`/`fear`/`tension` (assert it's one of the negative-high set), and is
   NOT `calm`/`tender`.
3. `atmospherePair` returns two DISTINCT families, primary = nearest.
4. `intensityLevel`: arousal 0.1→1, 0.4→2, 0.6→3, 0.95→4; boundary values land in
   the documented bucket.
Confirm RED.

## GREEN / REFACTOR
Implement with a simple anchor table + linear scan. Keep anchors as named
constants so they're easy to tune. No external deps.

## Done when
Unit tests green; compile gate green; index row → Closed; handoff log appended
(record the final family list + anchors + bucket thresholds — tasks 09, 10, 13
depend on these exact names/values).
