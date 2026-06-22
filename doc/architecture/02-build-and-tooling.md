# 02 — Build & Tooling

## Toolchain versions

- **Gradle** 8.10.2 (wrapper), **Android Gradle Plugin** 8.8.0, **Kotlin Gradle plugin** 1.8.10, **Navigation Safe Args** 2.5.3.
- `compileSdk` / `targetSdk` = 33, `minSdk` = 29.
- `sourceCompatibility` / `targetCompatibility` = Java 11.
- `buildFeatures.viewBinding = true` and `dataBinding.enabled = true` are both on, so generated `*Binding` classes and `<layout>`-based binding are both available.
- Safe Args generates `<Fragment>Directions` / `<Fragment>Args` classes from `app/src/main/res/navigation/nav_graph.xml`.

## The JDK gotcha (important)

The `java` on the machine `PATH` is **JDK 1.8**, which is too old for Gradle 8.10.2. Builds must use the **JDK 21 bundled with Android Studio**. Always set `JAVA_HOME` for the invocation:

```bash
# Fast Java-only compile check (~14s warm) — the standard "does it compile" gate
JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:compileDebugJavaWithJavac --console=plain

# Full debug APK
JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew assembleDebug --console=plain
```

- The Android SDK lives at `F:\Programs\Android_SDK`, declared as `sdk.dir` in `local.properties` (which is **not** in version control — it must exist locally for any Gradle invocation to succeed).
- Prefer `:app:compileDebugJavaWithJavac` to validate code changes quickly; reserve `assembleDebug` for producing an installable APK.

## Tests

There is **no real test suite** — only the generated stubs:
- `app/src/test/java/.../ExampleUnitTest.java` (JUnit 4, local JVM).
- `app/src/androidTest/java/.../ExampleInstrumentedTest.java` (Espresso/AndroidJUnit, on-device).

Commands, if/when tests are added: `./gradlew test` (unit) and `./gradlew connectedAndroidTest` (instrumented, needs a device/emulator). Running the full build downloads dependencies, so first runs need network access.

## Secrets & configuration

- The **OpenAI API key** is user-supplied at runtime via `SettingsFragment` and read from default `SharedPreferences` under the key `openai_API_key`.
- The **ElevenLabs API key is hardcoded** in `ElevenlabsApiRepository` (this is an experimental branch). Do not add more hardcoded secrets; prefer routing new keys through `SharedPreferences` like the OpenAI key.
- OpenAI endpoints come from string resources (`R.string.openai_completions_endpoint`, `R.string.openai_speech_endpoint`); the ElevenLabs endpoint is hardcoded.

## Unrelated tooling in the repo

The repo carries a **BMAD-METHOD** agent setup: `.bmad-core/`, `AGENTS.md`, and `.claude/commands/BMad/`. This is process/automation tooling for Codex/BMAD agents and has nothing to do with the Android build — ignore it for normal app development.

The `arch/` directory at the repo root holds legacy design artifacts (a binary `.ddd` diagram, a MySQL Workbench `.mwb` model and exported `.sql`, sample API JSON, scratch notes). It predates this documentation; treat `doc/architecture/` (this folder) as the source of truth.
