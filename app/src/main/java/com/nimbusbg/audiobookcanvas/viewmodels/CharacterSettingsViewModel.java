package com.nimbusbg.audiobookcanvas.viewmodels;

import android.app.Application;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.nimbusbg.audiobookcanvas.R;
import com.nimbusbg.audiobookcanvas.data.listeners.ApiResponseListener;
import com.nimbusbg.audiobookcanvas.data.listeners.CloudTtsListener;
import com.nimbusbg.audiobookcanvas.data.listeners.TtsInitListener;
import com.nimbusbg.audiobookcanvas.data.local.entities.StoryCharacter;
import com.nimbusbg.audiobookcanvas.data.local.relations.MetadataWithCharacters;
import com.nimbusbg.audiobookcanvas.data.repository.AudiobookRepository;
import com.nimbusbg.audiobookcanvas.data.repository.ElevenLabsTtsRepository;
import com.nimbusbg.audiobookcanvas.data.listeners.TtsUtteranceListener;
import com.nimbusbg.audiobookcanvas.data.repository.GptApiRepository;
import com.nimbusbg.audiobookcanvas.data.repository.LocalTtsRepository;
import com.nimbusbg.audiobookcanvas.data.repository.MediaStorageRepository;
import com.nimbusbg.audiobookcanvas.data.repository.PremiumFailure;
import com.nimbusbg.audiobookcanvas.data.repository.SonioxTtsRepository;
import com.nimbusbg.audiobookcanvas.data.repository.TtsRepository;
import com.nimbusbg.audiobookcanvas.data.repository.KittenTtsRepository;
import com.nimbusbg.audiobookcanvas.data.repository.BgTtsRepository;
import com.nimbusbg.audiobookcanvas.util.BgTtsVoices;
import com.nimbusbg.audiobookcanvas.util.TranslationPreferences;
import com.nimbusbg.audiobookcanvas.util.ElevenLabsVoices;
import com.nimbusbg.audiobookcanvas.util.KittenVoices;
import com.nimbusbg.audiobookcanvas.util.SonioxVoices;
import com.nimbusbg.audiobookcanvas.util.SupertonicVoices;
import com.nimbusbg.audiobookcanvas.util.VoicePreferences;
import com.nimbusbg.audiobookcanvas.util.VoicePreferences.VoiceMode;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import okhttp3.Call;
import okhttp3.Response;

public class CharacterSettingsViewModel extends AndroidViewModel
{
    private final AudiobookRepository databaseRepository;
    private final TtsRepository ttsRepository;
    private final LocalTtsRepository localTtsRepository;
    private final KittenTtsRepository kittenTtsRepository;
    private final BgTtsRepository bgTtsRepository;
    private final SonioxTtsRepository sonioxTtsRepository;
    private final ElevenLabsTtsRepository elevenLabsTtsRepository;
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
    // A string resource to toast when a Kitten preview can't play (null = nothing pending;
    // the fragment clears it after showing so a re-observe doesn't repeat it).
    private final MutableLiveData<Integer> previewError = new MutableLiveData<>();
    // Off-main-thread readiness probe for Kitten previews (it reads files).
    private final ExecutorService previewExecutor = Executors.newSingleThreadExecutor();

    public CharacterSettingsViewModel(@NonNull Application application, int projectId)
    {
        super(application);
        this.databaseRepository = new AudiobookRepository(application);
        this.ttsRepository = new TtsRepository(application);
        this.localTtsRepository = new LocalTtsRepository(application);
        this.kittenTtsRepository = new KittenTtsRepository(application);
        this.bgTtsRepository = new BgTtsRepository(application);
        this.sonioxTtsRepository = new SonioxTtsRepository(application);
        this.elevenLabsTtsRepository = new ElevenLabsTtsRepository(application);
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
     * @return the engine whose voices this book is spoken with: the Settings choice, except that an
     *         on-device model choice speaks Bulgarian with the Bulgarian model while "Use a dedicated
     *         Bulgarian voice model" is on and the model is installed
     *         ({@link VoicePreferences#forSpeech}; the scene job's rule agrees). The speech language is
     *         the translation target while translation is on, else the book's. Reads a few file sizes.
     */
    public VoiceMode getVoiceMode()
    {
        VoiceMode preferred = VoicePreferences.getVoiceMode(getApplication());
        String speechLang = speechLanguage();
        boolean bgReady = VoicePreferences.prefersBulgarianModel(getApplication(), preferred, speechLang)
                && bgTtsRepository.isReady(speechLang);
        return VoicePreferences.forSpeech(preferred, speechLang, bgReady);
    }

    /** The language lines are spoken in: the translation target while translation is on, else the book's. */
    private String speechLanguage()
    {
        if (TranslationPreferences.isTranslateEnabled(getApplication()))
        {
            return TranslationPreferences.getTargetLanguage(getApplication());
        }
        MetadataWithCharacters metadata = metadataWithCharacters != null ? metadataWithCharacters.getValue() : null;
        return metadata != null && metadata.audiobookData != null ? metadata.audiobookData.getLanguage() : null;
    }

    /** @return the Bulgarian model's voice ids (spinner contents in BG_NEURAL mode). */
    public List<String> getBgVoices()
    {
        return BgTtsVoices.ALL_VOICES;
    }

    /** @return the Supertonic voice ids (used to populate the spinner in LOCAL_NEURAL mode). */
    public List<String> getSupertonicVoices()
    {
        return SupertonicVoices.ALL_VOICES;
    }

    /** @return the Kitten voice ids (spinner contents in KITTEN mode; the voices are English). */
    public List<String> getKittenVoices()
    {
        return KittenVoices.ALL_VOICES;
    }

    /** @return the Soniox voice ids (spinner contents in SONIOX mode). */
    public List<String> getSonioxVoices()
    {
        return SonioxVoices.ALL_VOICES;
    }

    /** @return the ElevenLabs voice ids (spinner contents in ELEVENLABS mode). */
    public List<String> getElevenLabsVoices()
    {
        return ElevenLabsVoices.ALL_VOICES;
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
        VoiceMode mode = getVoiceMode();
        if (mode == VoiceMode.ON_DEVICE)
        {
            ttsRepository.playVoiceSample(voice, voiceSampleText);
            return;
        }
        if (mode == VoiceMode.BG_NEURAL)
        {
            previewBgVoice(voice);
            return;
        }
        if (mode == VoiceMode.LOCAL_NEURAL)
        {
            previewLocalVoice(voice);
            return;
        }

        if (mode == VoiceMode.KITTEN)
        {
            previewKittenVoice(voice);
            return;
        }

        if (mode == VoiceMode.SONIOX)
        {
            previewPremiumVoice(VoiceMode.SONIOX, voice, sonioxTtsRepository::synthesize);
            return;
        }

        if (mode == VoiceMode.ELEVENLABS)
        {
            previewPremiumVoice(VoiceMode.ELEVENLABS, voice, elevenLabsTtsRepository::synthesize);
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
     * Supertonic preview: synthesized on the shared engine thread into one reused WAV, then
     * posted to {@link #getSampleReady()}. Speaks Bulgarian for Bulgarian books, else English.
     * A missing model is a no-op (Settings offers the download).
     */
    private void previewLocalVoice(String voice)
    {
        MetadataWithCharacters metadata = metadataWithCharacters.getValue();
        String bookLang = metadata != null && metadata.audiobookData != null
                ? metadata.audiobookData.getLanguage() : null;
        boolean bulgarian = "bg".equals(SupertonicVoices.langFor(bookLang));
        String lang = bulgarian ? "bg_BG" : "en_US";
        String text = bulgarian ? "Ето как звучи избраният глас." : voiceSampleText;
        if (!localTtsRepository.isReady(lang))
        {
            Log.w("CharacterSettingsVM", "Supertonic model not installed — no preview");
            return;
        }
        File sample = mediaStorageRepository.getAudioFile(
                mediaStorageRepository.getAppDirectory().getAbsolutePath(), "voice_sample.wav");
        localTtsRepository.synthesizeToFile(text, voice, lang, sample, new TtsUtteranceListener()
        {
            @Override
            public void OnUtteranceStart(String s)
            {
            }

            @Override
            public void OnUtteranceDone(String s)
            {
                sampleReady.postValue(sample.getAbsolutePath());
            }

            @Override
            public void OnUtteranceError(String s)
            {
                Log.e("CharacterSettingsVM", "Supertonic preview failed for " + voice);
            }
        });
    }

    /**
     * Bulgarian-model preview: a fixed Bulgarian sentence on the engine's own thread into one reused WAV,
     * then posted to {@link #getSampleReady()}. Only reached while the model is ready ({@link #getVoiceMode}).
     */
    private void previewBgVoice(String voice)
    {
        File sample = mediaStorageRepository.getAudioFile(
                mediaStorageRepository.getAppDirectory().getAbsolutePath(), "voice_sample.wav");
        bgTtsRepository.synthesizeToFile("Ето как звучи избраният глас.", voice, "bg_BG", sample,
                new TtsUtteranceListener()
        {
            @Override
            public void OnUtteranceStart(String s)
            {
            }

            @Override
            public void OnUtteranceDone(String s)
            {
                sampleReady.postValue(sample.getAbsolutePath());
            }

            @Override
            public void OnUtteranceError(String s)
            {
                Log.e("CharacterSettingsVM", "Bulgarian preview failed for " + voice);
                previewError.postValue(R.string.bg_tts_preview_failed);
            }
        });
    }

    /** A premium engine's synthesize call, as the two repositories have it. */
    private interface PremiumSynthesis
    {
        void synthesize(String text, String voiceId, String appLang, File out, CloudTtsListener l);
    }

    /**
     * Soniox / ElevenLabs preview: a fixed sentence (Bulgarian for a Bulgarian book, else
     * English) voiced through the provider's repository into one reused
     * {@code cacheDir/preview_<mode>.mp3} (written through {@code .tmp} and a rename, so a failure
     * leaves no half file), then posted to {@link #getSampleReady()} and played like the OpenAI
     * sample. Paid like any line. A failure (no key, a rejected key, no credits…) toasts
     * {@code premium_preview_failed}; the repository never logs the key.
     */
    private void previewPremiumVoice(VoiceMode mode, String voice, PremiumSynthesis engine)
    {
        MetadataWithCharacters metadata = metadataWithCharacters.getValue();
        String bookLang = metadata != null && metadata.audiobookData != null
                ? metadata.audiobookData.getLanguage() : null;
        boolean bulgarian = "bg".equals(SupertonicVoices.langFor(bookLang));
        String lang = bulgarian ? "bg_BG" : "en_US";
        String text = bulgarian ? "Ето как звучи избраният глас." : voiceSampleText;
        File sample = new File(getApplication().getCacheDir(),
                "preview_" + mode.name().toLowerCase(Locale.ROOT) + ".mp3");
        engine.synthesize(text, voice, lang, sample, new CloudTtsListener()
        {
            @Override
            public void onDone(File clip)
            {
                sampleReady.postValue(clip.getAbsolutePath());
            }

            @Override
            public void onFailed(PremiumFailure failure)
            {
                Log.e("CharacterSettingsVM", mode + " preview failed for " + voice + ": "
                        + failure.kind + " (HTTP " + failure.httpCode + ")");
                previewError.postValue(R.string.premium_preview_failed);
            }
        });
    }

    /**
     * Kitten preview: always an English sample (the voices are English-only, whatever the book's
     * language). The readiness probe runs on a background thread (it reads files), synthesis on
     * Kitten's engine thread into one reused WAV. Not ready / failed posts a {@link #getPreviewError}
     * toast. The first preview in a process loads the model (slow).
     */
    private void previewKittenVoice(String voice)
    {
        final String lang = "en_US";
        previewExecutor.execute(() -> {
            if (!kittenTtsRepository.isReady(lang))
            {
                Log.w("CharacterSettingsVM", "Kitten not ready (model missing or device unsupported) — no preview");
                previewError.postValue(R.string.kitten_preview_not_ready);
                return;
            }
            synthesizeKittenPreview(voice, lang);
        });
    }

    private void synthesizeKittenPreview(String voice, String lang)
    {
        File sample = mediaStorageRepository.getAudioFile(
                mediaStorageRepository.getAppDirectory().getAbsolutePath(), "voice_sample.wav");
        kittenTtsRepository.synthesizeToFile(voiceSampleText, voice, lang, sample, new TtsUtteranceListener()
        {
            @Override
            public void OnUtteranceStart(String s)
            {
            }

            @Override
            public void OnUtteranceDone(String s)
            {
                sampleReady.postValue(sample.getAbsolutePath());
            }

            @Override
            public void OnUtteranceError(String s)
            {
                Log.e("CharacterSettingsVM", "Kitten preview failed for " + voice);
                previewError.postValue(R.string.kitten_preview_failed);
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

    /** @return a string resource to toast when a voice preview couldn't play; null when none. */
    public LiveData<Integer> getPreviewError()
    {
        return previewError;
    }

    /** The fragment showed the {@link #getPreviewError} toast. */
    public void clearPreviewError()
    {
        previewError.setValue(null);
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
        previewExecutor.shutdown();
    }
}
