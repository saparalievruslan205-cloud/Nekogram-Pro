package org.telegram.ui.Components;

import android.app.Application;
import android.content.Context;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.UserConfig;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, manifest = Config.NONE, application = Application.class)
public class AiAlwaysCacheKeyTest {

    private Context previousContext;

    @Before
    public void setUp() {
        previousContext = ApplicationLoader.applicationContext;
        Application app = RuntimeEnvironment.getApplication();
        ApplicationLoader.applicationContext = app;
        app.getSharedPreferences("anim_ai_always", Context.MODE_PRIVATE).edit().clear().commit();
    }

    @After
    public void tearDown() {
        if (ApplicationLoader.applicationContext != null) {
            ApplicationLoader.applicationContext.getSharedPreferences("anim_ai_always", Context.MODE_PRIVATE)
                    .edit().clear().commit();
        }
        ApplicationLoader.applicationContext = previousContext;
    }

    @Test
    public void secretChatAndRegularDialogDoNotCollide() {
        final int account = 0;
        final int chatId = 12345;
        final long regularDialogId = chatId;
        final long secretDialogId = DialogObject.makeEncryptedDialogId(chatId);

        AiAlways.Setting regularSetting = new AiAlways.Setting();
        regularSetting.proofread = true;
        regularSetting.label = "Regular";

        AiAlways.Setting secretSetting = new AiAlways.Setting();
        secretSetting.proofread = true;
        secretSetting.lang = "ru";
        secretSetting.label = "Secret";

        AiAlways.setLocal(account, regularDialogId, regularSetting);
        AiAlways.setLocal(account, secretDialogId, secretSetting);

        AiAlways.Setting loadedRegular = AiAlways.getLocal(account, regularDialogId);
        AiAlways.Setting loadedSecret = AiAlways.getLocal(account, secretDialogId);

        assertNotNull(loadedRegular);
        assertNotNull(loadedSecret);
        assertEquals("Regular", loadedRegular.label);
        assertEquals("Secret", loadedSecret.label);
        assertNull(loadedRegular.lang);
        assertEquals("ru", loadedSecret.lang);
    }

    @Test
    public void highAccountIndexIsIsolatedFromAccountZero() {
        final int highAccount = UserConfig.MAX_ACCOUNT_COUNT - 1;
        final long secretDialogId = DialogObject.makeEncryptedDialogId(777);

        AiAlways.Setting s0 = new AiAlways.Setting();
        s0.proofread = true;
        s0.label = "Account0";

        AiAlways.Setting sMax = new AiAlways.Setting();
        sMax.proofread = true;
        sMax.label = "Account19";

        AiAlways.setLocal(0, secretDialogId, s0);
        AiAlways.setLocal(highAccount, secretDialogId, sMax);

        assertEquals("Account0", AiAlways.getLocal(0, secretDialogId).label);
        assertEquals("Account19", AiAlways.getLocal(highAccount, secretDialogId).label);
    }
}
