package tw.nekomimi.nekogram.helpers;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.tgnet.TLRPC;

import tw.nekomimi.nekogram.NekoConfig;
import tw.nekomimi.nekogram.roundvideo.RoundVideoQualityConfig;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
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
        app.getSharedPreferences(RoundVideoQualityConfig.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit();
        RoundVideoQualityConfig.resetCacheForTesting();
        MediaPreviewState.clearForTesting();
        NekoConfig.importConfigs("{}");
    }

    @After
    public void tearDown() {
        MediaPreviewState.clearForTesting();
        if (ApplicationLoader.applicationContext != null) {
            ApplicationLoader.applicationContext
                    .getSharedPreferences("nekoconfig", Context.MODE_PRIVATE)
                    .edit()
                    .clear()
                    .commit();
            ApplicationLoader.applicationContext
                    .getSharedPreferences(RoundVideoQualityConfig.PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .clear()
                    .commit();
            RoundVideoQualityConfig.resetCacheForTesting();
            NekoConfig.importConfigs("{}");
        }
        ApplicationLoader.applicationContext = previousContext;
    }

    @Test
    public void defaultConfigFlagsMatchSpecification() {
        assertTrue(NekoConfig.askBeforeCall);
        assertFalse(NekoConfig.confirmAVMessage);
        assertTrue(NekoConfig.confirmMediaWithoutPreview);
        assertFalse(NekoConfig.confirmSendSticker);
        assertFalse(NekoConfig.confirmSendGif);
        assertTrue(NekoConfig.confirmClearOrDeleteChat);
    }

    @Test
    public void configFlagsTogglePersistAndRoundTripExportImport() {
        NekoConfig.toggleConfirmMediaWithoutPreview();
        NekoConfig.toggleConfirmSendSticker();
        NekoConfig.toggleConfirmSendGif();
        NekoConfig.toggleConfirmClearOrDeleteChat();

        assertFalse(NekoConfig.confirmMediaWithoutPreview);
        assertTrue(NekoConfig.confirmSendSticker);
        assertTrue(NekoConfig.confirmSendGif);
        assertFalse(NekoConfig.confirmClearOrDeleteChat);

        NekoConfig.loadConfig(true);
        assertFalse(NekoConfig.confirmMediaWithoutPreview);
        assertTrue(NekoConfig.confirmSendSticker);
        assertTrue(NekoConfig.confirmSendGif);
        assertFalse(NekoConfig.confirmClearOrDeleteChat);

        String exported = NekoConfig.exportConfigs();
        assertTrue(exported.contains("\"confirmMediaWithoutPreview\":false"));
        assertTrue(exported.contains("\"confirmSendSticker\":true"));
        assertTrue(exported.contains("\"confirmSendGif\":true"));
        assertTrue(exported.contains("\"confirmClearOrDeleteChat\":false"));

        NekoConfig.importConfigs("{}");
        assertTrue(NekoConfig.confirmMediaWithoutPreview);
        assertFalse(NekoConfig.confirmSendSticker);
        assertFalse(NekoConfig.confirmSendGif);
        assertTrue(NekoConfig.confirmClearOrDeleteChat);

        NekoConfig.importConfigs(exported);
        assertFalse(NekoConfig.confirmMediaWithoutPreview);
        assertTrue(NekoConfig.confirmSendSticker);
        assertTrue(NekoConfig.confirmSendGif);
        assertFalse(NekoConfig.confirmClearOrDeleteChat);
    }

    @Test
    public void roundVideoQualityConfigRoundTripsThroughNekoBackup() {
        SharedPreferences rvPrefs = ApplicationLoader.applicationContext
                .getSharedPreferences(RoundVideoQualityConfig.PREFS_NAME, Context.MODE_PRIVATE);
        rvPrefs.edit()
                .putBoolean("enabled", false)
                .putBoolean("shader_enhancement", false)
                .putBoolean("low_light_adaptive_fps", false)
                .putBoolean("bt709_color_tags", true)
                .putFloat("shader_strength", 0.75f)
                .commit();

        String exported = NekoConfig.exportConfigs();
        assertTrue(exported.contains("\"pro_round_video_quality\""));

        rvPrefs.edit().clear().commit();
        RoundVideoQualityConfig.resetCacheForTesting();
        assertTrue(RoundVideoQualityConfig.isEnabled());

        NekoConfig.importConfigs(exported);
        assertFalse(rvPrefs.getBoolean("enabled", true));
        assertFalse(rvPrefs.getBoolean("shader_enhancement", true));
        assertFalse(rvPrefs.getBoolean("low_light_adaptive_fps", true));
        assertTrue(rvPrefs.getBoolean("bt709_color_tags", false));
        assertEquals(0.75f, rvPrefs.getFloat("shader_strength", 0f), 0.001f);
        assertFalse(RoundVideoQualityConfig.isEnabled());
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

    @Test
    public void stickerSendPolicyMatrixCoversPreviewStateAndEdgeCases() {
        // always=false, withoutPreview=false -> never confirm
        assertFalse(ActionConfirmHelper.shouldConfirmStickerSend(false, false, false, true, false, 0, false));
        assertFalse(ActionConfirmHelper.shouldConfirmStickerSend(false, false, true, true, false, 0, false));

        // always=false, withoutPreview=true -> confirm ONLY when preview not ready (even if scheduled/silent)
        assertTrue(ActionConfirmHelper.shouldConfirmStickerSend(false, true, false, true, false, 0, false));
        assertTrue(ActionConfirmHelper.shouldConfirmStickerSend(false, true, false, true, false, 1700000000, false));
        assertTrue(ActionConfirmHelper.shouldConfirmStickerSend(false, true, false, true, false, 0, true));
        assertFalse(ActionConfirmHelper.shouldConfirmStickerSend(false, true, true, true, false, 0, false));

        // always=true, withoutPreview=false -> confirm normal taps regardless of preview, skip scheduled/silent
        assertTrue(ActionConfirmHelper.shouldConfirmStickerSend(true, false, true, true, false, 0, false));
        assertTrue(ActionConfirmHelper.shouldConfirmStickerSend(true, false, false, true, false, 0, false));
        assertFalse(ActionConfirmHelper.shouldConfirmStickerSend(true, false, true, true, false, 1700000000, false));
        assertFalse(ActionConfirmHelper.shouldConfirmStickerSend(true, false, true, true, false, 0, true));

        // always=true, withoutPreview=true -> confirm normal taps, and also scheduled/silent when preview missing
        assertTrue(ActionConfirmHelper.shouldConfirmStickerSend(true, true, true, true, false, 0, false));
        assertTrue(ActionConfirmHelper.shouldConfirmStickerSend(true, true, false, true, false, 1700000000, false));
        assertTrue(ActionConfirmHelper.shouldConfirmStickerSend(true, true, false, true, false, 0, true));
        assertFalse(ActionConfirmHelper.shouldConfirmStickerSend(true, true, true, true, false, 1700000000, false));
        assertFalse(ActionConfirmHelper.shouldConfirmStickerSend(true, true, true, true, false, 0, true));

        // alreadyConfirmed -> always false
        assertFalse(ActionConfirmHelper.shouldConfirmStickerSend(true, true, false, true, true, 0, false));

        // not fromUserTap (programmatic / ContentPreviewViewer) -> always false
        assertFalse(ActionConfirmHelper.shouldConfirmStickerSend(true, true, false, false, false, 0, false));
    }

    @Test
    public void gifSendPolicyMatrixCoversPreviewStateAndEdgeCases() {
        assertFalse(ActionConfirmHelper.shouldConfirmGifSend(false, false, false, true, false, 0, false));
        assertFalse(ActionConfirmHelper.shouldConfirmGifSend(false, false, true, true, false, 0, false));

        assertTrue(ActionConfirmHelper.shouldConfirmGifSend(false, true, false, true, false, 0, false));
        assertTrue(ActionConfirmHelper.shouldConfirmGifSend(false, true, false, true, false, 1700000000, false));
        assertTrue(ActionConfirmHelper.shouldConfirmGifSend(false, true, false, true, false, 0, true));
        assertFalse(ActionConfirmHelper.shouldConfirmGifSend(false, true, true, true, false, 0, false));

        assertTrue(ActionConfirmHelper.shouldConfirmGifSend(true, false, true, true, false, 0, false));
        assertFalse(ActionConfirmHelper.shouldConfirmGifSend(true, false, true, true, false, 1700000000, false));
        assertFalse(ActionConfirmHelper.shouldConfirmGifSend(true, false, true, true, false, 0, true));

        assertFalse(ActionConfirmHelper.shouldConfirmGifSend(true, true, false, true, true, 0, false));
        assertFalse(ActionConfirmHelper.shouldConfirmGifSend(true, true, false, false, false, 0, false));
    }

    @Test
    public void mediaPreviewStateTracksFreshTapAndExpiresStaleEntries() {
        assertFalse(MediaPreviewState.isPreviewReady(null));
        assertFalse(MediaPreviewState.isViewPreviewReady(null));

        TLRPC.TL_document docA = new TLRPC.TL_document();
        docA.id = 1001L;
        TLRPC.TL_document docB = new TLRPC.TL_document();
        docB.id = 2002L;

        MediaPreviewState.recordStickerTap(docA, false, 5000L);
        assertNull(MediaPreviewState.consumeStickerTap(docB, 5200L));
        assertEquals(Boolean.FALSE, MediaPreviewState.consumeStickerTap(docA, 5500L));
        // Consumed once -> second read returns null
        assertNull(MediaPreviewState.consumeStickerTap(docA, 5600L));

        // Stale entry (> TAP_FRESHNESS_MS) expires
        MediaPreviewState.recordStickerTap(docA, true, 1000L);
        assertNull(MediaPreviewState.consumeStickerTap(docA, 1000L + MediaPreviewState.TAP_FRESHNESS_MS + 1L));

        // GIF tap tracking for BotInlineResult
        TLRPC.TL_botInlineMediaResult gifInline = new TLRPC.TL_botInlineMediaResult();
        gifInline.id = "gif_42";
        MediaPreviewState.recordGifTap(gifInline, false, 2000L);
        assertEquals(Boolean.FALSE, MediaPreviewState.consumeGifTap(gifInline, 2500L));
        assertNull(MediaPreviewState.consumeGifTap(gifInline, 2600L));
    }
}
