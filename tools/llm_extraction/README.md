# llm_extraction — local-model extraction lab (dev tooling, not part of the app)

Module contract for `tools/llm_extraction/`. Rail: root [CLAUDE.md](../../CLAUDE.md).

## Purpose

Find a decomposition of the app's single gpt-5.4 per-chunk extraction
(`GptApiRepository.buildExtractChunkRequest` → `book_profile`, `cast`, `scene_breakdown`, `ner_block`)
into small passes that Gemma-4-E4B-it (Q4_0, the GGUF the phone spike runs) can do, and that assemble
into the SAME JSON object `ChunkExtractionParser` consumes. Iterated on the dev PC (LM Studio, OpenAI-
compatible, ~5x the phone's speed); the winning passes are then ported to the phone spike.

## Contracts

- **Book text never enters git.** `data/` (phone DB pull, reference, segments) and `runs/`, `runs_*/`
  (prompts and replies quote the novel) are gitignored. Only code, `variants/` (prompts), `chains/` and
  `LEDGER.md` / `MODELS.md` (cross-model comparison) are tracked. API keys are never written into the lab: `OPENROUTER_API_KEY` or
  `OPENROUTER_KEY_FILE` (a file outside the repo) only.
- **The target is the app's stored gpt-5.4 output**, rebuilt by `extract_reference.py` from the phone's
  Room DB (`adb exec-out run-as com.nimbusbg.audiobookcanvas cat databases/Audiobook_Projects`).
  It is not the raw response (no `surface_form`/`confidence`/`is_new_entity`; cast attributes are the
  final roster) and gpt-5.4 itself dropped text in some chunks — score only what the reference covers.
- **Human gold standard for speakers: PDNC** (Project Dialogism Novel Corpus, 28 English novels, CC-BY 4.0,
  `github.com/Priya22/project-dialogism-novel-corpus`; cite Vishnubhotla, Hammond and Hirst, LREC 2022). Every
  quotation has a human speaker label and a type: explicit ('said Jane'), anaphoric ('he said'), implicit (no
  tag). Clone it OUTSIDE this repo; `pdnc_prepare.py <clone> <Novel>|all` writes `data/reference_pdnc_<Novel>.json`
  and `data/segments_pdnc_<Novel>.json` in the lab's own layout (hard line wraps become spaces in place, whole
  paragraphs are packed to the app's 2500-token budget, each chunk is cut by the app's `DialogueSplitter`
  through `SplitDump.java`; needs a JDK 11+, `JAVA_HOME` or `javac` on PATH). `LAB_BOOK=pdnc_<Novel>` then
  points every lab script at that book, and its runs go to their own folder (`<LAB_RUNS>_pdnc_<Novel>`).
  PDNC has speakers only: score the speakers pass (`run_pass.py speakers ...`) and the chain's speakers
  (`chain.py ... --until speakers` skips scenes, sound and delivery). `by_type.py` pools a run's lines by
  quote type; report those numbers, an overall score hides the hard lines. `by_type.py rules <variant>` needs no
  model: it scores a speakers variant's decode rules (the code that overwrites the model's answer) against the
  human labels and prints the best a perfect model could still score after them. A rule that overwrites the
  model must clear that check; the app's lines keep no paragraph breaks, so rules may use text cues only. Scoring is per app speech line;
  the papers score per quotation, with a gold character list and without speakers under 10 quotations
  (`by_type.py` prints both). A speech line PDNC did not annotate is not scored. gpt-5.4's book 1 stays the
  only reference for cast, scenes, sound and delivery.
- **Input lines are the app's lines split by the debug `DialogueSplitter`** (`data/segments_book1.json`,
  dumped by a throwaway JVM test) so speech/narration kind comes from the same code the phone runs.
- **Same sampler as the phone** (`lab/common.py SAMPLER` = `llama_spike_jni.cpp`); per-request context
  16384 like the phone spike. LM Studio's context is shared across parallel slots: load with
  `lms load gemma-4-e4b-it-qat -c 65536 --parallel 4` for 4 x 16K, or run `--parallel 1`.
- **Prompts are data:** one JSON per experiment in `variants/<pass>/` (system, user template, opts).
  An experiment changes ONE thing vs its parent, runs 5 seeds x dev chunks (`run_pass.py`), is judged
  from `make_packet.py`'s A/B packet by a subagent, and is recorded in `LEDGER.md` (append-only).
- **Teacher forcing:** a pass tuned in isolation gets its upstream inputs from the reference; only the
  final chained run (`chain.py`) feeds passes their own predecessors' output. A chain config may set
  `"roster_hygiene": true`: before the roster merge, aliases that are pronouns, or another person's
  name / a full proper name sharing no name word with the person's own, are dropped (they merge different
  people and turn into speaker labels such as "she"). `"roster_hygiene": 2` also keeps a full proper name that
  is linked to an unrelated person only by an alias as its own person, and cleans what a merge adds.
- **Thinking / raw mode:** on LM Studio's chat endpoint Gemma 4 thinks unprompted (`reasoning_effort`
  cannot stop it); the default `raw` mode renders the phone's exact template on `/v1/completions` with the
  grammar from the first token = the phone with thinking off. Report thinking tokens with every result.
- **Backends:** `LAB_BACKEND=openrouter` sends every call to OpenRouter (`OR_MODEL`, default
  `google/gemma-3-4b-it`, pinned to `OR_PROVIDER`, default `parasail/bf16`, no fallbacks); `LAB_RUNS`
  names the run folder (e.g. `runs_gemma3`) so models never mix. Its providers do NOT enforce `required`:
  the model can stall in a whitespace runaway inside the JSON. The client streams, stops on a complete
  object or a runaway, salvages complete members (`salvage_object`), re-asks only missing top-level
  keys, and decoders default missing nested fields. llama.cpp on the phone is strict — none of that is
  needed there, so lax-provider scores are a lower bound for the model.
  `OR_PROVIDER=` (empty) routes unpinned and sends only temperature / top_p / seed (what single-provider
  `:free` endpoints accept); `OR_REASONING=on|off` sends `reasoning.enabled` for thinking models (off =
  like the phone). Pick a `:free` model whose endpoint lists `structured_outputs` (e.g.
  `nvidia/nemotron-3.5-super-vl:free`); for one that does not, `OR_SCHEMA_MODE=prompt` puts the compacted
  schema in the system prompt and validates the reply with `jsonschema`, asking back up to twice
  (`OR_TEMP`, `OR_TOP_P`, `OR_MAX_TOKENS` override the sampler there). Free endpoints share an upstream
  rate limit (HTTP 429); the client retries with back-off.
- **Gemini API (single call):** `prod_call.py <model>` sends the app's REAL one-call extraction (stored
  production prompt + strict schema) to a Gemini model, one request per chunk, chained like the app (roster
  and carry state from the model's own replies), and scores it with the lab's scorers. Key from
  `GEMINI_API_KEY` or `GEMINI_KEY_FILE` (outside the repo). Free-tier quota is requests per day per Cloud
  project and model (20 a day for `gemini-3.8-flash`), and failed requests count too: a 10-chunk run is 10
  requests, a 503 is retried once, and a 429 or a repeated 503 stops the run. `--rescore` re-scores saved replies.
  `LAB_BACKEND=gemini` (`GEMINI_MODEL`, `GEMINI_THINKING`, default MINIMAL) runs every lab pass and `chain.py` on
  Gemini. A schema Gemini cannot compile ('too many states': the sound pass) is re-sent with long enums and
  number/array bounds relaxed (the reply is snapped back inside the original schema), then split by top-level
  key, so Gemini sound results are not strictly grammar-constrained.
- **Decode-only experiments** (same prompt, different post-processing) re-decode saved replies
  (`redecode.py <pass> <A> <B>`, or `run_pass.py ... --redecode`) instead of new model calls.

## Layout

`lab/` shared code + passes · `variants/` prompts · `chains/` end-to-end configs (`chain.py`) ·
`run_pass.py` batch runner · `make_packet.py` judge packet (`JUDGE.md` = standing judge brief) ·
`extract_reference.py` reference builder · `pdnc_prepare.py` PDNC reference builder (+ `SplitDump.java`) ·
`by_type.py` speaker accuracy by quote type · `make_baselines.py` v0 prompts. Acceptance of chained output
against the app's real parser is a throwaway JVM test (`TmpAcceptChainTest`), deleted after use.

**Phone check:** `export_replay.py <dir>` writes each pass's current request (teacher-forced, one seed,
with the PC's reply) for the spike's replay mode (`--es run replay`); `score_replay.py <dir> <pulled replies>`
decodes the phone's replies with the same decoders and compares them with the PC's (identical JSON, pass
metric, speaker line agreement) and reports phone time per pass. Export dirs quote the novel: keep them
under `runs/`.

**The app's Java port** (`app/.../data/extraction/`, used for the free cloud providers) is `chains/best8.json` (best6 + the v2 speech-tag rules, the wider speaker choice list and whole-word label
counts: speakers v25).
It must stay byte-identical to `chain.py` (one app-side exception: a sound request too large for a model's
context window, which the lab could not have run either, is cut down by the app; the data-layer CLAUDE.md
has the rule):
- `gen_java_prompts.py [chain config]` regenerates `ChainPrompts.java` from the variants; never hand-edit it.
  A variant OPTION change must also be ported in `ChainPasses`.
- `export_chain_golden.py` runs `chain.py` against a seeded fake model and records every request and reply
  plus the output and roster in `runs/golden/` (it quotes the book). A throwaway JVM replay test must then
  see identical requests and output.
- `score_java_chain.py <provider>` scores Java-chain outputs written to `runs/java_chain/<provider>/` with
  the lab's own scorers.
