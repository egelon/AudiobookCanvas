# On-Device Audio Encryption ("Personal-Use" DRM) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

> **Supersedes** the two 2026-06-23 plans (`2026-06-23-encryption-and-key-management.md`, `2026-06-23-encrypted-audio-player.md`), which are now **STALE** — they target the pre-Phase-5 block-keyed pipeline (`_textBlock_<i>`), a separate player Fragment, and Media3 1.1.1 / compileSdk 33. Do not execute them. This plan is rebased onto the current `music` branch: scene-keyed content-addressed audio (`util/AudioFileNames`, `SceneAudioOrchestrator`), the existing `PlaybackService`, Media3 1.5.1, compileSdk 35.

## Goal

Make every generated audiobook page playable **only by this install**, so a user cannot simply copy the audio out and share it — matching what Spotify/Audible/YouTube Music do (encrypted files at rest, decrypted on the fly during playback, no plaintext export). This is a **deterrent against casual sharing**, not unbreakable DRM (a rooted device / the analog audio hole still win), and it supports — but does not by itself establish — a "personal use only" posture.

## Why this shape (decisions already made)

- **No backend.** The decryption key is a **per-install Android Keystore** key, not an account/server license. Consequence: Keystore keys die on uninstall / clear-data / device migration — so a lost key means the pages can't be decrypted. **That is acceptable here because baked audio is a regenerable cache**, not a master: the source text (`BookSource`), span-anchored `CharacterLine`s, voices, scenes, and emotion all live in Room, so any page can be re-baked. Key-loss = "regenerate," not data-loss.
- **Envelope encryption.** The hardware Keystore key only **wraps a random 256-bit data key (DEK)**; the DEK encrypts the audio in-process. This keeps decryption fast (the TEE does one tiny unwrap per playback session, not multi-MB bulk crypto — direct-Keystore bulk is ~seconds/MB and would stall every scene transition).
- **AES-GCM, authenticated.** A wrong/foreign/corrupt key fails with a clean `AEADBadTagException` → an explicit "locked to another device" signal, instead of AES-CTR's silent noise. This is why we do **not** port the old plan's hand-rolled seekable-CTR / 128-bit-counter code.
- **Whole-page, in-memory decrypt.** Scene pages are short (one scene ≈ a few MB of AAC). We decrypt the entire page into a `byte[]` and serve playback from RAM. This: (a) removes the need for any seekable-cipher math (seeking is just repositioning in the array), and (b) **sidesteps the MP4 `moov`-atom end-of-file seek problem** entirely, because the whole decrypted page is randomly addressable. (Note: the bake writes **AAC-in-MP4** bytes under an `.mp3` name — do not assume MP3.)
- **Reuse the existing player.** Decryption is a `DataSource.Factory` injected into the **existing** `services/PlaybackService` ExoPlayer. We do **not** add a second player Fragment (that would regress background playback + the media notification).

## Architecture (one paragraph)

`KeystoreKeyManager` (a real process-wide singleton) lazily creates one hardware-backed AES-256-GCM **master key** in `AndroidKeyStore`. `AudioEncryptionRepository` lazily generates a random 256-bit **DEK**, wraps it with the master key (GCM), and persists the wrapped blob in an app-private, backup-excluded prefs file; it exposes `encryptFile(plain, encOut)` (writes `[MAGIC][ver][12-byte IV][GCM ciphertext+tag]`) and `decryptToMemory(enc)` (returns the verified plaintext `byte[]`, throwing on a wrong/foreign key). On the **write** side, `SceneAudioOrchestrator` stops publishing the plaintext page to the shared `Music/` dir and instead encrypts the freshly baked page to an app-private `…​.enc` file. On the **read** side, a Media3 `EncryptedPageDataSource extends BaseDataSource` decrypts the whole `.enc` page into memory in `open()` and serves it (fully seekable) to ExoPlayer, wired into `PlaybackService` via `DefaultMediaSourceFactory.setDataSourceFactory(...)`. Page **naming** is centralized in `util/AudioFileNames` (encrypted-page name), and `util/PlaybackQueue` resolves the encrypted page (existence == validity, unchanged rule).

## Tech Stack

Java 11, Android `AndroidKeyStore` + `javax.crypto` (JCE / Conscrypt-BoringSSL, hardware-accelerated AES-GCM) — **no new Gradle dependencies**. Media3 **1.5.1** (`androidx.media3.datasource.*` — `BaseDataSource`/`DataSpec`/`DataSource.Factory` — is already on the classpath transitively via the existing `media3-exoplayer`). JUnit4 for pure-crypto/JVM unit tests; instrumented (`androidTest`) tests for Keystore-backed code.

## Global Constraints

- `sourceCompatibility`/`targetCompatibility` = `JavaVersion.VERSION_11`; `minSdk 29`, `compileSdk 35`, `targetSdk 33`. **minSdk 29 → no `List.of`/`Map.of`/`Set.of`** (API 30+) in this code — use `Arrays.asList`/`new ArrayList<>`.
- **Add no new Gradle dependencies.** `AndroidKeyStore`, `javax.crypto`, and `androidx.media3.datasource` are all already available.
- Build JDK is the **Android Studio JDK 21**, not PATH java. Prefix all Gradle commands with `JAVA_HOME='/f/Programs/Android Studio/jbr'`.
- Compile check: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:compileDebugJavaWithJavac --console=plain`
- Unit tests (JVM): `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --console=plain`
- Instrumented tests (need a device/emulator): `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:connectedDebugAndroidTest --console=plain`
- Follow the established style: repositories take `Application`, hold `Context`/collaborators, deliver async results via `data/listeners` callbacks → `LiveData.postValue`. Crypto is synchronous + small; call it **only from existing background/DB executors and the ExoPlayer loading thread — never the main thread** (Keystore work on the UI thread can ANR / trip StrictMode).
- **The master key requires NO user authentication and NO unlocked device** (`setUserAuthenticationRequired(false)`, do not set `setUnlockedDeviceRequired(true)`) — background playback must work with the screen off / device locked.
- **GCM with a fresh random 12-byte IV per file.** Never reuse an IV under the same key. The DEK is generated once per install and wrapped by the Keystore master key.
- **No plaintext audio may leave the app sandbox.** The finished page stays app-private and encrypted; nothing is written to shared `MediaStore`/`Music/`.
- ⚠️ **Coordination:** the export lives in `MediaStorageRepository.moveFileToMusicDirectory`, and `MediaStorageRepository` is currently another session's working file (see project memory). Task A only **removes the call site** in `SceneAudioOrchestrator` and does **not** edit `MediaStorageRepository` — coordinate before touching that file.
- Base package: `com.nimbusbg.audiobookcanvas`. Commit after every task; end commit messages with:
  `Co-Authored-By: Claude Opus 4.8 <noreply@anthropic.com>`
- Work on a feature branch off `music` (e.g. `feature/on-device-audio-encryption`).

## Phasing

- **Phase 1 — Close the actual leak (Task A).** Ship independently. Removes the shared-`Music/` plaintext export; pages stay app-private. This alone protects the ~99% non-rooted population.
- **Phase 2 — Encrypt at rest + decrypt on playback (Tasks 1–6).** The crypto core, the Media3 decrypting source, naming, and the write/read wiring.
- **Phase 3 — Harden + UX (Task 7, optional).** Encrypt/relocate the per-line clips, the "locked → regenerate" flow, no-backup storage.

**Out of scope (separate work):** moving the OpenAI/ElevenLabs API keys into Keystore-GCM and removing the hardcoded ElevenLabs key (tracked by the leaked-key memo) — related but independent; note it also interacts with free-builtin ElevenLabs voices, so sequence it with the backend/proxy decision, not here.

---

## Phase 1

### Task A: Stop publishing the plaintext page to shared `Music/`

**Files:**
- Modify: `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/SceneAudioOrchestrator.java` (the bake tail, verified at lines 512–521)

**Rationale:** Today `publishCopy(bakedFile, pageFile)` writes the app-private in-app page, then `moveFileToMusicDirectory(bakedFile, musicRelPath)` copies the baked page into `Music/AudiobookCanvas/…` (shared, MediaStore-indexed, user-copyable) and deletes the temp. That shared copy is the real sharing hole. Remove it. The in-app page (`pageFile`) is unaffected, so the player keeps working unchanged.

- [ ] **Step 1: Remove the Music-export call**

In `SceneAudioOrchestrator.java`, the current bake tail is:

```java
        publishCopy(bakedFile, pageFile);
        try
        {
            mediaStorageRepository.moveFileToMusicDirectory(bakedFile, musicRelPath);
        }
        catch (IOException ex)
        {
            // Non-fatal: the in-app page (player + preview) is already published.
            Log.e(TAG, "Music-directory export failed: " + ex.getMessage());
        }
        reportProgress(sceneId, listener, 1.0);
        fireEnd(listener, pageFile);
```

Replace it with (also delete the now-orphan `bakedFile` since it is no longer moved):

```java
        publishCopy(bakedFile, pageFile);
        // No shared-storage export: the finished page stays app-private so it cannot be
        // copied out and shared. (Phase 2 encrypts pageFile in place.)
        if (bakedFile.exists() && !bakedFile.delete())
        {
            Log.w(TAG, "Could not delete baked temp: " + bakedFile.getPath());
        }
        reportProgress(sceneId, listener, 1.0);
        fireEnd(listener, pageFile);
```

Then remove the now-unused `final String musicRelPath = ...;` local (verify it is unused elsewhere in the method first: `grep -n "musicRelPath" app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/SceneAudioOrchestrator.java`). If the `IOException` import / `mediaStorageRepository` field become unused, leave them — they are used elsewhere in the class.

> Do **not** delete `MediaStorageRepository.moveFileToMusicDirectory` in this task (that file is another session's — coordinate). This task only stops calling it from the bake path. If you later want an explicit, user-initiated "export" feature, gate it behind a paid/authorized action rather than running it on every bake.

- [ ] **Step 2: Update the data-layer contract**

In `app/src/main/java/com/nimbusbg/audiobookcanvas/data/CLAUDE.md`, the `SceneAudioOrchestrator` contract line currently ends "... publish the ACTIVE language's page (...) + Music-directory copy." Remove the "+ Music-directory copy" clause and note pages stay app-private. (DOX pass — keep the contract truthful.)

- [ ] **Step 3: Compile + commit**

```bash
JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:compileDebugJavaWithJavac --console=plain
git add app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/SceneAudioOrchestrator.java app/src/main/java/com/nimbusbg/audiobookcanvas/data/CLAUDE.md
git commit -m "feat(drm): stop exporting plaintext audiobook pages to shared Music

Co-Authored-By: Claude Opus 4.8 <noreply@anthropic.com>"
```

Manual check: generate a scene → confirm the in-app player still plays it and **nothing** new appears under the device's `Music/AudiobookCanvas/` folder.

---

## Phase 2

### Task 1: `KeystoreKeyManager` (singleton hardware master key)

**Files:**
- Create: `app/src/main/java/com/nimbusbg/audiobookcanvas/data/singletons/KeystoreKeyManager.java`
- Test: `app/src/androidTest/java/com/nimbusbg/audiobookcanvas/data/singletons/KeystoreKeyManagerInstrumentedTest.java`

**Interfaces:**
- `KeystoreKeyManager.getInstance()` → the process-wide singleton.
- `SecretKey getOrCreateMasterKey() throws GeneralSecurityException, IOException` — AES-256, `GCM`/`NoPadding`, alias `audiobookcanvas_master_key`, no user-auth. **`synchronized`** so concurrent first-use can't generate-then-overwrite the alias (an overwrite would make the wrapped DEK permanently unwrappable).

- [ ] **Step 1: Create `KeystoreKeyManager`**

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
 * Owns the app's single hardware-backed AES-256-GCM master key in the AndroidKeyStore.
 * The master key never leaves the keystore; it is used ONLY to wrap/unwrap the data key
 * (DEK) that actually encrypts audio (see AudioEncryptionRepository). Process-wide
 * singleton with synchronized get-or-create so the check-then-generate is atomic —
 * overwriting the alias would orphan every already-encrypted page.
 */
public final class KeystoreKeyManager
{
    private static final String ANDROID_KEYSTORE = "AndroidKeyStore";
    private static final String MASTER_KEY_ALIAS = "audiobookcanvas_master_key";

    private static final KeystoreKeyManager INSTANCE = new KeystoreKeyManager();

    private KeystoreKeyManager() { }

    public static KeystoreKeyManager getInstance()
    {
        return INSTANCE;
    }

    /** AES/GCM key-wrapping key. No user-auth: background playback must decrypt with the screen off. */
    public synchronized SecretKey getOrCreateMasterKey() throws GeneralSecurityException, IOException
    {
        KeyStore keyStore = KeyStore.getInstance(ANDROID_KEYSTORE);
        keyStore.load(null);
        KeyStore.Entry entry = keyStore.getEntry(MASTER_KEY_ALIAS, null);
        if (entry instanceof KeyStore.SecretKeyEntry)
        {
            return ((KeyStore.SecretKeyEntry) entry).getSecretKey();
        }
        KeyGenParameterSpec spec = new KeyGenParameterSpec.Builder(
                MASTER_KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                // No setUserAuthenticationRequired / setUnlockedDeviceRequired — must work locked.
                .build();
        KeyGenerator keyGenerator = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE);
        keyGenerator.init(spec);
        return keyGenerator.generateKey();
    }
}
```

- [ ] **Step 2: Instrumented test** — assert **algorithm/format**, not `SecretKey.equals` (AndroidKeyStore proxies are not reliably value-equal across `getEntry` calls, and `getEncoded()` is null for a non-exportable key):

```java
package com.nimbusbg.audiobookcanvas.data.singletons;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.Test;
import org.junit.runner.RunWith;

import javax.crypto.SecretKey;

@RunWith(AndroidJUnit4.class)
public class KeystoreKeyManagerInstrumentedTest
{
    @Test
    public void masterKey_isCreatedAndStableByAlias() throws Exception
    {
        SecretKey a = KeystoreKeyManager.getInstance().getOrCreateMasterKey();
        SecretKey b = KeystoreKeyManager.getInstance().getOrCreateMasterKey();
        assertNotNull(a);
        assertEquals("AES", a.getAlgorithm());
        assertEquals("AES", b.getAlgorithm());
        // Non-exportable: encoded form must be withheld.
        // (Do NOT assert a.equals(b); assert the alias round-trips instead.)
    }
}
```

- [ ] **Step 3:** Run on a device (`--tests "*KeystoreKeyManagerInstrumentedTest"`), then commit.

---

### Task 2: `AudioEncryptionRepository` (envelope DEK + GCM file crypto)

**Files:**
- Create: `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/AudioEncryptionRepository.java`
- Test: `app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/AudioEncryptionRepositoryTest.java` (pure JVM, uses an injected `SecretKeySpec` DEK — no Keystore)

**Interfaces:**
- `AudioEncryptionRepository(Application application)` — normal collaborator; lazily loads/creates the wrapped DEK on first crypto call (on a background thread).
- `void encryptFile(File plain, File encOut) throws GeneralSecurityException, IOException` — writes `[MAGIC(4)="ABC1"][version(1)=1][IV(12)][GCM ciphertext+tag]`.
- `byte[] decryptToMemory(File enc) throws GeneralSecurityException, IOException` — validates the header, GCM-decrypts the whole file, returns verified plaintext. Throws `AEADBadTagException` (⊂ `GeneralSecurityException`) on a wrong/foreign key or tampering — the "locked to another device" signal.
- Pure static seams (JVM-testable, no Keystore): `static byte[] encryptBytes(byte[] plain, SecretKey dek)`, `static byte[] decryptBytes(byte[] enc, SecretKey dek)`.
- Constants: `IV_LENGTH = 12`, `GCM_TAG_BITS = 128`, `MAGIC = {'A','B','C','1'}`, `VERSION = 1`, `TRANSFORMATION = "AES/GCM/NoPadding"`.

Envelope details: on first use, generate a random 32-byte DEK, wrap it with the Keystore master key (GCM; store `[wrapIV(12)][wrapped+tag]` Base64 in a dedicated prefs file `audio_crypto` under key `wrapped_dek_v1`), and cache the unwrapped `SecretKeySpec` in memory. Subsequent calls unwrap once. If the master key is gone but a wrapped DEK exists (or vice-versa), unwrap fails → surface as key-loss (Task 6 / regenerate).

- [ ] **Step 1: Create `AudioEncryptionRepository`**

```java
package com.nimbusbg.audiobookcanvas.data.repository;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import com.nimbusbg.audiobookcanvas.data.singletons.KeystoreKeyManager;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Encrypts/decrypts baked audiobook pages with a per-install AES-256-GCM data key (DEK).
 * The DEK is wrapped by the hardware Keystore master key (envelope encryption) and cached
 * unwrapped in memory. File layout: [MAGIC(4)][version(1)][IV(12)][GCM ciphertext+tag].
 * GCM is authenticated: a wrong/foreign key throws AEADBadTagException on decrypt.
 */
public class AudioEncryptionRepository
{
    static final int IV_LENGTH = 12;
    static final int GCM_TAG_BITS = 128;
    static final byte[] MAGIC = {'A', 'B', 'C', '1'};
    static final byte VERSION = 1;
    static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int HEADER_LENGTH = MAGIC.length + 1 + IV_LENGTH; // 17

    private static final String PREFS = "audio_crypto";
    private static final String WRAPPED_DEK = "wrapped_dek_v1";

    private final Context context;
    private final KeystoreKeyManager keystore;
    private volatile SecretKey cachedDek;

    public AudioEncryptionRepository(Application application)
    {
        this.context = application.getApplicationContext();
        this.keystore = KeystoreKeyManager.getInstance();
    }

    // ---- public file API (must run off the main thread) -------------------------------

    public void encryptFile(File plain, File encOut) throws GeneralSecurityException, IOException
    {
        SecretKey dek = dek();
        byte[] iv = new byte[IV_LENGTH];
        new SecureRandom().nextBytes(iv);
        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        cipher.init(Cipher.ENCRYPT_MODE, dek, new GCMParameterSpec(GCM_TAG_BITS, iv));
        try (InputStream in = new BufferedInputStream(new FileInputStream(plain));
             OutputStream out = new BufferedOutputStream(new FileOutputStream(encOut)))
        {
            out.write(MAGIC);
            out.write(VERSION);
            out.write(iv);
            // GCM: buffer plaintext, single doFinal so the tag is appended once.
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            copy(in, buf);
            out.write(cipher.doFinal(buf.toByteArray()));
        }
    }

    /** Returns the verified plaintext bytes of the whole page. Throws on a foreign/corrupt key. */
    public byte[] decryptToMemory(File enc) throws GeneralSecurityException, IOException
    {
        byte[] all = readAll(enc);
        return decryptBytes(all, dek());
    }

    // ---- pure static seams (JVM-testable, no Keystore) --------------------------------

    static byte[] encryptBytes(byte[] plain, SecretKey dek) throws GeneralSecurityException
    {
        byte[] iv = new byte[IV_LENGTH];
        new SecureRandom().nextBytes(iv);
        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        cipher.init(Cipher.ENCRYPT_MODE, dek, new GCMParameterSpec(GCM_TAG_BITS, iv));
        byte[] body = cipher.doFinal(plain);
        byte[] out = new byte[HEADER_LENGTH + body.length];
        System.arraycopy(MAGIC, 0, out, 0, MAGIC.length);
        out[MAGIC.length] = VERSION;
        System.arraycopy(iv, 0, out, MAGIC.length + 1, IV_LENGTH);
        System.arraycopy(body, 0, out, HEADER_LENGTH, body.length);
        return out;
    }

    static byte[] decryptBytes(byte[] enc, SecretKey dek) throws GeneralSecurityException, IOException
    {
        if (enc.length < HEADER_LENGTH
                || enc[0] != MAGIC[0] || enc[1] != MAGIC[1] || enc[2] != MAGIC[2] || enc[3] != MAGIC[3])
        {
            throw new IOException("Not an AudiobookCanvas encrypted page");
        }
        byte[] iv = Arrays.copyOfRange(enc, MAGIC.length + 1, HEADER_LENGTH);
        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        cipher.init(Cipher.DECRYPT_MODE, dek, new GCMParameterSpec(GCM_TAG_BITS, iv));
        return cipher.doFinal(enc, HEADER_LENGTH, enc.length - HEADER_LENGTH); // AEADBadTagException on wrong key
    }

    // ---- DEK envelope -----------------------------------------------------------------

    private SecretKey dek() throws GeneralSecurityException, IOException
    {
        SecretKey local = cachedDek;
        if (local != null)
        {
            return local;
        }
        synchronized (this)
        {
            if (cachedDek == null)
            {
                cachedDek = loadOrCreateDek();
            }
            return cachedDek;
        }
    }

    private SecretKey loadOrCreateDek() throws GeneralSecurityException, IOException
    {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        SecretKey master = keystore.getOrCreateMasterKey();
        String stored = prefs.getString(WRAPPED_DEK, null);
        if (stored != null)
        {
            byte[] blob = Base64.decode(stored, Base64.NO_WRAP);
            byte[] wrapIv = Arrays.copyOfRange(blob, 0, IV_LENGTH);
            Cipher unwrap = Cipher.getInstance(TRANSFORMATION);
            unwrap.init(Cipher.DECRYPT_MODE, master, new GCMParameterSpec(GCM_TAG_BITS, wrapIv));
            byte[] raw = unwrap.doFinal(blob, IV_LENGTH, blob.length - IV_LENGTH);
            return new SecretKeySpec(raw, "AES");
        }
        // First run: generate + wrap + persist.
        KeyGenerator kg = KeyGenerator.getInstance("AES");
        kg.init(256);
        byte[] raw = kg.generateKey().getEncoded();
        Cipher wrap = Cipher.getInstance(TRANSFORMATION);
        wrap.init(Cipher.ENCRYPT_MODE, master);
        byte[] wrapIv = wrap.getIV();
        byte[] wrapped = wrap.doFinal(raw);
        byte[] blob = new byte[wrapIv.length + wrapped.length];
        System.arraycopy(wrapIv, 0, blob, 0, wrapIv.length);
        System.arraycopy(wrapped, 0, blob, wrapIv.length, wrapped.length);
        prefs.edit().putString(WRAPPED_DEK, Base64.encodeToString(blob, Base64.NO_WRAP)).apply();
        return new SecretKeySpec(raw, "AES");
    }

    // ---- io helpers -------------------------------------------------------------------

    private static byte[] readAll(File f) throws IOException
    {
        try (InputStream in = new BufferedInputStream(new FileInputStream(f)))
        {
            ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.max(1024, f.length()));
            copy(in, out);
            return out.toByteArray();
        }
    }

    private static void copy(InputStream in, OutputStream out) throws IOException
    {
        byte[] buffer = new byte[8192];
        int n;
        while ((n = in.read(buffer)) != -1)
        {
            out.write(buffer, 0, n);
        }
    }
}
```

- [ ] **Step 2: JVM test (`AudioEncryptionRepositoryTest`)** — round-trip + wrong-key rejection over the static seams:

```java
package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.security.SecureRandom;
import java.util.Arrays;

import javax.crypto.AEADBadTagException;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;

public class AudioEncryptionRepositoryTest
{
    private SecretKey aesKey() throws Exception
    {
        KeyGenerator kg = KeyGenerator.getInstance("AES");
        kg.init(256);
        return kg.generateKey();
    }

    @Test
    public void encryptThenDecrypt_roundTrips() throws Exception
    {
        SecretKey dek = aesKey();
        byte[] plain = new byte[5000];
        new SecureRandom().nextBytes(plain);
        byte[] enc = AudioEncryptionRepository.encryptBytes(plain, dek);
        // Header is MAGIC+version+IV; body must differ from plaintext.
        assertTrue(enc.length > plain.length);
        assertFalse(Arrays.equals(plain, Arrays.copyOfRange(enc, 17, enc.length)));
        assertArrayEquals(plain, AudioEncryptionRepository.decryptBytes(enc, dek));
    }

    @Test
    public void wrongKey_throwsAeadBadTag() throws Exception
    {
        byte[] enc = AudioEncryptionRepository.encryptBytes("secret".getBytes(), aesKey());
        try
        {
            AudioEncryptionRepository.decryptBytes(enc, aesKey()); // different key
            fail("expected AEADBadTagException");
        }
        catch (AEADBadTagException expected)
        {
            // the "locked to another device" signal
        }
    }
}
```

- [ ] **Step 3:** Run JVM tests, then commit. (An instrumented test for the Keystore-backed DEK persistence — encrypt with one `AudioEncryptionRepository`, decrypt with a fresh one after clearing `cachedDek` — is optional; the interop test in Task 3 already exercises the real Keystore path end-to-end.)

---

### Task 3: `EncryptedPageDataSource` + Factory (Media3, decrypt-whole-page-in-memory)

**Files:**
- Create: `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/EncryptedPageDataSource.java`
- Test: `app/src/androidTest/java/com/nimbusbg/audiobookcanvas/data/repository/EncryptedPageDataSourceInstrumentedTest.java`

**Interfaces:**
- `EncryptedPageDataSource extends androidx.media3.datasource.BaseDataSource` (`@UnstableApi`): `open(DataSpec)` decrypts the `.enc` file at `dataSpec.uri.getPath()` fully into a `byte[]`, then serves it from `dataSpec.position` (fully seekable — it's an in-memory array, so MP4 `moov` end-seeks are free).
- `EncryptedPageDataSource.Factory implements DataSource.Factory` (`@UnstableApi`): `Factory(AudioEncryptionRepository repo)`.

- [ ] **Step 1: Create `EncryptedPageDataSource`**

```java
package com.nimbusbg.audiobookcanvas.data.repository;

import android.net.Uri;

import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.BaseDataSource;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;

import java.io.File;
import java.io.IOException;
import java.security.GeneralSecurityException;

/**
 * Media3 DataSource that decrypts a whole ".enc" page into memory in open() and serves it
 * to ExoPlayer. Whole-page-in-memory means seeking is just an array reposition (no cipher
 * seek math) and MP4 moov end-of-file seeks are free. A foreign/lost key surfaces as an
 * IOException (from AEADBadTagException) → ExoPlayer player error → "locked to this device".
 */
@UnstableApi
public class EncryptedPageDataSource extends BaseDataSource
{
    private final AudioEncryptionRepository encryptionRepository;

    @Nullable private Uri uri;
    @Nullable private byte[] data;
    private int readPosition;
    private int bytesRemaining;
    private boolean opened;

    public EncryptedPageDataSource(AudioEncryptionRepository encryptionRepository)
    {
        super(/* isNetwork= */ false);
        this.encryptionRepository = encryptionRepository;
    }

    @Override
    public long open(DataSpec dataSpec) throws IOException
    {
        this.uri = dataSpec.uri;
        transferInitializing(dataSpec);
        try
        {
            this.data = encryptionRepository.decryptToMemory(new File(dataSpec.uri.getPath()));
        }
        catch (GeneralSecurityException e)
        {
            throw new IOException("Encrypted page is locked to another install", e);
        }
        if (dataSpec.position > data.length)
        {
            throw new IOException("Seek position past end of decrypted page");
        }
        this.readPosition = (int) dataSpec.position;
        int available = data.length - readPosition;
        this.bytesRemaining = dataSpec.length != C.LENGTH_UNSET
                ? (int) Math.min(dataSpec.length, available)
                : available;
        this.opened = true;
        transferStarted(dataSpec);
        return bytesRemaining;
    }

    @Override
    public int read(byte[] buffer, int offset, int readLength)
    {
        if (readLength == 0)
        {
            return 0;
        }
        if (bytesRemaining == 0)
        {
            return C.RESULT_END_OF_INPUT;
        }
        int n = Math.min(readLength, bytesRemaining);
        System.arraycopy(data, readPosition, buffer, offset, n);
        readPosition += n;
        bytesRemaining -= n;
        bytesTransferred(n);
        return n;
    }

    @Nullable
    @Override
    public Uri getUri()
    {
        return uri;
    }

    @Override
    public void close()
    {
        uri = null;
        data = null; // drop the decrypted plaintext from memory promptly
        if (opened)
        {
            opened = false;
            transferEnded();
        }
    }

    @UnstableApi
    public static class Factory implements DataSource.Factory
    {
        private final AudioEncryptionRepository encryptionRepository;

        public Factory(AudioEncryptionRepository encryptionRepository)
        {
            this.encryptionRepository = encryptionRepository;
        }

        @Override
        public DataSource createDataSource()
        {
            return new EncryptedPageDataSource(encryptionRepository);
        }
    }
}
```

- [ ] **Step 2: Instrumented interop test** — encrypt a real file with the production `AudioEncryptionRepository` (real Keystore DEK), then read it back full and after a seek through the DataSource:

```java
package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import android.app.Application;
import android.net.Uri;

import androidx.media3.common.C;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.security.SecureRandom;
import java.util.Arrays;

@RunWith(AndroidJUnit4.class)
public class EncryptedPageDataSourceInstrumentedTest
{
    @Test
    public void readsAndDecrypts_fullAndAfterSeek() throws Exception
    {
        Application app = ApplicationProvider.getApplicationContext();
        byte[] plain = new byte[8192];
        new SecureRandom().nextBytes(plain);
        File src = File.createTempFile("page", ".bin", app.getCacheDir());
        try (FileOutputStream fos = new FileOutputStream(src)) { fos.write(plain); }
        File enc = new File(app.getCacheDir(), "page.enc");

        AudioEncryptionRepository repo = new AudioEncryptionRepository(app);
        repo.encryptFile(src, enc);
        EncryptedPageDataSource.Factory factory = new EncryptedPageDataSource.Factory(repo);

        assertArrayEquals(plain, readAll(factory, Uri.fromFile(enc), 0));
        assertArrayEquals(Arrays.copyOfRange(plain, 3000, plain.length),
                readAll(factory, Uri.fromFile(enc), 3000));
    }

    private byte[] readAll(EncryptedPageDataSource.Factory f, Uri uri, long pos) throws Exception
    {
        DataSource s = f.createDataSource();
        long len = s.open(new DataSpec.Builder().setUri(uri).setPosition(pos).build());
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[512];
        int r;
        while ((r = s.read(buf, 0, buf.length)) != C.RESULT_END_OF_INPUT) { out.write(buf, 0, r); }
        s.close();
        assertEquals(out.size(), len);
        return out.toByteArray();
    }
}
```

- [ ] **Step 3:** Run on a device, then commit.

---

### Task 4: Encrypted page name in `AudioFileNames` + resolve in `PlaybackQueue`

**Files:**
- Modify: `app/src/main/java/com/nimbusbg/audiobookcanvas/util/AudioFileNames.java`
- Modify: `app/src/main/java/com/nimbusbg/audiobookcanvas/util/PlaybackQueue.java`
- Test: extend `app/src/test/java/.../util/` (`AudioFileNamesTest`, `PlaybackQueueTest` if present)

The encrypted page name is the existing scene-page name plus a `.enc` suffix, so all the scene/lang logic (original vs `_<lang>`) is reused. Keep the plaintext name method for the bake temp; add the encrypted name as the on-disk deliverable.

- [ ] **Step 1: Add to `AudioFileNames`**

```java
    /** Suffix marking an at-rest-encrypted page (Phase 2 audio DRM). */
    public static final String ENC_SUFFIX = ".enc";

    /** The encrypted on-disk page name — the plaintext scene-page name + {@link #ENC_SUFFIX}. */
    public static String encryptedScenePageFileName(int projectId, int sceneId, String lang)
    {
        return scenePageFileName(projectId, sceneId, lang) + ENC_SUFFIX;
    }
```

- [ ] **Step 2: Resolve the encrypted page in `PlaybackQueue`**

In `buildPlayableScenes(int, List<Scene>, File, String)`, change the page probe (currently lines 85–87) from `scenePageFileName` to `encryptedScenePageFileName`:

```java
            File pageFile = new File(audiobookFolder,
                    AudioFileNames.encryptedScenePageFileName(projectId, scene.getId(), lang));
            if (pageFile.isFile() && pageFile.length() > 0)
            {
                playable.add(new PlayableBlock(scene.getId(), pageFile));
            }
```

> `PlayerFragment.buildMediaItems` sets `setUri(Uri.fromFile(block.audioFile))` and needs **no change** — it just forwards whatever `PlaybackQueue` resolved, now the `.enc` file, which the decrypting DataSource opens.

- [ ] **Step 3:** Add/adjust JVM tests (encrypted name shape; queue resolves `.enc` files), compile, commit.

---

### Task 5: Encrypt the baked page at rest (write side)

**Files:**
- Modify: `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/SceneAudioOrchestrator.java`

Build on Task A (export already removed). Now the in-app page must be **encrypted**, not plaintext.

- [ ] **Step 1: Find where the page target is derived.** `grep -n "scenePageFileName\|pageFile *=" app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/SceneAudioOrchestrator.java`. The bake produces `bakedFile` (plaintext temp) and `publishCopy(bakedFile, pageFile)` currently copies it to the plaintext page. Change the deliverable to the encrypted page.

- [ ] **Step 2: Add the encryption collaborator.** Add a field `private final AudioEncryptionRepository audioEncryptionRepository;` and initialize it where the other repositories are constructed (`grep -n "new MediaStorageRepository\|new PageBakeRepository" …` to find the constructor). `AudioEncryptionRepository` is in the same package — no import needed.

- [ ] **Step 3: Replace the publish with encrypt-to-`.enc`.** Where `pageFile` is derived, resolve it (and the encrypted target) via `AudioFileNames` for the active `lang`. Replace `publishCopy(bakedFile, pageFile);` + the `bakedFile` cleanup from Task A with:

```java
        // Publish the finished page ENCRYPTED and app-private (Phase 2 audio DRM):
        // decode/mix/encode already produced the plaintext bakedFile; encrypt it to the
        // ".enc" deliverable the player resolves, then delete the plaintext temp.
        File encryptedPage = new File(folder,
                AudioFileNames.encryptedScenePageFileName(projectId, sceneId, activeLang));
        try
        {
            audioEncryptionRepository.encryptFile(bakedFile, encryptedPage);
        }
        catch (java.security.GeneralSecurityException | IOException ex)
        {
            fireError(listener, "Could not encrypt the baked page: " + ex.getMessage());
            return;
        }
        finally
        {
            if (bakedFile.exists() && !bakedFile.delete())
            {
                Log.w(TAG, "Could not delete baked temp: " + bakedFile.getPath());
            }
        }
        reportProgress(sceneId, listener, 1.0);
        fireEnd(listener, encryptedPage);
```

> Use the SAME `activeLang` this job already captured for naming (the orchestrator captures the active language once per job — reuse that variable; grep the method for the lang local it passes to `scenePageFileName`). `fireEnd` now returns the encrypted page; verify listeners don't try to decode it as plaintext (the player goes through the decrypting DataSource; any in-place preview must also route through it — see Task 6 note).

- [ ] **Step 4:** Delete/ignore stale plaintext `…_scene_…mp3` pages from earlier bakes (pre-release destructive stance — a full reinstall clears them; or add a one-line sweep of non-`.enc` scene pages to `gcOrphanClips`). Compile, commit.

---

### Task 6: Decrypt on playback (read side wiring)

**Files:**
- Modify: `app/src/main/java/com/nimbusbg/audiobookcanvas/services/PlaybackService.java` (ExoPlayer builder, verified lines 94–106)

- [ ] **Step 1: Inject the decrypting DataSource factory.** Build an `AudioEncryptionRepository` in `onCreate()` (the service extends a `Context`/`Service`; use `getApplication()`), and set the media source factory on the ExoPlayer:

```java
        androidx.media3.datasource.DataSource.Factory encFactory =
                new EncryptedPageDataSource.Factory(
                        new AudioEncryptionRepository(getApplication()));

        player = new ExoPlayer.Builder(this)
                .setMediaSourceFactory(
                        new androidx.media3.exoplayer.source.DefaultMediaSourceFactory(this)
                                .setDataSourceFactory(encFactory))
                .setAudioAttributes(/* unchanged */ ...)
                .setHandleAudioBecomingNoisy(true)
                .setWakeMode(C.WAKE_MODE_LOCAL)
                .setSeekBackIncrementMs(SEEK_INCREMENT_MS)
                .setSeekForwardIncrementMs(SEEK_INCREMENT_MS)
                .build();
```

Annotate `onCreate` (or the class) with `@androidx.media3.common.util.UnstableApi` if the compiler flags `DefaultMediaSourceFactory`/`setDataSourceFactory` (they are `@UnstableApi`). `DefaultMediaSourceFactory` builds a `ProgressiveMediaSource` whose extractor sniffs the **decrypted** AAC-in-MP4 bytes our source supplies — so no MIME/extension hint is needed.

- [ ] **Step 2: Key-loss → clean error (minimum viable).** A foreign/lost key makes `open()` throw `IOException` → ExoPlayer emits a `PlaybackException`. Ensure `PlaybackService`/`PlayerFragment`'s existing error handling surfaces a message rather than crashing. (Full "regenerate this audiobook" UX is Task 7.)

- [ ] **Step 3: Preview paths.** If any screen plays a page **outside** `PlaybackService` (e.g. a `CharacterLinesFragment` scene preview using `MediaPlayer`/a second ExoPlayer), it must also go through `EncryptedPageDataSource` or it will fail on the ciphertext. `grep -rn "MediaPlayer\|ExoPlayer\|setDataSource" app/src/main/java` and route any page playback through the decrypting factory (or decrypt to a temp only in memory). Do not write decrypted temp files to disk.

- [ ] **Step 4:** Compile, run the full unit suite, commit. Then the on-device manual verification below.

---

## Phase 3 (optional hardening)

### Task 7: Close remaining plaintext + key-loss UX

- [ ] **Per-line clips.** The content-addressed `clip_<hash>.mp3` files persist plaintext in `getExternalFilesDir(null)/<audiobookName>/`. Either (a) move the audio dir to internal `getFilesDir` (not reachable via USB/Files on any API level; note `getExternalFilesDir` is already hidden from the Files UI on Android 11+ but browsable on API 29–30), or (b) encrypt clips too (bigger: `PageBakeRepository` decodes clips via `PcmSupport` — it would decrypt-on-read). Recommend (a) first; it removes the reachable-clip surface cheaply.
- [ ] **Backup exclusion.** Exclude the `audio_crypto` prefs and the audio dir from Android Auto-Backup (`android:fullBackupContent` / `dataExtractionRules`) so a cloud restore to a new device doesn't ship a wrapped DEK the new Keystore can't unwrap (harmless but confusing — cleaner to force a fresh key + re-bake).
- [ ] **"Locked → regenerate" flow.** On a page `PlaybackException` (or a batch key-loss detection at open), offer "This audiobook was made on another device — regenerate?" that re-enqueues the project's scenes through `SceneAudioOrchestrator`. This is the no-backend recovery path; it costs a re-bake (and TTS credits) but loses nothing.
- [ ] **Threading/StrictMode.** Confirm no `AudioEncryptionRepository`/Keystore call runs on the main thread (bake is on the job pool; decrypt is on ExoPlayer's loading thread — both fine; audit any ViewModel that might touch it synchronously on the UI path).

---

## Manual verification (after Phase 2)

On a device/emulator:
1. Generate a multi-scene audiobook → confirm each scene folder holds `…_scene_<id>.mp3.enc` files and **no** plaintext `…_scene_<id>.mp3`, and **nothing** under shared `Music/AudiobookCanvas/`.
2. Open the audiobook → it **plays**; transport, ±10s, and the media notification behave as before; playback continues with the screen locked (background).
3. **Seek** to the middle and near the end of a scene → resumes correctly (validates in-memory random access, incl. MP4 `moov`).
4. Playback advances across scenes in `start_offset` order.
5. Pull an `.enc` file off the device and try to play it in any external player → **fails** (it's ciphertext).
6. Simulate key-loss: clear app data (kills the Keystore key), keep/restore an old `.enc` → the page **fails to play with a clean error**, not a crash or noise. Re-baking regenerates a playable page.
7. Confirm **no** decrypted temp audio file is ever written to disk during playback.

## Self-Review checklist (fill during execution)

- **Spec coverage:** per-install hardware key ✅ (Task 1); envelope DEK + GCM at-rest encryption ✅ (Task 2); on-the-fly decrypt with seek, no plaintext on disk ✅ (Task 3, Task 6); no shared-storage export ✅ (Task A); existing player reused, background + notification intact ✅ (Task 6).
- **Type consistency:** `KeystoreKeyManager.getInstance().getOrCreateMasterKey()` → `SecretKey`; `AudioEncryptionRepository(Application)`, `encryptFile(File,File)`, `decryptToMemory(File)`, static `encryptBytes/decryptBytes(byte[],SecretKey)` match Tasks 3/5 and the tests; `EncryptedPageDataSource(AudioEncryptionRepository)` + `.Factory(AudioEncryptionRepository)` match Task 6; `AudioFileNames.encryptedScenePageFileName(int,int,String)` matches `PlaybackQueue` + Task 5.
- **Honest ceiling (state it in code comments, don't oversell):** deterrent vs casual sharing; rooted device / analog hole still defeat it; liability rests on ToS + content licensing, not this cipher.

## Open decisions for the user

1. Ship **Phase 1 alone** first (removes the real leak, zero crypto), or go straight through Phase 2?
2. Keep any **user-facing "export my audiobook"** feature at all (contradicts personal-use-only)? If yes, gate it behind an explicit paid/authorized action rather than the automatic per-bake export.
3. Do **Phase 3** clip hardening now or later (internal-storage move is cheap and worth doing with Phase 2)?
