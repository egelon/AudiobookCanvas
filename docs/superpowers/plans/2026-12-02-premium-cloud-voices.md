# Premium cloud voices, ElevenLabs sounds, key vault, GPT-6.2 Sol — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add Soniox and ElevenLabs as premium voice engines and ElevenLabs as a scene-sound source, all on the user's own keys. Store every API key in an Android Keystore vault, and move book analysis to `gpt-6.2-sol`.

**Architecture:**
- **Engines:**
  - The two engines are new `VoicePreferences.VoiceMode` values.
  - Each has its own repository (`SonioxTtsRepository`, `ElevenLabsTtsRepository`).
  - `SceneAudioOrchestrator` dispatches lines to them through the existing semaphore and retry rules. A premium failure is a job failure, never a fallback.
- **Sounds:** ElevenLabs sounds get their own repository (`ElevenLabsSoundRepository`). It produces the same `SoundGenRepository.Outcome` that `SceneSoundSource` already turns into layers.
- **Keys:** they live in `util/SecureKeyStore`, which encrypts with AES-256-GCM using a key held in AndroidKeyStore. The Settings key fields reach the vault through a `PreferenceDataStore`.

**Tech Stack:**
- Java 11, MVVM with listener-based async.
- OkHttp 4.11, with MockWebServer 4.11 for tests (new test dependency).
- Room (v15).
- `javax.crypto` with AndroidKeyStore.
- JUnit and Robolectric 4.11.1.

**Spec:** `docs/superpowers/specs/2026-12-02-premium-cloud-voices-design.md`. Read it before any task; every decision below argues from it.

## Global Constraints

- All source is Java (Java 11 level). Use no `List.of`/`Map.of` (minSdk 29, no desugaring). No coroutines or RxJava.
- Build: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew ...`, run from the repo root in Git Bash.
- **Never log, toast or put a key in an exception, test output or file.** Debug `BodyLoggingInterceptor` logs bodies only, so keys go in headers, never in bodies or URLs.
- **Premium provider HTTP uses its own plain OkHttp client.** Never use `OkHttpSingleton.getGptApiClient()` or `createRequest`/`createGetRequest`, which attach the OpenAI key. Validation GETs set `CacheControl.FORCE_NETWORK`.
- **Never write an HTTP error body to a clip or sound path.** Write to `<name>.tmp`, then rename. Delete the partial file on failure.
- **Every user-visible word comes from `res/values/strings.xml`.**
- Every resource declared under a width qualifier needs a base declaration. Run `:app:lintVitalRelease` after resource changes.
- **Room `version = 15`** ships without a migration, under the pre-release stance (`fallbackToDestructiveMigration`).
- **Exact values from the spec:**
  - Soniox: model `tts-rt-v2`; `POST https://tts-rt.soniox.com/tts`; validate with `GET https://api.soniox.com/v1/tts-models`; auth `Authorization: Bearer <key>`.
  - ElevenLabs TTS: model `eleven_v4`; `POST https://api.elevenlabs.io/v1/text-to-speech/{voice_id}?output_format=mp3_44100_128`; header `xi-api-key`.
  - ElevenLabs sounds: `POST https://api.elevenlabs.io/v1/sound-generation?output_format=mp3_44100_128` with `model_id` `eleven_text_to_sound_v3`. A bed uses `duration_seconds` 30.0; a one-shot sends no duration (the API picks). `loop` is not sent.
  - ElevenLabs validation: `GET https://api.elevenlabs.io/v1/user/subscription`.
  - OpenAI analysis model: `gpt-6.2-sol`. It supports Chat Completions with `reasoning_effort`; the app's `low` stays.
- **No silent fallback.** A premium voice or ElevenLabs sound failure means the scene is not baked, with an error that names the provider.
- **The vault never falls back to plaintext.** Where the Keystore is unavailable (the JVM test host included), production reads `""` and writes fail; tests install a fake `Crypto` through the static seam (Task 1).
- **Premium concurrency (planner's call):** ElevenLabs allows 2 concurrent requests on Free and 3 on Starter. Each premium provider therefore gets its OWN fair semaphore of `PREMIUM_CONCURRENCY = 2` permits (not OpenAI's `ttsPermits`) and `PREMIUM_MAX_ATTEMPTS = 5`. A 429 at the cap fails the scene, so rate limits get more room than OpenAI's 3 attempts.
- **Find code by symbol, not by the line numbers in this plan.** They are from the 2026-12-02 tree and drift after Task 1.
- **DOX:** each task updates the contract docs it names, in the same commit.
- **Commit trailer:**
  ```
  Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>
  Claude-Session: https://claude.ai/code/session_011mxNgasHUaKfxs779d8N7P
  ```

## Review Focus

1. **A key pasted with spaces or a trailing newline.** It must be trimmed the same way when it is stored, hashed and sent, or a validated key reads as unvalidated. Pinned in Task 1 (`write_trimsValue`) and Task 5 (`validate_sendsTrimmedKey`).
2. **The Keystore key is lost after a restore or a credential change.** Reads return "" and the entry is deleted; nothing crashes. Pinned in Task 1 (`read_undecryptableEntry_returnsEmptyAndDeletes`).
3. **ElevenLabs answers 401 with `quota_exceeded` in the body.** This means out of credits, not a bad key. Telling the user to re-paste a good key is wrong. Pinned in Task 5 (`classify_elevenLabs401QuotaExceeded_isOutOfCredits`).
4. **The user switches Voice engine while a premium job runs.** The job uses the mode it captured at its start. A pause applies only to jobs that need the paused provider: a book on Android voices keeps auto-generating while ElevenLabs is paused. Pinned in Task 8 (`autoBlockedBy_otherEngine_notBlocked`).
5. **Two scene jobs want the same new ElevenLabs sound at the same time.** It is bought once. Pinned in Task 9 (`twoCallsSameWant_oneRequest`).

---

### Task 1: Key vault

**Files:**
- Create: `app/src/main/java/com/nimbusbg/audiobookcanvas/util/SecureKeyStore.java`
- Modify: `app/src/main/java/com/nimbusbg/audiobookcanvas/MyAudiobookCanvasApplication.java`: `onCreate` calls `SecureKeyStore.get(this)`, so the migration runs at app start, before a backup can take plain keys.
- Test: `app/src/test/java/com/nimbusbg/audiobookcanvas/util/SecureKeyStoreTest.java` (Robolectric)

**Interfaces:**
- Produces:
  - `public final class SecureKeyStore`
  - `public static SecureKeyStore get(Context ctx)`: the process-wide instance. The first call per process runs the migration.
  - `public String read(String name)`: the value, or `""` when absent or unreadable.
  - `public boolean write(String name, @Nullable String value)`: trims the value; a null or blank value removes the entry. Returns false when encryption failed (nothing stored).
  - `public void remove(String name)`
  - `public boolean has(String name)`: a non-blank value is stored.
  - `public static final String FILE = "secure_keys"`
  - `public static final String KEYSTORE_ALIAS = "audiobookcanvas_api_keys_v1"`
  - `public static final String[] KEY_NAMES = {"openai_API_key", "openrouter_API_key", "gemini_API_key", "soniox_API_key", "elevenlabs_API_key"}`
  - `interface Crypto { byte[] encrypt(byte[] plain) throws GeneralSecurityException; byte[] decrypt(byte[] blob) throws GeneralSecurityException; }`: blob = 12-byte IV followed by the GCM ciphertext and tag.
  - `static SecureKeyStore forTest(Context ctx, Crypto crypto)`: a test seam, no singleton.
  - `@VisibleForTesting public static void installCryptoForTest(@Nullable Crypto crypto)`: replaces the crypto that `get(ctx)` uses and drops the singleton; null means back to the Keystore. **Every Robolectric test that stores or reads a key calls it in `setUp`, and calls `installCryptoForTest(null)` in `tearDown`.**

- [ ] **Step 1: Write the failing tests.** Use a `FakeCrypto` (AES/GCM/NoPadding with a software `SecretKeySpec`) and a `BrokenCrypto` whose `decrypt` throws `AEADBadTagException`.
  - `write_thenRead_roundTrips`: write `"sk-abc"`, then read gives `"sk-abc"`.
  - `write_trimsValue`: write `"  sk-abc\n"`, then read gives `"sk-abc"`.
  - `write_blank_removes`: write `"sk"`, then `"   "`; `has` is false and read gives `""`.
  - `stored_isNotPlaintext`: the raw string in `SharedPreferences` file `secure_keys` for that name does not contain `"sk-abc"`.
  - `read_undecryptableEntry_returnsEmptyAndDeletes`: write with FakeCrypto; a new instance with BrokenCrypto reads `""`, and the raw entry is gone afterwards.
  - `migration_movesPlainKeysAndWipesThem`: seed the default prefs with `openai_API_key="sk-1"` and `gemini_API_key="g-2"`; after `forTest(...)`, `read` returns both, the default prefs no longer contain either key, and the flag `secure_keys_migrated` is true.
  - `migration_keepsPlainKeyWhenWriteFails`: with a Crypto whose `encrypt` throws, the default prefs still hold `openai_API_key` and the flag is false.
  - `migration_runsOnce`: after the migration, a plain `openai_API_key` put back into the default prefs is not migrated by a second `forTest` on the same context, because the flag is set.
  - `keystoreUnavailable_neverPlaintext`: with a Crypto whose `encrypt` and `decrypt` throw `GeneralSecurityException`, `write` returns false, `read` returns `""`, and neither prefs file holds the value.
  - `get_usesInstalledCrypto`: after `installCryptoForTest(fake)`, `get(ctx).write("openai_API_key", "k")` then `get(ctx).read(...)` gives `"k"`.
- [ ] **Step 2: Run them and see them fail.** `./gradlew :app:testDebugUnitTest --tests '*SecureKeyStoreTest' --console=plain`. Expected: compile failure, because `SecureKeyStore` does not exist.
- [ ] **Step 3: Implement `SecureKeyStore`.**
  - **Production Crypto:** `KeyGenerator.getInstance("AES", "AndroidKeyStore")` with `KeyGenParameterSpec.Builder(KEYSTORE_ALIAS, PURPOSE_ENCRYPT|PURPOSE_DECRYPT).setBlockModes(GCM).setEncryptionPaddings(NONE).setKeySize(256)`. It is not user-authentication-bound. It is created on first use, via `KeyStore.getInstance("AndroidKeyStore")`.
  - **Storage:** values are Base64 (`NO_WRAP`) in private prefs `FILE`.
  - **Migration:** reads `KEY_NAMES` from `PreferenceManager.getDefaultSharedPreferences`. For each non-blank value it writes, reads back, and only then removes the plain value. It sets `secure_keys_migrated` in the default prefs once every non-blank key has moved.
  - All methods are `synchronized`. Never log values.
  - Any `GeneralSecurityException` or `KeyStoreException` is caught: read returns `""`, write returns false and logs without the value. **There is never a plaintext fallback.**
- [ ] **Step 4: Run the tests.** Same command. Expected: all PASS.
- [ ] **Step 5: Commit.** `git add` both files, then `git commit -m "feat(keys): AndroidKeyStore AES-GCM key vault"` with the trailer.

### Task 2: Every key through the vault; backups exclude it

**Files:**
- Modify: `util/ApiKeyPreferences.java` (`getApiKey` :86 reads the vault)
- Modify: `util/LlmProviderPreferences.java` (`getKey` :90 and `setKey` :98 use the vault)
- Modify: `data/repository/GptApiRepository.java`
  - Drop the field snapshot at :62.
  - Add `private String apiKey()`, which reads `ApiKeyPreferences.getApiKey(app)` at each request (`enqueueRequest` :569, `hasApiKey` :76).
  - The singleton orchestrator must see a changed key.
- Modify: `data/repository/AmbienceGenerationRepository.java:77` (reads the vault; Task 9 deletes this class)
- Create: `util/SecureKeyDataStore.java`: `public final class SecureKeyDataStore extends androidx.preference.PreferenceDataStore`, overriding `getString(key, def)` and `putString(key, value)` against `SecureKeyStore`.
- Modify: `views/SettingsFragment.java`. Every key `EditTextPreference` (`openai_API_key`, `openrouter_API_key`, `gemini_API_key`) gets `setPreferenceDataStore(new SecureKeyDataStore(ctx))`, then an explicit `setText(SecureKeyStore.get(ctx).read(<key name>))`. XML inflation read the initial value from the default prefs, which are empty after the migration, before the data store was set. Without the explicit load the field shows empty, and pressing OK would wipe the stored key.
- Modify: `res/xml/backup_rules.xml`. Under `<full-backup-content>`:
  - `<exclude domain="sharedpref" path="secure_keys.xml"/>` only. The default prefs stay backed up: the migration at app start empties their key entries, and settings should survive a restore.
- Modify: `res/xml/data_extraction_rules.xml`: the same exclude in both `<cloud-backup>` and `<device-transfer>`.
- Test: `app/src/test/java/com/nimbusbg/audiobookcanvas/util/SecureKeyDataStoreTest.java` (Robolectric)

**Interfaces:**
- Consumes: `SecureKeyStore.get/read/write` (Task 1).
- Produces: `ApiKeyPreferences.getApiKey(Context)` and `LlmProviderPreferences.getKey/setKey`, unchanged signatures, now vault-backed.

- [ ] **Step 1: Write the failing tests.**
  - `putString_writesVaultNotDefaultPrefs`: `new SecureKeyDataStore(ctx).putString("openai_API_key", "sk-x")`. `SecureKeyStore.get(ctx).read(...)` gives `"sk-x"`, and the default prefs do not contain `openai_API_key`.
  - `apiKeyPreferences_readsVault`: write `"sk-y"` to the vault; `ApiKeyPreferences.getApiKey(ctx)` gives `"sk-y"`.
  - `llmProviderSetKey_writesVault`: `LlmProviderPreferences.setKey(ctx, GEMINI, "g")`; the vault reads `"g"`.
  - `settingsField_showsStoredKey_andUnchangedOkKeepsIt`:
    - store `"sk-z"` in the vault;
    - open `SettingsFragment` (fragment scenario as in `SettingsFragmentSoundSourceTest`);
    - the `openai_API_key` field's `getText()` gives `"sk-z"`;
    - after `callChangeListener("sk-z")` and `setText("sk-z")`, the vault still holds `"sk-z"`.
  - `backupRules_excludeVault`: parse both XML resources with `ctx.getResources().getXml(R.xml.backup_rules)` and `R.xml.data_extraction_rules`. Assert an `exclude` with path `secure_keys.xml` appears under `full-backup-content`, `cloud-backup` and `device-transfer`.
- [ ] **Step 2: Run them and see them fail.** `--tests '*SecureKeyDataStoreTest'`. Expected: FAIL.
- [ ] **Step 3: Implement the changes in the Files list.** Use `grep -rn "openai_API_key\|openrouter_API_key\|gemini_API_key\|elevenlabs_API_key" app/src/main` to confirm no other plain read is left. The only allowed hits are constants, the XML `android:key`, and `SecureKeyStore.KEY_NAMES`.
- [ ] **Step 4: Run all unit tests.** `./gradlew :app:testDebugUnitTest --console=plain`. Expected: BUILD SUCCESSFUL.
- [ ] **Step 5: Update the docs.** In `app/CLAUDE.md` "Secrets", replace "from `SharedPreferences`" with the vault contract: `util/SecureKeyStore` (AndroidKeyStore AES-GCM), migrated once, excluded from backup and transfer, and re-pasted after a restore. In data `CLAUDE.md`, the "API key check" bullet notes that keys are read from the vault at request time. Then commit `feat(keys): all API keys live in the vault, excluded from backups`.

### Task 3: Book analysis on gpt-6.2-sol

**Files:**
- Modify: `data/repository/GptApiRepository.java`
  - Add `public static final String TEXT_MODEL = "gpt-6.2-sol";`.
  - Use it at :84, :179, :225, :255, :320 and :413.
  - Update the comments at 158, 162, 241, 302 and 403.
- Modify: `CloudLlmRepository.java:154` (label `"OpenAI gpt-6.2-sol"`) and `res/values/strings.xml:405` `llm_provider_option_openai` ("OpenAI GPT-6.2 Sol (your OpenAI key, paid)").
- Modify: the comment-only mentions listed in the code map: `SceneAudioOrchestrator` 150 and 1708, `OkHttpSingleton` 83, `GptChatRequest` 10, `LlmProviderPreferences` 14, `ProcessTextFileViewModel` 576 and 659, `ChunkExtractionParser` 20, `ExtractionChain` 17, the three `*ResponseSchema` files and `debug/LlmSpikeActivity` 53.
- Test: `app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/GptModelTest.java`

- [ ] **Step 1: Write the failing test.** `extractRequest_usesSolWithLowEffort`: `GptChatRequest r = GptApiRepository.buildExtractChunkRequest("", "Hello.", "[]", "{}")`. Assert:
  - `"gpt-6.2-sol"` equals `r.getModel()` (add a getter if none exists);
  - `"low"` equals the reasoning effort;
  - `max_completion_tokens` is 32000.
- [ ] **Step 2: Run it and see it fail.** `--tests '*GptModelTest'`. Expected: FAIL, the model is gpt-5.4.
- [ ] **Step 3: Make the changes.** Afterwards, `grep -rn "gpt-5.4" app/src root CLAUDE.md docs/architecture` must return nothing in code, strings or architecture docs. Historical specs and plans stay.
- [ ] **Step 4: Run the test, then the full unit suite.** Expected: PASS.
- [ ] **Step 5: Update the docs and commit.**
  - Root `CLAUDE.md` "Runtime configuration" and app/data `CLAUDE.md` now say `gpt-6.2-sol`.
  - The data contract bullet "`gpt-5.4` is a reasoning model" becomes "`gpt-6.2-sol` (via `GptApiRepository.TEXT_MODEL`)…".
  - `docs/architecture/network-layer.md` follows.
  - Commit: `feat(analysis): gpt-6.2-sol replaces gpt-5.4`.

### Task 4: Premium voice modes, voice pools and emotion tags (pure)

**Files:**
- Modify: `util/VoicePreferences.java`
  - `VoiceMode` gains `SONIOX, ELEVENLABS`.
  - Add `ENGINE_SONIOX = "soniox"` and `ENGINE_ELEVENLABS = "elevenlabs"`.
  - `resolveMode` (:100) and `engineValueFor` (:117) handle both.
  - Add `public static boolean isPremium(VoiceMode m)`.
- Create: `util/SonioxVoices.java` and `util/ElevenLabsVoices.java`, mirroring `KittenVoices`' public surface:
  - `PREFIX`, `FEMALE_VOICES`, `MALE_VOICES`, `ALL_VOICES`, `NARRATOR_VOICE`
  - `isXVoice(@Nullable String)`, `voiceName(String)` (id without the prefix), `displayName(String)`
  - `voiceForGender(@Nullable String gender, int index)`, `defaultVoiceFor(@Nullable String name, @Nullable String gender, boolean isNarrator)`
- Modify: `util/PerformanceTags.java`
  - Add `public static String sonioxText(@Nullable String mood, @Nullable String performance, String spokenText, boolean translated)`.
  - Add `public static String elevenLabsText(...)` with the same parameters.
- Tests:
  - `app/src/test/java/com/nimbusbg/audiobookcanvas/util/PremiumVoicesTest.java`
  - `PremiumTagsTest.java`
  - extend `VoicePreferencesModeTest.java`

**Pools (decided).**
- **Soniox:** ids are the voice names, prefix `snx:`, all from the official `tts-models` voice list without a strong regional accent.
  - Female: Maya, Nina, Emma, Claire, Grace, Mina.
  - Male: Daniel, Noah, Jack, Adrian, Owen, Kenji.
  - Narrator: `snx:Daniel`.
- **ElevenLabs:** ids are voice_ids, prefix `el:`, from the account-independent default voices.
  - Female: Sarah `EXAVITQu4vr4xnSDxMaL`, Laura `FGY2WhTYpPnrIDTdsKH5`, Alice `Xb7hH8MSUJpSbSDYk0k2`, Matilda `XrExE9yKIg1WjnnlVkGX`, Jessica `cgSgspJ2msm6clMCkdW9`, Lily `pFZP5JQG7iQjIQuC4Bku`.
  - Male: George `JBFqnCBsd6RMkjVDRZzb`, Roger `CwhRBWXzGAHq8TQ4Fs17`, Callum `N2lVS1w4EtoT3dr4eOWO`, Liam `TX3LPaxmHKxFdv7VOQHJ`, Brian `nPczCjzI2devNBz1zQrb`, Daniel `onwK4e9ZLuTAKqWW03F9`.
  - Narrator: `el:JBFqnCBsd6RMkjVDRZzb` (George).
  - **Before coding, check each id against ElevenLabs' official default-voices documentation** (`https://elevenlabs.io/docs/llms.txt`, then the voice library or default-voices page). Drop any id that is not listed, and keep at least 3 per gender. `displayName` maps id → name.

**Tag tables (decided; English tags, also inside Bulgarian text).**

| mood | Soniox | ElevenLabs |
|---|---|---|
| angry | `[angry]` | `[angry]` |
| contemplative | `[calm]` | `[thoughtful]` |
| excited | `[excited]` | `[excited]` |
| joyful | `[happy]` | `[happy]` |
| mundane | none | none |
| nervous | `[nervous]` | `[nervous]` |
| sad | `[sad]` | `[sad]` |
| stern | `[stern]` | `[stern]` |
| surprised | `[surprised]` | `[surprised]` |
| tender | `[warm]` | `[warmly]` |

| event | Soniox | ElevenLabs |
|---|---|---|
| pause | `[pause]` | `[short pause]` |
| sigh | `[sighs]` | `[sighs]` |
| gasp | `[gasps]` | `[gasps]` |
| laugh | `[laughs]` | `[laughs]` |
| giggle | `[giggles]` | `[giggles]` |
| sob | `[sobs]` | `[sobs]` |
| scoff | dropped | `[scoffs]` |
| growl | dropped | `[growls]` |
| um | dropped | dropped |
| gulp | dropped | `[gulps]` |

**Rendering rules:**
- Output is the mood tag, then a space, then the body.
- The body is the performance markup with each `<event>` replaced by its tag (or removed when dropped) and `(((` / `)))` removed, whitespace-normalised.
- With null performance, or with `translated`, the body is `spokenText`.
- A null or unknown mood gives no prefix.
- Reuse the existing tag-walking (`CUE` / `TAG_WITH_LEAD`) through one private `renderInline(String performance, Map<String,String> events)`.

- [ ] **Step 1: Write the failing tests.**
  - `sonioxText_moodAndEvents`: `sonioxText("angry", "Stop <gasp> it!", "Stop it!", false)` gives `"[angry] Stop [gasps] it!"`.
  - `sonioxText_droppedEvent_leavesNoGap`: `sonioxText(null, "Fine <scoff>.", "Fine.", false)` gives `"Fine."`.
  - `elevenLabsText_emphasisRemoved`: `elevenLabsText("tender", "I (((love))) you <sigh>", "I love you", false)` gives `"[warmly] I love you [sighs]"`.
  - `translated_moodOnly`: `elevenLabsText("sad", "Go <sob>", "Върви", true)` gives `"[sad] Върви"`.
  - `mundane_noTag`: `sonioxText("mundane", null, "Hi.", false)` gives `"Hi."`.
  - `everyMoodAndEventIsMapped`: for each of `PerformanceTags.MOODS` and `EVENTS`, both tables contain an entry. An explicit "dropped" counts as an entry, so a vocabulary addition fails the test.
  - `PremiumVoicesTest`:
    - `voiceForGender` cycles within the gender's pool;
    - `isSonioxVoice("snx:Maya")` is true;
    - `isSonioxVoice("Maya")` is false;
    - `ElevenLabsVoices.voiceName("el:JBFqnCBsd6RMkjVDRZzb")` gives `"JBFqnCBsd6RMkjVDRZzb"`;
    - the narrator is in `ALL_VOICES`;
    - there are at least 3 voices per gender.
  - `VoicePreferencesModeTest`:
    - `resolveMode("soniox", false)` is `SONIOX`;
    - `engineValueFor(ELEVENLABS)` is `"elevenlabs"`;
    - `isPremium(KITTEN)` is false.
- [ ] **Step 2: Run them and see them fail.**
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run them; they pass.**
- [ ] **Step 5: Commit** `feat(voices): premium voice modes, pools and emotion tags`.

### Task 5: Premium keys, failure classification and the two TTS repositories

**Files:**
- Modify: `app/build.gradle`: add `testImplementation 'com.squareup.okhttp3:mockwebserver:4.11.0'`.
- Create: `util/PremiumKeys.java`
- Create: `data/repository/PremiumFailure.java`
- Create: `data/listeners/KeyVerdictListener.java`
- Create: `data/listeners/CloudTtsListener.java`
- Create: `data/repository/PremiumHttp.java`: one plain `OkHttpClient` for premium providers; connect timeout 30 s, read and call timeout 120 s, no cache.
- Create: `data/repository/SonioxTtsRepository.java` and `data/repository/ElevenLabsTtsRepository.java`
- Create: `data/network/SonioxTtsRequest.java` and `data/network/ElevenLabsTtsRequest.java` (Gson POJOs)
- Tests: `util/PremiumKeysTest.java` (Robolectric), `data/repository/PremiumFailureTest.java`, `data/repository/SonioxTtsRepositoryTest.java`, `data/repository/ElevenLabsTtsRepositoryTest.java` (MockWebServer)

**Interfaces:**
- **`PremiumKeys`** (`public final class`):
  - `enum Provider { SONIOX, ELEVENLABS }`
  - `static String keyName(Provider p)`: `"soniox_API_key"` / `"elevenlabs_API_key"`
  - `static String getKey(Context, Provider)` and `static void setKey(Context, Provider, String)`, both through the vault. A changed key also clears the validation and the pause.
  - `static boolean isReady(Context, Provider)`: the current key is non-empty and its SHA-256 (`ApiKeyPreferences.hashKey`) equals the stored `<keyName>_validated_hash`.
  - `static void markValidated(Context, Provider, String key)`: stores the hash and clears the pause.
  - `static void clearValidation(Context, Provider)`
  - Pause:
    - `static void setPaused(Context, Provider, String reasonWords)`
    - `@Nullable static String pausedReason(Context, Provider)`
    - `static void clearPause(Context, Provider)`
    - `static Set<Provider> pausedProviders(Context)`
    - Stored in the default prefs as `premium_paused_<provider lower-case>`.
  - `static String displayName(Context, Provider)`: string resources `premium_provider_soniox` "Soniox" and `premium_provider_elevenlabs` "ElevenLabs".
- **`PremiumFailure`** (`public final class`, immutable):
  - `enum Kind { KEY_MISSING, KEY_REJECTED, OUT_OF_CREDITS, MISSING_PERMISSION, RETRYABLE, ONE_OFF }`
  - Fields: `final PremiumKeys.Provider provider; final Kind kind; final int httpCode; final long retryAfterSeconds;`
  - `boolean isAccountLevel()`: true for the first four kinds.
  - `static PremiumFailure classify(PremiumKeys.Provider p, int code, @Nullable String body, @Nullable String retryAfterHeader)`
  - `static PremiumFailure network(PremiumKeys.Provider p)`: RETRYABLE, code 0.
- **`KeyVerdictListener`:** `void onVerdict(ApiKeyPreferences.Verdict verdict, @Nullable String detail);`
- **`CloudTtsListener`:** `void onDone(File clip); void onFailed(PremiumFailure f);`
- **`SonioxTtsRepository`:**
  - `public static final String MODEL = "tts-rt-v2"; public static final String CLIP_KEY = MODEL;`
  - `public SonioxTtsRepository(Context ctx)`
  - `SonioxTtsRepository(OkHttpClient http, String ttsUrl, String modelsUrl, Supplier<String> key)` (test seam)
  - `public void synthesize(String text, String voiceId, String appLang, File out, CloudTtsListener l)`: async on the OkHttp dispatcher. The body is `{model, language, voice, audio_format:"mp3", text}` with `language` = the app code before `_`, lower-case (`bg_BG` → `bg`). Without a key it calls `onFailed(KEY_MISSING)` and sends nothing.
  - `public void validateKey(String key, KeyVerdictListener l)`: GET the models URL with Bearer of the trimmed key.
- **`ElevenLabsTtsRepository`:** the same shape.
  - `MODEL = "eleven_v4"; CLIP_KEY = MODEL;`
  - Body `{text, model_id, language_code}`; voice id in the path; `output_format=mp3_44100_128` in the query; `xi-api-key` header.
  - `validateKey` GETs `/v1/user/subscription`. On 2xx the detail is the remaining credits (`character_limit - character_count`) formatted with string `premium_key_credits_left` "%1$,d credits left".

**Classification table (decided; the test pins every row). The body's status wins over the HTTP code.**
- ElevenLabs answers with `{"detail":{"status":"…","message":"…"}}`. It uses 401 for a bad key, for `quota_exceeded` and for `missing_permissions`; the last has been seen with both 401 and 403.
- Parse `detail.status` tolerantly with Gson: a non-JSON body or a missing field means no status.
- Soniox bodies carry no such status, so only the code applies.

| condition (first match wins) | kind |
|---|---|
| status `quota_exceeded` | OUT_OF_CREDITS |
| status `missing_permissions` or `insufficient_permissions` | MISSING_PERMISSION |
| status `invalid_api_key` | KEY_REJECTED |
| 402 | OUT_OF_CREDITS |
| 401 or 403 | KEY_REJECTED (Soniox 403: temp-key expiry) |
| 408, 429, ≥ 500 | RETRYABLE (`retryAfterSeconds` = numeric header clamped 1..60, else 0) |
| any other non-2xx | ONE_OFF |

**Validation verdicts:**
- 2xx: VALID.
- Status `missing_permissions` or `insufficient_permissions`, with any code: VALID, with detail string `premium_key_no_account_read` ("Key accepted; it can't read your account, so credits aren't shown"). The key authenticates; a missing TTS or sound permission surfaces at use time as MISSING_PERMISSION.
- Otherwise 401 or 403: INVALID.
- Anything else: UNVERIFIED with the HTTP code.

- [ ] **Step 1: Write the failing tests.**
  - `PremiumFailureTest`: one test per table row, e.g. `classify_elevenLabs401QuotaExceeded_isOutOfCredits` (body `{"detail":{"status":"quota_exceeded"}}`), `classify_elevenLabs401MissingPermissions_isMissingPermission`, `classify_nonJsonBody_fallsBackToCode`, `classify_soniox402_isOutOfCredits`, `classify_429_retryAfterClamped` (header "120" gives 60), `classify_422_isOneOff`, `accountLevel_onlyFirstFourKinds`.
  - `PremiumKeysTest`:
    - `setKey_clearsValidationAndPause`;
    - `markValidated_thenIsReady`;
    - `editedKey_notReady`;
    - `pausedProviders_listsOnlyPaused`.
  - `SonioxTtsRepositoryTest` (MockWebServer):
    - `synthesize_postsModelLanguageVoiceAndWritesClip`: the server returns 200 with bytes `ID3abc`; assert the request path `/tts`, header `Bearer k`, JSON `model=tts-rt-v2`, `language=bg`, `voice=Maya` (voiceId passed as `snx:Maya` and stripped by the repository), `audio_format=mp3`; the file holds the bytes; no `.tmp` is left.
    - `synthesize_401_reportsKeyRejected_writesNothing`
    - `synthesize_noKey_reportsKeyMissing_sendsNothing`: `server.getRequestCount() == 0`.
    - `validate_sendsTrimmedKey`: key `" k \n"` gives the header `Bearer k`.
  - `ElevenLabsTtsRepositoryTest`:
    - `synthesize_pathQueryHeaderBody`: path `/v1/text-to-speech/JBFqnCBsd6RMkjVDRZzb?output_format=mp3_44100_128`, header `xi-api-key: k`, body `model_id=eleven_v4`, `language_code=en`.
    - `validate_2xx_reportsCreditsLeft`: body `{"character_count":1000,"character_limit":10000}` gives VALID with a detail containing `9,000`.
    - `validate_401MissingPermissions_isValid` (body `{"detail":{"status":"missing_permissions"}}`)
    - `validate_401InvalidKey_isInvalid`
    - `synthesize_500_reportsRetryable`
- [ ] **Step 2: Run them and see them fail.**
- [ ] **Step 3: Implement.**
  - Write the response body to `out` + `.tmp`, then rename. Delete `.tmp` on any failure.
  - Never read an error body into a file; read it as a string (max 4 KB) for `classify`.
- [ ] **Step 4: Run them; they pass.** Then run the full suite.
- [ ] **Step 5: Update the docs and commit.**
  - Data `CLAUDE.md` gets a new bullet "Premium cloud voices (`SonioxTtsRepository`, `ElevenLabsTtsRepository`)": own plain client, key from the vault at call time, the classification table, `.tmp`-then-rename, no key in logs.
  - Commit `feat(voices): Soniox and ElevenLabs TTS repositories with key checks`.

### Task 6: Settings: premium key rows, validation, engine choice gated on a validated key

**Files:**
- Modify: `res/xml/root_preferences.xml`. Add a category `premium_category` titled `premium_category_title` ("Premium voices and sounds (your own key)") with:
  - `EditTextPreference` `soniox_API_key` (title `soniox_key_title`), then the row `validate_soniox_key`;
  - `EditTextPreference` `elevenlabs_API_key` (title `elevenlabs_key_title`), then the row `validate_elevenlabs_key`.
  - The validate rows reuse the `validate_cloud_key_summary_*` strings.
- Modify: `res/values/arrays.xml`. `voice_engine_entries` / `values` gain `@string/voice_engine_option_soniox` / `soniox` and `@string/voice_engine_option_elevenlabs` / `elevenlabs`. The strings are "Soniox (premium, your key)" and "ElevenLabs (premium, your key)".
- Modify: `res/values/strings.xml` (all new strings). Include `premium_engine_switch_note`: "Switching voice engine later voices the book again (paid)."
- Modify: `viewmodels/SettingsViewModel.java`:
  - `public LiveData<KeyState> getPremiumKeyState(PremiumKeys.Provider p)`
  - `public void refreshPremiumKeyState(PremiumKeys.Provider p)`
  - `public void onPremiumKeyEdited(PremiumKeys.Provider p, String newValue)`
  - `public void validatePremiumKey(PremiumKeys.Provider p)`
  - These mirror `onCloudKeyEdited` / `validateCloudKey`. `onVerdict` persists only while the key is unchanged; VALID calls `PremiumKeys.markValidated`, which clears the pause.
- Modify: `views/SettingsFragment.java`:
  - Add `setUpPremiumKeys()`: data store, edit listeners and validate rows, like the cloud rows at :253–362.
  - `setUpVoiceEngine()`: choosing `soniox` / `elevenlabs` without `PremiumKeys.isReady` returns false from the change listener and toasts `premium_needs_validated_key` ("Validate your %1$s key first"). Choosing one shows `premium_engine_switch_note` as a toast.
- Test: `app/src/test/java/com/nimbusbg/audiobookcanvas/views/SettingsFragmentPremiumTest.java` (Robolectric, pattern of `SettingsFragmentSoundSourceTest`)

- [ ] **Step 1: Write the failing tests.**
  - `premiumEngine_withoutValidatedKey_isRefused`: with no key, `voiceEngine.callChangeListener("elevenlabs")` is false and the stored value is unchanged.
  - `premiumEngine_withValidatedKey_isAccepted`: `setKey` + `markValidated`, then the call is true.
  - `premiumKeyField_writesVault`: `elevenlabsField.setText("k")`; the vault holds `"k"` and the default prefs lack `elevenlabs_API_key`.
  - `editingPremiumKey_clearsPause`: `setPaused(...)`, then `callChangeListener("new")` on the key field; `pausedReason` is null.
- [ ] **Step 2: Run them and see them fail.**
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run them, then `:app:lintVitalRelease`.** Expected: PASS and BUILD SUCCESSFUL.
- [ ] **Step 5: Update the docs and commit.**
  - `app/CLAUDE.md` gets a new bullet "Premium voices and sounds (Settings)": BYO keys, validation rules per provider, and that the engine or source cannot be chosen without a validated key.
  - Commit `feat(settings): premium key rows, validation and gated engine choice`.

### Task 7: Scene jobs voice with the premium engines; a failure bakes nothing

**Files:**
- Modify: `data/repository/SceneAudioOrchestrator.java`
  - `renderFor` (:1289): SONIOX gives `new SpokenInput(PerformanceTags.sonioxText(line.getMood(), line.getPerformance(), spokenText, translated), null)`; ELEVENLABS likewise with `elevenLabsText`.
  - `clipModeKey` (:1666): `mode.name() + "/" + SonioxTtsRepository.CLIP_KEY` and `mode.name() + "/" + ElevenLabsTtsRepository.CLIP_KEY`.
  - `resolveVoice` (:1221): SONIOX gives the stored voice if `SonioxVoices.isSonioxVoice`, else `SonioxVoices.defaultVoiceFor(name, gender, isNarrator)`; ELEVENLABS the same with `ElevenLabsVoices`. The first-person Narrator redirect applies as for the other engines.
  - **Readiness** (with the per-mode gates, after the missing-clip scan): a premium mode without `PremiumKeys.isReady` fails the job with a KEY_MISSING `PremiumFailure` before any request. This applies **only when at least one line needs voicing**; a scene whose clips are all cached bakes without a key.
  - **Dispatch** (:1159–1179): add explicit SONIOX and ELEVENLABS branches before the `else`, calling `dispatchPremiumWithBudget(VoiceMode mode, SpokenInput in, String voice, String lang, File folder, String clipName, int attempt, Runnable advance, JobFailure jobFailure)`.
    - It uses the provider's own fair semaphore (`premiumPermits`, an `EnumMap<VoiceMode, Semaphore>` of `PREMIUM_CONCURRENCY = 2` each), plus `PER_LINE_TIMEOUT_SECONDS`, `PREMIUM_MAX_ATTEMPTS = 5`, `retryScheduler` and the `retryAfterSeconds` rule.
    - A permit timeout records a ONE_OFF failure (code 0) instead of silently skipping the line.
    - RETRYABLE below the attempt cap retries. `retryAfterSeconds > 0` wins, else back-off `Math.min(2L << (attempt - 1), 30)`.
    - Any other failure, or RETRYABLE at the cap, is recorded in the job's `JobFailure`; the line advances.
    - Once `JobFailure` holds an account-level failure, every not-yet-sent line of the job advances without a request.
  - **Positive invariant for premium modes:** after the wait, ANY line whose clip is still missing or empty means no page, even with no recorded failure. Record a ONE_OFF (code 0), then fail as below. The "bake from what exists" rule never applies to premium modes.
  - **Job end:** after `awaitWhileSynthesisProgresses`, a non-empty `JobFailure` makes `synthesizeMissingClips` return null with the failure kept. `runSceneJob` then `fireError`s with `PremiumFailureText.sceneError(ctx, failure)` and hands the failure to Task 8's `onPremiumFailure(projectId, sceneId, failure)`. Add it here as a package-private no-op hook that Task 8 fills in. There is no page and no bake.
  - `JobFailure`: `static final class JobFailure { synchronized void record(PremiumFailure f) /* keeps the first account-level one, else the first */; synchronized @Nullable PremiumFailure get(); }`
  - `resolveEffectiveMode` is unchanged: premium modes never fall back.
- Create: `util/PremiumFailureText.java`
  - `public static String reason(Context, PremiumFailure)`: strings `premium_reason_key_missing` "no validated key", `premium_reason_key_rejected` "key rejected", `premium_reason_no_credits` "out of credits", `premium_reason_missing_permission` "the key lacks a permission", `premium_reason_server` "the service failed (HTTP %1$d)".
  - `public static String sceneError(Context, PremiumFailure)` gives `"%1$s: %2$s"` (provider, reason).
- Modify: `viewmodels/ProcessTextFileViewModel.java:242–258` (voice provider: SONIOX and ELEVENLABS use `voiceForGender` with `openAiVoiceSeq`).
- Modify: `viewmodels/CharacterSettingsViewModel.java`
  - Add `getSonioxVoices()` and `getElevenLabsVoices()`.
  - `previewVoice` gets branches that synthesize a fixed preview sentence through the repository into `cacheDir/preview_<mode>.mp3` and play it the way the OpenAI preview plays its result.
- Modify: `views/CharacterSettingsFragment.java:297–421` (picker lists and preselect fallbacks for both modes).
- Tests:
  - extend `SceneAudioOrchestratorModeTest.java`
  - new `data/repository/PremiumDispatchTest.java` (Robolectric; fake engines via a package-private `PremiumVoiceEngine` seam the orchestrator takes in its test constructor)
  - `PremiumFailureTextTest.java`

**Interfaces:**
- Produces `interface PremiumVoiceEngine { void synthesize(String text, String voiceId, String lang, File out, CloudTtsListener l); }` (package-private). Production adapters wrap the two repositories; the test constructor takes a `Map<VoiceMode, PremiumVoiceEngine>`.
- Produces `void onPremiumFailure(int projectId, int sceneId, PremiumFailure f)` (package-private; Task 8 implements it).

- [ ] **Step 1: Write the failing tests.**
  - `renderFor_soniox_usesSonioxTags`: a line with mood `angry` and performance `"No <gasp>!"` gives text `"[angry] No [gasps]!"` and null instructions.
  - `clipModeKey_premium`: gives `"SONIOX/tts-rt-v2"` and `"ELEVENLABS/eleven_v4"`.
  - `resolveEffectiveMode_premiumNeverFallsBack`: `resolveEffectiveMode(ELEVENLABS, false, false) == ELEVENLABS`.
  - `PremiumDispatchTest`, with all clips missing, three lines and a fake engine:
    - `allLinesOk_pageBakes`: the fake writes bytes; the listener gets `onEnd`.
    - `accountFailure_stopsSendingAndBakesNothing`: the fake fails line 1 with KEY_REJECTED. Assert `onError` contains "ElevenLabs" and "key rejected", the fake was called once (lines 2–3 never sent) and no page file exists.
    - `retryable_thenOk_bakes`: RETRYABLE once with `retryAfterSeconds` 1, then ok. The page is baked and the fake was called twice for that line.
    - `oneOffAfterRetries_bakesNothing`: RETRYABLE three times gives `onError`.
    - `noValidatedKey_failsBeforeAnyRequest`: the fake call count is 0 and the error carries the KEY_MISSING words.
    - `noValidatedKey_allClipsCached_stillBakes`: every clip is pre-written and there is no key; the listener gets `onEnd`.
    - `callbackOkButNoFile_bakesNothing`: the fake calls `onDone` without writing the file; the listener gets `onError` and there is no page (the positive invariant).
  - `PremiumFailureTextTest`: every `Kind` has non-empty words (loop over `Kind.values()`).
- [ ] **Step 2: Run them and see them fail.**
- [ ] **Step 3: Implement.** Afterwards, `grep -n "else$" ` around the old fall-throughs listed in the code map (SAO 1175, 1266, 1302, 1674; `VoicePreferences` 125; `CharacterSettingsViewModel` 193; `ProcessTextFileViewModel` 257; `CharacterSettingsFragment` 344). Each must either have explicit premium branches or provably not see premium modes.
- [ ] **Step 4: Run the full unit suite and `assembleDebug`.**
- [ ] **Step 5: Update the docs and commit.**
  - Data `CLAUDE.md`: per-line clip cache bullet (premium render rules and clip keys), "Per-scene audio job chain" (premium dispatch shares the budget; an account-level failure stops sending and bakes nothing; no fallback).
  - Root `CLAUDE.md` engine list: six engines.
  - `docs/architecture/audio-pipeline.md`.
  - Commit `feat(voices): scene jobs voice with Soniox and ElevenLabs`.

### Task 8: Stored scene error, provider pause, banner and notification line

**Files:**
- Modify: `data/local/entities/Scene.java`: `@ColumnInfo(name = "last_error") @Nullable String lastError` with a getter and setter.
- Modify: `AudiobookProjectDatabase.java`: `version = 15`, plus a history comment ("v15: scene.last_error, no migration (pre-release)"). The build writes the v15 schema JSON under `app/schemas/` (`exportSchema = true`); `git add` it in this task's commit.
- Modify: `data/local/dao/SceneDao.java`: `@Query("UPDATE scene SET last_error = :error WHERE id = :sceneId") void setLastError(int sceneId, @Nullable String error);`
- Modify: `SceneAudioOrchestrator`:
  - `onPremiumFailure` writes `setLastError(sceneId, PremiumFailureText.sceneError(...))` on the job thread. An account-level failure also calls `PremiumKeys.setPaused(ctx, f.provider, PremiumFailureText.reason(ctx, f))`.
  - A successful publish calls `setLastError(sceneId, null)`.
  - `enqueueReadyScenes` returns early when `autoBlockedBy(...) != null`.
  - `enqueueScene(..., force=true, ...)` clears the pause of every provider in `providersNeeded(...)` before queueing.
  - New `public void resumeAfterPauseCleared()`, run on a background executor:
    - for every project id in `SceneDao.getProjectIdsWithErrors()` (`SELECT DISTINCT project_id FROM scene WHERE last_error IS NOT NULL`) with auto-generate on (`GenerationPreferences.isAutoGenerateAudio`), call `enqueueReadyScenes(projectId)`.
    - Without it, re-validating a key after extraction has finished would resume nothing.
    - `PremiumKeys` cannot call the orchestrator (util must not depend on data). Instead `SettingsViewModel` calls `resumeAfterPauseCleared()` when a premium verdict is VALID, or a premium key is edited, while a pause was set.
  - Pure helpers:
    - `static Set<PremiumKeys.Provider> providersNeeded(VoiceMode preferred, boolean soundscapeEnabled, String soundSource)`: ELEVENLABS if the mode is ELEVENLABS or the source is `elevenlabs` with soundscape on; SONIOX if the mode is SONIOX.
    - `static @Nullable PremiumKeys.Provider autoBlockedBy(Set<PremiumKeys.Provider> needed, Set<PremiumKeys.Provider> paused)`: the first needed provider that is paused, in enum order.
- Modify: `views/SceneAdapter.java`:
  - `RowState` gains `FAILED`.
  - `rowState(boolean running, boolean jobWaits, boolean soundsDeferred, boolean ready, boolean reviewed, boolean failed)`. Order: running (GENERATING or WAITING_JOB) beats FAILED, which beats the rest.
  - FAILED uses the `status_error_container` / `status_on_error_container` pair (add the pair to the theme colours if absent, via Bookcloth tokens) and the label `review_scene_status_failed` "Failed". The caption is `scene.getLastError()`.
- Modify: `res/layout/text_preparation_fragment.xml` and `res/layout-w840dp/text_preparation_fragment.xml`: add `premiumPauseBanner` (MaterialCardView) with `premiumPauseText` (TextView), placed like `haltBanner`, with the same ids and types in both files.
- Modify: `views/TextPreparationFragment.java`: show the banner while `PremiumKeys.pausedProviders` ∩ `providersNeeded(current settings)` is non-empty. Refresh in `onResume` and when a scene status changes. Text: `PremiumFailureText.banner(ctx, provider, reason)` gives `premium_paused_banner` "%1$s is paused: %2$s. Fix it, then validate the key again or press Generate."
- Modify: `services/ProcessingService.java`: `notificationText(..., @Nullable String premiumPaused)`. A non-null value becomes one more line of the expanded text; the collapsed line is unchanged. Update the call at :268 and the existing tests.
- Modify: `viewmodels/CharacterLinesViewModel.java:204–237`: `onError` posts the message too (`getGenerationError()` LiveData). The review screen shows it under the stage label.
- Tests:
  - extend `SceneAdapterRowStateTest`, `ProcessingNotificationTextTest` and `SceneAudioOrchestratorModeTest`;
  - new `data/repository/PremiumPauseTest.java` (Robolectric with the fake engines of Task 7).

- [ ] **Step 1: Write the failing tests.**
  - `rowState_failedShownWhenIdle` and `rowState_runningBeatsFailed`.
  - `providersNeeded_elevenLabsSoundsWithAndroidVoices`: `(ON_DEVICE, true, "elevenlabs")` gives `{ELEVENLABS}`.
  - `autoBlockedBy_otherEngine_notBlocked`: needed `{}` with paused `{ELEVENLABS}` gives null.
  - `autoBlockedBy_pausedNeeded_blocks`.
  - `PremiumPauseTest`:
    - `accountFailure_storesErrorAndPauses`: a KEY_REJECTED job leaves `scene.last_error` set and `pausedReason(ELEVENLABS)` non-null.
    - `pausedProvider_autoEnqueueQueuesNothing`: `enqueueReadyScenes` gives `getPendingSceneCount() == 0`.
    - `manualGenerate_clearsPauseAndTries`: `enqueueScene(force=true)` calls the fake.
    - `oneOffFailure_noPause`.
    - `successfulBake_clearsLastError`.
    - `resumeAfterPauseCleared_requeuesFailedScenesProject`: a project with a stored error and auto-generate on gives `getPendingSceneCount() > 0` after the pause is cleared and the method runs.
  - `notificationText_premiumPausedIsExpandedLine`.
- [ ] **Step 2: Run them and see them fail.**
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run the full suite and `:app:lintVitalRelease`.**
- [ ] **Step 5: Update the docs and commit.**
  - Root, app and data `CLAUDE.md`: Room v15 and the premium failure contract (two kinds, stored error, pause and its three ends, banner, notification line).
  - `docs/architecture/data-persistence.md` (v15) and `presentation-layer.md` (FAILED row, banner).
  - Commit `feat(scenes): stored premium errors and per-provider pause`.

### Task 9: ElevenLabs as a scene-sound source

**Files:**
- Create: `data/repository/ElevenLabsSoundRepository.java`
- Create: `data/network/ElevenLabsSoundRequest.java`
- Delete: `data/repository/AmbienceGenerationRepository.java` and the parts of `test/.../AmbienceGenerationTest.java` that test it. Keep nothing from it except what this task re-derives.
- Modify: `SoundGenRepository.java`. Make the post-processing reusable without changing its output:
  - `static float[][] postProcess(Want w, float[][] raw)`, extracted from `bedLoop` (:1050) and the one-shot chain (:953–955);
  - `static AmbienceAsset` row-building stays private.
  - `SoundGenRepositoryTest` must pass unchanged, so no `GENERATOR_ID` bump.
- Modify: `util/SoundscapePreferences.java`: `SOURCE_ELEVENLABS = "elevenlabs"` and `public static String getSoundSource(Context)` (unknown gives `packs`).
- Modify: `res/values/arrays.xml`: `sound_source_entries` / `values` gain `@string/sound_source_option_elevenlabs` ("ElevenLabs (premium, your key; about 1,200 credits per background sound)") / `elevenlabs`.
- Modify: `views/SettingsFragment.setUpSoundSource()` (:742): choosing `elevenlabs` without `PremiumKeys.isReady(ELEVENLABS)` returns false and toasts `premium_needs_validated_key`. The unsupported-phone branch must keep the `elevenlabs` entry; it only removes `generate`.
- Modify: `SceneSoundSource.java`: add `Plan prepareElevenLabs(int projectId, Scene scene, Progress progress) throws PremiumFailureException`. It works like `prepare`, but the generator is `ElevenLabsSoundRepository.ensureSync`, and there is no fallback to packs. The Plan has `useGeneration = true`, so the existing `writeLayersForSource` and render path apply unchanged.
- Create: `data/repository/PremiumFailureException.java` (`extends Exception`, carries a `PremiumFailure`).
- Modify: `SceneAudioOrchestrator.prepareSounds` (:974).
  - Source `elevenlabs` (soundscape on): without `PremiumKeys.isReady` the job fails with KEY_MISSING. Otherwise it calls `prepareElevenLabs`. A `PremiumFailureException` goes to `onPremiumFailure` and the job ends with `fireError`, with no page.
  - Pure `static boolean soundsWaitForGenre(boolean soundscapeEnabled, String source, boolean deviceSupported, boolean modelInstalled)`: true for `generate` exactly as `resolveUseGeneration`, and true for `elevenlabs` whenever the soundscape is on. `ProcessTextFileViewModel.soundsWaitForGenre` (:1043) uses it.
- Modify: `ProjectAudioCleanup.removeAudioOfDeletedProjects` (:105): also `ElevenLabsSoundRepository.deleteProjectFiles(context, id)`.
- Tests: `data/repository/ElevenLabsSoundRepositoryTest.java` (Robolectric + MockWebServer; MP3 decode is not available on the JVM, so the repository takes a `Decoder` seam: `interface Decoder { float[][] decode(File mp3) throws IOException; }`, whose production form uses `PcmSupport.decode` + `convert(…, 44100, 2, …)`). Also extend `SceneAudioOrchestratorModeTest` and `SettingsFragmentSoundSourceTest`.

**Interfaces:**
- `public final class ElevenLabsSoundRepository`:
  - `public static final String LICENSE = "ElevenLabs-BYO"`
  - `public static final String KEY_PREFIX = "el:"`, with effect key `"el:" + role + ":" + semanticKey + ":" + tier`
  - `public static final String BUNDLE_ID = "elevenlabs"`
  - `public static final String MODEL = "eleven_text_to_sound_v3"`
  - `public static final String RECIPE = "elevenlabs/eleven_text_to_sound_v3/r1"`; provenance is `RECIPE + "|genre=" + genre`, informational only
  - `public SoundGenRepository.Outcome ensureSync(int projectId, Collection<SoundGenRepository.Want> wants, @Nullable String genre) throws PremiumFailureException, InterruptedException`
  - `public int countProjectSounds(int projectId)` and `public void forgetProjectSounds(int projectId)` (deletes the own rows and files; Task 10 uses them)
  - `public static void deleteProjectFiles(Context, int projectId)`
  - Files: `filesDir/ambience_el/<projectId>/<effect key with ':' as '_'>.wav`
- **Rules:**
  - Validity is "own row (LICENSE + KEY_PREFIX) AND file exists". The recipe or genre never invalidates (the owner's decision). A row whose file is gone is deleted and bought again.
  - Prompts are `SoundGenPrompts.build(role, key, tier, genre)`, identical to the on-phone generator.
  - Bed requests use `duration_seconds` 30.0; one-shots send none.
  - Calls are serialized by one static lock, and the rows are re-read inside it, so the same want is bought once.
  - Each failed request is retried like TTS (RETRYABLE up to 3 attempts). Any other failure throws `PremiumFailureException` at once, keeping the sounds already stored.
  - Raw clips are checked as in `SoundGenRepository` (stereo after conversion, no NaN/Inf, ≥ −70 dBFS RMS); a bad clip is ONE_OFF.

- [ ] **Step 1: Write the failing tests.**
  - `ensureSync_bedRequestBody`: `model_id=eleven_text_to_sound_v3`, `duration_seconds=30.0`, no `loop` key, header `xi-api-key`, query `output_format=mp3_44100_128`, `text` equal to `SoundGenPrompts.build("bed","rain",2,"fantasy")`.
  - `ensureSync_oneShotHasNoDuration`.
  - `ensureSync_storesRowAndWav`: the row has license `ElevenLabs-BYO`, effect key `el:bed:rain:2`, bundle `elevenlabs`, source `GENERATED`, and its file exists.
  - `ensureSync_reusesStoredSoundWhateverRecipe`: a stored row with provenance `"elevenlabs/old|genre=x"` and an existing file means zero requests and `reused == 1`.
  - `ensureSync_missingFile_buysAgain`.
  - `twoCallsSameWant_oneRequest`: two threads give `server.getRequestCount() == 1`.
  - `ensureSync_401_throwsKeyRejected_storesNothing`.
  - `ensureSync_doesNotTouchSa3Rows`: a seeded `SA3-Generated` row survives `forgetProjectSounds`.
  - `soundsWaitForGenre_elevenLabs_waits`.
  - `soundSource_elevenLabsWithoutKey_refused`, and on the unsupported JVM host the `elevenlabs` entry is still present.
- [ ] **Step 2: Run them and see them fail.**
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run the full suite, `:app:lintVitalRelease` and `assembleDebug`.**
- [ ] **Step 5: Update the docs and commit.**
  - Data `CLAUDE.md`:
    - new bullet "ElevenLabs scene sounds (`ElevenLabsSoundRepository`)": rows, validity rule (never re-bought automatically), lock, no fallback, deletion;
    - in "What a call may touch", replace the `AmbienceGenerationRepository` mention with this repository.
  - `app/CLAUDE.md` Sound source: three values.
  - `docs/architecture/audio-pipeline.md`.
  - Commit `feat(sounds): ElevenLabs as a scene-sound source`.

### Task 10: "Regenerate this book's ElevenLabs sounds", the OpenAI TTS note, final verification

**Files:**
- Modify: the project setup screen (`views/ProjectSetupFragment.java` and its layouts, next to "Clear audio cache"). Add a button `regenerateElevenLabsSoundsBtn`, shown only when `countProjectSounds(projectId) > 0`.
  - It opens `ConfirmationDialogFragment` with `elevenlabs_regenerate_confirm`: "Delete this book's %1$d ElevenLabs sounds? The next scene audio buys them again (about 1,200 credits per background sound)."
  - On confirm it calls `forgetProjectSounds` on a background executor, then toasts `elevenlabs_regenerate_done`.
- Modify: `future-edits.md`. Add an entry: OpenAI speech models shut down 2027-01-06; the replacement `gpt-realtime-2.1-mini` is Realtime-API only; migrating is deferred (spec non-goal).
- Test: `views/RegenerateElevenLabsTest.java` (Robolectric): `button_hiddenWithoutSounds`, `confirm_deletesOwnRowsOnly`.

- [ ] **Step 1: Write the failing tests.**
- [ ] **Step 2: Run them and see them fail.**
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run the full verification.**
  - `./gradlew :app:testDebugUnitTest --console=plain`, `:app:lintVitalRelease`, `assembleDebug`: all BUILD SUCCESSFUL.
  - `grep -rn "gpt-5.4" app/src CLAUDE.md docs/architecture` gives nothing.
  - `grep -rn "getString(\"openai_API_key\"\|getString(\"elevenlabs_API_key\"" app/src/main` gives nothing.
- [ ] **Step 5: Do the DOX pass and commit.**
  - Root `CLAUDE.md` summary: voice engines, sound sources, keys in the vault, gpt-6.2-sol, Room v15.
  - `docs/architecture/index.md` if a new doc section was added.
  - Commit `feat(sounds): regenerate a book's ElevenLabs sounds; docs`.
