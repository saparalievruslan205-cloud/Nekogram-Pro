package tw.nekomimi.nekogram.roundvideo;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.os.Build;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Capability-checked H.264/AVC encoder tuning for round videos:
 * <ul>
 *   <li>Explicit Rec.709 color metadata on API 24+ so Android, iOS and Desktop decode identical
 *       tones and contrast.</li>
 *   <li>H.264 High (preferred) or Main profile selection with appropriate AVC level for CABAC and
 *       cleaner detail at the same bitrate.</li>
 *   <li>Tiered {@link MediaCodec#configure} fallback that releases and recreates the encoder on
 *       failure down to the bare stock format (no profile/level, no color keys).</li>
 *   <li>Safe bitrate floor lifting within Telegram's round-video size budget ({@code <= 2.5 Mbps}).</li>
 * </ul>
 */
public final class RoundVideoEncoderTuning {

    /** Hard upper cap keeping a 60-second round video within ~19 MB including audio. */
    public static final int MAX_BITRATE_BPS = 2_500_000;

    public static final int MIN_BITRATE_360_30 = 1_250_000;
    public static final int MIN_BITRATE_384_30 = 1_450_000;
    public static final int MIN_BITRATE_480_30 = 1_650_000;
    public static final int MIN_BITRATE_600_30 = 1_850_000;

    public static final int MIN_BITRATE_360_60 = 1_750_000;
    public static final int MIN_BITRATE_384_60 = 1_850_000;
    public static final int MIN_BITRATE_480_60 = 2_050_000;
    public static final int MIN_BITRATE_600_60 = 2_200_000;

    private RoundVideoEncoderTuning() {
    }

    /** Configuration tier that succeeded when configuring the AVC encoder. */
    public enum AppliedTier {
        HIGH_PROFILE_BT709,
        MAIN_PROFILE_BT709,
        HIGH_PROFILE,
        MAIN_PROFILE,
        BT709_ONLY,
        BASELINE_FALLBACK
    }

    /** Lightweight log callback avoiding desugaring or coupling to package-private diagnostics. */
    public interface DiagnosticLogger {
        void log(@NonNull String message);
    }

    /** Abstraction over codec instantiation/configuration for deterministic fallback unit tests. */
    public interface CodecOperations<T> {
        @NonNull
        T create() throws IOException;

        void configure(@NonNull T codec, @NonNull MediaFormat format);

        void releaseQuietly(@Nullable T codec);
    }

    /** Selected AVC profile and level pair. */
    public static final class ProfileLevelChoice {
        public final int profile;
        public final int level;

        public ProfileLevelChoice(int profile, int level) {
            this.profile = profile;
            this.level = level;
        }

        @NonNull
        public String profileName() {
            if (profile == MediaCodecInfo.CodecProfileLevel.AVCProfileHigh) return "High";
            if (profile == MediaCodecInfo.CodecProfileLevel.AVCProfileMain) return "Main";
            return String.valueOf(profile);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof ProfileLevelChoice)) return false;
            ProfileLevelChoice other = (ProfileLevelChoice) o;
            return profile == other.profile && level == other.level;
        }

        @Override
        public int hashCode() {
            return Objects.hash(profile, level);
        }

        @NonNull
        @Override
        public String toString() {
            return "ProfileLevelChoice{profile=" + profileName() + ", level=0x"
                    + Integer.toHexString(level) + "}";
        }
    }

    /** One ordered encoder configuration attempt. */
    public static final class FormatAttempt {
        @NonNull
        public final AppliedTier tier;
        @NonNull
        public final MediaFormat format;
        public final int profile;
        public final int level;
        public final boolean hasColorMetadata;

        public FormatAttempt(
                @NonNull AppliedTier tier,
                @NonNull MediaFormat format,
                int profile,
                int level,
                boolean hasColorMetadata
        ) {
            this.tier = tier;
            this.format = format;
            this.profile = profile;
            this.level = level;
            this.hasColorMetadata = hasColorMetadata;
        }
    }

    /** Configured encoder paired with the exact attempt tier that succeeded. */
    public static final class ConfiguredCodec<T> {
        @NonNull
        public final T codec;
        @NonNull
        public final FormatAttempt attempt;

        public ConfiguredCodec(@NonNull T codec, @NonNull FormatAttempt attempt) {
            this.codec = codec;
            this.attempt = attempt;
        }
    }

    /**
     * Lifts overly low base/server bitrates to a clean floor calibrated for resolution and frame
     * rate, while strictly clamping output to {@link #MAX_BITRATE_BPS} ({@code 2.5 Mbps}).
     */
    public static int computeRecommendedBitrate(
            int requestedBitrate,
            int outputSize,
            int frameRate
    ) {
        boolean highFps = frameRate >= 50;
        int floor;
        if (outputSize >= 600) {
            floor = highFps ? MIN_BITRATE_600_60 : MIN_BITRATE_600_30;
        } else if (outputSize >= 480) {
            floor = highFps ? MIN_BITRATE_480_60 : MIN_BITRATE_480_30;
        } else if (outputSize >= 384) {
            floor = highFps ? MIN_BITRATE_384_60 : MIN_BITRATE_384_30;
        } else {
            floor = highFps ? MIN_BITRATE_360_60 : MIN_BITRATE_360_30;
        }
        int effective = requestedBitrate > 0 ? Math.max(requestedBitrate, floor) : floor;
        return Math.min(effective, MAX_BITRATE_BPS);
    }

    /**
     * Returns the minimum standard AVC level that comfortably covers a square {@code outputSize}
     * stream at {@code frameRate} fps while remaining supported by Telegram's MP4 muxer
     * ({@code Track.java} maps up to {@code AVCLevel52}).
     */
    public static int requiredAvcLevel(int outputSize, int frameRate) {
        if (outputSize > 720 && frameRate > 30) {
            return MediaCodecInfo.CodecProfileLevel.AVCLevel4;
        }
        if (outputSize >= 600 && frameRate > 30) {
            return MediaCodecInfo.CodecProfileLevel.AVCLevel32;
        }
        return MediaCodecInfo.CodecProfileLevel.AVCLevel31;
    }

    /**
     * Returns preferred AVC profile/level candidates ({@code High} first, then {@code Main}) whose
     * advertised level meets or exceeds {@link #requiredAvcLevel(int, int)}.
     */
    @NonNull
    public static List<ProfileLevelChoice> selectPreferredProfileLevels(
            @Nullable MediaCodecInfo.CodecProfileLevel[] profileLevels,
            int outputSize,
            int frameRate
    ) {
        ArrayList<ProfileLevelChoice> choices = new ArrayList<>(2);
        if (profileLevels == null || profileLevels.length == 0) {
            return choices;
        }
        int requiredLevel = requiredAvcLevel(outputSize, frameRate);
        boolean supportsHigh = false;
        boolean supportsMain = false;
        for (MediaCodecInfo.CodecProfileLevel entry : profileLevels) {
            if (entry == null || entry.level < requiredLevel) {
                continue;
            }
            if (entry.profile == MediaCodecInfo.CodecProfileLevel.AVCProfileHigh) {
                supportsHigh = true;
            } else if (entry.profile == MediaCodecInfo.CodecProfileLevel.AVCProfileMain) {
                supportsMain = true;
            }
        }
        if (supportsHigh) {
            choices.add(new ProfileLevelChoice(
                    MediaCodecInfo.CodecProfileLevel.AVCProfileHigh,
                    requiredLevel
            ));
        }
        if (supportsMain) {
            choices.add(new ProfileLevelChoice(
                    MediaCodecInfo.CodecProfileLevel.AVCProfileMain,
                    requiredLevel
            ));
        }
        return choices;
    }

    /** Returns the highest-priority supported profile/level choice, or {@code null} if none. */
    @Nullable
    public static ProfileLevelChoice selectBestProfileLevel(
            @Nullable MediaCodecInfo.CodecProfileLevel[] profileLevels,
            int outputSize,
            int frameRate
    ) {
        List<ProfileLevelChoice> choices = selectPreferredProfileLevels(
                profileLevels,
                outputSize,
                frameRate
        );
        return choices.isEmpty() ? null : choices.get(0);
    }

    /** Writes explicit Rec.709 SDR limited-range metadata on API 24+. */
    public static void applyBt709ColorMetadata(@NonNull MediaFormat format) {
        applyBt709ColorMetadata(format, Build.VERSION.SDK_INT);
    }

    /** SDK-parameterized overload of {@link #applyBt709ColorMetadata(MediaFormat)} for tests. */
    public static void applyBt709ColorMetadata(@NonNull MediaFormat format, int sdkInt) {
        if (sdkInt >= Build.VERSION_CODES.N) {
            format.setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709);
            format.setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO);
            format.setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED);
        }
    }

    /** Creates the minimal stock AVC {@link MediaFormat} without profile or color extensions. */
    @NonNull
    public static MediaFormat createBaseAvcFormat(
            int width,
            int height,
            int bitrate,
            int frameRate,
            int iFrameInterval
    ) {
        MediaFormat format = MediaFormat.createVideoFormat(
                MediaFormat.MIMETYPE_VIDEO_AVC,
                width,
                height
        );
        format.setInteger(
                MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface
        );
        format.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
        format.setInteger(MediaFormat.KEY_FRAME_RATE, frameRate);
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, iFrameInterval);
        return format;
    }

    /**
     * Builds the ordered fallback chain of {@link MediaFormat} attempts:
     * <ol>
     *   <li>{@code AVCProfileHigh} (+ BT.709 on API 24+)</li>
     *   <li>{@code AVCProfileMain} (+ BT.709 on API 24+)</li>
     *   <li>BT.709 only (on API 24+, no {@code KEY_PROFILE}/{@code KEY_LEVEL})</li>
     *   <li>Bare stock baseline format (guaranteed final attempt)</li>
     * </ol>
     * When {@code qualityEnabled} is {@code false}, returns only the bare stock format.
     */
    @NonNull
    public static List<FormatAttempt> buildCandidateAttempts(
            int width,
            int height,
            int bitrate,
            int frameRate,
            int iFrameInterval,
            boolean qualityEnabled,
            @Nullable MediaCodecInfo.CodecProfileLevel[] profileLevels,
            int sdkInt
    ) {
        ArrayList<FormatAttempt> attempts = new ArrayList<>(4);
        int outputSize = Math.max(width, height);
        int effectiveBitrate = qualityEnabled
                ? computeRecommendedBitrate(bitrate, outputSize, frameRate)
                : bitrate;

        if (qualityEnabled) {
            boolean supportsColor = sdkInt >= Build.VERSION_CODES.N;
            List<ProfileLevelChoice> profiles = selectPreferredProfileLevels(
                    profileLevels,
                    outputSize,
                    frameRate
            );
            for (int i = 0; i < profiles.size(); i++) {
                ProfileLevelChoice choice = profiles.get(i);
                MediaFormat format = createBaseAvcFormat(
                        width,
                        height,
                        effectiveBitrate,
                        frameRate,
                        iFrameInterval
                );
                format.setInteger(MediaFormat.KEY_PROFILE, choice.profile);
                if (sdkInt >= Build.VERSION_CODES.M) {
                    format.setInteger(MediaFormat.KEY_LEVEL, choice.level);
                }
                if (supportsColor) {
                    applyBt709ColorMetadata(format, sdkInt);
                }
                boolean isHigh = choice.profile == MediaCodecInfo.CodecProfileLevel.AVCProfileHigh;
                AppliedTier tier;
                if (supportsColor) {
                    tier = isHigh ? AppliedTier.HIGH_PROFILE_BT709 : AppliedTier.MAIN_PROFILE_BT709;
                } else {
                    tier = isHigh ? AppliedTier.HIGH_PROFILE : AppliedTier.MAIN_PROFILE;
                }
                attempts.add(new FormatAttempt(
                        tier,
                        format,
                        choice.profile,
                        choice.level,
                        supportsColor
                ));
            }
            if (supportsColor) {
                MediaFormat colorOnly = createBaseAvcFormat(
                        width,
                        height,
                        effectiveBitrate,
                        frameRate,
                        iFrameInterval
                );
                applyBt709ColorMetadata(colorOnly, sdkInt);
                attempts.add(new FormatAttempt(
                        AppliedTier.BT709_ONLY,
                        colorOnly,
                        0,
                        0,
                        true
                ));
            }
        }

        attempts.add(new FormatAttempt(
                AppliedTier.BASELINE_FALLBACK,
                createBaseAvcFormat(width, height, effectiveBitrate, frameRate, iFrameInterval),
                0,
                0,
                false
        ));
        return attempts;
    }

    /**
     * Attempts to configure a codec across {@code attempts}, releasing and recreating the codec
     * instance whenever a non-final attempt throws a {@link RuntimeException} (such as
     * {@link IllegalArgumentException} or {@link MediaCodec.CodecException}).
     */
    @NonNull
    public static <T> ConfiguredCodec<T> configureWithFallback(
            @Nullable T initialCodec,
            @NonNull List<FormatAttempt> attempts,
            @NonNull CodecOperations<T> operations,
            @Nullable DiagnosticLogger logger
    ) throws IOException {
        if (attempts.isEmpty()) {
            operations.releaseQuietly(initialCodec);
            throw new IllegalArgumentException("At least one encoder format attempt is required");
        }
        T codec = initialCodec;
        for (int i = 0; i < attempts.size(); i++) {
            FormatAttempt attempt = attempts.get(i);
            boolean isLast = i == attempts.size() - 1;
            if (codec == null) {
                codec = operations.create();
            }
            try {
                operations.configure(codec, attempt.format);
                return new ConfiguredCodec<>(codec, attempt);
            } catch (RuntimeException e) {
                operations.releaseQuietly(codec);
                codec = null;
                if (logger != null) {
                    logger.log("AVC encoder configure failed for tier=" + attempt.tier
                            + (isLast ? " (final attempt)" : ", falling back")
                            + ": " + e);
                }
                if (isLast) {
                    throw e;
                }
            }
        }
        throw new IllegalStateException("Unreachable encoder fallback termination");
    }

    /**
     * Creates and configures an H.264/AVC {@link MediaCodec} encoder with deterministic tiered
     * fallback. Both recording and trimming paths call this helper so SPS/PPS stay aligned.
     */
    @NonNull
    public static ConfiguredCodec<MediaCodec> createAndConfigureAvcEncoder(
            int width,
            int height,
            int bitrate,
            int frameRate,
            int iFrameInterval,
            boolean qualityEnabled,
            boolean validateSizeAndRate,
            @Nullable DiagnosticLogger logger
    ) throws IOException {
        MediaCodec initialCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
        MediaCodecInfo.CodecProfileLevel[] profileLevels = null;
        try {
            MediaCodecInfo.CodecCapabilities capabilities = initialCodec.getCodecInfo()
                    .getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC);
            if (capabilities != null) {
                profileLevels = capabilities.profileLevels;
                if (validateSizeAndRate) {
                    MediaCodecInfo.VideoCapabilities videoCaps = capabilities.getVideoCapabilities();
                    if (videoCaps != null && (!videoCaps.isSizeSupported(width, height)
                            || !videoCaps.areSizeAndRateSupported(width, height, frameRate))) {
                        releaseCodecQuietly(initialCodec);
                        throw new IOException("Video encoder does not support "
                                + width + "x" + height + " at " + frameRate + " fps");
                    }
                }
            }
        } catch (IOException e) {
            releaseCodecQuietly(initialCodec);
            throw e;
        } catch (Throwable e) {
            if (logger != null) {
                logger.log("Unable to query AVC encoder capabilities; using safe fallback: " + e);
            }
        }

        List<FormatAttempt> attempts = buildCandidateAttempts(
                width,
                height,
                bitrate,
                frameRate,
                iFrameInterval,
                qualityEnabled,
                profileLevels,
                Build.VERSION.SDK_INT
        );
        return configureWithFallback(
                initialCodec,
                attempts,
                MEDIA_CODEC_OPERATIONS,
                logger
        );
    }

    /** Safely stops/releases a {@link MediaCodec} ignoring state errors. */
    public static void releaseCodecQuietly(@Nullable MediaCodec codec) {
        if (codec == null) return;
        try {
            codec.release();
        } catch (Throwable ignore) {
        }
    }

    private static final CodecOperations<MediaCodec> MEDIA_CODEC_OPERATIONS =
            new CodecOperations<MediaCodec>() {
                @NonNull
                @Override
                public MediaCodec create() throws IOException {
                    return MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
                }

                @Override
                public void configure(@NonNull MediaCodec codec, @NonNull MediaFormat format) {
                    codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                }

                @Override
                public void releaseQuietly(@Nullable MediaCodec codec) {
                    releaseCodecQuietly(codec);
                }
            };
}
