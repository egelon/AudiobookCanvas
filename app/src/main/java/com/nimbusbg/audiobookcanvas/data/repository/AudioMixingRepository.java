package com.nimbusbg.audiobookcanvas.data.repository;

import android.app.Application;
import android.content.Context;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.util.List;

import zeroonezero.android.audio_mixer.AudioMixer;
import zeroonezero.android.audio_mixer.input.AudioInput;
import zeroonezero.android.audio_mixer.input.GeneralAudioInput;

public class AudioMixingRepository
{
    Context context;
    private AudioMixer audioMixer;
    
    public AudioMixingRepository(Application application)
    {
        this.context = application.getApplicationContext();
    }
    
    public void SetOutputPath(String path)
    {
        try
        {
            audioMixer = new AudioMixer(path);
        }
        catch (IOException e)
        {
            Log.e("AudioMixingRepository", "Exception while creating mixer: " + e.getMessage());
        }
    }
    
    public void SetupMixer(int bitrate, int samplerate, int channels, AudioMixer.MixingType mixingType)
    {
        audioMixer.setBitRate(bitrate);
        audioMixer.setSampleRate(samplerate);
        audioMixer.setChannelCount(channels);
    }
    
    public AudioInput CreateInputFromFile(String path)
    {
        AudioInput audioInput = null;
        try
        {
            audioInput = new GeneralAudioInput(path);
        }
        catch (IOException e)
        {
            Log.e("AudioMixingRepository", "Exception while creating audio input: " + e.getMessage());
        }
        return audioInput;
    }
    
    public void AppendAudioInput(AudioInput currentAudio)
    {
        try
        {
            audioMixer.addDataSource(currentAudio);
        }
        catch (IOException e)
        {
            Log.e("AudioMixingRepository", "Exception while appending audio: " + e.getMessage());
        }
    }
    
    public void Start(AudioMixer.ProcessingListener processingListener)
    {
        try
        {
            audioMixer.setProcessingListener(processingListener);
            
            //it is for setting up the all the things
            audioMixer.start();
        
            //starting real processing
            audioMixer.processAsync();
        }
        catch (IOException e)
        {
            Log.e("AudioMixingRepository", "Exception while starting audio mixer: " + e.getMessage());
        }
    }
    
    public void Release()
    {
        Log.d("AudioMixingRepository", "Releasing audio mixer");
        audioMixer.release();
    }
    
    
    
    
    public void stitchAudioFiles(String audiobookName, List<File> matchingFiles, File outputFile, AudioMixer.ProcessingListener processingListener)
    {
        try
        {
            audioMixer = new AudioMixer(outputFile.getPath());
            Log.d("AudioMixingRepository", "stitchWavFiles: set output " + outputFile.getPath());
            
            int i = 0;
            for (File file : matchingFiles)
            {
                String filePath = file.getPath();
    
    /*
                MediaExtractor extractor = new MediaExtractor();
                Uri fileUri = Uri.fromFile(new File(filePath));
                try {
                    extractor.setDataSource(context, fileUri, null);
                } catch (IOException e) {
                    Log.e("Test", "Failed to set data source: " + e.getMessage());
                }
                
                
     */
                
                
                
                
                
                
                
                
                
                AudioInput currentAudio = new GeneralAudioInput(filePath);
                if (i == 0)
                {
                    //get the metadata of the first file and use that to stitch the others
                    audioMixer.setBitRate(currentAudio.getBitrate());
                    audioMixer.setSampleRate(currentAudio.getSampleRate());
                    audioMixer.setChannelCount(2); //stereo
                    audioMixer.setMixingType(AudioMixer.MixingType.SEQUENTIAL);
                }
                audioMixer.addDataSource(currentAudio);
                Log.d("AudioMixingRepository", "stitchWavFiles: added audio source " + file.getPath());
                i++;
            }
            
            audioMixer.setProcessingListener(processingListener);
            
            //it is for setting up the all the things
            audioMixer.start();
            Log.d("AudioMixingRepository", "stitchWavFiles: started mixer");
            
            //starting real processing
            audioMixer.processAsync();
        } catch (IOException ex)
        {
            Log.e("AudioMixingRepository", "Exception while mixing audio: " + ex.getMessage());
        }
        
    }
    
    private float mapVolume(int volume)
    {
        if (volume < 0 || volume > 100)
        {
            throw new IllegalArgumentException("Volume must be between 0 and 100");
        }
        return volume / 100.0f;
    }
    
    /**
     * Total duration (µs) of the longest track in {@code file}, via {@link MediaExtractor}.
     * Used by the soundscape bake (task 16) to derive an approximate per-line timeline for
     * one-shot placement after the per-line clips have been stitched + deleted. Returns 0
     * on failure / unknown duration.
     */
    public long getDurationUs(File file)
    {
        if (file == null || !file.exists())
        {
            return 0L;
        }
        MediaExtractor extractor = new MediaExtractor();
        try
        {
            extractor.setDataSource(file.getPath());
            long max = 0L;
            for (int i = 0; i < extractor.getTrackCount(); i++)
            {
                MediaFormat format = extractor.getTrackFormat(i);
                if (format.containsKey(MediaFormat.KEY_DURATION))
                {
                    max = Math.max(max, format.getLong(MediaFormat.KEY_DURATION));
                }
            }
            return max;
        }
        catch (IOException ex)
        {
            Log.e("AudioMixingRepository", "getDurationUs failed: " + ex.getMessage());
            return 0L;
        }
        finally
        {
            extractor.release();
        }
    }

    /**
     * Bake the layered soundscape (task 16, v1) under the stitched narration.
     *
     * <p>The narration {@code pageAudio} is added first at full volume (it defines the
     * output format), then every {@link SoundscapeInput} is placed in PARALLEL:</p>
     * <ul>
     *   <li>BED: one input at its {@code volume}, started at {@code startUs}.</li>
     *   <li>ONESHOT: one input per scheduled time in {@code oneShotTimesUs}, each started
     *       at that time, at the one-shot {@code volume}.</li>
     * </ul>
     *
     * <p><b>Mixer-capability limits (zeroonezero {@code android_audio_mixer}, honest v1):</b>
     * the library exposes only MIXER-WIDE looping ({@code setLoopingEnabled}) — there is no
     * per-input end time, crossfade or loop-to-fill. v1 keeps mixer-wide looping ON so a
     * short bed fills the page (preserving the old single-track behaviour); the documented
     * consequence is that one-shots also repeat. Per-input non-looping one-shots, exact
     * per-window beds (pre-trim/loop-fill), crossfades and dynamic ducking are deferred
     * follow-ups (see the task-16 handoff entry). Inputs whose file does not exist (e.g.
     * un-curated placeholder CC0 assets) are skipped gracefully.</p>
     */
    public void mixSoundscape(File pageAudio, File output, List<SoundscapeInput> inputs, AudioMixer.ProcessingListener processingListener)
    {
        try
        {
            AudioInput bookAudio = new GeneralAudioInput(pageAudio.getPath());
            bookAudio.setVolume(1.0f);

            audioMixer = new AudioMixer(output.getPath());
            audioMixer.setBitRate(bookAudio.getBitrate());
            audioMixer.setSampleRate(bookAudio.getSampleRate());
            audioMixer.setChannelCount(2); //stereo
            // v1: mixer-wide looping so beds fill the page (lib has no per-input end /
            // loop-to-fill). Caveat: one-shots also loop — documented follow-up.
            audioMixer.setLoopingEnabled(true);

            audioMixer.addDataSource(bookAudio);
            Log.d("AudioMixingRepository", "mixSoundscape: added narration " + pageAudio.getPath());

            if (inputs != null)
            {
                for (SoundscapeInput input : inputs)
                {
                    if (input == null || input.getFile() == null || !input.getFile().exists())
                    {
                        Log.w("AudioMixingRepository", "mixSoundscape: skipping missing/unresolved asset");
                        continue;
                    }
                    if ("ONESHOT".equals(input.getRole()))
                    {
                        long[] times = input.getOneShotTimesUs();
                        if (times == null)
                        {
                            continue;
                        }
                        for (long t : times)
                        {
                            AudioInput oneShot = new GeneralAudioInput(input.getFile().getPath());
                            applyVolume(oneShot, input.getVolume());
                            oneShot.setStartTimeUs(t < 0 ? 0 : t);
                            audioMixer.addDataSource(oneShot);
                        }
                    }
                    else
                    {
                        AudioInput bed = new GeneralAudioInput(input.getFile().getPath());
                        applyVolume(bed, input.getVolume());
                        bed.setStartTimeUs(input.getStartUs() < 0 ? 0 : input.getStartUs());
                        audioMixer.addDataSource(bed);
                    }
                }
            }

            audioMixer.setMixingType(AudioMixer.MixingType.PARALLEL);
            audioMixer.setProcessingListener(processingListener);
            audioMixer.start();
            Log.d("AudioMixingRepository", "mixSoundscape: started mixer");
            audioMixer.processAsync();
        }
        catch (IOException ex)
        {
            Log.e("AudioMixingRepository", "Exception while mixing soundscape: " + ex.getMessage());
        }
    }

    private void applyVolume(AudioInput input, int volume)
    {
        try
        {
            input.setVolume(mapVolume(volume));
        }
        catch (IllegalArgumentException ex)
        {
            Log.e("AudioMixingRepository", ex.getMessage());
        }
    }

    public void addBackgroundMusic(File outputAudioFile, File bookPage, File backgroundAudio, int backgroundVolume, AudioMixer.ProcessingListener processingListener)
    {
        try
        {
            AudioInput bookAudio = new GeneralAudioInput(bookPage.getPath());
            bookAudio.setVolume(1.0f);
            
            audioMixer = new AudioMixer(outputAudioFile.getPath());
            audioMixer.setBitRate(bookAudio.getBitrate());
            audioMixer.setSampleRate(bookAudio.getSampleRate());
            audioMixer.setChannelCount(2); //stereo
            audioMixer.setLoopingEnabled(true);
            
            audioMixer.addDataSource(bookAudio);
            Log.d("AudioMixingRepository", "addBackgroundMusic: added audio source " + bookPage.getPath());
            

            AudioInput backgroundTrack = new GeneralAudioInput(backgroundAudio.getPath());
            try
            {
                backgroundTrack.setVolume(mapVolume(backgroundVolume));
            }
            catch(IllegalArgumentException ex)
            {
                Log.e("AudioMixingRepository", ex.getMessage());
            }

            backgroundTrack.setStartTimeUs(0);
            audioMixer.addDataSource(backgroundTrack);
            Log.d("AudioMixingRepository", "addBackgroundMusic: added audio source " + backgroundAudio.getPath());
        
            
            audioMixer.setMixingType(AudioMixer.MixingType.PARALLEL);
            audioMixer.setProcessingListener(processingListener);
            audioMixer.start();
            Log.d("AudioMixingRepository", "addBackgroundMusic: started mixer");
            audioMixer.processAsync();
        } catch (IOException ex)
        {
            Log.e("AudioMixingRepository", "Exception while adding backgroiund music: " + ex.getMessage());
        }
    }
}
