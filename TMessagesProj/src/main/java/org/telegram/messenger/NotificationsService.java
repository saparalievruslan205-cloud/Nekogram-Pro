/*
 * This is the source code of Telegram for Android v. 1.3.x.
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 *
 * Copyright Nikolai Kudashov, 2013-2018.
 */

package org.telegram.messenger;

import android.app.ForegroundServiceStartNotAllowedException;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

import androidx.annotation.VisibleForTesting;
import androidx.core.app.NotificationCompat;

import org.telegram.ui.LaunchActivity;

import java.util.concurrent.atomic.AtomicInteger;

import tw.nekomimi.nekogram.nexus.push.NexusPushConfig;
import tw.nekomimi.nekogram.nexus.push.NexusPushWatchdog;

public class NotificationsService extends Service {

    public static final String CHANNEL_ID = "nexus_push_service";
    public static final int NOTIFICATION_ID = 0x4E5801;
    public static final String EXTRA_STARTED_AS_FOREGROUND = "nexus_started_as_foreground";

    @VisibleForTesting
    static final long INITIAL_FOREGROUND_RETRY_DELAY_MS = 15_000L;
    @VisibleForTesting
    static final long MAX_FOREGROUND_RETRY_DELAY_MS = 300_000L;
    @VisibleForTesting
    static final int MAX_FOREGROUND_RETRY_ATTEMPTS = 5;

    private static final AtomicInteger foregroundRetryAttempts = new AtomicInteger(0);

    @VisibleForTesting
    enum ForegroundStatus {
        ACTIVE,
        DISABLED,
        FAILED
    }

    private boolean foregroundActive;
    private boolean rejectedDuringCreate;
    private boolean suppressDestroyRestart;

    @VisibleForTesting
    static long computeForegroundRetryDelayMs(int attempt) {
        if (attempt <= 0 || attempt > MAX_FOREGROUND_RETRY_ATTEMPTS) {
            return -1L;
        }
        long delay = INITIAL_FOREGROUND_RETRY_DELAY_MS << Math.min(attempt - 1, 10);
        return Math.min(MAX_FOREGROUND_RETRY_DELAY_MS, delay);
    }

    public static long scheduleForegroundStartRetry(Context context) {
        int attempt = foregroundRetryAttempts.incrementAndGet();
        long retryDelayMs = computeForegroundRetryDelayMs(attempt);
        if (retryDelayMs > 0L && context != null) {
            NexusPushWatchdog.scheduleQuickRestart(context, retryDelayMs);
        }
        return retryDelayMs;
    }

    public static void resetForegroundRetryBackoff() {
        foregroundRetryAttempts.set(0);
    }

    @VisibleForTesting
    static int getForegroundRetryAttemptsForTests() {
        return foregroundRetryAttempts.get();
    }

    @Override
    public void onCreate() {
        super.onCreate();
        ForegroundStatus status = ensureForegroundIfEnabled();
        if (status == ForegroundStatus.FAILED) {
            rejectedDuringCreate = true;
            suppressDestroyRestart = true;
            stopSelf();
            return;
        }
        if (status == ForegroundStatus.DISABLED && !NexusPushConfig.isPushServiceEnabled()) {
            suppressDestroyRestart = true;
            return;
        }
        ApplicationLoader.postInitApplication();
        NexusPushWatchdog.ensurePushConnections(NexusPushConfig.isAggressiveReconnectEnabled());
        NexusPushWatchdog.schedule(this);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (rejectedDuringCreate) {
            rejectedDuringCreate = false;
            suppressDestroyRestart = true;
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        boolean startedAsForeground = intent != null && intent.getBooleanExtra(EXTRA_STARTED_AS_FOREGROUND, false);
        ForegroundStatus status = ensureForegroundIfEnabled();
        if (status == ForegroundStatus.FAILED) {
            suppressDestroyRestart = true;
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        if (status == ForegroundStatus.DISABLED && (startedAsForeground || !NexusPushConfig.isPushServiceEnabled())) {
            suppressDestroyRestart = true;
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        suppressDestroyRestart = false;
        NexusPushWatchdog.ensurePushConnections(NexusPushConfig.isAggressiveReconnectEnabled());
        NexusPushWatchdog.schedule(this);
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        super.onTaskRemoved(rootIntent);
        if (!suppressDestroyRestart) {
            scheduleRestartIfAllowed();
        }
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        foregroundActive = false;
        if (!suppressDestroyRestart) {
            scheduleRestartIfAllowed();
        }
    }

    @VisibleForTesting
    ForegroundStatus ensureForegroundIfEnabled() {
        if (!NexusPushConfig.isEffectiveForegroundPushEnabled()) {
            if (foregroundActive) {
                stopForegroundCompat();
                foregroundActive = false;
            }
            return ForegroundStatus.DISABLED;
        }
        try {
            ensureNotificationChannel();
            Notification notification = buildForegroundNotification();
            startForegroundInternal(NOTIFICATION_ID, notification);
            foregroundActive = true;
            resetForegroundRetryBackoff();
            return ForegroundStatus.ACTIVE;
        } catch (SecurityException e) {
            onForegroundStartRejected(e);
            return ForegroundStatus.FAILED;
        } catch (Throwable e) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && e instanceof ForegroundServiceStartNotAllowedException) {
                onForegroundStartRejected(e);
            } else {
                onForegroundStartRejected(e);
            }
            return ForegroundStatus.FAILED;
        }
    }

    @VisibleForTesting
    void startForegroundInternal(int id, Notification notification) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(id, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING);
        } else {
            startForeground(id, notification);
        }
    }

    private void onForegroundStartRejected(Throwable error) {
        foregroundActive = false;
        android.util.Log.e("NotificationsService", "startForeground fallback", error);
        if (BuildVars.LOGS_ENABLED) {
            FileLog.e("NotificationsService startForeground fallback", error);
        }
        KeepAliveJob.startJob();
        scheduleForegroundStartRetry(this);
    }

    private static String resolveString(int resId, String fallback) {
        try {
            String value = LocaleController.getString(resId);
            if (value != null && !value.isEmpty() && !value.startsWith("LOC_ERR")) {
                return value;
            }
        } catch (Throwable ignored) {
        }
        return fallback;
    }

    private void stopForegroundCompat() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE);
            } else {
                stopForeground(true);
            }
        } catch (Throwable ignored) {
        }
    }

    private void ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return;
        }
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) {
            return;
        }
        NotificationChannel existing = nm.getNotificationChannel(CHANNEL_ID);
        if (existing != null) {
            return;
        }
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                resolveString(R.string.NexusPushChannelName, "Background Notifications"),
                NotificationManager.IMPORTANCE_MIN
        );
        channel.setDescription(resolveString(R.string.NexusPushChannelDescription, "Keeps push connection alive on aggressive battery savers."));
        channel.setShowBadge(false);
        channel.setSound(null, null);
        channel.enableLights(false);
        channel.enableVibration(false);
        channel.setLockscreenVisibility(Notification.VISIBILITY_SECRET);
        nm.createNotificationChannel(channel);
    }

    private Notification buildForegroundNotification() {
        Intent launchIntent = new Intent(this, LaunchActivity.class);
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            pendingFlags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent contentIntent = PendingIntent.getActivity(this, NOTIFICATION_ID, launchIntent, pendingFlags);

        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.notification)
                .setContentTitle(resolveString(R.string.NexusPushNotificationTitle, "NexusGram is listening for messages"))
                .setContentText(resolveString(R.string.NexusPushNotificationText, "Tap to open"))
                .setPriority(NotificationCompat.PRIORITY_MIN)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setVisibility(NotificationCompat.VISIBILITY_SECRET)
                .setOngoing(true)
                .setSilent(true)
                .setShowWhen(false)
                .setContentIntent(contentIntent)
                .build();
    }

    private void scheduleRestartIfAllowed() {
        if (NexusPushWatchdog.isPushServiceAllowed()) {
            try {
                Intent intent = new Intent(NexusPushWatchdog.ACTION_TELEGRAM_START);
                intent.setPackage(getPackageName());
                sendBroadcast(intent);
            } catch (Throwable ignored) {
            }
            NexusPushWatchdog.scheduleQuickRestart(this, 5_000L);
        }
    }
}
