package tw.nekomimi.nekogram.roundvideo;

import android.app.Application;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.os.Build;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, manifest = Config.NONE, application = Application.class)
public class RoundVideoEncoderTuningTest {

    private static MediaCodecInfo.CodecProfileLevel pl(int profile, int level) {
        MediaCodecInfo.CodecProfileLevel entry = new MediaCodecInfo.CodecProfileLevel();
        entry.profile = profile;
        entry.level = level;
        return entry;
    }

    private static final class FakeCodec {
        final int id;
        boolean configured;
        boolean released;

        FakeCodec(int id) {
            this.id = id;
        }
    }

    @Test
    public void computeRecommendedBitrateLiftsLowValuesPreservesMiddleAndClampsCap() {
        assertEquals(RoundVideoEncoderTuning.MIN_BITRATE_360_30,
                RoundVideoEncoderTuning.computeRecommendedBitrate(800_000, 360, 30));
        assertEquals(RoundVideoEncoderTuning.MIN_BITRATE_384_30,
                RoundVideoEncoderTuning.computeRecommendedBitrate(1_024_000, 384, 30));
        assertEquals(RoundVideoEncoderTuning.MIN_BITRATE_480_30,
                RoundVideoEncoderTuning.computeRecommendedBitrate(1_200_000, 480, 30));
        assertEquals(RoundVideoEncoderTuning.MIN_BITRATE_600_30,
                RoundVideoEncoderTuning.computeRecommendedBitrate(1_200_000, 640, 30));

        assertEquals(RoundVideoEncoderTuning.MIN_BITRATE_360_60,
                RoundVideoEncoderTuning.computeRecommendedBitrate(1_000_000, 360, 60));
        assertEquals(RoundVideoEncoderTuning.MIN_BITRATE_384_60,
                RoundVideoEncoderTuning.computeRecommendedBitrate(1_200_000, 384, 60));
        assertEquals(RoundVideoEncoderTuning.MIN_BITRATE_480_60,
                RoundVideoEncoderTuning.computeRecommendedBitrate(1_200_000, 480, 60));
        assertEquals(RoundVideoEncoderTuning.MIN_BITRATE_600_60,
                RoundVideoEncoderTuning.computeRecommendedBitrate(1_500_000, 640, 60));

        // Legacy server path: lifts low bitrates to floor.
        assertEquals(RoundVideoEncoderTuning.MIN_BITRATE_512_30,
                RoundVideoEncoderTuning.computeRecommendedBitrate(1_200_000, 512, 30));
        assertEquals(RoundVideoEncoderTuning.MIN_BITRATE_512_60,
                RoundVideoEncoderTuning.computeRecommendedBitrate(1_200_000, 512, 60));

        // Requested bitrate already above floor and under ceiling stays intact.
        assertEquals(2_000_000,
                RoundVideoEncoderTuning.computeRecommendedBitrate(2_000_000, 480, 30));

        // Hard cap keeps minute-long round videos within Telegram limits.
        assertEquals(RoundVideoEncoderTuning.MAX_BITRATE_BPS,
                RoundVideoEncoderTuning.computeRecommendedBitrate(5_000_000, 640, 60));

        // Non-positive requests safely map to floor and output is idempotent.
        int fromZero = RoundVideoEncoderTuning.computeRecommendedBitrate(0, 480, 30);
        assertEquals(RoundVideoEncoderTuning.MIN_BITRATE_480_30, fromZero);
        assertEquals(fromZero, RoundVideoEncoderTuning.computeRecommendedBitrate(fromZero, 480, 30));
    }

    @Test
    public void v2BitrateRespectsExplicitChoiceMigratesLegacyToAutoAndEnforcesCap() {
        // Auto (0) and legacy presets (750k / 1M / 1.2M) resolve to the calibrated Auto floor.
        assertEquals(RoundVideoEncoderTuning.MIN_BITRATE_480_30,
                RoundVideoEncoderTuning.resolveV2Bitrate(RoundVideoEncoderTuning.BITRATE_AUTO, 480, 30));
        assertEquals(RoundVideoEncoderTuning.MIN_BITRATE_480_30,
                RoundVideoEncoderTuning.resolveV2Bitrate(750_000, 480, 30));
        assertEquals(RoundVideoEncoderTuning.MIN_BITRATE_480_30,
                RoundVideoEncoderTuning.resolveV2Bitrate(1_000_000, 480, 30));
        assertEquals(RoundVideoEncoderTuning.MIN_BITRATE_480_30,
                RoundVideoEncoderTuning.resolveV2Bitrate(1_200_000, 480, 30));
        assertEquals(RoundVideoEncoderTuning.MIN_BITRATE_600_30,
                RoundVideoEncoderTuning.resolveV2Bitrate(RoundVideoEncoderTuning.BITRATE_AUTO, 640, 30));
        assertEquals(RoundVideoEncoderTuning.MIN_BITRATE_600_60,
                RoundVideoEncoderTuning.resolveV2Bitrate(RoundVideoEncoderTuning.BITRATE_AUTO, 640, 60));

        // Explicit V2 choice is NOT silently raised to the floor.
        assertEquals(1_500_000,
                RoundVideoEncoderTuning.resolveV2Bitrate(1_500_000, 480, 30));
        assertEquals(1_500_000,
                RoundVideoEncoderTuning.resolveV2Bitrate(1_500_000, 640, 60));
        assertEquals(2_000_000,
                RoundVideoEncoderTuning.resolveV2Bitrate(2_000_000, 640, 60));
        assertEquals(3_000_000,
                RoundVideoEncoderTuning.resolveV2Bitrate(3_000_000, 512, 30));

        // Hard ceiling is always enforced.
        assertEquals(RoundVideoEncoderTuning.MAX_BITRATE_BPS,
                RoundVideoEncoderTuning.resolveV2Bitrate(6_000_000, 640, 60));

        // I-frame interval and 512/640 encoder fallback.
        assertEquals(2, RoundVideoEncoderTuning.recommendedIFrameIntervalSeconds(30, true));
        assertEquals(1, RoundVideoEncoderTuning.recommendedIFrameIntervalSeconds(60, true));
        assertEquals(1, RoundVideoEncoderTuning.recommendedIFrameIntervalSeconds(30, false));
        assertEquals(480, RoundVideoEncoderTuning.resolveSupportedSquareSize(640, false));
        assertEquals(640, RoundVideoEncoderTuning.resolveSupportedSquareSize(640, true));
        assertEquals(480, RoundVideoEncoderTuning.resolveSupportedSquareSize(512, false));
        assertEquals(360, RoundVideoEncoderTuning.resolveSupportedSquareSize(360, false));
    }

    @Test
    public void requiredAvcLevelCoversSquareSizesAndFrameRates() {
        assertEquals(MediaCodecInfo.CodecProfileLevel.AVCLevel31,
                RoundVideoEncoderTuning.requiredAvcLevel(360, 30));
        assertEquals(MediaCodecInfo.CodecProfileLevel.AVCLevel31,
                RoundVideoEncoderTuning.requiredAvcLevel(384, 30));
        assertEquals(MediaCodecInfo.CodecProfileLevel.AVCLevel31,
                RoundVideoEncoderTuning.requiredAvcLevel(480, 60));
        assertEquals(MediaCodecInfo.CodecProfileLevel.AVCLevel31,
                RoundVideoEncoderTuning.requiredAvcLevel(512, 30));
        assertEquals(MediaCodecInfo.CodecProfileLevel.AVCLevel31,
                RoundVideoEncoderTuning.requiredAvcLevel(512, 60));
        assertEquals(MediaCodecInfo.CodecProfileLevel.AVCLevel31,
                RoundVideoEncoderTuning.requiredAvcLevel(640, 30));
        assertEquals(MediaCodecInfo.CodecProfileLevel.AVCLevel32,
                RoundVideoEncoderTuning.requiredAvcLevel(640, 60));
        assertEquals(MediaCodecInfo.CodecProfileLevel.AVCLevel32,
                RoundVideoEncoderTuning.requiredAvcLevel(720, 60));
        assertEquals(MediaCodecInfo.CodecProfileLevel.AVCLevel4,
                RoundVideoEncoderTuning.requiredAvcLevel(1080, 60));
    }

    @Test
    public void selectPreferredProfileLevelsOrdersHighThenMainAndChecksLevel() {
        MediaCodecInfo.CodecProfileLevel[] both = {
                pl(MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline, MediaCodecInfo.CodecProfileLevel.AVCLevel4),
                pl(MediaCodecInfo.CodecProfileLevel.AVCProfileMain, MediaCodecInfo.CodecProfileLevel.AVCLevel4),
                pl(MediaCodecInfo.CodecProfileLevel.AVCProfileHigh, MediaCodecInfo.CodecProfileLevel.AVCLevel51)
        };
        List<RoundVideoEncoderTuning.ProfileLevelChoice> choices =
                RoundVideoEncoderTuning.selectPreferredProfileLevels(both, 480, 30);
        assertEquals(2, choices.size());
        assertEquals(MediaCodecInfo.CodecProfileLevel.AVCProfileHigh, choices.get(0).profile);
        assertEquals(MediaCodecInfo.CodecProfileLevel.AVCLevel31, choices.get(0).level);
        assertEquals(MediaCodecInfo.CodecProfileLevel.AVCProfileMain, choices.get(1).profile);
        assertEquals(MediaCodecInfo.CodecProfileLevel.AVCLevel31, choices.get(1).level);

        MediaCodecInfo.CodecProfileLevel[] highTooLow = {
                null,
                pl(MediaCodecInfo.CodecProfileLevel.AVCProfileHigh, MediaCodecInfo.CodecProfileLevel.AVCLevel3),
                pl(MediaCodecInfo.CodecProfileLevel.AVCProfileMain, MediaCodecInfo.CodecProfileLevel.AVCLevel32)
        };
        RoundVideoEncoderTuning.ProfileLevelChoice best =
                RoundVideoEncoderTuning.selectBestProfileLevel(highTooLow, 640, 60);
        assertNotNull(best);
        assertEquals(MediaCodecInfo.CodecProfileLevel.AVCProfileMain, best.profile);
        assertEquals(MediaCodecInfo.CodecProfileLevel.AVCLevel32, best.level);

        MediaCodecInfo.CodecProfileLevel[] baselineOnly = {
                pl(MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline, MediaCodecInfo.CodecProfileLevel.AVCLevel4)
        };
        assertNull(RoundVideoEncoderTuning.selectBestProfileLevel(baselineOnly, 480, 30));
        assertNull(RoundVideoEncoderTuning.selectBestProfileLevel(null, 480, 30));
        assertTrue(RoundVideoEncoderTuning.selectPreferredProfileLevels(
                new MediaCodecInfo.CodecProfileLevel[0], 480, 30).isEmpty());
    }

    @Test
    public void bt709MetadataAppliedOnlyOnApi24AndAbove() {
        MediaFormat api23 = RoundVideoEncoderTuning.createBaseAvcFormat(480, 480, 1_650_000, 30, 1);
        RoundVideoEncoderTuning.applyBt709ColorMetadata(api23, Build.VERSION_CODES.M);
        assertFalse(api23.containsKey(MediaFormat.KEY_COLOR_STANDARD));
        assertFalse(api23.containsKey(MediaFormat.KEY_COLOR_TRANSFER));
        assertFalse(api23.containsKey(MediaFormat.KEY_COLOR_RANGE));

        MediaFormat api24 = RoundVideoEncoderTuning.createBaseAvcFormat(480, 480, 1_650_000, 30, 1);
        RoundVideoEncoderTuning.applyBt709ColorMetadata(api24, Build.VERSION_CODES.N);
        assertEquals(MediaFormat.COLOR_STANDARD_BT709, api24.getInteger(MediaFormat.KEY_COLOR_STANDARD));
        assertEquals(MediaFormat.COLOR_TRANSFER_SDR_VIDEO, api24.getInteger(MediaFormat.KEY_COLOR_TRANSFER));
        assertEquals(MediaFormat.COLOR_RANGE_LIMITED, api24.getInteger(MediaFormat.KEY_COLOR_RANGE));
    }

    @Test
    public void buildCandidateAttemptsRespectsQualityToggleApiLevelAndZeroBFrames() {
        MediaCodecInfo.CodecProfileLevel[] both = {
                pl(MediaCodecInfo.CodecProfileLevel.AVCProfileHigh, MediaCodecInfo.CodecProfileLevel.AVCLevel41),
                pl(MediaCodecInfo.CodecProfileLevel.AVCProfileMain, MediaCodecInfo.CodecProfileLevel.AVCLevel41)
        };

        // Default chain (BT.709 disabled by default): High -> Main -> Baseline, all High/Main with MAX_B_FRAMES = 0 on API 29+.
        List<RoundVideoEncoderTuning.FormatAttempt> defaultChain =
                RoundVideoEncoderTuning.buildCandidateAttempts(
                        480, 480, 1_200_000, 30, 2, true, both, Build.VERSION_CODES.Q
                );
        assertEquals(3, defaultChain.size());
        assertEquals(RoundVideoEncoderTuning.AppliedTier.HIGH_PROFILE, defaultChain.get(0).tier);
        assertEquals(RoundVideoEncoderTuning.AppliedTier.MAIN_PROFILE, defaultChain.get(1).tier);
        assertEquals(RoundVideoEncoderTuning.AppliedTier.BASELINE_FALLBACK, defaultChain.get(2).tier);
        for (int i = 0; i < 2; i++) {
            MediaFormat fmt = defaultChain.get(i).format;
            assertTrue(fmt.containsKey(MediaFormat.KEY_MAX_B_FRAMES));
            assertEquals(0, fmt.getInteger(MediaFormat.KEY_MAX_B_FRAMES));
            assertFalse(fmt.containsKey(MediaFormat.KEY_COLOR_STANDARD));
        }

        // With BT.709 opt-in enabled on API 29+: 4 attempts, High/Main still enforce MAX_B_FRAMES = 0.
        List<RoundVideoEncoderTuning.FormatAttempt> fullChain =
                RoundVideoEncoderTuning.buildCandidateAttempts(
                        480, 480, 1_200_000, 30, 2, true, true, true, false, both, Build.VERSION_CODES.Q
                );
        assertEquals(4, fullChain.size());
        assertEquals(RoundVideoEncoderTuning.AppliedTier.HIGH_PROFILE_BT709, fullChain.get(0).tier);
        assertEquals(RoundVideoEncoderTuning.AppliedTier.MAIN_PROFILE_BT709, fullChain.get(1).tier);
        assertEquals(RoundVideoEncoderTuning.AppliedTier.BT709_ONLY, fullChain.get(2).tier);
        assertEquals(RoundVideoEncoderTuning.AppliedTier.BASELINE_FALLBACK, fullChain.get(3).tier);

        MediaFormat highFmt = fullChain.get(0).format;
        assertEquals(RoundVideoEncoderTuning.MIN_BITRATE_480_30, highFmt.getInteger(MediaFormat.KEY_BIT_RATE));
        assertEquals(MediaCodecInfo.CodecProfileLevel.AVCProfileHigh, highFmt.getInteger(MediaFormat.KEY_PROFILE));
        assertEquals(MediaCodecInfo.CodecProfileLevel.AVCLevel31, highFmt.getInteger(MediaFormat.KEY_LEVEL));
        assertEquals(0, highFmt.getInteger(MediaFormat.KEY_MAX_B_FRAMES));
        assertEquals(MediaFormat.COLOR_STANDARD_BT709, highFmt.getInteger(MediaFormat.KEY_COLOR_STANDARD));

        MediaFormat mainFmt = fullChain.get(1).format;
        assertEquals(0, mainFmt.getInteger(MediaFormat.KEY_MAX_B_FRAMES));

        MediaFormat colorOnlyFmt = fullChain.get(2).format;
        assertFalse(colorOnlyFmt.containsKey(MediaFormat.KEY_PROFILE));
        assertFalse(colorOnlyFmt.containsKey(MediaFormat.KEY_LEVEL));
        assertEquals(MediaFormat.COLOR_STANDARD_BT709, colorOnlyFmt.getInteger(MediaFormat.KEY_COLOR_STANDARD));

        MediaFormat baseFmt = fullChain.get(3).format;
        assertFalse(baseFmt.containsKey(MediaFormat.KEY_PROFILE));
        assertFalse(baseFmt.containsKey(MediaFormat.KEY_LEVEL));
        assertFalse(baseFmt.containsKey(MediaFormat.KEY_COLOR_STANDARD));

        // API < 29 with avoidHighProfilePreQ=true skips High profile and falls back to Main -> Baseline.
        List<RoundVideoEncoderTuning.FormatAttempt> preQAvoidHigh =
                RoundVideoEncoderTuning.buildCandidateAttempts(
                        480, 480, 1_500_000, 30, 2, true, false, false, true, both, Build.VERSION_CODES.P
                );
        assertEquals(2, preQAvoidHigh.size());
        assertEquals(RoundVideoEncoderTuning.AppliedTier.MAIN_PROFILE, preQAvoidHigh.get(0).tier);
        assertEquals(1_500_000, preQAvoidHigh.get(0).format.getInteger(MediaFormat.KEY_BIT_RATE));
        assertFalse(preQAvoidHigh.get(0).format.containsKey(MediaFormat.KEY_MAX_B_FRAMES));
        assertEquals(RoundVideoEncoderTuning.AppliedTier.BASELINE_FALLBACK, preQAvoidHigh.get(1).tier);

        List<RoundVideoEncoderTuning.FormatAttempt> api23Chain =
                RoundVideoEncoderTuning.buildCandidateAttempts(
                        480, 480, 1_200_000, 30, 1, true, both, Build.VERSION_CODES.M
                );
        assertEquals(3, api23Chain.size());
        assertEquals(RoundVideoEncoderTuning.AppliedTier.HIGH_PROFILE, api23Chain.get(0).tier);
        assertEquals(RoundVideoEncoderTuning.AppliedTier.MAIN_PROFILE, api23Chain.get(1).tier);
        assertEquals(RoundVideoEncoderTuning.AppliedTier.BASELINE_FALLBACK, api23Chain.get(2).tier);

        List<RoundVideoEncoderTuning.FormatAttempt> disabledChain =
                RoundVideoEncoderTuning.buildCandidateAttempts(
                        480, 480, 1_000_000, 30, 1, false, both, Build.VERSION_CODES.Q
                );
        assertEquals(1, disabledChain.size());
        assertEquals(RoundVideoEncoderTuning.AppliedTier.BASELINE_FALLBACK, disabledChain.get(0).tier);
        assertEquals(1_000_000, disabledChain.get(0).format.getInteger(MediaFormat.KEY_BIT_RATE));
    }

    @Test
    public void configureWithFallbackRecreatesAndReleasesFailedCodecsUntilSuccess() throws IOException {
        MediaCodecInfo.CodecProfileLevel[] both = {
                pl(MediaCodecInfo.CodecProfileLevel.AVCProfileHigh, MediaCodecInfo.CodecProfileLevel.AVCLevel4),
                pl(MediaCodecInfo.CodecProfileLevel.AVCProfileMain, MediaCodecInfo.CodecProfileLevel.AVCLevel4)
        };
        List<RoundVideoEncoderTuning.FormatAttempt> attempts =
                RoundVideoEncoderTuning.buildCandidateAttempts(
                        480, 480, 1_200_000, 30, 1, true, true, true, false, both, Build.VERSION_CODES.Q
                );

        // Fail High and Main -> succeed on BT709_ONLY (attempt index 2).
        ArrayList<FakeCodec> allCreated = new ArrayList<>();
        ArrayList<String> logs = new ArrayList<>();
        FakeCodec initial = new FakeCodec(0);
        allCreated.add(initial);
        RoundVideoEncoderTuning.ConfiguredCodec<FakeCodec> result =
                RoundVideoEncoderTuning.configureWithFallback(
                        initial,
                        attempts,
                        new RoundVideoEncoderTuning.CodecOperations<FakeCodec>() {
                            @NonNull
                            @Override
                            public FakeCodec create() {
                                FakeCodec codec = new FakeCodec(allCreated.size());
                                allCreated.add(codec);
                                return codec;
                            }

                            @Override
                            public void configure(@NonNull FakeCodec codec, @NonNull MediaFormat format) {
                                if (format.containsKey(MediaFormat.KEY_PROFILE)) {
                                    throw new IllegalArgumentException("Profile rejected");
                                }
                                codec.configured = true;
                            }

                            @Override
                            public void releaseQuietly(@Nullable FakeCodec codec) {
                                if (codec != null) codec.released = true;
                            }
                        },
                        logs::add
                );

        assertEquals(RoundVideoEncoderTuning.AppliedTier.BT709_ONLY, result.attempt.tier);
        assertEquals(3, allCreated.size());
        assertTrue(allCreated.get(0).released);
        assertTrue(allCreated.get(1).released);
        assertFalse(allCreated.get(2).released);
        assertTrue(allCreated.get(2).configured);
        assertEquals(2, logs.size());
    }

    @Test
    public void configureWithFallbackDropsColorMetadataWhenRejectedAndThrowsIfAllFail() throws IOException {
        MediaCodecInfo.CodecProfileLevel[] highOnly = {
                pl(MediaCodecInfo.CodecProfileLevel.AVCProfileHigh, MediaCodecInfo.CodecProfileLevel.AVCLevel4)
        };
        List<RoundVideoEncoderTuning.FormatAttempt> attempts =
                RoundVideoEncoderTuning.buildCandidateAttempts(
                        384, 384, 1_024_000, 30, 1, true, true, true, false, highOnly, Build.VERSION_CODES.Q
                );

        ArrayList<FakeCodec> created = new ArrayList<>();
        FakeCodec first = new FakeCodec(0);
        created.add(first);
        RoundVideoEncoderTuning.ConfiguredCodec<FakeCodec> fallbackResult =
                RoundVideoEncoderTuning.configureWithFallback(
                        first,
                        attempts,
                        new RoundVideoEncoderTuning.CodecOperations<FakeCodec>() {
                            @NonNull
                            @Override
                            public FakeCodec create() {
                                FakeCodec c = new FakeCodec(created.size());
                                created.add(c);
                                return c;
                            }

                            @Override
                            public void configure(@NonNull FakeCodec codec, @NonNull MediaFormat format) {
                                if (format.containsKey(MediaFormat.KEY_COLOR_STANDARD)) {
                                    throw new IllegalStateException("Color metadata unsupported");
                                }
                                codec.configured = true;
                            }

                            @Override
                            public void releaseQuietly(@Nullable FakeCodec codec) {
                                if (codec != null) codec.released = true;
                            }
                        },
                        null
                );

        assertEquals(RoundVideoEncoderTuning.AppliedTier.BASELINE_FALLBACK, fallbackResult.attempt.tier);
        assertEquals(3, created.size());
        assertTrue(created.get(0).released);
        assertTrue(created.get(1).released);
        assertFalse(created.get(2).released);

        // When every attempt fails, every created codec must be released and exception rethrown.
        ArrayList<FakeCodec> doomed = new ArrayList<>();
        FakeCodec doomedFirst = new FakeCodec(0);
        doomed.add(doomedFirst);
        try {
            RoundVideoEncoderTuning.configureWithFallback(
                    doomedFirst,
                    attempts,
                    new RoundVideoEncoderTuning.CodecOperations<FakeCodec>() {
                        @NonNull
                        @Override
                        public FakeCodec create() {
                            FakeCodec c = new FakeCodec(doomed.size());
                            doomed.add(c);
                            return c;
                        }

                        @Override
                        public void configure(@NonNull FakeCodec codec, @NonNull MediaFormat format) {
                            throw new IllegalArgumentException("Fatal encoder rejection");
                        }

                        @Override
                        public void releaseQuietly(@Nullable FakeCodec codec) {
                            if (codec != null) codec.released = true;
                        }
                    },
                    null
            );
            fail("Expected final configure failure to propagate");
        } catch (IllegalArgumentException expected) {
            assertEquals(3, doomed.size());
            for (FakeCodec c : doomed) {
                assertTrue(c.released);
            }
        }
    }

    @Test
    public void glShaderVariantsAreValidGles2TemplatesAndSafeTexelStepHandlesZero() {
        String[] shaders = {
                RoundVideoGlShader.createExternalCameraFragmentShader(false),
                RoundVideoGlShader.createExternalCameraFragmentShader(true),
                RoundVideoGlShader.createExternalMixFragmentShader(false),
                RoundVideoGlShader.createExternalMixFragmentShader(true),
                RoundVideoGlShader.createLegacyRecorderFragmentShader(false, false),
                RoundVideoGlShader.createLegacyRecorderFragmentShader(true, false),
                RoundVideoGlShader.createLegacyRecorderFragmentShader(false, true),
                RoundVideoGlShader.createLegacyRecorderFragmentShader(true, true)
        };
        for (String shader : shaders) {
            assertTrue(shader.startsWith("#extension GL_OES_EGL_image_external : require\n"));
            assertTrue(shader.contains("uniform samplerExternalOES sTexture;"));
            assertTrue(shader.contains("uniform vec2 " + RoundVideoGlShader.UNIFORM_TEXEL_SIZE + ";"));
            assertTrue(shader.contains("uniform float " + RoundVideoGlShader.UNIFORM_ENHANCE_STRENGTH + ";"));
            assertTrue(shader.contains("void main()"));
            assertTrue(shader.contains("gl_FragColor"));
            assertFalse(shader.contains("#version 300"));
            assertFalse(shader.contains("texture("));
        }

        assertEquals(0.0f, RoundVideoGlShader.safeTexelStep(0), 0.0f);
        assertEquals(0.0f, RoundVideoGlShader.safeTexelStep(-720), 0.0f);
        assertEquals(1.0f / 1080.0f, RoundVideoGlShader.safeTexelStep(1080), 1e-7f);

        // Scaled texel step is proportional to input/output clamped to [1.0, 2.5].
        assertEquals(1.0f / 480.0f, RoundVideoGlShader.scaledTexelStep(480, 480), 1e-7f);
        assertEquals(1.5f / 720.0f, RoundVideoGlShader.scaledTexelStep(720, 480), 1e-7f);
        assertEquals(2.25f / 1080.0f, RoundVideoGlShader.scaledTexelStep(1080, 480), 1e-7f);
        assertEquals(2.5f / 1920.0f, RoundVideoGlShader.scaledTexelStep(1920, 480), 1e-7f);
        assertEquals(0.0f, RoundVideoGlShader.clampStrength(-0.5f), 0.0f);
        assertEquals(0.5f, RoundVideoGlShader.clampStrength(0.5f), 1e-7f);
        assertEquals(1.0f, RoundVideoGlShader.clampStrength(2.0f), 0.0f);
    }

    @Test
    public void roundVideoAudioBitrateMatchesQualityToggle() {
        assertEquals(96_000, RoundVideoQualityConfig.resolveAudioBitrate(true));
        assertEquals(64_000, RoundVideoQualityConfig.resolveAudioBitrate(false));
    }
}
