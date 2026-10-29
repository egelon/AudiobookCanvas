package com.nimbusbg.audiobookcanvas.data.repository;

import android.app.Application;
import android.content.Context;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import android.util.Log;

import com.nimbusbg.audiobookcanvas.data.listeners.TtsInitListener;
import com.nimbusbg.audiobookcanvas.data.listeners.TtsUtteranceListener;
import com.nimbusbg.audiobookcanvas.data.singletons.TtsSingleton;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

public class TtsRepository
{
    Context context;
    List<Voice> allVoicesForLocale;
    
    public static final ExecutorService ttsOperationExecutor = Executors.newFixedThreadPool(1);
    
    public TtsRepository(Application application)
    {
        this.context = application.getApplicationContext();
    }
    
    public void initTTS(String isoLanguageCode, TtsInitListener listener)
    {
        TtsSingleton.getInstance(context).initTTS(new TtsInitListener()
        {
            @Override
            public void OnInitSuccess()
            {
                Locale bookLocale = toLocale(isoLanguageCode);

                allVoicesForLocale = TtsSingleton.getInstance(context).getVoicesForLocale(bookLocale, Voice.QUALITY_HIGH, false);
                listener.OnInitSuccess();
            }
        
            @Override
            public void OnInitFailure()
            {
                allVoicesForLocale = new ArrayList<>();
                listener.OnInitFailure();
            }
        });
    }
    
    /**
     * Parses a stored book language into a Locale. Accepts the detector's {@code xx_YY},
     * a BCP-47 tag ({@code xx-YY}) and a bare language ({@code xx}) — projects whose
     * detection never ran still carry the creation default.
     */
    static Locale toLocale(String isoLanguageCode)
    {
        return Locale.forLanguageTag(isoLanguageCode.replace('_', '-'));
    }

    public ArrayList<String> getExtendedLocaleVoiceNames()
    {
        ArrayList<String> voiceNames = new ArrayList<String>();
        for (Voice voice : allVoicesForLocale)
        {
            voiceNames.add(voice.getName());
        }
        return voiceNames;
    }
    
    public String getRandomVoiceName()
    {
        // Create a Random object
        Random rand = new Random();
    
        // Generate a random index within the bounds of the list
        int randomIndex = rand.nextInt(allVoicesForLocale.size());
    
        // Return the element at the random index
        return allVoicesForLocale.get(randomIndex).getName();
    }
    
    private Voice findVoiceByName(String desiredVoiceName)
    {
        for (Voice voice : allVoicesForLocale)
        {
            if (desiredVoiceName.equals(voice.getName()))
            {
                return voice;
            }
        }
        return null; // Voice not found
    }
    
    public void destroyTTS()
    {
        if(TtsSingleton.getInstance(context).isTtsInitialised())
        {
            TtsSingleton.getInstance(context).getTts().stop();
            TtsSingleton.getInstance(context).getTts().shutdown();
        }
    }
    
    private File getAudioFile(String folderName, String fileName)
    {
        File exportFolder = new File(context.getExternalFilesDir(null), folderName);
        if (!exportFolder.exists() && !exportFolder.mkdirs())
        {
            Log.v("TTS_REPOSITORY", "Couldn't find or create export folder " + exportFolder);
            return null;
        }
        return new File(exportFolder, fileName);
    }
    
    public void speakCharacterLine(String characterLine, String voiceName, String folderName, String fileName, TtsUtteranceListener listener)
    {
        // Unique per request: two scenes can share a content-addressed clip name, and a
        // shared id would let one request's callbacks swallow the other's.
        String utteranceId = "utterance_" + UTTERANCE_SEQ.incrementAndGet() + "_" + fileName;
        try
        {
            File utteranceFile = getAudioFile(folderName, fileName);
            Voice characterVoice = findVoiceByName(voiceName);
            if (characterVoice == null)
            {
                // Stored voice isn't a valid built-in voice for the book's locale (e.g. a leftover
                // OpenAI voice name). Fall back to the first available voice rather than crashing.
                if (allVoicesForLocale != null && !allVoicesForLocale.isEmpty())
                {
                    characterVoice = allVoicesForLocale.get(0);
                }
                else
                {
                    Log.w("TTS_REPOSITORY", "No voice found for '" + voiceName + "' and no locale voices available; proceeding with engine default.");
                }
            }
            Bundle params = new Bundle();
    
            // Set desired speech rate and pitch
            TtsSingleton.getInstance(context).getTts().setSpeechRate(1.0f); // Normal speed
            TtsSingleton.getInstance(context).getTts().setPitch(1.0f); // Normal pitch
    
            // The engine has ONE progress listener; route this utterance's callbacks to
            // its own listener by id so concurrent scene jobs never receive each other's.
            registerUtterance(utteranceId, listener, utteranceFile);
            TtsSingleton.getInstance(context).getTts().setVoice(characterVoice);
            int queued = TtsSingleton.getInstance(context).getTts().synthesizeToFile(characterLine, params, utteranceFile, utteranceId);
            if (queued != TextToSpeech.SUCCESS)
            {
                // Never queued, so the engine will never call back — fail it now.
                failUnqueued(utteranceId, "synthesizeToFile returned " + queued);
            }
        }
        catch (NullPointerException ex)
        {
            Log.e("TTS_REPOSITORY", ex.getMessage());
            Log.e("TTS_REPOSITORY", "can't open audio file " + utteranceId);
            if (pendingUtterances.containsKey(utteranceId))
            {
                failUnqueued(utteranceId, "exception while queueing");
            }
            else
            {
                listener.OnUtteranceError(utteranceId);
            }
        }
    }
    
    /** A pending utterance: who to notify, and the clip to clean up if it fails. */
    private static final class PendingUtterance
    {
        final TtsUtteranceListener listener;
        final File file;

        PendingUtterance(TtsUtteranceListener listener, File file)
        {
            this.listener = listener;
            this.file = file;
        }
    }

    /**
     * Listeners by utterance id. The engine is a process-wide singleton with ONE
     * progress listener, so it must be this router — replacing it per call would hand
     * every in-flight utterance's callbacks to whichever caller registered last.
     */
    private static final Map<String, PendingUtterance> pendingUtterances = new ConcurrentHashMap<>();
    private static final AtomicLong UTTERANCE_SEQ = new AtomicLong();

    private static final UtteranceProgressListener ROUTER = new UtteranceProgressListener()
    {
        @Override
        public void onStart(String id)
        {
            PendingUtterance pending = pendingUtterances.get(id);
            if (pending != null)
            {
                pending.listener.OnUtteranceStart(id);
            }
        }

        @Override
        public void onDone(String id)
        {
            PendingUtterance pending = pendingUtterances.remove(id);
            if (pending != null)
            {
                pending.listener.OnUtteranceDone(id);
            }
        }

        @Override
        public void onError(String id)
        {
            PendingUtterance pending = pendingUtterances.remove(id);
            if (pending == null)
            {
                return;
            }
            // A failed synthesis can leave a partial file behind; the per-line clips
            // are a persistent cache keyed on existence, so never leave a stub.
            deletePartial(pending.file);
            pending.listener.OnUtteranceError(id);
        }

        @Override
        public void onStop(String id, boolean interrupted)
        {
            PendingUtterance pending = pendingUtterances.remove(id);
            if (pending == null)
            {
                return;
            }
            deletePartial(pending.file);
            pending.listener.OnUtteranceStopped(id);
        }
    };

    private void registerUtterance(String utteranceId, TtsUtteranceListener listener, File file)
    {
        pendingUtterances.put(utteranceId, new PendingUtterance(listener, file));
        // Idempotent: always the same router instance.
        TtsSingleton.getInstance(context).getTts().setOnUtteranceProgressListener(ROUTER);
    }

    private static void failUnqueued(String utteranceId, String reason)
    {
        PendingUtterance pending = pendingUtterances.remove(utteranceId);
        if (pending != null)
        {
            Log.e("TTS_REPOSITORY", "utterance " + utteranceId + " not queued: " + reason);
            pending.listener.OnUtteranceError(utteranceId);
        }
    }

    private static void deletePartial(File file)
    {
        if (file != null && file.isFile() && !file.delete())
        {
            Log.w("TTS_REPOSITORY", "Could not delete partial utterance file " + file);
        }
    }

    public void playVoiceSample(String voiceName, String voiceSampleText)
    {
        // Set desired speech rate and pitch
        TtsSingleton.getInstance(context).getTts().setSpeechRate(1.0f); // Normal speed
        TtsSingleton.getInstance(context).getTts().setPitch(1.0f); // Normal pitch
        Voice sampleVoice = findVoiceByName(voiceName);
        if (sampleVoice == null)
        {
            // Unknown voice (e.g. a leftover OpenAI voice name) — fall back to the first available
            // voice so previews never crash.
            if (allVoicesForLocale != null && !allVoicesForLocale.isEmpty())
            {
                sampleVoice = allVoicesForLocale.get(0);
            }
            else
            {
                Log.w("TTS_REPOSITORY", "No voice found for '" + voiceName + "' and no locale voices available; proceeding with engine default.");
            }
        }
        if (sampleVoice != null)
        {
            TtsSingleton.getInstance(context).getTts().setVoice(sampleVoice);
        }
        String utteranceId = "sample_" + voiceName;
        registerUtterance(utteranceId, new TtsUtteranceListener()
        {
            @Override
            public void OnUtteranceStart(String s)
            {
                Log.d("TTS_REPOSITORY", "playVoiceSample onStart: " + s);
            }

            @Override
            public void OnUtteranceDone(String s)
            {
                Log.d("TTS_REPOSITORY", "playVoiceSample onDone: " + s);
            }

            @Override
            public void OnUtteranceError(String s)
            {
                Log.d("TTS_REPOSITORY", "playVoiceSample onError: " + s);
            }
        }, null);
        // QUEUE_FLUSH drops any queued scene lines; the router reports those as
        // stopped, so their scene job refuses to bake a page with holes.
        TtsSingleton.getInstance(context).getTts().speak(voiceSampleText, TextToSpeech.QUEUE_FLUSH, new Bundle(), utteranceId);
    }
}
    