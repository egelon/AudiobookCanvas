package com.nimbusbg.audiobookcanvas.views;

import android.app.Dialog;
import android.os.Bundle;

import androidx.annotation.NonNull;
import androidx.fragment.app.DialogFragment;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/**
 * A reusable yes/no confirmation dialog implemented as a {@link DialogFragment} so it
 * survives configuration changes (e.g. rotation) — a plain AlertDialog would be
 * dismissed when the host is recreated. The positive (confirm) outcome is delivered
 * back to the host through the Fragment Result API under the caller-supplied request
 * key, so the host re-receives it after recreation by re-registering its listener.
 *
 * <p>The message is a string resource, or a text made at run time (the delete dialogs name
 * the projects they delete). Both travel in the fragment's arguments, so the text is the
 * same after the host is recreated.</p>
 */
public class ConfirmationDialogFragment extends DialogFragment
{
    private static final String ARG_REQUEST_KEY = "request_key";
    private static final String ARG_TITLE_RES = "title_res";
    private static final String ARG_MESSAGE_RES = "message_res";
    private static final String ARG_MESSAGE_TEXT = "message_text";
    private static final String ARG_POSITIVE_RES = "positive_res";
    private static final String ARG_NEGATIVE_RES = "negative_res";

    /** Boolean result key; true when the user tapped the positive button. */
    public static final String RESULT_CONFIRMED = "confirmed";

    public static ConfirmationDialogFragment newInstance(String requestKey, int titleRes,
                                                         int messageRes, int positiveRes,
                                                         int negativeRes)
    {
        ConfirmationDialogFragment fragment = new ConfirmationDialogFragment();
        Bundle args = new Bundle();
        args.putString(ARG_REQUEST_KEY, requestKey);
        args.putInt(ARG_TITLE_RES, titleRes);
        args.putInt(ARG_MESSAGE_RES, messageRes);
        args.putInt(ARG_POSITIVE_RES, positiveRes);
        args.putInt(ARG_NEGATIVE_RES, negativeRes);
        fragment.setArguments(args);
        return fragment;
    }

    /** As the other {@code newInstance}, with a message made at run time instead of a resource. */
    public static ConfirmationDialogFragment newInstance(String requestKey, int titleRes,
                                                         String message, int positiveRes,
                                                         int negativeRes)
    {
        ConfirmationDialogFragment fragment = newInstance(requestKey, titleRes, 0, positiveRes, negativeRes);
        fragment.requireArguments().putString(ARG_MESSAGE_TEXT, message);
        return fragment;
    }

    @NonNull
    @Override
    public Dialog onCreateDialog(Bundle savedInstanceState)
    {
        Bundle args = requireArguments();
        final String requestKey = args.getString(ARG_REQUEST_KEY);
        final String messageText = args.getString(ARG_MESSAGE_TEXT);
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(requireContext());
        if (messageText != null)
        {
            builder.setMessage(messageText);
        }
        else
        {
            builder.setMessage(args.getInt(ARG_MESSAGE_RES));
        }
        return builder
                .setTitle(args.getInt(ARG_TITLE_RES))
                .setNegativeButton(args.getInt(ARG_NEGATIVE_RES), null)
                .setPositiveButton(args.getInt(ARG_POSITIVE_RES), (dialog, which) -> {
                    Bundle result = new Bundle();
                    result.putBoolean(RESULT_CONFIRMED, true);
                    getParentFragmentManager().setFragmentResult(requestKey, result);
                })
                .create();
    }
}
