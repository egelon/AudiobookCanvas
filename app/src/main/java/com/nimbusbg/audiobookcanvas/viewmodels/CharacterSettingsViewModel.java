package com.nimbusbg.audiobookcanvas.viewmodels;

import android.app.Application;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.nimbusbg.audiobookcanvas.data.listeners.ApiResponseListener;
import com.nimbusbg.audiobookcanvas.data.listeners.TtsInitListener;
import com.nimbusbg.audiobookcanvas.data.local.entities.StoryCharacter;
import com.nimbusbg.audiobookcanvas.data.local.relations.MetadataWithCharacters;
import com.nimbusbg.audiobookcanvas.data.repository.AudiobookRepository;
import com.nimbusbg.audiobookcanvas.data.repository.GptApiRepository;
import com.nimbusbg.audiobookcanvas.data.repository.MediaStorageRepository;
import com.nimbusbg.audiobookcanvas.data.repository.TtsRepository;
import com.nimbusbg.audiobookcanvas.util.VoicePreferences;
import com.nimbusbg.audiobookcanvas.util.VoicePreferences.VoiceMode;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

import okhttp3.Call;
import okhttp3.Response;

public class CharacterSettingsViewModel extends AndroidViewModel
{
    private final AudiobookRepository databaseRepository;
    private final TtsRepository ttsRepository;
    private int projectId;
    private String voiceSampleText;
    private GptApiRepository gptApiRepository;
    private MediaStorageRepository mediaStorageRepository;
    
    private LiveData<MetadataWithCharacters> metadataWithCharacters;
    // Non-zero when any scene is first-person: the Narrator's voice follows each
    // scene's POV character (dynamic redirect), so its picker locks in the UI.
    private final LiveData<Integer> povSceneCount;

    // Emits the absolute path of a freshly synthesized OpenAI voice sample so the
    // fragment can play it (OpenAI previews are files; on-device previews play
    // straight through the TTS engine and never post here).
    private final MutableLiveData<String> sampleReady = new MutableLiveData<>();

    public CharacterSettingsViewModel(@NonNull Application application, int projectId)
    {
        super(application);
        this.databaseRepository = new AudiobookRepository(application);
        this.ttsRepository = new TtsRepository(application);
        this.gptApiRepository = new GptApiRepository(application);
        this.mediaStorageRepository = new MediaStorageRepository(application);
        this.projectId = projectId;
        this.voiceSampleText = "This is how the chosen voice sounds";
    
        this.metadataWithCharacters = databaseRepository.getMetadataWithAllCharactersByProjectId(this.projectId);
        this.povSceneCount = com.nimbusbg.audiobookcanvas.data.local.AudiobookProjectDatabase
                .getInstance(application).sceneDao().countPovScenes(this.projectId);
    }

    /** Non-zero when any scene is first-person — the Narrator's voice picker locks. */
    public LiveData<Integer> getPovSceneCount()
    {
        return povSceneCount;
    }
    
    public String getVoiceSampleText()
    {
        return voiceSampleText;
    }
    
    public void playVoiceSampleForVoice(String voiceName)
    {
        ttsRepository.playVoiceSample(voiceName, voiceSampleText);
    }
    
    public void requestOnlineVoiceSampleText()
    {
        gptApiRepository.getSpeech(voiceSampleText, "alloy", "alloy_sample", new ApiResponseListener()
        {
            @Override
            public void OnResponse(@NonNull Call call, @NonNull Response response)
            {
                try
                {
                    String appDirectory = mediaStorageRepository.getAppDirectory().getAbsolutePath();
                    File sampleAudioFile = mediaStorageRepository.getAudioFile(appDirectory, "alloy_sample.wav");
                    
                    
                    InputStream is = response.body().byteStream();
                    FileOutputStream fos = new FileOutputStream(sampleAudioFile);
                    int read = 0;
                    byte[] buffer = new byte[32768];
                    while ((read = is.read(buffer)) > 0)
                    {
                        fos.write(buffer, 0, read);
                    }
    
                    fos.close();
                    is.close();
                }
                catch (IOException e)
                {
                    Log.e("Error", e.getMessage());
                }
            }
    
            @Override
            public void OnError(@NonNull Call call, @NonNull IOException e)
            {
                Log.e("Error", e.getMessage());
            }
        });
    }
    
    /**
     * @return the active voice mode (ON_DEVICE vs OPENAI) resolved from preferences.
     */
    public VoiceMode getVoiceMode()
    {
        return VoicePreferences.getVoiceMode(getApplication());
    }

    /**
     * @return the canonical OpenAI voice names (used to populate the spinner in OPENAI mode).
     */
    public List<String> getOpenAiVoices()
    {
        return VoicePreferences.OPENAI_VOICES;
    }

    /**
     * Voice-aware preview. In ON_DEVICE mode the sample is spoken through the
     * Android TTS engine. In OPENAI mode it is synthesized via OpenAI TTS, written
     * to a fresh temp file, and its path is posted to {@link #getSampleReady()} so
     * the fragment can play it back.
     *
     * @param voice the voice id to preview (built-in voice id, or an OpenAI voice name)
     */
    public void previewVoice(String voice)
    {
        if (getVoiceMode() == VoiceMode.ON_DEVICE)
        {
            ttsRepository.playVoiceSample(voice, voiceSampleText);
            return;
        }

        // OPENAI: synthesize, persist to a fresh temp .mp3, then notify the fragment.
        gptApiRepository.getSpeech(voiceSampleText, voice, "preview_" + voice, new ApiResponseListener()
        {
            @Override
            public void OnResponse(@NonNull Call call, @NonNull Response response)
            {
                try
                {
                    String appDirectory = mediaStorageRepository.getAppDirectory().getAbsolutePath();
                    // Always overwrite the same temp file so previews don't accumulate.
                    File sampleAudioFile = mediaStorageRepository.getAudioFile(appDirectory, "voice_sample.mp3");

                    InputStream is = response.body().byteStream();
                    FileOutputStream fos = new FileOutputStream(sampleAudioFile);
                    int read;
                    byte[] buffer = new byte[32768];
                    while ((read = is.read(buffer)) > 0)
                    {
                        fos.write(buffer, 0, read);
                    }

                    fos.close();
                    is.close();

                    sampleReady.postValue(sampleAudioFile.getAbsolutePath());
                }
                catch (IOException e)
                {
                    Log.e("Error", e.getMessage());
                }
            }

            @Override
            public void OnError(@NonNull Call call, @NonNull IOException e)
            {
                Log.e("Error", e.getMessage());
            }
        });
    }

    /**
     * @return emits the absolute path of a freshly synthesized OpenAI voice sample, ready to play.
     */
    public LiveData<String> getSampleReady()
    {
        return sampleReady;
    }

    public void waitForTTS(TtsInitListener listener)
    {
        String isoLanguageCode = metadataWithCharacters.getValue().audiobookData.getLanguage();
        ttsRepository.initTTS(isoLanguageCode, listener);
    }
    
    public LiveData<MetadataWithCharacters> getMetadataWithCharacters()
    {
        return metadataWithCharacters;
    }
    
    private String getVoiceByCharacterName(String charName)
    {
        for(StoryCharacter character : metadataWithCharacters.getValue().storyCharacters)
        {
            if(charName.equals(character.getName()))
            {
                return character.getVoice();
            }
        }
        return "en-us-x-tpd-network";
    }
    
    public void updateCharacterVoice(String selectedCharacterName, String newVoice)
    {
        databaseRepository.updateCharacterVoice(selectedCharacterName, newVoice, projectId);
    }
    
    public ArrayList<String> getExtendedEnglishVoices()
    {
        return ttsRepository.getExtendedLocaleVoiceNames();
    }
    
    public void destroyTTS()
    {
        ttsRepository.destroyTTS();
    }

    @Override
    protected void onCleared()
    {
        super.onCleared();
        // This ViewModel is scoped to the nav graph and survives rotation, so the
        // TTS engine must be released here (genuine teardown) rather than from the
        // fragment's onDestroyView, which runs on every configuration change.
        ttsRepository.destroyTTS();
    }
}
