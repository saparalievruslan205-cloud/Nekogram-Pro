package tw.nekomimi.nekogram.roundvideo;

import android.app.Application;
import android.content.Context;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CaptureRequest;
import android.util.Range;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.telegram.messenger.ApplicationLoader;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, manifest = Config.NONE, application = Application.class)
public class RoundVideoCameraTuningTest {

    private Context previousContext;

    @Before
    public void setUp() {
        previousContext = ApplicationLoader.applicationContext;
        Application app = RuntimeEnvironment.getApplication();
        ApplicationLoader.applicationContext = app;
        app.getSharedPreferences(RoundVideoQualityConfig.PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .clear()
                .commit();
        RoundVideoQualityConfig.resetCacheForTesting();
    }

    @After
    public void tearDown() {
        if (ApplicationLoader.applicationContext != null) {
            ApplicationLoader.applicationContext
                    .getSharedPreferences(RoundVideoQualityConfig.PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .clear()
                    .commit();
        }
        RoundVideoQualityConfig.resetCacheForTesting();
        ApplicationLoader.applicationContext = previousContext;
    }

    @Test
    public void qualityConfigDefaultsEnabledAndPersists() {
        assertTrue(RoundVideoQualityConfig.isEnabled());
        assertTrue(RoundVideoQualityConfig.isShaderEnhancementEnabled());
        assertTrue(RoundVideoQualityConfig.isLowLightAdaptiveFpsEnabled());

        RoundVideoQualityConfig.setEnabled(false);
        assertFalse(RoundVideoQualityConfig.isEnabled());
        assertFalse(RoundVideoQualityConfig.isShaderEnhancementEnabled());
        assertFalse(RoundVideoQualityConfig.isLowLightAdaptiveFpsEnabled());

        RoundVideoQualityConfig.resetCacheForTesting();
        assertFalse(RoundVideoQualityConfig.isEnabled());

        RoundVideoQualityConfig.setEnabled(true);
        RoundVideoQualityConfig.setShaderEnhancementEnabled(false);
        RoundVideoQualityConfig.resetCacheForTesting();
        assertTrue(RoundVideoQualityConfig.isEnabled());
        assertFalse(RoundVideoQualityConfig.isShaderEnhancementEnabled());
        assertTrue(RoundVideoQualityConfig.isLowLightAdaptiveFpsEnabled());

        RoundVideoQualityConfig.setLowLightAdaptiveFpsEnabled(false);
        RoundVideoQualityConfig.resetCacheForTesting();
        assertFalse(RoundVideoQualityConfig.isLowLightAdaptiveFpsEnabled());
    }

    @Test
    public void fullAndLevel3At30FpsSelectHighQualityNrAndAberrationButFastEdge() {
        int[] nrModes = {
                CaptureRequest.NOISE_REDUCTION_MODE_OFF,
                CaptureRequest.NOISE_REDUCTION_MODE_FAST,
                CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY
        };
        int[] edgeModes = {
                CaptureRequest.EDGE_MODE_OFF,
                CaptureRequest.EDGE_MODE_FAST,
                CaptureRequest.EDGE_MODE_HIGH_QUALITY
        };
        int[] awbModes = {
                CaptureRequest.CONTROL_AWB_MODE_OFF,
                CaptureRequest.CONTROL_AWB_MODE_AUTO
        };
        int[] antibandingModes = {
                CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_OFF,
                CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_AUTO
        };
        int[] aberrationModes = {
                CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_OFF,
                CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_FAST,
                CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_HIGH_QUALITY
        };
        int[] oisModes = {
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF,
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
        };
        int[] eisModes = {
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF,
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON
        };

        RoundVideoCameraTuning.IspConfig fullConfig = RoundVideoCameraTuning.resolveIspConfig(
                CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL,
                30,
                false,
                nrModes, edgeModes, awbModes, antibandingModes, aberrationModes, oisModes, eisModes
        );
        assertEquals(CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY, fullConfig.noiseReductionMode);
        assertEquals(CaptureRequest.EDGE_MODE_FAST, fullConfig.edgeMode);
        assertEquals(CaptureRequest.CONTROL_AWB_MODE_AUTO, fullConfig.awbMode);
        assertEquals(CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_AUTO, fullConfig.antibandingMode);
        assertEquals(CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_HIGH_QUALITY, fullConfig.aberrationMode);
        assertEquals(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON, fullConfig.opticalStabilizationMode);
        assertEquals(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF, fullConfig.videoStabilizationMode);
        assertTrue(fullConfig.hasAnySetting());

        RoundVideoCameraTuning.IspConfig level3Config = RoundVideoCameraTuning.resolveIspConfig(
                RoundVideoCameraTuning.HARDWARE_LEVEL_3,
                30,
                false,
                nrModes, edgeModes, awbModes, antibandingModes, aberrationModes, oisModes, eisModes
        );
        assertEquals(fullConfig, level3Config);
    }

    @Test
    public void sixtyFpsAndWeakHardwareAndLowEndUseFastModes() {
        int[] nrModes = {
                CaptureRequest.NOISE_REDUCTION_MODE_FAST,
                CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY
        };
        int[] aberrationModes = {
                CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_FAST,
                CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_HIGH_QUALITY
        };

        RoundVideoCameraTuning.IspConfig fps60 = RoundVideoCameraTuning.resolveIspConfig(
                CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL,
                60,
                false,
                nrModes, null, null, null, aberrationModes, null, null
        );
        assertEquals(CaptureRequest.NOISE_REDUCTION_MODE_FAST, fps60.noiseReductionMode);
        assertEquals(CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_FAST, fps60.aberrationMode);

        RoundVideoCameraTuning.IspConfig lowEnd = RoundVideoCameraTuning.resolveIspConfig(
                CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL,
                30,
                true,
                nrModes, null, null, null, aberrationModes, null, null
        );
        assertEquals(CaptureRequest.NOISE_REDUCTION_MODE_FAST, lowEnd.noiseReductionMode);
        assertEquals(CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_FAST, lowEnd.aberrationMode);

        RoundVideoCameraTuning.IspConfig limited = RoundVideoCameraTuning.resolveIspConfig(
                CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED,
                30,
                false,
                nrModes, null, null, null, aberrationModes, null, null
        );
        assertEquals(CaptureRequest.NOISE_REDUCTION_MODE_FAST, limited.noiseReductionMode);
        assertEquals(CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_FAST, limited.aberrationMode);

        RoundVideoCameraTuning.IspConfig legacy = RoundVideoCameraTuning.resolveIspConfig(
                CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY,
                30,
                false,
                nrModes, null, null, null, aberrationModes, null, null
        );
        assertEquals(CaptureRequest.NOISE_REDUCTION_MODE_FAST, legacy.noiseReductionMode);
        assertEquals(CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_FAST, legacy.aberrationMode);
    }

    @Test
    public void stabilizationIsMutuallyExclusiveAndNeverSetsUnadvertisedValues() {
        RoundVideoCameraTuning.IspConfig eisOnlyWithOisOff = RoundVideoCameraTuning.resolveIspConfig(
                CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED,
                30,
                false,
                null, null, null, null, null,
                new int[]{CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF},
                new int[]{
                        CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF,
                        CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON
                }
        );
        assertEquals(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF, eisOnlyWithOisOff.opticalStabilizationMode);
        assertEquals(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON, eisOnlyWithOisOff.videoStabilizationMode);

        RoundVideoCameraTuning.IspConfig eisOnlyNoOisKey = RoundVideoCameraTuning.resolveIspConfig(
                CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED,
                30,
                false,
                null, null, null, null, null,
                null,
                new int[]{CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON}
        );
        assertEquals(RoundVideoCameraTuning.MODE_UNSET, eisOnlyNoOisKey.opticalStabilizationMode);
        assertEquals(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON, eisOnlyNoOisKey.videoStabilizationMode);

        RoundVideoCameraTuning.IspConfig oisOnlyNoEisKey = RoundVideoCameraTuning.resolveIspConfig(
                CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL,
                30,
                false,
                null, null, null, null, null,
                new int[]{CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON},
                null
        );
        assertEquals(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON, oisOnlyNoEisKey.opticalStabilizationMode);
        assertEquals(RoundVideoCameraTuning.MODE_UNSET, oisOnlyNoEisKey.videoStabilizationMode);

        RoundVideoCameraTuning.IspConfig empty = RoundVideoCameraTuning.resolveIspConfig(
                CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY,
                30,
                false,
                null,
                new int[]{CaptureRequest.EDGE_MODE_HIGH_QUALITY},
                null, null, null, null, null
        );
        assertFalse(empty.hasAnySetting());
    }

    @Test
    public void nullCharacteristicsProducesEmptyIspConfig() {
        RoundVideoCameraTuning.IspConfig config = RoundVideoCameraTuning.resolveIspConfig(null, 30, false);
        assertFalse(config.hasAnySetting());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void lowLightFpsAt30PrefersLowestBoundIn15To24Window() {
        Range<Integer>[] ranges = new Range[]{
                new Range<>(5, 30),
                new Range<>(7, 30),
                new Range<>(15, 30),
                new Range<>(20, 30),
                new Range<>(24, 30),
                new Range<>(30, 30),
                new Range<>(30, 60)
        };
        assertEquals(new Range<>(15, 30), RoundVideoCameraTuning.selectLowLightFriendlyFpsRange(ranges, 30));

        Range<Integer>[] without15 = new Range[]{
                new Range<>(7, 30),
                new Range<>(20, 30),
                new Range<>(24, 30),
                new Range<>(30, 30)
        };
        assertEquals(new Range<>(20, 30), RoundVideoCameraTuning.selectLowLightFriendlyFpsRange(without15, 30));

        Range<Integer>[] only24 = new Range[]{
                new Range<>(24, 30),
                new Range<>(30, 30)
        };
        assertEquals(new Range<>(24, 30), RoundVideoCameraTuning.selectLowLightFriendlyFpsRange(only24, 30));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void lowLightFpsAt30FallbacksAvoidChoppyRatesAndUnsupportedRanges() {
        Range<Integer>[] tightVsWide = new Range[]{
                new Range<>(10, 30),
                new Range<>(25, 30),
                new Range<>(30, 30)
        };
        assertEquals(new Range<>(25, 30), RoundVideoCameraTuning.selectLowLightFriendlyFpsRange(tightVsWide, 30));

        Range<Integer>[] weakFrontSensor = new Range[]{
                new Range<>(10, 30),
                new Range<>(12, 30),
                new Range<>(30, 30)
        };
        assertEquals(new Range<>(12, 30), RoundVideoCameraTuning.selectLowLightFriendlyFpsRange(weakFrontSensor, 30));

        Range<Integer>[] tooChoppyVsLocked = new Range[]{
                new Range<>(5, 30),
                new Range<>(30, 30)
        };
        assertEquals(new Range<>(30, 30), RoundVideoCameraTuning.selectLowLightFriendlyFpsRange(tooChoppyVsLocked, 30));

        Range<Integer>[] containing60 = new Range[]{
                new Range<>(15, 60),
                new Range<>(24, 60)
        };
        assertEquals(new Range<>(24, 60), RoundVideoCameraTuning.selectLowLightFriendlyFpsRange(containing60, 30));

        Range<Integer>[] below30Only = new Range[]{
                new Range<>(10, 20),
                new Range<>(15, 24),
                new Range<>(24, 24)
        };
        assertEquals(new Range<>(15, 24), RoundVideoCameraTuning.selectLowLightFriendlyFpsRange(below30Only, 30));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void fpsSelectionAt60Preserves60AndReturnsNullWhenUnsupported() {
        Range<Integer>[] with60 = new Range[]{
                new Range<>(15, 30),
                new Range<>(30, 30),
                new Range<>(15, 60),
                new Range<>(30, 60),
                new Range<>(60, 60)
        };
        assertEquals(new Range<>(30, 60), RoundVideoCameraTuning.selectLowLightFriendlyFpsRange(with60, 60));

        Range<Integer>[] locked60Only = new Range[]{
                new Range<>(15, 30),
                new Range<>(60, 60)
        };
        assertEquals(new Range<>(60, 60), RoundVideoCameraTuning.selectLowLightFriendlyFpsRange(locked60Only, 60));

        Range<Integer>[] only30 = new Range[]{
                new Range<>(15, 30),
                new Range<>(30, 30)
        };
        assertNull(RoundVideoCameraTuning.selectLowLightFriendlyFpsRange(only30, 60));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void standardFpsAndInvalidInputsAreHandledSafely() {
        Range<Integer>[] ranges = new Range[]{
                null,
                new Range<>(0, 30),
                new Range<>(15, 30),
                new Range<>(30, 30)
        };
        assertEquals(new Range<>(30, 30), RoundVideoCameraTuning.selectStandardFpsRange(ranges, 30));
        assertEquals(new Range<>(15, 30), RoundVideoCameraTuning.selectLowLightFriendlyFpsRange(ranges, 30));

        assertNull(RoundVideoCameraTuning.selectLowLightFriendlyFpsRange(null, 30));
        assertNull(RoundVideoCameraTuning.selectLowLightFriendlyFpsRange(new Range[0], 30));
        assertNull(RoundVideoCameraTuning.selectLowLightFriendlyFpsRange(ranges, 0));
        assertNull(RoundVideoCameraTuning.selectStandardFpsRange(null, 30));
    }
}
