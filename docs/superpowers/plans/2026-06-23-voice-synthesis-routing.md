# Voice Synthesis Source Routing Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Replace the tangled, hardcoded TTS calls with a single routing seam that selects the synthesis source per the user's settings — on-device (free), OpenAI or ElevenLabs via the user's own key (free, BYO-key), or premium (backend, stubbed until the backend plan) — behind one uniform interface.

**Architecture:** A `VoiceSynthesizer` interface (`synthesize(text, voice, outputFile, listener)`) has four implementations wrapping the existing repositories; a `SynthesisRouter` reads the `useHighQualityVoices` / `network_voice_provider` preferences and the user tier, checks BYO-key availability, and returns the right synthesizer (falling back to on-device when a chosen network key is missing). `CharacterLinesViewModel` calls the router instead of the repositories directly, fixing the existing test scaffolding (the `for(i<2)` loop and random-voice bug) and a `processedUtterances` increment race.

**Tech Stack:** Java 11, Android; reuses the existing `TtsRepository`, `GptApiRepository`, `ElevenlabsApiRepository`, and (from the Encryption plan) `ApiKeyRepository`. JUnit4 for pure routing/util unit tests.

## Prerequisites (cross-workstream dependency)

Depends on the **Encryption & Key Management plan** (`2026-06-23-encryption-and-key-management.md`): the `SynthesisRouter` uses `com.nimbusbg.audiobookcanvas.data.repository.ApiKeyRepository` (`hasOpenAiKey()`, `getElevenLabsKey()`) to decide whether a BYO-key network provider is usable. Implement that plan first. (After it, `GptApiRepository`/`ElevenlabsApiRepository` already read their keys from `ApiKeyRepository`, so the network synthesizers need no key handling of their own.)

## Global Constraints

- `sourceCompatibility`/`targetCompatibility` = `JavaVersion.VERSION_11`; `minSdk 29`, `compileSdk 33`, `targetSdk 33`.
- Build JDK is the Android Studio JDK 21. Prefix Gradle commands with `JAVA_HOME='/f/Programs/Android Studio/jbr'`.
- Compile check: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:compileDebugJavaWithJavac --console=plain`
- Unit tests (JVM): `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --console=plain`
- Follow the existing style: repositories take `Application`; async results flow through `data/listeners` callback interfaces; no coroutines/RxJava.
- Existing preference keys are reused exactly: `useHighQualityVoices` (boolean; off = on-device), `network_voice_provider` (string; values `"openai"` / `"elevenlabs"`). The premium tier is read from a new boolean pref `is_premium` (default `false`), which the Backend/Billing plans will set.
- Base package: `com.nimbusbg.audiobookcanvas`. New synthesis classes live in `data/synthesis/`; the new listener lives in `data/listeners/`.
- Commit after every task; end commit messages with:
  `Co-Authored-By: Claude Opus 4.8 (1M context) <noreply@anthropic.com>`
- Work on a feature branch off `Elevenlabs_integration` (e.g. `feature/voice-synthesis-routing`).

**Out of scope (separate plans):** NER routing (free uses the user's OpenAI key — already true after the Encryption plan; premium NER via the backend belongs to the Backend plan); the real premium synthesizer (Backend plan replaces the stub created here); cross-provider voice catalogs (character voices are currently ElevenLabs-named; the OpenAI synthesizer maps unknown names to a default voice, noted inline).

---

### Task 1: Synthesis interface, listener, and a stream-copy util

**Files:**
- Create: `app/src/main/java/com/nimbusbg/audiobookcanvas/data/listeners/SynthesisListener.java`
- Create: `app/src/main/java/com/nimbusbg/audiobookcanvas/data/synthesis/VoiceSynthesizer.java`
- Create: `app/src/main/java/com/nimbusbg/audiobookcanvas/data/synthesis/StreamUtil.java`
- Test: `app/src/test/java/com/nimbusbg/audiobookcanvas/data/synthesis/StreamUtilTest.java`

**Interfaces:**
- Produces:
  - `interface SynthesisListener { void onSynthesisComplete(File outputFile); void onSynthesisError(Exception e); }`
  - `interface VoiceSynthesizer { void synthesize(String text, String voiceName, File outputFile, SynthesisListener listener); }`
  - `class StreamUtil { static void copyToFile(InputStream in, File out) throws IOException; }` (creates parent dirs)

- [ ] **Step 1: Write the failing test**

Create `app/src/test/java/com/nimbusbg/audiobookcanvas/data/synthesis/StreamUtilTest.java`:

```java
package com.nimbusbg.audiobookcanvas.data.synthesis;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.file.Files;
import java.security.SecureRandom;

public class StreamUtilTest {

    @Test
    public void copyToFile_writesAllBytesAndCreatesParentDirs() throws Exception {
        byte[] payload = new byte[5000];
        new SecureRandom().nextBytes(payload);

        File tmpRoot = Files.createTempDirectory("streamutil").toFile();
        File out = new File(new File(tmpRoot, "nested"), "audio.mp3");

        StreamUtil.copyToFile(new ByteArrayInputStream(payload), out);

        assertTrue(out.exists());
        assertArrayEquals(payload, Files.readAllBytes(out.toPath()));
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --tests "*StreamUtilTest" --console=plain`
Expected: FAIL — `StreamUtil` does not exist.

- [ ] **Step 3: Create `SynthesisListener`**

Create `app/src/main/java/com/nimbusbg/audiobookcanvas/data/listeners/SynthesisListener.java`:

```java
package com.nimbusbg.audiobookcanvas.data.listeners;

import java.io.File;

public interface SynthesisListener
{
    void onSynthesisComplete(File outputFile);
    void onSynthesisError(Exception e);
}
```

- [ ] **Step 4: Create `VoiceSynthesizer`**

Create `app/src/main/java/com/nimbusbg/audiobookcanvas/data/synthesis/VoiceSynthesizer.java`:

```java
package com.nimbusbg.audiobookcanvas.data.synthesis;

import com.nimbusbg.audiobookcanvas.data.listeners.SynthesisListener;

import java.io.File;

/**
 * One uniform way to turn a line of text into an audio file, regardless of the
 * underlying source (on-device TTS, a network provider via the user's key, or
 * the premium backend). Completion / failure is reported through SynthesisListener.
 */
public interface VoiceSynthesizer
{
    void synthesize(String text, String voiceName, File outputFile, SynthesisListener listener);
}
```

- [ ] **Step 5: Create `StreamUtil`**

Create `app/src/main/java/com/nimbusbg/audiobookcanvas/data/synthesis/StreamUtil.java`:

```java
package com.nimbusbg.audiobookcanvas.data.synthesis;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;

public final class StreamUtil
{
    private StreamUtil() { }

    /** Copies the whole stream to {@code out}, creating parent directories as needed. */
    public static void copyToFile(InputStream in, File out) throws IOException
    {
        File parent = out.getParentFile();
        if (parent != null && !parent.exists())
        {
            parent.mkdirs();
        }
        try (FileOutputStream fos = new FileOutputStream(out))
        {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) > 0)
            {
                fos.write(buffer, 0, read);
            }
        }
    }
}
```

- [ ] **Step 6: Run the test to verify it passes**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --tests "*StreamUtilTest" --console=plain`
Expected: PASS (1 test).

- [ ] **Step 7: Commit**

```bash
git add app/src/main/java/com/nimbusbg/audiobookcanvas/data/listeners/SynthesisListener.java \
  app/src/main/java/com/nimbusbg/audiobookcanvas/data/synthesis/VoiceSynthesizer.java \
  app/src/main/java/com/nimbusbg/audiobookcanvas/data/synthesis/StreamUtil.java \
  app/src/test/java/com/nimbusbg/audiobookcanvas/data/synthesis/StreamUtilTest.java
git commit -m "feat: add VoiceSynthesizer interface, SynthesisListener, StreamUtil

Co-Authored-By: Claude Opus 4.8 (1M context) <noreply@anthropic.com>"
```

---

### Task 2: On-device synthesizer (+ `TtsRepository.speakToFile`)

**Files:**
- Modify: `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/TtsRepository.java` (extract `speakToFile(... File ...)`; have `speakCharacterLine` delegate to it)
- Create: `app/src/main/java/com/nimbusbg/audiobookcanvas/data/synthesis/OnDeviceVoiceSynthesizer.java`

**Interfaces:**
- Consumes: `TtsRepository`, `TtsUtteranceListener` (`OnUtteranceStart/Done/Error(String)`), `SynthesisListener`, `VoiceSynthesizer`.
- Produces:
  - `TtsRepository.speakToFile(String characterLine, String voiceName, File outputFile, TtsUtteranceListener listener)` — same behavior as `speakCharacterLine` but to a direct `File`.
  - `class OnDeviceVoiceSynthesizer implements VoiceSynthesizer` with `OnDeviceVoiceSynthesizer(TtsRepository ttsRepository)`.

- [ ] **Step 1: Add `speakToFile` and delegate from `speakCharacterLine`**

In `TtsRepository.java`, replace the existing `speakCharacterLine(...)` method (currently lines 112–154) with the following two methods (the body moves into `speakToFile`; `speakCharacterLine` becomes a thin path-resolving delegate):

```java
    public void speakCharacterLine(String characterLine, String voiceName, String folderName, String fileName, TtsUtteranceListener listener)
    {
        File utteranceFile = getAudioFile(folderName, fileName);
        speakToFile(characterLine, voiceName, utteranceFile, listener);
    }

    public void speakToFile(String characterLine, String voiceName, File outputFile, TtsUtteranceListener listener)
    {
        if (outputFile == null)
        {
            listener.OnUtteranceError("output file could not be created");
            return;
        }
        String utteranceId = "utterance_" + outputFile.getName();
        try
        {
            Voice characterVoice = findVoiceByName(voiceName);
            Bundle params = new Bundle();

            TtsSingleton.getInstance(context).getTts().setSpeechRate(1.0f); // Normal speed
            TtsSingleton.getInstance(context).getTts().setPitch(1.0f); // Normal pitch

            TtsSingleton.getInstance(context).getTts().setOnUtteranceProgressListener(new UtteranceProgressListener()
            {
                @Override
                public void onStart(String s)
                {
                    listener.OnUtteranceStart(s);
                }

                @Override
                public void onDone(String s)
                {
                    listener.OnUtteranceDone(s);
                }

                @Override
                public void onError(String s)
                {
                    listener.OnUtteranceError(s);
                }
            });
            TtsSingleton.getInstance(context).getTts().setVoice(characterVoice);
            TtsSingleton.getInstance(context).getTts().synthesizeToFile(characterLine, params, outputFile, utteranceId);
        }
        catch (NullPointerException ex)
        {
            Log.e("TTS_REPOSITORY", ex.getMessage());
            Log.e("TTS_REPOSITORY", "can't open audio file " + utteranceId);
            listener.OnUtteranceError("can't open audio file " + utteranceId);
        }
    }
```

- [ ] **Step 2: Create `OnDeviceVoiceSynthesizer`**

Create `app/src/main/java/com/nimbusbg/audiobookcanvas/data/synthesis/OnDeviceVoiceSynthesizer.java`:

```java
package com.nimbusbg.audiobookcanvas.data.synthesis;

import com.nimbusbg.audiobookcanvas.data.listeners.SynthesisListener;
import com.nimbusbg.audiobookcanvas.data.listeners.TtsUtteranceListener;
import com.nimbusbg.audiobookcanvas.data.repository.TtsRepository;

import java.io.File;

/** Free-tier synthesizer using the device's built-in TextToSpeech engine. */
public class OnDeviceVoiceSynthesizer implements VoiceSynthesizer
{
    private final TtsRepository ttsRepository;

    public OnDeviceVoiceSynthesizer(TtsRepository ttsRepository)
    {
        this.ttsRepository = ttsRepository;
    }

    @Override
    public void synthesize(String text, String voiceName, File outputFile, SynthesisListener listener)
    {
        ttsRepository.speakToFile(text, voiceName, outputFile, new TtsUtteranceListener()
        {
            @Override
            public void OnUtteranceStart(String s) { }

            @Override
            public void OnUtteranceDone(String s)
            {
                listener.onSynthesisComplete(outputFile);
            }

            @Override
            public void OnUtteranceError(String s)
            {
                listener.onSynthesisError(new RuntimeException("On-device TTS error: " + s));
            }
        });
    }
}
```

- [ ] **Step 3: Compile to verify**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:compileDebugJavaWithJavac --console=plain`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 4: Commit**

```bash
git add app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/TtsRepository.java \
  app/src/main/java/com/nimbusbg/audiobookcanvas/data/synthesis/OnDeviceVoiceSynthesizer.java
git commit -m "feat: add OnDeviceVoiceSynthesizer and TtsRepository.speakToFile

Co-Authored-By: Claude Opus 4.8 (1M context) <noreply@anthropic.com>"
```

---

### Task 3: Network synthesizers (OpenAI + ElevenLabs, BYO-key)

**Files:**
- Create: `app/src/main/java/com/nimbusbg/audiobookcanvas/data/synthesis/NetworkVoiceSynthesizer.java`
- Create: `app/src/main/java/com/nimbusbg/audiobookcanvas/data/synthesis/OpenAiVoiceSynthesizer.java`
- Create: `app/src/main/java/com/nimbusbg/audiobookcanvas/data/synthesis/ElevenLabsVoiceSynthesizer.java`
- Test: `app/src/test/java/com/nimbusbg/audiobookcanvas/data/synthesis/OpenAiVoiceMappingTest.java`

**Interfaces:**
- Consumes: `GptApiRepository.getSpeech(String input, String voice, String tag, ApiResponseListener)`, `ElevenlabsApiRepository.getSpeech(String text, String voiceName, String filename, String outputFormat, ApiResponseListener)`, `ApiResponseListener`, `StreamUtil`, `VoiceSynthesizer`, `SynthesisListener`.
- Produces:
  - `abstract class NetworkVoiceSynthesizer implements VoiceSynthesizer` with `protected ApiResponseListener fileWritingListener(File outputFile, SynthesisListener listener)`.
  - `class OpenAiVoiceSynthesizer extends NetworkVoiceSynthesizer` (`OpenAiVoiceSynthesizer(Application)`, `static String mapToOpenAiVoice(String)`).
  - `class ElevenLabsVoiceSynthesizer extends NetworkVoiceSynthesizer` (`ElevenLabsVoiceSynthesizer(Application)`).

- [ ] **Step 1: Write the failing test**

Create `app/src/test/java/com/nimbusbg/audiobookcanvas/data/synthesis/OpenAiVoiceMappingTest.java`:

```java
package com.nimbusbg.audiobookcanvas.data.synthesis;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class OpenAiVoiceMappingTest {

    @Test
    public void knownOpenAiVoicesPassThrough() {
        assertEquals("alloy", OpenAiVoiceSynthesizer.mapToOpenAiVoice("alloy"));
        assertEquals("nova", OpenAiVoiceSynthesizer.mapToOpenAiVoice("nova"));
        assertEquals("shimmer", OpenAiVoiceSynthesizer.mapToOpenAiVoice("shimmer"));
    }

    @Test
    public void unknownOrElevenLabsNameFallsBackToDefault() {
        // Character voices are stored with ElevenLabs names like "Sarah"; OpenAI
        // does not accept those, so they map to a safe default.
        assertEquals("alloy", OpenAiVoiceSynthesizer.mapToOpenAiVoice("Sarah"));
        assertEquals("alloy", OpenAiVoiceSynthesizer.mapToOpenAiVoice(null));
        assertEquals("alloy", OpenAiVoiceSynthesizer.mapToOpenAiVoice(""));
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --tests "*OpenAiVoiceMappingTest" --console=plain`
Expected: FAIL — `OpenAiVoiceSynthesizer` does not exist.

- [ ] **Step 3: Create `NetworkVoiceSynthesizer`**

Create `app/src/main/java/com/nimbusbg/audiobookcanvas/data/synthesis/NetworkVoiceSynthesizer.java`:

```java
package com.nimbusbg.audiobookcanvas.data.synthesis;

import androidx.annotation.NonNull;

import com.nimbusbg.audiobookcanvas.data.listeners.ApiResponseListener;
import com.nimbusbg.audiobookcanvas.data.listeners.SynthesisListener;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;

import okhttp3.Call;
import okhttp3.Response;

/** Shared bridge: write a successful HTTP audio response to the output file. */
public abstract class NetworkVoiceSynthesizer implements VoiceSynthesizer
{
    protected ApiResponseListener fileWritingListener(File outputFile, SynthesisListener listener)
    {
        return new ApiResponseListener()
        {
            @Override
            public void OnResponse(@NonNull Call call, @NonNull Response response) throws IOException
            {
                if (!response.isSuccessful() || response.body() == null)
                {
                    listener.onSynthesisError(new IOException("TTS request failed: HTTP " + response.code()));
                    return;
                }
                try (InputStream is = response.body().byteStream())
                {
                    StreamUtil.copyToFile(is, outputFile);
                    listener.onSynthesisComplete(outputFile);
                }
                catch (IOException e)
                {
                    listener.onSynthesisError(e);
                }
            }

            @Override
            public void OnError(@NonNull Call call, @NonNull IOException e)
            {
                listener.onSynthesisError(e);
            }
        };
    }
}
```

- [ ] **Step 4: Create `OpenAiVoiceSynthesizer`**

Create `app/src/main/java/com/nimbusbg/audiobookcanvas/data/synthesis/OpenAiVoiceSynthesizer.java`:

```java
package com.nimbusbg.audiobookcanvas.data.synthesis;

import android.app.Application;

import com.nimbusbg.audiobookcanvas.data.listeners.SynthesisListener;
import com.nimbusbg.audiobookcanvas.data.repository.GptApiRepository;

import java.io.File;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/** Free-tier network synthesizer using the user's own OpenAI key. */
public class OpenAiVoiceSynthesizer extends NetworkVoiceSynthesizer
{
    private static final String DEFAULT_VOICE = "alloy";
    private static final Set<String> OPENAI_VOICES = new HashSet<>(Arrays.asList(
            "alloy", "echo", "fable", "onyx", "nova", "shimmer"));

    private final GptApiRepository gptApiRepository;

    public OpenAiVoiceSynthesizer(Application application)
    {
        this.gptApiRepository = new GptApiRepository(application);
    }

    @Override
    public void synthesize(String text, String voiceName, File outputFile, SynthesisListener listener)
    {
        gptApiRepository.getSpeech(text, mapToOpenAiVoice(voiceName), "tts_" + outputFile.getName(),
                fileWritingListener(outputFile, listener));
    }

    /** OpenAI accepts only its own voice names; map anything else to a safe default. */
    public static String mapToOpenAiVoice(String voiceName)
    {
        if (voiceName != null && OPENAI_VOICES.contains(voiceName))
        {
            return voiceName;
        }
        return DEFAULT_VOICE;
    }
}
```

- [ ] **Step 5: Create `ElevenLabsVoiceSynthesizer`**

Create `app/src/main/java/com/nimbusbg/audiobookcanvas/data/synthesis/ElevenLabsVoiceSynthesizer.java`:

```java
package com.nimbusbg.audiobookcanvas.data.synthesis;

import android.app.Application;

import com.nimbusbg.audiobookcanvas.data.listeners.SynthesisListener;
import com.nimbusbg.audiobookcanvas.data.repository.ElevenlabsApiRepository;

import java.io.File;

/** Free-tier network synthesizer using the user's own ElevenLabs key. */
public class ElevenLabsVoiceSynthesizer extends NetworkVoiceSynthesizer
{
    private static final String OUTPUT_FORMAT = "mp3_44100_128";

    private final ElevenlabsApiRepository elevenlabsApiRepository;

    public ElevenLabsVoiceSynthesizer(Application application)
    {
        this.elevenlabsApiRepository = new ElevenlabsApiRepository(application);
    }

    @Override
    public void synthesize(String text, String voiceName, File outputFile, SynthesisListener listener)
    {
        // ElevenlabsApiRepository maps the voice name to a voice id internally and
        // ignores the filename argument (we write the response ourselves).
        elevenlabsApiRepository.getSpeech(text, voiceName, outputFile.getName(), OUTPUT_FORMAT,
                fileWritingListener(outputFile, listener));
    }
}
```

- [ ] **Step 6: Run the test to verify it passes**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --tests "*OpenAiVoiceMappingTest" --console=plain`
Expected: PASS (2 tests).

- [ ] **Step 7: Commit**

```bash
git add app/src/main/java/com/nimbusbg/audiobookcanvas/data/synthesis/NetworkVoiceSynthesizer.java \
  app/src/main/java/com/nimbusbg/audiobookcanvas/data/synthesis/OpenAiVoiceSynthesizer.java \
  app/src/main/java/com/nimbusbg/audiobookcanvas/data/synthesis/ElevenLabsVoiceSynthesizer.java \
  app/src/test/java/com/nimbusbg/audiobookcanvas/data/synthesis/OpenAiVoiceMappingTest.java
git commit -m "feat: add OpenAI and ElevenLabs BYO-key voice synthesizers

Co-Authored-By: Claude Opus 4.8 (1M context) <noreply@anthropic.com>"
```

---

### Task 4: Premium stub + `SynthesisRouter`

**Files:**
- Create: `app/src/main/java/com/nimbusbg/audiobookcanvas/data/synthesis/PremiumVoiceSynthesizer.java`
- Create: `app/src/main/java/com/nimbusbg/audiobookcanvas/data/synthesis/SynthesisRouter.java`
- Test: `app/src/test/java/com/nimbusbg/audiobookcanvas/data/synthesis/SynthesisRouterTest.java`

**Interfaces:**
- Consumes: the four `VoiceSynthesizer` impls, `ApiKeyRepository` (`hasOpenAiKey()`, `getElevenLabsKey()`), `TtsRepository`, `androidx.preference.PreferenceManager`.
- Produces:
  - `class PremiumVoiceSynthesizer implements VoiceSynthesizer` — calls `onSynthesisError` with an "unavailable" message (the Backend plan replaces it).
  - `class SynthesisRouter`:
    - `enum Tier { FREE, PREMIUM }`, `enum Source { ON_DEVICE, OPENAI, ELEVENLABS, PREMIUM }`
    - `static Source selectSource(Tier tier, boolean useHighQualityVoices, String provider, boolean hasProviderKey)` (pure, testable)
    - `SynthesisRouter(Application application, TtsRepository ttsRepository)`
    - `VoiceSynthesizer select()` — reads prefs + tier + key availability and returns the synthesizer.

- [ ] **Step 1: Write the failing test**

Create `app/src/test/java/com/nimbusbg/audiobookcanvas/data/synthesis/SynthesisRouterTest.java`:

```java
package com.nimbusbg.audiobookcanvas.data.synthesis;

import static org.junit.Assert.assertEquals;

import com.nimbusbg.audiobookcanvas.data.synthesis.SynthesisRouter.Source;
import com.nimbusbg.audiobookcanvas.data.synthesis.SynthesisRouter.Tier;

import org.junit.Test;

public class SynthesisRouterTest {

    @Test
    public void premiumTierAlwaysSelectsPremium() {
        assertEquals(Source.PREMIUM, SynthesisRouter.selectSource(Tier.PREMIUM, false, "elevenlabs", false));
        assertEquals(Source.PREMIUM, SynthesisRouter.selectSource(Tier.PREMIUM, true, "openai", true));
    }

    @Test
    public void freeTierWithoutHighQualityUsesOnDevice() {
        assertEquals(Source.ON_DEVICE, SynthesisRouter.selectSource(Tier.FREE, false, "openai", true));
    }

    @Test
    public void freeTierHighQualityUsesSelectedProviderWhenKeyPresent() {
        assertEquals(Source.OPENAI, SynthesisRouter.selectSource(Tier.FREE, true, "openai", true));
        assertEquals(Source.ELEVENLABS, SynthesisRouter.selectSource(Tier.FREE, true, "elevenlabs", true));
    }

    @Test
    public void freeTierHighQualityFallsBackToOnDeviceWhenKeyMissing() {
        assertEquals(Source.ON_DEVICE, SynthesisRouter.selectSource(Tier.FREE, true, "openai", false));
        assertEquals(Source.ON_DEVICE, SynthesisRouter.selectSource(Tier.FREE, true, "elevenlabs", false));
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --tests "*SynthesisRouterTest" --console=plain`
Expected: FAIL — `SynthesisRouter` does not exist.

- [ ] **Step 3: Create `PremiumVoiceSynthesizer`**

Create `app/src/main/java/com/nimbusbg/audiobookcanvas/data/synthesis/PremiumVoiceSynthesizer.java`:

```java
package com.nimbusbg.audiobookcanvas.data.synthesis;

import com.nimbusbg.audiobookcanvas.data.listeners.SynthesisListener;

import java.io.File;

/**
 * Placeholder for the premium (backend credits) synthesizer. The Backend plan
 * replaces this with a real implementation that calls the metered backend.
 */
public class PremiumVoiceSynthesizer implements VoiceSynthesizer
{
    @Override
    public void synthesize(String text, String voiceName, File outputFile, SynthesisListener listener)
    {
        listener.onSynthesisError(
                new UnsupportedOperationException("Premium synthesis is not available yet"));
    }
}
```

- [ ] **Step 4: Create `SynthesisRouter`**

Create `app/src/main/java/com/nimbusbg/audiobookcanvas/data/synthesis/SynthesisRouter.java`:

```java
package com.nimbusbg.audiobookcanvas.data.synthesis;

import android.app.Application;
import android.content.SharedPreferences;

import androidx.preference.PreferenceManager;

import com.nimbusbg.audiobookcanvas.data.repository.ApiKeyRepository;
import com.nimbusbg.audiobookcanvas.data.repository.TtsRepository;

/**
 * Picks the voice synthesis source from user settings: on-device or a BYO-key
 * network provider on the free tier, or the premium backend. Falls back to
 * on-device if the chosen network provider has no API key configured.
 */
public class SynthesisRouter
{
    public enum Tier { FREE, PREMIUM }
    public enum Source { ON_DEVICE, OPENAI, ELEVENLABS, PREMIUM }

    private static final String PREF_PREMIUM = "is_premium";
    private static final String PREF_HIGH_QUALITY = "useHighQualityVoices";
    private static final String PREF_PROVIDER = "network_voice_provider";
    private static final String PROVIDER_OPENAI = "openai";
    private static final String PROVIDER_ELEVENLABS = "elevenlabs";

    private final SharedPreferences preferences;
    private final ApiKeyRepository apiKeyRepository;
    private final OnDeviceVoiceSynthesizer onDeviceSynthesizer;
    private final OpenAiVoiceSynthesizer openAiSynthesizer;
    private final ElevenLabsVoiceSynthesizer elevenLabsSynthesizer;
    private final PremiumVoiceSynthesizer premiumSynthesizer;

    public SynthesisRouter(Application application, TtsRepository ttsRepository)
    {
        this.preferences = PreferenceManager.getDefaultSharedPreferences(application.getApplicationContext());
        this.apiKeyRepository = new ApiKeyRepository(application);
        this.onDeviceSynthesizer = new OnDeviceVoiceSynthesizer(ttsRepository);
        this.openAiSynthesizer = new OpenAiVoiceSynthesizer(application);
        this.elevenLabsSynthesizer = new ElevenLabsVoiceSynthesizer(application);
        this.premiumSynthesizer = new PremiumVoiceSynthesizer();
    }

    /** Pure selection logic (no Android dependencies) so it can be unit-tested. */
    public static Source selectSource(Tier tier, boolean useHighQualityVoices, String provider, boolean hasProviderKey)
    {
        if (tier == Tier.PREMIUM)
        {
            return Source.PREMIUM;
        }
        if (!useHighQualityVoices)
        {
            return Source.ON_DEVICE;
        }
        if (!hasProviderKey)
        {
            return Source.ON_DEVICE;
        }
        if (PROVIDER_OPENAI.equals(provider))
        {
            return Source.OPENAI;
        }
        if (PROVIDER_ELEVENLABS.equals(provider))
        {
            return Source.ELEVENLABS;
        }
        return Source.ON_DEVICE;
    }

    public VoiceSynthesizer select()
    {
        Tier tier = preferences.getBoolean(PREF_PREMIUM, false) ? Tier.PREMIUM : Tier.FREE;
        boolean useHighQuality = preferences.getBoolean(PREF_HIGH_QUALITY, false);
        String provider = preferences.getString(PREF_PROVIDER, PROVIDER_ELEVENLABS);
        boolean hasProviderKey = PROVIDER_OPENAI.equals(provider)
                ? apiKeyRepository.hasOpenAiKey()
                : !apiKeyRepository.getElevenLabsKey().isEmpty();

        switch (selectSource(tier, useHighQuality, provider, hasProviderKey))
        {
            case PREMIUM:
                return premiumSynthesizer;
            case OPENAI:
                return openAiSynthesizer;
            case ELEVENLABS:
                return elevenLabsSynthesizer;
            case ON_DEVICE:
            default:
                return onDeviceSynthesizer;
        }
    }
}
```

- [ ] **Step 5: Run the test to verify it passes**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --tests "*SynthesisRouterTest" --console=plain`
Expected: PASS (4 tests).

- [ ] **Step 6: Commit**

```bash
git add app/src/main/java/com/nimbusbg/audiobookcanvas/data/synthesis/PremiumVoiceSynthesizer.java \
  app/src/main/java/com/nimbusbg/audiobookcanvas/data/synthesis/SynthesisRouter.java \
  app/src/test/java/com/nimbusbg/audiobookcanvas/data/synthesis/SynthesisRouterTest.java
git commit -m "feat: add SynthesisRouter and premium synthesizer stub

Co-Authored-By: Claude Opus 4.8 (1M context) <noreply@anthropic.com>"
```

---

### Task 5: Route `CharacterLinesViewModel` through the router

**Files:**
- Modify: `app/src/main/java/com/nimbusbg/audiobookcanvas/viewmodels/CharacterLinesViewModel.java` (add router + atomic counter; replace `recordCharacterLine`/`recordNetworkVoiceCharacterLine`; fix `recordAllCharacterLines`)

**Interfaces:**
- Consumes: `SynthesisRouter`, `SynthesisListener`.
- Produces: `recordCharacterLine(String folderName, CharacterLine characterLine, SynthesisListener listener)` (replaces the old two methods).

- [ ] **Step 1: Add imports and fields**

In `CharacterLinesViewModel.java`, add these imports with the others:

```java
import com.nimbusbg.audiobookcanvas.data.listeners.SynthesisListener;
import com.nimbusbg.audiobookcanvas.data.synthesis.SynthesisRouter;
import java.util.concurrent.atomic.AtomicInteger;
```

Add two fields next to the other repository fields (after `private ElevenlabsApiRepository elevenlabsApiRepository;`, line 48):

```java
    private final SynthesisRouter synthesisRouter;
    private final AtomicInteger processedCount = new AtomicInteger(0);
```

In the constructor, after `ttsRepository = new TtsRepository(application);` (line 73), add:

```java
        synthesisRouter = new SynthesisRouter(application, ttsRepository);
```

- [ ] **Step 2: Replace `recordAllCharacterLines` with the all-lines, race-safe version**

Replace `recordAllCharacterLines(...)` (currently lines 188–261) with:

```java
    public void recordAllCharacterLines(MixingProcessListener processingListener)
    {
        wavFilesStitched.postValue(false);
        // Starting a fresh generation run; re-arm the one-shot mixing guards.
        combineVoicesStarted = false;
        backgroundMusicStarted = false;

        processedCount.set(0);
        processedUtterances.postValue(0);

        List<CharacterLine> characterLines = currentTextBlockWithData.getValue().characterLines;
        String audiobookName = projectMetadata.getValue().project.getOutput_audiobook_path();
        numCharacterLines = characterLines.size();

        for (CharacterLine line : characterLines)
        {
            recordCharacterLine(audiobookName, line, new SynthesisListener()
            {
                @Override
                public void onSynthesisComplete(File outputFile)
                {
                    // Atomic so concurrent TTS/network callbacks don't lose increments;
                    // the fragment triggers stitching when this reaches numCharacterLines.
                    processedUtterances.postValue(processedCount.incrementAndGet());
                }

                @Override
                public void onSynthesisError(Exception e)
                {
                    Log.e("CharacterLinesViewModel", "Synthesis error: " + e.getMessage());
                    // Still advance the counter so a single failed line cannot stall the run.
                    processedUtterances.postValue(processedCount.incrementAndGet());
                }
            });
        }
    }
```

- [ ] **Step 3: Replace `recordCharacterLine` + `recordNetworkVoiceCharacterLine` with one router-based method**

Replace both `recordCharacterLine(...)` (lines 392–417) and `recordNetworkVoiceCharacterLine(...)` (lines 419–477) with this single method:

```java
    public void recordCharacterLine(String folderName, CharacterLine characterLine, SynthesisListener listener)
    {
        TextBlock currentTextBlock = currentTextBlockWithData.getValue().textBlock;
        String voiceName = getVoiceByCharacterName(characterLine.getCharacterName());
        String fileName = currentTextBlock.getLineAudioPath(characterLine.getStartIndex());
        File outputFolder = new File(getApplication().getExternalFilesDir(null), folderName);
        File outputFile = new File(outputFolder, fileName);

        synthesisRouter.select().synthesize(characterLine.getLine(), voiceName, outputFile, listener);
    }
```

- [ ] **Step 4: Remove now-unused imports**

Several imports become unused after deleting the inline network-writing and random-voice code. Check each and remove only those with no remaining usage in the file:

Run: `grep -n "Random\|ApiResponseListener\|TtsUtteranceListener\|InputStream\|FileOutputStream\|okhttp3" app/src/main/java/com/nimbusbg/audiobookcanvas/viewmodels/CharacterLinesViewModel.java`

Expected after this task: `Random`, `ApiResponseListener`, `TtsUtteranceListener`, `InputStream`, `FileOutputStream`, `okhttp3.Call`, `okhttp3.Response` are no longer referenced (they were only used by the deleted methods). Remove each import line whose symbol no longer appears in the body. Keep `java.io.File` (still used) and `java.io.IOException` only if still referenced elsewhere in the file.

- [ ] **Step 5: Compile the app**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:compileDebugJavaWithJavac --console=plain`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 6: Run the full unit-test suite**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --console=plain`
Expected: PASS — `StreamUtilTest`, `OpenAiVoiceMappingTest`, `SynthesisRouterTest`, plus all prior suites and the existing `ExampleUnitTest`.

- [ ] **Step 7: Commit**

```bash
git add app/src/main/java/com/nimbusbg/audiobookcanvas/viewmodels/CharacterLinesViewModel.java
git commit -m "refactor: route CharacterLinesViewModel synthesis through SynthesisRouter

Co-Authored-By: Claude Opus 4.8 (1M context) <noreply@anthropic.com>"
```

---

## Manual verification (after Task 5)

On a device/emulator, generate audio for a text block under each setting:
1. **Settings → High-quality voices OFF** → generation uses on-device TTS (no network, no key needed); all character lines render and the block stitches/mixes to completion.
2. **High-quality voices ON, provider = ElevenLabs, with an ElevenLabs key set** → lines render via ElevenLabs.
3. **High-quality voices ON, provider = OpenAI, with an OpenAI key set** → lines render via OpenAI (mapped to a default OpenAI voice).
4. **High-quality voices ON but the chosen provider's key is blank** → generation falls back to on-device TTS (no crash, no failed network calls).
5. Confirm **all** character lines are processed (not just two) and the progress bar reaches 100%, then stitching + background music run — verifying the `numCharacterLines`/`processedUtterances` accounting.

---

## Self-Review

**1. Spec coverage** — One uniform synthesis interface ✅ (`VoiceSynthesizer`, Task 1). On-device source ✅ (Task 2). BYO-key OpenAI + ElevenLabs sources ✅ (Task 3). Premium source represented as a clearly-stubbed extension point for the Backend plan ✅ (Task 4 `PremiumVoiceSynthesizer`). Settings-driven routing with BYO-key fallback ✅ (Task 4 `SynthesisRouter`, reusing the existing `useHighQualityVoices`/`network_voice_provider` prefs). Call sites refactored, plus the `for(i<2)` test loop, the random-voice bug, and the `processedUtterances` increment race all fixed ✅ (Task 5). NER routing and the real premium synthesizer are explicitly deferred to the Backend plan.

**2. Placeholder scan** — No "TBD"/"handle errors"/"similar to". Every step has complete code, exact commands, expected output. Import cleanup (Task 5 Step 4) gives the exact `grep` and a precise rule ("remove each import line whose symbol no longer appears"). The premium stub is a real, compiling implementation that fails loudly, not a placeholder comment.

**3. Type consistency** — `VoiceSynthesizer.synthesize(String,String,File,SynthesisListener)` is identical across the interface, all four impls, and the `CharacterLinesViewModel` call. `SynthesisListener.onSynthesisComplete(File)`/`onSynthesisError(Exception)` match every producer/consumer. `SynthesisRouter.selectSource(Tier,boolean,String,boolean)` and `select()` match the test and the ViewModel. `TtsRepository.speakToFile(String,String,File,TtsUtteranceListener)` matches `OnDeviceVoiceSynthesizer`. The repository method signatures called (`GptApiRepository.getSpeech(String,String,String,ApiResponseListener)`, `ElevenlabsApiRepository.getSpeech(String,String,String,String,ApiResponseListener)`) match the codebase. `ApiKeyRepository.hasOpenAiKey()`/`getElevenLabsKey()` match the Encryption plan's produced API. Preference keys/values (`useHighQualityVoices`, `network_voice_provider` → `"openai"`/`"elevenlabs"`) match `root_preferences.xml`/`arrays.xml`.

---

## Execution Handoff

Plan complete and saved to `docs/superpowers/plans/2026-06-23-voice-synthesis-routing.md`. Two execution options:

**1. Subagent-Driven (recommended)** — I dispatch a fresh subagent per task, review between tasks, fast iteration.

**2. Inline Execution** — Execute tasks in this session using executing-plans, batch execution with checkpoints.

Which approach?
