package com.nimbusbg.audiobookcanvas.views;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.fragment.app.Fragment;

import com.nimbusbg.audiobookcanvas.R;
import com.nimbusbg.audiobookcanvas.viewmodels.ProjectWithMetadataViewModel;

/**
 * The project screen's "Regenerate ElevenLabs sounds" button. It shows only while the book has
 * stored ElevenLabs sounds; the user confirms first (the dialog names how many and what a rebuy
 * costs); confirming deletes those sounds, rows and files, and nothing another generator stored.
 * The scene jobs after that buy them again: no sound is ever bought again without this choice.
 *
 * <p>View only: the count and the delete belong to the screen's ViewModel
 * ({@link ProjectWithMetadataViewModel#getElevenLabsSoundCount},
 * {@link ProjectWithMetadataViewModel#forgetElevenLabsSounds}), which runs them off the main
 * thread. The button follows the count LiveData, so it changes whenever the count is posted (a
 * refresh, a delete), not only when the screen resumes.</p>
 */
final class RegenerateElevenLabsSection
{
    static final String REQUEST_KEY = "regenerate_elevenlabs_request";
    static final String DIALOG_TAG = "confirm_regenerate_elevenlabs";

    private final Fragment host;
    private final int projectId;
    private final ProjectWithMetadataViewModel model;
    /** The count the button was last shown for; the dialog names it. Main thread only. */
    private int shownCount;

    RegenerateElevenLabsSection(@NonNull Fragment host, @NonNull View button, int projectId,
                                @NonNull ProjectWithMetadataViewModel model)
    {
        this.host = host;
        this.projectId = projectId;
        this.model = model;
        button.setOnClickListener(v -> confirm());
        model.getElevenLabsSoundCount(projectId).observe(host.getViewLifecycleOwner(), count -> {
            shownCount = count == null ? 0 : count;
            button.setVisibility(shownCount > 0 ? View.VISIBLE : View.GONE);
        });
        // Registered on every view (re)creation, so a confirmation still on screen after a rotation
        // delivers its result to the new view.
        host.getChildFragmentManager().setFragmentResultListener(REQUEST_KEY, host.getViewLifecycleOwner(),
                (requestKey, result) -> {
                    if (result.getBoolean(ConfirmationDialogFragment.RESULT_CONFIRMED, false))
                    {
                        regenerate();
                    }
                });
    }

    /** Counts what the book has stored now (scene jobs may have bought sounds since). */
    void refresh()
    {
        model.refreshElevenLabsSoundCount(projectId);
    }

    private void confirm()
    {
        if (host.getChildFragmentManager().findFragmentByTag(DIALOG_TAG) != null)
        {
            return;
        }
        ConfirmationDialogFragment.newInstance(
                REQUEST_KEY,
                R.string.elevenlabs_regenerate_title,
                host.getString(R.string.elevenlabs_regenerate_confirm, shownCount),
                R.string.elevenlabs_regenerate_action,
                R.string.action_cancel
        ).show(host.getChildFragmentManager(), DIALOG_TAG);
    }

    private void regenerate()
    {
        // The application context: the screen may be gone when the delete is done. The new count
        // reaches the button through the LiveData.
        final Context app = host.requireContext().getApplicationContext();
        final Handler main = new Handler(Looper.getMainLooper());
        model.forgetElevenLabsSounds(projectId, () -> main.post(
                () -> Toast.makeText(app, R.string.elevenlabs_regenerate_done, Toast.LENGTH_SHORT).show()));
    }
}
