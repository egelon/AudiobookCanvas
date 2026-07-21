# Encryption & Key Management Implementation Plan

> ⚠️ **STALE — SUPERSEDED, DO NOT EXECUTE.** Written 2026-06-23 against the pre-Phase-5 block-keyed pipeline (`_textBlock_<i>`), Media3 1.1.1, compileSdk 33, and `CharacterLinesViewModel.onEnd()` call sites that the Phase-5 `SceneAudioOrchestrator` refactor replaced. The audio-DRM design is rebased onto the current `music` branch (scene-keyed, envelope-encryption + GCM, existing `PlaybackService`, Media3 1.5.1) in [`2026-07-08-on-device-audio-encryption.md`](2026-07-08-on-device-audio-encryption.md). The API-key-into-Keystore-GCM portion here is still directionally useful but must be re-hardened (singleton/race, broad exception handling, off-main-thread) and reconciled with free-builtin ElevenLabs voices before use. Kept for historical reasoning only.

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Encrypt the final generated audiobook with a per-install hardware-backed key so it can only be played by this app on this device, and move every API key (OpenAI + ElevenLabs) into Keystore-backed encrypted storage — removing the hardcoded ElevenLabs key.

**Architecture:** A `KeystoreKeyManager` lazily creates/loads two AES-256 keys in the `AndroidKeyStore` (an AES/CTR key for seekable audio encryption, an AES/GCM key for short secrets). `AudioEncryptionRepository` encrypts the finished audiobook in place to an app-private `.enc` file (CTR, random 16-byte IV header) instead of publishing plaintext to the shared `MediaStore`. `ApiKeyRepository` stores API keys as GCM-encrypted base64 in the default `SharedPreferences`, migrating any existing plaintext OpenAI key on first run; the two network repositories and the settings screen read/write through it.

**Tech Stack:** Java 11, Android `AndroidKeyStore` + `javax.crypto` (JCE) — no new third-party dependencies. JUnit4 for pure-crypto unit tests; instrumented (`androidTest`) tests for Keystore-backed code.

## Global Constraints

- `sourceCompatibility`/`targetCompatibility` = `JavaVersion.VERSION_11`; `minSdk 29`, `compileSdk 33`, `targetSdk 33`.
- `AndroidKeyStore` and `javax.crypto` are platform APIs — **add no new Gradle dependencies** in this plan.
- Build JDK is the **Android Studio JDK 21**, not PATH java. Prefix all Gradle commands with `JAVA_HOME='/f/Programs/Android Studio/jbr'`.
- Compile check: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:compileDebugJavaWithJavac --console=plain`
- Unit tests (JVM): `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --console=plain`
- Instrumented tests (need a connected device/emulator): `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:connectedDebugAndroidTest --console=plain`
- Follow the established repository style: repositories take `Application`, hold `Context`/collaborators, surface async results via `data/listeners` callbacks. Crypto here is synchronous and small, called from existing background callbacks.
- **Audio crypto uses AES/CTR with a fresh random 16-byte IV per file**, written as the first 16 bytes of the `.enc` file. CTR is chosen so the future encrypted player (separate plan) can seek by computing the counter offset. Never reuse an IV with the same key.
- **The finished audiobook must never be written to shared/MediaStore storage in plaintext.** It stays app-private and encrypted.
- Base package: `com.nimbusbg.audiobookcanvas`.
- Commit after every task; end commit messages with:
  `Co-Authored-By: Claude Opus 4.8 (1M context) <noreply@anthropic.com>`
- Work on a feature branch off `Elevenlabs_integration` (e.g. `feature/encryption-key-management`).

**Out of scope (separate plans):** the encrypted audio player / seekable CTR `DataSource` (Workstream D), and encrypting intermediate per-line/stitched files (they remain plaintext in app-private storage and are deleted after mixing, as today). This plan encrypts only the final deliverable and secures the API keys.

---

### Task 1: `KeystoreKeyManager`

**Files:**
- Create: `app/src/main/java/com/nimbusbg/audiobookcanvas/data/singletons/KeystoreKeyManager.java`
- Test: `app/src/androidTest/java/com/nimbusbg/audiobookcanvas/data/singletons/KeystoreKeyManagerInstrumentedTest.java`

**Interfaces:**
- Produces: `class KeystoreKeyManager` with:
  - `SecretKey getOrCreateAudioKey()` — AES-256, `CTR`/`NoPadding`, `setRandomizedEncryptionRequired(false)` (caller supplies the IV), alias `audiobookcanvas_audio_key`.
  - `SecretKey getOrCreateSecretKey()` — AES-256, `GCM`/`NoPadding`, alias `audiobookcanvas_secret_key`.
  - Both throw `GeneralSecurityException` / `IOException` (declared `throws java.security.GeneralSecurityException, java.io.IOException`).

> Placed in `data/singletons/` alongside `OkHttpSingleton`/`TtsSingleton` since it wraps a process-wide platform resource. It is a normal class (constructed where needed), matching how those singletons are instantiated.

- [ ] **Step 1: Write the failing instrumented test**

Create `app/src/androidTest/java/com/nimbusbg/audiobookcanvas/data/singletons/KeystoreKeyManagerInstrumentedTest.java`:

```java
package com.nimbusbg.audiobookcanvas.data.singletons;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.Test;
import org.junit.runner.RunWith;

import javax.crypto.SecretKey;

@RunWith(AndroidJUnit4.class)
public class KeystoreKeyManagerInstrumentedTest {

    @Test
    public void getOrCreateAudioKey_isIdempotent() throws Exception {
        KeystoreKeyManager manager = new KeystoreKeyManager();
        SecretKey first = manager.getOrCreateAudioKey();
        SecretKey second = manager.getOrCreateAudioKey();
        assertNotNull(first);
        // Same alias must return the same key material across calls.
        assertEquals(first, second);
        assertEquals("AES", first.getAlgorithm());
    }

    @Test
    public void getOrCreateSecretKey_isIdempotent() throws Exception {
        KeystoreKeyManager manager = new KeystoreKeyManager();
        SecretKey first = manager.getOrCreateSecretKey();
        SecretKey second = manager.getOrCreateSecretKey();
        assertNotNull(first);
        assertEquals(first, second);
    }
}
```

- [ ] **Step 2: Run the test to verify it fails**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:connectedDebugAndroidTest --tests "*KeystoreKeyManagerInstrumentedTest" --console=plain`
Expected: FAIL — `KeystoreKeyManager` does not exist (compilation error). (Requires a connected emulator/device.)

- [ ] **Step 3: Create `KeystoreKeyManager`**

Create `app/src/main/java/com/nimbusbg/audiobookcanvas/data/singletons/KeystoreKeyManager.java`:

```java
package com.nimbusbg.audiobookcanvas.data.singletons;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyStore;

import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;

/**
 * Lazily creates and loads the app's AES-256 keys in the AndroidKeyStore.
 * The key material never leaves the device's hardware-backed keystore.
 */
public class KeystoreKeyManager
{
    private static final String ANDROID_KEYSTORE = "AndroidKeyStore";
    private static final String AUDIO_KEY_ALIAS = "audiobookcanvas_audio_key";
    private static final String SECRET_KEY_ALIAS = "audiobookcanvas_secret_key";

    /** AES/CTR key for seekable audio encryption; caller supplies the IV. */
    public SecretKey getOrCreateAudioKey() throws GeneralSecurityException, IOException
    {
        SecretKey existing = loadKey(AUDIO_KEY_ALIAS);
        if (existing != null)
        {
            return existing;
        }
        KeyGenParameterSpec spec = new KeyGenParameterSpec.Builder(
                AUDIO_KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_CTR)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                // We pass our own random IV per file, so randomized encryption
                // must be disabled (otherwise the keystore rejects an external IV).
                .setRandomizedEncryptionRequired(false)
                .build();
        return generateKey(spec);
    }

    /** AES/GCM key for authenticated encryption of short secrets (API keys). */
    public SecretKey getOrCreateSecretKey() throws GeneralSecurityException, IOException
    {
        SecretKey existing = loadKey(SECRET_KEY_ALIAS);
        if (existing != null)
        {
            return existing;
        }
        KeyGenParameterSpec spec = new KeyGenParameterSpec.Builder(
                SECRET_KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build();
        return generateKey(spec);
    }

    private SecretKey loadKey(String alias) throws GeneralSecurityException, IOException
    {
        KeyStore keyStore = KeyStore.getInstance(ANDROID_KEYSTORE);
        keyStore.load(null);
        if (!keyStore.containsAlias(alias))
        {
            return null;
        }
        KeyStore.Entry entry = keyStore.getEntry(alias, null);
        if (entry instanceof KeyStore.SecretKeyEntry)
        {
            return ((KeyStore.SecretKeyEntry) entry).getSecretKey();
        }
        return null;
    }

    private SecretKey generateKey(KeyGenParameterSpec spec) throws GeneralSecurityException
    {
        KeyGenerator keyGenerator = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE);
        keyGenerator.init(spec);
        return keyGenerator.generateKey();
    }
}
```

- [ ] **Step 4: Run the test to verify it passes**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:connectedDebugAndroidTest --tests "*KeystoreKeyManagerInstrumentedTest" --console=plain`
Expected: PASS (2 tests).

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/nimbusbg/audiobookcanvas/data/singletons/KeystoreKeyManager.java \
  app/src/androidTest/java/com/nimbusbg/audiobookcanvas/data/singletons/KeystoreKeyManagerInstrumentedTest.java
git commit -m "feat: add KeystoreKeyManager for AndroidKeyStore AES keys

Co-Authored-By: Claude Opus 4.8 (1M context) <noreply@anthropic.com>"
```

---

### Task 2: `AudioEncryptionRepository` (AES/CTR file encryption)

**Files:**
- Create: `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/AudioEncryptionRepository.java`
- Test: `app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/AudioEncryptionRepositoryTest.java`

**Interfaces:**
- Consumes: `KeystoreKeyManager.getOrCreateAudioKey()` (Task 1).
- Produces: `class AudioEncryptionRepository`:
  - `AudioEncryptionRepository(Application application)`
  - `File encryptFile(File plain, File encryptedOut) throws GeneralSecurityException, IOException` — writes `[16-byte IV][ciphertext]`, returns `encryptedOut`.
  - `static void encryptStream(InputStream in, OutputStream out, SecretKey key, byte[] iv) throws GeneralSecurityException, IOException` — writes IV then CTR ciphertext (unit-testable, no Keystore).
  - `static void decryptStream(InputStream in, OutputStream out, SecretKey key) throws GeneralSecurityException, IOException` — reads IV then CTR plaintext (unit-testable).
  - `static final int IV_LENGTH = 16`, `static final String TRANSFORMATION = "AES/CTR/NoPadding"`.

- [ ] **Step 1: Write the failing test**

Create `app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/AudioEncryptionRepositoryTest.java`:

```java
package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.security.SecureRandom;
import java.util.Arrays;

import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;

public class AudioEncryptionRepositoryTest {

    private SecretKey newAesKey() throws Exception {
        KeyGenerator kg = KeyGenerator.getInstance("AES");
        kg.init(256);
        return kg.generateKey();
    }

    @Test
    public void encryptThenDecrypt_roundTrips() throws Exception {
        SecretKey key = newAesKey();
        byte[] plaintext = "the quick brown fox jumps over the lazy dog".getBytes();
        byte[] iv = new byte[AudioEncryptionRepository.IV_LENGTH];
        new SecureRandom().nextBytes(iv);

        ByteArrayOutputStream encrypted = new ByteArrayOutputStream();
        AudioEncryptionRepository.encryptStream(
                new ByteArrayInputStream(plaintext), encrypted, key, iv);

        // First IV_LENGTH bytes must be the IV header.
        byte[] header = Arrays.copyOf(encrypted.toByteArray(), AudioEncryptionRepository.IV_LENGTH);
        assertArrayEquals(iv, header);
        // Ciphertext body must differ from plaintext.
        byte[] body = Arrays.copyOfRange(encrypted.toByteArray(),
                AudioEncryptionRepository.IV_LENGTH, encrypted.size());
        assertFalse(Arrays.equals(plaintext, body));

        ByteArrayOutputStream decrypted = new ByteArrayOutputStream();
        AudioEncryptionRepository.decryptStream(
                new ByteArrayInputStream(encrypted.toByteArray()), decrypted, key);
        assertArrayEquals(plaintext, decrypted.toByteArray());
    }

    @Test
    public void encryptedLength_equalsIvPlusPlaintext() throws Exception {
        SecretKey key = newAesKey();
        byte[] plaintext = new byte[5000];
        new SecureRandom().nextBytes(plaintext);
        byte[] iv = new byte[AudioEncryptionRepository.IV_LENGTH];

        ByteArrayOutputStream encrypted = new ByteArrayOutputStream();
        AudioEncryptionRepository.encryptStream(
                new ByteArrayInputStream(plaintext), encrypted, key, iv);
        // CTR is a stream cipher: ciphertext == plaintext length, plus the IV header.
        assertEquals(plaintext.length + AudioEncryptionRepository.IV_LENGTH, encrypted.size());
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --tests "*AudioEncryptionRepositoryTest" --console=plain`
Expected: FAIL — `AudioEncryptionRepository` does not exist.

- [ ] **Step 3: Create `AudioEncryptionRepository`**

Create `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/AudioEncryptionRepository.java`:

```java
package com.nimbusbg.audiobookcanvas.data.repository;

import android.app.Application;

import com.nimbusbg.audiobookcanvas.data.singletons.KeystoreKeyManager;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;

import javax.crypto.Cipher;
import javax.crypto.CipherOutputStream;
import javax.crypto.SecretKey;
import javax.crypto.spec.IvParameterSpec;

public class AudioEncryptionRepository
{
    public static final int IV_LENGTH = 16;
    public static final String TRANSFORMATION = "AES/CTR/NoPadding";

    private final KeystoreKeyManager keystoreKeyManager;

    public AudioEncryptionRepository(Application application)
    {
        this.keystoreKeyManager = new KeystoreKeyManager();
    }

    /** Encrypts {@code plain} into {@code encryptedOut} using the install's audio key. */
    public File encryptFile(File plain, File encryptedOut) throws GeneralSecurityException, IOException
    {
        SecretKey key = keystoreKeyManager.getOrCreateAudioKey();
        byte[] iv = new byte[IV_LENGTH];
        new SecureRandom().nextBytes(iv);
        try (InputStream in = new BufferedInputStream(new FileInputStream(plain));
             OutputStream out = new BufferedOutputStream(new FileOutputStream(encryptedOut)))
        {
            encryptStream(in, out, key, iv);
        }
        return encryptedOut;
    }

    /** Writes the IV header followed by CTR ciphertext. */
    public static void encryptStream(InputStream in, OutputStream out, SecretKey key, byte[] iv)
            throws GeneralSecurityException, IOException
    {
        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        cipher.init(Cipher.ENCRYPT_MODE, key, new IvParameterSpec(iv));
        out.write(iv);
        try (CipherOutputStream cipherOut = new CipherOutputStream(out, cipher))
        {
            copy(in, cipherOut);
        }
    }

    /** Reads the IV header, then writes CTR plaintext. */
    public static void decryptStream(InputStream in, OutputStream out, SecretKey key)
            throws GeneralSecurityException, IOException
    {
        byte[] iv = new byte[IV_LENGTH];
        int read = 0;
        while (read < IV_LENGTH)
        {
            int r = in.read(iv, read, IV_LENGTH - read);
            if (r == -1)
            {
                throw new IOException("Truncated file: missing IV header");
            }
            read += r;
        }
        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        cipher.init(Cipher.DECRYPT_MODE, key, new IvParameterSpec(iv));
        try (CipherOutputStream cipherOut = new CipherOutputStream(out, cipher))
        {
            copy(in, cipherOut);
        }
    }

    private static void copy(InputStream in, OutputStream out) throws IOException
    {
        byte[] buffer = new byte[8192];
        int length;
        while ((length = in.read(buffer)) != -1)
        {
            out.write(buffer, 0, length);
        }
    }
}
```

- [ ] **Step 4: Run the test to verify it passes**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --tests "*AudioEncryptionRepositoryTest" --console=plain`
Expected: PASS (2 tests).

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/AudioEncryptionRepository.java \
  app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/AudioEncryptionRepositoryTest.java
git commit -m "feat: add AudioEncryptionRepository (AES/CTR file encryption)

Co-Authored-By: Claude Opus 4.8 (1M context) <noreply@anthropic.com>"
```

---

### Task 3: Encrypt the finished audiobook instead of publishing plaintext

**Files:**
- Modify: `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/MediaStorageRepository.java` (add `encryptFinalAudiobook`; the plaintext `moveFileToMusicDirectory` is no longer called from the pipeline)
- Modify: `app/src/main/java/com/nimbusbg/audiobookcanvas/viewmodels/CharacterLinesViewModel.java:377-385` (replace the `moveFileToMusicDirectory` call inside `onEnd()` with encryption)

**Interfaces:**
- Consumes: `AudioEncryptionRepository.encryptFile(File, File)` (Task 2).
- Produces on `MediaStorageRepository`: `File encryptFinalAudiobook(File plain, AudioEncryptionRepository encryptionRepository) throws GeneralSecurityException, IOException` — encrypts `plain` to a sibling `<name>.enc` file, deletes the plaintext, returns the `.enc` file.

- [ ] **Step 1: Add `encryptFinalAudiobook` to `MediaStorageRepository`**

In `MediaStorageRepository.java`, add these imports after the existing `java.io.*` imports (after line 18):

```java
import com.nimbusbg.audiobookcanvas.data.repository.AudioEncryptionRepository;
import java.security.GeneralSecurityException;
```

> Note: `AudioEncryptionRepository` is in the same package, so the import is technically redundant but harmless; keep `java.security.GeneralSecurityException`.

Add this method immediately after `moveFileToMusicDirectory` (after line 163):

```java
    /**
     * Encrypts the finished audiobook in place to an app-private "<name>.enc"
     * file and deletes the plaintext original. The result stays inside app
     * storage (never published to MediaStore) so it can only be played back
     * through the app's encrypted player.
     */
    public File encryptFinalAudiobook(File plain, AudioEncryptionRepository encryptionRepository)
            throws GeneralSecurityException, IOException
    {
        File encrypted = new File(plain.getParentFile(), plain.getName() + ".enc");
        encryptionRepository.encryptFile(plain, encrypted);
        if (plain.delete())
        {
            Log.d("MediaStorageRepository", "Plaintext audiobook deleted after encryption.");
        }
        else
        {
            Log.e("MediaStorageRepository", "Failed to delete plaintext audiobook: " + plain.getPath());
        }
        return encrypted;
    }
```

- [ ] **Step 2: Add an `AudioEncryptionRepository` field to `CharacterLinesViewModel`**

In `CharacterLinesViewModel.java`, find where the other repositories are declared as fields (near `mediaStorageRepository`) and where they are constructed in the constructor. Add the import with the other repository imports:

```java
import com.nimbusbg.audiobookcanvas.data.repository.AudioEncryptionRepository;
```

Add a field next to the existing `mediaStorageRepository` field:

```java
    private final AudioEncryptionRepository audioEncryptionRepository;
```

In the constructor, next to where `mediaStorageRepository` is assigned (`mediaStorageRepository = new MediaStorageRepository(application);`), add:

```java
        audioEncryptionRepository = new AudioEncryptionRepository(application);
```

> Verify the exact field/constructor lines first with: `grep -n "mediaStorageRepository" app/src/main/java/com/nimbusbg/audiobookcanvas/viewmodels/CharacterLinesViewModel.java`

- [ ] **Step 3: Replace the publish call in `onEnd()`**

In `CharacterLinesViewModel.java`, inside the `addBackgroundMusic(...)` callback's `onEnd()` method, replace the `try { ... moveFileToMusicDirectory ... }` block (currently lines 377–384):

```java
                try
                {
                    mediaStorageRepository.moveFileToMusicDirectory(finalPageWithAudio, "AudiobookCanvas" + File.separator + audiobookName);
                }
                catch (IOException ex)
                {
                    Log.e("CharacterLinesViewModel", "Problem moving file to Music directory: " + ex.getMessage());
                }
```

with:

```java
                try
                {
                    File encrypted = mediaStorageRepository.encryptFinalAudiobook(
                            finalPageWithAudio, audioEncryptionRepository);
                    Log.d("CharacterLinesViewModel", "Encrypted audiobook written to: " + encrypted.getPath());
                }
                catch (java.security.GeneralSecurityException | IOException ex)
                {
                    Log.e("CharacterLinesViewModel", "Problem encrypting final audiobook: " + ex.getMessage());
                }
```

- [ ] **Step 4: Compile to verify the change builds**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:compileDebugJavaWithJavac --console=plain`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/MediaStorageRepository.java \
  app/src/main/java/com/nimbusbg/audiobookcanvas/viewmodels/CharacterLinesViewModel.java
git commit -m "feat: encrypt finished audiobook app-private instead of publishing plaintext

Co-Authored-By: Claude Opus 4.8 (1M context) <noreply@anthropic.com>"
```

---

### Task 4: `ApiKeyRepository` (Keystore-GCM secret storage + migration)

**Files:**
- Create: `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/ApiKeyRepository.java`
- Test: `app/src/androidTest/java/com/nimbusbg/audiobookcanvas/data/repository/ApiKeyRepositoryInstrumentedTest.java`

**Interfaces:**
- Consumes: `KeystoreKeyManager.getOrCreateSecretKey()` (Task 1).
- Produces: `class ApiKeyRepository`:
  - `ApiKeyRepository(Application application)` — runs the one-time plaintext→encrypted migration in its constructor.
  - `String getOpenAiKey()` / `void setOpenAiKey(String key)`
  - `String getElevenLabsKey()` / `void setElevenLabsKey(String key)`
  - `boolean hasOpenAiKey()`
  - Internal pref keys: `openai_API_key_enc`, `elevenlabs_API_key_enc`. Legacy plaintext key: `openai_API_key`.

> GCM payload format stored as Base64: `[12-byte IV][ciphertext+tag]`. Empty/blank inputs are stored as the empty string (not encrypted) so `getOpenAiKey()` returns `""` for "unset", matching today's `getString(..., "")` contract.

- [ ] **Step 1: Write the failing instrumented test**

Create `app/src/androidTest/java/com/nimbusbg/audiobookcanvas/data/repository/ApiKeyRepositoryInstrumentedTest.java`:

```java
package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;

import androidx.preference.PreferenceManager;
import androidx.test.core.app.ApplicationProvider;

import org.junit.Before;
import org.junit.Test;

public class ApiKeyRepositoryInstrumentedTest {

    private Application app;

    @Before
    public void setUp() {
        app = ApplicationProvider.getApplicationContext();
        // Clean slate.
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(app);
        prefs.edit()
                .remove("openai_API_key")
                .remove("openai_API_key_enc")
                .remove("elevenlabs_API_key_enc")
                .commit();
    }

    @Test
    public void setAndGet_roundTrips() {
        ApiKeyRepository repo = new ApiKeyRepository(app);
        repo.setOpenAiKey("sk-openai-123");
        repo.setElevenLabsKey("el-eleven-456");
        assertEquals("sk-openai-123", repo.getOpenAiKey());
        assertEquals("el-eleven-456", repo.getElevenLabsKey());
        assertTrue(repo.hasOpenAiKey());
    }

    @Test
    public void storedValue_isNotPlaintext() {
        ApiKeyRepository repo = new ApiKeyRepository(app);
        repo.setOpenAiKey("sk-secret-plaintext");
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(app);
        String stored = prefs.getString("openai_API_key_enc", "");
        assertFalse(stored.contains("sk-secret-plaintext"));
        assertFalse(stored.isEmpty());
    }

    @Test
    public void constructor_migratesLegacyPlaintextKey() {
        // Simulate an existing install with a plaintext OpenAI key.
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(app);
        prefs.edit().putString("openai_API_key", "sk-legacy-plaintext").commit();

        ApiKeyRepository repo = new ApiKeyRepository(app);

        assertEquals("sk-legacy-plaintext", repo.getOpenAiKey());
        // Legacy plaintext entry must be removed.
        assertEquals("", prefs.getString("openai_API_key", ""));
        // Encrypted entry must now exist and not be plaintext.
        String enc = prefs.getString("openai_API_key_enc", "");
        assertFalse(enc.isEmpty());
        assertFalse(enc.contains("sk-legacy-plaintext"));
    }

    @Test
    public void unsetKey_returnsEmptyString() {
        ApiKeyRepository repo = new ApiKeyRepository(app);
        assertEquals("", repo.getElevenLabsKey());
        assertFalse(repo.hasOpenAiKey());
    }
}
```

- [ ] **Step 2: Run the test to verify it fails**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:connectedDebugAndroidTest --tests "*ApiKeyRepositoryInstrumentedTest" --console=plain`
Expected: FAIL — `ApiKeyRepository` does not exist.

- [ ] **Step 3: Create `ApiKeyRepository`**

Create `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/ApiKeyRepository.java`:

```java
package com.nimbusbg.audiobookcanvas.data.repository;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;
import android.util.Log;

import androidx.preference.PreferenceManager;

import com.nimbusbg.audiobookcanvas.data.singletons.KeystoreKeyManager;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Stores API keys as GCM-encrypted Base64 in default SharedPreferences, using
 * an AndroidKeyStore-backed AES key. Replaces both the plaintext OpenAI key and
 * the previously hardcoded ElevenLabs key.
 */
public class ApiKeyRepository
{
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int GCM_IV_LENGTH = 12;
    private static final int GCM_TAG_BITS = 128;

    private static final String OPENAI_ENC = "openai_API_key_enc";
    private static final String ELEVENLABS_ENC = "elevenlabs_API_key_enc";
    private static final String LEGACY_OPENAI_PLAINTEXT = "openai_API_key";

    private final SharedPreferences preferences;
    private final KeystoreKeyManager keystoreKeyManager;

    public ApiKeyRepository(Application application)
    {
        Context context = application.getApplicationContext();
        this.preferences = PreferenceManager.getDefaultSharedPreferences(context);
        this.keystoreKeyManager = new KeystoreKeyManager();
        migrateLegacyPlaintextKey();
    }

    public String getOpenAiKey()
    {
        return decrypt(preferences.getString(OPENAI_ENC, ""));
    }

    public void setOpenAiKey(String key)
    {
        preferences.edit().putString(OPENAI_ENC, encrypt(key)).apply();
    }

    public String getElevenLabsKey()
    {
        return decrypt(preferences.getString(ELEVENLABS_ENC, ""));
    }

    public void setElevenLabsKey(String key)
    {
        preferences.edit().putString(ELEVENLABS_ENC, encrypt(key)).apply();
    }

    public boolean hasOpenAiKey()
    {
        return !getOpenAiKey().isEmpty();
    }

    private void migrateLegacyPlaintextKey()
    {
        String legacy = preferences.getString(LEGACY_OPENAI_PLAINTEXT, "");
        boolean alreadyMigrated = !preferences.getString(OPENAI_ENC, "").isEmpty();
        if (!legacy.isEmpty() && !alreadyMigrated)
        {
            setOpenAiKey(legacy);
            preferences.edit().remove(LEGACY_OPENAI_PLAINTEXT).apply();
            Log.d("ApiKeyRepository", "Migrated legacy plaintext OpenAI key to encrypted storage.");
        }
    }

    /** Returns "" for blank input; otherwise Base64 of [12-byte IV][ciphertext+tag]. */
    private String encrypt(String plaintext)
    {
        if (plaintext == null || plaintext.trim().isEmpty())
        {
            return "";
        }
        try
        {
            SecretKey key = keystoreKeyManager.getOrCreateSecretKey();
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key);
            byte[] iv = cipher.getIV(); // 12 bytes for GCM
            byte[] ciphertext = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));

            ByteArrayOutputStream combined = new ByteArrayOutputStream();
            combined.write(iv);
            combined.write(ciphertext);
            return Base64.encodeToString(combined.toByteArray(), Base64.NO_WRAP);
        }
        catch (GeneralSecurityException | java.io.IOException e)
        {
            Log.e("ApiKeyRepository", "Failed to encrypt key: " + e.getMessage());
            return "";
        }
    }

    private String decrypt(String stored)
    {
        if (stored == null || stored.isEmpty())
        {
            return "";
        }
        try
        {
            byte[] combined = Base64.decode(stored, Base64.NO_WRAP);
            byte[] iv = new byte[GCM_IV_LENGTH];
            System.arraycopy(combined, 0, iv, 0, GCM_IV_LENGTH);
            int ciphertextLength = combined.length - GCM_IV_LENGTH;
            byte[] ciphertext = new byte[ciphertextLength];
            System.arraycopy(combined, GCM_IV_LENGTH, ciphertext, 0, ciphertextLength);

            SecretKey key = keystoreKeyManager.getOrCreateSecretKey();
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
            byte[] plaintext = cipher.doFinal(ciphertext);
            return new String(plaintext, StandardCharsets.UTF_8);
        }
        catch (GeneralSecurityException e)
        {
            Log.e("ApiKeyRepository", "Failed to decrypt key: " + e.getMessage());
            return "";
        }
    }
}
```

- [ ] **Step 4: Run the test to verify it passes**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:connectedDebugAndroidTest --tests "*ApiKeyRepositoryInstrumentedTest" --console=plain`
Expected: PASS (4 tests).

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/ApiKeyRepository.java \
  app/src/androidTest/java/com/nimbusbg/audiobookcanvas/data/repository/ApiKeyRepositoryInstrumentedTest.java
git commit -m "feat: add ApiKeyRepository with Keystore-GCM storage and legacy migration

Co-Authored-By: Claude Opus 4.8 (1M context) <noreply@anthropic.com>"
```

---

### Task 5: Remove the hardcoded key and read API keys through `ApiKeyRepository`

**Files:**
- Modify: `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/ElevenlabsApiRepository.java:31-37` (remove hardcoded key; read via `ApiKeyRepository`)
- Modify: `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/GptApiRepository.java:40-51` (read via `ApiKeyRepository`)
- Modify: `app/src/main/java/com/nimbusbg/audiobookcanvas/viewmodels/ProjectWithMetadataViewModel.java:161-169` (gate on `ApiKeyRepository.hasOpenAiKey()`)

**Interfaces:**
- Consumes: `ApiKeyRepository` (Task 4) — `getOpenAiKey()`, `getElevenLabsKey()`, `hasOpenAiKey()`.

- [ ] **Step 1: Remove the hardcoded ElevenLabs key**

In `ElevenlabsApiRepository.java`, replace the constructor (lines 31–37):

```java
    public ElevenlabsApiRepository(Application application)
    {
        this.appContext = application.getApplicationContext();
        SharedPreferences preferences = PreferenceManager.getDefaultSharedPreferences(appContext);
        this.API_key = "sk_71a63472a9004718ac83c69f73a59b1e3654e1bd53401b0f";
        this.elevenlabsTTSEndpoint = "https://api.elevenlabs.io/v1/text-to-speech";
    }
```

with:

```java
    public ElevenlabsApiRepository(Application application)
    {
        this.appContext = application.getApplicationContext();
        this.API_key = new ApiKeyRepository(application).getElevenLabsKey();
        this.elevenlabsTTSEndpoint = "https://api.elevenlabs.io/v1/text-to-speech";
    }
```

Then remove the now-unused imports at the top of `ElevenlabsApiRepository.java`: `android.content.SharedPreferences` (line 5) and `androidx.preference.PreferenceManager` (line 8). `ApiKeyRepository` is in the same package, so no import is needed for it.

- [ ] **Step 2: Read the OpenAI key through `ApiKeyRepository`**

In `GptApiRepository.java`, replace the constructor's key-reading lines (43–48):

```java
        SharedPreferences preferences = PreferenceManager.getDefaultSharedPreferences(appContext);
        this.API_key = preferences.getString("openai_API_key", "");
        if(!API_key.isEmpty())
        {
        
        }
```

with:

```java
        this.API_key = new ApiKeyRepository(application).getOpenAiKey();
```

Then remove the now-unused imports `android.content.SharedPreferences` (line 5, if not used elsewhere in the file) and `androidx.preference.PreferenceManager` (line 9).

> Verify those imports are unused elsewhere first: `grep -n "SharedPreferences\|PreferenceManager" app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/GptApiRepository.java`. Remove only the lines that no longer resolve to a usage.

- [ ] **Step 3: Gate the project list on the encrypted key**

In `ProjectWithMetadataViewModel.java`, replace `hasApiKey()` (lines 161–169):

```java
    public boolean hasApiKey()
    {
        String API_key = preferences.getString("openai_API_key", "");
        if(API_key.isEmpty())
        {
            return false;
        }
        return true;
    }
```

with:

```java
    public boolean hasApiKey()
    {
        return new ApiKeyRepository(getApplication()).hasOpenAiKey();
    }
```

Add the import near the other repository imports in `ProjectWithMetadataViewModel.java`:

```java
import com.nimbusbg.audiobookcanvas.data.repository.ApiKeyRepository;
```

> `getApplication()` is available because this is an `AndroidViewModel`. The existing `preferences` field may now be unused; check with `grep -n "preferences" app/src/main/java/com/nimbusbg/audiobookcanvas/viewmodels/ProjectWithMetadataViewModel.java` and remove the field + its initialization (line ~58) and the `PreferenceManager` import only if no other usage remains.

- [ ] **Step 4: Compile to verify the wiring builds**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:compileDebugJavaWithJavac --console=plain`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/ElevenlabsApiRepository.java \
  app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/GptApiRepository.java \
  app/src/main/java/com/nimbusbg/audiobookcanvas/viewmodels/ProjectWithMetadataViewModel.java
git commit -m "feat: remove hardcoded ElevenLabs key; read API keys from encrypted store

Co-Authored-By: Claude Opus 4.8 (1M context) <noreply@anthropic.com>"
```

---

### Task 6: Route the settings screen through the encrypted store + add ElevenLabs key field

**Files:**
- Create: `app/src/main/java/com/nimbusbg/audiobookcanvas/views/ApiKeyPreferenceDataStore.java`
- Modify: `app/src/main/java/com/nimbusbg/audiobookcanvas/views/SettingsFragment.java`
- Modify: `app/src/main/res/xml/root_preferences.xml` (add the ElevenLabs key `EditTextPreference`)
- Modify: `app/src/main/res/values/strings.xml` (add ElevenLabs key title/summary strings)

**Interfaces:**
- Consumes: `ApiKeyRepository` (Task 4).
- Produces: `class ApiKeyPreferenceDataStore extends androidx.preference.PreferenceDataStore` mapping preference keys `openai_API_key` and `elevenlabs_API_key` to `ApiKeyRepository` getters/setters.

- [ ] **Step 1: Create the `PreferenceDataStore`**

Create `app/src/main/java/com/nimbusbg/audiobookcanvas/views/ApiKeyPreferenceDataStore.java`:

```java
package com.nimbusbg.audiobookcanvas.views;

import android.app.Application;

import androidx.preference.PreferenceDataStore;

import com.nimbusbg.audiobookcanvas.data.repository.ApiKeyRepository;

/**
 * Routes the two API-key EditTextPreferences through ApiKeyRepository so their
 * values are stored encrypted (never as plaintext in default SharedPreferences).
 */
public class ApiKeyPreferenceDataStore extends PreferenceDataStore
{
    public static final String OPENAI_PREF_KEY = "openai_API_key";
    public static final String ELEVENLABS_PREF_KEY = "elevenlabs_API_key";

    private final ApiKeyRepository apiKeyRepository;

    public ApiKeyPreferenceDataStore(Application application)
    {
        this.apiKeyRepository = new ApiKeyRepository(application);
    }

    @Override
    public void putString(String key, String value)
    {
        String safeValue = value == null ? "" : value;
        if (OPENAI_PREF_KEY.equals(key))
        {
            apiKeyRepository.setOpenAiKey(safeValue);
        }
        else if (ELEVENLABS_PREF_KEY.equals(key))
        {
            apiKeyRepository.setElevenLabsKey(safeValue);
        }
    }

    @Override
    public String getString(String key, String defValue)
    {
        if (OPENAI_PREF_KEY.equals(key))
        {
            String v = apiKeyRepository.getOpenAiKey();
            return v.isEmpty() ? defValue : v;
        }
        if (ELEVENLABS_PREF_KEY.equals(key))
        {
            String v = apiKeyRepository.getElevenLabsKey();
            return v.isEmpty() ? defValue : v;
        }
        return defValue;
    }
}
```

- [ ] **Step 2: Add ElevenLabs key strings to `strings.xml`**

In `app/src/main/res/values/strings.xml`, add near the existing `openai_api_key`/`openai_api_key_summary` strings:

```xml
    <string name="elevenlabs_api_key">ElevenLabs API key</string>
    <string name="elevenlabs_api_key_summary">Your ElevenLabs API key, used for premium voices (stored encrypted on this device)</string>
```

- [ ] **Step 3: Add the ElevenLabs `EditTextPreference` to `root_preferences.xml`**

In `app/src/main/res/xml/root_preferences.xml`, add this block immediately after the existing `openai_API_key` `EditTextPreference` (after line 18):

```xml
        <EditTextPreference
            android:key="elevenlabs_API_key"
            android:selectAllOnFocus="true"
            android:singleLine="true"
            android:title="@string/elevenlabs_api_key"
            app:summary="@string/elevenlabs_api_key_summary" />
```

- [ ] **Step 4: Attach the data store to the two key preferences in `SettingsFragment`**

In `SettingsFragment.java`, replace the whole `onCreatePreferences` method body so the two API-key preferences use the encrypted data store (the other preferences keep using default SharedPreferences):

```java
    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey)
    {
        setPreferencesFromResource(R.xml.root_preferences, rootKey);

        ApiKeyPreferenceDataStore apiKeyStore =
                new ApiKeyPreferenceDataStore(requireActivity().getApplication());

        EditTextPreference openAiPref = findPreference(ApiKeyPreferenceDataStore.OPENAI_PREF_KEY);
        if (openAiPref != null)
        {
            openAiPref.setPreferenceDataStore(apiKeyStore);
            // Re-read the persisted value through the new data store.
            openAiPref.setText(apiKeyStore.getString(ApiKeyPreferenceDataStore.OPENAI_PREF_KEY, ""));
        }

        EditTextPreference elevenLabsPref = findPreference(ApiKeyPreferenceDataStore.ELEVENLABS_PREF_KEY);
        if (elevenLabsPref != null)
        {
            elevenLabsPref.setPreferenceDataStore(apiKeyStore);
            elevenLabsPref.setText(apiKeyStore.getString(ApiKeyPreferenceDataStore.ELEVENLABS_PREF_KEY, ""));
        }
    }
```

Update the imports at the top of `SettingsFragment.java` to:

```java
package com.nimbusbg.audiobookcanvas.views;

import android.os.Bundle;

import androidx.preference.EditTextPreference;
import androidx.preference.PreferenceFragmentCompat;

import com.nimbusbg.audiobookcanvas.R;
```

> The previous `SharedPreferences`/`PreferenceManager` imports and the `skipGetStarted` read are removed — that read did nothing (its `if/else` branches were empty). The switch preference still persists normally through default SharedPreferences because we only override the data store on the two key preferences.

- [ ] **Step 5: Compile the app**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:compileDebugJavaWithJavac --console=plain`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 6: Run the full unit-test suite**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --console=plain`
Expected: PASS — `AudioEncryptionRepositoryTest` and the existing `ExampleUnitTest` are green. (Keystore/ApiKey tests are in `androidTest`; run them on a device with the `connectedDebugAndroidTest` command from Tasks 1 & 4.)

- [ ] **Step 7: Commit**

```bash
git add app/src/main/java/com/nimbusbg/audiobookcanvas/views/ApiKeyPreferenceDataStore.java \
  app/src/main/java/com/nimbusbg/audiobookcanvas/views/SettingsFragment.java \
  app/src/main/res/xml/root_preferences.xml \
  app/src/main/res/values/strings.xml
git commit -m "feat: store API keys from settings via encrypted PreferenceDataStore

Co-Authored-By: Claude Opus 4.8 (1M context) <noreply@anthropic.com>"
```

---

## Manual verification (after Task 6)

On a device/emulator:
1. Settings → enter an OpenAI key and an ElevenLabs key → kill and reopen the app → both fields still show the values (read back from encrypted storage).
2. Inspect `shared_prefs/<package>_preferences.xml` via `adb`/Device Explorer → confirm `openai_API_key_enc` / `elevenlabs_API_key_enc` are Base64 ciphertext and there is **no** plaintext `openai_API_key`.
3. Upgrade path: install the pre-change build with a plaintext `openai_API_key`, then install this build → confirm the key still works (migrated) and the plaintext entry is gone.
4. Generate a short audiobook to completion → confirm a `*.enc` file exists under the app's external files dir and **nothing** new appears under the device's shared `Music/AudiobookCanvas/` folder.

---

## Self-Review

**1. Spec coverage** — Per-install hardware-backed key in Keystore ✅ (Task 1, `AndroidKeyStore`). Encrypt all final generated audio ✅ (Tasks 2–3; CTR with per-file IV, app-private, plaintext deleted, MediaStore publish removed). Move BYO/OpenAI keys into Keystore-backed storage ✅ (Task 4, GCM via `getOrCreateSecretKey`). Remove hardcoded ElevenLabs key ✅ (Task 5 Step 1). Settings UI reads/writes encrypted ✅ (Task 6). Player is explicitly out of scope (Workstream D) — Task 2 deliberately uses CTR + IV header so the player can seek.

**2. Placeholder scan** — No "TBD"/"handle errors"/"similar to". Every code step is complete; the three `grep` verifications (Task 3 Step 2, Task 5 Steps 2–3) give the exact command and the exact remedy ("remove only the lines that no longer resolve to a usage"), not a vague instruction.

**3. Type consistency** — `KeystoreKeyManager.getOrCreateAudioKey()`/`getOrCreateSecretKey()` return `SecretKey`, consumed as such in `AudioEncryptionRepository` and `ApiKeyRepository`. `AudioEncryptionRepository.IV_LENGTH`/`TRANSFORMATION`/`encryptStream`/`decryptStream` names match the test and the production `encryptFile`. `encryptFinalAudiobook(File, AudioEncryptionRepository)` signature matches its call in `CharacterLinesViewModel`. `ApiKeyRepository` method names (`getOpenAiKey`/`setOpenAiKey`/`getElevenLabsKey`/`setElevenLabsKey`/`hasOpenAiKey`) match every caller in Tasks 5–6 and the data store keys `openai_API_key`/`elevenlabs_API_key` match `root_preferences.xml`. GCM IV length (12) and tag (128) are consistent between `encrypt` and `decrypt`.

---

## Execution Handoff

Plan complete and saved to `docs/superpowers/plans/2026-06-23-encryption-and-key-management.md`. Two execution options:

**1. Subagent-Driven (recommended)** — I dispatch a fresh subagent per task, review between tasks, fast iteration.

**2. Inline Execution** — Execute tasks in this session using executing-plans, batch execution with checkpoints.

Which approach?
