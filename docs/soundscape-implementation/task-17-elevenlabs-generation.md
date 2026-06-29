# Task 17 — ElevenLabs generation + dedup cache (BYO-key)

**Phase:** D · **Depends on:** 11, 13 · **State:** Open

## Goal
For users who supply their own ElevenLabs API key, generate ambience instead of
(or in addition to) the bundled library: prompt → instrumental/SFX → cache as a
per-project `AmbienceAsset`, deduped so each distinct (atmosphere, intensity)
generates once per book.

## Context
- BYO-key pattern already exists for OpenAI: key in `SharedPreferences`, requests
  via `OkHttpSingleton`, results via `ApiResponseListener`. Mirror it for
  ElevenLabs (separate stored key, e.g. `elevenlabs_API_key`).
- Endpoints (verify current before shipping — mid-2026):
  - SFX: `POST /v1/sound-generation` (prompt-driven ambience, ~$0.12/min).
  - Music: `POST /v1/music/compose` (prompt + `music_length_ms`,
    `force_instrumental:true`, ~$0.15/min).
- Licensing: BYO-key means the user's account holds the commercial license — OK.
  Do NOT use Suno/Udio (no official API + litigation), MusicGen weights (CC-BY-NC),
  AIVA (no output ownership).

## Scope
- Request POJOs `data/network/ElevenSfxRequest.java`,
  `data/network/ElevenMusicComposeRequest.java` (+ Gson serialization).
- `data/repository/AmbienceGenerationRepository.java`:
  - `String buildPrompt(String genre, String description, String primaryAtmo,
    String secondaryAtmo, int intensityLevel)` — pure, testable: composes a clear
    instrumental/ambience prompt from the scene + book genre.
  - `generateForAtmosphere(projectId, effectKey, intensityLevel, prompt,
    durationMs, listener)` — calls the API, writes the returned audio to internal
    storage, inserts an `AmbienceAsset(source="GENERATED", project_id=...,
    provenance=seed/params)`.
  - **Dedup:** before calling, check for an existing GENERATED asset for
    `(projectId, effect_key/atmosphere, intensity_level)` (task 11 DAO); if found,
    REUSE it — do not regenerate. Keeps a whole book to ~10–20 generations.
  - Background job (executor/listener); on failure or while in-flight, callers
    fall back to the bundled asset for that atmosphere (task 13).

## RED (`app/src/test/java/.../AmbienceGenerationTest.java`, pure JUnit)
1. `buildPrompt` includes genre + atmosphere words + an instrumental/ambience
   instruction; a fantasy genre yields a fantasy-flavored prompt, sci-fi yields
   sci-fi (assert on substrings derived from inputs).
2. Request POJOs serialize to the expected JSON shape (model, prompt,
   `force_instrumental`, length).
3. **Dedup decision** factored as a pure function `shouldGenerate(existingAssets,
   effectKey, level)` → false when a matching GENERATED asset exists, true
   otherwise.
Confirm RED.

## GREEN / REFACTOR
Implement; keep `buildPrompt` + `shouldGenerate` pure. The HTTP call + file write +
DB insert are glue (compile gate; do not hit the network in tests).

## Gotchas
- Generation latency ~30–60 s → never block playback; run as a background job and
  fall back to the bundled bed meanwhile.
- Re-verify ElevenLabs endpoints/prices/terms before shipping (snapshots age).
- Store the seed/params in `provenance` for reproducibility + license records.

## Done when
Pure tests green; compile gate green; index row → Closed; handoff log appended
(record the exact endpoints/params used + the dedup key).
