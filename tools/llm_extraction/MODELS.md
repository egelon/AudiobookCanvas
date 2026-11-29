# Model comparison (same passes, same variants, same scoring)

Reference = the app's stored gpt-5.4 output (book 1, chunks 0-9). Teacher-forced = each pass gets gpt-5.4's
upstream; chain = every pass gets the previous passes' own output, chunks 0-9 in order, 5 seeds.
Variants: profile v1, cast v3, speakers v8 (chain: v8), scenes v6, sound v2, delivery v1 (chain best2).

| metric | Gemma-4-E4B-it Q4_0 (LM Studio, raw mode) | Gemma-3-4B-it bf16 (OpenRouter, Parasail) |
|---|---|---|
| speakers, teacher-forced (acc_adj) | **0.868** | 0.611 |
| speakers, chain | **0.868** | 0.585 |
| scenes boundary F1 (1:1, +-1 line) | **0.485** | 0.228 |
| cast: reference speakers available | **0.916** | 0.836 |
| cast: people listed per chunk (ref-like ~8) | 8.4 | 24.3 (returns the whole roster) |
| delivery mood agreement | **0.547** | 0.31 |
| sound key Jaccard / cues per scene (ref ~3.5) | **0.23 / 3.3** | 0.09 / 2.0 |
| app parser on chained output (failed sections, spans exact) | 0, 683/683 | 0, 683/683 |
| wall time per chunk (chain, 5 chains in parallel) | ~367 s (PC GPU, shared) | ~66 s |

Notes: Gemma 3 on OpenRouter needs the lax-provider handling (`lab/common.py _call_openrouter`); scores are
a lower bound for the model, but the gap is far larger than what salvaged fields can explain (speaker
replies were complete in every run after re-asks). The prompts were tuned on Gemma 4; Gemma 3 may gain
from its own tuning, but it starts ~26 points behind on the most important pass.

## 2026-11-25: Nemotron 3.5 Super (free, OpenRouter) vs Gemma 4 E4B, current variants

Variants: profile v1, cast v3, speakers v16, scenes v6, sound v7, delivery v1; chain = `chains/best3.json`.
Nemotron: `nvidia/nemotron-3.5-super-vl:free` (NVIDIA endpoint, strict `structured_outputs`, `OR_REASONING=off`
like the phone), `LAB_RUNS=runs_nemotron35`, 0 failures, 0 schema issues. Teacher-forced numbers are on
Gemma's chunk set (dev 0,2,4,6,8,9; profile 0,4,8) for a like-for-like comparison.

| metric | Gemma-4-E4B (local) | Nemotron 3.5 Super (free) |
|---|---|---|
| speakers, teacher-forced (acc_adj) | 0.903 | **0.968** |
| speakers, chain (5 seeds, chunks 0-9) | **0.885** | 0.831 (per-chunk range 0.09-1.0) |
| profile POV / genre / language | 0.80 / 1 / 1 | **1 / 1 / 1** (author never filled: both) |
| cast: reference speakers available / people per chunk | 0.916 / 8.4 | **0.943** / 11.9 |
| scenes boundary F1 (P / R) / scenes per chunk (ref 5.8) | 0.485 (0.41 / 0.63) / 8.2 | **0.536** (0.71 / 0.49) / 4.7 |
| sound key Jaccard / role agree / mood-bed share (ref 0.58) | 0.239 / **0.846** / 0.77 | **0.337** / 0.728 / 0.67 |
| delivery mood agreement | 0.546 | 0.563 |
| chain wall time per chunk | ~463 s (PC GPU) | ~52 s |

The chain loss is the lab's roster carry-over, not the speaker pass: Nemotron's cast pass attaches pronouns
and other people's names as aliases (Jaina gets "she", "Taretha Foxton"), which `make_labels` then turns
into the speaker label ("she"); Kael'thas (curly apostrophe) gets the label "thas". Given those labels the
model picks a wrong roster name for whole chunks (c9: "Jorum Balnir" / "Kamiku"; c2: "Vara Balnir").
Gemma's leaner cast output does not trigger it.

Fixed in `chains/best4.json` (`roster_hygiene` + speakers v19, LEDGER row 37), run on Nemotron only (seeds 1,3,5):
chain speaker accuracy 0.808 -> **0.937** (same seeds), worst chunk 0.09 -> 0.52; with seed 2 added (1,2,3,5)
0.814 -> **0.925**. Then `chains/best6.json` (`roster_hygiene: 2` + speakers v20 name-only labels, LEDGER rows
38-39): seed 2 0.831 (best3) -> **0.953**, every chunk >= 0.86. One seed so far; not yet run on Gemma.

## 2026-11-26: Gemini API free tier, the app's single production call

`prod_call.py` sends the app's real one-call request (stored production prompt + strict schema) per chunk,
chained like the app (roster and carry state from the model's own replies), chunks 0-9, one run.

| metric | gemini-3.5-flash-lite (LOW) | Gemma-4-E4B chain best3 (lab passes) |
|---|---|---|
| speakers (lines) | 0.870 | 0.885 |
| cast: reference speakers available | 0.877 | 0.916 (teacher-forced) |
| POV | 10/10 | 0.80 |
| scene boundary F1 | 0.105 (line numbers past the chunk end in 9/10 chunks) | 0.485 (teacher-forced) |
| one entry per input line | 6/10 chunks (4 split narration into sentences) | by construction |
| time / chunk | ~36 s | ~463 s |

gemini-3.8-flash and gemini-3.6-flash returned HTTP 503 ("high demand") on every request on the free tier;
failed requests still count against the daily quota (20/day for 3.8 Flash).

Same model through the lab chain (`LAB_BACKEND=gemini GEMINI_MODEL=gemini-3.5-flash-lite GEMINI_THINKING=MINIMAL`,
`chains/best6.json`, seed 1): speakers **0.911** (Gemma best3 0.889, Nemotron best6 0.953), scene boundary F1
**0.645** (Gemma 0.505, Nemotron 0.623), ~103 s per chunk on the free tier including rate-limit waits.
The sound pass's schema had to be relaxed for Gemini (see `lab/gemini.py`).

## 2026-11-26: the app's Java port of best6 (`app/.../data/extraction/`), live on Nemotron

Port parity: on a seeded fake model, every request was byte-identical to `chain.py`'s, and the output and roster
matched (`export_chain_golden.py`, 60 calls over 10 chunks).

Live run (free `nvidia/nemotron-3.5-super-vl:free`, Java `OpenRouterClient`, `score_java_chain.py`), stopped after 8 of
10 chunks: speakers **0.944**, scene boundary F1 **0.665**, ~59 s per chunk. The app's `ChunkExtractionParser` took every
chunk with no failed section. This is in line with the lab's Nemotron best6 (0.953 / 0.623 over 10 chunks, 1 seed).

## 2026-11-29: Nemotron 3.5 Super (free, OpenRouter) on PDNC human labels, old vs new tag rules

First model run on the human gold standard. `nvidia/nemotron-3.5-super-vl:free`, `OR_REASONING=off`, provider
unpinned, speakers pass teacher-forced (PDNC's own character list: roster so far + people in the chunk), one
seed, every chunk of six novels: 201 requests, 0 failures, 10,122 scored speech lines. One set of replies
(speakers v23), re-decoded under the older rule sets with `redecode.py`, so the three columns differ by the
decode rules only.

| speech lines right | v20 (old rules) | v22 (name tags v2) | v23 (+ continuation v2) |
|---|---|---|---|
| all | 0.821 | 0.831 | **0.849** |
| explicit ('said Jane') | 0.914 | 0.938 | **0.942** |
| anaphoric ('he said') | 0.864 | 0.866 | **0.886** |
| implicit (no tag) | 0.723 | 0.727 | **0.755** |
| Alice's Adventures in Wonderland | 0.921 | 0.959 | **0.963** |
| Daisy Miller | 0.796 | 0.834 | **0.867** |
| The Sign of the Four | 0.861 | 0.862 | **0.883** |
| The Sun Also Rises | 0.838 | 0.839 | **0.868** |
| A Handful of Dust | 0.713 | 0.722 | **0.738** |
| Pride and Prejudice | 0.885 | 0.891 | **0.892** |

Per PDNC quotation (a quotation is right only when all its lines are): 0.795 -> 0.803 -> 0.823; for speakers with
at least 10 quotations 0.825 under v23. The Llama-3 8B paper reports 0.885-0.906 on that measure with the gold
alias list, 4096-token overlapping chunks and all of PDNC, so the comparison is loose.

Of the 1,525 lines still wrong under v23, 1,266 name another cast member, 252 are 'Unknown' and 7 'Narrator'.
One cause is in our choice list, not the model: it held one label per person, and a constrained choice
completes whatever the model starts to write. George Wickham's label was 'Mr. Wickham'; the model wrote
'W...' and got the only value that starts so, 'Watson'. Mrs. Walker's label was 'Walker'; the model wrote
'Mrs' and got 'Mrs. Miller'. 357 of the 1,525 wrong lines have that shape. Fixed in the next section.

## 2026-11-29: Nemotron on PDNC, the speaker choice list (speakers v24, v25)

Same model, novels and protocol as the section above; each variant is its own run (the request changes), one
seed. PDNC's placeholder speakers ('_group', '_unknowable', 'Unknowable') are now out of the cast and unscored,
so v23 was re-run on the two novels that had them: 10,073 scored lines.

| speech lines right | v23 (labels only) | v24 (+ every form the chunk uses) | v25 (+ labels counted as whole words) |
|---|---|---|---|
| all | 0.849 | 0.902 | **0.906** |
| explicit | 0.941 | 0.970 | **0.971** |
| anaphoric | 0.888 | 0.931 | **0.945** |
| implicit | 0.754 | 0.832 | **0.833** |
| Alice's Adventures in Wonderland | 0.963 | 0.984 | **0.990** |
| Daisy Miller | 0.867 | **0.976** | **0.976** |
| The Sign of the Four | 0.883 | 0.894 | **0.938** |
| The Sun Also Rises | 0.870 | **0.883** | 0.877 |
| A Handful of Dust | 0.732 | 0.840 | **0.849** |
| Pride and Prejudice | 0.892 | **0.957** | 0.951 |

Per PDNC quotation, speakers with at least 10 quotations: 0.828 -> 0.887 -> 0.890 (Llama-3 8B in the paper:
0.885-0.906, all of PDNC, larger overlapping chunks, the full gold alias list).

- **v24** is the large step (+5.3 points, every novel up): the choice list holds each person's label, canonical
  name and the aliases the chunk uses; the prompt is unchanged. Cost: the request schema roughly doubles (A
  Handful of Dust: up to 165 KB, 158 values per line), because the list is repeated for every speech line.
  Nemotron took it without a failure; Gemini's schema compiler and the phone grammar are untested.
- **v25** is small (+0.4 points, 39 lines) and inside one-seed churn: lines whose label did not change flip both
  ways (A Handful of Dust: 87 lost, 103 won). Where the label did change, it won 44 lines and lost 17 in the
  four novels checked ('Voice' -> 'Thaddeus', 'Wooden-Legged' -> 'Jonathan'; the old count found 'Son' in
  'person'). Kept as a bug fix, not as a measured gain.
- From the old rules to v25 on these six novels: 0.821 -> 0.906.
