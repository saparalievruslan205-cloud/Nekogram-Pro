package org.telegram.messenger.simbinding;

import android.app.Application;
import android.content.Context;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.tgnet.tl.TL_account;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE, application = Application.class)
public class SimBindControllerTest {

    @Before
    public void setUp() {
        Application app = RuntimeEnvironment.getApplication();
        ApplicationLoader.applicationContext = app;
        app.getSharedPreferences("simbind_diag0", Context.MODE_PRIVATE).edit().clear().commit();
    }

    @Test
    public void beforeLogoutAlwaysRunsSendLogOutAndClearsState() throws Exception {
        SimBindController controller = SimBindController.getInstance(0);
        TL_account.updateSimBindState update = new TL_account.updateSimBindState();
        update.state = new TL_account.simBindState();
        controller.processUpdate(update);

        AtomicBoolean logoutExecuted = new AtomicBoolean(false);
        CountDownLatch latch = new CountDownLatch(1);
        controller.beforeLogout(() -> {
            logoutExecuted.set(true);
            latch.countDown();
        });

        assertTrue("beforeLogout must execute sendLogOut callback", latch.await(5, TimeUnit.SECONDS));
        assertTrue(logoutExecuted.get());
        assertNull("beforeLogout must clear cached simBindState", controller.getState());
    }

    @Test
    public void diagnosticsTriggersAreNoOpInPro() {
        SimBindController controller = SimBindController.getInstance(0);
        controller.onTimerTick();
        controller.onLogin();
        SimBindController.onAppForeground();
        SimBindController.onAppBackground();
        assertTrue(RuntimeEnvironment.getApplication()
                .getSharedPreferences("simbind_diag0", Context.MODE_PRIVATE)
                .getAll()
                .isEmpty());
    }
}
