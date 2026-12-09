package org.telegram.messenger;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import androidx.collection.LongSparseArray;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.util.ReflectionHelpers;
import org.telegram.tgnet.TLRPC;

import tw.nekomimi.nekogram.NekoConfig;
import tw.nekomimi.nekogram.helpers.remote.ConfigHelper;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, manifest = Config.NONE, application = Application.class, shadows = {
        SponsoredAdsPolicyTest.ShadowMessagesController.class
})
public class SponsoredAdsPolicyTest {

    private Context previousContext;
    private Handler previousHandler;

    @Before
    public void setUp() {
        previousContext = ApplicationLoader.applicationContext;
        previousHandler = ApplicationLoader.applicationHandler;
        Application app = RuntimeEnvironment.getApplication();
        ApplicationLoader.applicationContext = app;
        ApplicationLoader.applicationHandler = new Handler(Looper.getMainLooper());
        app.getSharedPreferences("nekoconfig", Context.MODE_PRIVATE).edit().clear().commit();
        app.getSharedPreferences("nekoremoteconfig", Context.MODE_PRIVATE).edit().clear().commit();
        NekoConfig.loadConfig(false);
        SharedPreferences nekoPrefs = ReflectionHelpers.getStaticField(NekoConfig.class, "preferences");
        if (nekoPrefs != null) {
            nekoPrefs.edit().clear().commit();
        }
        NekoConfig.loadConfig(true);
    }

    @After
    public void tearDown() {
        if (ApplicationLoader.applicationContext != null) {
            ApplicationLoader.applicationContext
                    .getSharedPreferences("nekoconfig", Context.MODE_PRIVATE)
                    .edit()
                    .clear()
                    .commit();
            SharedPreferences nekoPrefs = ReflectionHelpers.getStaticField(NekoConfig.class, "preferences");
            if (nekoPrefs != null) {
                nekoPrefs.edit().clear().commit();
            }
            ApplicationLoader.applicationContext
                    .getSharedPreferences("nekoremoteconfig", Context.MODE_PRIVATE)
                    .edit()
                    .clear()
                    .commit();
            ConfigHelper.getInstance().onLoadSuccess(null);
            NekoConfig.loadConfig(true);
        }
        ApplicationLoader.applicationContext = previousContext;
        ApplicationLoader.applicationHandler = previousHandler;
    }

    @Test
    public void hideSponsoredDefaultsToTrueAndPersistsToggle() {
        assertTrue(NekoConfig.hideSponsored);
        assertTrue(NekoConfig.shouldHideSponsored());

        NekoConfig.toggleHideSponsored();
        assertFalse(NekoConfig.hideSponsored);
        assertFalse(NekoConfig.shouldHideSponsored());

        NekoConfig.loadConfig(true);
        assertFalse(NekoConfig.shouldHideSponsored());

        NekoConfig.toggleHideSponsored();
        assertTrue(NekoConfig.shouldHideSponsored());
        NekoConfig.loadConfig(true);
        assertTrue(NekoConfig.shouldHideSponsored());
    }

    @Test
    public void getSponsoredMessagesReturnsNullWithoutRequestWhenHidden() {
        MessagesController controller = new MessagesController(0);
        LongSparseArray<MessagesController.SponsoredMessagesInfo> cache = new LongSparseArray<>();
        MessagesController.SponsoredMessagesInfo cached = controller.new SponsoredMessagesInfo();
        cached.loading = true;
        cache.put(-100123456L, cached);
        ReflectionHelpers.setField(controller, "sponsoredMessages", cache);

        // Even with a cached entry and no ConnectionsManager wired up, hiding returns null cleanly.
        assertTrue(NekoConfig.shouldHideSponsored());
        assertNull(controller.getSponsoredMessages(-100123456L));
        assertNull(controller.getSponsoredMessages(-100999999L));

        controller.clearSponsoredMessagesCache();
        assertEquals(0, cache.size());
    }

    @Test
    public void promoDialogFilterSuppressesOnlyProxyWhenEnabled() {
        TLRPC.TL_help_promoData proxyPromo = new TLRPC.TL_help_promoData();
        proxyPromo.proxy = true;

        TLRPC.TL_help_promoData psaPromo = new TLRPC.TL_help_promoData();
        psaPromo.proxy = false;
        psaPromo.psa_type = "covid_alert";

        TLRPC.TL_help_promoData otherPromo = new TLRPC.TL_help_promoData();
        otherPromo.proxy = false;

        assertTrue(MessagesController.shouldSuppressPromoDialog(proxyPromo, true));
        assertFalse(MessagesController.shouldSuppressPromoDialog(psaPromo, true));
        assertFalse(MessagesController.shouldSuppressPromoDialog(otherPromo, true));
        assertFalse(MessagesController.shouldSuppressPromoDialog(null, true));

        assertFalse(MessagesController.shouldSuppressPromoDialog(proxyPromo, false));
        assertFalse(MessagesController.shouldSuppressPromoDialog(psaPromo, false));
    }

    @Test
    public void configHelperHidesNekoNewsWhenSponsoredHidden() {
        String json = "{"
                + "\"news\":["
                + "{\"id\":\"n1\",\"title\":\"Settings Ad\",\"summary\":\"Desc\",\"type\":0,\"url\":\"https://example.com\"},"
                + "{\"id\":\"n2\",\"title\":\"Proxy Ad\",\"summary\":\"Desc\",\"type\":1,\"url\":\"https://example.com\"},"
                + "{\"id\":\"n3\",\"title\":\"Banner Ad\",\"summary\":\"Desc\",\"type\":2,\"url\":\"https://example.com\"}"
                + "]}";
        ConfigHelper.getInstance().onLoadSuccess(json);

        assertTrue(NekoConfig.shouldHideSponsored());
        assertTrue(ConfigHelper.getNewsForSettings().isEmpty());
        assertTrue(ConfigHelper.getNewsForProxy().isEmpty());
        assertNull(ConfigHelper.getNewsSuggestion());

        NekoConfig.toggleHideSponsored();
        assertFalse(NekoConfig.shouldHideSponsored());
        assertEquals(2, ConfigHelper.getNewsForSettings().size());
        assertEquals(1, ConfigHelper.getNewsForProxy().size());
        assertNotNull(ConfigHelper.getNewsSuggestion());
    }

    @Test
    public void clearProxyPromoDialogClearsOnlyProxyPromoAndPersistsViaApply() {
        SharedPreferences prefs = ApplicationLoader.applicationContext.getSharedPreferences("mainconfig", Context.MODE_PRIVATE);
        prefs.edit()
                .putLong("proxy_dialog", 999L)
                .putString("proxyDialogAddress", "1.2.3.4:443")
                .putInt("promo_dialog_type", MessagesController.PROMO_TYPE_PROXY)
                .commit();

        MessagesController controller = new MessagesController(0);
        ReflectionHelpers.setField(controller, "promoDialogId", 999L);
        ReflectionHelpers.setField(controller, "promoDialogType", MessagesController.PROMO_TYPE_PROXY);
        ReflectionHelpers.setField(controller, "proxyDialogAddress", "1.2.3.4:443");

        controller.clearProxyPromoDialog();

        assertEquals(0L, (long) ReflectionHelpers.getField(controller, "promoDialogId"));
        assertEquals(0, (int) ReflectionHelpers.getField(controller, "promoDialogType"));
        assertNull(ReflectionHelpers.getField(controller, "proxyDialogAddress"));
        assertEquals(0L, prefs.getLong("proxy_dialog", -1L));
        assertFalse(prefs.contains("proxyDialogAddress"));
        assertFalse(prefs.contains("promo_dialog_type"));

        // Non-proxy PSA promo dialog must not be cleared.
        prefs.edit()
                .putLong("proxy_dialog", 777L)
                .putInt("promo_dialog_type", MessagesController.PROMO_TYPE_PSA)
                .commit();
        ReflectionHelpers.setField(controller, "promoDialogId", 777L);
        ReflectionHelpers.setField(controller, "promoDialogType", MessagesController.PROMO_TYPE_PSA);

        controller.clearProxyPromoDialog();

        assertEquals(777L, (long) ReflectionHelpers.getField(controller, "promoDialogId"));
        assertEquals(MessagesController.PROMO_TYPE_PSA, (int) ReflectionHelpers.getField(controller, "promoDialogType"));
        assertEquals(777L, prefs.getLong("proxy_dialog", -1L));
    }

    @Implements(MessagesController.class)
    public static class ShadowMessagesController {
        @Implementation
        protected void __constructor__(int num) {
            // Skip heavy runtime initialization in unit test.
        }

        @Implementation
        protected static SharedPreferences getGlobalMainSettings() {
            return ApplicationLoader.applicationContext.getSharedPreferences("mainconfig", Context.MODE_PRIVATE);
        }
    }
}
