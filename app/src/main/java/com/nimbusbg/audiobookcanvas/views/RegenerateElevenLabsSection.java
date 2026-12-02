package com.nimbusbg.audiobookcanvas.views;

import android.content.Context;
import android.view.View;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.fragment.app.Fragment;

import com.nimbusbg.audiobookcanvas.R;
import com.nimbusbg.audiobookcanvas.data.repository.ElevenLabsSoundRepository;

import java.util.concurrent.Executor;

/**
 * The project screen's "Regenerate ElevenLabs sounds" button. It shows only while the book has
 * stored ElevenLabs sounds; the user confirms first (the dialog names how many and what a rebuy
 * costs); confirming deletes those sounds, rows and files, and nothing another generator stored.
 * The scene jobs after that buy them again: no sound is ever bought again without this choice.
 *
 * <p>Counting and deleting touch the database and the disk, so they run on the executor given;
 * the result comes back to the main thread through the button.</p>
 */
final class RegenerateElevenLabsSection
{
    static final String REQUEST_KEY = "regenerate_elevenlabs_request";
    static final String DIALOG_TAG = "confirm_regenerate_elevenlabs";

    /** The book's stored ElevenLabs sounds. A seam, so a test hands in a repository over its own database. */
    interface Sounds
    {
        int count(int projectId);

        void forget(int projectId);
    }

    private final Fragment host;
    private final View button;
    private final int projectId;
    private final Sounds sounds;
    private final Executor io;
    /** The count the button was last shown for; the dialog names it. Main thread only. */
    private int shownCount;

    RegenerateElevenLabsSection(@NonNull Fragment host, @NonNull View button, int projectId,
                                @NonNull Sounds sounds, @NonNull Executor io)
    {
        this.host = host;
        this.button = button;
        this.projectId = projectId;
        this.sounds = sounds;
        this.io = io;
        button.setOnClickListener(v -> confirm());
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

    /** The sounds of the real repository, over the app database. */
    static Sounds of(Context context)
    {
        final ElevenLabsSoundRepository repository = new ElevenLabsSoundRepository(context);
        return new Sounds()
        {
            @Override
            public int count(int projectId)
            {
                return repository.countProjectSounds(projectId);
            }

            @Override
            public void forget(int projectId)
            {
                repository.forgetProjectSounds(projectId);
            }
        };
    }

    /** Shows or hides the button for what the book has stored now. */
    void refresh()
    {
        io.execute(() -> {
            final int count = sounds.count(projectId);
            button.post(() -> {
                shownCount = count;
                button.setVisibility(count > 0 ? View.VISIBLE : View.GONE);
            });
        });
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
        // The application context: the screen may be gone when the delete is done.
        final Context app = host.requireContext().getApplicationContext();
        io.execute(() -> {
            sounds.forget(projectId);
            button.post(() -> {
                Toast.makeText(app, R.string.elevenlabs_regenerate_done, Toast.LENGTH_SHORT).show();
                refresh();
            });
        });
    }
}
