package com.nimbusbg.audiobookcanvas.views;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import androidx.appcompat.app.AlertDialog;
import android.app.Application;
import android.content.Context;
import android.content.DialogInterface;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.room.Room;
import androidx.test.core.app.ApplicationProvider;

import com.nimbusbg.audiobookcanvas.R;
import com.nimbusbg.audiobookcanvas.data.local.AudiobookProjectDatabase;
import com.nimbusbg.audiobookcanvas.data.local.entities.AmbienceAsset;
import com.nimbusbg.audiobookcanvas.data.local.entities.AudiobookProject;
import com.nimbusbg.audiobookcanvas.data.repository.ElevenLabsSoundRepository;
import com.nimbusbg.audiobookcanvas.databinding.ProjectSetupFragmentBinding;
import com.nimbusbg.audiobookcanvas.viewmodels.ProjectWithMetadataViewModel;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowToast;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Date;
import java.util.List;

/**
 * The project screen's "Regenerate ElevenLabs sounds" button, on the real layout, the project
 * screen's ViewModel and the real repository over an in-memory database: it shows only when the
 * book has stored ElevenLabs sounds (following the ViewModel's count), and confirming deletes those
 * (rows and files) and nothing another generator stored.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class RegenerateElevenLabsTest
{
    private static final byte[] SOUND = "a stored sound".getBytes(StandardCharsets.UTF_8);

    private Context context;
    private AudiobookProjectDatabase db;
    private ElevenLabsSoundRepository sounds;
    private ProjectWithMetadataViewModel model;
    private int projectId;

    @Before
    public void setUp()
    {
        context = ApplicationProvider.getApplicationContext();
        db = Room.inMemoryDatabaseBuilder(context, AudiobookProjectDatabase.class)
                .allowMainThreadQueries()
                .build();
        sounds = new ElevenLabsSoundRepository(context, db);
        model = new ProjectWithMetadataViewModel((Application) context, sounds, Runnable::run);
        long rowId = db.projectWithMetadataDao().insertProject(new AudiobookProject(
                "1", false, 0, "Book", "in.txt", "out.xml", "book", new Date(), new Date()));
        projectId = db.projectWithMetadataDao().getProjectIdByRowId(rowId);
    }

    @After
    public void tearDown()
    {
        db.close();
    }

    /**
     * A screen made of the real project-setup layout, with the section wired as the fragment wires
     * it: over the project screen's ViewModel, here built on the test's repository and an executor
     * that runs at once.
     */
    public static class Host extends Fragment
    {
        ProjectSetupFragmentBinding binding;
        RegenerateElevenLabsSection section;
        ProjectWithMetadataViewModel model;
        int projectId;

        @Nullable
        @Override
        public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                                 @Nullable Bundle savedInstanceState)
        {
            binding = ProjectSetupFragmentBinding.inflate(inflater, container, false);
            return binding.getRoot();
        }

        @Override
        public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState)
        {
            section = new RegenerateElevenLabsSection(this, binding.regenerateElevenLabsSoundsBtn, projectId, model);
            section.refresh();
        }
    }

    private Host open(FragmentActivity activity)
    {
        Host host = new Host();
        host.model = model;
        host.projectId = projectId;
        activity.getSupportFragmentManager().beginTransaction()
                .add(android.R.id.content, host).commitNow();
        ShadowLooper.idleMainLooper();
        return host;
    }

    private FragmentActivity activity()
    {
        ActivityController<FragmentActivity> controller = Robolectric.buildActivity(FragmentActivity.class);
        controller.get().setTheme(R.style.Theme_AudiobookCanvas);
        return controller.setup().get();
    }

    @Test
    public void button_hiddenWithoutSounds() throws IOException
    {
        // Another generator's sound is not an ElevenLabs sound: the button stays away.
        foreignRow();

        Host host = open(activity());

        assertEquals(0, sounds.countProjectSounds(projectId));
        assertEquals(View.GONE, host.binding.regenerateElevenLabsSoundsBtn.getVisibility());
    }

    @Test
    public void button_shownWithSounds() throws IOException
    {
        ownRow("bed", "rain");

        Host host = open(activity());

        assertEquals(View.VISIBLE, host.binding.regenerateElevenLabsSoundsBtn.getVisibility());
    }

    /** The button follows the ViewModel's count as it changes, not only when the screen resumes. */
    @Test
    public void button_followsTheCountLiveData() throws IOException
    {
        Host host = open(activity());
        assertEquals(View.GONE, host.binding.regenerateElevenLabsSoundsBtn.getVisibility());

        ownRow("bed", "rain");   // a scene job bought a sound while the screen is open
        model.refreshElevenLabsSoundCount(projectId);
        ShadowLooper.idleMainLooper();

        assertEquals(View.VISIBLE, host.binding.regenerateElevenLabsSoundsBtn.getVisibility());
        assertEquals(Integer.valueOf(1), model.getElevenLabsSoundCount(projectId).getValue());
    }

    /** The count is the book's own: the shared ViewModel never shows one book's count on another. */
    @Test
    public void count_isPerBook() throws IOException
    {
        ownRow("bed", "rain");
        long otherRow = db.projectWithMetadataDao().insertProject(new AudiobookProject(
                "1", false, 0, "Other", "in.txt", "out.xml", "other", new Date(), new Date()));
        int other = db.projectWithMetadataDao().getProjectIdByRowId(otherRow);

        model.refreshElevenLabsSoundCount(projectId);
        model.refreshElevenLabsSoundCount(other);
        ShadowLooper.idleMainLooper();

        assertEquals(Integer.valueOf(1), model.getElevenLabsSoundCount(projectId).getValue());
        assertEquals(Integer.valueOf(0), model.getElevenLabsSoundCount(other).getValue());
    }

    @Test
    public void confirm_deletesOwnRowsOnly() throws IOException
    {
        AmbienceAsset a = ownRow("bed", "rain");
        AmbienceAsset b = ownRow("oneshot", "splash");
        AmbienceAsset sa3 = foreignRow();
        FragmentActivity activity = activity();
        Host host = open(activity);

        host.binding.regenerateElevenLabsSoundsBtn.performClick();
        host.getChildFragmentManager().executePendingTransactions();
        ConfirmationDialogFragment dialog = (ConfirmationDialogFragment) host.getChildFragmentManager()
                .findFragmentByTag(RegenerateElevenLabsSection.DIALOG_TAG);
        assertNotNull("the button asks first", dialog);
        // Nothing is deleted before the user confirms.
        assertEquals(2, sounds.countProjectSounds(projectId));
        TextView message = dialog.getDialog().findViewById(android.R.id.message);
        assertEquals(context.getString(R.string.elevenlabs_regenerate_confirm, 2), message.getText().toString());

        ((AlertDialog) dialog.getDialog()).getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        host.getChildFragmentManager().executePendingTransactions();
        ShadowLooper.idleMainLooper();

        List<AmbienceAsset> rows = db.ambienceAssetDao().getForProject(projectId);
        assertEquals(1, rows.size());
        assertEquals(sa3.getId(), rows.get(0).getId());
        assertFalse(new File(a.getFilePath()).exists());
        assertFalse(new File(b.getFilePath()).exists());
        assertTrue(new File(sa3.getFilePath()).isFile());
        assertEquals(context.getString(R.string.elevenlabs_regenerate_done), ShadowToast.getTextOfLatestToast());
        assertEquals(View.GONE, host.binding.regenerateElevenLabsSoundsBtn.getVisibility());
    }

    private AmbienceAsset ownRow(String role, String key) throws IOException
    {
        File dir = new File(new File(context.getFilesDir(), "ambience_el"), String.valueOf(projectId));
        assertTrue(dir.isDirectory() || dir.mkdirs());
        String effectKey = "el:" + role + ":" + key + ":2";
        File file = new File(dir, effectKey.replace(':', '_') + ".wav");
        Files.write(file.toPath(), SOUND);
        AmbienceAsset row = new AmbienceAsset(projectId, effectKey, "bed".equals(role) ? "BED" : "ONESHOT", 2,
                file.getAbsolutePath(), 0, 0, "GENERATED", "ElevenLabs-BYO", "elevenlabs/x|genre=");
        row.setSemanticKey(key);
        row.setBundleId("elevenlabs");
        row.setId((int) db.ambienceAssetDao().insert(row));
        return row;
    }

    private AmbienceAsset foreignRow() throws IOException
    {
        File file = new File(context.getFilesDir(), "gen_bed_rain_2.wav");
        Files.write(file.toPath(), SOUND);
        AmbienceAsset row = new AmbienceAsset(projectId, "gen:bed:rain:2", "BED", 2, file.getAbsolutePath(), 0, 0,
                "GENERATED", "SA3-Generated", "sa3|genre=");
        row.setSemanticKey("rain");
        row.setBundleId("generated");
        row.setId((int) db.ambienceAssetDao().insert(row));
        return row;
    }
}
