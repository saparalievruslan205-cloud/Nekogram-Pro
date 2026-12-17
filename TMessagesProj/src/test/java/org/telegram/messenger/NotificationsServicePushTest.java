package org.telegram.messenger;

import android.app.AlarmManager;
import android.app.Application;
import android.app.Notification;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.UserManager;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlarmManager;
import org.robolectric.shadows.ShadowService;
import org.robolectric.shadows.ShadowUserManager;

import tw.nekomimi.nekogram.nexus.push.NexusPushConfig;
import tw.nekomimi.nekogram.nexus.push.NexusPushWatchdog;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE, application = Application.class)
public class NotificationsServicePushTest {

    private Application app;

    public static class RejectingNotificationsService extends NotificationsService {
        @Override
        void startForegroundInternal(int id, Notification notification) {
            throw new SecurityException("Simulated FGS start rejection");
        }
    }

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        ApplicationLoader.applicationContext = app;
        UserConfig.selectedAccount = 0;
        app.getSharedPreferences(NexusPushConfig.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit();
        app.getSharedPreferences(NexusPushConfig.PREFS_NOTIFICATIONS, Context.MODE_PRIVATE).edit().clear().commit();
        NotificationsService.resetForegroundRetryBackoff();
        ShadowUserManager shadowUserManager = Shadows.shadowOf((UserManager) app.getSystemService(Context.USER_SERVICE));
        shadowUserManager.setUserUnlocked(true);
    }

    @After
    public void tearDown() {
        NotificationsService.resetForegroundRetryBackoff();
        NexusPushWatchdog.cancel(app);
    }

    @Test
    public void foregroundRetryBackoffIsExponentialAndBounded() {
        assertEquals(15_000L, NotificationsService.computeForegroundRetryDelayMs(1));
        assertEquals(30_000L, NotificationsService.computeForegroundRetryDelayMs(2));
        assertEquals(60_000L, NotificationsService.computeForegroundRetryDelayMs(3));
        assertEquals(120_000L, NotificationsService.computeForegroundRetryDelayMs(4));
        assertEquals(240_000L, NotificationsService.computeForegroundRetryDelayMs(5));
        assertEquals(-1L, NotificationsService.computeForegroundRetryDelayMs(6));
        assertEquals(-1L, NotificationsService.computeForegroundRetryDelayMs(0));
    }

    @Test
    public void startForegroundRejectionStopsSelfAndReturnsNotSticky() {
        NexusPushConfig.setKeepAliveForegroundEnabled(true);

        Intent startIntent = new Intent(app, RejectingNotificationsService.class);
        startIntent.putExtra(NotificationsService.EXTRA_STARTED_AS_FOREGROUND, true);

        RejectingNotificationsService service = Robolectric.buildService(RejectingNotificationsService.class, startIntent)
                .create()
                .get();

        int result = service.onStartCommand(startIntent, 0, 1);
        ShadowService shadowService = Shadows.shadowOf(service);

        assertEquals(Service.START_NOT_STICKY, result);
        assertTrue(shadowService.isStoppedBySelf());
        assertEquals(1, NotificationsService.getForegroundRetryAttemptsForTests());
    }

    @Test
    public void foregroundDisabledMidStartStopsSelfAndReturnsNotSticky() {
        NexusPushConfig.setKeepAliveForegroundEnabled(false);

        Intent startIntent = new Intent(app, NotificationsService.class);
        startIntent.putExtra(NotificationsService.EXTRA_STARTED_AS_FOREGROUND, true);

        NotificationsService service = Robolectric.buildService(NotificationsService.class, startIntent)
                .create()
                .get();

        int result = service.onStartCommand(startIntent, 0, 2);
        ShadowService shadowService = Shadows.shadowOf(service);

        assertEquals(Service.START_NOT_STICKY, result);
        assertTrue(shadowService.isStoppedBySelf());
    }

    @Test
    public void preOnCreateForegroundStartRetryAdvancesSameBoundedBackoff() {
        AlarmManager alarmManager = (AlarmManager) app.getSystemService(Context.ALARM_SERVICE);
        ShadowAlarmManager shadowAlarmManager = Shadows.shadowOf(alarmManager);

        long[] expectedDelays = {15_000L, 30_000L, 60_000L, 120_000L, 240_000L};
        for (int i = 0; i < expectedDelays.length; i++) {
            NexusPushWatchdog.cancel(app);
            long delay = NotificationsService.scheduleForegroundStartRetry(app);
            assertEquals(expectedDelays[i], delay);
            assertEquals(i + 1, NotificationsService.getForegroundRetryAttemptsForTests());
            assertEquals(1, shadowAlarmManager.getScheduledAlarms().size());
        }

        NexusPushWatchdog.cancel(app);
        assertEquals(-1L, NotificationsService.scheduleForegroundStartRetry(app));
        assertEquals(6, NotificationsService.getForegroundRetryAttemptsForTests());
        assertEquals(0, shadowAlarmManager.getScheduledAlarms().size());
    }
}
