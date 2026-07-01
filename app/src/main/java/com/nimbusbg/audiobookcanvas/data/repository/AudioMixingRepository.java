package com.nimbusbg.audiobookcanvas.data.repository;

import android.app.Application;
import android.content.Context;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import android.util.Log;

import com.nimbusbg.audiobookcanvas.data.listeners.MixingProcessListener;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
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
    
    
    
    
    /**
     * The inputs that are safe to feed the mixer: {@code inputFiles} minus any entry at
     * the output's own absolute path. Constructing {@link AudioMixer} opens a MediaMuxer
     * on the output path, which TRUNCATES that file before any input is read — so a stale
     * copy of the output matched into the input list (a re-bake into the same folder)
     * would become an unreadable zero-byte input AND destroy the previously-good page.
     * Pure {@code java.io} logic so JVM unit tests cover it.
     */
    public static List<File> excludeOutputFile(List<File> inputFiles, File outputFile)
    {
        List<File> safeInputs = new ArrayList<>();
        if (inputFiles == null)
        {
            return safeInputs;
        }
        String outputPath = outputFile.getAbsolutePath();
        for (File file : inputFiles)
        {
            if (file != null && !file.getAbsolutePath().equals(outputPath))
            {
                safeInputs.add(file);
            }
        }
        return safeInputs;
    }

    public void stitchAudioFiles(String audiobookName, List<File> matchingFiles, File outputFile, MixingProcessListener listener)
    {
        List<File> inputFiles = excludeOutputFile(matchingFiles, outputFile);
        if (matchingFiles != null && inputFiles.size() < matchingFiles.size())
        {
            Log.w("AudioMixingRepository", "stitchWavFiles: dropped stale output file from inputs: " + outputFile.getPath());
        }
        if (inputFiles.isEmpty())
        {
            // start() with zero inputs throws an unchecked UnsupportedOperationException;
            // bail before the mixer exists so the output file isn't truncated either.
            Log.e("AudioMixingRepository", "stitchWavFiles: no inputs to stitch into " + outputFile.getPath());
            listener.onError("No audio inputs to stitch");
            return;
        }
        try
        {
            audioMixer = new AudioMixer(outputFile.getPath());
            Log.d("AudioMixingRepository", "stitchWavFiles: set output " + outputFile.getPath());

            int i = 0;
            for (File file : inputFiles)
            {
                AudioInput currentAudio = new GeneralAudioInput(file.getPath());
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

            audioMixer.setProcessingListener(new AudioMixer.ProcessingListener()
            {
                @Override
                public void onProgress(double progress)
                {
                    listener.onProgress(progress);
                }

                @Override
                public void onEnd()
                {
                    listener.onEnd();
                }
            });

            //it is for setting up the all the things
            audioMixer.start();
            Log.d("AudioMixingRepository", "stitchWavFiles: started mixer");

            //starting real processing
            audioMixer.processAsync();
        } catch (IOException | RuntimeException ex)
        {
            // RuntimeException too: the mixer throws unchecked on bad inputs/state, and
            // this runs on the shared databaseWriteExecutor — an escape kills the process,
            // while swallowing (the old behaviour) hung the pipeline with no onEnd.
            Log.e("AudioMixingRepository", "Exception while mixing audio: " + ex.getMessage());
            listener.onError("Stitching failed: " + ex.getMessage());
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
     * <p><b>Mixer-capability limits (zeroonezero {@code android_audio_mixer}):</b> the
     * library has no per-input end time, crossfade or loop-to-fill; output-timeline
     * placement is {@code setStartOffsetUs} (leading silence) — {@code setStartTimeUs} is
     * an IN-SOURCE trim. Its parallel mix also divides every sample by the TOTAL input
     * count (each input's volume-scaled sample is cast to short BEFORE dividing, so
     * per-input volume must stay ≤ 1.0): narration loudness would drop with every added
     * input. Phase 5 therefore feeds this method the WHOLE ambience bus as ONE pre-rendered
     * exact-length WAV ({@code AmbienceRenderRepository.renderAmbienceTrack}: placement,
     * loop-fill, fades/crossfades, gain envelopes, one-shot scheduling and clipping all
     * baked in), so the mix is always narration + 1 track — constant /2 loudness, and
     * mixer-wide looping stays OFF (whose v1 side effect was repeating one-shots). Inputs
     * whose file does not exist are skipped gracefully.</p>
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
            // Beds arrive pre-rendered to their exact planned length (loop-fill + fades
            // baked in), so nothing may loop: one-shots must play exactly once.
            audioMixer.setLoopingEnabled(false);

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
                    // PLACEMENT: setStartOffsetUs places an input on the OUTPUT timeline
                    // (leading silence). setStartTimeUs would instead SEEK inside the
                    // source (an in-source trim, clamped to the source's own length) —
                    // using it here silences/misplaces every input placed past t=0.
                    if ("ONESHOT".equals(input.getRole()))
                    {
                        long[] times = input.getOneShotTimesUs();
                        if (times == null)
                        {
                            continue;
                        }
                        for (long t : times)
                        {
                            GeneralAudioInput oneShot = new GeneralAudioInput(input.getFile().getPath());
                            applyVolume(oneShot, input.getVolume());
                            oneShot.setStartOffsetUs(t < 0 ? 0 : t);
                            audioMixer.addDataSource(oneShot);
                        }
                    }
                    else
                    {
                        GeneralAudioInput bed = new GeneralAudioInput(input.getFile().getPath());
                        applyVolume(bed, input.getVolume());
                        bed.setStartOffsetUs(input.getStartUs() < 0 ? 0 : input.getStartUs());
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
