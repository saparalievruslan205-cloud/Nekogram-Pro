package tw.nekomimi.nekogram.mediaquality;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import tw.nekomimi.nekogram.roundvideo.RoundVideoEncoderTuning;

public class MediaQualityPolicyTest {

    @Test
    public void isMaxQualitySendingActive_respectsEnabledAndWifiOnly() {
        assertFalse(MediaQualityPolicy.isMaxQualitySendingActive(false, false, true));
        assertFalse(MediaQualityPolicy.isMaxQualitySendingActive(false, true, true));
        assertTrue(MediaQualityPolicy.isMaxQualitySendingActive(true, false, false));
        assertTrue(MediaQualityPolicy.isMaxQualitySendingActive(true, false, true));
        assertFalse(MediaQualityPolicy.isMaxQualitySendingActive(true, true, false));
        assertTrue(MediaQualityPolicy.isMaxQualitySendingActive(true, true, true));
    }

    @Test
    public void maxQualityBitrate_disabledReturnsStandardValue() {
        assertEquals(2_600_000, MediaQualityPolicy.maxQualityBitrate(1280, 720, 8_000_000, 2_600_000, false));
        assertEquals(6_800_000, MediaQualityPolicy.maxQualityBitrate(1920, 1080, 15_000_000, 6_800_000, false));
    }

    @Test
    public void maxQualityBitrate_notBelowOriginalAndRespectsResolutionCaps() {
        // <= 720p cap: 6 Mbps
        assertEquals(4_500_000, MediaQualityPolicy.maxQualityBitrate(1280, 720, 4_500_000, 2_600_000, true));
        assertEquals(6_000_000, MediaQualityPolicy.maxQualityBitrate(1280, 720, 9_000_000, 2_600_000, true));
        assertEquals(3_000_000, MediaQualityPolicy.maxQualityBitrate(854, 480, 3_000_000, 1_000_000, true));

        // 1080p cap: 12 Mbps (both landscape and portrait)
        assertEquals(10_500_000, MediaQualityPolicy.maxQualityBitrate(1920, 1080, 10_500_000, 6_800_000, true));
        assertEquals(12_000_000, MediaQualityPolicy.maxQualityBitrate(1080, 1920, 18_000_000, 6_800_000, true));

        // 1440p cap: 16 Mbps
        assertEquals(14_000_000, MediaQualityPolicy.maxQualityBitrate(2560, 1440, 14_000_000, 8_000_000, true));
        assertEquals(16_000_000, MediaQualityPolicy.maxQualityBitrate(2560, 1440, 22_000_000, 8_000_000, true));

        // 4K cap: 25 Mbps
        assertEquals(21_000_000, MediaQualityPolicy.maxQualityBitrate(3840, 2160, 21_000_000, 12_000_000, true));
        assertEquals(25_000_000, MediaQualityPolicy.maxQualityBitrate(3840, 2160, 45_000_000, 12_000_000, true));
    }

    @Test
    public void canSendVideoWithoutReencode_variousEditCombinationsAndLimits() {
        long limit2Gb = 2_000L * 1024L * 1024L;
        long file500Mb = 500L * 1024L * 1024L;
        long file3Gb = 3_000L * 1024L * 1024L;

        // Setting disabled -> false
        assertFalse(MediaQualityPolicy.canSendVideoWithoutReencode(false, false, false, file500Mb, limit2Gb, false));

        // Setting enabled, no edits, within limit -> true (including HEVC/HDR as-is)
        assertTrue(MediaQualityPolicy.canSendVideoWithoutReencode(true, false, false, file500Mb, limit2Gb, false));

        // Avatar/sticker or round video -> false
        assertFalse(MediaQualityPolicy.canSendVideoWithoutReencode(true, true, false, file500Mb, limit2Gb, false));
        assertFalse(MediaQualityPolicy.canSendVideoWithoutReencode(true, false, true, file500Mb, limit2Gb, false));

        // Exceeds upload limit -> false
        assertFalse(MediaQualityPolicy.canSendVideoWithoutReencode(true, false, false, file3Gb, limit2Gb, false));

        // Within 4 GB Premium limit -> true
        long limit4Gb = 4_000L * 1024L * 1024L;
        assertTrue(MediaQualityPolicy.canSendVideoWithoutReencode(true, false, false, file3Gb, limit4Gb, false));

        // Individual edits force re-encode
        assertFalse(MediaQualityPolicy.hasVideoEdits(-1, -1, 10_000_000, false, false, false, false, false));
        assertTrue(MediaQualityPolicy.hasVideoEdits(1_000_000, -1, 10_000_000, false, false, false, false, false));
        assertTrue(MediaQualityPolicy.hasVideoEdits(-1, 5_000_000, 10_000_000, false, false, false, false, false));
        assertTrue(MediaQualityPolicy.hasVideoEdits(-1, -1, 10_000_000, true, false, false, false, false));
        assertTrue(MediaQualityPolicy.hasVideoEdits(-1, -1, 10_000_000, false, true, false, false, false));
        assertTrue(MediaQualityPolicy.hasVideoEdits(-1, -1, 10_000_000, false, false, true, false, false));
        assertTrue(MediaQualityPolicy.hasVideoEdits(-1, -1, 10_000_000, false, false, false, true, false));
        assertTrue(MediaQualityPolicy.hasVideoEdits(-1, -1, 10_000_000, false, false, false, false, true));

        boolean trimmed = MediaQualityPolicy.hasVideoEdits(500_000, -1, 10_000_000, false, false, false, false, false);
        assertFalse(MediaQualityPolicy.canSendVideoWithoutReencode(true, false, false, file500Mb, limit2Gb, trimmed));
    }

    @Test
    public void selectRoundVideoSize_cascades640To512To480AndRespectsDisabled() {
        // Disabled -> standard size preserved
        assertEquals(480, MediaQualityPolicy.selectRoundVideoSize(false, 480, true, true));
        assertEquals(384, MediaQualityPolicy.selectRoundVideoSize(false, 384, true, true));

        // Enabled -> 640 -> 512 -> 480 fallback chain
        assertEquals(640, MediaQualityPolicy.selectRoundVideoSize(true, 480, true, true));
        assertEquals(640, MediaQualityPolicy.selectRoundVideoSize(true, 384, true, false));
        assertEquals(512, MediaQualityPolicy.selectRoundVideoSize(true, 480, false, true));
        assertEquals(480, MediaQualityPolicy.selectRoundVideoSize(true, 384, false, false));
    }

    @Test
    public void roundVideoBitrates_respectEnabledAndCaps() {
        // Disabled -> standard values unchanged
        assertEquals(1_650_000, MediaQualityPolicy.resolveRoundVideoBitrate(false, 1_650_000, 30));
        assertEquals(64_000, MediaQualityPolicy.resolveRoundVideoAudioBitrate(false, 64_000));

        // Enabled -> ~3.5 Mbps video (capped at 4 Mbps) and 128 kbps audio
        assertEquals(3_500_000, MediaQualityPolicy.resolveRoundVideoBitrate(true, 1_650_000, 30));
        assertEquals(RoundVideoEncoderTuning.MAX_BITRATE_BPS, MediaQualityPolicy.resolveRoundVideoBitrate(true, 4_000_000, 60));
        assertEquals(128_000, MediaQualityPolicy.resolveRoundVideoAudioBitrate(true, 64_000));
    }

    @Test
    public void resolveDefaultPhotoHighQuality_enablesHdOnlyWhenActive() {
        assertFalse(MediaQualityPolicy.resolveDefaultPhotoHighQuality(false, false));
        assertTrue(MediaQualityPolicy.resolveDefaultPhotoHighQuality(true, false));
        assertTrue(MediaQualityPolicy.resolveDefaultPhotoHighQuality(false, true));
        assertTrue(MediaQualityPolicy.resolveDefaultPhotoHighQuality(true, true));
    }

    @Test
    public void selectHighestFittingCompression_dropsQualityWhenFileExceedsLimit() {
        // 2-hour 4K video with a tight 500 MB limit should fall back to a lower tier that fits
        long limit500Mb = 500L * 1024L * 1024L;
        int level = MediaQualityPolicy.selectHighestFittingCompression(6, 3840, 2160, 2L * 3600L * 1000L, limit500Mb);
        assertTrue("Expected lower compression tier, got " + level, level >= 0 && level < 5);

        // Short 60s 1080p video fits easily at max tier
        long limit2Gb = 2_000L * 1024L * 1024L;
        assertEquals(3, MediaQualityPolicy.selectHighestFittingCompression(4, 1920, 1080, 60_000L, limit2Gb));
    }

    @Test
    public void formatSentMediaDiagnostic_includesAllRequiredFields() {
        String line = MediaQualityPolicy.formatSentMediaDiagnostic(
                true, true, 4_200_000L, 4_200_000L, 640, 640, 3_500_000
        );
        assertTrue(line.contains("kind=round"));
        assertTrue(line.contains("mode=max_quality"));
        assertTrue(line.contains("localSize=4200000"));
        assertTrue(line.contains("serverSize=4200000"));
        assertTrue(line.contains("sizeMatch=true"));
        assertTrue(line.contains("resolution=640x640"));
        assertTrue(line.contains("bitrate=3500000"));
    }
}
