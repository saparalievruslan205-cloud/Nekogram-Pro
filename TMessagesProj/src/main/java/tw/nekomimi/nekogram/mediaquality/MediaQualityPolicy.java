package tw.nekomimi.nekogram.mediaquality;

import androidx.annotation.NonNull;

import org.telegram.messenger.ApplicationLoader;

import tw.nekomimi.nekogram.NekoConfig;
import tw.nekomimi.nekogram.roundvideo.RoundVideoEncoderTuning;

/**
 * Pure policy helpers for Nekogram Pro "Maximum media quality" sending and viewing modes.
 *
 * <p>When settings are disabled, every helper preserves stock Telegram/Nekogram behavior.</p>
 */
public final class MediaQualityPolicy {

    /** Target video bitrate for round videos in max-quality mode (~3.5 Mbps at 30 fps). */
    public static final int ROUND_VIDEO_MAX_QUALITY_BITRATE_BPS = 3_500_000;

    /** Target AAC audio bitrate for round videos in max-quality mode (128 kbps). */
    public static final int ROUND_VIDEO_MAX_QUALITY_AUDIO_BITRATE_BPS = 128_000;

    /** Minimum camera source dimension for round videos in max-quality mode to avoid upscaling 640p. */
    public static final int ROUND_VIDEO_MAX_QUALITY_MIN_CAMERA_SIZE = 720;

    /** Max-quality bitrate caps by output short-side resolution. */
    public static final int VIDEO_MAX_BITRATE_720P_BPS = 6_000_000;
    public static final int VIDEO_MAX_BITRATE_1080P_BPS = 12_000_000;
    public static final int VIDEO_MAX_BITRATE_1440P_BPS = 16_000_000;
    public static final int VIDEO_MAX_BITRATE_4K_BPS = 25_000_000;

    /** Compression sentinel in PhotoViewer meaning "Original" (no re-encode, bitrate == -2). */
    public static final int COMPRESSION_ORIGINAL = -2;

    private MediaQualityPolicy() {
    }

    /**
     * Pure check for whether max-quality sending is active given the setting flags and Wi-Fi state.
     */
    public static boolean isMaxQualitySendingActive(boolean enabled, boolean wifiOnly, boolean isOnWifi) {
        if (!enabled) {
            return false;
        }
        return !wifiOnly || isOnWifi;
    }

    /**
     * Runtime check for whether max-quality sending is currently active.
     */
    public static boolean isMaxQualitySendingActive() {
        if (!NekoConfig.sendMaxMediaQuality) {
            return false;
        }
        if (!NekoConfig.sendMaxMediaQualityWifiOnly) {
            return true;
        }
        try {
            return ApplicationLoader.isConnectedToWiFi();
        } catch (Throwable ignore) {
            return false;
        }
    }

    /**
     * Pure decision for default photo HD flag when the user has not explicitly overridden it.
     */
    public static boolean resolveDefaultPhotoHighQuality(boolean stockDefault, boolean maxQualityActive) {
        return maxQualityActive || stockDefault;
    }

    /**
     * Runtime decision for default photo HD flag when {@code PhotoEntry.highQuality == null}.
     */
    public static boolean resolveDefaultPhotoHighQuality(boolean stockDefault) {
        return resolveDefaultPhotoHighQuality(stockDefault, isMaxQualitySendingActive());
    }

    /**
     * Selects the square round-video output size in max-quality mode: 640 -> 512 -> 480.
     * When {@code maxQualityActive} is {@code false}, returns {@code standardSize}.
     */
    public static int selectRoundVideoSize(
            boolean maxQualityActive,
            int standardSize,
            boolean supports640,
            boolean supports512
    ) {
        if (!maxQualityActive) {
            return standardSize;
        }
        if (supports640) {
            return 640;
        }
        if (supports512) {
            return 512;
        }
        return 480;
    }

    /**
     * Resolves the round-video encoder video bitrate.
     * When {@code maxQualityActive} is {@code false}, returns {@code standardBitrate}.
     */
    public static int resolveRoundVideoBitrate(
            boolean maxQualityActive,
            int standardBitrate,
            int frameRate
    ) {
        if (!maxQualityActive) {
            return standardBitrate;
        }
        int target = Math.max(ROUND_VIDEO_MAX_QUALITY_BITRATE_BPS, standardBitrate);
        return Math.min(target, RoundVideoEncoderTuning.MAX_BITRATE_BPS);
    }

    /**
     * Resolves the round-video AAC audio bitrate.
     * When {@code maxQualityActive} is {@code false}, returns {@code standardAudioBitrate}.
     */
    public static int resolveRoundVideoAudioBitrate(
            boolean maxQualityActive,
            int standardAudioBitrate
    ) {
        if (!maxQualityActive) {
            return standardAudioBitrate;
        }
        return Math.max(ROUND_VIDEO_MAX_QUALITY_AUDIO_BITRATE_BPS, standardAudioBitrate);
    }

    /**
     * Returns whether any edit requires video re-encoding (trim, mute, crop, filter, paint, entities).
     */
    public static boolean hasVideoEdits(
            long startTimeUs,
            long endTimeUs,
            long originalDurationUs,
            boolean muted,
            boolean hasCrop,
            boolean hasFilter,
            boolean hasPaint,
            boolean hasMediaEntities
    ) {
        boolean trimmedStart = startTimeUs > 0;
        boolean trimmedEnd = endTimeUs > 0
                && (originalDurationUs <= 0 || endTimeUs < originalDurationUs);
        return trimmedStart || trimmedEnd || muted || hasCrop || hasFilter || hasPaint || hasMediaEntities;
    }

    /**
     * Decides whether a gallery video can be sent as Original ({@code selectedCompression = -2},
     * no re-encoding) in max-quality mode.
     *
     * <p>HEVC (H.265) and HDR sources are intentionally allowed as-is when no edits are applied
     * and the file fits within Telegram's upload limit.</p>
     */
    public static boolean canSendVideoWithoutReencode(
            boolean maxQualityActive,
            boolean isAvatarOrSticker,
            boolean isRoundVideo,
            long originalFileSizeBytes,
            long maxUploadSizeBytes,
            boolean hasEdits
    ) {
        if (!maxQualityActive || isAvatarOrSticker || isRoundVideo || hasEdits) {
            return false;
        }
        if (originalFileSizeBytes <= 0 || maxUploadSizeBytes <= 0) {
            return true;
        }
        return originalFileSizeBytes <= maxUploadSizeBytes;
    }

    /**
     * Computes the target bitrate cap for a given output resolution in max-quality mode:
     * up to 720p -> 6 Mbps, 1080p -> 12 Mbps, 1440p -> 16 Mbps, 4K+ -> 25 Mbps.
     */
    public static int maxQualityBitrateCap(int width, int height) {
        int shortSide = Math.min(Math.max(0, width), Math.max(0, height));
        if (shortSide >= 2160) {
            return VIDEO_MAX_BITRATE_4K_BPS;
        }
        if (shortSide >= 1440) {
            return VIDEO_MAX_BITRATE_1440P_BPS;
        }
        if (shortSide >= 1080) {
            return VIDEO_MAX_BITRATE_1080P_BPS;
        }
        return VIDEO_MAX_BITRATE_720P_BPS;
    }

    /**
     * Computes the re-encoding bitrate when re-encoding is unavoidable in max-quality mode:
     * never drops below {@code originalBitrate}, clamped to {@link #maxQualityBitrateCap(int, int)}.
     *
     * <p>When {@code maxQualityActive} is {@code false}, returns {@code standardBitrate}.</p>
     */
    public static int maxQualityBitrate(
            int width,
            int height,
            int originalBitrate,
            int standardBitrate,
            boolean maxQualityActive
    ) {
        if (!maxQualityActive) {
            return standardBitrate;
        }
        int cap = maxQualityBitrateCap(width, height);
        if (originalBitrate <= 0) {
            return Math.min(Math.max(standardBitrate, cap), cap);
        }
        int floor = Math.max(originalBitrate, Math.max(0, standardBitrate));
        return Math.min(floor, cap);
    }

    /**
     * Selects the highest compression level index (0 .. {@code compressionsCount - 1}) whose
     * estimated size fits within {@code maxUploadSizeBytes} when an original video exceeds the
     * upload limit.
     */
    public static int selectHighestFittingCompression(
            int compressionsCount,
            int originalWidth,
            int originalHeight,
            long durationMs,
            long maxUploadSizeBytes
    ) {
        if (compressionsCount <= 1) {
            return 0;
        }
        int maxIndex = Math.min(5, compressionsCount - 1);
        if (durationMs <= 0 || maxUploadSizeBytes <= 0) {
            return maxIndex;
        }
        float[] maxSides = {480f, 854f, 1280f, 1920f, 2560f, 3840f};
        for (int level = maxIndex; level >= 0; level--) {
            float targetLongSide = maxSides[level];
            int longSide = Math.max(originalWidth, originalHeight);
            int shortSide = Math.min(originalWidth, originalHeight);
            float scale = longSide > 0 ? Math.min(1f, targetLongSide / longSide) : 1f;
            int w = Math.max(2, Math.round(longSide * scale));
            int h = Math.max(2, Math.round(shortSide * scale));
            int capBitrate = maxQualityBitrateCap(w, h);
            long estimatedBytes = (long) ((capBitrate / 8.0) * (durationMs / 1000.0)) + 128_000L;
            if (estimatedBytes <= maxUploadSizeBytes) {
                return level;
            }
        }
        return 0;
    }

    /**
     * Formats a single-line diagnostic summary logged under {@code BuildVars.LOGS_ENABLED}
     * after sending a video or round video.
     */
    @NonNull
    public static String formatSentMediaDiagnostic(
            boolean isRoundVideo,
            boolean maxQualityActive,
            long localFileSizeBytes,
            long serverDocumentSizeBytes,
            int width,
            int height,
            int bitrateBps
    ) {
        String kind = isRoundVideo ? "round" : "video";
        String mode = maxQualityActive ? "max_quality" : "standard";
        return "ProMediaQualitySend: kind=" + kind
                + ", mode=" + mode
                + ", localSize=" + localFileSizeBytes
                + ", serverSize=" + serverDocumentSizeBytes
                + ", sizeMatch=" + (localFileSizeBytes > 0 && localFileSizeBytes == serverDocumentSizeBytes)
                + ", resolution=" + width + "x" + height
                + ", bitrate=" + bitrateBps;
    }
}
