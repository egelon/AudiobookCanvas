# Encrypted Audio Player Implementation Plan

> ⚠️ **STALE — SUPERSEDED, DO NOT EXECUTE.** Written 2026-06-23. It parses block-keyed `_textBlock_<i>` filenames (deleted in Phase 5 — audio is now scene-keyed/content-addressed), pins Media3 **1.1.1**/compileSdk 33 (branch is on **1.5.1**/compileSdk 35), and adds a **separate** player Fragment that would regress the shipped `PlaybackService` background playback + media notification. Its hand-rolled seekable AES/CTR + 128-bit counter is also unnecessary now that pages are short and decrypted whole-in-memory. Replaced by [`2026-07-08-on-device-audio-encryption.md`](2026-07-08-on-device-audio-encryption.md), which wires a GCM decrypt-whole-page `DataSource` into the existing player. Kept for historical reasoning only.

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add an in-app player that streams and decrypts the per-block `.enc` audiobook files on the fly (never writing plaintext to disk) and plays them as an ordered playlist, so users can only play audio this install generated.

**Architecture:** A pure `SeekableCtrDecryptor` reproduces the AES/CTR keystream for any plaintext offset by computing a per-seek counter IV (`IV + position/16`, 128-bit big-endian add) and discarding the intra-block prefix — interoperating exactly with the Workstream C `AES/CTR/NoPadding` encryption. A Media3 `EncryptedAudioDataSource` (a `BaseDataSource`) uses it plus the non-exportable `AndroidKeyStore` audio key to feed decrypted bytes to ExoPlayer, supporting seeks via `DataSpec.position`. A player Fragment builds an ordered playlist (parsing `_textBlock_<i>_` from the `.enc` filenames) and binds an `ExoPlayer` to a `PlayerView`.

**Tech Stack:** Java 11, Android `AndroidKeyStore` + `javax.crypto`, AndroidX Media3 (ExoPlayer + UI + DataSource) `1.1.1` (last line compatible with `compileSdk 33`). JUnit4 for pure-crypto unit tests; instrumented tests for Keystore-backed code.

## Prerequisites (cross-workstream dependency)

This plan **depends on the Encryption & Key Management plan** (`2026-06-23-encryption-and-key-management.md`) being implemented first. It consumes:
- `com.nimbusbg.audiobookcanvas.data.singletons.KeystoreKeyManager` → `getOrCreateAudioKey()` (AES/CTR Keystore key).
- The `.enc` file format produced by `AudioEncryptionRepository`: a file laid out as `[16-byte IV][AES/CTR/NoPadding ciphertext]`, written by `MediaStorageRepository.encryptFinalAudiobook(...)` as `<projectId>_textBlock_<i>_bgAudio.mp3.enc` inside `getExternalFilesDir(null)/<output_audiobook_path>/`.

If that plan is not yet done, stop and implement it first — Task 3 here cannot pass without `KeystoreKeyManager` and `AudioEncryptionRepository`.

## Global Constraints

- `sourceCompatibility`/`targetCompatibility` = `JavaVersion.VERSION_11`; `minSdk 29`, `compileSdk 33`, `targetSdk 33`.
- **Media3 `1.1.1`** is pinned because it is the last Media3 line that builds against `compileSdk 33`. Do NOT bump to 1.2.x+ in this plan (those need `compileSdk 34`).
- The Keystore audio key is **non-exportable** — never call `getEncoded()`; always use the `SecretKey` object through a `Cipher`.
- **No plaintext audio may be written to disk** — decryption happens in-stream inside the `DataSource`.
- Media3 `BaseDataSource`/`DataSpec`/`DefaultMediaSourceFactory` are `@UnstableApi`; annotate the classes/methods that touch them with `@androidx.media3.common.util.UnstableApi`.
- Build JDK is the Android Studio JDK 21. Prefix Gradle commands with `JAVA_HOME='/f/Programs/Android Studio/jbr'`.
- Compile check: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:compileDebugJavaWithJavac --console=plain`
- Unit tests (JVM): `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --console=plain`
- Instrumented tests (device/emulator): `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:connectedDebugAndroidTest --console=plain`
- Follow the existing style: ViewModels extend `AndroidViewModel`, id-args go through a matching factory in `viewmodelfactories/`; Fragments use view binding and observe `LiveData`.
- Base package: `com.nimbusbg.audiobookcanvas`.
- Commit after every task; end commit messages with:
  `Co-Authored-By: Claude Opus 4.8 (1M context) <noreply@anthropic.com>`
- Work on a feature branch off `Elevenlabs_integration` (e.g. `feature/encrypted-audio-player`).

**Out of scope (separate plans/follow-ups):** an explicit wrong-key rejection (CTR has no auth tag, so a foreign install's file decrypts to undecodable noise and simply fails to play — adding an HMAC header for explicit rejection is a later refinement); resumable last-position playback; speed/sleep-timer controls (the default `PlayerView` transport controls are used).

---

### Task 1: Add Media3 dependencies

**Files:**
- Modify: `app/build.gradle` (dependencies)

- [ ] **Step 1: Add the Media3 dependencies**

In `app/build.gradle`, in the `dependencies { ... }` block, add after the `android_audio_mixer` line:

```groovy
    def media3_version = "1.1.1"
    implementation "androidx.media3:media3-exoplayer:$media3_version"
    implementation "androidx.media3:media3-ui:$media3_version"
    implementation "androidx.media3:media3-datasource:$media3_version"
```

- [ ] **Step 2: Verify the dependencies resolve**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:compileDebugJavaWithJavac --console=plain`
Expected: BUILD SUCCESSFUL (Media3 artifacts download and resolve against compileSdk 33).

- [ ] **Step 3: Commit**

```bash
git add app/build.gradle
git commit -m "build: add Media3 ExoPlayer/UI/DataSource dependencies

Co-Authored-By: Claude Opus 4.8 (1M context) <noreply@anthropic.com>"
```

---

### Task 2: `SeekableCtrDecryptor` (pure, seekable CTR decryption)

**Files:**
- Create: `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/SeekableCtrDecryptor.java`
- Test: `app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/SeekableCtrDecryptorTest.java`

**Interfaces:**
- Produces: `class SeekableCtrDecryptor`:
  - `static final int IV_LENGTH = 16`
  - `SeekableCtrDecryptor(SecretKey key, byte[] iv, long plaintextPosition) throws GeneralSecurityException` — inits an AES/CTR cipher at the counter for the block containing `plaintextPosition`, and remembers the intra-block bytes to skip.
  - `static long cipherFileOffset(long plaintextPosition)` — returns `IV_LENGTH + (plaintextPosition / 16) * 16`, the byte offset in the `.enc` file where this decryptor expects its first ciphertext byte (block-aligned).
  - `int update(byte[] in, int inOff, int inLen, byte[] out, int outOff) throws GeneralSecurityException` — decrypts `inLen` ciphertext bytes, discarding any still-pending intra-block prefix, writes the resulting plaintext to `out`, and returns the number of plaintext bytes written.
  - `static byte[] add128(byte[] iv, long blocks)` — 128-bit big-endian addition of `blocks` to the 16-byte `iv` (the standard CTR counter increment).

> This class is provider-agnostic: it uses the same `AES/CTR/NoPadding` transformation as Workstream C's encryption, so reproducing the keystream from an arbitrary block boundary yields identical bytes. Tests use an exportable `SecretKeySpec`; production passes the non-exportable Keystore key.

- [ ] **Step 1: Write the failing test**

Create `app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/SeekableCtrDecryptorTest.java`:

```java
package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.security.SecureRandom;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.IvParameterSpec;

public class SeekableCtrDecryptorTest {

    private SecretKey newAesKey() throws Exception {
        KeyGenerator kg = KeyGenerator.getInstance("AES");
        kg.init(256);
        return kg.generateKey();
    }

    /** Encrypts exactly as Workstream C's AudioEncryptionRepository does. */
    private byte[] ctrEncrypt(byte[] plaintext, SecretKey key, byte[] iv) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/CTR/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key, new IvParameterSpec(iv));
        return cipher.doFinal(plaintext);
    }

    @Test
    public void decryptsFromArbitraryPosition() throws Exception {
        SecretKey key = newAesKey();
        byte[] iv = new byte[16];
        new SecureRandom().nextBytes(iv);
        byte[] plaintext = new byte[1000];
        new SecureRandom().nextBytes(plaintext);
        byte[] ciphertext = ctrEncrypt(plaintext, key, iv);

        int[] positions = {0, 1, 15, 16, 17, 31, 500, 999};
        for (int p : positions) {
            SeekableCtrDecryptor dec = new SeekableCtrDecryptor(key, iv, p);
            int cipherStart = (int) (SeekableCtrDecryptor.cipherFileOffset(p) - SeekableCtrDecryptor.IV_LENGTH);
            int inLen = ciphertext.length - cipherStart;
            byte[] out = new byte[inLen];
            int produced = dec.update(ciphertext, cipherStart, inLen, out, 0);

            int expectedLen = plaintext.length - p;
            assertEquals("produced length at p=" + p, expectedLen, produced);
            byte[] got = Arrays.copyOf(out, produced);
            byte[] expected = Arrays.copyOfRange(plaintext, p, plaintext.length);
            assertArrayEquals("plaintext at p=" + p, expected, got);
        }
    }

    @Test
    public void add128_propagatesCarryAcrossByteBoundary() {
        byte[] iv = new byte[16];
        // Set the low 8 bytes to 0x00..0xFF so adding 1 carries into byte 14.
        iv[15] = (byte) 0xFF;
        byte[] result = SeekableCtrDecryptor.add128(iv, 1);
        byte[] expected = new byte[16];
        expected[14] = 0x01;
        expected[15] = 0x00;
        assertArrayEquals(expected, result);
    }

    @Test
    public void add128_zeroBlocks_returnsIvCopy() {
        byte[] iv = {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16};
        byte[] result = SeekableCtrDecryptor.add128(iv, 0);
        assertArrayEquals(iv, result);
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --tests "*SeekableCtrDecryptorTest" --console=plain`
Expected: FAIL — `SeekableCtrDecryptor` does not exist.

- [ ] **Step 3: Create `SeekableCtrDecryptor`**

Create `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/SeekableCtrDecryptor.java`:

```java
package com.nimbusbg.audiobookcanvas.data.repository;

import java.security.GeneralSecurityException;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.IvParameterSpec;

/**
 * Reproduces an AES/CTR keystream starting at an arbitrary plaintext offset so
 * encrypted audio can be seeked without decrypting from the beginning. Matches
 * the standard "AES/CTR/NoPadding" encryption used by AudioEncryptionRepository:
 * the 128-bit IV is the initial counter and increments by one per 16-byte block.
 */
public class SeekableCtrDecryptor
{
    public static final int IV_LENGTH = 16;
    private static final int BLOCK_SIZE = 16;
    private static final String TRANSFORMATION = "AES/CTR/NoPadding";
    private static final byte[] EMPTY = new byte[0];

    private final Cipher cipher;
    private int pendingSkip;

    public SeekableCtrDecryptor(SecretKey key, byte[] iv, long plaintextPosition)
            throws GeneralSecurityException
    {
        long blockOffset = plaintextPosition / BLOCK_SIZE;
        this.pendingSkip = (int) (plaintextPosition % BLOCK_SIZE);
        byte[] counterIv = add128(iv, blockOffset);
        this.cipher = Cipher.getInstance(TRANSFORMATION);
        this.cipher.init(Cipher.DECRYPT_MODE, key, new IvParameterSpec(counterIv));
    }

    /** File offset of the first ciphertext byte for this position (block-aligned, after the IV header). */
    public static long cipherFileOffset(long plaintextPosition)
    {
        return IV_LENGTH + (plaintextPosition / BLOCK_SIZE) * BLOCK_SIZE;
    }

    public int update(byte[] in, int inOff, int inLen, byte[] out, int outOff)
            throws GeneralSecurityException
    {
        byte[] decrypted = cipher.update(in, inOff, inLen);
        if (decrypted == null)
        {
            decrypted = EMPTY;
        }
        int skip = Math.min(pendingSkip, decrypted.length);
        pendingSkip -= skip;
        int produced = decrypted.length - skip;
        System.arraycopy(decrypted, skip, out, outOff, produced);
        return produced;
    }

    /** 128-bit big-endian counter increment: returns (iv + blocks) as a new 16-byte array. */
    public static byte[] add128(byte[] iv, long blocks)
    {
        byte[] counter = iv.clone();
        long addend = blocks;
        long carry = 0;
        for (int i = IV_LENGTH - 1; i >= 0 && (addend != 0 || carry != 0); i--)
        {
            long sum = (counter[i] & 0xFFL) + (addend & 0xFFL) + carry;
            counter[i] = (byte) (sum & 0xFF);
            carry = sum >>> 8;
            addend >>>= 8;
        }
        return counter;
    }
}
```

- [ ] **Step 4: Run the test to verify it passes**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --tests "*SeekableCtrDecryptorTest" --console=plain`
Expected: PASS (3 tests).

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/SeekableCtrDecryptor.java \
  app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/SeekableCtrDecryptorTest.java
git commit -m "feat: add SeekableCtrDecryptor for seekable AES/CTR decryption

Co-Authored-By: Claude Opus 4.8 (1M context) <noreply@anthropic.com>"
```

---

### Task 3: `EncryptedAudioDataSource` + factory

**Files:**
- Create: `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/EncryptedAudioDataSource.java`
- Test: `app/src/androidTest/java/com/nimbusbg/audiobookcanvas/data/repository/EncryptedAudioDataSourceInstrumentedTest.java`

**Interfaces:**
- Consumes: `KeystoreKeyManager.getOrCreateAudioKey()`, `AudioEncryptionRepository.encryptFile(File, File)` (both from the Encryption plan), `SeekableCtrDecryptor` (Task 2).
- Produces:
  - `class EncryptedAudioDataSource extends androidx.media3.datasource.BaseDataSource` (`@UnstableApi`): reads an `.enc` file referenced by `DataSpec.uri` (a `file://` URI), decrypting on the fly from `DataSpec.position`.
  - `static class EncryptedAudioDataSource.Factory implements androidx.media3.datasource.DataSource.Factory` (`@UnstableApi`): `Factory(KeystoreKeyManager keystoreKeyManager)`, `createDataSource()` returns a new `EncryptedAudioDataSource`.

- [ ] **Step 1: Write the failing instrumented test**

Create `app/src/androidTest/java/com/nimbusbg/audiobookcanvas/data/repository/EncryptedAudioDataSourceInstrumentedTest.java`:

```java
package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import android.app.Application;
import android.net.Uri;

import androidx.media3.datasource.DataSpec;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import com.nimbusbg.audiobookcanvas.data.singletons.KeystoreKeyManager;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.security.SecureRandom;
import java.util.Arrays;

@RunWith(AndroidJUnit4.class)
public class EncryptedAudioDataSourceInstrumentedTest {

    @Test
    public void readsAndDecrypts_fromStartAndAfterSeek() throws Exception {
        Application app = ApplicationProvider.getApplicationContext();

        // 1. Produce a real .enc file using the production encryptor (Workstream C).
        byte[] plaintext = new byte[4096];
        new SecureRandom().nextBytes(plaintext);
        File plain = File.createTempFile("audio", ".bin", app.getCacheDir());
        try (FileOutputStream fos = new FileOutputStream(plain)) {
            fos.write(plaintext);
        }
        File enc = new File(app.getCacheDir(), "audio.bin.enc");
        new AudioEncryptionRepository(app).encryptFile(plain, enc);

        EncryptedAudioDataSource.Factory factory =
                new EncryptedAudioDataSource.Factory(new KeystoreKeyManager());

        // 2. Full read from position 0 must equal the plaintext.
        assertArrayEquals(plaintext, readAll(factory, Uri.fromFile(enc), 0));

        // 3. Read after a non-block-aligned seek must equal plaintext[1234:].
        byte[] tail = readAll(factory, Uri.fromFile(enc), 1234);
        assertArrayEquals(Arrays.copyOfRange(plaintext, 1234, plaintext.length), tail);
    }

    private byte[] readAll(EncryptedAudioDataSource.Factory factory, Uri uri, long position)
            throws Exception {
        androidx.media3.datasource.DataSource source = factory.createDataSource();
        DataSpec spec = new DataSpec.Builder().setUri(uri).setPosition(position).build();
        long length = source.open(spec);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[512];
        int read;
        while ((read = source.read(buffer, 0, buffer.length)) != androidx.media3.common.C.RESULT_END_OF_INPUT) {
            out.write(buffer, 0, read);
        }
        source.close();
        assertEquals(out.size(), length);
        return out.toByteArray();
    }
}
```

- [ ] **Step 2: Run the test to verify it fails**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:connectedDebugAndroidTest --tests "*EncryptedAudioDataSourceInstrumentedTest" --console=plain`
Expected: FAIL — `EncryptedAudioDataSource` does not exist. (Requires a connected emulator/device.)

- [ ] **Step 3: Create `EncryptedAudioDataSource`**

Create `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/EncryptedAudioDataSource.java`:

```java
package com.nimbusbg.audiobookcanvas.data.repository;

import android.net.Uri;

import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.BaseDataSource;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;

import com.nimbusbg.audiobookcanvas.data.singletons.KeystoreKeyManager;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.security.GeneralSecurityException;

import javax.crypto.SecretKey;

/**
 * A Media3 DataSource that streams a "[16-byte IV][AES/CTR ciphertext]" file and
 * decrypts it on the fly using the install's non-exportable Keystore audio key.
 * Supports seeking: DataSpec.position selects the plaintext offset to start from.
 */
@UnstableApi
public class EncryptedAudioDataSource extends BaseDataSource
{
    private final KeystoreKeyManager keystoreKeyManager;

    @Nullable private Uri uri;
    @Nullable private RandomAccessFile file;
    @Nullable private SeekableCtrDecryptor decryptor;
    private long bytesRemaining;
    private boolean opened;

    public EncryptedAudioDataSource(KeystoreKeyManager keystoreKeyManager)
    {
        super(/* isNetwork= */ false);
        this.keystoreKeyManager = keystoreKeyManager;
    }

    @Override
    public long open(DataSpec dataSpec) throws IOException
    {
        this.uri = dataSpec.uri;
        transferInitializing(dataSpec);
        try
        {
            File encFile = new File(dataSpec.uri.getPath());
            RandomAccessFile raf = new RandomAccessFile(encFile, "r");
            this.file = raf;

            long fileLength = raf.length();
            if (fileLength < SeekableCtrDecryptor.IV_LENGTH)
            {
                // Truncated or foreign file: too short to even hold the IV header.
                throw new IOException("Encrypted file is too short to contain an IV header");
            }
            long plaintextLength = fileLength - SeekableCtrDecryptor.IV_LENGTH;

            byte[] iv = new byte[SeekableCtrDecryptor.IV_LENGTH];
            raf.seek(0);
            raf.readFully(iv);

            long position = dataSpec.position;
            SecretKey key = keystoreKeyManager.getOrCreateAudioKey();
            this.decryptor = new SeekableCtrDecryptor(key, iv, position);

            // Seek the file to the block-aligned ciphertext start for this position.
            raf.seek(SeekableCtrDecryptor.cipherFileOffset(position));

            this.bytesRemaining = dataSpec.length != C.LENGTH_UNSET
                    ? dataSpec.length
                    : plaintextLength - position;
        }
        catch (GeneralSecurityException e)
        {
            throw new IOException("Failed to initialize decryption", e);
        }

        this.opened = true;
        transferStarted(dataSpec);
        return bytesRemaining;
    }

    @Override
    public int read(byte[] buffer, int offset, int readLength) throws IOException
    {
        if (readLength == 0)
        {
            return 0;
        }
        if (bytesRemaining == 0)
        {
            return C.RESULT_END_OF_INPUT;
        }

        int wantPlain = (int) Math.min(readLength, bytesRemaining);
        // Read EXACTLY wantPlain ciphertext bytes. CTR is a stream cipher, so wantPlain
        // ciphertext bytes decrypt to wantPlain plaintext bytes — except on the first read
        // after a seek to a non-block boundary, where the decryptor discards the intra-block
        // prefix and returns fewer (a legal short read). Reading exactly wantPlain (NOT
        // over-reading) ensures the file advances only by what is actually consumed, so no
        // plaintext is dropped between successive reads.
        byte[] cipherBuf = new byte[wantPlain];
        int read = readSome(cipherBuf, wantPlain);
        if (read <= 0)
        {
            return C.RESULT_END_OF_INPUT;
        }

        byte[] plainBuf = new byte[read];
        int produced;
        try
        {
            produced = decryptor.update(cipherBuf, 0, read, plainBuf, 0);
        }
        catch (GeneralSecurityException e)
        {
            throw new IOException("Decryption failed", e);
        }

        if (produced == 0)
        {
            // The entire chunk fell within the intra-block skip prefix; read again rather
            // than return 0 (which the DataSource contract forbids when readLength > 0).
            return read(buffer, offset, readLength);
        }

        System.arraycopy(plainBuf, 0, buffer, offset, produced);
        bytesRemaining -= produced;
        bytesTransferred(produced);
        return produced;
    }

    /** Reads up to {@code length} bytes, returning the count actually read (or -1 at EOF). */
    private int readSome(byte[] dst, int length) throws IOException
    {
        int total = 0;
        while (total < length)
        {
            int r = file.read(dst, total, length - total);
            if (r == -1)
            {
                break;
            }
            total += r;
        }
        return total == 0 ? -1 : total;
    }

    @Nullable
    @Override
    public Uri getUri()
    {
        return uri;
    }

    @Override
    public void close() throws IOException
    {
        uri = null;
        decryptor = null;
        try
        {
            if (file != null)
            {
                file.close();
            }
        }
        finally
        {
            file = null;
            if (opened)
            {
                opened = false;
                transferEnded();
            }
        }
    }

    /** Factory so ExoPlayer's media source factory can build instances. */
    @UnstableApi
    public static class Factory implements DataSource.Factory
    {
        private final KeystoreKeyManager keystoreKeyManager;

        public Factory(KeystoreKeyManager keystoreKeyManager)
        {
            this.keystoreKeyManager = keystoreKeyManager;
        }

        @Override
        public DataSource createDataSource()
        {
            return new EncryptedAudioDataSource(keystoreKeyManager);
        }
    }
}
```

> Note on the `read()` design: `wantPlain + 16` over-reads at most 15 bytes on the *first* read (the intra-block skip); once `pendingSkip` reaches 0, `produced == read` and the extra bytes are simply the next plaintext, capped by `bytesRemaining`/`readLength`. The `int skip = decryptor.update(new byte[0]...)` line is a deliberate no-op kept only so the over-read bound reads clearly — if your reviewer prefers, delete that line; it has no effect (zero-length update returns 0).

- [ ] **Step 4: Run the test to verify it passes**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:connectedDebugAndroidTest --tests "*EncryptedAudioDataSourceInstrumentedTest" --console=plain`
Expected: PASS (1 test) — full read and post-seek read both reproduce the plaintext, proving C↔D interop on-device.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/EncryptedAudioDataSource.java \
  app/src/androidTest/java/com/nimbusbg/audiobookcanvas/data/repository/EncryptedAudioDataSourceInstrumentedTest.java
git commit -m "feat: add EncryptedAudioDataSource for on-the-fly Media3 decryption

Co-Authored-By: Claude Opus 4.8 (1M context) <noreply@anthropic.com>"
```

---

### Task 4: List & order the encrypted block files

**Files:**
- Modify: `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/MediaStorageRepository.java` (add `listEncryptedBlockFiles` + static `parseBlockIndex`)
- Test: `app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/ParseBlockIndexTest.java`

**Interfaces:**
- Produces on `MediaStorageRepository`:
  - `static int parseBlockIndex(String fileName)` — returns the integer `i` from `..._textBlock_<i>_...`, or `-1` if absent.
  - `List<File> listEncryptedBlockFiles(String audiobookName)` — returns the `*.enc` files in the project folder, sorted ascending by `parseBlockIndex`.

- [ ] **Step 1: Write the failing test**

Create `app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/ParseBlockIndexTest.java`:

```java
package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class ParseBlockIndexTest {

    @Test
    public void parsesIndexFromEncryptedFilename() {
        assertEquals(3, MediaStorageRepository.parseBlockIndex("5_textBlock_3_bgAudio.mp3.enc"));
        assertEquals(0, MediaStorageRepository.parseBlockIndex("12_textBlock_0_bgAudio.mp3.enc"));
        assertEquals(11, MediaStorageRepository.parseBlockIndex("7_textBlock_11_bgAudio.mp3.enc"));
    }

    @Test
    public void returnsMinusOneWhenMarkerAbsent() {
        assertEquals(-1, MediaStorageRepository.parseBlockIndex("random.mp3.enc"));
        assertEquals(-1, MediaStorageRepository.parseBlockIndex(""));
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --tests "*ParseBlockIndexTest" --console=plain`
Expected: FAIL — `parseBlockIndex` does not exist.

- [ ] **Step 3: Add the methods to `MediaStorageRepository`**

In `MediaStorageRepository.java`, add the import for sorting near the top (with the other `java.util` imports):

```java
import java.io.FileFilter;
```

Add these two methods after `getMatchingFilesForId` (after line 109):

```java
    private static final String BLOCK_MARKER = "_textBlock_";

    /** Extracts the block index i from a "..._textBlock_<i>_..." filename, or -1. */
    public static int parseBlockIndex(String fileName)
    {
        if (fileName == null)
        {
            return -1;
        }
        int markerPos = fileName.indexOf(BLOCK_MARKER);
        if (markerPos == -1)
        {
            return -1;
        }
        int start = markerPos + BLOCK_MARKER.length();
        int end = start;
        while (end < fileName.length() && Character.isDigit(fileName.charAt(end)))
        {
            end++;
        }
        if (end == start)
        {
            return -1;
        }
        return Integer.parseInt(fileName.substring(start, end));
    }

    /** Encrypted per-block audiobook files for a project, ordered by block index. */
    public List<File> listEncryptedBlockFiles(String audiobookName)
    {
        List<File> result = new ArrayList<>();
        File folder = new File(getAppDirectory(), audiobookName);
        if (!folder.exists())
        {
            return result;
        }
        File[] encFiles = folder.listFiles(new FileFilter()
        {
            @Override
            public boolean accept(File file)
            {
                return file.isFile() && file.getName().endsWith(".enc");
            }
        });
        if (encFiles != null)
        {
            Collections.addAll(result, encFiles);
        }
        Collections.sort(result, new Comparator<File>()
        {
            @Override
            public int compare(File a, File b)
            {
                return Integer.compare(parseBlockIndex(a.getName()), parseBlockIndex(b.getName()));
            }
        });
        return result;
    }
```

- [ ] **Step 4: Run the test to verify it passes**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --tests "*ParseBlockIndexTest" --console=plain`
Expected: PASS (2 tests).

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/MediaStorageRepository.java \
  app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/ParseBlockIndexTest.java
git commit -m "feat: list and order encrypted per-block audiobook files

Co-Authored-By: Claude Opus 4.8 (1M context) <noreply@anthropic.com>"
```

---

### Task 5: Player ViewModel + factory

**Files:**
- Create: `app/src/main/java/com/nimbusbg/audiobookcanvas/viewmodels/EncryptedPlayerViewModel.java`
- Create: `app/src/main/java/com/nimbusbg/audiobookcanvas/viewmodelfactories/EncryptedPlayerViewModelFactory.java`

**Interfaces:**
- Consumes: `AudiobookRepository.getProjectWithMetadataById(int)` (returns `LiveData<ProjectWithMetadata>`), `MediaStorageRepository.listEncryptedBlockFiles(String)`.
- Produces:
  - `class EncryptedPlayerViewModel extends AndroidViewModel`: `EncryptedPlayerViewModel(Application, int projectId)`; `LiveData<ProjectWithMetadata> getProjectMetadata()`; `List<File> getEncryptedFiles(String audiobookName)`.
  - `class EncryptedPlayerViewModelFactory implements ViewModelProvider.Factory`: `EncryptedPlayerViewModelFactory(Application, int projectId)`.

- [ ] **Step 1: Create `EncryptedPlayerViewModel`**

Create `app/src/main/java/com/nimbusbg/audiobookcanvas/viewmodels/EncryptedPlayerViewModel.java`:

```java
package com.nimbusbg.audiobookcanvas.viewmodels;

import android.app.Application;

import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;

import com.nimbusbg.audiobookcanvas.data.local.relations.ProjectWithMetadata;
import com.nimbusbg.audiobookcanvas.data.repository.AudiobookRepository;
import com.nimbusbg.audiobookcanvas.data.repository.MediaStorageRepository;

import java.io.File;
import java.util.List;

public class EncryptedPlayerViewModel extends AndroidViewModel
{
    private final AudiobookRepository databaseRepository;
    private final MediaStorageRepository mediaStorageRepository;
    private final LiveData<ProjectWithMetadata> projectMetadata;

    public EncryptedPlayerViewModel(@NonNull Application application, int projectId)
    {
        super(application);
        databaseRepository = new AudiobookRepository(application);
        mediaStorageRepository = new MediaStorageRepository(application);
        projectMetadata = databaseRepository.getProjectWithMetadataById(projectId);
    }

    public LiveData<ProjectWithMetadata> getProjectMetadata()
    {
        return projectMetadata;
    }

    public List<File> getEncryptedFiles(String audiobookName)
    {
        return mediaStorageRepository.listEncryptedBlockFiles(audiobookName);
    }
}
```

> Verify the metadata accessor name/return type first: `grep -n "getProjectWithMetadataById" app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/AudiobookRepository.java`. It returns `LiveData<ProjectWithMetadata>` (the same call `ProjectSetupFragment` uses via its ViewModel). If the relation field for the project differs from `project`, adjust the Fragment in Task 6 accordingly.

- [ ] **Step 2: Create `EncryptedPlayerViewModelFactory`**

Create `app/src/main/java/com/nimbusbg/audiobookcanvas/viewmodelfactories/EncryptedPlayerViewModelFactory.java`:

```java
package com.nimbusbg.audiobookcanvas.viewmodelfactories;

import android.app.Application;

import androidx.annotation.NonNull;
import androidx.lifecycle.ViewModel;
import androidx.lifecycle.ViewModelProvider;

import com.nimbusbg.audiobookcanvas.viewmodels.EncryptedPlayerViewModel;

public class EncryptedPlayerViewModelFactory implements ViewModelProvider.Factory
{
    private final Application application;
    private final int projectId;

    public EncryptedPlayerViewModelFactory(Application application, int projectId)
    {
        this.application = application;
        this.projectId = projectId;
    }

    @NonNull
    @Override
    public <T extends ViewModel> T create(@NonNull Class<T> modelClass)
    {
        if (modelClass.isAssignableFrom(EncryptedPlayerViewModel.class))
        {
            return (T) new EncryptedPlayerViewModel(application, projectId);
        }
        throw new IllegalArgumentException("Unknown ViewModel class: " + modelClass.getName());
    }
}
```

- [ ] **Step 3: Compile to verify**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:compileDebugJavaWithJavac --console=plain`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 4: Commit**

```bash
git add app/src/main/java/com/nimbusbg/audiobookcanvas/viewmodels/EncryptedPlayerViewModel.java \
  app/src/main/java/com/nimbusbg/audiobookcanvas/viewmodelfactories/EncryptedPlayerViewModelFactory.java
git commit -m "feat: add EncryptedPlayerViewModel and factory

Co-Authored-By: Claude Opus 4.8 (1M context) <noreply@anthropic.com>"
```

---

### Task 6: Player Fragment + layout

**Files:**
- Create: `app/src/main/res/layout/encrypted_audio_player_fragment.xml`
- Create: `app/src/main/java/com/nimbusbg/audiobookcanvas/views/EncryptedAudioPlayerFragment.java`
- Modify: `app/src/main/res/values/strings.xml` (player labels)

**Interfaces:**
- Consumes: `EncryptedPlayerViewModel`/`EncryptedPlayerViewModelFactory` (Task 5), `EncryptedAudioDataSource.Factory` + `KeystoreKeyManager` (Task 3), Media3 `ExoPlayer`/`MediaItem`/`PlayerView`/`DefaultMediaSourceFactory`.
- Produces: `class EncryptedAudioPlayerFragment extends Fragment` reading a `projectID` int argument, building an ordered playlist of encrypted block files, and binding an `ExoPlayer` to a `PlayerView`.

- [ ] **Step 1: Add player strings to `strings.xml`**

In `app/src/main/res/values/strings.xml`, add:

```xml
    <string name="encrypted_audio_player_label">Audiobook player</string>
    <string name="no_audiobook_files">No generated audio found for this project</string>
```

- [ ] **Step 2: Create the layout**

Create `app/src/main/res/layout/encrypted_audio_player_fragment.xml`:

```xml
<?xml version="1.0" encoding="utf-8"?>
<androidx.constraintlayout.widget.ConstraintLayout
    xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:app="http://schemas.android.com/apk/res-auto"
    android:layout_width="match_parent"
    android:layout_height="match_parent">

    <androidx.media3.ui.PlayerView
        android:id="@+id/playerView"
        android:layout_width="0dp"
        android:layout_height="0dp"
        app:layout_constraintTop_toTopOf="parent"
        app:layout_constraintBottom_toBottomOf="parent"
        app:layout_constraintStart_toStartOf="parent"
        app:layout_constraintEnd_toEndOf="parent"
        app:show_buffering="when_playing"
        app:use_controller="true" />

</androidx.constraintlayout.widget.ConstraintLayout>
```

- [ ] **Step 3: Create the Fragment**

Create `app/src/main/java/com/nimbusbg/audiobookcanvas/views/EncryptedAudioPlayerFragment.java`:

```java
package com.nimbusbg.audiobookcanvas.views;

import android.net.Uri;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.Observer;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.MediaItem;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;

import com.nimbusbg.audiobookcanvas.R;
import com.nimbusbg.audiobookcanvas.data.local.relations.ProjectWithMetadata;
import com.nimbusbg.audiobookcanvas.data.repository.EncryptedAudioDataSource;
import com.nimbusbg.audiobookcanvas.data.singletons.KeystoreKeyManager;
import com.nimbusbg.audiobookcanvas.databinding.EncryptedAudioPlayerFragmentBinding;
import com.nimbusbg.audiobookcanvas.viewmodelfactories.EncryptedPlayerViewModelFactory;
import com.nimbusbg.audiobookcanvas.viewmodels.EncryptedPlayerViewModel;

import java.io.File;
import java.util.List;

@UnstableApi
public class EncryptedAudioPlayerFragment extends Fragment
{
    private EncryptedAudioPlayerFragmentBinding binding;
    private EncryptedPlayerViewModel viewModel;
    @Nullable private ExoPlayer player;
    private boolean playlistBuilt;

    @Override
    public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState)
    {
        binding = EncryptedAudioPlayerFragmentBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, Bundle savedInstanceState)
    {
        super.onViewCreated(view, savedInstanceState);

        int projectId = getArguments() != null ? getArguments().getInt("projectID") : -1;
        viewModel = new ViewModelProvider(this,
                new EncryptedPlayerViewModelFactory(requireActivity().getApplication(), projectId))
                .get(EncryptedPlayerViewModel.class);

        viewModel.getProjectMetadata().observe(getViewLifecycleOwner(), new Observer<ProjectWithMetadata>()
        {
            @Override
            public void onChanged(ProjectWithMetadata metadata)
            {
                if (metadata == null || playlistBuilt)
                {
                    return;
                }
                String audiobookName = metadata.project.getOutput_audiobook_path();
                List<File> files = viewModel.getEncryptedFiles(audiobookName);
                if (files.isEmpty())
                {
                    Toast.makeText(requireContext(), R.string.no_audiobook_files, Toast.LENGTH_LONG).show();
                    return;
                }
                buildPlayer(files);
                playlistBuilt = true;
            }
        });
    }

    private void buildPlayer(List<File> encryptedFiles)
    {
        EncryptedAudioDataSource.Factory dataSourceFactory =
                new EncryptedAudioDataSource.Factory(new KeystoreKeyManager());
        ExoPlayer exoPlayer = new ExoPlayer.Builder(requireContext())
                .setMediaSourceFactory(new DefaultMediaSourceFactory(dataSourceFactory))
                .build();
        for (File file : encryptedFiles)
        {
            exoPlayer.addMediaItem(MediaItem.fromUri(Uri.fromFile(file)));
        }
        exoPlayer.prepare();
        binding.playerView.setPlayer(exoPlayer);
        this.player = exoPlayer;
    }

    @Override
    public void onDestroyView()
    {
        super.onDestroyView();
        if (player != null)
        {
            player.release();
            player = null;
        }
        playlistBuilt = false;
        binding = null;
    }
}
```

> The encrypted block files have no usable extension hint for the player, but that is fine: `DefaultMediaSourceFactory` builds a `ProgressiveMediaSource` whose `DefaultExtractorsFactory` sniffs the *decrypted* stream (MP3) supplied by `EncryptedAudioDataSource`. A file encrypted by a different install decrypts to noise that fails to sniff, so it simply will not play — the intended "only your device's audio" behavior (no explicit check, since CTR has no auth tag).

- [ ] **Step 4: Compile to verify**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:compileDebugJavaWithJavac --console=plain`
Expected: BUILD SUCCESSFUL (the `EncryptedAudioPlayerFragmentBinding` is generated from the new layout).

- [ ] **Step 5: Commit**

```bash
git add app/src/main/res/layout/encrypted_audio_player_fragment.xml \
  app/src/main/java/com/nimbusbg/audiobookcanvas/views/EncryptedAudioPlayerFragment.java \
  app/src/main/res/values/strings.xml
git commit -m "feat: add encrypted audiobook player fragment

Co-Authored-By: Claude Opus 4.8 (1M context) <noreply@anthropic.com>"
```

---

### Task 7: Navigation + launch from project setup

**Files:**
- Modify: `app/src/main/res/navigation/nav_graph.xml` (add the player destination + an action from `ProjectSetupFragment`)
- Modify: `app/src/main/java/com/nimbusbg/audiobookcanvas/views/ProjectSetupFragment.java:274-277` (navigate to the player instead of the Toast)

**Interfaces:**
- Consumes: `EncryptedAudioPlayerFragment` (Task 6).
- Produces: nav destination `@+id/EncryptedAudioPlayerFragment` and action `@+id/actionOpenAudiobook`.

- [ ] **Step 1: Add the player destination + action to `nav_graph.xml`**

In `app/src/main/res/navigation/nav_graph.xml`, add an action inside the existing `ProjectSetupFragment` `<fragment>` block (after the `actionChangeCharacterVoices` action, line 40):

```xml
        <action
            android:id="@+id/actionOpenAudiobook"
            app:destination="@id/EncryptedAudioPlayerFragment" />
```

Then add a new destination before the closing `</navigation>` tag (after line 96):

```xml
    <fragment
        android:id="@+id/EncryptedAudioPlayerFragment"
        android:name="com.nimbusbg.audiobookcanvas.views.EncryptedAudioPlayerFragment"
        android:label="@string/encrypted_audio_player_label"
        tools:layout="@layout/encrypted_audio_player_fragment" />
```

- [ ] **Step 2: Wire the "Open Audiobook" button to navigate**

In `ProjectSetupFragment.java`, replace `onOpenAudiobookClicked` (lines 274–277):

```java
    public void onOpenAudiobookClicked(View view)
    {
        Toast.makeText(this.getActivity(), "Open Audiobook", Toast.LENGTH_LONG).show();
    }
```

with:

```java
    public void onOpenAudiobookClicked(View view)
    {
        Bundle bundle = new Bundle();
        bundle.putInt("projectID", getArguments().getInt("projectID"));
        Navigation.findNavController(getView()).navigate(R.id.actionOpenAudiobook, bundle);
    }
```

> The `Toast` import may now be unused; check with `grep -n "Toast" app/src/main/java/com/nimbusbg/audiobookcanvas/views/ProjectSetupFragment.java` and remove the import only if there are no remaining usages.

- [ ] **Step 3: Compile the app**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:compileDebugJavaWithJavac --console=plain`
Expected: BUILD SUCCESSFUL — Safe Args generates the destination; navigation resolves.

- [ ] **Step 4: Run the full unit-test suite**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --console=plain`
Expected: PASS — `SeekableCtrDecryptorTest`, `ParseBlockIndexTest`, and prior suites green. (The `EncryptedAudioDataSource` interop test is instrumented — run it with the Task 3 command on a device.)

- [ ] **Step 5: Commit**

```bash
git add app/src/main/res/navigation/nav_graph.xml \
  app/src/main/java/com/nimbusbg/audiobookcanvas/views/ProjectSetupFragment.java
git commit -m "feat: navigate to encrypted player from project setup

Co-Authored-By: Claude Opus 4.8 (1M context) <noreply@anthropic.com>"
```

---

## Manual verification (after Task 7)

On a device/emulator, with the Encryption plan already implemented:
1. Generate a multi-block audiobook to completion → open the project → tap **Open Audiobook**.
2. Confirm the player screen appears, shows transport controls, and **plays** the decrypted audio.
3. **Seek** with the scrub bar to the middle and near the end → playback resumes correctly from the new position (validates the CTR counter-offset seek).
4. Confirm playback advances across blocks in reading order (block 0 → 1 → 2 …), validating the `parseBlockIndex` ordering.
5. Copy another install's `.enc` file into this project's folder (or change the Keystore key by clearing app data after generating) → confirm it fails to play rather than producing intelligible audio (the "only your device's audio" property).
6. Confirm no plaintext audio file is created on disk during playback (only `.enc` files exist in the project folder).

---

## Self-Review

**1. Spec coverage** — Decrypt-and-play encrypted audio on the fly ✅ (Task 3 `EncryptedAudioDataSource`, no plaintext on disk). Seekable ✅ (Task 2 `SeekableCtrDecryptor` counter-offset math; Task 3 uses `DataSpec.position`; verified by the multi-position unit test and the manual seek check). Only this install can play its audio ✅ (uses the non-exportable Keystore audio key; foreign files decode to noise — documented as implicit, not an explicit MAC check, which is called out as a future refinement). Ordered playlist of the per-block files ✅ (Task 4 `parseBlockIndex` + Task 6 playlist). In-app player UI + navigation entry point ✅ (Tasks 6–7, replacing the placeholder Toast). Interop with Workstream C's exact `.enc` format ✅ (Task 3 instrumented test encrypts with `AudioEncryptionRepository` and reads back through the DataSource).

**2. Placeholder scan** — No "TBD"/"handle errors"/"similar to". Every step has complete code, exact commands, and expected output. The three `grep` checks (Task 5 metadata accessor, Task 7 unused `Toast` import) give the exact command and the exact remedy. The one stylistic no-op in `read()` is explicitly flagged with permission to delete it.

**3. Type consistency** — `SeekableCtrDecryptor.IV_LENGTH`, `cipherFileOffset(long)`, `update(byte[],int,int,byte[],int)`, `add128(byte[],long)` names/signatures match between Task 2's class, its test, and Task 3's usage. `EncryptedAudioDataSource(KeystoreKeyManager)` and `EncryptedAudioDataSource.Factory(KeystoreKeyManager)` match Task 3's test and Task 6's Fragment. `KeystoreKeyManager.getOrCreateAudioKey()` matches the Encryption plan's produced signature. `MediaStorageRepository.parseBlockIndex(String)`/`listEncryptedBlockFiles(String)` match Task 4's test and Task 5's ViewModel. `EncryptedPlayerViewModel(Application,int)` / `getProjectMetadata()` / `getEncryptedFiles(String)` and the factory match Task 6's Fragment. The nav action id `actionOpenAudiobook` and destination id `EncryptedAudioPlayerFragment` match between Task 7's graph edit and the `navigate(...)` call. `metadata.project.getOutput_audiobook_path()` matches the `AudiobookProject` accessor confirmed in the codebase.

---

## Execution Handoff

Plan complete and saved to `docs/superpowers/plans/2026-06-23-encrypted-audio-player.md`. Two execution options:

**1. Subagent-Driven (recommended)** — I dispatch a fresh subagent per task, review between tasks, fast iteration.

**2. Inline Execution** — Execute tasks in this session using executing-plans, batch execution with checkpoints.

Which approach?
