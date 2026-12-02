package com.nimbusbg.audiobookcanvas.data.repository;

import android.content.Context;
import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.Nullable;

import com.nimbusbg.audiobookcanvas.R;
import com.nimbusbg.audiobookcanvas.data.analysis.SoundGenKeys;
import com.nimbusbg.audiobookcanvas.util.PremiumKeys;
import com.nimbusbg.audiobookcanvas.util.SoundscapePreferences;
import com.nimbusbg.audiobookcanvas.data.analysis.SoundGenPrompts;
import com.nimbusbg.audiobookcanvas.data.analysis.SoundscapeSelector;
import com.nimbusbg.audiobookcanvas.data.analysis.SoundscapeSelector.AssetLookup;
import com.nimbusbg.audiobookcanvas.data.analysis.SoundscapeSelector.SceneLayerSpec;
import com.nimbusbg.audiobookcanvas.data.analysis.SoundscapeSelector.SoundCue;
import com.nimbusbg.audiobookcanvas.data.local.AudiobookProjectDatabase;
import com.nimbusbg.audiobookcanvas.data.local.entities.AmbienceAsset;
import com.nimbusbg.audiobookcanvas.data.local.entities.ProjectProcessingState;
import com.nimbusbg.audiobookcanvas.data.local.entities.Scene;
import com.nimbusbg.audiobookcanvas.data.local.entities.SceneLayer;
import com.nimbusbg.audiobookcanvas.data.repository.SoundGenRepository.Outcome;
import com.nimbusbg.audiobookcanvas.data.repository.SoundGenRepository.Want;
import com.nimbusbg.soundgen.Sa3Engine;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.IntPredicate;
import java.util.function.Supplier;

/**
 * Where one scene job's sounds come from: the pre-made packs, sounds generated on the phone for
 * this book, or sounds bought from ElevenLabs for this book ({@link #prepareElevenLabs}). It is
 * {@link SceneAudioOrchestrator}'s sound step, kept apart from the job chain.
 *
 * <p><b>Layers are derived data.</b> Every job writes its scene's {@code sceneLayer} rows again for
 * the source it uses ({@link #writeLayersForSource}): packs through
 * {@link SoundscapeSelector#packLookup}, generation through a lookup over the sounds
 * {@link SoundGenRepository} handed back. Both go through the one selection core, so the caps and
 * the volumes are the same; only the asset differs. That is what makes a source switch, a changed
 * genre, a fixed volume rule and a layer deleted with its replaced sound all heal by themselves.
 * A generation-mode job writes its layers a second time right before it renders them: a
 * project-wide pack resolution may have replaced them while the job was voicing.</p>
 *
 * <p><b>Generation never costs the page.</b> {@link #prepare} does not throw. When nothing at all
 * could be generated (model missing, unsupported phone, the engine failed) the scene falls back to
 * the packs; a single failed sound just has no layer in this job.</p>
 *
 * <p><b>ElevenLabs sounds never fall back (owner decision).</b> {@link #prepareElevenLabs} buys what
 * the book lacks through {@link ElevenLabsSoundRepository} and throws when that fails: the job then
 * bakes no page. Its plan is a generation plan, so the layers and the render are the same, except
 * that both of its layer writes are checked ({@link #writeElevenLabsLayers}): a sound forgotten
 * ("Regenerate ElevenLabs sounds") since it was handed out fails the job too.</p>
 *
 * <p>Synchronous, for a scene-job thread: never the main thread, and never Kitten's engine thread or
 * the cloud thread (see {@link SoundGenRepository#ensureGeneratedSync}).</p>
 */
final class SceneSoundSource
{
    private static final String TAG = "SceneSoundSource";

    /** How the SOUNDS phase is split over the engine's stages (text, then diffusion, then decoding). */
    private static final double TEXT_SHARE = 0.05;
    private static final double DIFFUSION_SHARE = 0.85;

    /**
     * What the job shows while its sounds are made. Called on the job thread and on the generator's
     * engine thread; it must not block. Every call also means the job is alive.
     */
    interface Progress
    {
        /**
         * @param within  0..1 of the job's sounds phase
         * @param caption what to say under the scene's bar
         * @param waiting the job waits for something else to finish first (the bar has nothing to count)
         */
        void onSounds(double within, @Nullable String caption, boolean waiting);
    }

    /** The source a job settled on, kept so its layers can be written again right before the render. */
    static final class Plan
    {
        /** False for packs, also when generation was asked for and nothing could be generated. */
        final boolean useGeneration;
        /** Generation: the book's sounds for this scene; null for packs and for a scene without cues. */
        @Nullable
        final Outcome outcome;
        /** The engine worked for this job, so its progress bar spent the sounds share. */
        final boolean generatedSounds;
        /** The sounds were bought from ElevenLabs ({@link #prepareElevenLabs}): never on-phone generation. */
        final boolean elevenLabs;

        Plan(boolean useGeneration, @Nullable Outcome outcome, boolean generatedSounds, boolean elevenLabs)
        {
            this.useGeneration = useGeneration;
            this.outcome = outcome;
            this.generatedSounds = generatedSounds;
            this.elevenLabs = elevenLabs;
        }
    }

    private final Context context;
    private final AudiobookProjectDatabase database;
    private final Supplier<SoundGenRepository> generator;
    private final Supplier<ElevenLabsSoundRepository> elevenLabs;
    private final IntPredicate anotherJobBusy;

    /** With the real ElevenLabs sounds over {@code database}. */
    SceneSoundSource(Context context, AudiobookProjectDatabase database, Supplier<SoundGenRepository> generator,
                     IntPredicate anotherJobBusy)
    {
        this(context, database, generator, () -> new ElevenLabsSoundRepository(context, database), anotherJobBusy);
    }

    /**
     * @param generator      asked only when a job really generates, so a phone that never does never
     *                       builds the generator
     * @param elevenLabs     asked only when a job buys its sounds from ElevenLabs
     * @param anotherJobBusy scene id -> a scene job other than that scene's is queued or running
     *                       (it still has work to do). The generator asks on its engine thread as
     *                       the scene's batch starts (it then takes fewer threads), so it must not
     *                       block
     */
    SceneSoundSource(Context context, AudiobookProjectDatabase database, Supplier<SoundGenRepository> generator,
                     Supplier<ElevenLabsSoundRepository> elevenLabs, IntPredicate anotherJobBusy)
    {
        this.context = context.getApplicationContext();
        this.database = database;
        this.generator = generator;
        this.elevenLabs = elevenLabs;
        this.anotherJobBusy = anotherJobBusy;
    }

    // ---- the job's step ------------------------------------------------------------------------

    /**
     * Makes the scene's sounds ready and writes its layers. In generation mode it generates what the
     * book does not have yet and BLOCKS until that is done (minutes; longer while a hot phone cools,
     * before the batch or in the middle of it; unbounded while the generator waits for another model
     * to leave memory, or is busy with another scene), reporting through {@code progress}. A scene
     * whose sounds the book already has waits for none of that and reports nothing.
     *
     * @param useGeneration the caller's decision (the user chose generation, the phone can run it and
     *                      the model is installed): checked BEFORE this call, because a call into the
     *                      generator without a model would still wait for, and unload, other models
     * @return what the job ended up using; never null, never thrown instead
     */
    Plan prepare(int projectId, Scene scene, boolean useGeneration, Progress progress)
    {
        Outcome outcome = null;
        boolean generatedSounds = false;
        if (useGeneration)
        {
            List<Want> wants = new ArrayList<>(
                    new LinkedHashSet<>(wantedCues(SoundscapeSelector.parseCues(scene.getSoundCuesJson())).values()));
            // No usable cue: nothing to ask the generator for. The layers are written empty below.
            if (!wants.isEmpty())
            {
                final int sceneId = scene.getId();
                // A scene that has something to generate is shown waiting from the moment its call
                // queues (BatchListener.onQueued). One whose sounds the book already has gets them
                // at once and shows nothing: it does not queue.
                BatchListener listener = new BatchListener(sceneId, progress);
                try
                {
                    outcome = generator.get().ensureGeneratedSync(projectId, wants, genreOf(projectId),
                            () -> anotherJobBusy.test(sceneId), listener);
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();   // the job's later waits end at once
                    Log.w(TAG, "scene " + scene.getId() + ": interrupted while its sounds were generated");
                }
                catch (Throwable t)   // incl. OutOfMemoryError / UnsatisfiedLinkError: sounds are decoration
                {
                    Log.e(TAG, "scene " + scene.getId() + ": sound generation failed", t);
                }
                finally
                {
                    listener.active = false;   // an interrupted call's batch may still report
                }
                generatedSounds = listener.engineWorked;
                if (fallsBackToPacks(outcome))
                {
                    Log.w(TAG, "scene " + scene.getId() + ": no sound could be generated ("
                            + wants.size() + " wanted) - using the pre-made packs for this scene");
                    // After the call: the end of a batch posts idle, which would wipe this.
                    SoundGenActivity.failed(scene.getId(), context.getString(R.string.soundgen_failed_using_packs));
                    useGeneration = false;
                    outcome = null;
                }
            }
        }
        try
        {
            writeLayersForSource(projectId, scene, useGeneration, outcome);
        }
        catch (RuntimeException e)
        {
            // E.g. the scene or a sound's row was deleted meanwhile (foreign key). Voices go on;
            // the render then plays whatever layers the scene has.
            Log.e(TAG, "scene " + scene.getId() + ": could not write its sound layers", e);
        }
        return new Plan(useGeneration, outcome, generatedSounds, false);
    }

    /**
     * The ElevenLabs source: like {@link #prepare} in generation mode, but the sounds the book lacks
     * are bought ({@link ElevenLabsSoundRepository#ensureSync}) and nothing falls back to the packs.
     * Blocks while it buys (one request after the other, each retried while the service is busy) and
     * while another job buys; reports the buying, and the wait for another job, through
     * {@code progress}. A scene whose sounds the book already has waits for nothing and reports
     * nothing. A scene without a usable cue asks for nothing and gets no layers.
     *
     * @return a generation plan ({@code useGeneration} true), so the layers and the render are the
     *         generated sounds' own
     * @throws PremiumFailureException a sound could not be bought or stored, or was forgotten before
     *                                  the layer write ({@code ONE_OFF}): the job bakes no page. The
     *                                  scene's layers are left as they were
     * @throws InterruptedException     the job thread was interrupted while it waited or bought
     */
    Plan prepareElevenLabs(int projectId, Scene scene, Progress progress)
            throws PremiumFailureException, InterruptedException
    {
        List<Want> wants = new ArrayList<>(
                new LinkedHashSet<>(wantedCues(SoundscapeSelector.parseCues(scene.getSoundCuesJson())).values()));
        if (!SoundscapePreferences.areOneShotsEnabled(context))
        {
            // The render drops one-shots when Settings has them off: buying one would be paid for
            // and never heard, and its failure would fail the scene for nothing.
            wants.removeIf(w -> SoundGenKeys.ROLE_ONESHOT.equals(w.role));
        }
        Outcome outcome = null;
        if (!wants.isEmpty())
        {
            outcome = elevenLabs.get().ensureSync(projectId, wants, genreOf(projectId),
                    new ElevenLabsSoundRepository.Listener()
                    {
                        @Override
                        public void onWaiting()
                        {
                            progress.onSounds(0, context.getString(R.string.scene_caption_wait_sounds), true);
                        }

                        @Override
                        public void onBuying(int done, int total, Want current)
                        {
                            progress.onSounds(total > 0 ? done / (double) total : 0,
                                    context.getString(R.string.scene_caption_sounds, done + 1, total,
                                            cueName(current)), false);
                        }
                    });
        }
        try
        {
            // Checked: a sound handed out above may have been forgotten (Regenerate) since.
            writeElevenLabsLayers(projectId, scene, outcome);
        }
        catch (RuntimeException e)
        {
            // As in prepare: the render writes the layers again (checked) before it mixes them.
            Log.e(TAG, "scene " + scene.getId() + ": could not write its sound layers", e);
        }
        return new Plan(true, outcome, outcome != null && outcome.generated > 0, true);
    }

    /** Only a batch that produced nothing at all sends the scene back to the packs. */
    static boolean fallsBackToPacks(@Nullable Outcome outcome)
    {
        return outcome == null || (outcome.generated == 0 && outcome.reused == 0 && outcome.failed > 0);
    }

    // ---- layers --------------------------------------------------------------------------------

    /**
     * Resolves the scene's stored cues for one source and REPLACES the scene's layers with the result
     * (one transaction; an empty result clears them).
     *
     * <ul>
     *   <li><b>Packs:</b> exactly what {@link SoundscapeResolutionRepository} writes for the scene: the
     *       owned catalog under the project genre. The caller seeds the packs first.</li>
     *   <li><b>Generation:</b> each cue that survives the caps gets the sound {@code outcome} holds for
     *       it. A cue whose sound is not there (it failed, or {@code outcome} is null) has no layer;
     *       a pack sound never stands in for it.</li>
     * </ul>
     *
     * @return the rows as written (without their new ids), for a caller that renders them at once
     */
    List<SceneLayer> writeLayersForSource(int projectId, Scene scene, boolean useGeneration,
                                          @Nullable Outcome outcome)
    {
        List<SceneLayer> rows = layersForSource(projectId, scene, useGeneration, outcome);
        database.sceneLayerDao().replaceLayersForScene(scene.getId(), rows);
        return rows;
    }

    /** The rows {@link #writeLayersForSource} writes, without writing them. */
    private List<SceneLayer> layersForSource(int projectId, Scene scene, boolean useGeneration,
                                             @Nullable Outcome outcome)
    {
        List<SoundCue> cues = SoundscapeSelector.parseCues(scene.getSoundCuesJson());
        final AssetLookup lookup;
        if (useGeneration)
        {
            final Map<SoundCue, Want> wanted = wantedCues(cues);
            final Map<Want, AmbienceAsset> sounds =
                    outcome == null ? Collections.<Want, AmbienceAsset>emptyMap() : outcome.assets;
            // Only the cues that were wanted: a cue the caps dropped must not come back because a
            // kept cue's sound happens to fit it too.
            lookup = (cue, category, unownedOut) -> {
                Want want = wanted.get(cue);
                return want == null ? null : sounds.get(want);
            };
        }
        else
        {
            lookup = SoundscapeSelector.packLookup(genreOf(projectId),
                    database.ambienceAssetDao().getOwnedBundledAssets());
        }
        return SoundscapeResolutionRepository.layerRows(scene.getId(),
                SoundscapeSelector.resolveLayers(cues, lookup).getLayers());
    }

    /**
     * The ElevenLabs layer write: {@link #writeLayersForSource} for a generation plan, but first, with
     * the sounds' lock held ({@link ElevenLabsSoundRepository#holdSounds}, so no Regenerate runs
     * between the check and the write), checks that every sound the new layers point at is still
     * stored: its row and a non-empty file. "Regenerate ElevenLabs sounds" may have deleted one since
     * the sound step handed it out (the job voices for minutes in between); writing over it would fail
     * on the foreign key, or leave the page without it. A sound that is gone fails the job instead: a
     * {@code ONE_OFF} ElevenLabs failure (no page; the next round buys the sound again), and the
     * layers are left as they are.
     *
     * @return the rows as written (without their new ids)
     * @throws PremiumFailureException {@code ONE_OFF} for ElevenLabs: a sound the layers would point at
     *                                  is gone
     */
    List<SceneLayer> writeElevenLabsLayers(int projectId, Scene scene, @Nullable Outcome outcome)
            throws PremiumFailureException
    {
        List<SceneLayer> rows = layersForSource(projectId, scene, true, outcome);
        ElevenLabsSoundRepository.holdSounds();
        try
        {
            Map<Integer, AmbienceAsset> stored = new HashMap<>();
            for (AmbienceAsset asset : database.ambienceAssetDao().getForProject(projectId))
            {
                stored.put(asset.getId(), asset);
            }
            for (SceneLayer row : rows)
            {
                AmbienceAsset asset = stored.get(row.getAssetId());
                File file = asset == null || asset.getFilePath() == null ? null : new File(asset.getFilePath());
                if (file == null || !file.isFile() || file.length() == 0)
                {
                    Log.w(TAG, "scene " + scene.getId() + ": ElevenLabs sound " + row.getAssetId()
                            + " is gone since the sound step - no page, it is bought again next time");
                    throw new PremiumFailureException(PremiumFailure.oneOff(PremiumKeys.Provider.ELEVENLABS, 0));
                }
            }
            database.sceneLayerDao().replaceLayersForScene(scene.getId(), rows);
            return rows;
        }
        finally
        {
            ElevenLabsSoundRepository.releaseSounds();
        }
    }

    /**
     * The cues of a scene that get a generated sound, each with the sound it wants, in the order the
     * layers are written (beds first). It asks the selection core itself, with a stand-in asset per
     * cue, so the vocabulary and role filter and the caps are the core's own, never a copy. The
     * stand-in's id is the cue's position among the cues that passed the filter, so equal prominence
     * at a cap keeps the earlier cue.
     *
     * <p>Keyed by the cue OBJECT ({@link SoundCue} has no {@code equals}): ask with cues of the same
     * parsed list.</p>
     */
    static Map<SoundCue, Want> wantedCues(@Nullable List<SoundCue> cues)
    {
        final List<SoundCue> passed = new ArrayList<>();
        final List<Want> wants = new ArrayList<>();
        List<SceneLayerSpec> kept = SoundscapeSelector.resolveLayers(cues, (cue, category, unownedOut) -> {
            // The role comes from the category: the cue's own role is in the model's casing.
            String role = SoundscapeSelector.CATEGORY_BED.equals(category)
                    ? SoundGenKeys.ROLE_BED : SoundGenKeys.ROLE_ONESHOT;
            AmbienceAsset standIn = new AmbienceAsset(null, "", category, 0, "", 0, 0, "", null, null);
            standIn.setId(passed.size());
            passed.add(cue);
            wants.add(new Want(role, cue.getKey(), SoundGenKeys.tier(cue.getIntensity())));
            return standIn;
        }).getLayers();
        Map<SoundCue, Want> wanted = new LinkedHashMap<>();
        for (SceneLayerSpec layer : kept)
        {
            wanted.put(passed.get(layer.getAssetId()), wants.get(layer.getAssetId()));
        }
        return wanted;
    }

    /** The book's genre as the analysis last settled it, or null. */
    @Nullable
    private String genreOf(int projectId)
    {
        ProjectProcessingState state = database.projectProcessingStateDao().getByProjectId(projectId);
        return state == null ? null : state.getGenreLabel();
    }

    // ---- what the job shows --------------------------------------------------------------------

    /**
     * 0..1 of a batch from one engine callback. The engine runs stage by stage (text for every sound,
     * then diffusion for every sound, then decoding) and counts from 0 again in each, so the stages
     * get fixed shares: diffusion is nearly all of the work. Never divides by a zero count.
     *
     * @param done  sounds already through {@code stage}
     * @param step  DIFFUSION: the 1-based step now starting; 0 of 0 in the other stages
     */
    static double soundsProgress(Sa3Engine.Stage stage, int done, int total, int step, int steps)
    {
        if (total <= 0)
        {
            return 0;
        }
        double sounds = Math.max(0, Math.min(total, done));
        switch (stage)
        {
            case TEXT:
                return TEXT_SHARE * sounds / total;
            case DIFFUSION:
                double inFlight = steps > 0 ? Math.max(0, Math.min(steps, step - 1)) / (double) steps : 0;
                return TEXT_SHARE + DIFFUSION_SHARE * Math.min(total, sounds + inFlight) / total;
            default:
                return TEXT_SHARE + DIFFUSION_SHARE + (1 - TEXT_SHARE - DIFFUSION_SHARE) * sounds / total;
        }
    }

    /**
     * The "n" of "Creating sounds n of m": the sound being diffused. It stays 1 while the prompts are
     * read and m while the sounds are decoded, so it never counts up three times.
     */
    static int soundNumber(Sa3Engine.Stage stage, int done, int total)
    {
        int number = stage == Sa3Engine.Stage.TEXT ? 1 : stage == Sa3Engine.Stage.DECODE ? total : done + 1;
        return Math.max(1, Math.min(total, number));
    }

    /**
     * What the scene's row says while its sounds wait. A hot phone and the analysis model have their
     * own words; a voice engine still speaking or another batch is over soon and gets the plain ones.
     */
    static int waitCaption(BigModelGate.WaitReason reason)
    {
        switch (reason)
        {
            case COOLING:
                return R.string.scene_caption_wait_cooling;
            case ANALYSIS_MODEL:
                return R.string.scene_caption_wait_analysis;
            default:
                return R.string.scene_caption_wait_sounds;
        }
    }

    /** {@code 'desert' bed (intense)}: a sound as the generator card names it. */
    static String cueLabel(Want want)
    {
        return "'" + spoken(want.semanticKey) + "' " + roleWord(want) + " ("
                + SoundGenPrompts.levelWord(want.role, want.tier) + ")";
    }

    /** {@code desert bed}: a sound as the scene's caption names it. */
    static String cueName(Want want)
    {
        return spoken(want.semanticKey) + " " + roleWord(want);
    }

    private static String roleWord(Want want)
    {
        return SoundGenKeys.ROLE_ONESHOT.equals(want.role) ? "one-shot" : "bed";
    }

    private static String spoken(String semanticKey)
    {
        return semanticKey.replace('_', ' ');
    }

    /**
     * One batch's progress, turned into the scene's status and the generator card's
     * ({@link SoundGenActivity}). Called on the generator's engine thread, one call at a time
     * ({@link #onQueued} alone on the job's thread, before the engine thread has heard of the call).
     */
    private final class BatchListener implements SoundGenRepository.Listener
    {
        private final int sceneId;
        private final Progress progress;
        /** Cleared when the call returns: a batch whose caller was interrupted may still report. */
        volatile boolean active = true;
        /** The engine started on a sound of this batch. */
        volatile boolean engineWorked;
        /** Engine thread only: where the bar stood at the last engine callback (0 before the first). */
        private double within;
        /** Engine thread only. */
        private long diffusionStartMs = -1;
        private double secondsPerSound;

        BatchListener(int sceneId, Progress progress)
        {
            this.sceneId = sceneId;
            this.progress = progress;
        }

        /**
         * The job's own thread, before the call blocks. Until the generator answers (it may be busy
         * with another scene's batch, and says nothing to a call that is queued) the scene is
         * waiting, not stuck. The row only: the generator card may be another scene's just now.
         */
        @Override
        public void onQueued()
        {
            progress.onSounds(0, context.getString(R.string.scene_caption_wait_sounds), true);
        }

        @Override
        public void onWaiting(BigModelGate.WaitReason reason)
        {
            if (!active)
            {
                return;
            }
            SoundGenActivity.waiting(sceneId, reason);
            // A running batch can pause to cool down: the bar then waits where the batch brought it.
            progress.onSounds(within, context.getString(waitCaption(reason)), true);
        }

        @Override
        public void onCue(int done, int total, Want current, Sa3Engine.Stage stage, int step, int steps)
        {
            if (!active)
            {
                return;
            }
            engineWorked = true;
            measure(done, total, stage, step);
            if (stage == Sa3Engine.Stage.TEXT)
            {
                SoundGenActivity.loading(sceneId, total);   // the prompts are read; nothing is diffused yet
            }
            else
            {
                SoundGenActivity.generating(sceneId, cueLabel(current), stage, done, total, step, steps,
                        secondsPerSound);
            }
            within = soundsProgress(stage, done, total, step, steps);
            progress.onSounds(within,
                    context.getString(R.string.scene_caption_sounds, soundNumber(stage, done, total), total,
                            cueName(current)), false);
        }

        /**
         * Seconds of diffusion per sound so far (the work that takes the time); 0 until one is through.
         * Measured only where a sound's diffusion ends: at the next sound's first step, and at the
         * first decoding callback for the last one.
         */
        private void measure(int done, int total, Sa3Engine.Stage stage, int step)
        {
            long now = SystemClock.elapsedRealtime();
            if (stage == Sa3Engine.Stage.DIFFUSION && diffusionStartMs < 0)
            {
                diffusionStartMs = now;
            }
            boolean lastOneEnded = stage == Sa3Engine.Stage.DECODE && done == 0;
            boolean oneEnded = stage == Sa3Engine.Stage.DIFFUSION && step <= 1;
            int through = lastOneEnded ? total : done;
            if (diffusionStartMs >= 0 && through > 0 && (oneEnded || lastOneEnded))
            {
                secondsPerSound = (now - diffusionStartMs) / 1000.0 / through;
            }
        }
    }
}
