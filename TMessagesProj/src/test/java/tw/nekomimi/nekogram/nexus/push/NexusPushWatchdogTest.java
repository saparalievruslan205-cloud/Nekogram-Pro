package tw.nekomimi.nekogram.nexus.push;

import android.app.AlarmManager;
import android.app.Application;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.Context;
import android.content.Intent;
import android.os.UserManager;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlarmManager;
import org.robolectric.shadows.ShadowUserManager;
import org.telegram.messenger.ApplicationLoader;

import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE, application = Application.class)
public class NexusPushWatchdogTest {

    private Application app;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        ApplicationLoader.applicationContext = app;
        app.getSharedPreferences(NexusPushConfig.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit();
        app.getSharedPreferences(NexusPushConfig.PREFS_NOTIFICATIONS, Context.MODE_PRIVATE).edit().clear().commit();
        NexusPushConfig.resetCacheForTests();
        NexusPushWatchdog.resetStateForTests();
        ShadowUserManager shadowUserManager = Shadows.shadowOf((UserManager) app.getSystemService(Context.USER_SERVICE));
        shadowUserManager.setUserUnlocked(true);
    }

    @After
    public void tearDown() {
        NexusPushWatchdog.cancel(app);
        NexusPushWatchdog.resetStateForTests();
        NexusPushConfig.resetCacheForTests();
    }

    @Test
    public void systemAndInternalReceiverActionAllowlistsAreStrictlySeparated() {
        assertTrue(NexusPushWatchdog.isAllowedSystemAction(Intent.ACTION_BOOT_COMPLETED));
        assertTrue(NexusPushWatchdog.isAllowedSystemAction(Intent.ACTION_LOCKED_BOOT_COMPLETED));
        assertTrue(NexusPushWatchdog.isAllowedSystemAction(Intent.ACTION_MY_PACKAGE_REPLACED));
        assertTrue(NexusPushWatchdog.isAllowedSystemAction(Intent.ACTION_USER_UNLOCKED));

        assertFalse(NexusPushWatchdog.isAllowedSystemAction(NexusPushWatchdog.ACTION_WATCHDOG_TICK));
        assertFalse(NexusPushWatchdog.isAllowedSystemAction(NexusPushWatchdog.ACTION_TELEGRAM_START));
        assertFalse(NexusPushWatchdog.isAllowedSystemAction(null));
        assertFalse(NexusPushWatchdog.isAllowedSystemAction("com.attacker.SPOOF"));

        assertTrue(NexusPushWatchdog.isAllowedInternalAction(NexusPushWatchdog.ACTION_WATCHDOG_TICK));
        assertTrue(NexusPushWatchdog.isAllowedInternalAction(NexusPushWatchdog.ACTION_TELEGRAM_START));

        assertFalse(NexusPushWatchdog.isAllowedInternalAction(Intent.ACTION_BOOT_COMPLETED));
        assertFalse(NexusPushWatchdog.isAllowedInternalAction(Intent.ACTION_LOCKED_BOOT_COMPLETED));
        assertFalse(NexusPushWatchdog.isAllowedInternalAction(null));
        assertFalse(NexusPushWatchdog.isAllowedInternalAction("com.attacker.SPOOF"));
    }

    @Test
    public void receiveThrottleDropsRapidDuplicatesAndAllowsAfterWindow() {
        assertTrue(NexusPushWatchdog.tryAcquireReceiveSlot(10_000L));
        assertFalse(NexusPushWatchdog.tryAcquireReceiveSlot(10_000L + NexusPushWatchdog.MIN_RECEIVE_INTERVAL_MS - 1L));
        assertTrue(NexusPushWatchdog.tryAcquireReceiveSlot(10_000L + NexusPushWatchdog.MIN_RECEIVE_INTERVAL_MS));
    }

    @Test
    public void lockedBootAndLockedUserStorageBailOutWithoutSchedulingRetry() {
        ShadowUserManager shadowUserManager = Shadows.shadowOf((UserManager) app.getSystemService(Context.USER_SERVICE));
        shadowUserManager.setUserUnlocked(false);
        assertFalse(NexusPushWatchdog.isUserUnlocked(app));

        AlarmManager alarmManager = (AlarmManager) app.getSystemService(Context.ALARM_SERVICE);
        ShadowAlarmManager shadowAlarm = Shadows.shadowOf(alarmManager);
        JobScheduler jobScheduler = (JobScheduler) app.getSystemService(Context.JOB_SCHEDULER_SERVICE);

        NexusPushWatchdog receiver = new NexusPushWatchdog();
        receiver.onReceive(app, new Intent(Intent.ACTION_LOCKED_BOOT_COMPLETED));
        NexusPushWatchdog.handleWakeup(app, false);
        NexusPushWatchdog.schedule(app);

        assertTrue(shadowAlarm.getScheduledAlarms().isEmpty());
        assertTrue(jobScheduler.getAllPendingJobs().isEmpty());
    }

    @Test
    public void shouldKeepExistingAlarmChecksWindowAndInterval() {
        long interval = TimeUnit.MINUTES.toMillis(15);
        long now = 100_000L;

        assertTrue(NexusPushWatchdog.shouldKeepExistingAlarm(true, now + 60_000L, interval, interval, now));
        assertFalse(NexusPushWatchdog.shouldKeepExistingAlarm(false, now + 60_000L, interval, interval, now));
        assertFalse(NexusPushWatchdog.shouldKeepExistingAlarm(true, now + 60_000L, interval, TimeUnit.MINUTES.toMillis(30), now));
        assertFalse(NexusPushWatchdog.shouldKeepExistingAlarm(true, now, interval, interval, now));
        assertFalse(NexusPushWatchdog.shouldKeepExistingAlarm(true, now + interval + 1_000L, interval, interval, now));
    }

    @Test
    public void scheduleIsIdempotentUntilIntervalChangesOrCanceled() {
        AlarmManager alarmManager = (AlarmManager) app.getSystemService(Context.ALARM_SERVICE);
        ShadowAlarmManager shadowAlarm = Shadows.shadowOf(alarmManager);
        JobScheduler jobScheduler = (JobScheduler) app.getSystemService(Context.JOB_SCHEDULER_SERVICE);

        NexusPushConfig.setWatchdogIntervalMinutes(15);
        NexusPushWatchdog.schedule(app);

        ShadowAlarmManager.ScheduledAlarm firstAlarm = shadowAlarm.peekNextScheduledAlarm();
        assertNotNull(firstAlarm);
        long firstTrigger = firstAlarm.triggerAtTime;
        List<JobInfo> jobsAfterFirst = jobScheduler.getAllPendingJobs();
        assertEquals(1, jobsAfterFirst.size());
        assertEquals(TimeUnit.MINUTES.toMillis(15), jobsAfterFirst.get(0).getIntervalMillis());

        // Advance clock by 2 minutes and call schedule() again: must keep existing alarm without shifting forward.
        org.robolectric.shadows.ShadowSystemClock.advanceBy(2, TimeUnit.MINUTES);
        NexusPushWatchdog.schedule(app);

        ShadowAlarmManager.ScheduledAlarm secondAlarm = shadowAlarm.peekNextScheduledAlarm();
        assertNotNull(secondAlarm);
        assertEquals(firstTrigger, secondAlarm.triggerAtTime);
        assertEquals(1, jobScheduler.getAllPendingJobs().size());

        // Changing interval must reschedule both JobScheduler and AlarmManager.
        NexusPushConfig.setWatchdogIntervalMinutes(30);
        NexusPushWatchdog.schedule(app);

        ShadowAlarmManager.ScheduledAlarm updatedAlarm = shadowAlarm.peekNextScheduledAlarm();
        assertNotNull(updatedAlarm);
        assertTrue(updatedAlarm.triggerAtTime > firstTrigger);
        List<JobInfo> jobsAfterUpdate = jobScheduler.getAllPendingJobs();
        assertEquals(1, jobsAfterUpdate.size());
        assertEquals(TimeUnit.MINUTES.toMillis(30), jobsAfterUpdate.get(0).getIntervalMillis());

        NexusPushWatchdog.cancel(app);
        assertTrue(jobScheduler.getAllPendingJobs().isEmpty());
    }
}
