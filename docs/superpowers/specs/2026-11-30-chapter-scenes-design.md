# A new chapter always starts a new scene — design

Date: 2026-11-30 · Status: draft for owner approval (builder check done) · Owner-approved approach: A

## Intent and why

Scenes drive everything audible beyond the voices: the ambience bed and one-shots, the scene list, and
generated sounds. A scene that runs across a chapter break plays the previous chapter's atmosphere
over the new one.

On the owner's phone, project 12 "New Audiobook" (imported 2026-11-28 01:57):
- **Scene 2** starts with "…she let herself breathe."
- In the middle of that same narration line comes "Chapter Two. The Tavern at the Crossroads".
- The tavern chapter therefore sits inside the storm scene, and plays rain + tension instead of a
  tavern.

The owner's rule: **whenever a new chapter starts, that is a new scene, always.** Books arrive as EPUB,
TXT, PDF or DOCX, in any language, with any chapter marker.

## Why it happens (root cause, from the code)

- **Headings lose their line.** `TextFileRepository.processText` merges all narration between two
  quotes into one segment and turns every line break into a space (`cleanText`: `\s+` → " ", ~line
  201). This happens in its English-style branch, where open and close quote marks differ. A heading
  with no dialogue right before it becomes the middle of a sentence. The Bulgarian dash branch
  already keeps one segment per paragraph.
- **Scenes cut only at line starts.** Both analysis paths (gpt-5.4 and the local chain) place scene
  boundaries only at line starts, so neither the model nor a rule can cut inside that merged line.
- **The chain drops one-line scenes.** Its `scenesDecode` merge step drops a one-line scene followed
  by another (lab LEDGER rows 12 and 18 already noted it "deletes true short openings ('CHAPTER
  SIX')"). Even a heading that is its own line can fold into the previous scene.
- **Nothing in the app knows about chapters today.**
  - The EPUB importer knows the spine-document and `h1`–`h6` boundaries and throws them away.
  - The DOCX importer ignores `pStyle` headings.
  - The PDF importer never reads the outline.

## Goals

- **Each detected chapter heading becomes its own line** in the stored book text. That puts a line
  start at every chapter start.
- **After scene analysis, a scene never spans a chapter start**, on every analysis path: gpt-5.4,
  OpenRouter/Nemotron, Gemini and on-device Gemma.
- **The part of a scene after a chapter start gets an analysis that fits the new chapter.** Its sounds
  must not carry over from the previous chapter (see "Splitting").
- **Detection works across formats and languages:**
  - **Structured formats:** EPUB, DOCX and PDF use their own structure where it exists.
  - **Plain text** and unstructured content: heading-like lines in many languages.

## Non-goals

- Section-break separators inside a chapter (`***`, `* * *`, `#`) do NOT force a scene. **(Controller's
  reading of the owner's answer; owner to correct if wrong.)**
- No model or prompt changes: no new schema field, and no lab re-tuning of the chain. A model-side
  flag (approach B) stays possible later.
- No re-processing of books already imported. Chapter detection applies to new imports; the owner
  re-imports a book to get it.
- No chapter navigation UI in the player (possible later).

## Anti-goals

- **Splitting scenes on false headings**, e.g. a dialogue line "Chapter two was the worst," or a
  one-word paragraph like "Silence." This would fragment soundscapes.
- **A database change that wipes the owner's installed projects.** The app is pre-release: any Room
  schema change falls back to a destructive migration, which would delete Dune and the rest.
- **Changing how ordinary paragraphs are split**, i.e. line counts, cost or voices beyond the heading
  lines.
- **Breaking the lab's byte-parity contract for the chain** (data/CLAUDE.md, cloud-model item 2).

## Constraints

- **`\n` is a line separator** throughout: chunks join segments with `"\n"`, and line↔byte mapping,
  `ner_block` "one entry per line", `ChainSegment` and `LineSpanMapper` all depend on it. So a heading
  becomes its own segment, which yields its own line, and no blank lines are introduced.
- **The canonical source file is the concatenation of the cleaned chunks** (Task 04 decision). Chapter
  offsets must therefore be computed in cleaned-source byte coordinates.
- **`processText` is the shared chunker.** app/CLAUDE.md says the spike and the chain may not change
  it. This change is an intended app-side change to it, and the contract doc gets updated in the same
  change.
- **The chain's prompts are generated from the lab and are never hand-edited.** This design leaves
  them untouched.
- **No Room schema change** (see the anti-goals).

## Approaches (owner picked A)

| | Approach | Trade-off |
|---|---|---|
| **A (chosen)** | Deterministic: detect chapter starts at import (format structure first, plain-text heading heuristics otherwise), keep each heading as its own line, and force a scene boundary at every chapter start after analysis, in code. | Same behaviour for every analysis provider, no prompt or lab changes, zero per-chunk cost. A heading in a style none of the rules know is missed; the rule set can grow over time. |
| B | Model-decided: keep line breaks, add a "chapter starts here" field to the scene analysis. | Handles odd markers, but changes the gpt-5.4 schema, needs lab re-tuning of the local chain, and small local models miss headings. |
| C | Both. | Most robust; two systems to maintain. |

## Design

### 1. Importers mark headings (structural signal)

Every importer still returns one String. They now mark structural headings in it:
- **The marker:** each structural heading is emitted as its own paragraph, preceded by a private-use
  marker character (`U+E000`). The chunker consumes the marker (see 3), so it never reaches the source
  file or TTS. *(my call: keeps the String-based importer API; a structured return type would touch
  every importer and listener.)*
- **EPUB:** text of `h1`–`h3` elements. A spine document boundary alone is NOT a chapter, since title
  pages and notes are separate files too. But the first heading-like line of a new spine document
  counts.
- **DOCX:** paragraphs whose `pStyle` is a heading style: `Heading1`–`Heading3`, `Title`, or
  localized style IDs mapped through `styles.xml` where the ID isn't obvious. *(builder: read
  `styles.xml` or `outlineLvl` only if needed for localized IDs.)*
- **PDF:** top-level outline/bookmark entries (`PDDocumentOutline`). Map each entry's destination page
  to the first matching heading-like line on that page. Without an outline, plain-text rules apply.
  *(builder: PDFBox page → text-position mapping detail.)*
- **TXT:** no structure. Plain-text rules apply.

### 2. Plain-text heading rule (all formats, for unmarked lines)

A paragraph counts as a chapter heading when ALL of these hold:
- it is short: ≤ 80 characters, at most ~10 words;
- it stands alone as a paragraph, with line breaks before and after it in the importer's output;
- it is not speech: it contains no dialogue quote marks of the book's language;
- AND it matches one of:
  - a chapter word in any of a table of languages, followed by a number: a digit, a Roman numeral, or
    a number word in that language. The table covers at least: en Chapter/CHAPTER, bg Глава/ГЛАВА, de
    Kapitel, fr Chapitre, es/pt Capítulo, it Capitolo, ru/uk Глава/Розділ, pl Rozdział, nl Hoofdstuk,
    sv/da/no Kapitel/Kapittel, cs/sk Kapitola, ro Capitolul, tr Bölüm, el Κεφάλαιο;
  - a book-part word, alone or with a number: Prologue/Epilogue/Part/Book/Interlude and their
    equivalents (Пролог, Епилог, Част, Книга…);
  - a bare number line: a digit or a Roman numeral (I, II, … XL), optionally followed by "." —
    accepted only when at least two such lines exist in the book;
  - a line in ALL CAPS of ≤ 6 words that immediately follows a heading-number line. That second line
    is the chapter title, and merges with the number line into one heading line.

*(my calls: the thresholds and the language table. The builder may extend the table; the "at least two
in the book" guard prevents a lone "I." from counting.)*

**What a "paragraph" is.** *(my calls, from the builder check)*
- In text that has blank-line paragraph breaks, a paragraph is a blank-line-separated block.
- **Hard-wrapped text** (PDF output, Gutenberg-style TXT) is text where most lines are short and
  blank lines separate the paragraphs. There, a heading must be its own blank-line-separated block. A
  wrapped line is never a heading on its own, and the title-merge rule only joins lines that are each
  their own block.
- **Page furniture is never a heading candidate:**
  - in PDF text, any line that repeats on three or more pages (running heads, page numbers, "CHAPTER
    TWO" printed on every page);
  - in PDF text, a bare-number line (page numbers). The bare-number rule is off for PDF.
- **Contents lists:** a run of three or more consecutive heading lines with no body text between them
  is a contents list. None of its lines is a chapter start; the real headings come later, each
  followed by body text.

A heading and its title on the next short line (e.g. "Chapter Two." then "The Tavern at the
Crossroads") form ONE heading line, so the title is spoken with it.

### 3. Chunker keeps headings as their own segment

- **Where:** `processText` (both branches).
  - A marked heading (marker consumed) and a plain-text-rule heading are emitted as their own
    narration segment.
  - Everything else is unchanged, including `cleanText`'s whitespace collapsing inside non-heading
    segments.
- **Chunk boundaries:** `GetSanitisedChunks` is unchanged, except that a heading segment never ends a
  chunk. If a heading would be the last segment of a chunk, it moves to the next chunk, so a chapter
  never starts on a chunk's last line. *(my call: keeps a heading line with its chapter's first lines
  for the scene model.)*
- **Offsets:** the chunker records the cleaned-source byte offset of each heading line's start.
  `ChunkOffsets` gives chunk spans, plus the line offset inside the chunk.

### 4. Chapter starts are stored with the book (no DB change)

- **The file:** a sidecar `filesDir/book_<projectId>.chapters.json`, written once next to the
  canonical source file in `BookSourceRepository.writeSource`. It holds
  `{ "version": 1, "chapters": [ { "start": <byte offset>, "title": "<heading line>" }, ... ] }`.
- **Reading it:** `BookSourceRepository.readChapterStarts(projectId)` returns an empty list when the
  file is missing (books imported before this change).
- **Cleanup:** project delete removes the sidecar along with the source.

### 5. Scenes split at chapter starts (deterministic post-step)

- **One place for both analysis paths:** `ProcessTextFileViewModel.persistScenesAndCarry`, between
  `LlmSceneAnalyzer.carryForward` and `SceneRepository.persistScenes`, on `cr.toPersist`. Both paths
  meet there with absolute byte offsets.
- **The rule:** a pure helper `ChapterSceneSplitter.split(drafts, chapterStarts, chunkStart, chunkEnd)`
  makes sure no draft spans a chapter start C.
- **For each draft D that spans C** (D.start < C < D.end):
  - D is cut at C. C is always a line start, because the heading is its own line.
  - **The part after C:** if the NEXT draft in this chunk starts inside the same chapter (before the
    next chapter start or the chunk end), that next draft is extended back to start at C. It takes the
    new chapter's real analysis: description, cues, mood, POV.
  - Otherwise (C falls inside the chunk's LAST scene), the part after C becomes the new **open scene,
    marked "chapter start"**. This is common, not rare: it happens whenever a chapter begins inside a
    chunk's last scene.
    - It is persisted now as a placeholder copying D's description and mood, **with no sound cues**,
      so it is never wrong, only quiet.
    - When the next chunk is analysed, its first scene ALWAYS takes over from C, whatever the model
      said about `continues_open`. That scene is extended back to start at C with its own analysis
      unchanged (no averaging, no merged description), and the placeholder is replaced.
    - Only if the book ends before another chunk does the placeholder stay as the final scene, without
      cues. *(my call: this meets the owner's goal that a new chapter never carries the previous
      chapter's sounds.)*
    - *(builder: verify the placeholder, as the open trailing scene, is not considered READY for audio
      before the next chunk replaces it — `util/SceneReadiness` — so no page is baked from it
      mid-run.)*
- **Carry-over across chunks:**
  - If a chapter starts at this chunk's first byte, the incoming open scene is NOT continued. Force
    `continues_open = false` before `carryForward`.
  - A "chapter start" open scene (above) is never merged or averaged by `carryForward`; it is
    replaced, as described.
  - If the last draft is split, the new open scene starts at the last chapter start inside it.
- **The chain's `merge_single`** (drops a one-line scene followed by another) stays as it is. The
  post-step restores the chapter boundary regardless of what the model or decoder did.
- **Line ownership:** scene offsets stay on line starts, so line-to-scene assignment by overlap stays
  one-to-one.

### 6. What the user sees

- The heading is its own Narrator line ("Chapter Two. The Tavern at the Crossroads"), voiced by the
  narrator voice.
- Any pause is only what the voice engine produces at the end of a line; no silence is inserted.
  *(my call: the bake lays clips end to end, and adding gaps would change the ambience timeline.)*
- Scenes in the list now start at chapter headings.

## Verification expectations

- **JVM tests:**
  - the heading rule: positives across languages and forms; negatives such as a dialogue line,
    "Silence.", a lone "I." in a book without others, and mid-paragraph "chapter";
  - `processText` emits a heading as its own segment in both branches, with the marker consumed and
    nothing else changed;
  - the chunk-boundary rule;
  - sidecar write and read;
  - `ChapterSceneSplitter`: the cut, extend-next, copy fallback, chapter at the chunk start, and the
    open-scene start;
  - the EPUB h-tag, DOCX heading-style and PDF outline marking (unit-level with small fixtures).
- **Existing tests:** the ones that pin current import, chunking and scene behaviour stay green, or
  are updated only where they encoded the old flattening (named in the plan).
- **Lab parity:** `ExtractionChainTest` and the golden replay are unaffected; chain code is unchanged.
- **Device:**
  - Re-import the project-12 text file. "Chapter Two. The Tavern at the Crossroads" is its own line,
    scene 2 starts there, and its bed is tavern-like, not rain.
  - A Bulgarian EPUB (Dune) re-import shows chapter headings as their own lines and scenes starting
    at them.

## Left to the builder

- The exact regexes and number-word tables.
- PDFBox outline-to-text mapping.
- DOCX localized style resolution.
- How the marker travels through `cleanText`.
- Test fixtures.

## Risks

- **False positives** on unusual short paragraphs. The guards: speech exclusion, the "≥2 bare-number
  lines" rule, and the length limits.
- **EPUB books that use styled `<p>`** instead of `h*` for headings fall back to plain-text rules.
- **Re-import is needed** for existing books. Their generated pages and sounds are re-made.
