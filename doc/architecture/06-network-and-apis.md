# 06 — Network Layer & External APIs

The app talks to two HTTP APIs — **OpenAI** (speaker recognition, language ID, optional TTS) and **ElevenLabs** (optional TTS). DTOs live in `data/network/` (plain Gson POJOs); the HTTP clients live in `data/singletons/OkHttpSingleton`. The repositories that drive these calls are in **[05-repository-layer.md](05-repository-layer.md)**.

## `OkHttpSingleton`
A lazy singleton holding **two separately tuned `OkHttpClient`s**, because the two APIs have very different latency/throughput profiles:

| Client | readTimeout | connectTimeout | max requests/host | cache |
|---|---|---|---|---|
| `gptApiClient` | 60s | 2s | `availableProcessors()` | 1 MB (`okhttp` dir) |
| `elevenLabsApiClient` | 10s | 2s | 2 | 1 MB (`elevenLabs` dir) |

Both use `retryOnConnectionFailure(true)` and a `ConnectionPool` sized to their per-host request cap. Request builders:
- `createRequest(url, body, apiKey)` — JSON POST with `Authorization: Bearer {key}` (OpenAI).
- `createElevenlabsRequest(endpoint, voiceId, outputFormat, body, apiKey)` — POSTs to `{endpoint}/{voiceId}?output_format={fmt}` with header `xi-api-key: {key}` (ElevenLabs).
- `cancelAllRequests()` cancels the GPT dispatcher's queue.

## OpenAI chat/completion DTOs
Request/response envelope for the Chat Completions endpoint:
- **`GptChatRequest`** (request body): `model`, `messages` (`List<GptChatMessage>`), `temperature`, `max_tokens`, `top_p`, `frequency_penalty`, `presence_penalty`, `response_format` (`GptResponseFormat`).
- **`GptChatMessage`**: `role` (`system`/`user`/`assistant`) + `content`.
- **`GptChatResponse`** (parse): `id`, `object`, `created`, `choices` (`List<GptChatChoice>`), `usage` (`GptUsage`), `error` (`GptError`); `hasError()` helper.
- **`GptChatChoice`**: `index`, `message`, `finish_reason`. **`GptUsage`**: token counts. **`GptError`**: `message`/`type`/`param`/`code`.
- Legacy `GptCompletion`, `GptCharacter`, `GptCharacterLine` POJOs also exist from the older (non-structured) completion shape.

## OpenAI structured outputs (JSON schema)
This app relies on OpenAI **structured outputs** to get deterministic, parseable results — the most important and least obvious part of the network layer.
- **`GptResponseFormat`** wraps the `response_format` parameter: `type = "json_schema"` plus a `json_schema` `JsonObject` parsed (via Gson `JsonParser`) from a schema string.
- **`CharacterLinesResponseSchema`** holds the hardcoded JSON schema for speaker recognition: a `characterLines[]` array of `{line: string, character: string}` and a `characters[]` array of `{character: string, gender: enum[male|female|unknown]}`. This is what makes `GptApiRepository.getCompletion` return cleanly-typed lines + cast.
- **`TextLanguageResponseSchema`** holds the schema for language ID: a single `language` field constrained to the 10-locale enum.
- `LineProperties` / `LineItemSchemaProperties` are earlier, finer-grained schema-builder helpers, largely superseded by the hardcoded-string schemas above.

## OpenAI text-to-speech DTO
- **`GptTextToSpeechRequest`**: `model` (e.g. `tts-1`), `input`, `voice`, `response_format`, `speed` (default 1.0).

## Language identification helper
- **`GptLanguageIdentification`**: carries the detected `language` plus `dialogue_start` / `dialogue_end` chars. Its getters map each locale to the correct Unicode quotation/dash marks (e.g. `en_US` → `“ ”`, `fr_FR`/`it_IT`/`ru_RU`/`el_GR` → `« »`, `de_DE` → `„ “`, `bg_BG`/`pt_PT` → em-dash `—`). These delimiters feed `TextFileRepository`'s dialogue-aware chunking.

## ElevenLabs DTOs
- **`ElevenlabsTextToSpeechRequestBody`**: `text`, `model_id`, `language_code`, `voice_settings` (`ElevenlabsVoicesSettings`), `seed`.
- **`ElevenlabsVoicesSettings`**: `stability`, `similarity_boost`, `style`, `use_speaker_bost` *(field is spelled this way in code)*.

## Generic result wrapper
- **`Result<T>`**: a sealed-style union with static inner `Success<T>` (`data`) and `Error<T>` (`exception`). Available for modeling async outcomes (the API repositories mostly use raw `ApiResponseListener` callbacks instead).

## Async + callbacks
Every network call is async OkHttp `enqueue`, surfaced to the caller through `ApiResponseListener` (`OnResponse(Call, Response)` / `OnError(Call, IOException)`) from `data/listeners/`. The repository or ViewModel parses the `Response` body with Gson into the DTOs above. See **[10-concurrency-and-lifecycle.md](10-concurrency-and-lifecycle.md)** for how those callbacks are made rotation-safe.
