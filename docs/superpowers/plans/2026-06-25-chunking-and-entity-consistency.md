# Plan: Whole-book chunking & cross-chunk character-entity consistency

**Date:** 2026-06-25
**Status:** Phase 1 implemented on `chunking_update`; Phase 2 pending.
**Area:** `TextFileRepository`, `GptApiRepository`, `data/network/`, `data/local/` (Room), NER pipeline
**Related:** [`docs/architecture/repository-layer.md`](../../architecture/repository-layer.md) · [`network-layer.md`](../../architecture/network-layer.md) · [`overview.md`](../../architecture/overview.md) · [`data-persistence.md`](../../architecture/data-persistence.md)

> ## Implementation status (2026-06-25)
> **Phase 1 is implemented** on `chunking_update`:
> - Token-budgeted chunking (JTokkit, ~1,000-token target) + the segment-loss bug fix — commit `4c69af8`.
> - Canonical character registry: `CharacterAlias` entity/DAO (DB v2), persist-time canonicalization on the single-threaded write executor, the roster injected into every NER prompt, schema/model gain `surface_form`/`canonical_name`/`is_new_entity`/`confidence`, and `finish_reason=length` → `BlockState.ERROR` — commit `b1dcf21`.
> - Cross-block **overlap implemented as read-only preceding-context** in the NER prompt (see revised §5.6) — *not* the duplicate-and-exclude mechanism originally drafted in §5.1/§5.6 — commit `d4859e5`.
>
> **Not yet done** (carried forward): the full recursive separator-cascade splitter (only token-budget packing of `processText` segments shipped); externalising the hardcoded `gpt-5.4` IDs; explicit per-block line-count validation; the eval harness (§8); and all of **Phase 2** (§6).

---

## 1. Problem

The text-chunking strategy was designed for GPT-3.5 / 4o-era small context windows. Two concrete problems remain now that the pipeline targets a large-context reasoning model (`gpt-5.4`):

1. **Chunking is char-count blind.** `TextFileRepository` combines segments up to `maxChunkSize = 2500` *characters* with no overlap and no awareness of token budgets, paragraph/scene structure, or dialogue-turn boundaries. Cyrillic tokenizes far heavier than the char count implies, so block sizes are unpredictable across languages.

2. **No cross-chunk entity context (the headline bug).** Each block is sent for NER in isolation — the model is never told which characters have already been recognised. The same character is therefore labelled inconsistently across blocks: **"Man"** in one, **"Bob"** in another, **"Bob Marley"** in a third, **"Marley"** in a fourth. Downstream voice assignment then treats these as different characters.

This plan addresses both, grounded in the [research findings](#9-research-findings--sources) (web-sourced, adversarially fact-checked, June 2026).

## 2. Goals / non-goals

**Goals**
- Structure-aware, token-budgeted chunking with overlap that never cuts mid-dialogue-turn.
- A persistent **canonical character registry** (canonical name + aliases) carried into every NER call so the same character maps to one identity book-wide.
- Schema + persistence changes so recognised mentions resolve to canonical characters before they reach voice assignment.
- Keep the existing per-`TextBlock` streaming pipeline and async model (ExecutorService + listeners + LiveData) — no coroutines, no rewrite.

**Non-goals (explicitly deferred)**
- Whole-book single-call processing (rejected — see §4).
- Sentence-by-sentence processing (rejected — see §4).
- Server-side coreference tooling (BookNLP / fastcoref / CoreNLP) — English-only and incompatible with the BYO-key/on-device tier; revisit only as an optional premium-backend enhancement if the registry proves insufficient.

## 3. Recommended strategy (executive summary)

Keep the per-`TextBlock` chunked pipeline, but make three changes:

1. **Re-chunk on structure** — paragraph/scene boundaries, **~800–1,200 input tokens per block**, **~10–15% overlap**, sized by *tokens* (JTokkit) not raw chars; never split a speaker turn.
2. **Carry a persistent canonical character registry** (canonical name + aliases + one-line description) as the **stable leading prefix** of every NER call — this is the single highest-leverage fix for the "Man/Bob/Marley" problem, and prompt caching makes repeating it nearly free.
3. **Change the NER output schema** so the model maps each detected character to an existing registry entry or flags `is_new_entity`, instead of re-inventing names per block.

Ship **single-pass-with-running-registry first** (Phase 1, fits the current pipeline), then evolve to **two-pass** (Phase 2, build a frozen roster first) to fully resolve progressive disclosure.

## 4. Key decisions (with rationale)

| Decision | Verdict | Why |
|---|---|---|
| **Whole book in one call?** | **No** | Context rot / lost-in-the-middle degrades attribution for mid-context info (verified "more than 20%", worst-case ~26–30 pp); coherent narrative hurts *more* than shuffled text because plausible distractors accumulate. Also, line-by-line NER ~doubles token count, so **max output tokens** — not the input window — is the real bottleneck. |
| **Sentence by sentence?** | **No** | A speaker turn spans multiple sentences while the attributing tag ("…Bob said") sits in a *different* sentence; isolating one sentence strips the context attribution needs. ~15–25k API calls for a 300k-word book. Sentence boundaries are fine as a *splitting heuristic*, wrong as the *call granularity*. |
| **Block size** | **~800–1,200 tokens, ~10–15% overlap** | Smaller-and-overlapped beats larger-and-bare for attribution. There is no real "2,500-token cliff" — degradation is continuous — so size for accuracy, not for "what fits." |
| **Entity consistency mechanism** | **Canonical registry as cached prompt prefix** | Verified pattern (LINK-KG reports ~45% fewer duplicate entity nodes; GraphRAG approximates via extract-then-summarize). |
| **Single-pass vs two-pass** | **Single-pass now, two-pass next** | Single-pass fits the streaming pipeline and delivers the bulk of the win; it cannot resolve progressive disclosure ("the man" later named "Bob"). Two-pass freezes the roster before attribution and fixes that. |
| **Auto-merge on shared surname** | **Never** | Documented failure mode (wrongly merging "Miss Woodhouse"/"Woodhouse"; confusing father/son or siblings). Merges must be high-confidence and LLM-adjudicated; allow splits. |

### Verified model facts (June 2026 — re-verify on every model upgrade)
- Max **output** token caps: GPT-4o 16,384 · Claude 3.5 Sonnet 8,192 · Gemini 3.1 Pro 65,536 (8,192 default) · Claude Opus 4.8 128K · GPT-5.5 128K out / ~1M ctx. The app's `gpt-5.4` (128K output) is well above the old `ft:gpt-4o` 16K ceiling, and the code caps `max_completion_tokens = 16000` — so output is **not** the binding constraint today at 800–1,200-token blocks (~2,000–3,000 tokens of annotated output, comfortable margin).
- **Prompt caching:** OpenAI automatic caching kicks in at a ≥1,024-token stable prefix, ~50–90% cached-input discount, no write fee. A ~3–5K-token instructions+roster prefix across ~200 blocks (~0.6–1M prefix tokens) drops roughly **10×** in cost — turning "send the full cast list every call" into the default. Requires the roster to be the **unchanging leading prefix**; cache survives ~5–10 min idle.
- **Batch API:** flat 50% off input *and* output, 24h SLA, **stacks with prompt caching** — use it for the non-interactive "uploaded a book, come back later" flow (Phase 2 Pass-1 and Pass-2), keep the synchronous path for interactive per-block review.

> ⚠️ Treat as unverified / do not over-rely on: the ">30%" lost-in-the-middle figure (real ~20%, worst-case ~26–30 pp); the "200K model breaks at 50K tokens" specific (dropped); the "5–20% structured-output failure rate" (measured rates range <1% to >30% by model/schema and largely vanish with strict decoding).

---

## 5. Phase 1 — single-pass running registry (ship first)

Delivers the bulk of the consistency win with minimal change to the existing streaming pipeline. Order-dependent; leaves forward-reference ("the man" → "Bob") cases provisional until Phase 2.

### 5.1 Chunking — `TextFileRepository`
- [ ] Add a token-budget dependency: **`com.knuddels:jtokkit`** (MIT, pure Java tiktoken-equivalent). Wire into `build.gradle`.
- [ ] Replace the blind char-count combine loop in **`GetSanitisedChunks`** with a recursive, structure-aware splitter targeting **~800–1,200 tokens** via a separator cascade (`\n\n` → `\n` → sentence-end → space). Keep complete speaker turns atomic using the existing start/end-marker detection in `processText` (`"…"` vs `—`); break *between* turns, never inside one.
- [x] **Cross-block context** — implemented as **preceding-context, not duplicate-and-exclude**: the trailing ≤3 lines of block *n* are passed to block *n+1*'s NER call as a read-only `[Preceding context]` section; never duplicated into block text or synthesized. See revised §5.6.
- [ ] Fix the known boundary-segment-loss bug (`repository-layer.md:99`) where the `else` branch flushes without appending the current segment.
- [ ] Retire / clearly mark the dead chunking code (`chunkFileData`, `sanitiseChunk`).

### 5.2 Persistence — `data/local/`
- [ ] Add a **`CharacterAlias`** entity: `(id, projectId, alias, canonicalCharacterId)` with an index on `(projectId, alias)`. Preferred over a `canonical_id` self-reference on `StoryCharacter` — cleaner for the reconciliation/merge pass and the alias resolver (use Alexandria-style transitive mapping with cycle detection).
- [ ] Keep `StoryCharacter` as the canonical row; its existing `(name, project_id)` unique index + `OnConflictStrategy.IGNORE` currently dedupes **exact names only**, which is exactly why aliases proliferate.
- [ ] Add a DAO for alias lookup/insert and "resolve surface_form → canonical" within a project.
- [ ] **Migration:** bump `AudiobookProjectDatabase` to `version = 2`. It currently uses `fallbackToDestructiveMigration` (wipes data) — acceptable pre-release, but if any users hold real projects, write a real `Migration` for the new table/columns instead of relying on destructive fallback.

### 5.3 Registry + prompt — `GptApiRepository`
- [ ] Build NER requests so the **registry prefix comes first**: a stable serialized roster (canonical name + aliases + one-line description + gender) plus the fixed instructions, with the variable block text **last** — required for prompt-cache prefix matching. Consider a per-project `prompt_cache_key`.
- [ ] Build the roster incrementally: after each block's response, append genuinely new characters and merge new surface forms into existing aliases, then feed the updated roster into the next block.
- [ ] Externalize the model IDs (`gpt-5.4` at `GptApiRepository:62` and `:131`) and their output caps into config — the catalog churns fast and tokenizers change.
- [ ] Branch on **`finish_reason == "length"`**: treat a length-truncated structured response as a **hard failure** (unrepairable — you cannot reconstruct lines never emitted), shrink that block, retry, and surface via the existing `BlockState.ERROR` path. Check the field explicitly rather than only try/catching the JSON parse.

### 5.4 Output schema — `data/network/`
- [ ] Extend `CharacterLinesResponseSchema` / `LineProperties` so each character entry carries **`canonical_name`, `surface_form`, `is_new_entity`, `confidence`** alongside the existing `character` / `gender`. Keep the schema **flat** (no nesting/recursion) to minimise output tokens and maximise schema adherence at length — for a classification-like task, strict structured output is among the least harmful "format tax" cases.
- [ ] Validate that the returned line count equals the input line count per block; mismatch → retry.

### 5.5 Resolve before persist — NER insert path
- [ ] In the NER insert path (`ProcessTextFileViewModel` capitalize + insert), resolve **`surface_form → canonical`** via the registry/alias table before persisting `CharacterLine.characterName`. On `is_new_entity` create a canonical `StoryCharacter`; otherwise reuse the canonical name so downstream voice assignment is consistent.

### 5.6 Cross-block context — *implemented as preceding-context (not duplicate-and-exclude)*
- [x] **Decision changed during implementation.** Rather than duplicating overlap lines into the next block and excluding them from synthesis/stitching (the original draft, which risked double-voiced audio given the glob-based stitcher), the trailing ≤3 lines of the previous block are passed to the next block's NER call as a read-only `[Preceding context]` section in the **user** message (the roster stays in the cacheable system message). The model is instructed to use them only for speaker attribution and never echo them; its `characterLines` still correspond one-to-one to the `[Input]` lines.
- Result: **no `CharacterLine` flag, no DB migration, no audio-pipeline change, and no double-voicing risk.** `ProcessTextFileViewModel.buildPrecedingContext` reads the previous block's trailing lines (`MAX_CONTEXT_LINES = 3`, capped 400 chars) from the in-memory `ProjectWithTextBlocks`; `GptApiRepository.getCompletion` takes the new `precedingContext` arg. (commit `d4859e5`)
- The original duplicate-and-exclude design — per-line `context-only` flag, exclude from the `textBlock_<blockId>_Line_<index>` synthesis + stitch glob — is **retained here only as the rejected alternative**, in case a future need to re-emit overlapped lines arises.

## 6. Phase 2 — two-pass roster + reconciliation (strongest design)

- [ ] **Pass 1 (build roster):** cheaply sweep the whole book (per-chapter entity extraction), reduce into a **frozen** canonical roster *before* attribution runs. Run via **Batch API** for cost/throughput. The frozen roster is the ideal stable cached prefix and removes the Phase-1 cache-invalidation problem (roster no longer grows per block).
- [ ] **Pass 2 (attribute):** attribute lines against the fixed roster, parallelizable per block, also Batch-API-eligible.
- [ ] **Reconciliation / merge pass before voice assignment:** cluster mention embeddings, then have the LLM adjudicate **merge-vs-split** per cluster. Resolve progressive disclosure by merging provisional descriptor-only entries ("unnamed man at the inn") into the named canonical entity; optionally back-fill earlier blocks' labels. Alias resolution is a **cascade** — string similarity → embedding similarity → LLM adjudication for ambiguous/same-surname cases — not fuzzy matching alone. **Never auto-merge on shared surname; allow splits.**

## 7. Risks & open questions

- ~~**Overlap creates duplicate lines**~~ — **resolved by design.** Overlap was implemented as read-only preceding-context in the prompt (§5.6), so no lines are duplicated, persisted, or synthesized — the double-voicing risk no longer exists.
- **Phase-1 registry prefix grows** as new characters appear, changing the prefix and reducing cache hit rate. Phase 2's frozen roster fixes it; until then accept partial caching or batch by roster-stable windows.
- **Same-surname / family collisions** — the most likely place to introduce *new* errors while fixing the old one. Keep merges high-confidence and LLM-adjudicated.
- **Progressive disclosure not fully solved in Phase 1** — needs two-pass or back-fill reconciliation.
- **Multilingual gap** — all classical literary-NLP tooling is English-only; Bulgarian and other titles rely entirely on the LLM+registry path. No measured accuracy baseline for non-English dialogue attribution — **open question**, worth a small eval set.
- **Cataphora limit** — even strong LLMs can't bind a forward reference until the reveal; a streaming registry inherits this. Mitigated, not eliminated, by reconciliation.

## 8. Acceptance criteria & evaluation

- [ ] A multi-block book where one character appears as ≥3 distinct surface forms resolves to **one** `StoryCharacter` with the others recorded as aliases.
- [x] No block splits inside a produced segment; cross-block context is supplied to NER as read-only preceding-context (never duplicated into block text, persisted, or synthesized) — see revised §5.6.
- [ ] Length-truncated NER responses are detected via `finish_reason` and retried at a smaller block size, ending in `REVIEWED`/`ERROR` rather than silently corrupt output.
- [ ] The roster is sent as the leading prefix and observed cache hits reduce per-block input cost (sanity-check against billing/usage).
- [ ] **Eval:** the repo has essentially no tests. Before/after, measure cross-chunk consistency (alias drift) against a small literary benchmark — **Project Dialogism Novel Corpus (PDNC)** or **LitBank** give ground-truth character clusters + quote attributions — at least for English, to prove the registry reduced drift. Add an eval fixture even if coverage stays English-only initially.

## 9. Research findings & sources

The decisions above are drawn from web-sourced, adversarially fact-checked research (June 2026). Key sources:

- Chroma — *Context Rot: How Increasing Input Tokens Impacts LLM Performance* — https://research.trychroma.com/context-rot
- Liu et al. — *Lost in the Middle* (TACL 2024) — https://aclanthology.org/2024.tacl-1.9.pdf
- Firecrawl — *Best Chunking Strategies for RAG (and LLMs) in 2026* — https://www.firecrawl.dev/blog/best-chunking-strategies-rag
- Pinecone — *Chunking Strategies for LLM Applications* — https://www.pinecone.io/learn/chunking-strategies/
- *A Systematic Analysis of Chunking Strategies for Reliable QA* (arXiv 2601.14123) — https://arxiv.org/abs/2601.14123
- LINK-KG — *LLM-Driven Coreference-Resolved Knowledge Graphs* (arXiv 2510.26486) — https://arxiv.org/abs/2510.26486
- Microsoft GraphRAG — *Methods* (gleaning + entity summarization) — https://microsoft.github.io/graphrag/index/methods/
- BookNLP (pipeline, English-only, MIT) — https://github.com/booknlp/booknlp
- *Improving Automatic Quotation Attribution in Literary Novels* (ACL 2023, ~50-word window) — https://arxiv.org/html/2307.03734
- *Evaluating LLMs for Quotation Attribution* (arXiv 2406.11380) — https://arxiv.org/abs/2406.11380
- *The Project Dialogism Novel Corpus* (arXiv 2204.05836) — https://arxiv.org/pdf/2204.05836
- *Let Me Speak Freely? Impact of Format Restrictions* (arXiv 2408.02442) — https://arxiv.org/abs/2408.02442
- OpenAI — Prompt caching — https://developers.openai.com/api/docs/guides/prompt-caching · Batch API — https://developers.openai.com/api/docs/guides/batch · Structured Outputs — https://developers.openai.com/api/docs/guides/structured-outputs
- Anthropic — Models overview (Opus 4.8 output cap; tokenizer note) — https://platform.claude.com/docs/en/about-claude/models/overview
- Alexandria Audiobook (roster carryover + alias resolver) — https://github.com/Finrandojin/alexandria-audiobook
- MultiActor-Audiobook (arXiv 2505.13082) — https://arxiv.org/html/2505.13082v1
- JTokkit — Java tiktoken-equivalent tokenizer (MIT) — https://github.com/knuddelsgmbh/jtokkit
