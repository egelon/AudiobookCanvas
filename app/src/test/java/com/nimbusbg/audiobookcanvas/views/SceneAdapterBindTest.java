package com.nimbusbg.audiobookcanvas.views;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.view.LayoutInflater;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.fragment.app.FragmentActivity;

import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.nimbusbg.audiobookcanvas.R;
import com.nimbusbg.audiobookcanvas.data.local.entities.Scene;
import com.nimbusbg.audiobookcanvas.data.repository.SceneAudioOrchestrator.Phase;
import com.nimbusbg.audiobookcanvas.data.repository.SceneAudioOrchestrator.SceneStatus;
import com.nimbusbg.audiobookcanvas.databinding.TextPreparationFragmentBinding;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;

/**
 * A scene row as the user sees it, bound through the real layout in the app's theme: the pill,
 * the bar and the caption for a working job, a waiting job and a scene held back for the genre.
 * Also that the Preparing screen's layouts inflate with the sound generator's card hidden.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class SceneAdapterBindTest
{
    private static final int SCENE_ID = 41;

    private FragmentActivity activity;
    private SceneAdapter adapter;
    private SceneAdapter.SceneHolder row;

    @Before
    public void setUp()
    {
        activity = Robolectric.buildActivity(FragmentActivity.class).get();
        activity.setTheme(R.style.Theme_AudiobookCanvas);
        adapter = new SceneAdapter();
        Scene scene = new Scene(1, 1, 0, 100);
        scene.setId(SCENE_ID);
        adapter.setScenes(Collections.singletonList(scene));
        adapter.setReadyIds(new HashSet<>(Arrays.asList(SCENE_ID)));
        row = adapter.onCreateViewHolder(new FrameLayout(activity), 0);
    }

    private void bind()
    {
        adapter.onBindViewHolder(row, 0);
    }

    private void running(SceneStatus status)
    {
        Map<Integer, SceneStatus> statuses = new HashMap<>();
        statuses.put(SCENE_ID, status);
        adapter.setSceneStatus(statuses);
        bind();
    }

    private String pill()
    {
        return ((TextView) row.itemView.findViewById(R.id.scene_status_pill)).getText().toString();
    }

    private TextView caption()
    {
        return row.itemView.findViewById(R.id.scene_caption);
    }

    private LinearProgressIndicator bar()
    {
        return row.itemView.findViewById(R.id.scene_generating_progress);
    }

    @Test
    public void aReadySceneWithNoAudioWork_showsNeedsReview_withNoBarAndNoCaption()
    {
        bind();

        assertEquals("Needs review", pill());
        assertEquals(View.GONE, bar().getVisibility());
        assertEquals(View.GONE, caption().getVisibility());
    }

    @Test
    public void aWorkingJob_showsGenerating_itsProgressAndItsCaption()
    {
        running(new SceneStatus(0.42, Phase.SOUNDS, "Creating sounds 2 of 4 · desert bed", false));

        assertEquals("Generating audio", pill());
        assertEquals(View.VISIBLE, bar().getVisibility());
        assertFalse(bar().isIndeterminate());
        assertEquals(42, bar().getProgress());
        assertEquals(View.VISIBLE, caption().getVisibility());
        assertEquals("Creating sounds 2 of 4 · desert bed", caption().getText().toString());
    }

    @Test
    public void aJobWithNothingToSayYet_showsItsBarWithoutACaption()
    {
        running(new SceneStatus(0.0, Phase.VOICES, null, false));

        assertEquals("Generating audio", pill());
        assertEquals(View.VISIBLE, bar().getVisibility());
        assertEquals(View.GONE, caption().getVisibility());
    }

    @Test
    public void aWaitingJob_showsWaiting_aRunningBar_andWhy()
    {
        running(new SceneStatus(0.0, Phase.SOUNDS,
                "Waiting for the book analysis to finish (on-device model in use)", true));

        assertEquals("Waiting", pill());
        assertEquals(View.VISIBLE, bar().getVisibility());
        assertTrue(bar().isIndeterminate());
        assertEquals("Waiting for the book analysis to finish (on-device model in use)",
                caption().getText().toString());
        assertEquals(View.VISIBLE, caption().getVisibility());
    }

    /** The same recycled row goes from waiting to working and back to nothing. */
    @Test
    public void theSameRow_followsItsJobFromWaitingToWorkingToDone()
    {
        running(new SceneStatus(0.0, Phase.SOUNDS, "Waiting to create sounds", true));
        assertTrue(bar().isIndeterminate());

        running(new SceneStatus(0.3, Phase.VOICES, "Voices 14 of 31", false));
        assertEquals("Generating audio", pill());
        assertFalse(bar().isIndeterminate());
        assertEquals(30, bar().getProgress());
        assertEquals(View.VISIBLE, bar().getVisibility());
        assertEquals("Voices 14 of 31", caption().getText().toString());

        adapter.setSceneStatus(new HashMap<>());
        bind();
        assertEquals("Needs review", pill());
        assertEquals(View.GONE, bar().getVisibility());
        assertEquals(View.GONE, caption().getVisibility());
    }

    @Test
    public void aReadySceneHeldBackForTheGenre_showsWaiting_theChunkCount_andNoBar()
    {
        adapter.setDeferredUntilChunk(3, 2);
        bind();

        assertEquals("Waiting", pill());
        assertEquals(View.GONE, bar().getVisibility());
        assertEquals(View.VISIBLE, caption().getVisibility());
        assertEquals("Sounds start after the genre is settled (chunk 2 of 3)", caption().getText().toString());

        adapter.setDeferredUntilChunk(3, 7);
        bind();
        assertEquals("the count never passes the chunks needed",
                "Sounds start after the genre is settled (chunk 3 of 3)", caption().getText().toString());
    }

    @Test
    public void whenTheGenreHasSettled_theCaptionGoes_andTheRowIsAsBefore()
    {
        adapter.setDeferredUntilChunk(3, 2);
        bind();
        assertEquals("Waiting", pill());

        adapter.setDeferredUntilChunk(null, 3);
        bind();

        assertEquals("Needs review", pill());
        assertEquals(View.GONE, caption().getVisibility());
    }

    @Test
    public void aSceneStillBeingAnalysed_isNotHeldBackForTheGenre()
    {
        adapter.setReadyIds(new HashSet<>());
        adapter.setDeferredUntilChunk(3, 1);
        bind();

        assertEquals("Analysing", pill());
        assertEquals(View.GONE, caption().getVisibility());
    }

    /** A running job is the news, also while automatic audio is held back (a manual Generate). */
    @Test
    public void aRunningJob_winsOverTheGenreWait()
    {
        adapter.setDeferredUntilChunk(3, 1);
        running(new SceneStatus(0.7, Phase.MIXING, "Mixing", false));

        assertEquals("Generating audio", pill());
        assertEquals("Mixing", caption().getText().toString());
        assertEquals(View.VISIBLE, bar().getVisibility());
    }

    @Test
    public void rowsKeepTheirViews_stableIdsAreTheSceneIds()
    {
        assertTrue(adapter.hasStableIds());
        assertEquals(SCENE_ID, adapter.getItemId(0));
    }

    // ---- the Preparing screen's layouts --------------------------------------------------------

    @Test
    public void thePreparingScreen_hasTheGeneratorCard_hiddenUntilTheGeneratorWorks()
    {
        assertGeneratorCardHidden();
    }

    /** The two-pane layout must keep the same views (one shared binding). */
    @Test
    @Config(sdk = 33, qualifiers = "w900dp-h600dp")
    public void theTwoPanePreparingScreen_hasTheSameGeneratorCard()
    {
        TextPreparationFragmentBinding binding = assertGeneratorCardHidden();
        assertNotNull("this is the two-pane layout", binding.supportingPane);
    }

    private TextPreparationFragmentBinding assertGeneratorCardHidden()
    {
        TextPreparationFragmentBinding binding =
                TextPreparationFragmentBinding.inflate(LayoutInflater.from(activity));
        assertEquals(View.GONE, binding.soundGenCard.getVisibility());
        assertNotNull(binding.soundGenHeadline);
        assertNotNull(binding.soundGenDetail);
        assertTrue(binding.soundGenProgress.isIndeterminate());
        return binding;
    }
}
