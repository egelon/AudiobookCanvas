# Task 09 — OnDeviceSceneAnalyzer (free, offline)

**Phase:** B · **Depends on:** 06 · **State:** Open

## Goal
Produce `SceneDraft`s from raw book text with **no LLM and no network** — the free
tier's analysis source. Two signals: WHICH setting (keyword spotting) and HOW
intense/what mood (lexicon sentiment), computed over a sliding window, smoothed,
and segmented only at safe boundaries.

## Scope (keep ALL logic pure/unit-testable — no Android, no Context)
`data/analysis/OnDeviceSceneAnalyzer.java` + helpers:
1. **Setting dictionary** — a `Map<String,List<String>>` of `effectKey →
   stems/words` (English first; structure for per-language later), e.g.
   `fireplace:[fire,hearth,campfire,flame]`, `rain:[rain,storm,thunder,downpour]`,
   `tavern:[tavern,inn,ale,alehouse]`, `forest:[forest,woods,trees,birds]`,
   `combat:[sword,battle,clash,blade,blood]`, `ocean:[sea,waves,ship,harbor]`,
   `wind:[wind,gale,blizzard]`. Load from a bundled JSON/asset in production, but
   expose a constructor that takes the map so tests inject a fixture.
2. **Sentiment** — a small lexicon-based valence scorer (VADER-style or AFINN-
   style; ship a compact word→score table; **do NOT use NRC** — licensing). Derive
   **arousal** from: density of strong/charged words, exclamation marks,
   ALL-CAPS ratio, and short-sentence cadence. Output `valence∈[-1,1]`,
   `arousal∈[0,1]`.
3. **Windowing** — slide a window of ~`WINDOW=400` tokens with ~15% overlap over
   the text. Per window: dominant `effectKey`(s) by hit count + `(valence,
   arousal)`.
4. **Smoothing** — EMA over the per-window V-A series (configurable alpha).
5. **Segmentation** — start a new scene when smoothed V-A crosses a threshold OR
   the dominant setting changes, **but snap boundaries to the nearest safe
   boundary** (paragraph break `\n\n`, else single `\n`) — never mid-paragraph.
   Emit a `SceneDraft` per segment with smoothed V-A and (optionally) the setting
   as a hint. Offsets are **byte** offsets into the source.

`analyze(...)` returns `List<SceneDraft>`; provide a pure entry
`List<SceneDraft> analyzeText(String source, Map<...> dict)` for tests.

## RED (`app/src/test/java/.../OnDeviceSceneAnalyzerTest.java`, pure JUnit)
1. **Setting:** a paragraph dense with `rain/thunder/storm` → its segment's
   dominant effect is `rain`; a `tavern/ale/inn` paragraph → `tavern`.
2. **Mood:** an upbeat passage yields valence > 0; a violent/fearful passage
   yields higher arousal than a calm descriptive passage.
3. **Boundaries:** every emitted `SceneDraft` boundary offset sits on a `\n`
   (paragraph/line) boundary — never inside a word.
4. **Coverage:** drafts are ordered, non-overlapping, and span `[0, byteLen]`.
5. **Determinism:** same input → identical output.
Confirm RED.

## GREEN / REFACTOR
Implement minimally; keep the lexicon/dictionary injectable. Production wiring
(loading the asset JSON via `Context`) is a thin wrapper — not unit-tested.

## Gotchas
- Output **byte** offsets (handoff §1). Compute them from UTF-8 lengths like task
  03; a token/char index is NOT a byte offset.
- Segmentation accuracy is inherently low — that's acceptable; the safe-boundary
  snap + smoothing are what keep it non-jarring. Do not over-fit.

## Done when
Unit tests green; compile gate green; index row → Closed; handoff log appended
(record window/overlap/alpha/threshold defaults + the shipped lexicon source).
