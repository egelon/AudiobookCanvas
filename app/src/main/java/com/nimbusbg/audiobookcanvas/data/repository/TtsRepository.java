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
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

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
        String utteranceId = "utterance_" + fileName;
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
                    // A failed synthesis can leave a partial file behind; the per-line
                    // clips are a persistent cache keyed on existence, so a leftover stub
                    // would be treated as valid audio and never regenerated. NOTE: the
                    // progress listener is ENGINE-GLOBAL (each speakCharacterLine call
                    // replaces it), so this callback can fire for any in-flight utterance —
                    // resolve the file from the callback's own utteranceId, never from the
                    // enclosing call's captured file.
                    if (s != null && s.startsWith("utterance_"))
                    {
                        File failedFile = getAudioFile(folderName, s.substring("utterance_".length()));
                        if (failedFile != null && failedFile.isFile() && !failedFile.delete())
                        {
                            Log.w("TTS_REPOSITORY", "Could not delete partial utterance file " + failedFile);
                        }
                    }
                    listener.OnUtteranceError(s);
                }
            });
            TtsSingleton.getInstance(context).getTts().setVoice(characterVoice);
            TtsSingleton.getInstance(context).getTts().synthesizeToFile(characterLine, params, utteranceFile, utteranceId);
        }
        catch (NullPointerException ex)
        {
            Log.e("TTS_REPOSITORY", ex.getMessage());
            Log.e("TTS_REPOSITORY", "can't open audio file " + utteranceId);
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
        TtsSingleton.getInstance(context).getTts().setOnUtteranceProgressListener(new UtteranceProgressListener()
        {
            @Override
            public void onStart(String s)
            {
                Log.d("TTS_REPOSITORY", "playVoiceSample onStart: " + s);
            }
        
            @Override
            public void onDone(String s)
            {
                Log.d("TTS_REPOSITORY", "playVoiceSample onDone: " + s);
            }
        
            @Override
            public void onError(String s)
            {
                Log.d("TTS_REPOSITORY", "playVoiceSample onError: " + s);
            }
        });
        String utteranceId = "utterance_" + voiceName;
        TtsSingleton.getInstance(context).getTts().speak(voiceSampleText, TextToSpeech.QUEUE_FLUSH, new Bundle(), utteranceId);
    }
}
    