package tw.nekomimi.nekogram.helpers;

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

import tw.nekomimi.nekogram.NekoConfig;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, manifest = Config.NONE, application = Application.class)
public class ActionConfirmPolicyTest {

    private Context previousContext;

    @Before
    public void setUp() {
        previousContext = ApplicationLoader.applicationContext;
        Application app = RuntimeEnvironment.getApplication();
        ApplicationLoader.applicationContext = app;
        app.getSharedPreferences("nekoconfig", Context.MODE_PRIVATE).edit().clear().commit();
        NekoConfig.importConfigs("{}");
    }

    @After
    public void tearDown() {
        if (ApplicationLoader.applicationContext != null) {
            ApplicationLoader.applicationContext
                    .getSharedPreferences("nekoconfig", Context.MODE_PRIVATE)
                    .edit()
                    .clear()
                    .commit();
            NekoConfig.importConfigs("{}");
        }
        ApplicationLoader.applicationContext = previousContext;
    }

    @Test
    public void defaultConfigFlagsMatchSpecification() {
        assertTrue(NekoConfig.askBeforeCall);
        assertFalse(NekoConfig.confirmAVMessage);
        assertFalse(NekoConfig.confirmSendSticker);
        assertFalse(NekoConfig.confirmSendGif);
        assertTrue(NekoConfig.confirmClearOrDeleteChat);
    }

    @Test
    public void configFlagsTogglePersistAndRoundTripExportImport() {
        NekoConfig.toggleConfirmSendSticker();
        NekoConfig.toggleConfirmSendGif();
        NekoConfig.toggleConfirmClearOrDeleteChat();

        assertTrue(NekoConfig.confirmSendSticker);
        assertTrue(NekoConfig.confirmSendGif);
        assertFalse(NekoConfig.confirmClearOrDeleteChat);

        NekoConfig.loadConfig(true);
        assertTrue(NekoConfig.confirmSendSticker);
        assertTrue(NekoConfig.confirmSendGif);
        assertFalse(NekoConfig.confirmClearOrDeleteChat);

        String exported = NekoConfig.exportConfigs();
        assertTrue(exported.contains("\"confirmSendSticker\":true"));
        assertTrue(exported.contains("\"confirmSendGif\":true"));
        assertTrue(exported.contains("\"confirmClearOrDeleteChat\":false"));

        NekoConfig.importConfigs("{}");
        assertFalse(NekoConfig.confirmSendSticker);
        assertFalse(NekoConfig.confirmSendGif);
        assertTrue(NekoConfig.confirmClearOrDeleteChat);

        NekoConfig.importConfigs(exported);
        assertTrue(NekoConfig.confirmSendSticker);
        assertTrue(NekoConfig.confirmSendGif);
        assertFalse(NekoConfig.confirmClearOrDeleteChat);
    }

    @Test
    public void callConfirmationDecision() {
        assertTrue(ActionConfirmHelper.shouldConfirmCall(true, false));
        assertFalse(ActionConfirmHelper.shouldConfirmCall(true, true));
        assertFalse(ActionConfirmHelper.shouldConfirmCall(false, false));
        assertFalse(ActionConfirmHelper.shouldConfirmCall(false, true));
    }

    @Test
    public void stickerConfirmationTargetsSingleTapWithoutBreakingSilentOrScheduled() {
        // Single tap with setting ON -> confirm
        assertTrue(ActionConfirmHelper.shouldConfirmSingleTapSticker(true, true, false, 0, false));

        // Setting OFF -> do not confirm
        assertFalse(ActionConfirmHelper.shouldConfirmSingleTapSticker(false, true, false, 0, false));
        // Already confirmed -> do not double prompt
        assertFalse(ActionConfirmHelper.shouldConfirmSingleTapSticker(true, true, true, 0, false));
        // From preview menu (not single tap) -> do not double prompt
        assertFalse(ActionConfirmHelper.shouldConfirmSingleTapSticker(true, false, false, 0, false));
        // Scheduled send -> do not break or double prompt
        assertFalse(ActionConfirmHelper.shouldConfirmSingleTapSticker(true, true, false, 1700000000, false));
        // Silent send -> do not break or double prompt
        assertFalse(ActionConfirmHelper.shouldConfirmSingleTapSticker(true, true, false, 0, true));
    }

    @Test
    public void gifConfirmationTargetsSingleTapWithoutBreakingSilentOrScheduled() {
        assertTrue(ActionConfirmHelper.shouldConfirmSingleTapGif(true, true, false, 0, false));

        assertFalse(ActionConfirmHelper.shouldConfirmSingleTapGif(false, true, false, 0, false));
        assertFalse(ActionConfirmHelper.shouldConfirmSingleTapGif(true, true, true, 0, false));
        assertFalse(ActionConfirmHelper.shouldConfirmSingleTapGif(true, false, false, 0, false));
        assertFalse(ActionConfirmHelper.shouldConfirmSingleTapGif(true, true, false, 1700000000, false));
        assertFalse(ActionConfirmHelper.shouldConfirmSingleTapGif(true, true, false, 0, true));
    }

    @Test
    public void destructiveButtonCountdownFormattingAndTickSchedule() {
        assertTrue(ActionConfirmHelper.shouldDelayDestructiveChatAction(true));
        assertFalse(ActionConfirmHelper.shouldDelayDestructiveChatAction(false));

        assertTrue(ActionConfirmHelper.shouldKeepButtonLocked(1500L));
        assertTrue(ActionConfirmHelper.shouldKeepButtonLocked(1L));
        assertFalse(ActionConfirmHelper.shouldKeepButtonLocked(0L));
        assertFalse(ActionConfirmHelper.shouldKeepButtonLocked(-50L));

        assertEquals(2, ActionConfirmHelper.computeRemainingCountdownSeconds(1500L));
        assertEquals(2, ActionConfirmHelper.computeRemainingCountdownSeconds(1001L));
        assertEquals(1, ActionConfirmHelper.computeRemainingCountdownSeconds(1000L));
        assertEquals(1, ActionConfirmHelper.computeRemainingCountdownSeconds(1L));
        assertEquals(0, ActionConfirmHelper.computeRemainingCountdownSeconds(0L));
        assertEquals(0, ActionConfirmHelper.computeRemainingCountdownSeconds(-10L));

        assertEquals(500L, ActionConfirmHelper.computeNextTickDelayMs(1500L));
        assertEquals(1000L, ActionConfirmHelper.computeNextTickDelayMs(1000L));
        assertEquals(16L, ActionConfirmHelper.computeNextTickDelayMs(5L));
        assertEquals(0L, ActionConfirmHelper.computeNextTickDelayMs(0L));

        assertEquals("Delete (2)", ActionConfirmHelper.formatCountdownButtonText("Delete", 1500L));
        assertEquals("Delete (1)", ActionConfirmHelper.formatCountdownButtonText("Delete", 1000L));
        assertEquals("Delete", ActionConfirmHelper.formatCountdownButtonText("Delete", 0L));
        assertEquals("", ActionConfirmHelper.formatCountdownButtonText(null, 1500L));
    }

    @Test
    public void stuckAVRecordingDetectionCoversBothVideoAndVoice() {
        // Setting disabled -> never triggers reset path
        assertFalse(ActionConfirmHelper.shouldResetStuckAVRecording(false, true, false, false, false));
        assertFalse(ActionConfirmHelper.shouldResetStuckAVRecording(false, false, false, false, false));

        // Video released before camera initied -> reset
        assertTrue(ActionConfirmHelper.shouldResetStuckAVRecording(true, true, false, false, false));
        // Video released while camera is initied -> wait for InstantCameraView preview
        assertFalse(ActionConfirmHelper.shouldResetStuckAVRecording(true, true, true, false, false));
        // Video already has pending preview -> do not reset
        assertFalse(ActionConfirmHelper.shouldResetStuckAVRecording(true, true, false, false, true));

        // Voice released before recorder started -> reset
        assertTrue(ActionConfirmHelper.shouldResetStuckAVRecording(true, false, true, false, false));
        // Voice released while recorder is active -> wait for audioDidSent preview
        assertFalse(ActionConfirmHelper.shouldResetStuckAVRecording(true, false, true, true, false));
        // Voice already has pending preview -> do not reset
        assertFalse(ActionConfirmHelper.shouldResetStuckAVRecording(true, false, true, false, true));
    }

    @Test
    public void resolveCallTargetNameTrimsAndFallsBackSafely() {
        assertEquals("Alice", ActionConfirmHelper.resolveCallTargetName("  Alice  ", "Fallback"));
        assertEquals("Fallback", ActionConfirmHelper.resolveCallTargetName("   ", "Fallback"));
        assertEquals("Fallback", ActionConfirmHelper.resolveCallTargetName(null, "Fallback"));
        assertEquals("", ActionConfirmHelper.resolveCallTargetName(null, null));
    }
}
