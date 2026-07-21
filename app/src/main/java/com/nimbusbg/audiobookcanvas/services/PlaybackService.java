package com.nimbusbg.audiobookcanvas.services;

import android.app.PendingIntent;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.core.app.NotificationManagerCompat;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.session.CommandButton;
import androidx.media3.session.DefaultMediaNotificationProvider;
import androidx.media3.session.MediaSession;
import androidx.media3.session.MediaSessionService;
import androidx.media3.session.SessionCommand;
import androidx.media3.session.SessionCommands;
import androidx.media3.session.SessionResult;

import com.google.common.collect.ImmutableList;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import com.nimbusbg.audiobookcanvas.R;
import com.nimbusbg.audiobookcanvas.util.PlaybackPositionStore;
import com.nimbusbg.audiobookcanvas.views.MainActivity;

/**
 * Background audiobook player. {@code PlayerFragment} hands the session a queue of the
 * project's baked per-block pages (via a {@code MediaController}); this service owns the
 * {@link ExoPlayer} so playback survives screen-off, rotation, and leaving the app.
 *
 * <p>Contract highlights:</p>
 * <ul>
 *   <li><b>Foreground/media notification</b> — Media3 posts a media-style notification
 *       (id {@link #NOTIFICATION_ID} — {@code ProcessingService} owns 1001) and runs the
 *       service foreground while playing, so the ongoing notification cannot be swiped
 *       away or removed by clear-all. The user stops playback ONLY via the notification's
 *       X button ({@link #CMD_STOP_PLAYBACK}), which saves the resume point, stops the
 *       player, removes the notification, and stops the service.</li>
 *   <li><b>Wake locks</b> — {@link C#WAKE_MODE_LOCAL} makes ExoPlayer hold a partial wake
 *       lock ONLY while actually playing; pause/stop drop it, and {@code onDestroy}'s
 *       {@code player.release()} is the hard guarantee that no player wake lock survives
 *       the notification's removal.</li>
 *   <li><b>Resume point</b> — the current (project, block, position, speed) is persisted
 *       to {@link PlaybackPositionStore} every {@link #SAVE_INTERVAL_MS} while playing and
 *       on every pause/transition; a run to the end clears it.</li>
 * </ul>
 */
@OptIn(markerClass = UnstableApi.class)
public class PlaybackService extends MediaSessionService
{
    /** Seek back 10s — session command so it renders as a notification button. */
    public static final String CMD_REWIND_10 = "com.nimbusbg.audiobookcanvas.action.PLAYBACK_REWIND_10";
    /** Seek forward 10s — session command so it renders as a notification button. */
    public static final String CMD_FORWARD_10 = "com.nimbusbg.audiobookcanvas.action.PLAYBACK_FORWARD_10";
    /** The X button: save position, stop playback, dismiss notification, stop service. */
    public static final String CMD_STOP_PLAYBACK = "com.nimbusbg.audiobookcanvas.action.PLAYBACK_STOP";

    public static final long SEEK_INCREMENT_MS = 10_000;

    // ProcessingService uses 1001; notification ids are app-global, so keep these apart.
    private static final int NOTIFICATION_ID = 2001;
    private static final String CHANNEL_ID = "audiobook_playback";
    private static final long SAVE_INTERVAL_MS = 5_000;

    @Nullable
    private ExoPlayer player;
    @Nullable
    private MediaSession mediaSession;

    private final Handler saveHandler = new Handler(Looper.getMainLooper());
    private final Runnable periodicSave = new Runnable()
    {
        @Override
        public void run()
        {
            savePosition();
            saveHandler.postDelayed(this, SAVE_INTERVAL_MS);
        }
    };

    @Override
    public void onCreate()
    {
        super.onCreate();

        player = new ExoPlayer.Builder(this)
                // Speech content + real audio focus handling (pause for calls/other media).
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                        .build(), /* handleAudioFocus= */ true)
                .setHandleAudioBecomingNoisy(true) // pause when headphones unplug
                // Partial wake lock held ONLY while playing (local files, no wifi lock
                // needed) — released automatically on pause/stop/release.
                .setWakeMode(C.WAKE_MODE_LOCAL)
                .setSeekBackIncrementMs(SEEK_INCREMENT_MS)
                .setSeekForwardIncrementMs(SEEK_INCREMENT_MS)
                .build();

        player.addListener(new Player.Listener()
        {
            @Override
            public void onIsPlayingChanged(boolean isPlaying)
            {
                if (isPlaying)
                {
                    saveHandler.removeCallbacks(periodicSave);
                    saveHandler.postDelayed(periodicSave, SAVE_INTERVAL_MS);
                }
                else
                {
                    saveHandler.removeCallbacks(periodicSave);
                    savePosition();
                }
            }

            @Override
            public void onMediaItemTransition(@Nullable MediaItem mediaItem, int reason)
            {
                // Records the fresh block at ~0ms so a kill mid-block resumes at that block.
                savePosition();
            }

            @Override
            public void onPlaybackStateChanged(int playbackState)
            {
                if (playbackState == Player.STATE_ENDED)
                {
                    clearSavedPosition();
                }
            }
        });

        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        PendingIntent sessionActivity = PendingIntent.getActivity(
                this, 0,
                new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                piFlags);

        mediaSession = new MediaSession.Builder(this, player)
                .setSessionActivity(sessionActivity)
                .setCallback(new SessionCallback())
                .build();

        DefaultMediaNotificationProvider notificationProvider =
                new DefaultMediaNotificationProvider.Builder(this)
                        .setNotificationId(NOTIFICATION_ID)
                        .setChannelId(CHANNEL_ID)
                        .setChannelName(R.string.playback_notification_channel_name)
                        .build();
        notificationProvider.setSmallIcon(R.drawable.ic_play_arrow);
        setMediaNotificationProvider(notificationProvider);
    }

    @Nullable
    @Override
    public MediaSession onGetSession(@NonNull MediaSession.ControllerInfo controllerInfo)
    {
        return mediaSession;
    }

    @Override
    public void onDestroy()
    {
        saveHandler.removeCallbacks(periodicSave);
        if (mediaSession != null)
        {
            savePosition(); // last-chance persist (e.g. task removed while paused)
            mediaSession.release();
            mediaSession = null;
        }
        if (player != null)
        {
            // Hard guarantee: releasing the player drops its wake lock and audio focus.
            player.release();
            player = null;
        }
        // Media3 detaches (rather than removes) the notification when playback merely
        // pauses; the service dying must never leave a zombie notification behind.
        NotificationManagerCompat.from(this).cancel(NOTIFICATION_ID);
        super.onDestroy();
    }

    // ---- resume-point persistence ----

    private void savePosition()
    {
        if (player == null)
        {
            return;
        }
        MediaItem item = player.getCurrentMediaItem();
        if (item == null || item.mediaMetadata.extras == null)
        {
            return;
        }
        int projectId = item.mediaMetadata.extras.getInt(PlaybackPositionStore.EXTRA_PROJECT_ID, -1);
        if (projectId < 0)
        {
            return;
        }
        int blockId;
        try
        {
            blockId = Integer.parseInt(item.mediaId); // mediaId == block id (PlayerFragment)
        }
        catch (NumberFormatException ex)
        {
            return;
        }
        PlaybackPositionStore.savePosition(this, projectId, blockId,
                Math.max(0, player.getCurrentPosition()),
                player.getPlaybackParameters().speed);
    }

    private void clearSavedPosition()
    {
        if (player == null)
        {
            return;
        }
        MediaItem item = player.getCurrentMediaItem();
        if (item == null || item.mediaMetadata.extras == null)
        {
            return;
        }
        int projectId = item.mediaMetadata.extras.getInt(PlaybackPositionStore.EXTRA_PROJECT_ID, -1);
        if (projectId >= 0)
        {
            PlaybackPositionStore.clearPosition(this, projectId);
        }
    }

    // ---- session callback: custom commands + notification button layout ----

    private class SessionCallback implements MediaSession.Callback
    {
        @NonNull
        @Override
        public MediaSession.ConnectionResult onConnect(@NonNull MediaSession session,
                                                       @NonNull MediaSession.ControllerInfo controller)
        {
            SessionCommands sessionCommands =
                    MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                            .add(new SessionCommand(CMD_REWIND_10, Bundle.EMPTY))
                            .add(new SessionCommand(CMD_FORWARD_10, Bundle.EMPTY))
                            .add(new SessionCommand(CMD_STOP_PLAYBACK, Bundle.EMPTY))
                            .build();

            if (session.isMediaNotificationController(controller))
            {
                // The notification shows play/pause plus the custom layout below. Drop
                // prev/next so the four buttons the user asked for fit: the block skip
                // commands stay available to the in-app controller.
                Player.Commands playerCommands =
                        MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
                                .removeAll(Player.COMMAND_SEEK_TO_PREVIOUS,
                                        Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                                        Player.COMMAND_SEEK_TO_NEXT,
                                        Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                                .build();
                return new MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                        .setAvailableSessionCommands(sessionCommands)
                        .setAvailablePlayerCommands(playerCommands)
                        .setCustomLayout(ImmutableList.of(
                                commandButton(R.string.player_rewind_10, R.drawable.ic_replay_10, CMD_REWIND_10),
                                commandButton(R.string.player_forward_10, R.drawable.ic_forward_10, CMD_FORWARD_10),
                                commandButton(R.string.player_stop_and_dismiss, R.drawable.ic_close, CMD_STOP_PLAYBACK)))
                        .build();
            }

            return new MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                    .setAvailableSessionCommands(sessionCommands)
                    .build();
        }

        @NonNull
        @Override
        public ListenableFuture<SessionResult> onCustomCommand(@NonNull MediaSession session,
                                                               @NonNull MediaSession.ControllerInfo controller,
                                                               @NonNull SessionCommand customCommand,
                                                               @NonNull Bundle args)
        {
            Player sessionPlayer = session.getPlayer();
            switch (customCommand.customAction)
            {
                case CMD_REWIND_10:
                    sessionPlayer.seekBack();
                    return Futures.immediateFuture(new SessionResult(SessionResult.RESULT_SUCCESS));

                case CMD_FORWARD_10:
                    sessionPlayer.seekForward();
                    return Futures.immediateFuture(new SessionResult(SessionResult.RESULT_SUCCESS));

                case CMD_STOP_PLAYBACK:
                    // The one sanctioned exit: persist the resume point, halt playback
                    // (drops the wake lock + audio focus), then tear the service down —
                    // onDestroy releases everything and removes the notification.
                    savePosition();
                    saveHandler.removeCallbacks(periodicSave);
                    sessionPlayer.stop();
                    sessionPlayer.clearMediaItems();
                    stopSelf();
                    return Futures.immediateFuture(new SessionResult(SessionResult.RESULT_SUCCESS));

                default:
                    return Futures.immediateFuture(new SessionResult(SessionResult.RESULT_ERROR_NOT_SUPPORTED));
            }
        }
    }

    private CommandButton commandButton(int nameRes, int iconRes, String action)
    {
        return new CommandButton.Builder()
                .setDisplayName(getString(nameRes))
                .setIconResId(iconRes)
                .setSessionCommand(new SessionCommand(action, Bundle.EMPTY))
                .build();
    }
}
