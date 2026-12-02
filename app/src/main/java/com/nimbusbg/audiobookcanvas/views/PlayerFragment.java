package com.nimbusbg.audiobookcanvas.views;

import android.Manifest;
import android.content.ComponentName;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.SeekBar;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.Observer;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.session.MediaController;
import androidx.media3.session.SessionCommand;
import androidx.media3.session.SessionToken;

import com.google.common.util.concurrent.ListenableFuture;
import com.nimbusbg.audiobookcanvas.R;
import com.nimbusbg.audiobookcanvas.data.local.relations.ProjectWithMetadata;
import com.nimbusbg.audiobookcanvas.databinding.FragmentPlayerBinding;
import com.nimbusbg.audiobookcanvas.services.PlaybackService;
import com.nimbusbg.audiobookcanvas.util.BookCloth;
import com.nimbusbg.audiobookcanvas.util.PlaybackPositionStore;
import com.nimbusbg.audiobookcanvas.util.PlaybackQueue;
import com.nimbusbg.audiobookcanvas.util.PlayerCoverFit;
import com.nimbusbg.audiobookcanvas.viewmodelfactories.PlayerViewModelFactory;
import com.nimbusbg.audiobookcanvas.viewmodels.PlayerViewModel;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutionException;

/**
 * The audiobook player screen. Playback itself lives in {@link PlaybackService} (so it
 * survives rotation, screen-off, and leaving the app); this fragment is a thin
 * {@link MediaController} UI over that session: it builds the project's queue of baked
 * block pages (via {@link PlayerViewModel}), submits it with the saved resume point
 * ({@link PlaybackPositionStore}), and mirrors the live player state. If the session is
 * already playing THIS project when the screen (re)opens, it attaches without resetting
 * playback.
 */
public class PlayerFragment extends Fragment
{
    private static final float[] SPEED_STEPS = {0.75f, 1.0f, 1.25f, 1.5f, 2.0f};
    private static final long PROGRESS_TICK_MS = 500;
    private static final int NOTIFICATION_PERMISSION_REQUEST = 4243;

    private FragmentPlayerBinding binding;
    private PlayerViewModel playerViewModel;
    private int projectId;

    @Nullable
    private ListenableFuture<MediaController> controllerFuture;
    @Nullable
    private MediaController controller;

    @Nullable
    private ProjectWithMetadata metadata;
    @Nullable
    private List<PlaybackQueue.PlayableBlock> queue;
    // One queue submission per controller connection; reconnecting re-evaluates whether
    // the live session already holds this project (attach) or needs the queue (submit).
    private boolean queueSubmitted;
    private boolean playWhenConnected;
    private boolean userSeeking;

    // Listening-language dropdown state: the offered codes ("" = original), a guard so
    // programmatic selection doesn't fire the listener, and the forced-reload trio set
    // when the user switches language (the session already holds this project, but the
    // items must be REPLACED with the other language's files — same scene, position 0).
    @Nullable
    private List<String> availableLangCodes;
    private boolean langSpinnerProgrammatic;
    private boolean forceQueueReload;
    private int pendingResumeSceneId = PlaybackPositionStore.NO_BLOCK;
    private boolean pendingResumePlay;

    private final Handler progressHandler = new Handler(Looper.getMainLooper());

    /**
     * Sizes the cover to the height the controls leave, so the whole player fits the screen
     * (any screen, folded or not) without scrolling. Runs after every layout; it only changes
     * the cover when the fit changed, so it settles after one extra pass.
     */
    private final ViewTreeObserver.OnGlobalLayoutListener fitCover = new ViewTreeObserver.OnGlobalLayoutListener()
    {
        @Override
        public void onGlobalLayout()
        {
            if (binding == null)
            {
                return;
            }
            View cover = binding.playerCover;
            int viewport = binding.getRoot().getHeight();
            int restOfColumn = binding.playerColumn.getHeight() - cover.getHeight();
            if (viewport <= 0 || restOfColumn <= 0)
            {
                return;
            }
            int height = PlayerCoverFit.coverHeight(viewport, restOfColumn,
                    getResources().getDimensionPixelSize(R.dimen.player_cover_min_height),
                    getResources().getDimensionPixelSize(R.dimen.player_cover_height));
            ViewGroup.LayoutParams lp = cover.getLayoutParams();
            if (lp.height != height)
            {
                lp.height = height;
                cover.setLayoutParams(lp);
            }
        }
    };
    private final Runnable progressTick = new Runnable()
    {
        @Override
        public void run()
        {
            updateProgress();
            progressHandler.postDelayed(this, PROGRESS_TICK_MS);
        }
    };

    private final Player.Listener playerListener = new Player.Listener()
    {
        @Override
        public void onIsPlayingChanged(boolean isPlaying)
        {
            updatePlayPauseIcon();
        }

        @Override
        public void onMediaItemTransition(@Nullable MediaItem mediaItem, int reason)
        {
            updateBlockIndicator();
            updateProgress();
        }

        @Override
        public void onPlaybackStateChanged(int playbackState)
        {
            updateProgress();
            updatePlayPauseIcon();
        }

        @Override
        public void onPlaybackParametersChanged(@NonNull PlaybackParameters playbackParameters)
        {
            updateSpeedLabel(playbackParameters.speed);
        }
    };

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState)
    {
        binding = FragmentPlayerBinding.inflate(inflater, container, false);
        binding.getRoot().getViewTreeObserver().addOnGlobalLayoutListener(fitCover);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState)
    {
        super.onViewCreated(view, savedInstanceState);

        projectId = requireArguments().getInt("projectID");
        playerViewModel = new ViewModelProvider(this,
                new PlayerViewModelFactory(requireActivity().getApplication(), projectId))
                .get(PlayerViewModel.class);

        // The media notification is the whole point of background playback — ask for the
        // (API 33+) permission up front, same pattern as TextPreparationFragment.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED)
        {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},
                    NOTIFICATION_PERMISSION_REQUEST);
        }

        playerViewModel.getProjectMetadata().observe(getViewLifecycleOwner(), new Observer<ProjectWithMetadata>()
        {
            @Override
            public void onChanged(ProjectWithMetadata projectWithMetadata)
            {
                metadata = projectWithMetadata;
                if (metadata != null && binding != null)
                {
                    String title = metadata.audiobookData.getBookTitle();
                    if (title == null || title.trim().isEmpty())
                    {
                        title = metadata.project.getProjectName();
                    }
                    binding.bookTitle.setText(title);
                    binding.bookAuthor.setText(metadata.audiobookData.getAuthor());
                    binding.playerCover.setCardBackgroundColor(BookCloth.forProject(requireContext(), projectId));
                    binding.playerMonogram.setText(BookCloth.monogram(title));
                }
                maybeSubmitQueue();
            }
        });

        playerViewModel.getPlayableQueue().observe(getViewLifecycleOwner(), new Observer<List<PlaybackQueue.PlayableBlock>>()
        {
            @Override
            public void onChanged(List<PlaybackQueue.PlayableBlock> playableBlocks)
            {
                queue = playableBlocks;
                maybeSubmitQueue();
            }
        });

        // Listening-language dropdown: offered whenever more than one language has baked
        // pages ("" = original). Selecting one persists the per-project choice and
        // force-reloads the session's items with that language's files.
        playerViewModel.getAvailableLanguages().observe(getViewLifecycleOwner(), langs -> {
            if (binding == null) { return; }
            availableLangCodes = langs;
            if (langs == null || langs.size() < 2)
            {
                binding.playerLanguageSpinner.setVisibility(View.GONE);
                return;
            }
            List<String> labels = new ArrayList<>();
            for (String code : langs)
            {
                labels.add(langLabel(code));
            }
            android.widget.ArrayAdapter<String> adapter = new android.widget.ArrayAdapter<>(
                    requireContext(), android.R.layout.simple_spinner_item, labels);
            adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
            langSpinnerProgrammatic = true;
            binding.playerLanguageSpinner.setAdapter(adapter);
            String selected = playerViewModel.getSelectedLanguage();
            int index = selected != null ? langs.indexOf(selected) : -1;
            if (index >= 0)
            {
                binding.playerLanguageSpinner.setSelection(index, false);
            }
            binding.playerLanguageSpinner.setVisibility(View.VISIBLE);
        });

        binding.playerLanguageSpinner.setOnItemSelectedListener(
                new android.widget.AdapterView.OnItemSelectedListener()
        {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> parent, View view,
                                       int position, long id)
            {
                // Adapter (re)binds fire a selection callback — swallow exactly one.
                if (langSpinnerProgrammatic)
                {
                    langSpinnerProgrammatic = false;
                    return;
                }
                if (availableLangCodes == null || position >= availableLangCodes.size())
                {
                    return;
                }
                String code = availableLangCodes.get(position);
                if (code.equals(playerViewModel.getSelectedLanguage()))
                {
                    return;
                }
                onLanguagePicked(code);
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> parent)
            {
            }
        });

        binding.playPauseBtn.setOnClickListener(new View.OnClickListener()
        {
            @Override
            public void onClick(View v)
            {
                onPlayPauseClicked();
            }
        });
        binding.previousSceneBtn.setOnClickListener(new View.OnClickListener()
        {
            @Override
            public void onClick(View v)
            {
                if (controller != null)
                {
                    // Jump to the previous scene page in the queue (no-op at the first).
                    controller.seekToPreviousMediaItem();
                }
            }
        });
        binding.nextSceneBtn.setOnClickListener(new View.OnClickListener()
        {
            @Override
            public void onClick(View v)
            {
                if (controller != null)
                {
                    // Jump to the next scene page in the queue (no-op at the last).
                    controller.seekToNextMediaItem();
                }
            }
        });
        binding.rewindBtn.setOnClickListener(new View.OnClickListener()
        {
            @Override
            public void onClick(View v)
            {
                if (controller != null)
                {
                    controller.seekBack();
                }
            }
        });
        binding.forwardBtn.setOnClickListener(new View.OnClickListener()
        {
            @Override
            public void onClick(View v)
            {
                if (controller != null)
                {
                    controller.seekForward();
                }
            }
        });
        binding.stopBtn.setOnClickListener(new View.OnClickListener()
        {
            @Override
            public void onClick(View v)
            {
                onStopClicked();
            }
        });
        binding.speedBtn.setOnClickListener(new View.OnClickListener()
        {
            @Override
            public void onClick(View v)
            {
                onSpeedClicked();
            }
        });

        binding.playerSeekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener()
        {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser)
            {
                if (fromUser && binding != null)
                {
                    binding.elapsedTime.setText(formatTime(progress));
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar)
            {
                userSeeking = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar)
            {
                userSeeking = false;
                if (controller != null)
                {
                    controller.seekTo(seekBar.getProgress());
                }
            }
        });

        setControlsEnabled(false);
        updateSpeedLabel(PlaybackPositionStore.getSavedSpeed(requireContext(), projectId));
    }

    @Override
    public void onStart()
    {
        super.onStart();
        connectController();
    }

    @Override
    public void onStop()
    {
        // Only the UI detaches — the service keeps playing (or sits paused with its
        // notification). The next onStart reconnects and re-attaches to the live state.
        progressHandler.removeCallbacks(progressTick);
        disconnectController();
        super.onStop();
    }

    @Override
    public void onDestroyView()
    {
        binding.getRoot().getViewTreeObserver().removeOnGlobalLayoutListener(fitCover);
        super.onDestroyView();
        binding = null;
    }

    // ---- controller lifecycle ----

    private void connectController()
    {
        if (controllerFuture != null)
        {
            return;
        }
        SessionToken sessionToken = new SessionToken(requireContext(),
                new ComponentName(requireContext(), PlaybackService.class));
        controllerFuture = new MediaController.Builder(requireContext(), sessionToken).buildAsync();
        final ListenableFuture<MediaController> future = controllerFuture;
        future.addListener(new Runnable()
        {
            @Override
            public void run()
            {
                if (future != controllerFuture)
                {
                    return; // released while connecting
                }
                try
                {
                    controller = future.get();
                }
                catch (ExecutionException | InterruptedException ex)
                {
                    return;
                }
                controller.addListener(playerListener);
                maybeSubmitQueue();
                updateAllUi();
                progressHandler.removeCallbacks(progressTick);
                progressHandler.postDelayed(progressTick, PROGRESS_TICK_MS);
            }
        }, ContextCompat.getMainExecutor(requireContext()));
    }

    private void disconnectController()
    {
        if (controller != null)
        {
            controller.removeListener(playerListener);
        }
        if (controllerFuture != null)
        {
            MediaController.releaseFuture(controllerFuture);
        }
        controllerFuture = null;
        controller = null;
        queueSubmitted = false;
    }

    /**
     * Hand the session this project's queue once the controller, the project metadata,
     * and the playable blocks are all available. If the session already holds this
     * project (e.g. reopening the screen while it plays in the background), attach
     * without resetting; otherwise submit the queue positioned at the saved resume point.
     */
    private void maybeSubmitQueue()
    {
        if (binding == null || controller == null || metadata == null || queue == null || queueSubmitted)
        {
            return;
        }

        if (queue.isEmpty())
        {
            binding.emptyState.setVisibility(View.VISIBLE);
            setControlsEnabled(false);
            return;
        }
        binding.emptyState.setVisibility(View.GONE);
        setControlsEnabled(true);

        queueSubmitted = true;

        MediaItem current = controller.getCurrentMediaItem();
        int sessionProject = -1;
        if (current != null && current.mediaMetadata.extras != null)
        {
            sessionProject = current.mediaMetadata.extras.getInt(PlaybackPositionStore.EXTRA_PROJECT_ID, -1);
        }
        // A language switch must REPLACE the session's items even though it already
        // holds this project — the files themselves changed.
        boolean sessionHasThisProject = !forceQueueReload
                && sessionProject == projectId && controller.getMediaItemCount() > 0;

        if (!sessionHasThisProject)
        {
            float savedSpeed = PlaybackPositionStore.getSavedSpeed(requireContext(), projectId);
            int savedBlockId;
            long savedPositionMs;
            if (forceQueueReload)
            {
                // Language switch: stay on the scene that was playing, but from its
                // start — the other language's page has a different duration.
                savedBlockId = pendingResumeSceneId;
                savedPositionMs = 0;
            }
            else
            {
                savedBlockId = PlaybackPositionStore.getSavedBlockId(requireContext(), projectId);
                savedPositionMs = PlaybackPositionStore.getSavedPositionMs(requireContext(), projectId);
            }

            int startIndex = PlaybackQueue.indexOfBlock(queue, savedBlockId);
            if (savedBlockId == PlaybackPositionStore.NO_BLOCK
                    || queue.get(startIndex).blockId != savedBlockId)
            {
                savedPositionMs = 0; // saved block no longer playable — start that book over
            }

            controller.setMediaItems(buildMediaItems(), startIndex, savedPositionMs);
            controller.setPlaybackSpeed(savedSpeed);
            controller.prepare();
            if (forceQueueReload && pendingResumePlay)
            {
                controller.play();
            }
        }
        forceQueueReload = false;
        pendingResumeSceneId = PlaybackPositionStore.NO_BLOCK;
        pendingResumePlay = false;

        if (playWhenConnected)
        {
            playWhenConnected = false;
            controller.play();
        }

        updateAllUi();
    }

    /** The user picked a listening language: capture where playback is, then reload. */
    private void onLanguagePicked(String code)
    {
        pendingResumeSceneId = PlaybackPositionStore.NO_BLOCK;
        pendingResumePlay = false;
        if (controller != null && controller.getCurrentMediaItem() != null)
        {
            try
            {
                pendingResumeSceneId = Integer.parseInt(controller.getCurrentMediaItem().mediaId);
            }
            catch (NumberFormatException ignored)
            {
                // foreign media id — start the book over in the new language
            }
            pendingResumePlay = controller.isPlaying();
        }
        forceQueueReload = true;
        queueSubmitted = false;
        playerViewModel.setPlaybackLanguage(code);
    }

    /** Friendly dropdown label for a language code ("" = the original book language). */
    private String langLabel(String code)
    {
        if (code == null || code.isEmpty())
        {
            return getString(R.string.player_lang_original);
        }
        if ("bg_BG".equals(code))
        {
            return getString(R.string.translate_language_option_bulgarian);
        }
        if ("fr_FR".equals(code))
        {
            return getString(R.string.translate_language_option_french);
        }
        return code;
    }

    private List<MediaItem> buildMediaItems()
    {
        List<MediaItem> items = new ArrayList<>();
        if (queue == null || metadata == null)
        {
            return items;
        }
        String bookTitle = metadata.audiobookData.getBookTitle();
        String author = metadata.audiobookData.getAuthor();
        for (int i = 0; i < queue.size(); i++)
        {
            PlaybackQueue.PlayableBlock block = queue.get(i);
            Bundle extras = new Bundle();
            extras.putInt(PlaybackPositionStore.EXTRA_PROJECT_ID, projectId);
            MediaMetadata mediaMetadata = new MediaMetadata.Builder()
                    .setTitle(bookTitle)
                    .setArtist(author)
                    .setSubtitle(getString(R.string.player_block_indicator, i + 1, queue.size()))
                    .setTrackNumber(i + 1)
                    .setTotalTrackCount(queue.size())
                    .setExtras(extras)
                    .build();
            items.add(new MediaItem.Builder()
                    // mediaId == block id; PlaybackService parses it back for the resume point.
                    .setMediaId(String.valueOf(block.blockId))
                    .setUri(Uri.fromFile(block.audioFile))
                    .setMediaMetadata(mediaMetadata)
                    .build());
        }
        return items;
    }

    // ---- user actions ----

    private void onPlayPauseClicked()
    {
        if (controller == null)
        {
            // In-app Stop (or the notification X) tore the session down — reconnect and
            // resume from the just-saved position once the queue is resubmitted.
            playWhenConnected = true;
            connectController();
            return;
        }
        if (controller.isPlaying())
        {
            controller.pause();
        }
        else
        {
            if (controller.getPlaybackState() == Player.STATE_IDLE)
            {
                controller.prepare();
            }
            else if (controller.getPlaybackState() == Player.STATE_ENDED)
            {
                controller.seekTo(0, 0);
            }
            controller.play();
        }
    }

    private void onStopClicked()
    {
        if (controller == null)
        {
            return;
        }
        // Same path as the notification's X: the service saves the resume point, stops
        // playback (dropping its wake lock), removes the notification, and stops itself.
        // The released session disconnects this controller; playing again reconnects.
        controller.sendCustomCommand(
                new SessionCommand(PlaybackService.CMD_STOP_PLAYBACK, Bundle.EMPTY), Bundle.EMPTY);
        disconnectController();
        progressHandler.removeCallbacks(progressTick);
        if (binding != null)
        {
            binding.playPauseBtn.setIconResource(R.drawable.ic_play_arrow);
            binding.playerSeekBar.setProgress(0);
            binding.elapsedTime.setText(R.string.player_time_placeholder);
        }
    }

    private void onSpeedClicked()
    {
        float currentSpeed = controller != null
                ? controller.getPlaybackParameters().speed
                : PlaybackPositionStore.getSavedSpeed(requireContext(), projectId);
        // Next step in the cycle (tolerant of any stored float): first step strictly
        // above the current speed, wrapping to the slowest.
        float nextSpeed = SPEED_STEPS[0];
        for (float step : SPEED_STEPS)
        {
            if (step > currentSpeed + 0.01f)
            {
                nextSpeed = step;
                break;
            }
        }
        if (controller != null)
        {
            controller.setPlaybackSpeed(nextSpeed);
        }
        PlaybackPositionStore.saveSpeed(requireContext(), projectId, nextSpeed);
        updateSpeedLabel(nextSpeed);
    }

    // ---- UI state ----

    private void setControlsEnabled(boolean enabled)
    {
        if (binding == null)
        {
            return;
        }
        binding.playPauseBtn.setEnabled(enabled);
        binding.previousSceneBtn.setEnabled(enabled);
        binding.nextSceneBtn.setEnabled(enabled);
        binding.rewindBtn.setEnabled(enabled);
        binding.forwardBtn.setEnabled(enabled);
        binding.stopBtn.setEnabled(enabled);
        binding.speedBtn.setEnabled(enabled);
        binding.playerSeekBar.setEnabled(enabled);
    }

    private void updateAllUi()
    {
        updatePlayPauseIcon();
        updateBlockIndicator();
        updateProgress();
        if (controller != null)
        {
            updateSpeedLabel(controller.getPlaybackParameters().speed);
        }
    }

    private void updatePlayPauseIcon()
    {
        if (binding == null)
        {
            return;
        }
        boolean playing = controller != null && controller.isPlaying();
        binding.playPauseBtn.setIconResource(playing ? R.drawable.ic_pause : R.drawable.ic_play_arrow);
    }

    private void updateBlockIndicator()
    {
        if (binding == null || controller == null || controller.getMediaItemCount() == 0)
        {
            return;
        }
        binding.blockIndicator.setText(getString(R.string.player_block_indicator,
                controller.getCurrentMediaItemIndex() + 1, controller.getMediaItemCount()));
    }

    private void updateProgress()
    {
        if (binding == null || controller == null || userSeeking)
        {
            return;
        }
        long duration = controller.getDuration();
        if (duration < 0)
        {
            return; // C.TIME_UNSET — not ready yet
        }
        binding.playerSeekBar.setMax((int) duration);
        binding.playerSeekBar.setProgress((int) controller.getCurrentPosition());
        binding.elapsedTime.setText(formatTime(controller.getCurrentPosition()));
        binding.totalTime.setText(formatTime(duration));
    }

    private void updateSpeedLabel(float speed)
    {
        if (binding == null)
        {
            return;
        }
        // "1.0×", "1.25×" — drop a trailing zero only past the first decimal.
        String value = String.format(Locale.US, "%.2f", speed);
        if (value.endsWith("0"))
        {
            value = value.substring(0, value.length() - 1);
        }
        binding.speedBtn.setText(getString(R.string.player_speed_format, value));
    }

    private static String formatTime(long millis)
    {
        long totalSeconds = Math.max(0, millis) / 1000;
        long hours = totalSeconds / 3600;
        long minutes = (totalSeconds % 3600) / 60;
        long seconds = totalSeconds % 60;
        if (hours > 0)
        {
            return String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds);
        }
        return String.format(Locale.US, "%d:%02d", minutes, seconds);
    }
}
