package tw.nekomimi.nekogram.forward;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.telegram.messenger.ApplicationLoader;

import java.lang.reflect.Field;

import static org.junit.Assert.assertEquals;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, manifest = Config.NONE, application = Application.class)
public class ForwardItemLazyPrefsTest {

    @Test
    public void lazyInitializesPreferencesAfterApplicationContextBecomesAvailable() throws Exception {
        Context previousContext = ApplicationLoader.applicationContext;
        try {
            resetForwardItemStaticState();
            ApplicationLoader.applicationContext = null;

            // Should not throw NPE when applicationContext is null
            ForwardItem.setLastForwardOption(ForwardItem.ID_FORWARD_NOQUOTE);
            assertEquals(ForwardItem.ID_FORWARD_NOQUOTE, ForwardItem.lastForwardOption);

            // Once applicationContext becomes available, preferences should initialize and persist
            Application app = RuntimeEnvironment.getApplication();
            ApplicationLoader.applicationContext = app;
            SharedPreferences prefs = app.getSharedPreferences("nekoforward", Context.MODE_PRIVATE);
            prefs.edit().putInt("lastForwardOption", ForwardItem.ID_FORWARD_NOCAPTION).commit();

            resetForwardItemStaticState();
            assertEquals(ForwardItem.ID_FORWARD_NOCAPTION, ForwardItem.getLastForwardOption(true));

            ForwardItem.setLastForwardOption(ForwardItem.ID_FORWARD);
            assertEquals(ForwardItem.ID_FORWARD, prefs.getInt("lastForwardOption", -1));
        } finally {
            ApplicationLoader.applicationContext = previousContext;
            resetForwardItemStaticState();
        }
    }

    private static void resetForwardItemStaticState() throws Exception {
        Field prefsField = ForwardItem.class.getDeclaredField("preferences");
        prefsField.setAccessible(true);
        prefsField.set(null, null);

        Field loadedField = ForwardItem.class.getDeclaredField("lastForwardOptionLoaded");
        loadedField.setAccessible(true);
        loadedField.setBoolean(null, false);

        ForwardItem.lastForwardOption = ForwardItem.ID_FORWARD;
    }
}
