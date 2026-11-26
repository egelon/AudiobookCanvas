# docs — documentation set

Local DOX contract. Rail: root [CLAUDE.md](../CLAUDE.md).

## Purpose

The project's durable written knowledge: the authoritative architecture reference, soundscape implementation notes, and dated plans.

## Ownership

- `architecture/` — the **authoritative, source-grounded** per-layer deep dives (file/line refs, Mermaid diagrams, gotchas). `index.md` is the map; the root CLAUDE.md `## Architecture` summary is orientation only and defers here.
- `soundscape-implementation/` — soundscape design + `AMBIENCE_MANIFEST.md` format notes.
- `superpowers/plans/` — dated planning docs, named `YYYY-MM-DD-<slug>.md`.
- `superpowers/specs/` — dated design docs (intent, goals/non-goals, approaches, decisions), named `YYYY-MM-DD-<slug>-design.md`; the input to a matching plan.
- `research/` — dated, source-cited research reports (e.g. model/library evaluations), named `YYYY-MM-DD-<slug>.md`; historical once dated, like plans.
- A stale `doc/architecture/` (singular) also exists at the repo root; `docs/architecture/` (plural) is the live one.

## Local Contracts

- When the app's architecture changes, update the matching `architecture/` document in the same change and keep `index.md` and the root CLAUDE.md summary consistent (per the DOX pass).
- Plans are historical once dated; add a new dated file rather than rewriting an old plan's intent.

## Work Guidance

## Verification

## Child DOX Index

_No child contract docs below this node yet._
