# Premium cloud voices (Soniox, ElevenLabs), ElevenLabs scene sounds, a key vault, and GPT-6.2 Sol — design

Date: 2026-12-02. Status: approved in conversation with the owner; this document is the written record.

## Intent

The owner wants expressive, emotional narration (angry, sad, whispering, laughing, gasping…) from
cloud voices, paid with their OWN API keys for now. A comparison of cloud TTS providers
(2026-12-02, official pricing and docs, verified per fact) picked two:

- **Soniox** `tts-rt-v2`: about $14 per million characters, 13 named emotions plus many non-verbal
  tags (laughs, sighs, gasps, sobs…), speaks Bulgarian; tags are English and documented to work on
  text in any language.
- **ElevenLabs** Eleven v4 (`eleven_v4`): $80 per million characters, the most expressive, free-text
  audio tags (`[whispering]`, `[sighs]`, `[crying]`…), speaks Bulgarian.

ElevenLabs also generates sound effects from text, so with an ElevenLabs key the owner also wants it
as a scene-sound source next to the packs and on-phone generation.

All API keys must be stored so other apps cannot read them, every key must be checkable with a
"Validate key" button, and book analysis moves from `gpt-5.4` to OpenAI's current model.

**Later, not now:** the owner plans to sell credits that are burned on cloud providers through the
owner's own keys. That needs a small server that holds the keys and counts credits (a key built into
the APK can be extracted, and `app/CLAUDE.md` forbids shipping one; Google Play also takes 15% of
in-app sales). Nothing in this change may assume that model, and nothing should make it harder: keep
each provider's HTTP call behind one small class so a later proxy can replace the base URL and auth.

## Goals

1. Two new voice engines, **Soniox** and **ElevenLabs**, selectable in Settings → Voice engine as
   "premium" choices (premium = runs on the user's own paid key; no purchase gate).
2. Each line's existing mood and performance events become the provider's emotion and non-verbal
   tags, so dialogue is acted; narration stays plain.
3. **ElevenLabs as a scene-sound source**: a third Settings → Soundscape → Sound source choice.
4. **A key vault**: every API key (OpenAI, OpenRouter, Gemini, Soniox, ElevenLabs) encrypted with an
   Android Keystore key, kept out of backups and device transfer.
5. **Validate key** for the Soniox and ElevenLabs keys, like the existing ones.
6. **Book analysis and translation on `gpt-6.2-sol`** (owner's choice over `gpt-6.2-astra`).

## Non-goals

- Credits, in-app purchase of voices, or any key built into the app.
- Replacing the OpenAI voices. OpenAI's speech models (`gpt-4o-mini-tts`, `tts-1`, `tts-1-hd`) shut
  down on 2027-01-06 and their replacement is Realtime-API only; that is a separate change. Leave the
  OpenAI voice engine as it is.
- Gemini, Inworld, Cartesia, Azure or other providers.
- Voice cloning, per-character voice design, or browsing the providers' full voice libraries.
- Reviving the June 2026 `feature/voice-synthesis-routing` router (rejected approach, see below).

## Anti-goals (would make this a failure even if it works)

- A key readable by another app, written to a log, or present in a backup.
- A scene baked with a mix of cloud and Android voices, or silently baked with the Android voice
  when the user chose a paid voice (they would think they got what they paid for).
- Paying twice for the same line: a voiced line is cached and never sent again unless what the
  provider receives changes, or the user switches Voice engine (accepted, see "Switching engines
  re-buys"). A paid sound is never bought again automatically.
- An empty or rejected account hammered by automatic generation for the rest of a run.
- Breaking any existing engine, the clip cache rules, or the on-phone sound generator.

## Approaches considered

1. **Extend the existing patterns (chosen).** Soniox and ElevenLabs become two more `VoiceMode`s
   beside ON_DEVICE / LOCAL_NEURAL / KITTEN / OPENAI, dispatched where the scene job already
   dispatches per mode (`SceneAudioOrchestrator.renderFor`, `clipModeKey`, the synthesis switch).
   ElevenLabs sounds become a third sound source reusing the on-phone generator's flow. One
   key-vault class serves every key. Trade-off: adds cases to code that already handles four engines
   and two sources, but changes nothing that works today.
2. **Revive the June voice-routing design** (`VoiceSynthesizer` interface + `SynthesisRouter`).
   Cleaner for many future providers, but it rewrites the scene job's engine handling for all four
   existing engines (clip-cache keys, Kitten heat/battery gates, fallbacks): high regression risk for
   no visible gain, and the June code targeted the per-block audio deleted in Phase 5.
3. **Keys via `EncryptedSharedPreferences`** (`androidx.security:security-crypto`). Rejected: every
   API in that library was deprecated in 1.1.0 and Google says there will be no further releases
   (developer.android.com/privacy-and-security/cryptography). The official direction is the
   platform Keystore directly, which is what this design uses.

The owner chose approach 1 with an own Keystore wrapper.

## Decisions

### Voice engines

- **One repository per provider (owner decision, 2026-12-02): stick to the architecture.** Each
  engine gets its own dedicated repository in `data/repository/`, the way the other engines do
  (`GptApiRepository` for OpenAI, `LocalTtsRepository` for Supertonic, `KittenTtsRepository` for
  Kitten): suggested `SonioxTtsRepository` and `ElevenLabsTtsRepository`. Each owns its provider's
  HTTP calls through `OkHttpSingleton`, runs off the caller's thread and reports through a listener
  (`data/listeners`), and also owns its key check (like `GptApiRepository.validateApiKey`).
  `SceneAudioOrchestrator` only dispatches to them per mode; no provider HTTP code lives in the
  orchestrator, the view models or the views. Their request/response POJOs go in `data/network/`.
  The ElevenLabs sound effects calls are not part of the TTS repository: see "ElevenLabs scene
  sounds".
- **Selection.** `voice_engine` gains two values (suggested `soniox`, `elevenlabs`), shown in the
  Voice engine list as premium options, e.g. "Soniox (premium, your key)". The resolver
  (`VoicePreferences.resolveMode` / `engineValueFor`) gains the two modes.
- **Models.** Soniox `tts-rt-v2` over its REST API (`POST https://tts-rt.soniox.com/tts`, JSON body,
  `Authorization: Bearer <key>`, audio bytes in the response). ElevenLabs `eleven_v4` over its
  text-to-speech endpoint (header `xi-api-key`). Builder: confirm the request fields, the output
  format, and the per-request character limits on the official API references before coding;
  long lines must be split or rejected per those limits.
- **Voices per character.** Each provider gets a curated pool of male and female voices, assigned
  round-robin by gender at roster time exactly like `VoicePreferences.openAiVoiceForGender` /
  `SupertonicVoices` / `KittenVoices` (a `SonioxVoices` and an `ElevenLabsVoices` class), and
  changeable on the character screen as today. Pools contain only voices every account can use
  (Soniox built-in voices; ElevenLabs default/premade voices that need no library add), each with a
  gender. Builder picks the voices from the official lists.
- **Emotion rendering.** In `renderFor`, the two modes render the line's mood and inline events
  (`PerformanceTags.MOODS` / `EVENTS`) into the provider's tags, mapped to the closest documented
  tag per provider (e.g. mood `angry` → Soniox `[angry]`; event `<laugh>` → Soniox `[laughs]`,
  ElevenLabs `[laughs]`; `<gasp>` → `[gasps]`). A mood or event with no documented equivalent is
  dropped; `mundane` gets no tag; emphasis delimiters are removed. Narration lines speak plain
  text, as today. A translated line gets the mood tag only (as Kitten does). Tags are English inside
  any language, as both providers document. The free-text `emotion` direction (OpenAI's) is NOT
  used: the shared mood/event vocabulary is tested, predictable, and tags are billed as
  characters. The mapping is a pure, JVM-tested function per provider (in `PerformanceTags` or a
  sibling).
- **Clip cache.** `clipModeKey` gives each mode its own key including the model (suggested
  `SONIOX/tts-rt-v2`, `ELEVENLABS/eleven_v4`); the rendered text with tags is the clip key's text, so
  a changed mood re-voices only that line. `gcLiveModes` and the GC live set work unchanged through
  `renderFor` and `clipModeKey` (the existing rule: both sites use the same helpers).
- **Switching engines re-buys (owner decision, 2026-12-02).** The clip sweep stays as it is: after
  a switch of Voice engine (ElevenLabs ↔ Soniox, or to any other engine), the next scene job's
  sweep removes the previous engine's clips in the shared folder, and switching back pays for those
  lines again. Characters keep their single `voice` column, so a voice picked under one premium
  engine is not remembered under the other. The owner accepted this cost over a live-set and schema
  change; say it in one line where the premium engines are chosen (e.g. "Switching engine later
  voices the book again").
- **Concurrency and retries.** Cloud voice requests share the existing budget and retry rule of
  the OpenAI path (`MAX_CONCURRENT_TTS`, 429/5xx retries honoring `Retry-After`, capped back-off).
  Builder: check each provider's documented concurrency per plan and lower the cap per provider if
  a typical plan allows fewer.
- **No silent fallback (owner decision).** Unlike LOCAL_NEURAL and KITTEN, which fall back to the
  Android voice when their model is not ready, a job whose preferred mode is SONIOX or ELEVENLABS
  never falls back. Missing key, unvalidated key, a rejected key (401/403), exhausted quota or
  credits, or a line that still fails after retries: the scene is NOT baked, and the scene shows an
  error naming the provider and the reason (e.g. "ElevenLabs: out of credits"). Clips already voiced
  stay cached, so a retry after topping up pays only for what is missing. Respect the existing
  synthesis rules (no incomplete page, error bodies never written to a clip path). How the error is
  shown and what automatic generation does next: see "Premium failures" below.

### ElevenLabs scene sounds

- **Selection.** `sound_source` gains a third value (suggested `elevenlabs`). It can be chosen only
  when an ElevenLabs key is stored and validated; `SoundscapePreferences` and
  `SettingsFragment.setUpSoundSource` follow the pattern of the `generate` choice.
- **Flow.** Same as on-phone generation (`SoundGenRepository` / `SceneSoundSource`): one sound per
  book and cue key, reused by every scene; prompts from `SoundGenPrompts` (including the p4
  no-voice-words rule); automatic scene audio waits for the genre exactly as for on-phone
  generation (`SoundGenPolicy`, `ProcessTextFileViewModel.autoEnqueueSceneAudio`). Following the
  same one-repository-per-provider rule, the ElevenLabs sound calls get their own repository
  (suggested `ElevenLabsSoundRepository`, replacing the unused `AmbienceGenerationRepository`),
  which owns the HTTP call, the post-processing hand-off, its rows and files; `SceneSoundSource`
  dispatches to it the way it dispatches to `SoundGenRepository`. The ownership rules of the
  data-layer contract apply.
- **Stored separately.** ElevenLabs sounds are their own rows (`GENERATED`, their own license and
  effect-key prefix, their own provenance naming the model and recipe), so switching sources never
  deletes or regenerates the other source's sounds, and neither generator touches the other's rows
  (the existing rule already excludes other generators' rows).
- **Paid sounds are never bought again automatically (owner decision, 2026-12-02).** Unlike the
  on-phone generator, whose `pN` bump makes every stored sound stale, a stored ElevenLabs sound
  stays in use while its file exists, whatever later changes to the shared `SoundGenPrompts`
  phrases, the templates or the post-processing. A phrase change (like p4) therefore never
  triggers ElevenLabs spending. The provenance still records the recipe it was made with, for
  information. A sound is replaced only on an explicit user action: a "Regenerate this book's
  ElevenLabs sounds" action (builder picks the place, e.g. the book's setup screen next to "Clear
  audio cache", with a confirmation that states the rough credit cost). A missing file is the one
  automatic case: that sound is generated again, since there is nothing to play.
- **Beds.** One 30 s clip (the API maximum) from SFX v3 (`eleven_text_to_sound_v3`, set explicitly).
  The app's own bed chain makes it loop (`SoundGenAudio`: steady part / whole clip, `makeLoop`, RMS
  normalize), not ElevenLabs' `loop` flag, which is documented only for `eleven_text_to_sound_v2`
  (removed 2027-03-01). Builder: confirm on the API reference whether v3 accepts `loop` by now; if it
  does, the owner's decision still stands unless the builder raises it.
- **One-shots.** Short SFX v3 clips (builder picks a duration per the prompt template or lets the
  API choose), then the one-shot chain (`trimTrailingSilence`, active-RMS normalize).
- **Output format.** Request a format the decode path already handles (MP3, or WAV where the API
  offers it for non-looping effects) and store the post-processed WAV like on-phone sounds.
- **No silent fallback (owner decision).** A rejected key or exhausted credits fails the scene with
  an error naming ElevenLabs, rather than falling back to the packs. (This differs on purpose from
  the on-phone generator's "never costs the page" rule.) A single sound that fails for a non-account
  reason (e.g. a server error after retries) follows the same rule: the scene is not baked.
- **Licence.** Generated with the user's own key, the sounds are covered by the user's ElevenLabs
  account for their own listening; the app never ships or distributes them (the bundle licensing
  gate stays as it is).
- **Cost note for the UI copy.** A 30 s bed costs 1,200 credits (40 credits per second when the
  duration is set); a typical book needs 10–20 beds plus one-shots, roughly 15–30k credits once per
  book. The Settings summary may say this in one line.

### Premium failures (owner decision, 2026-12-02)

Applies to both premium voice engines and the ElevenLabs sound source. Today automatic scene jobs
report errors to nobody and `ProcessTextFileViewModel.autoEnqueueSceneAudio` re-queues every
ready scene without a page after each processed chunk, so an empty account would be hit again and
again. Instead:

- **Two kinds of failure.**
  - **Account-level:** missing or unvalidated key, rejected key (401/403), a permission the key
    lacks, out of credits / quota. These cannot heal by retrying.
  - **One-off:** a server error or timeout that still fails after the retries, a malformed
    response.
- **The scene shows the error, stored.** A failed scene stores its error (provider + reason, in
  words) on the `scene` row, so it survives process death and an overnight run. This is a schema
  change: Room v15, shipped without a migration under the pre-release stance (`app/CLAUDE.md`,
  data-persistence doc). The scene list shows it as a row state of its own in `SceneAdapter`
  (pure `rowState`, JVM-tested), with the error words as its caption. The error is cleared when that
  scene's page is baked, and replaced when a later attempt fails differently.
- **An account-level failure pauses automatic generation for that provider.** The pause is stored
  per provider (preferences are enough), so the auto path (`autoEnqueueSceneAudio` /
  `enqueueReadyScenes`) queues no scene whose job would need that provider while it is paused. A
  banner on the scene list (and the processing notification's line) says why, in words, e.g.
  "ElevenLabs is paused: out of credits. Top up, then validate the key again or press Generate."
  The pause ends when the user changes or re-validates that provider's key, or presses Generate on
  a scene (a manual Generate always tries; if it fails at account level again, the pause stays).
- **A one-off failure just fails that scene.** No pause; the scene keeps its stored error and the
  auto path retries it on its next round, as today.
- **Text** follows the existing feedback rules: every word from string resources, one place that
  words it (like `SoundGenActivityText`), Robolectric-tested.

### Key vault

- **One class** (suggested `util/SecureKeyStore`): an AES-256-GCM key generated with `KeyGenerator`
  on the `AndroidKeyStore` provider (`KeyGenParameterSpec`, purposes encrypt/decrypt, GCM,
  no padding, 256-bit, not user-authentication-bound so background jobs can read keys); a random
  IV per write; IV + ciphertext stored Base64 in a dedicated private preferences file (e.g.
  `secure_keys`). This follows Android's official guidance (Keystore directly, `AES/GCM/NoPadding`).
  The June 2026 branch `feature/encryption-key-management` has a tested Keystore-GCM
  `ApiKeyRepository` and a truncated-blob guard to start from.
- **Every key goes through it:** `openai_API_key`, `openrouter_API_key`, `gemini_API_key`, the new
  Soniox key, and `elevenlabs_API_key` (already read by the unused `AmbienceGenerationRepository`).
  All readers and writers (`ApiKeyPreferences`, `LlmProviderPreferences`, `OpenRouterConnect`'s
  sign-in result, the cloud clients, the new engines) use the vault; no code reads a key from the
  default preferences any more.
- **Settings fields** keep working as `EditTextPreference`s, routed to the vault through a
  `PreferenceDataStore` on exactly the key fields, so the plain value never lands in the default
  preferences file. Builder decides how the field shows a stored key (masked, or empty with "a key
  is stored").
- **Migration, once:** on first start of the new version, every key found in the default preferences
  is written to the vault, then removed from the default file (remove only after the vault write
  succeeded and reads back).
- **Backups:** the vault file is excluded from cloud backup and device transfer
  (`data_extraction_rules.xml` for Android 12+, `backup_rules.xml` for older), and so are the
  default preferences' key entries if any remain. Today both rule files are unedited templates, so
  every key is backed up; fix both. After a restore or on a new phone, keys must be pasted again
  (a Keystore key cannot move between phones anyway).
- **Broken vault:** if a stored key cannot be decrypted (Keystore key lost, e.g. after a restore or
  a device credential change), treat it as no key, delete the unreadable entry, and let the existing
  "key missing / not validated" paths prompt the user. Never crash, never log the value.
- **Validation hashes** (`*_validated_hash`, SHA-256 of the key) may stay in the default
  preferences: they reveal nothing about the key and already re-lock on any key change. Builder may
  move them into the vault's file if simpler.

### Validate key

- Same rules as the existing checks (`ApiKeyPreferences.classifyStatus`): only 2xx validates, only
  401/403 invalidates, anything else (429, 5xx, network) is "could not verify" and changes nothing;
  validation is stored as a hash of the key that passed.
- **Soniox:** `GET https://api.soniox.com/v1/tts-models` with `Authorization: Bearer <key>` (free,
  documented with 401 for a bad key).
- **ElevenLabs:** a free authenticated GET (builder picks the endpoint from the API reference; the
  user/subscription endpoint also reveals remaining credits). ElevenLabs keys can be scoped to
  permissions, so the check should also tell the user when a valid key lacks the text-to-speech or
  sound-effects permission, if the API makes that detectable; otherwise a permission 403 at use time
  must produce an error naming the missing permission.
- A premium voice engine or the ElevenLabs sound source cannot be selected without a validated key
  of that provider (mirrors the project-creation gate's rule that a key alone never unlocks).

### OpenAI model

- Every `gpt-5.4` request (`GptApiRepository`: extraction, language ID, scene detection, translation,
  and any other site) moves to **`gpt-6.2-sol`**; labels (`CloudLlmRepository`'s "OpenAI gpt-5.4",
  strings) and docs follow.
- **Risk to check first:** the GPT-6.2 model pages mention only the Responses API. The app uses
  Chat Completions with strict JSON-schema output and `reasoning_effort` + `max_completion_tokens`.
  Before switching, confirm against the API reference (or one real request with the owner's key)
  that `gpt-6.2-sol` accepts that request on `/v1/chat/completions`. If it does not, move the
  analysis requests to the Responses API (same schemas, `reasoning.effort`, structured output),
  keeping `buildExtractChunkRequest` the single builder the debug LLM spike relies on.
- `gpt-6.2-sol` rejects `reasoning_effort` `none`; keep the efforts the app uses today if they are
  valid values (low…max).
- Pricing: $2 input / $10 output per million tokens (Astra $8 / $40, not chosen).

## Constraints

- Java 11, MVVM, repository + listener async model, no coroutines/RxJava (`app/CLAUDE.md`).
- DOX: update the data-layer `CLAUDE.md`, `app/CLAUDE.md` (secrets contract: keys now in the vault),
  the root summary of voice engines, and `docs/architecture/` (audio pipeline, network layer) in the
  same change.
- Never log keys or put them in exceptions; never write an HTTP error body to a clip or sound path.
- Cloud requests run off the main thread like the OpenAI path.
- Robolectric runs on a JVM without a real AndroidKeyStore: the vault needs a seam (an injectable
  cipher/key provider) so its logic is JVM-testable, plus an instrumented test on a phone for the
  real Keystore.

## Left to the builder

- Exact request/response fields, audio formats, character limits and concurrency of both providers
  (from the official API references).
- The curated voice pools and the mood/event → tag tables (from the official voice and tag lists).
- UI wording, how a stored key is shown, and how the scene error reads, within the existing
  feedback contracts (`SceneAdapter` row states, the generator card / notification wording rules).
- What to keep from the unused `AmbienceGenerationRepository` when `ElevenLabsSoundRepository`
  replaces it (its endpoints and prompts are a mid-2026 snapshot; re-check everything).

## Calls made by the designer (not discussed with the owner; check while reading)

- Emotion tags come from the shared mood/event vocabulary only; the free-text `emotion` direction
  is not sent to the premium engines.
- Translated lines get the mood tag only.
- Validation hashes may stay in the default preferences.
- A broken vault entry is treated as "no key" and deleted.
- Cloud voices share the OpenAI path's concurrency budget and retry rule.
- ElevenLabs one-shots use SFX v3 like the beds; their duration is the builder's.

## Sources (checked 2026-12-02)

- ElevenLabs sound effects: elevenlabs.io/docs/overview/capabilities/sound-effects;
  API reference elevenlabs.io/docs/api-reference/text-to-sound-effects/convert.
- ElevenLabs TTS pricing: elevenlabs.io/pricing/api; tags: elevenlabs.io/docs/overview/capabilities/text-to-speech/best-practices.
- Soniox TTS REST: docs.soniox.com/tts/rest-api/generate-speech; TTS models:
  soniox.com/docs/api-reference/tts/get_tts_models; emotions: docs.soniox.com/tts/concepts/emotion-and-tone.
- OpenAI models: developers.openai.com/api/docs/models; developers.openai.com/api/docs/models/gpt-6.2-sol.
- Android crypto guidance: developer.android.com/privacy-and-security/cryptography;
  developer.android.com/jetpack/androidx/releases/security.
