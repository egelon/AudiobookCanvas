# Product

<!-- impeccable:product-schema 1 -->

## Platform

android

## Users

Readers who own ebooks (TXT/EPUB/PDF/DOCX) and want to listen to them as multi-voice audiobooks, mostly on a phone. Right now the main user is the developer, running it as a personal project. A Play Store release is planned (Play Billing for sound packs already exists), but no public audience has been confirmed yet.

## Product Purpose

Turn a book the user owns into a listenable audiobook with a distinct voice for each character. The steps are import, detect language, chunk, AI named-entity recognition (dialogue vs. narration per character), assign a TTS voice per character, synthesize each line, and bake per-block pages with optional ambience. Success means the user ends up with an audiobook they actually want to listen to, after reviewing and correcting it as little as possible.

## Positioning

A book becomes a cast performance, not a single narrator reading it. Characters are detected per line, each gets its own voice, and scene-aligned ambience plays underneath.

## Operating Context

- Long-running pipeline: each text block moves through states (not requested → waiting on AI → not reviewed → reviewed, or error). Much of the UI is review and correction of AI output: line attribution, character voices, scene ambience.
- Ends in a background player (Media3, notification controls, per-project resume points).
- Bring-your-own OpenAI API key set in Settings. Nothing works until the key is valid.
- Phone first. Adaptive layouts exist for w600dp and w840dp.

## Capabilities and Constraints

- Native Android Views (XML layouts, Java, Material Components). Not Compose.
- minSdk 29, targetSdk 33, compileSdk 35.
- Status vocabulary (idle, in progress, processing, review, done, error) carries meaning across project and block lists.
- Voice gender and character role chips appear across character screens.

## Evidence on Hand

No marketing assets, logos, testimonials, or user metrics. Don't fabricate any.

## Product Principles

1. The book is the hero. Its text, characters, and voices matter more than the chrome around them.
2. Pipeline state must be readable at a glance. The user should always know what is waiting on the AI, what needs review, and what is done.
3. Reviewing is the core labor. Make correcting AI output fast and low-friction.
4. Native and trustworthy. Material 3 conventions, so it feels like a first-class Android app.
