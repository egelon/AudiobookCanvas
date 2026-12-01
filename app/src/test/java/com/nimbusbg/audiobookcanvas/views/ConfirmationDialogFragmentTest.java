package com.nimbusbg.audiobookcanvas.views;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertTrue;

import android.app.Dialog;
import android.os.Bundle;
import android.widget.TextView;

import androidx.fragment.app.FragmentActivity;

import com.nimbusbg.audiobookcanvas.R;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;

/**
 * The confirmation dialog can carry a message made at run time (the delete dialogs name the
 * projects they delete), and keeps it when the screen is rebuilt, as it keeps a fixed one.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class ConfirmationDialogFragmentTest
{
    private static final String TAG = "confirm";
    private static final String NAMED = "“New Project” — dune.epub, 42 scenes\n\nDelete this project?";

    /** The app's theme set before the views exist, also when the activity is rebuilt. */
    public static class ThemedActivity extends FragmentActivity
    {
        @Override
        protected void onCreate(Bundle savedInstanceState)
        {
            setTheme(R.style.Theme_AudiobookCanvas);
            super.onCreate(savedInstanceState);
        }
    }

    @Test
    public void aMessageMadeAtRunTime_isTheDialogsText()
    {
        ActivityController<ThemedActivity> controller = Robolectric.buildActivity(ThemedActivity.class).setup();

        show(controller.get(), ConfirmationDialogFragment.newInstance("request",
                R.string.delete_project_dialog_title, NAMED, R.string.action_delete, R.string.action_cancel));

        assertEquals(NAMED, messageOf(controller.get()));
    }

    @Test
    public void aMessageMadeAtRunTime_survivesARebuiltScreen()
    {
        ActivityController<ThemedActivity> controller = Robolectric.buildActivity(ThemedActivity.class).setup();
        ThemedActivity before = controller.get();
        show(before, ConfirmationDialogFragment.newInstance("request",
                R.string.delete_project_dialog_title, NAMED, R.string.action_delete, R.string.action_cancel));

        controller.recreate();

        assertNotSame(before, controller.get());
        assertEquals(NAMED, messageOf(controller.get()));
    }

    @Test
    public void aFixedMessage_isStillShown()
    {
        ActivityController<ThemedActivity> controller = Robolectric.buildActivity(ThemedActivity.class).setup();

        show(controller.get(), ConfirmationDialogFragment.newInstance("request",
                R.string.clear_audio_cache_dialog_title, R.string.clear_audio_cache_dialog_message,
                R.string.action_clear_cache, R.string.action_cancel));

        assertEquals(controller.get().getString(R.string.clear_audio_cache_dialog_message),
                messageOf(controller.get()));
    }

    private static void show(FragmentActivity activity, ConfirmationDialogFragment dialog)
    {
        dialog.show(activity.getSupportFragmentManager(), TAG);
        activity.getSupportFragmentManager().executePendingTransactions();
    }

    /** The message of the confirmation dialog the activity is showing now. */
    private static String messageOf(FragmentActivity activity)
    {
        ConfirmationDialogFragment shown = (ConfirmationDialogFragment)
                activity.getSupportFragmentManager().findFragmentByTag(TAG);
        assertNotNull("the dialog is part of the screen", shown);
        Dialog dialog = shown.getDialog();
        assertNotNull(dialog);
        assertTrue(dialog.isShowing());
        TextView message = dialog.findViewById(android.R.id.message);
        assertNotNull(message);
        return message.getText().toString();
    }
}
