package com.nimbusbg.audiobookcanvas.views;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Application;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.os.Looper;

import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.FragmentActivity;
import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.preference.PreferenceManager;
import androidx.preference.SwitchPreferenceCompat;
import androidx.test.core.app.ApplicationProvider;

import com.nimbusbg.audiobookcanvas.R;
import com.nimbusbg.audiobookcanvas.data.extraction.LlmClient;
import com.nimbusbg.audiobookcanvas.data.extraction.LocalLlm;
import com.nimbusbg.audiobookcanvas.data.repository.LocalModelRepository;
import com.nimbusbg.audiobookcanvas.util.GgufFixture;
import com.nimbusbg.audiobookcanvas.util.LlmProviderPreferences;
import com.nimbusbg.audiobookcanvas.util.LocalChip;
import com.nimbusbg.audiobookcanvas.util.LocalModelCheck;
import com.nimbusbg.audiobookcanvas.util.LocalModelFiles;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowToast;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/** Settings → "On-device model file": who sees the row, choosing a file, and adding one from the phone. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class SettingsFragmentLocalModelTest
{
    private static final String PRUNED = "dramaturg-e4b-Q4_0.gguf";
    private static final String QAT = "gemma-4-E4B-it-qat-Q4_0.gguf";

    private final Application app = ApplicationProvider.getApplicationContext();
    private final List<ActivityController<FragmentActivity>> screens = new ArrayList<>();
    private FragmentActivity activity;

    /** An engine on a phone with (or without) the memory it needs; the model files are the real folder's. */
    private static final class Engine implements LocalLlm.Factory
    {
        private final long ram;
        private final boolean chip;

        Engine(long ram) { this(ram, false); }

        Engine(long ram, boolean chip)
        {
            this.ram = ram;
            this.chip = chip;
        }

        @Override
        public boolean hasChip() { return chip; }

        @Override
        public LocalModelCheck.Result check(android.content.Context ctx)
        {
            return LocalModelCheck.assess(true, true, ram, LocalModelFiles.chosen(ctx) != null);
        }

        @Override
        public boolean isAvailable(android.content.Context ctx)
        {
            return check(ctx).verdict == LocalModelCheck.Verdict.OK;
        }

        @Override
        public String describe(android.content.Context ctx)
        {
            File f = LocalModelFiles.chosen(ctx);
            return f == null ? "none" : f.getName();
        }

        @Override
        public LlmClient open(android.content.Context ctx) throws IOException
        {
            throw new IOException("not in this test");
        }

        @Override
        public void release() { }
    }

    @After
    public void noEngine()
    {
        // A screen left open would go on reacting to the process-wide state in the next test.
        for (ActivityController<FragmentActivity> screen : screens) { screen.pause().stop().destroy(); }
        LocalLlm.register(null);
        new LocalModelRepository(app).choose(null);   // its state is process-wide
    }

    private SettingsFragment open(long ram)
    {
        return open(ram == 0 ? null : new Engine(ram));
    }

    private SettingsFragment open(Engine engine)
    {
        LocalLlm.register(engine);
        ActivityController<FragmentActivity> controller = Robolectric.buildActivity(FragmentActivity.class);
        screens.add(controller);
        activity = controller.get();
        activity.setTheme(R.style.Theme_AudiobookCanvas);
        controller.setup();
        SettingsFragment fragment = new SettingsFragment();
        activity.getSupportFragmentManager().beginTransaction().add(android.R.id.content, fragment).commitNow();
        return fragment;
    }

    private void provider(String value)
    {
        PreferenceManager.getDefaultSharedPreferences(app).edit()
                .putString(LlmProviderPreferences.KEY_PROVIDER, value).commit();
    }

    private static Preference row(SettingsFragment fragment)
    {
        Preference row = fragment.findPreference("local_llm_model_row");
        assertNotNull(row);
        return row;
    }

    private void put(String name) throws IOException
    {
        File dir = LocalModelFiles.dir(app);
        assertTrue(dir.isDirectory() || dir.mkdirs());
        Files.write(new File(dir, name).toPath(), "GGUF".getBytes(StandardCharsets.US_ASCII));
    }

    @Test
    public void row_showsOnlyWhereAnEngineCanRun()
    {
        assertFalse("no engine (release builds)", row(open(0)).isVisible());
        assertFalse("too little memory", row(open(4_000_000_000L)).isVisible());
        Preference shown = row(open(12_000_000_000L));
        assertTrue(shown.isVisible());
        assertEquals(app.getString(R.string.local_model_summary_none), shown.getSummary());
    }

    @Test
    public void chipSwitch_showsForTheOnDeviceModelOfABuildWithTheChip()
    {
        provider(LlmProviderPreferences.VALUE_LOCAL);
        assertFalse(open(12_000_000_000L).findPreference(LocalChip.KEY).isVisible());
        SwitchPreferenceCompat chip = open(new Engine(12_000_000_000L, true)).findPreference(LocalChip.KEY);
        assertTrue(chip.isVisible());
        assertTrue("on by itself", chip.isChecked());
        assertEquals(app.getString(R.string.local_chip_untried), chip.getSummary());

        provider(LlmProviderPreferences.VALUE_OPENAI);
        assertFalse(open(new Engine(12_000_000_000L, true)).findPreference(LocalChip.KEY).isVisible());
    }

    @Test
    public void chipSwitch_offAndOnTriesARefusedChipAgain()
    {
        provider(LlmProviderPreferences.VALUE_LOCAL);
        LocalChip.refuse(app, "v1", LocalChip.Refusal.CRASHED);
        SwitchPreferenceCompat chip = open(new Engine(12_000_000_000L, true)).findPreference(LocalChip.KEY);
        assertTrue(chip.getSummary().toString().contains(app.getString(R.string.local_chip_refused_crashed)));

        chip.performClick();
        assertEquals(app.getString(R.string.local_chip_off), chip.getSummary());
        assertFalse(LocalChip.mayUse(app, "v1"));
        chip.performClick();
        assertEquals(app.getString(R.string.local_chip_untried), chip.getSummary());
        assertTrue(LocalChip.mayUse(app, "v1"));
    }

    @Test
    public void theNewModelIsUsedAtOnce_andTheOtherCanBeChosen() throws IOException
    {
        put(QAT);
        put(PRUNED);
        Preference row = row(open(12_000_000_000L));
        assertTrue(row.getSummary().toString().startsWith(PRUNED));

        row.performClick();
        AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
        assertEquals(2, dialog.getListView().getCount());
        assertEquals("the file in use is marked", 0, dialog.getListView().getCheckedItemPosition());
        dialog.getListView().performItemClick(null, 1, 1);
        shadowOf(Looper.getMainLooper()).idle();

        assertFalse(dialog.isShowing());
        assertEquals(QAT, LocalModelFiles.chosen(app).getName());
        assertTrue(row.getSummary().toString().startsWith(QAT));
    }

    @Test
    public void withoutAFile_choosingTheEngineOffersToAddOne() throws Exception
    {
        SettingsFragment fragment = open(12_000_000_000L);
        ListPreference provider = fragment.findPreference(LlmProviderPreferences.KEY_PROVIDER);
        assertNotNull(provider);
        assertFalse(provider.callChangeListener(LlmProviderPreferences.VALUE_LOCAL));
        AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();

        Intent picker = shadowOf(activity).getNextStartedActivityForResult().intent;
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, picker.getAction());
        assertEquals("*/*", picker.getType());
    }

    @Test
    public void aPickedFile_isCopied_andUsed_andABadOneIsRefused() throws Exception
    {
        put(QAT);
        Preference row = row(open(12_000_000_000L));
        File download = new File(app.getCacheDir(), PRUNED);
        Files.write(download.toPath(), "GGUF and the rest".getBytes(StandardCharsets.US_ASCII));
        add(row, download);
        assertEquals(PRUNED, LocalModelFiles.chosen(app).getName());
        assertEquals(17, LocalModelFiles.chosen(app).length());
        assertTrue(row.getSummary().toString().startsWith(PRUNED));
        assertEquals(app.getString(R.string.local_model_added, PRUNED), ShadowToast.getTextOfLatestToast());

        File book = new File(app.getCacheDir(), "book.epub");
        Files.write(book.toPath(), "PK a book".getBytes(StandardCharsets.US_ASCII));
        add(row, book);
        assertTrue(row.getSummary().toString().contains("not a .gguf model file"));
        assertEquals("the model in use stays", PRUNED, LocalModelFiles.chosen(app).getName());
    }

    @Test
    public void anAddOn_leavesTheModelInUse_andTheRowSaysWhatItIsFor() throws Exception
    {
        put(QAT);
        File dir = LocalModelFiles.dir(app);
        File model = GgufFixture.model(new File(dir, PRUNED), "trained weights");
        Preference row = row(open(12_000_000_000L));
        String timing = app.getString(R.string.model_step_timing);
        assertFalse(row.getSummary().toString().contains(timing));

        String name = "dramaturg-e4b-addon-timing.gguf";
        add(row, GgufFixture.addOn(new File(app.getCacheDir(), name), "timing", model));
        assertEquals(model, LocalModelFiles.chosen(app));
        assertEquals(app.getString(R.string.local_model_summary_add_ons, PRUNED, LocalModelCheck.gb(model.length()),
                timing), row.getSummary().toString());
        assertEquals(app.getString(R.string.local_model_add_on_added, name), ShadowToast.getTextOfLatestToast());

        row.performClick();
        AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
        assertEquals("an add-on is not offered as a model", 2, dialog.getListView().getCount());
        dialog.getListView().performItemClick(null, 1, 1);
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(row.getSummary().toString().startsWith(QAT));
        assertFalse("another model, without it", row.getSummary().toString().contains(timing));

        add(row, new File(app.getCacheDir(), name));
        assertEquals(QAT, LocalModelFiles.chosen(app).getName());
        assertEquals(app.getString(R.string.local_model_add_on_unused, name), ShadowToast.getTextOfLatestToast());
    }

    /** Taps the row, "Add a file", answers the picker with {@code file} and waits for the copy. */
    private void add(Preference row, File file) throws InterruptedException
    {
        row.performClick();
        ((AlertDialog) ShadowDialog.getLatestDialog()).getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        org.robolectric.shadows.ShadowActivity.IntentForResult request = shadowOf(activity).getNextStartedActivityForResult();
        assertNull(shadowOf(activity).getNextStartedActivityForResult());
        shadowOf(activity).receiveResult(request.intent, android.app.Activity.RESULT_OK,
                new Intent().setData(Uri.fromFile(file)));
        assertFalse("no second copy while one runs", row.isEnabled());
        for (int i = 0; i < 200 && !row.isEnabled(); i++)
        {
            Thread.sleep(20);
            shadowOf(Looper.getMainLooper()).idle();
        }
        assertTrue("the copy ended", row.isEnabled());
    }
}
