# Architecture Index

This folder is the authoritative architecture reference for **Audiobook Canvas**, a single-module Android app (Java) that turns a text file into a multi-voice narrated audiobook using Room for persistence and OpenAI/ElevenLabs for speaker recognition and speech synthesis.

**How to use this index:** each entry below summarizes one document. Read this index first, then open only the document(s) relevant to your task — you don't need to load all of them. Files are numbered in a suggested reading order, but each is self-contained and cross-links to the others.

## Documents

### [01 — Architecture Overview](01-overview.md)
The big picture: the single-Activity + Navigation MVVM stack, the layer diagram (views → viewmodels → repositories → local/network/singletons), the full package map, and the tech stack. **Start here** if you're new to the codebase.

### [02 — Build & Tooling](02-build-and-tooling.md)
How to build and run: the JDK-21-via-Android-Studio requirement (PATH java is too old), the exact Gradle commands, SDK/`local.properties` setup, where secrets live, the (stub-only) test situation, and the unrelated BMAD/`arch/` tooling to ignore. Read this before running any build.

### [03 — Data Model (Room Entities)](03-data-model.md)
The 8 Room entities, their columns and foreign keys, the entity-relationship diagram, the `BlockState` lifecycle enum, and the `Converters`. Note the destructive-migration warning. Read this when changing the schema or understanding what's persisted.

### [04 — Persistence Layer (Database, DAOs, Relations)](04-persistence-layer.md)
`AudiobookProjectDatabase` config and write executor, the `BaseDao<T>` generic-CRUD pattern, every aggregate DAO and its queries, and the four `@Relation` join POJOs. Read this when writing queries or adding DAOs.

### [05 — Repository Layer](05-repository-layer.md)
The eight repositories that hold all business logic — database façade, text chunking, OpenAI, ElevenLabs, on-device TTS, audio mixing, media storage — with their methods, threading, and config sources. Read this for almost any feature work.

### [06 — Network Layer & External APIs](06-network-and-apis.md)
The OpenAI and ElevenLabs integration: `OkHttpSingleton`'s two tuned clients, all Gson DTOs, and especially how OpenAI **structured outputs (JSON schema)** are modeled for speaker recognition and language ID. Read this when changing API calls or parsing.

### [07 — Text-to-Speech & Audio Pipeline](07-text-to-speech-and-audio.md)
The three interchangeable TTS engines, the `android_audio_mixer` stitch/background-music wrapper, and the file-naming/ordering/MediaStore-publishing conventions. Read this for synthesis, mixing, or file-handling work.

### [08 — Presentation Layer (MVVM, Navigation, Views)](08-presentation-layer.md)
`MainActivity`, the `nav_graph` flow, the two ViewModel scoping strategies (nav-graph vs fragment) and why, every ViewModel/Factory/Fragment/Adapter and its role. Read this when touching UI, navigation, or ViewModels.

### [09 — End-to-End Processing Pipeline](09-processing-pipeline.md)
The spine: how a picked text file becomes a published audiobook, stage by stage (API-key gate → create → chunk → recognize → review → synthesize/stitch/mix → publish), with the `BlockState` state machine. **Read this second after the overview** to see how the layers cooperate.

### [10 — Concurrency, Lifecycle & Callback Conventions](10-concurrency-and-lifecycle.md)
The thread pools, the `data/listeners` callback interfaces, ViewModel cleanup rules, and the rotation/one-shot-guard patterns that pervade the UI code. Read this before adding any async work or LiveData observer — most subtle bugs live here.
