# Multi-Format Document Ingestion Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Let the app ingest PDF, EPUB, DOCX and TXT documents (not just `text/*`), extracting plain text that feeds the existing chunking pipeline, while detecting and refusing DRM-protected files.

**Architecture:** Each file format gets its own extractor repository in `data/repository/`, all extending a small `BaseDocumentRepository` (mirroring the existing `BaseDao<T>` pattern) that owns the `ContentResolver`, a shared single-thread executor, and the async `extractText(Uri, listener)` template; subclasses implement only `extractFromStream(InputStream)`. A `DocumentImportRepository` router picks the extractor by MIME/extension. `TextFileRepository` gains String-based chunking methods (the format-agnostic dialogue logic stays in one place); callers migrate to them, and the old `Uri`-based methods are removed at the end.

**Tech Stack:** Java 11, Android (minSdk 29 / compileSdk 33), PDFBox-Android (PDF), Jsoup (EPUB XHTML), `javax.xml` SAX (DOCX), JUnit4 + Robolectric (unit tests).

## Granularity note (why this revision)

This is the finely-decomposed version of the ingestion plan. Each task is the **smallest unit that carries its own test cycle and a single reviewable deliverable** — usually one class or one method plus its test. To keep **every task green (compiling + tests passing)**, the new String-based `TextFileRepository` methods are added *alongside* the existing `Uri`-based ones (Tasks 3–4); callers migrate one at a time (Tasks 13–16); the now-dead `Uri` methods and helpers are deleted only at the very end (Task 17). Pure types with no behavior (the listener, the exceptions) are folded into the first task whose test exercises them, because they cannot be tested in isolation.

## Global Constraints

- `sourceCompatibility`/`targetCompatibility` = `JavaVersion.VERSION_11`; no Java 12+ APIs.
- `minSdk 29`, `compileSdk 33`, `targetSdk 33`.
- The build JDK is **JDK 21 bundled with Android Studio**, not the PATH `java` (1.8). All Gradle commands MUST be prefixed `JAVA_HOME='/f/Programs/Android Studio/jbr'`.
- Compile check: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:compileDebugJavaWithJavac --console=plain`
- Unit tests: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --console=plain`
- Follow the established repository style: a repository takes `Application` in its constructor, holds the `ContentResolver`, owns a `static` single-thread `ExecutorService`, and surfaces async results through callback interfaces in `data/listeners/` (never coroutines/RxJava).
- **DRM rule:** never attempt to strip or circumvent DRM. Detect it and report `OnDrmProtected()`; do not throw it as a generic error.
- Base package: `com.nimbusbg.audiobookcanvas`.
- Commit after every task; end commit messages with:
  `Co-Authored-By: Claude Opus 4.8 (1M context) <noreply@anthropic.com>`
- Work on a feature branch off the current `Elevenlabs_integration` branch (e.g. `feature/multi-format-ingestion`).

**Out of scope for this plan (separate follow-ups):** MOBI/AZW extraction (proprietary PalmDOC; most store files are Amazon-DRM'd → will be refused anyway) and legacy binary `.doc` (Apache POI HWPF — heavy; DOCX covers modern Word). The router returns a clear "unsupported format" error for these until their own plans land.

---

### Task 1: Add Robolectric test infrastructure

**Files:**
- Modify: `app/build.gradle` (test deps + `testOptions`)
- Test: `app/src/test/java/com/nimbusbg/audiobookcanvas/RobolectricSmokeTest.java`

**Interfaces:**
- Produces: a working Robolectric unit-test environment used by every later unit test.

- [ ] **Step 1: Add the `testOptions` block**

In `app/build.gradle`, inside `android { ... }`, immediately after the `dataBinding { enabled = true }` block, add:

```groovy
    testOptions {
        unitTests {
            includeAndroidResources = true
        }
    }
```

- [ ] **Step 2: Add the Robolectric test dependencies**

In `app/build.gradle`, in `dependencies { ... }`, after `testImplementation "junit:junit:4.13.2"`, add:

```groovy
    testImplementation "org.robolectric:robolectric:4.11.1"
    testImplementation "androidx.test:core:1.5.0"
```

- [ ] **Step 3: Write the smoke test**

Create `app/src/test/java/com/nimbusbg/audiobookcanvas/RobolectricSmokeTest.java`:

```java
package com.nimbusbg.audiobookcanvas;

import static org.junit.Assert.assertNotNull;

import androidx.test.core.app.ApplicationProvider;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class RobolectricSmokeTest {
    @Test
    public void applicationContextIsAvailable() {
        assertNotNull(ApplicationProvider.getApplicationContext());
    }
}
```

- [ ] **Step 4: Run the smoke test**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --tests "*RobolectricSmokeTest" --console=plain`
Expected: PASS (1 test) — confirms Robolectric resolves and runs against compileSdk 33.

- [ ] **Step 5: Commit**

```bash
git add app/build.gradle app/src/test/java/com/nimbusbg/audiobookcanvas/RobolectricSmokeTest.java
git commit -m "test: add Robolectric unit-test infrastructure

Co-Authored-By: Claude Opus 4.8 (1M context) <noreply@anthropic.com>"
```

---

### Task 2: Extraction contracts + `BaseDocumentRepository`

**Files:**
- Create: `app/src/main/java/com/nimbusbg/audiobookcanvas/data/listeners/DocumentExtractionListener.java`
- Create: `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/DrmProtectedException.java`
- Create: `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/ExtractionException.java`
- Create: `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/BaseDocumentRepository.java`
- Test: `app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/BaseDocumentRepositoryTest.java`

**Interfaces:**
- Produces:
  - `interface DocumentExtractionListener { void OnTextExtracted(String text); void OnDrmProtected(); void OnExtractionError(Exception e); }`
  - `class DrmProtectedException extends Exception` (`(String)`)
  - `class ExtractionException extends Exception` (`(String)` and `(String, Throwable)`)
  - `abstract class BaseDocumentRepository`: `protected BaseDocumentRepository(Application)`; `abstract String extractFromStream(InputStream) throws ExtractionException, DrmProtectedException`; `void extractText(Uri, DocumentExtractionListener)`; `protected static final ExecutorService extractionExecutor`.

> The listener and the two exceptions have no behavior of their own, so they are folded into this task — the test exercises them through a concrete subclass.

- [ ] **Step 1: Write the failing test**

Create `app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/BaseDocumentRepositoryTest.java`:

```java
package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.app.Application;

import androidx.test.core.app.ApplicationProvider;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class BaseDocumentRepositoryTest {

    static class EchoRepository extends BaseDocumentRepository {
        EchoRepository(Application application) { super(application); }
        @Override
        public String extractFromStream(InputStream in) throws ExtractionException, DrmProtectedException {
            try {
                byte[] bytes = new byte[in.available()];
                int read = in.read(bytes);
                String s = new String(bytes, 0, Math.max(read, 0), StandardCharsets.UTF_8);
                if (s.startsWith("DRM")) throw new DrmProtectedException("protected");
                return s;
            } catch (java.io.IOException e) {
                throw new ExtractionException("read failed", e);
            }
        }
    }

    @Test
    public void extractFromStream_returnsContent() throws Exception {
        EchoRepository repo = new EchoRepository(ApplicationProvider.getApplicationContext());
        InputStream in = new ByteArrayInputStream("hello body".getBytes(StandardCharsets.UTF_8));
        assertEquals("hello body", repo.extractFromStream(in));
    }

    @Test
    public void extractFromStream_drmMarker_throwsDrmProtected() {
        EchoRepository repo = new EchoRepository(ApplicationProvider.getApplicationContext());
        InputStream in = new ByteArrayInputStream("DRM payload".getBytes(StandardCharsets.UTF_8));
        boolean thrown = false;
        try { repo.extractFromStream(in); } catch (DrmProtectedException e) { thrown = true; }
        catch (ExtractionException e) { /* wrong type */ }
        assertTrue(thrown);
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --tests "*BaseDocumentRepositoryTest" --console=plain`
Expected: FAIL — the four new types do not exist (compilation error).

- [ ] **Step 3: Create `DocumentExtractionListener`**

Create `app/src/main/java/com/nimbusbg/audiobookcanvas/data/listeners/DocumentExtractionListener.java`:

```java
package com.nimbusbg.audiobookcanvas.data.listeners;

public interface DocumentExtractionListener
{
    void OnTextExtracted(String text);
    void OnDrmProtected();
    void OnExtractionError(Exception e);
}
```

- [ ] **Step 4: Create the two exceptions**

Create `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/DrmProtectedException.java`:

```java
package com.nimbusbg.audiobookcanvas.data.repository;

public class DrmProtectedException extends Exception
{
    public DrmProtectedException(String message)
    {
        super(message);
    }
}
```

Create `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/ExtractionException.java`:

```java
package com.nimbusbg.audiobookcanvas.data.repository;

public class ExtractionException extends Exception
{
    public ExtractionException(String message)
    {
        super(message);
    }

    public ExtractionException(String message, Throwable cause)
    {
        super(message, cause);
    }
}
```

- [ ] **Step 5: Create `BaseDocumentRepository`**

Create `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/BaseDocumentRepository.java`:

```java
package com.nimbusbg.audiobookcanvas.data.repository;

import android.app.Application;
import android.content.ContentResolver;
import android.net.Uri;
import android.util.Log;

import com.nimbusbg.audiobookcanvas.data.listeners.DocumentExtractionListener;

import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public abstract class BaseDocumentRepository
{
    protected final ContentResolver contentResolver;

    public static final ExecutorService extractionExecutor = Executors.newFixedThreadPool(1);

    protected BaseDocumentRepository(Application application)
    {
        this.contentResolver = application.getApplicationContext().getContentResolver();
    }

    public abstract String extractFromStream(InputStream in) throws ExtractionException, DrmProtectedException;

    public void extractText(Uri uri, DocumentExtractionListener listener)
    {
        extractionExecutor.execute(() -> {
            try (InputStream in = contentResolver.openInputStream(uri))
            {
                if (in == null)
                {
                    listener.OnExtractionError(new ExtractionException("Could not open file stream"));
                    return;
                }
                String text = extractFromStream(in);
                listener.OnTextExtracted(text);
            }
            catch (DrmProtectedException drm)
            {
                Log.d("BaseDocumentRepository", "DRM-protected source refused: " + drm.getMessage());
                listener.OnDrmProtected();
            }
            catch (Exception e)
            {
                Log.e("BaseDocumentRepository", "Extraction failed: " + e.getMessage());
                listener.OnExtractionError(e);
            }
        });
    }
}
```

- [ ] **Step 6: Run the test to verify it passes**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --tests "*BaseDocumentRepositoryTest" --console=plain`
Expected: PASS (2 tests).

- [ ] **Step 7: Commit**

```bash
git add app/src/main/java/com/nimbusbg/audiobookcanvas/data/listeners/DocumentExtractionListener.java \
  app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/DrmProtectedException.java \
  app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/ExtractionException.java \
  app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/BaseDocumentRepository.java \
  app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/BaseDocumentRepositoryTest.java
git commit -m "feat: add document extraction contracts and base repository

Co-Authored-By: Claude Opus 4.8 (1M context) <noreply@anthropic.com>"
```

---

### Task 3: Add `TextFileRepository.getTextStartSample(String, …)` overload

**Files:**
- Modify: `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/TextFileRepository.java` (add a String overload; keep the existing `Uri` one)
- Test: `app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/TextStartSampleStringTest.java`

**Interfaces:**
- Produces: `void getTextStartSample(String fileContents, FileSampleListener listener)` — returns the leading `maxChunkSize` characters of the supplied text. (Additive: the `Uri` overload remains for now.)

- [ ] **Step 1: Write the failing test**

Create `app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/TextStartSampleStringTest.java`:

```java
package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import androidx.test.core.app.ApplicationProvider;

import com.nimbusbg.audiobookcanvas.data.listeners.FileSampleListener;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class TextStartSampleStringTest {

    @Test
    public void getTextStartSample_fromString_returnsLeadingChars() throws Exception {
        TextFileRepository repo = new TextFileRepository(ApplicationProvider.getApplicationContext());
        repo.setMaxChunkSize(10);
        final AtomicReference<String> sample = new AtomicReference<>();
        final CountDownLatch latch = new CountDownLatch(1);
        repo.getTextStartSample("0123456789ABCDEF", new FileSampleListener() {
            @Override public void OnSampleLoaded(String s) { sample.set(s); latch.countDown(); }
        });
        assertTrue(latch.await(5, TimeUnit.SECONDS));
        assertEquals("0123456789", sample.get());
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --tests "*TextStartSampleStringTest" --console=plain`
Expected: FAIL — `getTextStartSample(String, FileSampleListener)` does not exist.

- [ ] **Step 3: Add the String overload**

In `TextFileRepository.java`, add these two methods right after the existing public `getTextStartSample(Uri uri, FileSampleListener listener)` method (around line 278):

```java
    private String getTextStartSample(String fileContents, int sampleLength)
    {
        if (fileContents.length() <= sampleLength)
        {
            return fileContents;
        }
        return fileContents.substring(0, sampleLength);
    }

    public void getTextStartSample(String fileContents, FileSampleListener listener)
    {
        fileOperationExecutor.execute(() -> {
            listener.OnSampleLoaded(getTextStartSample(fileContents, maxChunkSize));
        });
    }
```

- [ ] **Step 4: Run the test to verify it passes**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --tests "*TextStartSampleStringTest" --console=plain`
Expected: PASS (1 test). The app still compiles (the change is additive).

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/TextFileRepository.java \
  app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/TextStartSampleStringTest.java
git commit -m "feat: add String-based getTextStartSample overload

Co-Authored-By: Claude Opus 4.8 (1M context) <noreply@anthropic.com>"
```

---

### Task 4: Add `TextFileRepository.GetSanitisedChunks(String, …)` overload

**Files:**
- Modify: `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/TextFileRepository.java` (add a String overload; keep the existing `Uri` one)
- Test: `app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/GetSanitisedChunksStringTest.java`

**Interfaces:**
- Produces: `void GetSanitisedChunks(String fileContents, FileOperationListener listener)` — same pipeline as the `Uri` version but reading from the String argument. (Additive.)

- [ ] **Step 1: Write the failing test**

Create `app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/GetSanitisedChunksStringTest.java`:

```java
package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.test.core.app.ApplicationProvider;

import com.nimbusbg.audiobookcanvas.data.listeners.FileOperationListener;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class GetSanitisedChunksStringTest {

    @Test
    public void getSanitisedChunks_fromString_producesChunks() throws Exception {
        TextFileRepository repo = new TextFileRepository(ApplicationProvider.getApplicationContext());
        repo.setDialogueStartChar('—');
        repo.setDialogueEndChar('—');
        final AtomicReference<ArrayList<String>> chunks = new AtomicReference<>();
        final AtomicReference<Boolean> loaded = new AtomicReference<>(false);
        final CountDownLatch latch = new CountDownLatch(1);
        repo.GetSanitisedChunks("First sentence. Second sentence. Third sentence.", new FileOperationListener() {
            @Override public void OnFileLoaded(String data) { loaded.set(true); }
            @Override public void OnFileChunked(ArrayList<String> c) { chunks.set(c); latch.countDown(); }
            @Override public void OnChunkingStopped() { latch.countDown(); }
        });
        assertTrue(latch.await(5, TimeUnit.SECONDS));
        assertTrue(loaded.get());
        assertFalse(chunks.get().isEmpty());
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --tests "*GetSanitisedChunksStringTest" --console=plain`
Expected: FAIL — `GetSanitisedChunks(String, FileOperationListener)` does not exist.

- [ ] **Step 3: Add the String overload**

In `TextFileRepository.java`, add this method right after the existing public `GetSanitisedChunks(Uri uri, FileOperationListener listener)` method (around line 524):

```java
    public void GetSanitisedChunks(String fileContents, FileOperationListener listener)
    {
        fileOperationExecutor.execute(() -> {
            listener.OnFileLoaded(fileContents);

            ArrayList<String> segments = processText(fileContents, dialogueStartChar, dialogueEndChar);
            StringBuilder stringBuilder = new StringBuilder();
            textChunks = new ArrayList<String>();
            int currentChunkSize = 0;
            for (String s : segments)
            {
                if (currentChunkSize < maxChunkSize)
                {
                    currentChunkSize += s.length() + 1;
                    stringBuilder.append(s).append("\n");
                }
                else
                {
                    if (stringBuilder.length() > 0)
                    {
                        stringBuilder.setLength(stringBuilder.length() - 1);
                    }
                    textChunks.add(stringBuilder.toString());
                    stringBuilder.delete(0, stringBuilder.length());
                    currentChunkSize = 0;
                }
            }
            textChunks.add(stringBuilder.toString());

            if (isCancelled)
            {
                listener.OnChunkingStopped();
            }
            else
            {
                listener.OnFileChunked(textChunks);
            }
            isCancelled = false;
        });
    }
```

- [ ] **Step 4: Run the test to verify it passes**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --tests "*GetSanitisedChunksStringTest" --console=plain`
Expected: PASS (1 test). App still compiles (additive).

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/TextFileRepository.java \
  app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/GetSanitisedChunksStringTest.java
git commit -m "feat: add String-based GetSanitisedChunks overload

Co-Authored-By: Claude Opus 4.8 (1M context) <noreply@anthropic.com>"
```

---

### Task 5: `TxtFileRepository`

**Files:**
- Create: `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/TxtFileRepository.java`
- Test: `app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/TxtFileRepositoryTest.java`

**Interfaces:**
- Consumes: `BaseDocumentRepository`, `ExtractionException`.
- Produces: `class TxtFileRepository extends BaseDocumentRepository` — `extractFromStream` returns the whole stream decoded as UTF-8.

- [ ] **Step 1: Write the failing test**

Create `app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/TxtFileRepositoryTest.java`:

```java
package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;

import androidx.test.core.app.ApplicationProvider;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class TxtFileRepositoryTest {

    @Test
    public void extractFromStream_decodesUtf8() throws Exception {
        TxtFileRepository repo = new TxtFileRepository(ApplicationProvider.getApplicationContext());
        String content = "Hello — съ дъ\nsecond line";
        String out = repo.extractFromStream(
                new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)));
        assertEquals(content, out);
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --tests "*TxtFileRepositoryTest" --console=plain`
Expected: FAIL — `TxtFileRepository` does not exist.

- [ ] **Step 3: Create `TxtFileRepository`**

Create `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/TxtFileRepository.java`:

```java
package com.nimbusbg.audiobookcanvas.data.repository;

import android.app.Application;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

public class TxtFileRepository extends BaseDocumentRepository
{
    public TxtFileRepository(Application application)
    {
        super(application);
    }

    @Override
    public String extractFromStream(InputStream in) throws ExtractionException
    {
        try
        {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            int read;
            while ((read = in.read(chunk)) != -1)
            {
                buffer.write(chunk, 0, read);
            }
            return new String(buffer.toByteArray(), StandardCharsets.UTF_8);
        }
        catch (IOException e)
        {
            throw new ExtractionException("Failed to read text file", e);
        }
    }
}
```

- [ ] **Step 4: Run the test to verify it passes**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --tests "*TxtFileRepositoryTest" --console=plain`
Expected: PASS (1 test).

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/TxtFileRepository.java \
  app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/TxtFileRepositoryTest.java
git commit -m "feat: add TxtFileRepository extractor

Co-Authored-By: Claude Opus 4.8 (1M context) <noreply@anthropic.com>"
```

---

### Task 6: `EpubFileRepository` — text extraction

**Files:**
- Modify: `app/build.gradle` (add Jsoup)
- Create: `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/EpubFileRepository.java`
- Test: `app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/EpubExtractionTest.java`

**Interfaces:**
- Produces: `class EpubFileRepository extends BaseDocumentRepository` — `extractFromStream` concatenates the text of all XHTML/HTML zip entries in entry-name order. (DRM detection added in Task 7.)

- [ ] **Step 1: Add Jsoup to `app/build.gradle`**

In `dependencies { ... }`, after the `gson` line, add:

```groovy
    implementation 'org.jsoup:jsoup:1.17.2'
```

- [ ] **Step 2: Write the failing test**

Create `app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/EpubExtractionTest.java`:

```java
package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertTrue;

import androidx.test.core.app.ApplicationProvider;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class EpubExtractionTest {

    static byte[] zip(String[][] entries) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ZipOutputStream zos = new ZipOutputStream(bos);
        for (String[] e : entries) {
            zos.putNextEntry(new ZipEntry(e[0]));
            zos.write(e[1].getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        zos.close();
        return bos.toByteArray();
    }

    @Test
    public void extractFromStream_concatenatesXhtmlText() throws Exception {
        byte[] epub = zip(new String[][]{
            {"mimetype", "application/epub+zip"},
            {"OEBPS/ch01.xhtml", "<html><body><h1>Title</h1><p>Hello world.</p></body></html>"},
            {"OEBPS/ch02.xhtml", "<html><body><p>Second chapter here.</p></body></html>"},
        });
        EpubFileRepository repo = new EpubFileRepository(ApplicationProvider.getApplicationContext());
        String text = repo.extractFromStream(new ByteArrayInputStream(epub));
        assertTrue(text.contains("Hello world."));
        assertTrue(text.contains("Second chapter here."));
        assertTrue(text.indexOf("Hello world.") < text.indexOf("Second chapter here."));
    }
}
```

- [ ] **Step 3: Run test to verify it fails**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --tests "*EpubExtractionTest" --console=plain`
Expected: FAIL — `EpubFileRepository` does not exist.

- [ ] **Step 4: Create `EpubFileRepository`**

Create `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/EpubFileRepository.java`:

```java
package com.nimbusbg.audiobookcanvas.data.repository;

import android.app.Application;

import org.jsoup.Jsoup;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

public class EpubFileRepository extends BaseDocumentRepository
{
    public EpubFileRepository(Application application)
    {
        super(application);
    }

    @Override
    public String extractFromStream(InputStream in) throws ExtractionException, DrmProtectedException
    {
        Map<String, String> htmlByName = new TreeMap<>();

        try (ZipInputStream zip = new ZipInputStream(in))
        {
            ZipEntry entry;
            byte[] chunk = new byte[8192];
            while ((entry = zip.getNextEntry()) != null)
            {
                String name = entry.getName();
                String lower = name.toLowerCase();
                if (lower.endsWith(".xhtml") || lower.endsWith(".html") || lower.endsWith(".htm"))
                {
                    ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                    int read;
                    while ((read = zip.read(chunk)) != -1)
                    {
                        buffer.write(chunk, 0, read);
                    }
                    htmlByName.put(name, new String(buffer.toByteArray(), StandardCharsets.UTF_8));
                }
            }
        }
        catch (IOException e)
        {
            throw new ExtractionException("Failed to read EPUB archive", e);
        }

        StringBuilder out = new StringBuilder();
        for (String html : htmlByName.values())
        {
            String text = Jsoup.parse(html).text();
            if (!text.isEmpty())
            {
                out.append(text).append("\n");
            }
        }

        if (out.length() == 0)
        {
            throw new ExtractionException("No readable text found in EPUB");
        }
        return out.toString();
    }
}
```

- [ ] **Step 5: Run the test to verify it passes**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --tests "*EpubExtractionTest" --console=plain`
Expected: PASS (1 test).

- [ ] **Step 6: Commit**

```bash
git add app/build.gradle \
  app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/EpubFileRepository.java \
  app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/EpubExtractionTest.java
git commit -m "feat: add EpubFileRepository text extraction

Co-Authored-By: Claude Opus 4.8 (1M context) <noreply@anthropic.com>"
```

---

### Task 7: `EpubFileRepository` — DRM detection

**Files:**
- Modify: `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/EpubFileRepository.java`
- Test: `app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/EpubDrmTest.java`

**Interfaces:**
- Produces: `extractFromStream` throws `DrmProtectedException` when the archive contains `META-INF/encryption.xml`.

- [ ] **Step 1: Write the failing test**

Create `app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/EpubDrmTest.java`:

```java
package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import androidx.test.core.app.ApplicationProvider;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class EpubDrmTest {

    private static byte[] zip(String[][] entries) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ZipOutputStream zos = new ZipOutputStream(bos);
        for (String[] e : entries) {
            zos.putNextEntry(new ZipEntry(e[0]));
            zos.write(e[1].getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        zos.close();
        return bos.toByteArray();
    }

    @Test
    public void encryptedEpub_throwsDrmProtected() throws Exception {
        byte[] epub = zip(new String[][]{
            {"mimetype", "application/epub+zip"},
            {"META-INF/encryption.xml", "<encryption/>"},
            {"OEBPS/ch01.xhtml", "<html><body><p>Locked.</p></body></html>"},
        });
        EpubFileRepository repo = new EpubFileRepository(ApplicationProvider.getApplicationContext());
        try {
            repo.extractFromStream(new ByteArrayInputStream(epub));
            fail("expected DrmProtectedException");
        } catch (DrmProtectedException expected) {
            assertTrue(true);
        }
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --tests "*EpubDrmTest" --console=plain`
Expected: FAIL — the encrypted EPUB is currently parsed as having no readable text (throws `ExtractionException`, not `DrmProtectedException`).

- [ ] **Step 3: Add the encryption check**

In `EpubFileRepository.java`, add the constant at the top of the class body (above the constructor):

```java
    private static final String ENCRYPTION_ENTRY = "META-INF/encryption.xml";
```

Then, inside the `while ((entry = zip.getNextEntry()) != null)` loop, as the **first** statement after `String name = entry.getName();`, insert:

```java
                if (ENCRYPTION_ENTRY.equalsIgnoreCase(name))
                {
                    throw new DrmProtectedException("EPUB contains META-INF/encryption.xml");
                }
```

> `DrmProtectedException` is a checked exception not caught by the surrounding `try { } catch (IOException)`, so it propagates out of `extractFromStream` as declared. Leave the existing `catch (IOException)` as-is.

- [ ] **Step 4: Run both EPUB tests to verify they pass**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --tests "*Epub*Test" --console=plain`
Expected: PASS (`EpubExtractionTest` + `EpubDrmTest`).

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/EpubFileRepository.java \
  app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/EpubDrmTest.java
git commit -m "feat: refuse DRM-protected EPUBs (encryption.xml)

Co-Authored-By: Claude Opus 4.8 (1M context) <noreply@anthropic.com>"
```

---

### Task 8: `DocxFileRepository`

**Files:**
- Create: `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/DocxFileRepository.java`
- Test: `app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/DocxFileRepositoryTest.java`

**Interfaces:**
- Produces: `class DocxFileRepository extends BaseDocumentRepository` — `extractFromStream` reads `word/document.xml` and concatenates `<w:t>` run text, one newline per `<w:p>`. Uses `javax.xml` SAX (no new dependency).

- [ ] **Step 1: Write the failing test**

Create `app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/DocxFileRepositoryTest.java`:

```java
package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import androidx.test.core.app.ApplicationProvider;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class DocxFileRepositoryTest {

    private static byte[] docx(String documentXml) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ZipOutputStream zos = new ZipOutputStream(bos);
        zos.putNextEntry(new ZipEntry("word/document.xml"));
        zos.write(documentXml.getBytes(StandardCharsets.UTF_8));
        zos.closeEntry();
        zos.close();
        return bos.toByteArray();
    }

    @Test
    public void extractFromStream_readsParagraphRuns() throws Exception {
        String xml =
            "<?xml version=\"1.0\"?>" +
            "<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\">" +
            "<w:body>" +
            "<w:p><w:r><w:t>Hello</w:t></w:r><w:r><w:t xml:space=\"preserve\"> world</w:t></w:r></w:p>" +
            "<w:p><w:r><w:t>Second paragraph</w:t></w:r></w:p>" +
            "</w:body></w:document>";
        DocxFileRepository repo = new DocxFileRepository(ApplicationProvider.getApplicationContext());
        String text = repo.extractFromStream(new ByteArrayInputStream(docx(xml)));
        assertTrue(text.contains("Hello world"));
        assertTrue(text.contains("Second paragraph"));
        assertEquals("Hello world\nSecond paragraph", text.trim());
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --tests "*DocxFileRepositoryTest" --console=plain`
Expected: FAIL — `DocxFileRepository` does not exist.

- [ ] **Step 3: Create `DocxFileRepository`**

Create `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/DocxFileRepository.java`:

```java
package com.nimbusbg.audiobookcanvas.data.repository;

import android.app.Application;

import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.SAXParser;
import javax.xml.parsers.SAXParserFactory;

public class DocxFileRepository extends BaseDocumentRepository
{
    private static final String DOCUMENT_ENTRY = "word/document.xml";

    public DocxFileRepository(Application application)
    {
        super(application);
    }

    @Override
    public String extractFromStream(InputStream in) throws ExtractionException
    {
        byte[] documentXml = null;
        try (ZipInputStream zip = new ZipInputStream(in))
        {
            ZipEntry entry;
            byte[] chunk = new byte[8192];
            while ((entry = zip.getNextEntry()) != null)
            {
                if (DOCUMENT_ENTRY.equalsIgnoreCase(entry.getName()))
                {
                    ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                    int read;
                    while ((read = zip.read(chunk)) != -1)
                    {
                        buffer.write(chunk, 0, read);
                    }
                    documentXml = buffer.toByteArray();
                    break;
                }
            }
        }
        catch (IOException e)
        {
            throw new ExtractionException("Failed to read DOCX archive", e);
        }

        if (documentXml == null)
        {
            throw new ExtractionException("DOCX has no word/document.xml (corrupt or password-protected)");
        }

        try
        {
            SAXParserFactory factory = SAXParserFactory.newInstance();
            factory.setNamespaceAware(true);
            SAXParser parser = factory.newSAXParser();
            DocxTextHandler handler = new DocxTextHandler();
            parser.parse(new InputSource(new ByteArrayInputStream(documentXml)), handler);
            String text = handler.getText().trim();
            if (text.isEmpty())
            {
                throw new ExtractionException("No readable text found in DOCX");
            }
            return text;
        }
        catch (ParserConfigurationException | SAXException | IOException e)
        {
            throw new ExtractionException("Failed to parse DOCX XML", e);
        }
    }

    private static class DocxTextHandler extends DefaultHandler
    {
        private final StringBuilder out = new StringBuilder();
        private boolean inText = false;

        @Override
        public void startElement(String uri, String localName, String qName, Attributes attributes)
        {
            if ("t".equals(localName))
            {
                inText = true;
            }
        }

        @Override
        public void characters(char[] ch, int start, int length)
        {
            if (inText)
            {
                out.append(ch, start, length);
            }
        }

        @Override
        public void endElement(String uri, String localName, String qName)
        {
            if ("t".equals(localName))
            {
                inText = false;
            }
            else if ("p".equals(localName))
            {
                out.append("\n");
            }
        }

        String getText()
        {
            return out.toString();
        }
    }
}
```

- [ ] **Step 4: Run the test to verify it passes**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --tests "*DocxFileRepositoryTest" --console=plain`
Expected: PASS (1 test).

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/DocxFileRepository.java \
  app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/DocxFileRepositoryTest.java
git commit -m "feat: add DocxFileRepository extractor

Co-Authored-By: Claude Opus 4.8 (1M context) <noreply@anthropic.com>"
```

---

### Task 9: `PdfFileRepository` — text extraction

**Files:**
- Modify: `app/build.gradle` (add PDFBox-Android)
- Create: `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/PdfFileRepository.java`
- Test: `app/src/androidTest/java/com/nimbusbg/audiobookcanvas/data/repository/PdfExtractionInstrumentedTest.java`

**Interfaces:**
- Produces: `class PdfFileRepository extends BaseDocumentRepository` whose constructor calls `PDFBoxResourceLoader.init(context)` and whose `extractFromStream` returns `PDFTextStripper` text (throws `ExtractionException` for image-only PDFs). DRM detection added in Task 10.

> This task is instrumented (PDFBox-Android needs the Android runtime). It builds the test PDF in-memory, so no binary fixture is committed.

- [ ] **Step 1: Add PDFBox-Android to `app/build.gradle`**

In `dependencies { ... }`, after the Jsoup line, add:

```groovy
    implementation 'com.tom-roush:pdfbox-android:2.0.27.0'
```

- [ ] **Step 2: Write the failing instrumented test**

Create `app/src/androidTest/java/com/nimbusbg/audiobookcanvas/data/repository/PdfExtractionInstrumentedTest.java`:

```java
package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertTrue;

import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.pdmodel.PDPage;
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream;
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font;
import com.tom_roush.pdfbox.util.PDFBoxResourceLoader;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;

@RunWith(AndroidJUnit4.class)
public class PdfExtractionInstrumentedTest {

    @Before
    public void setUp() {
        PDFBoxResourceLoader.init(ApplicationProvider.getApplicationContext());
    }

    private byte[] onePagePdf(String body) throws Exception {
        PDDocument doc = new PDDocument();
        PDPage page = new PDPage();
        doc.addPage(page);
        PDPageContentStream cs = new PDPageContentStream(doc, page);
        cs.beginText();
        cs.setFont(PDType1Font.HELVETICA, 12);
        cs.newLineAtOffset(72, 700);
        cs.showText(body);
        cs.endText();
        cs.close();
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        doc.save(bos);
        doc.close();
        return bos.toByteArray();
    }

    @Test
    public void extractFromStream_returnsPageText() throws Exception {
        byte[] pdf = onePagePdf("Hello PDF world");
        PdfFileRepository repo = new PdfFileRepository(ApplicationProvider.getApplicationContext());
        String text = repo.extractFromStream(new ByteArrayInputStream(pdf));
        assertTrue(text.contains("Hello PDF world"));
    }
}
```

- [ ] **Step 3: Run the test to verify it fails**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:connectedDebugAndroidTest --tests "*PdfExtractionInstrumentedTest" --console=plain`
Expected: FAIL — `PdfFileRepository` does not exist. (Requires a connected emulator/device.)

- [ ] **Step 4: Create `PdfFileRepository`**

Create `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/PdfFileRepository.java`:

```java
package com.nimbusbg.audiobookcanvas.data.repository;

import android.app.Application;

import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException;
import com.tom_roush.pdfbox.text.PDFTextStripper;
import com.tom_roush.pdfbox.util.PDFBoxResourceLoader;

import java.io.IOException;
import java.io.InputStream;

public class PdfFileRepository extends BaseDocumentRepository
{
    public PdfFileRepository(Application application)
    {
        super(application);
        PDFBoxResourceLoader.init(application.getApplicationContext());
    }

    @Override
    public String extractFromStream(InputStream in) throws ExtractionException, DrmProtectedException
    {
        PDDocument document = null;
        try
        {
            document = PDDocument.load(in);
            String text = new PDFTextStripper().getText(document);
            if (text == null || text.trim().isEmpty())
            {
                throw new ExtractionException("No selectable text found in PDF (it may be scanned images)");
            }
            return text;
        }
        catch (InvalidPasswordException e)
        {
            throw new DrmProtectedException("PDF is password-protected / encrypted");
        }
        catch (IOException e)
        {
            throw new ExtractionException("Failed to read PDF", e);
        }
        finally
        {
            if (document != null)
            {
                try { document.close(); } catch (IOException ignored) { }
            }
        }
    }
}
```

- [ ] **Step 5: Run the test to verify it passes**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:connectedDebugAndroidTest --tests "*PdfExtractionInstrumentedTest" --console=plain`
Expected: PASS (1 test).

- [ ] **Step 6: Commit**

```bash
git add app/build.gradle \
  app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/PdfFileRepository.java \
  app/src/androidTest/java/com/nimbusbg/audiobookcanvas/data/repository/PdfExtractionInstrumentedTest.java
git commit -m "feat: add PdfFileRepository text extraction

Co-Authored-By: Claude Opus 4.8 (1M context) <noreply@anthropic.com>"
```

---

### Task 10: `PdfFileRepository` — encrypted-PDF detection

**Files:**
- Test: `app/src/androidTest/java/com/nimbusbg/audiobookcanvas/data/repository/PdfDrmInstrumentedTest.java`

**Interfaces:**
- Verifies the `InvalidPasswordException → DrmProtectedException` branch already written in Task 9 (this task is test-only; if the test fails, the fix is in `PdfFileRepository.extractFromStream`'s catch order).

- [ ] **Step 1: Write the failing/period test**

Create `app/src/androidTest/java/com/nimbusbg/audiobookcanvas/data/repository/PdfDrmInstrumentedTest.java`:

```java
package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.pdmodel.PDPage;
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission;
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import com.tom_roush.pdfbox.util.PDFBoxResourceLoader;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;

@RunWith(AndroidJUnit4.class)
public class PdfDrmInstrumentedTest {

    @Before
    public void setUp() {
        PDFBoxResourceLoader.init(ApplicationProvider.getApplicationContext());
    }

    private byte[] encryptedPdf() throws Exception {
        PDDocument doc = new PDDocument();
        doc.addPage(new PDPage());
        AccessPermission ap = new AccessPermission();
        StandardProtectionPolicy spp = new StandardProtectionPolicy("ownerpwd", "userpwd", ap);
        spp.setEncryptionKeyLength(128);
        doc.protect(spp);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        doc.save(bos);
        doc.close();
        return bos.toByteArray();
    }

    @Test
    public void encryptedPdf_throwsDrmProtected() throws Exception {
        PdfFileRepository repo = new PdfFileRepository(ApplicationProvider.getApplicationContext());
        try {
            repo.extractFromStream(new ByteArrayInputStream(encryptedPdf()));
            fail("expected DrmProtectedException");
        } catch (DrmProtectedException expected) {
            assertTrue(true);
        }
    }
}
```

- [ ] **Step 2: Run the test**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:connectedDebugAndroidTest --tests "*PdfDrmInstrumentedTest" --console=plain`
Expected: PASS — `PDDocument.load` on the password-protected PDF raises `InvalidPasswordException`, which `extractFromStream` maps to `DrmProtectedException`.

> If it instead surfaces as `ExtractionException`, ensure the `catch (InvalidPasswordException)` block precedes the `catch (IOException)` block in `PdfFileRepository` (InvalidPasswordException is a subclass of IOException, so order matters).

- [ ] **Step 3: Commit**

```bash
git add app/src/androidTest/java/com/nimbusbg/audiobookcanvas/data/repository/PdfDrmInstrumentedTest.java
git commit -m "test: verify PdfFileRepository refuses encrypted PDFs

Co-Authored-By: Claude Opus 4.8 (1M context) <noreply@anthropic.com>"
```

---

### Task 11: `DocumentImportRepository` — extractor selection

**Files:**
- Create: `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/DocumentImportRepository.java`
- Test: `app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/DocumentImportRepositoryTest.java`

**Interfaces:**
- Produces:
  - `DocumentImportRepository(Application)`
  - `BaseDocumentRepository extractorFor(String mimeType, String fileName)` — MIME first, then extension; `null` if unsupported.
  - `boolean isSupported(String mimeType, String fileName)`

> `extractText` (the `Uri` delegation) is added in Task 12; this task delivers only the (pure, testable) selection.

- [ ] **Step 1: Write the failing test**

Create `app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/DocumentImportRepositoryTest.java`:

```java
package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.test.core.app.ApplicationProvider;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class DocumentImportRepositoryTest {

    private DocumentImportRepository repo;

    @Before
    public void setUp() {
        repo = new DocumentImportRepository(ApplicationProvider.getApplicationContext());
    }

    @Test
    public void extractorFor_selectsByMimeType() {
        assertTrue(repo.extractorFor("text/plain", "book.txt") instanceof TxtFileRepository);
        assertTrue(repo.extractorFor("application/pdf", "book.pdf") instanceof PdfFileRepository);
        assertTrue(repo.extractorFor("application/epub+zip", "book.epub") instanceof EpubFileRepository);
        assertTrue(repo.extractorFor(
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "book.docx")
            instanceof DocxFileRepository);
    }

    @Test
    public void extractorFor_fallsBackToExtension_whenMimeGeneric() {
        assertTrue(repo.extractorFor("application/octet-stream", "book.epub") instanceof EpubFileRepository);
        assertTrue(repo.extractorFor(null, "BOOK.PDF") instanceof PdfFileRepository);
    }

    @Test
    public void extractorFor_unsupported_returnsNull() {
        assertNull(repo.extractorFor("application/x-mobipocket-ebook", "book.mobi"));
        assertNull(repo.extractorFor("application/msword", "book.doc"));
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --tests "*DocumentImportRepositoryTest" --console=plain`
Expected: FAIL — `DocumentImportRepository` does not exist.

- [ ] **Step 3: Create `DocumentImportRepository` with selection only**

Create `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/DocumentImportRepository.java`:

```java
package com.nimbusbg.audiobookcanvas.data.repository;

import android.app.Application;
import android.content.ContentResolver;

public class DocumentImportRepository
{
    private final ContentResolver contentResolver;
    private final TxtFileRepository txtRepository;
    private final PdfFileRepository pdfRepository;
    private final EpubFileRepository epubRepository;
    private final DocxFileRepository docxRepository;

    public DocumentImportRepository(Application application)
    {
        this.contentResolver = application.getApplicationContext().getContentResolver();
        this.txtRepository = new TxtFileRepository(application);
        this.pdfRepository = new PdfFileRepository(application);
        this.epubRepository = new EpubFileRepository(application);
        this.docxRepository = new DocxFileRepository(application);
    }

    public BaseDocumentRepository extractorFor(String mimeType, String fileName)
    {
        String mime = mimeType == null ? "" : mimeType.toLowerCase();
        String name = fileName == null ? "" : fileName.toLowerCase();

        if (mime.equals("text/plain") || name.endsWith(".txt"))
        {
            return txtRepository;
        }
        if (mime.equals("application/pdf") || name.endsWith(".pdf"))
        {
            return pdfRepository;
        }
        if (mime.equals("application/epub+zip") || name.endsWith(".epub"))
        {
            return epubRepository;
        }
        if (mime.equals("application/vnd.openxmlformats-officedocument.wordprocessingml.document")
                || name.endsWith(".docx"))
        {
            return docxRepository;
        }
        return null;
    }

    public boolean isSupported(String mimeType, String fileName)
    {
        return extractorFor(mimeType, fileName) != null;
    }
}
```

- [ ] **Step 4: Run the test to verify it passes**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --tests "*DocumentImportRepositoryTest" --console=plain`
Expected: PASS (3 tests).

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/DocumentImportRepository.java \
  app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/DocumentImportRepositoryTest.java
git commit -m "feat: add DocumentImportRepository extractor selection

Co-Authored-By: Claude Opus 4.8 (1M context) <noreply@anthropic.com>"
```

---

### Task 12: `DocumentImportRepository` — `extractText` delegation

**Files:**
- Modify: `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/DocumentImportRepository.java`

**Interfaces:**
- Produces: `void extractText(Uri uri, DocumentExtractionListener listener)` — resolves MIME + display name, picks the extractor, delegates; calls `OnExtractionError` for unsupported types.

> The selection it relies on is already unit-tested (Task 11); the `Uri`/`ContentResolver` plumbing is verified by compilation here and by the end-to-end manual check in Task 17.

- [ ] **Step 1: Add the imports**

In `DocumentImportRepository.java`, add to the imports:

```java
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import com.nimbusbg.audiobookcanvas.data.listeners.DocumentExtractionListener;
```

- [ ] **Step 2: Add `extractText` and `queryDisplayName`**

In `DocumentImportRepository.java`, add these methods after `isSupported(...)`:

```java
    public void extractText(Uri uri, DocumentExtractionListener listener)
    {
        String mimeType = contentResolver.getType(uri);
        String fileName = queryDisplayName(uri);
        BaseDocumentRepository extractor = extractorFor(mimeType, fileName);
        if (extractor == null)
        {
            listener.OnExtractionError(
                new ExtractionException("Unsupported file type: " + mimeType + " / " + fileName));
            return;
        }
        extractor.extractText(uri, listener);
    }

    private String queryDisplayName(Uri uri)
    {
        try (Cursor cursor = contentResolver.query(uri, null, null, null, null))
        {
            if (cursor != null && cursor.moveToFirst())
            {
                int index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (index >= 0)
                {
                    return cursor.getString(index);
                }
            }
        }
        catch (Exception ignored)
        {
            // Fall through to the last path segment.
        }
        return uri.getLastPathSegment();
    }
```

- [ ] **Step 3: Compile and re-run the router test**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:compileDebugJavaWithJavac :app:testDebugUnitTest --tests "*DocumentImportRepositoryTest" --console=plain`
Expected: BUILD SUCCESSFUL and the 3 selection tests still PASS.

- [ ] **Step 4: Commit**

```bash
git add app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/DocumentImportRepository.java
git commit -m "feat: add DocumentImportRepository.extractText Uri delegation

Co-Authored-By: Claude Opus 4.8 (1M context) <noreply@anthropic.com>"
```

---

### Task 13: Wire extraction into `TextChunkingViewModel` (sample step)

**Files:**
- Modify: `app/src/main/java/com/nimbusbg/audiobookcanvas/viewmodels/TextChunkingViewModel.java`

**Interfaces:**
- Consumes: `DocumentImportRepository.extractText`, `TextFileRepository.getTextStartSample(String, …)` (Task 3).
- Produces: `getTextFileLanguage()` now extracts text first (any supported format), stores it, and samples the String; DRM/error reset the one-shot guard.

- [ ] **Step 1: Add imports and fields**

In `TextChunkingViewModel.java`, add near the other imports:

```java
import com.nimbusbg.audiobookcanvas.data.repository.DocumentImportRepository;
import com.nimbusbg.audiobookcanvas.data.listeners.DocumentExtractionListener;
```

Add two fields after `private final TextFileRepository fileRepository;`:

```java
    private final DocumentImportRepository documentImportRepository;
    private String extractedText;
```

In the constructor, after `fileRepository = new TextFileRepository(application);`, add:

```java
        documentImportRepository = new DocumentImportRepository(application);
```

- [ ] **Step 2: Rewrite `getTextFileLanguage()`**

Replace the body of `getTextFileLanguage()` (the `chunkingStarted` guard through the end of the method) with:

```java
    public void getTextFileLanguage()
    {
        if (chunkingStarted)
        {
            return;
        }
        chunkingStarted = true;

        documentImportRepository.extractText(fileUri, new DocumentExtractionListener()
        {
            @Override
            public void OnTextExtracted(String text)
            {
                extractedText = text;
                fileRepository.getTextStartSample(extractedText, new FileSampleListener()
                {
                    @Override
                    public void OnSampleLoaded(String sample)
                    {
                        gptApiRepository.getTextLanguage(sample, "langSample", new ApiResponseListener()
                        {
                            @Override
                            public void OnResponse(@NonNull Call call, @NonNull Response response)
                            {
                                Log.d("TextChunkingViewModel", "OnResponse received for request: " + call.request().body().toString());
                                OnLanguageResponse(response);
                            }

                            @Override
                            public void OnError(@NonNull Call call, @NonNull IOException e)
                            {
                                OnLanguageError(e.getMessage());
                            }
                        });
                    }
                });
            }

            @Override
            public void OnDrmProtected()
            {
                chunkingStarted = false;
                Log.d("TextChunkingViewModel", "Selected file is DRM-protected and cannot be imported");
            }

            @Override
            public void OnExtractionError(Exception e)
            {
                chunkingStarted = false;
                Log.d("TextChunkingViewModel", "Text extraction failed: " + e.getMessage());
            }
        });
    }
```

- [ ] **Step 3: Compile to verify**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:compileDebugJavaWithJavac --console=plain`
Expected: BUILD SUCCESSFUL. (`OnLanguageResponse` still calls the `Uri` chunk overload — fixed next task — which is fine, that overload still exists.)

- [ ] **Step 4: Commit**

```bash
git add app/src/main/java/com/nimbusbg/audiobookcanvas/viewmodels/TextChunkingViewModel.java
git commit -m "feat: extract document text before language detection

Co-Authored-By: Claude Opus 4.8 (1M context) <noreply@anthropic.com>"
```

---

### Task 14: Switch `TextChunkingViewModel` chunking to the String overload

**Files:**
- Modify: `app/src/main/java/com/nimbusbg/audiobookcanvas/viewmodels/TextChunkingViewModel.java`

**Interfaces:**
- Consumes: `TextFileRepository.GetSanitisedChunks(String, …)` (Task 4) and the `extractedText` field (Task 13).

- [ ] **Step 1: Repoint the chunking call**

In `TextChunkingViewModel.OnLanguageResponse(...)`, change the chunking call from the `Uri` form to the extracted String:

```java
                        fileRepository.GetSanitisedChunks(extractedText, new FileOperationListener()
```

(Leave the rest of the anonymous `FileOperationListener` unchanged.)

- [ ] **Step 2: Compile to verify**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:compileDebugJavaWithJavac --console=plain`
Expected: BUILD SUCCESSFUL. `TextChunkingViewModel` no longer references either `Uri` overload.

- [ ] **Step 3: Commit**

```bash
git add app/src/main/java/com/nimbusbg/audiobookcanvas/viewmodels/TextChunkingViewModel.java
git commit -m "feat: chunk extracted text instead of re-reading the Uri

Co-Authored-By: Claude Opus 4.8 (1M context) <noreply@anthropic.com>"
```

---

### Task 15: Migrate `ProcessTextFileViewModel.chunkInputFile` to a String

**Files:**
- Modify: `app/src/main/java/com/nimbusbg/audiobookcanvas/viewmodels/ProcessTextFileViewModel.java:141-143`

**Interfaces:**
- Produces: `chunkInputFile(String fileContents, FileOperationListener listener)` (replaces the `Uri` form).

- [ ] **Step 1: Change the method signature**

In `ProcessTextFileViewModel.java`, replace `chunkInputFile` (lines 141–143):

```java
    public void chunkInputFile(String fileContents, FileOperationListener listener) {
        fileRepository.GetSanitisedChunks(fileContents, listener);
    }
```

- [ ] **Step 2: Check for callers that still pass a `Uri`**

Run: `grep -rn "chunkInputFile" app/src/main/java`
Expected: only the definition above. (At the time of writing this method has no in-app callers — chunking is driven by `TextChunkingViewModel`.) If `grep` reveals a caller passing a `Uri`, update it to obtain text via `DocumentImportRepository.extractText` first and pass the extracted String.

- [ ] **Step 3: Compile to verify**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:compileDebugJavaWithJavac --console=plain`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 4: Commit**

```bash
git add app/src/main/java/com/nimbusbg/audiobookcanvas/viewmodels/ProcessTextFileViewModel.java
git commit -m "refactor: chunkInputFile takes extracted text

Co-Authored-By: Claude Opus 4.8 (1M context) <noreply@anthropic.com>"
```

---

### Task 16: Broaden the file picker

**Files:**
- Modify: `app/src/main/java/com/nimbusbg/audiobookcanvas/views/NewProjectFragment.java`

**Interfaces:**
- Produces: the document picker now offers TXT/PDF/EPUB/DOCX.

- [ ] **Step 1: Advertise the supported MIME types in `createIntent`**

In `NewProjectFragment.java`, in `createIntent` (around lines 50–58), replace `intent.setType(input);` with:

```java
                        intent.setType("*/*");
                        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                                "text/plain",
                                "application/pdf",
                                "application/epub+zip",
                                "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                        });
```

- [ ] **Step 2: Update the launch argument**

In `NewProjectFragment.java`, change the launch call (around line 223) from:

```java
        getUriActivity.launch("text/*");
```

to:

```java
        getUriActivity.launch("*/*");
```

- [ ] **Step 3: Compile to verify**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:compileDebugJavaWithJavac --console=plain`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 4: Commit**

```bash
git add app/src/main/java/com/nimbusbg/audiobookcanvas/views/NewProjectFragment.java
git commit -m "feat: let the picker accept pdf/epub/docx in addition to txt

Co-Authored-By: Claude Opus 4.8 (1M context) <noreply@anthropic.com>"
```

---

### Task 17: Remove the dead `Uri` methods and finish

**Files:**
- Modify: `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/TextFileRepository.java` (delete the now-unused `Uri` overloads, file readers, field, and imports)

**Interfaces:**
- Produces: `TextFileRepository` reduced to format-agnostic text processing (String-based API only).

- [ ] **Step 1: Confirm no remaining callers of the `Uri` methods**

Run: `grep -rn "GetSanitisedChunks(.*Uri\|getTextStartSample(.*Uri\|GetSanitisedChunks(fileUri\|getTextStartSample(fileUri" app/src/main/java`
Also run: `grep -rn "\.GetSanitisedChunks(\|\.getTextStartSample(" app/src/main/java`
Expected: the only call sites pass a `String` (the migrations in Tasks 13–15). If any pass a `Uri`, stop and migrate them first.

- [ ] **Step 2: Delete the `Uri`-based public methods**

In `TextFileRepository.java`, delete the public `getTextStartSample(Uri uri, FileSampleListener listener)` method and the private `getTextStartSample(Uri uri, int sampleLength)` method, and the public `GetSanitisedChunks(Uri uri, FileOperationListener listener)` method. Keep the String overloads added in Tasks 3–4.

- [ ] **Step 3: Delete the unused file-reading helpers and field**

In `TextFileRepository.java`, delete the private `readFileContent(Uri uri)` and `readFile(Uri uri, Charset encoding)` methods. Delete the `contentResolver` field and its assignment in the constructor, leaving:

```java
    public TextFileRepository(Application application)
    {
        maxChunkSize = 2500;
    }
```

- [ ] **Step 4: Remove now-unused imports**

Run: `grep -n "ContentResolver\|android.net.Uri\|BufferedReader\|ByteArrayOutputStream\|InputStreamReader\|java.nio.charset.Charset\|java.io.InputStream" app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/TextFileRepository.java`
Remove each import line whose symbol no longer appears in the body. Keep `import android.app.Application;` (the constructor still takes it to preserve the repository signature).

- [ ] **Step 5: Full compile**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:compileDebugJavaWithJavac --console=plain`
Expected: BUILD SUCCESSFUL — all callers use the String API.

- [ ] **Step 6: Full unit-test suite**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --console=plain`
Expected: PASS — every extractor/chunking/router/util test plus the existing `ExampleUnitTest`.

- [ ] **Step 7: Commit**

```bash
git add app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/TextFileRepository.java
git commit -m "refactor: drop Uri-based TextFileRepository methods (String API only)

Co-Authored-By: Claude Opus 4.8 (1M context) <noreply@anthropic.com>"
```

---

## Manual verification (after Task 17)

On a device/emulator, exercise the new ingestion end-to-end:
1. New project → pick a **PDF** with a real text layer → chunks are produced and language is detected.
2. Repeat with a **DOCX**, an unprotected **EPUB**, and a **TXT**.
3. Pick a **DRM-protected EPUB** (`META-INF/encryption.xml`) or a **password-protected PDF** → it is refused (logcat shows the DRM refusal; no crash). A user-facing message is the presentation layer's concern, not this plan.
4. Pick a **scanned/image-only PDF** → the "no selectable text" path does not crash.

---

## Self-Review

**1. Spec coverage** — Per-format dedicated repositories matching existing style ✅ (Tasks 5/6/8/9, each `extends BaseDocumentRepository`). Router ✅ (Tasks 11–12). DRM detect-and-refuse, never strip ✅ (Tasks 7, 10). Central, un-duplicated chunking ✅ (Tasks 3–4 add String API; Task 17 removes the duplicate `Uri` path). Pipeline wiring + widened picker ✅ (Tasks 13–16). MOBI and legacy `.doc` deferred with a clear unsupported-format error ✅ (Task 11 returns null → Task 12 reports the error).

**2. Granularity & green-keeping** — 17 tasks, each one class/method + its test (or a single compile-verified wiring change). The String overloads are additive (Tasks 3–4) so the app keeps compiling; callers migrate individually (Tasks 13–16); the dead `Uri` code is removed only once every caller is migrated (Task 17). No task leaves the tree red.

**3. Placeholder scan** — No "TBD"/"handle edge cases"/"similar to". Every code step shows complete code; the conditional checks (Task 15 callers, Task 17 call-site/import removals) give exact `grep` commands and the exact remedy.

**4. Type consistency** — `extractFromStream(InputStream)` (throws `ExtractionException, DrmProtectedException`) is identical across `BaseDocumentRepository` and every subclass (Txt/Docx narrow to `ExtractionException` only, a legal subset). `DocumentExtractionListener` method names (`OnTextExtracted`/`OnDrmProtected`/`OnExtractionError`) are used identically in the base, the router, and `TextChunkingViewModel`. The String `getTextStartSample(String, FileSampleListener)` / `GetSanitisedChunks(String, FileOperationListener)` signatures match every migrated call site. `extractorFor(String, String)` returns `BaseDocumentRepository`, consumed by `extractText`. `chunkInputFile(String, FileOperationListener)` matches its (absent) callers per the Task 15 grep.

---

## Execution Handoff

Plan complete and saved to `docs/superpowers/plans/2026-06-23-multi-format-document-ingestion.md`. Two execution options:

**1. Subagent-Driven (recommended)** — I dispatch a fresh subagent per task, review between tasks, fast iteration.

**2. Inline Execution** — Execute tasks in this session using executing-plans, batch execution with checkpoints.

Which approach?
