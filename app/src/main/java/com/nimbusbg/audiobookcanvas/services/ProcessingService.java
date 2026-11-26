package com.nimbusbg.audiobookcanvas.services;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.util.Log;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.lifecycle.Observer;

import com.nimbusbg.audiobookcanvas.R;
import com.nimbusbg.audiobookcanvas.data.repository.ModelActivity;
import com.nimbusbg.audiobookcanvas.util.LlmProviderPreferences;
import com.nimbusbg.audiobookcanvas.util.ModelActivityText;
import com.nimbusbg.audiobookcanvas.util.PhoneThermal;
import com.nimbusbg.audiobookcanvas.views.MainActivity;

/**
 * Foreground service that keeps the long, network-heavy processing pass alive when the
 * screen locks / the app is backgrounded. The orchestration still lives in
 * {@code ProcessTextFileViewModel} (running on its executors in this same process); this
 * service's job is purely to (a) put the process in the foreground so Android does not
 * Doze the radio/CPU out from under those executors, (b) hold a partial {@link
 * PowerManager.WakeLock} so the CPU stays awake with the screen off, and (c) show an
 * ongoing progress notification (also the FGS requirement).
 *
 * <p>Controlled with three intents:
 * <ul>
 *   <li>{@link #ACTION_START} (EXTRA_TOTAL) — start foreground + acquire wake lock.</li>
 *   <li>{@link #ACTION_UPDATE} (EXTRA_PROCESSED, EXTRA_TOTAL) — refresh the notification.</li>
 *   <li>{@link #ACTION_STOP} — release the wake lock and stop.</li>
 * </ul>
 * Use the {@code *Intent(...)} factories so callers never have to know the extras.
 */
public class ProcessingService extends Service {

    private static final String TAG = "ProcessingService";

    public static final String ACTION_START = "com.nimbusbg.audiobookcanvas.action.PROC_START";
    public static final String ACTION_UPDATE = "com.nimbusbg.audiobookcanvas.action.PROC_UPDATE";
    public static final String ACTION_STOP = "com.nimbusbg.audiobookcanvas.action.PROC_STOP";
    // User tapped "Stop" on the notification — stop the DRIVER (via ProcessingController) too.
    public static final String ACTION_STOP_PROCESSING = "com.nimbusbg.audiobookcanvas.action.PROC_STOP_USER";

    private static final String EXTRA_PROCESSED = "processed";
    private static final String EXTRA_TOTAL = "total";
    private static final String EXTRA_CURRENT = "current";

    private static final String CHANNEL_ID = "audiobook_processing";
    private static final int NOTIF_ID = 1001;
    // Safety cap so a crashed/forgotten run can never pin the CPU forever.
    private static final long WAKELOCK_TIMEOUT_MS = 12 * 60 * 60 * 1000L; // 12h (analysis + queued audio overnight)

    @Nullable
    private PowerManager.WakeLock wakeLock;

    public static Intent startIntent(Context ctx, int total) {
        return new Intent(ctx, ProcessingService.class)
                .setAction(ACTION_START)
                .putExtra(EXTRA_TOTAL, total);
    }

    public static Intent updateIntent(Context ctx, int processed, int total, int current) {
        return new Intent(ctx, ProcessingService.class)
                .setAction(ACTION_UPDATE)
                .putExtra(EXTRA_PROCESSED, processed)
                .putExtra(EXTRA_TOTAL, total)
                .putExtra(EXTRA_CURRENT, current);
    }

    public static Intent stopIntent(Context ctx) {
        return new Intent(ctx, ProcessingService.class).setAction(ACTION_STOP);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
        // What the analysis model is doing (free cloud / on-device): refresh the notification when the
        // model loads or a chain step starts / fails. Token ticks are ignored (no notification churn).
        modelObserver = state -> {
            String key = state == null ? "" : state.phase + ":" + state.step + ":" + state.stepIndex;
            // A cool-down pause ticks every second; refresh the notification about every 15 s then, so the
            // heat line stays current without flooding the notification manager.
            if (state != null && state.phase == ModelActivity.Phase.COOLING) {
                key = key + ":" + (state.done / 15);
            }
            if (key.equals(lastModelKey)) {
                return;
            }
            lastModelKey = key;
            if (foreground) {
                NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
                if (nm != null) {
                    nm.notify(NOTIF_ID, buildNotification(lastProcessed, lastTotal, lastCurrent));
                }
            }
        };
        ModelActivity.get().observeForever(modelObserver);
    }

    private Observer<ModelActivity.State> modelObserver;
    private String lastModelKey = "";
    private boolean foreground;
    private int lastProcessed, lastTotal, lastCurrent;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;

        if (ACTION_STOP.equals(action)) {
            releaseWakeLock();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }

        if (ACTION_STOP_PROCESSING.equals(action)) {
            // Stop the actual processing driver, then tear the service down.
            ProcessingController.requestStop();
            releaseWakeLock();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }

        int total = intent != null ? intent.getIntExtra(EXTRA_TOTAL, 0) : 0;
        int processed = intent != null ? intent.getIntExtra(EXTRA_PROCESSED, 0) : 0;
        int current = intent != null ? intent.getIntExtra(EXTRA_CURRENT, 0) : 0;

        acquireWakeLock();
        lastProcessed = processed;
        lastTotal = total;
        lastCurrent = current;
        // startForeground is idempotent — calling it again simply refreshes the notification.
        startForeground(NOTIF_ID, buildNotification(processed, total, current));
        foreground = true;
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        foreground = false;
        if (modelObserver != null) {
            ModelActivity.get().removeObserver(modelObserver);
        }
        releaseWakeLock();
        super.onDestroy();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null; // started service, not bound
    }

    // ---- internals ----

    private void acquireWakeLock() {
        if (wakeLock != null && wakeLock.isHeld()) {
            return;
        }
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm == null) {
            return;
        }
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AudiobookCanvas:processing");
        wakeLock.setReferenceCounted(false);
        wakeLock.acquire(WAKELOCK_TIMEOUT_MS);
        Log.d(TAG, "wake lock acquired");
    }

    private void releaseWakeLock() {
        if (wakeLock != null && wakeLock.isHeld()) {
            wakeLock.release();
            Log.d(TAG, "wake lock released");
        }
        wakeLock = null;
    }

    private void createChannel() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) {
            return;
        }
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                getString(R.string.processing_notification_channel_name),
                NotificationManager.IMPORTANCE_LOW); // low = no sound/peek, just an ongoing status
        channel.setDescription(getString(R.string.processing_notification_channel_desc));
        nm.createNotificationChannel(channel);
    }

    private Notification buildNotification(int processed, int total, int current) {
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            piFlags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent contentIntent = PendingIntent.getActivity(
                this, 0,
                new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                piFlags);

        // "Stop" action — routes to ACTION_STOP_PROCESSING so the driver is stopped too.
        PendingIntent stopIntent = PendingIntent.getService(
                this, 1,
                new Intent(this, ProcessingService.class).setAction(ACTION_STOP_PROCESSING),
                piFlags);

        String text;
        if (total > 0 && current > 0) {
            text = getString(R.string.processing_notification_chunk, current, total);
        } else if (total > 0) {
            text = getString(R.string.processing_notification_progress, processed, total);
        } else {
            text = getString(R.string.processing_notification_preparing);
        }

        // Free cloud / on-device model: add the current step ("On-device Gemma · step 3 of 6: working
        // out who says each line") — a chunk on the phone takes ~20 minutes, the step shows it is alive.
        String modelLine = LlmProviderPreferences.usesChain(this)
                ? ModelActivityText.headline(this, ModelActivity.get().getValue()) : null;
        // On-device model: heat feedback (Android's heat level + battery temperature).
        String heat = LlmProviderPreferences.getProvider(this) == LlmProviderPreferences.Provider.LOCAL
                ? PhoneThermal.describe(this) : null;
        // Collapsed: the chunk + the heat (on-device) or the step (cloud). Expanded: chunk, step, heat.
        String collapsed = heat != null ? text + " · " + heat : modelLine != null ? text + " · " + modelLine : text;
        if (heat != null) {
            modelLine = modelLine != null ? modelLine + "\n" + heat : heat;
        }
        NotificationCompat.Builder b = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle(getString(R.string.processing_notification_title))
                .setContentText(collapsed)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(contentIntent)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .addAction(0, getString(R.string.processing_notification_stop), stopIntent);
        if (modelLine != null) {
            b.setStyle(new NotificationCompat.BigTextStyle().bigText(text + "\n" + modelLine));
        }

        if (total > 0) {
            b.setProgress(total, Math.min(processed, total), false);
        } else {
            b.setProgress(0, 0, true); // indeterminate while preparing
        }
        return b.build();
    }
}
