# Network Layer (OpenAI + ElevenLabs)

All remote calls go out over HTTP through the shared `OkHttpSingleton`. `GptApiRepository` builds five kinds of OpenAI request — Named‑Entity‑Recognition (NER) chat completion, **scene detection**, **cast update**, language identification, and text‑to‑speech — serializes them with Gson, and dispatches them async; responses return on OkHttp's callback thread via `ApiResponseListener`, and the calling ViewModel parses the body. A separate ElevenLabs path (`ElevenLabsSoundRepository`) buys scene sounds for BYO‑key users. This document covers the client, the request/response POJOs, and the strict JSON‑Schema mechanism that forces structured model output.

## Responsibilities

- Construct and send OpenAI requests (NER, scene detection, cast update, language ID, TTS).
- Inject the API key and content type at the HTTP layer; never log the key.
- Define the Gson POJOs for request bodies and parsed responses.
- Enforce structured output via OpenAI `json_schema` response formats.
- Map a detected language code to its dialogue start/end characters.

## Key types & files

| Type | Role | Path |
|------|------|------|
| `GptApiRepository` | Builds + enqueues all OpenAI requests | `data/repository/GptApiRepository.java` |
| `OkHttpSingleton` | Process‑wide `OkHttpClient`, request builder, debug body logging | `data/singletons/OkHttpSingleton.java` |
| `ApiResponseListener` | Raw OkHttp callback bridge | `data/listeners/ApiResponseListener.java` |
| `GptChatRequest` | Chat completion body (reasoning params) | `data/network/GptChatRequest.java` |
| `GptChatMessage` | A `{role, content}` message | `data/network/GptChatMessage.java` |
| `GptResponseFormat` | `{type:"json_schema", json_schema:{…}}` | `data/network/GptResponseFormat.java` |
| `CharacterLinesResponseSchema` | NER strict schema (hardcoded JSON) | `data/network/CharacterLinesResponseSchema.java` |
| `SceneDetectionResponseSchema` | Scene strict schema | `data/network/SceneDetectionResponseSchema.java` |
| `CastUpdateResponseSchema` | Cast‑update strict schema | `data/network/CastUpdateResponseSchema.java` |
| `TextLanguageResponseSchema` | Language strict schema | `data/network/TextLanguageResponseSchema.java` |
| `GptTextToSpeechRequest` | TTS body (`gpt-4o-mini-tts`) | `data/network/GptTextToSpeechRequest.java` |
| `GptChatResponse` / `GptChatChoice` / `GptUsage` / `GptError` | Parsed completion response | `data/network/*.java` |
| `GptCompletion` / `GptCharacterLine` / `GptCharacter` | Parsed NER payload | `data/network/*.java` |
| `CastUpdate` / `CastMember` | Parsed cast‑update payload | `data/network/*.java` |
| `SceneDraft` | Analyzer‑neutral scene holder (byte spans + V‑A) | `data/network/SceneDraft.java` |
| `GptLanguageIdentification` | Language result **+ dialogue‑char map** | `data/network/GptLanguageIdentification.java` |
| `ElevenMusicComposeRequest` / `ElevenSfxRequest` | ElevenLabs generation bodies | `data/network/*.java` |
| `Result<T>` | Generic `Success`/`Error` wrapper | `data/network/Result.java` |

## How it works / data flow

### Client & auth (`OkHttpSingleton`)

A lazy singleton holding one `OkHttpClient`, configured with: a `Dispatcher` whose `maxRequestsPerHost = availableProcessors()`, a matching `ConnectionPool`, **`readTimeout` 180 s** (the `gpt-6.2-sol` reasoning model — especially scene‑aware analysis — can think well past a minute), `writeTimeout` 60 s, `connectTimeout` **15 s**, `retryOnConnectionFailure(true)`, and a 1 MB disk cache under `cacheDir/okhttp`. `createRequest(url, jsonBody, apiKey)` builds a `POST` with `Content-Type: application/json; charset=utf-8` and `Authorization: Bearer <apiKey>`. `cancelAllRequests()` calls `dispatcher().cancelAll()` (used to abort a run).

In **debug builds** a `BodyLoggingInterceptor` (tag `OpenAiHttp`) logs the request method/URL/body and the response status/timing/body, splitting long bodies into ~3500‑char chunks to dodge logcat truncation. It deliberately **does not log headers**, so the API key never reaches the log.

### Configuration

- **API key**: `GptApiRepository`'s constructor reads `openai_API_key` from default `SharedPreferences`; nothing is hardcoded. `hasApiKey()` gates the optional LLM scene‑detection path (and the ElevenLabs generation path) — without a key the app falls back to offline on‑device analysis.
- **Endpoints**: `R.string.openai_completions_endpoint` (`…/v1/chat/completions` — used by NER, scene detection, cast update, **and** language ID) and `R.string.openai_speech_endpoint` (`…/v1/audio/speech`), from `res/values/strings.xml`.
- **Key validation**: `GptApiRepository.validateApiKey(key, listener)` issues an auth-only `GET` to `R.string.openai_models_endpoint` (`…/v1/models`) via `OkHttpSingleton.createGetRequest`, which forces `CacheControl.FORCE_NETWORK` (the client has an HTTP cache — a cached 200 must never vouch for a key). The key is passed in, not read from the constructor snapshot. `util/ApiKeyPreferences.classifyStatus` maps 2xx→valid, 401→invalid, else unverified; the validated key's SHA-256 gates project creation (see `app/CLAUDE.md`).
- **Model IDs** (hardcoded in `GptApiRepository`):
  - NER, scene detection, language ID, cast update, translation → **`gpt-6.2-sol`** (`GptApiRepository.TEXT_MODEL`; a *reasoning* model).
  - TTS → **`gpt-4o-mini-tts`** (response format `mp3`, speed `1.0`, optional `instructions` — a per‑line performance direction; the model was chosen over `tts-1`/`tts-1-hd` because those reject `instructions`).

### The OpenAI requests

| Method | Model | `reasoning_effort` | `max_completion_tokens` | Response format |
|--------|-------|--------------------|-------------------------|-----------------|
| `extractChunk(prevChunk, currChunk, roster, carryState, tag, listener)` — **the active analysis path** (book profile + cast + scenes + NER in one call) | `gpt-6.2-sol` | `low` | 32000 | `ChunkExtractionResponseSchema` |
| `getCompletion(text, roster, prev, tag, listener)` — legacy standalone NER, no live callers | `gpt-6.2-sol` | `low` | 32000 | `CharacterLinesResponseSchema` |
| `detectScenes(text, prev, openHint, tag, listener)` | `gpt-6.2-sol` | `low` | 16000 | `SceneDetectionResponseSchema` |
| `updateCast(prevChunk, currChunk, roster, tag, listener)` | `gpt-6.2-sol` | `low` | 8000 | `CastUpdateResponseSchema` |
| `getTextLanguage(sample, tag, listener)` | `gpt-6.2-sol` | `low` | 4000 | `TextLanguageResponseSchema` |
| `getSpeech(input, voice, [instructions,] tag, listener)` | `gpt-4o-mini-tts` | n/a | n/a | n/a (audio bytes) |

`getSpeech` has two overloads: the 4‑arg form sends no direction; the 5‑arg form sets the request's `instructions` field to a short voice‑acting direction (emotion/pacing/tone) when non‑blank — this is how per‑line dialogue emotion (stored on `CharacterLine.emotion` by the NER persist) reaches the synthesized clip.

Because `gpt-6.2-sol` is a reasoning model it **rejects** the classic sampling params (`temperature`/`top_p`/`frequency_penalty`/`presence_penalty`/`max_tokens`); `GptChatRequest` therefore carries `reasoning_effort` + `max_completion_tokens` instead (both nullable, omitted for TTS). The NER system prompt is structured for **prompt caching** (a fixed instruction prefix + roster, then the variable block as a separate user message) and the headroom (32k) accounts for line‑by‑line output expanding 2–2.5× over the input.

### Strict structured output

`GptResponseFormat` serializes to `{ "type": "json_schema", "json_schema": { … } }`, where the inner object is parsed from a **hardcoded JSON string** (`JsonParser.parseString(...)`). All schemas set `"strict": true` and `"additionalProperties": false`:

- **`CharacterLinesResponseSchema`** → `characterLines: [{ reasoning, line, character, surface_form, canonical_name, is_new_entity, confidence }]` + `characters: [{ character, gender ∈ {male,female,unknown} }]`. The mandatory `reasoning` field comes *first* so the model commits to a rationale before the attribution; `surface_form` is the name exactly as written and `canonical_name` is the roster‑resolved identity.
- **`SceneDetectionResponseSchema`** → `scenes: [{ start_line, end_line (0‑based, inclusive), valence, arousal, primary, secondary, description, participants[], continues_open, open_at_end }]`. `continues_open`/`open_at_end` drive the cross‑chunk open‑scene carry‑forward.
- **`CastUpdateResponseSchema`** → `characters: [{ canonical_name, aliases[], gender ∈ {male,female,unknown}, age ∈ {child,young,adult,old,unknown} }]`.
- **`TextLanguageResponseSchema`** → `language ∈ {en_US, en_GB, fr_FR, de_DE, es_ES, pt_PT, it_IT, ru_RU, bg_BG, el_GR}`.
- **`ChunkExtractionResponseSchema`** (the unified per‑chunk call) → `{ book_profile, cast[], scene_breakdown[] (incl. sound_cues), ner_block[] }`. `book_profile` includes **`narration_pov`** (enum `first_person`/`third_person`/`mixed`, refined across chunks like genre; folded into `ProcessTextFileViewModel`'s mirror and persisted to `AudiobookData.narration_pov` on change — carried reasoning context only). Each `scene_breakdown` item includes **`pov_character`** — the canonical cast name whose first‑person perspective narrates the scene, `""` for third‑person (strict schemas forbid optional properties; the parser normalizes `""` → null, and `carryForward` preserves POV across chunk‑straddling scene merges) — persisted to `Scene.pov_character_name`. `ner_block` items are `{ line, character, surface_form, canonical_name, is_new_entity, confidence, emotion, mood, performance }` — `emotion` is a short per‑line **performance direction** (emotion/pacing/tone) for dialogue lines, **empty string for narration** (the Narrator is never directed); it is persisted to `CharacterLine.emotion` and later sent as the TTS `instructions`. `mood` is a strict enum (10 moods + `""` for narration) and `performance` is the line echoed with optional markup (`<sigh>`-style vocal events, `(((word)))` stress); ingest passes them through `PerformanceTags.normalizeMood`/`sanitize` into `CharacterLine.mood`/`performance`. `line` is a **verbatim echo of the input line** (prompt‑enforced), which is what lets `LineSpanMapper` locate each line's byte span at persist time. `ChunkExtractionParser` splits the four sections with per‑section failure isolation; missing POV fields (old‑style responses) parse as null.

### Request lifecycle

```mermaid
sequenceDiagram
    participant VM as ProcessTextFileViewModel
    participant GR as GptApiRepository
    participant OK as OkHttpSingleton
    participant API as OpenAI
    VM->>GR: getCompletion(text, roster, prev, tag, listener)
    GR->>GR: build GptChatRequest + schema, Gson.toJson
    GR->>OK: createRequest(endpoint, json, apiKey)
    GR->>OK: client.newCall(request).enqueue(cb)
    OK->>API: POST (Bearer apiKey)
    API-->>OK: HTTP response
    alt success
        OK-->>VM: listener.OnResponse(call, response)
        VM->>VM: parse body -> GptChatResponse -> choices[0].message.content -> GptCompletion
    else failure
        OK-->>VM: listener.OnError(call, e)
    end
```

`ApiResponseListener` exposes the raw `Call`/`Response`; **deserialization of the body happens in the ViewModel**, not in the repository. `GptChatResponse.hasError()` guards the `GptError` payload.

### NER attribution model (canonical names, never Narrator for dialogue)

The persistence side (`AudiobookRepository.persistNerResult` / `resolveCanonical`) consumes the schema's new fields:

- **Attribute via `canonical_name`, not the bare `surface_form`.** For a known entity (`is_new_entity == false`) with a non‑blank `canonical_name`, that canonical value is trusted directly — the roster was built before NER and the model already mapped pronouns/descriptors to it with full context; re‑deriving a match locally would wrongly drop them to `Unknown`. New/blank entities fall back to `surface_form`.
- **Unresolved dialogue speaker → `Unknown`, never `Narrator`.** When the roster is frozen (`allowMint == false`), an unmatched speaker is fuzzy‑matched (threshold 0.85) against the **active** roster, but `Narrator` is explicitly skipped from that match — dialogue can never be narration. Both `Narrator` and `Unknown` are guaranteed to exist.
- **Idempotent lines:** prior `CharacterLine`s for a block are deleted before re‑insert, so retry/resume never duplicates lines.

### Language → dialogue characters

`GptLanguageIdentification` holds the detected `language` and computes the dialogue start/end characters in `getDialogue_start()`/`getDialogue_end()` (a `switch` on the ISO code). These characters drive both chunking ([Repository Layer](repository-layer.md)) and the NER/scene prompts:

| Language | start | end |
|----------|-------|-----|
| en_US / en_GB | `U+201C “` | `U+201D ”` |
| fr_FR / es_ES / it_IT / ru_RU / el_GR | `U+00AB «` | `U+00BB »` |
| de_DE | `U+201E „` | `U+201C “` |
| pt_PT / bg_BG | `U+2014 —` | `U+2014 —` |

When start == end (pt_PT, bg_BG), the chunker uses the em‑dash‑per‑paragraph strategy.

### Free cloud analysis models (OpenRouter / Gemini, BYO account)

Settings → Book analysis (`util/LlmProviderPreferences`) can replace gpt-6.2-sol with Nemotron on OpenRouter's free tier (key via "Connect OpenRouter", OAuth PKCE, callback `audiobookcanvas://openrouter-auth` → `views/OpenRouterCallbackActivity` → `data/repository/OpenRouterConnect`) or Gemini Flash‑Lite on the user's own AI Studio key. These never touch `OkHttpSingleton`: `data/extraction/OpenRouterClient` and `GeminiClient` share one plain OkHttp client and run synchronously on `CloudLlmRepository`'s single background thread.

- **Chunk extraction** runs `data/extraction/ExtractionChain`: six structured requests per chunk (the PC lab's `best8` chain, byte-identical prompts generated from the lab) that assemble the same `book_profile / cast / scene_breakdown / ner_block` JSON as the single gpt-6.2-sol call. `ProcessTextFileViewModel` branches before the roster step and both paths meet in `onExtractedContent`.
- **Paragraphs:** when a chunk's paragraph starts are known, the cast and the speakers request show its lines paragraph by paragraph (narration cut where a paragraph starts, an empty line between two) and the speakers prompt says what the empty line means; every other request and the output are the same either way (`ChainSegment.inParagraphs` / `speakersOnto`).
- **A model with a context window** (the debug-only on-device Gemma: 16,384 tokens for prompt and reply together) tells the chain so through `LlmClient.contextTokens()`; the cloud clients answer 0. Five of the six requests hold the chunk once. The sound request gives every scene the whole input lines it touches, so it grows with the number of scenes that share a line: `ExtractionChain.soundCues` estimates it first (`ChainBudget`: the app's cl100k count × 1.10 + 64, plus 260 reply tokens per scene). When it does not fit, the chain asks only the scenes the assembly keeps, in batches that fit, and sends nothing for a scene that cannot fit alone. A request that fits is the lab's request, byte for byte. Contract and numbers: the data-layer CLAUDE.md, item (9) of the analysis-models contract.
- **Language detection and scene translation** keep their callers. `GptApiRepository.enqueueCompletion` sends the same prompt and schema to the cloud provider and returns a synthetic chat‑completions response. TTS stays OpenAI.
- **Quotas** are per user account: OpenRouter's free tier allows about 50 requests a day (about 8 chunks), or 1,000 a day once $10 of credits are bought. Gemini's free daily quota counts failed requests too.

### ElevenLabs scene sounds (BYO‑key)

`ElevenLabsSoundRepository` (the `elevenlabs` sound source; map in [Audio Pipeline](audio-pipeline.md), contract in the data-layer CLAUDE.md) never touches `OkHttpSingleton`: like the premium voices it runs on `PremiumHttp`'s plain client with the user's key only in the `xi-api-key` header, synchronously on the scene-job thread (`PremiumHttp.downloadSync`). It sends `ElevenLabsSoundRequest` (`model_id` `eleven_text_to_sound_v3`, `text`, and `duration_seconds` 30.0 for a bed only; never `loop`) to `POST /v1/sound-generation?output_format=mp3_44100_128`. Failures are classified by `PremiumFailure.classify` and retried while `RETRYABLE` (3 attempts); anything else fails the scene. The older `ElevenSfxRequest` / `ElevenMusicComposeRequest` POJOs are no longer sent by anything.

## Conventions & patterns

- Build a typed request POJO, serialize with a fresh `Gson`, and call `enqueueRequest(endpoint, json, listener)`.
- Always go through `OkHttpSingleton` (single client, shared dispatcher/cache); never construct an `OkHttpClient` ad hoc.
- Force structured output with a `strict` `json_schema` response format; keep schema strings and prompts together.
- Endpoints and prompts that face the network live in `strings.xml`, not in code.
- For a reasoning model, set `reasoning_effort` + `max_completion_tokens`; never the sampling params.

## Interactions / dependencies

- Called by `ProcessTextFileViewModel` (NER, cast update, scene detection, language ID) and `CharacterLinesViewModel`/`CharacterSettingsViewModel` (TTS). See [ViewModel Layer](viewmodel-layer.md).
- TTS bytes returned by `getSpeech` feed the [Audio Pipeline](audio-pipeline.md) (network voice path).
- `SceneDraft` output is persisted by `SceneRepository`; cast output by `AudiobookRepository` — see [Repository Layer](repository-layer.md).
- Concurrency/threading via OkHttp's dispatcher — see [Concurrency & Async Model](concurrency-and-async.md).

## Gotchas & tech debt

- **`LineProperties` and `LineItemSchemaProperties` are vestigial** — early POJO models of the NER schema, superseded by the hardcoded JSON strings. Not referenced by `GptApiRepository`.
- **`Result<T>` (Success/Error) is a generic wrapper not used in the active request flow** — response handling uses `ApiResponseListener` + manual Gson parsing instead.
- **`GptCharacter`'s constructor parameter is misnamed** (`name` is actually assigned to `gender`).
- Response parsing lives in the ViewModel, so the network layer alone is not a complete abstraction of the API contract.
- Four distinct LLM calls per chunk (cast update, NER, scene detection, plus periodic language ID) on a slow reasoning model make the processing pass long — hence the foreground service, 180 s read timeout, and retry/backoff (see [ViewModel Layer](viewmodel-layer.md)).
- ElevenLabs endpoint URLs/pricing are an explicit snapshot and must be re‑verified before any release.

## Related docs

- [Repository Layer](repository-layer.md) — `GptApiRepository`/`ElevenLabsSoundRepository` among the repositories.
- [Audio Pipeline (TTS, Mixing, Storage)](audio-pipeline.md) — consumes `getSpeech` output.
- [ViewModel Layer](viewmodel-layer.md) — parses responses, drives the calls.
- [Concurrency & Async Model](concurrency-and-async.md)
- [Build, Config & Tooling](build-and-tooling.md) — where the key and endpoints are configured.
</content>
