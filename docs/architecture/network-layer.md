# Network Layer (OpenAI)

All remote calls go to OpenAI over HTTP. `GptApiRepository` builds three kinds of request — Named‑Entity‑Recognition (NER) chat completion, language identification, and text‑to‑speech — serializes them with Gson, and dispatches them through the shared `OkHttpSingleton`. Responses return on OkHttp's callback thread via `ApiResponseListener`; the calling ViewModel parses the body. This document covers the client, the request/response POJOs, and the strict JSON‑Schema mechanism that forces structured model output.

## Responsibilities

- Construct and send OpenAI requests (NER, language ID, TTS).
- Inject the API key and content type at the HTTP layer.
- Define the Gson POJOs for request bodies and parsed responses.
- Enforce structured output via OpenAI `json_schema` response formats.
- Map a detected language code to its dialogue start/end characters.

## Key types & files

| Type | Role | Path |
|------|------|------|
| `GptApiRepository` | Builds + enqueues all OpenAI requests | `data/repository/GptApiRepository.java` |
| `OkHttpSingleton` | Process‑wide `OkHttpClient`, request builder | `data/singletons/OkHttpSingleton.java` |
| `ApiResponseListener` | Raw OkHttp callback bridge | `data/listeners/ApiResponseListener.java` |
| `GptChatRequest` | Chat completion body | `data/network/GptChatRequest.java` |
| `GptChatMessage` | A `{role, content}` message | `data/network/GptChatMessage.java` |
| `GptResponseFormat` | `{type:"json_schema", json_schema:{…}}` | `data/network/GptResponseFormat.java` |
| `CharacterLinesResponseSchema` | NER strict schema (hardcoded JSON) | `data/network/CharacterLinesResponseSchema.java` |
| `TextLanguageResponseSchema` | Language strict schema (hardcoded JSON) | `data/network/TextLanguageResponseSchema.java` |
| `GptTextToSpeechRequest` | TTS body | `data/network/GptTextToSpeechRequest.java` |
| `GptChatResponse` / `GptChatChoice` / `GptUsage` / `GptError` | Parsed completion response | `data/network/*.java` |
| `GptCompletion` / `GptCharacterLine` / `GptCharacter` | Parsed NER payload | `data/network/*.java` |
| `GptLanguageIdentification` | Language result **+ dialogue‑char map** | `data/network/GptLanguageIdentification.java` |
| `Result<T>` | Generic `Success`/`Error` wrapper | `data/network/Result.java` |

## How it works / data flow

### Client & auth (`OkHttpSingleton`)

A lazy singleton holding one `OkHttpClient`, configured with: a `Dispatcher` whose `maxRequestsPerHost = availableProcessors()`, a matching `ConnectionPool`, `readTimeout` 60 s, `connectTimeout` **2 s**, `retryOnConnectionFailure(true)`, and a 1 MB disk cache under `cacheDir/okhttp`. `createRequest(url, jsonBody, apiKey)` builds a `POST` with `Content-Type: application/json` and `Authorization: Bearer <apiKey>`. `cancelAllRequests()` calls `dispatcher().cancelAll()` (used to abort a run).

### Configuration

- **API key**: `GptApiRepository`'s constructor reads `openai_API_key` from default `SharedPreferences`; nothing is hardcoded.
- **Endpoints**: `R.string.openai_completions_endpoint` and `R.string.openai_speech_endpoint` (from `res/values/strings.xml`).
- **Model IDs** (hardcoded in `GptApiRepository`):
  - NER completion → `ft:gpt-4o-2024-08-06:personal::A3PcsOfF` (a fine‑tuned model).
  - Language ID → `gpt-4o-2024-08-06`.
  - TTS → `tts-1` (response format `wav`, speed `1.0`).

### The three requests

| Method | Model | Endpoint | Response format |
|--------|-------|----------|-----------------|
| `getCompletion(text, tag, listener)` | fine‑tuned NER | completions | `CharacterLinesResponseSchema` |
| `getTextLanguage(sample, tag, listener)` | `gpt-4o-2024-08-06` | completions | `TextLanguageResponseSchema` |
| `getSpeech(input, voice, tag, listener)` | `tts-1` | speech | n/a (returns audio bytes) |

`GptChatRequest` sends `temperature = 0`, `max_tokens = 1700`, `top_p = 1`, `frequency_penalty = 0`, `presence_penalty = 0`. (Note: `temperature` and `top_p` are declared `int`, so only integer values are expressible.) The NER system prompt instructs the model to copy each input line verbatim, mark narration as the `Narrator`, use `Unknown` for unattributable dialogue, and emit one `characterLines` entry per input line plus a deduplicated `characters` array with inferred gender — exactly the shape the schema enforces.

### Strict structured output

`GptResponseFormat` serializes to `{ "type": "json_schema", "json_schema": { … } }`, where the inner object is parsed from a **hardcoded JSON string** (`JsonParser.parseString(...)`). Both schemas set `"strict": true` and `"additionalProperties": false`:

- `CharacterLinesResponseSchema` → object with `characterLines: [{line, character}]` and `characters: [{character, gender ∈ {male,female,unknown}}]`.
- `TextLanguageResponseSchema` → object with `language ∈ {en_US, en_GB, fr_FR, de_DE, es_ES, pt_PT, it_IT, ru_RU, bg_BG, el_GR}`.

### Request lifecycle

```mermaid
sequenceDiagram
    participant VM as CharacterLinesViewModel
    participant GR as GptApiRepository
    participant OK as OkHttpSingleton
    participant API as OpenAI
    VM->>GR: getCompletion(text, tag, listener)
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

`ApiResponseListener` exposes the raw `Call`/`Response`; **deserialization of the body into `GptChatResponse` and then into `GptCompletion` (NER) or the language value happens in the ViewModel**, not in the repository. `GptChatResponse.hasError()` guards the `GptError` payload.

### Language → dialogue characters

`GptLanguageIdentification` holds the detected `language` and computes the dialogue start/end characters in `getDialogue_start()`/`getDialogue_end()` (a `switch` on the ISO code). These characters drive both chunking ([Repository Layer](repository-layer.md)) and the NER prompt:

| Language | start | end |
|----------|-------|-----|
| en_US / en_GB | `U+201C “` | `U+201D ”` |
| fr_FR / es_ES / it_IT / ru_RU / el_GR | `U+00AB «` | `U+00BB »` |
| de_DE | `U+201E „` | `U+201C “` |
| pt_PT / bg_BG | `U+2014 —` | `U+2014 —` |

When start == end (pt_PT, bg_BG), the chunker uses the em‑dash‑per‑paragraph strategy.

## Conventions & patterns

- Build a typed request POJO, serialize with a fresh `Gson`, and call `enqueueRequest(endpoint, json, listener)`.
- Always go through `OkHttpSingleton` (single client, shared dispatcher/cache); never construct an `OkHttpClient` ad hoc.
- Force structured output with a `strict` `json_schema` response format; keep schema strings and prompts together.
- Endpoints and prompts that face the network live in `strings.xml`, not in code.

## Interactions / dependencies

- Called by `CharacterLinesViewModel` (NER, TTS), the chunking/language ViewModels (`getTextLanguage`), and character‑settings flows. See [ViewModel Layer](viewmodel-layer.md).
- TTS bytes returned by `getSpeech` feed the [Audio Pipeline](audio-pipeline.md) (network voice path).
- Concurrency/threading via OkHttp's dispatcher — see [Concurrency & Async Model](concurrency-and-async.md).

## Gotchas & tech debt

- **`LineProperties` and `LineItemSchemaProperties` are vestigial** — early POJO models of the NER schema (with placeholder values), superseded by the hardcoded JSON string in `CharacterLinesResponseSchema`. They are not referenced by `GptApiRepository`.
- **`Result<T>` (Success/Error) is a generic wrapper not used in the active request flow** — response handling uses `ApiResponseListener` + manual Gson parsing instead.
- `connectTimeout` is a tight **2 s**, which can spuriously fail on slow networks while `readTimeout` is a generous 60 s.
- `temperature`/`top_p` typed as `int` preclude fractional sampling values.
- Response parsing lives in the ViewModel, so the network layer alone is not a complete abstraction of the API contract.
- `GptApiRepository` has an empty `if(!API_key.isEmpty()){}` block (leftover scaffolding).

## Related docs

- [Repository Layer](repository-layer.md) — `GptApiRepository` as one repository among several.
- [Audio Pipeline (TTS, Mixing, Storage)](audio-pipeline.md) — consumes `getSpeech` output.
- [ViewModel Layer](viewmodel-layer.md) — parses responses, drives the calls.
- [Concurrency & Async Model](concurrency-and-async.md)
- [Build, Config & Tooling](build-and-tooling.md) — where the key and endpoints are configured.
