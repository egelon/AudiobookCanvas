# KittenTTS 2 voice engine + performance tags — design

Date: 2026-10-29 · Branch: `local-models` · Status: draft for approval

## Intent

Audiobook Canvas has three voice engines: Android voices (`TtsRepository`), Supertonic 3 on-device
neural voices (`LocalTtsRepository`), and OpenAI voices (`GptApiRepository.getSpeech`). None of the
on-device engines can *act*: Supertonic's free weights ignore expression tags (proven in
`docs/research/2026-10-29-on-device-tts-models.md`). KittenTTS 2 can — on the dev phone `[joyful]` and
`[sad]` audibly change delivery — and it has 115 voices.

Add Kitten as a **fourth "Voice engine" option for high-end phones**, used to generate books
**overnight**, and make the line analysis produce **performance tags** (mood + sighs/laughs/stresses)
that Kitten voices perform, OpenAI voices follow as acting notes, and Supertonic/Android ignore.

## Goals

1. Kitten selectable in Settings → Voice engine on capable phones; model downloaded in-app.
2. Architecturally a sibling of the existing engines: its own repository, its own single engine
   thread, results through `TtsUtteranceListener`, dispatched per line by `SceneAudioOrchestrator`,
   download/state in its own model repository — exactly how Supertonic was added.
3. The NER pass emits, per line, a **mood** and a **performance copy** of the line with inline
   sounds and stresses.
4. Each engine renders those tags in the form it understands (table below).
5. A **new** book can be imported, analysed and voiced with Kitten in one run, with the screen off
   overnight, without Android killing it (auto-generate audio ON, Kitten selected).

## Non-goals

- **GPU offload.** Decided: CPU only. (llama.cpp's mobile GPU backends can't read `TQ2_1`; a
  lossless `ternary-q4_0` export exists upstream if this is revisited — see future-edits.)
- Bulgarian or any language Kitten lacks (16 languages, no `bg`). Unsupported book language →
  same fallback rule as Supertonic.
- Voice cloning, upstream's English text normaliser, long-text chunking beyond what lines need.
- Making Kitten fast enough to listen while generating (measured RTF ≈ 2.2–3.1 at 8 threads).
- Tags for translated lines' sounds/stresses (positions don't survive translation) — mood only.
- Tags on narration — narration stays untagged, matching today's empty `emotion` for narration.
- **Re-voicing an already analysed/baked book** with Kitten (a "generate whole book" action, a
  bake-only service run, treating other engines' pages as stale). Decided: new books only for now →
  future-edits entry.

## Anti-goals (failure even if it "works")

- Kitten offered on a phone whose CPU can't run the build (SIGILL crash).
- The app's line text, display, span anchoring (byte offsets into `BookSource`) or translations
  changed by tags.
- OpenAI voices speaking the literal text "sigh" or "(((never)))".
- A ~76 MB PyTorch native library shipped to every user (the reason for the ONNX decoder).
- Any API key sent to a model host (the model download uses its own OkHttp client, like Supertonic).

## Constraints / facts established

- **Spike:** `kittenspike/` (debug-only module) proves the pipeline: KittenML's llama.cpp fork
  (pinned commit, MIT) for the 1.7B ternary speech LM, with our NEON `TQ2_1` kernel patch and an
  `armv8.6-a+dotprod+i8mm+fp16` build; TorchScript S3 decoder via PyTorch Mobile.
- **Speed (SM8850, 8 threads):** LM ≈ 15 tok/s, decoder 2–6 s/line, RTF 2.2–3.1, peak RSS ≈ 1.9 GB.
- **ONNX decoder is viable (PC check, 2026-10-29):** the TorchScript decoder exports to ONNX once
  `stft`/`istft` (n_fft 16, hop 4, periodic Hann) are rewritten as real Conv/ConvTranspose with DFT
  bases (verified to ~1e-6). With randomness disabled in both, ONNX-vs-PyTorch log-spectral distance
  (0.22–0.28) equals PyTorch-vs-itself across thread counts (0.22); different seeds give 0.77–0.84.
  fp32 ONNX 313 MB; int8 dynamic-quant 177 MB (distance 0.29–0.31, ~10% faster). Conversion scripts:
  scratchpad `ox/convert.py` (+ `c2i.py` constants→initializers, `q.py` int8) — to be moved into the
  repo (see Builder's part).
- **ONNX Runtime is already in the APK** (`libonnxruntime.so`, from the sherpa-onnx v2.0.1 AAR), but
  sherpa exposes no ORT Java API.
- **Licence:** Stellon Labs Community License — commercial use only under US$1M revenue/funding,
  registration for commercial use, redistribution of derivatives allowed with a copy of the
  agreement and their "Notice" attribution text. Runtime MIT.
- **Existing per-line emotion:** NER (`ChunkExtractionResponseSchema` `ner_block`) already returns a
  free-text `emotion` (≤ ~10 words, dialogue only, `""` for narration), stored on
  `CharacterLine.emotion`, sent to OpenAI as `instructions`, and part of the clip content key.
- **Clip cache:** content-addressed (`clip_<sha>` of voiceMode|voice|lang|text|emotion);
  existence == validity; `clipModeKey(mode)` carries engine-specific identity.
- **Background:** `ProcessingService` (foreground + partial wake lock, 3 h cap) currently stops when
  the *analysis* pass ends; scene bakes queued on the orchestrator afterwards are not protected.
- **DB:** Room v13, pre-release stance — schema changes ship without migrations
  (`fallbackToDestructiveMigration()`).

## Approaches considered

**Decoder runtime**
- A. Keep PyTorch Mobile (works today; +76 MB native for every install).
- **B. ONNX decoder on the ONNX Runtime the app already ships (chosen)** — ~6 MB growth; PC check
  passed; we host the converted file ourselves (licence permits).

**Carrying the tags**
- Rejected: LLM edits the line text itself — breaks span anchoring, display and translation.
- **A. Marked-up copy beside the original (chosen)** — LLM rewrites the line with tags; the app
  stores it separately and accepts it only if stripping the tags yields the original line exactly.
- B. List of cue positions (word indices) — original untouched, but LLMs miscount; more misplaced cues.

## Decided design

### Performance tags (NER)

- `ner_block` items gain two required fields (strict schema):
  - `mood`: enum `angry | contemplative | excited | joyful | mundane | nervous | sad | stern |
    surprised | tender | ""` — `""` for narration.
  - `performance`: the line text with inline Kitten markup — `<sigh>`, `<laugh>`, `<gasp>`, `<sob>`,
    `<giggle>`, `<scoff>`, `<growl>`, `<gulp>`, `<um>`, `<pause>` and `(((word)))` stress — or `""`
    for narration / nothing to add. Prompt asks for sparing use.
- The existing free-text `emotion` stays (OpenAI acting note).
- Stored on `CharacterLine` as new nullable columns (`mood`, `performance`). DB version bump,
  destructive per the pre-release stance.
- **Validation on ingest:** strip the markup from `performance`; if it isn't exactly the line text
  (whitespace-normalised), drop `performance` (keep `mood`). Unknown tags are stripped.
- Generated **always** (regardless of the selected engine), so switching engine later needs no
  re-analysis. Books analysed before this change have no tags until re-analysed.

### Per-engine rendering

| Engine | Text sent | Extra |
|---|---|---|
| Kitten | `[mood] ` + `performance` (or the plain line if no valid performance; no `[mood]` if empty) | — |
| OpenAI | plain line | `instructions` = `emotion` + sounds/stresses rewritten as words (e.g. "Sigh after 'I suppose'. Stress 'never'.") |
| Supertonic | plain line | tags omitted |
| Android | plain line | tags omitted |
| Any engine, translated line | translated text | Kitten: `[mood]` only; OpenAI: `emotion` only |

The clip content key must cover exactly what each engine receives (so tag edits re-key Kitten/OpenAI
clips but not Supertonic/Android ones).

### Kitten engine

- New release library module built from the spike's native code (the spike module and its debug
  screen are deleted — they only proved the model runs): llama.cpp LM via JNI (NEON patch, armv8.6 build) + the ONNX decoder run
  from native code against the APK's existing `libonnxruntime.so`. PyTorch dependency removed.
- `KittenTtsRepository` — sibling of `LocalTtsRepository`: one static single-thread engine executor
  owning the engine, lazy load, `isReady(appLang)`, `awaitEngineLoaded()`,
  `synthesizeToFile(text, voice, appLang, out, listener)`, `releaseEngine`. 24 kHz mono WAV via
  `WavWriter`; fixed seed; `CLIP_KEY` covering model files + seed + sampling settings.
- `KittenModelRepository` — sibling of `SupertonicModelRepository`: resumable download with
  checksums, status LiveData, delete. LM + config + voices from HuggingFace (`KittenML/kitten-tts-2`,
  `student_w4` voices), decoder ONNX from our own host; `voices.json` split per voice on the phone with
  a streaming parser. Licence + Notice shown/kept with the model.
- **Capability gate:** the option exists only when the CPU reports dotprod + i8mm (and enough RAM);
  otherwise it is hidden (and a stored `kitten` preference resolves to the Android fallback).
- `VoicePreferences.VoiceMode` gains a Kitten mode; Settings "Voice engine" list, model download
  preference, toasts and `effectiveMode` fallback mirror Supertonic's.
- Voices: a curated Kitten cast (female/male sets + a narrator default) through the same
  catalog/default-voice helpers pattern as `SupertonicVoices`; Character Settings lists and previews them.

### Overnight generation

Scope: the existing import → analyse → auto-enqueue path (`ProcessTextFileViewModel.autoEnqueueSceneAudio`
→ `SceneAudioOrchestrator.enqueueReadyScenes`). The foreground service + wake lock must stay up until
the orchestrator's queued scene bakes drain (not just until analysis ends), with a cap long enough
for a night of Kitten synthesis. No new "generate whole book" action.

### Decoder hosting

Decided by the user: the ONNX file is **never added to version control**; the user hosts it
themselves (location not chosen yet). Committed to the repo: the conversion script, its pinned
inputs, the expected SHA-256 and size, and the licence copy + Notice text. The app downloads the
decoder from a single URL constant (filled in once hosted), with the same resume/checksum handling as
the HuggingFace files; until the URL is set, the Kitten download reports a clear error instead of
half-installing. Only the variant chosen by listening (fp32 or int8) is published.

### Determinism

Builder's call: the decoder keeps its random ops (initial noise and source excitation), so
re-synthesising a line gives a slightly different take. Acceptable — the clip cache keys on inputs
and checks existence only; nothing compares audio. The LM seed stays fixed.

## Left to the builder

- Module name.
- Native ORT integration details (headers matching sherpa v2.0.1's ORT version, linking against the
  AAR's `.so`), thread count default (6 vs 8) and thermal behaviour.
- fp32 vs int8 decoder — decide by listening on the phone; both produced by the repo-committed
  conversion script (moved from scratchpad into the module's tools).
- Exact prompt wording for `mood`/`performance`, and the OpenAI notes phrasing.
- Curated voice list and narrator default.
- Capability detection mechanism (`getauxval(AT_HWCAP2)` from JNI vs `/proc/cpuinfo`) and RAM floor.
- Service-lifetime mechanism for the bake tail.
- DOX/doc updates (app/data CLAUDE.md contracts, audio-pipeline, kittenspike README, future-edits:
  GPU via ternary-q4_0).

## Open questions (owner: user)

None blocking. Resolved: overnight = new books only; decoder ONNX hosted by the user outside
version control (URL supplied later — the only thing needed before the feature can ship).
