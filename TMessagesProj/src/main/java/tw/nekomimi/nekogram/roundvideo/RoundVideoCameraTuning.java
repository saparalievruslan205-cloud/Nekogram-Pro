package tw.nekomimi.nekogram.roundvideo;

import android.annotation.TargetApi;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CaptureRequest;
import android.os.Build;
import android.util.Range;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.telegram.messenger.FileLog;

import java.util.Objects;

/**
 * Capability-checked Camera2 ISP and low-light adaptive FPS selection for round videos.
 * Pure decision methods operate on primitive arrays and {@link Range} values so every device
 * profile can be verified deterministically in unit tests without live camera hardware.
 */
@TargetApi(Build.VERSION_CODES.LOLLIPOP)
public final class RoundVideoCameraTuning {

    /** Sentinel indicating a {@link CaptureRequest} key should be left at the template default. */
    public static final int MODE_UNSET = -1;

    /** Preferred lower FPS bound window for 30 fps low-light exposure headroom. */
    public static final int MIN_PREFERRED_ADAPTIVE_FPS = 15;
    public static final int MAX_PREFERRED_ADAPTIVE_FPS = 24;

    /** Minimum acceptable adaptive lower bound for weak front sensors lacking [15..24, 30]. */
    public static final int MIN_FALLBACK_ADAPTIVE_FPS = 10;

    /** Matches {@code CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3} (added in API 24). */
    public static final int HARDWARE_LEVEL_3 = 3;

    private RoundVideoCameraTuning() {
    }

    /** Immutable ISP mode choices derived from advertised {@link CameraCharacteristics}. */
    public static final class IspConfig {
        public final int noiseReductionMode;
        public final int edgeMode;
        public final int awbMode;
        public final int antibandingMode;
        public final int aberrationMode;
        public final int opticalStabilizationMode;
        public final int videoStabilizationMode;

        public IspConfig(
                int noiseReductionMode,
                int edgeMode,
                int awbMode,
                int antibandingMode,
                int aberrationMode,
                int opticalStabilizationMode,
                int videoStabilizationMode
        ) {
            this.noiseReductionMode = noiseReductionMode;
            this.edgeMode = edgeMode;
            this.awbMode = awbMode;
            this.antibandingMode = antibandingMode;
            this.aberrationMode = aberrationMode;
            this.opticalStabilizationMode = opticalStabilizationMode;
            this.videoStabilizationMode = videoStabilizationMode;
        }

        public boolean hasAnySetting() {
            return noiseReductionMode != MODE_UNSET
                    || edgeMode != MODE_UNSET
                    || awbMode != MODE_UNSET
                    || antibandingMode != MODE_UNSET
                    || aberrationMode != MODE_UNSET
                    || opticalStabilizationMode != MODE_UNSET
                    || videoStabilizationMode != MODE_UNSET;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof IspConfig)) return false;
            IspConfig other = (IspConfig) o;
            return noiseReductionMode == other.noiseReductionMode
                    && edgeMode == other.edgeMode
                    && awbMode == other.awbMode
                    && antibandingMode == other.antibandingMode
                    && aberrationMode == other.aberrationMode
                    && opticalStabilizationMode == other.opticalStabilizationMode
                    && videoStabilizationMode == other.videoStabilizationMode;
        }

        @Override
        public int hashCode() {
            return Objects.hash(
                    noiseReductionMode,
                    edgeMode,
                    awbMode,
                    antibandingMode,
                    aberrationMode,
                    opticalStabilizationMode,
                    videoStabilizationMode
            );
        }

        @NonNull
        @Override
        public String toString() {
            return "IspConfig{nr=" + noiseReductionMode
                    + ", edge=" + edgeMode
                    + ", awb=" + awbMode
                    + ", antibanding=" + antibandingMode
                    + ", aberration=" + aberrationMode
                    + ", ois=" + opticalStabilizationMode
                    + ", eis=" + videoStabilizationMode + "}";
        }
    }

    /**
     * Returns whether the Camera2 hardware level supports FULL/LEVEL_3 high-quality ISP passes
     * without stalling 30 fps video pipelines.
     */
    public static boolean isHighCapabilityHardware(int hardwareLevel) {
        return hardwareLevel == CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL
                || hardwareLevel == HARDWARE_LEVEL_3;
    }

    /**
     * Resolves safe ISP modes strictly from the capabilities advertised by the camera HAL.
     *
     * <p>High-quality noise reduction and chromatic-aberration correction are restricted to
     * {@code targetFps <= 30} on {@code FULL}/{@code LEVEL_3} non-low-end devices to avoid frame
     * drops on weaker ISPs or 60 fps streams. Edge enhancement prefers {@code FAST} to avoid
     * sharpening sensor grain. OIS and EIS are kept mutually exclusive.</p>
     */
    @NonNull
    public static IspConfig resolveIspConfig(
            int hardwareLevel,
            int targetFps,
            boolean lowEndDevice,
            @Nullable int[] availableNoiseReductionModes,
            @Nullable int[] availableEdgeModes,
            @Nullable int[] availableAwbModes,
            @Nullable int[] availableAntibandingModes,
            @Nullable int[] availableAberrationModes,
            @Nullable int[] availableOpticalStabilizationModes,
            @Nullable int[] availableVideoStabilizationModes
    ) {
        boolean allowHighQuality = targetFps > 0
                && targetFps <= 30
                && !lowEndDevice
                && isHighCapabilityHardware(hardwareLevel);

        int noiseReduction = MODE_UNSET;
        if (allowHighQuality && contains(
                availableNoiseReductionModes,
                CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY
        )) {
            noiseReduction = CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY;
        } else if (contains(
                availableNoiseReductionModes,
                CaptureRequest.NOISE_REDUCTION_MODE_FAST
        )) {
            noiseReduction = CaptureRequest.NOISE_REDUCTION_MODE_FAST;
        }

        int edge = contains(availableEdgeModes, CaptureRequest.EDGE_MODE_FAST)
                ? CaptureRequest.EDGE_MODE_FAST
                : MODE_UNSET;

        int awb = contains(availableAwbModes, CaptureRequest.CONTROL_AWB_MODE_AUTO)
                ? CaptureRequest.CONTROL_AWB_MODE_AUTO
                : MODE_UNSET;

        int antibanding = contains(
                availableAntibandingModes,
                CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_AUTO
        ) ? CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_AUTO : MODE_UNSET;

        int aberration = MODE_UNSET;
        if (allowHighQuality && contains(
                availableAberrationModes,
                CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_HIGH_QUALITY
        )) {
            aberration = CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_HIGH_QUALITY;
        } else if (contains(
                availableAberrationModes,
                CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_FAST
        )) {
            aberration = CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_FAST;
        }

        int ois = MODE_UNSET;
        int eis = MODE_UNSET;
        if (contains(
                availableOpticalStabilizationModes,
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
        )) {
            ois = CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON;
            if (contains(
                    availableVideoStabilizationModes,
                    CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF
            )) {
                eis = CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF;
            }
        } else if (contains(
                availableVideoStabilizationModes,
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON
        )) {
            eis = CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON;
            if (contains(
                    availableOpticalStabilizationModes,
                    CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF
            )) {
                ois = CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF;
            }
        }

        return new IspConfig(
                noiseReduction,
                edge,
                awb,
                antibanding,
                aberration,
                ois,
                eis
        );
    }

    /** Extracts advertised capabilities from {@link CameraCharacteristics} safely. */
    @NonNull
    public static IspConfig resolveIspConfig(
            @Nullable CameraCharacteristics characteristics,
            int targetFps,
            boolean lowEndDevice
    ) {
        if (characteristics == null) {
            return new IspConfig(
                    MODE_UNSET, MODE_UNSET, MODE_UNSET, MODE_UNSET,
                    MODE_UNSET, MODE_UNSET, MODE_UNSET
            );
        }
        Integer level = getSafe(characteristics, CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL);
        int hardwareLevel = level != null
                ? level
                : CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY;
        return resolveIspConfig(
                hardwareLevel,
                targetFps,
                lowEndDevice,
                getSafe(characteristics, CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES),
                getSafe(characteristics, CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES),
                getSafe(characteristics, CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES),
                getSafe(characteristics, CameraCharacteristics.CONTROL_AE_AVAILABLE_ANTIBANDING_MODES),
                getSafe(characteristics, CameraCharacteristics.COLOR_CORRECTION_AVAILABLE_ABERRATION_MODES),
                getSafe(characteristics, CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION),
                getSafe(characteristics, CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)
        );
    }

    /**
     * Applies resolved ISP settings to {@code builder}, isolating every key in a defensive
     * {@code try/catch} so exotic HALs rejecting an individual key never abort session startup.
     *
     * @return {@code true} if at least one key was applied.
     */
    public static boolean applyIspConfig(
            @NonNull CaptureRequest.Builder builder,
            @NonNull IspConfig config
    ) {
        boolean applied = false;
        applied |= setSafe(builder, CaptureRequest.NOISE_REDUCTION_MODE, config.noiseReductionMode);
        applied |= setSafe(builder, CaptureRequest.EDGE_MODE, config.edgeMode);
        applied |= setSafe(builder, CaptureRequest.CONTROL_AWB_MODE, config.awbMode);
        applied |= setSafe(builder, CaptureRequest.CONTROL_AE_ANTIBANDING_MODE, config.antibandingMode);
        applied |= setSafe(builder, CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE, config.aberrationMode);
        applied |= setSafe(builder, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, config.opticalStabilizationMode);
        applied |= setSafe(builder, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, config.videoStabilizationMode);
        return applied;
    }

    /**
     * Resolves and applies video ISP tuning for a Camera2 capture request.
     *
     * @return the applied {@link IspConfig}, or {@code null} if nothing was applied.
     */
    @Nullable
    public static IspConfig applyVideoIspTuning(
            @NonNull CaptureRequest.Builder builder,
            @Nullable CameraCharacteristics characteristics,
            int targetFps,
            boolean lowEndDevice
    ) {
        if (characteristics == null) {
            return null;
        }
        IspConfig config = resolveIspConfig(characteristics, targetFps, lowEndDevice);
        if (!config.hasAnySetting()) {
            return null;
        }
        return applyIspConfig(builder, config) ? config : null;
    }

    /**
     * Picks a low-light-friendly AE target FPS range from the camera's advertised list.
     *
     * <ul>
     *   <li>For {@code targetFps <= 30} (typically 30): prefers an adaptive range ending at
     *       {@code targetFps} with {@code lower} in {@code [15..24]} (picking the lowest bound
     *       in that window, e.g. {@code [15, 30]} over {@code [20, 30]} over {@code [24, 30]}),
     *       so exposure time can lengthen in dim lighting instead of boosting ISO and grain
     *       without dropping into choppy slideshow frame rates. Falls back to tight adaptive
     *       {@code [25..targetFps-1, targetFps]}, weak-sensor adaptive {@code [10..14, targetFps]},
     *       locked {@code [targetFps, targetFps]}, narrowest containing {@code targetFps}, and
     *       finally the range whose upper bound is closest to {@code targetFps}.</li>
     *   <li>For {@code targetFps > 30} (e.g. 60): preserves 60 fps behavior by accepting only
     *       ranges containing {@code targetFps} (preferring {@code [30, 60]} over {@code [60, 60]}
     *       with {@code lower >= targetFps / 2}). Returns {@code null} when {@code targetFps} is
     *       not advertised so callers can cleanly fall back to 30 fps.</li>
     * </ul>
     */
    @Nullable
    public static Range<Integer> selectLowLightFriendlyFpsRange(
            @Nullable Range<Integer>[] available,
            int targetFps
    ) {
        if (available == null || available.length == 0 || targetFps <= 0) {
            return null;
        }

        if (targetFps > 30) {
            int minimumFps = targetFps / 2;
            Range<Integer> variable = null;
            Range<Integer> narrowest = null;
            for (Range<Integer> range : available) {
                if (!isValidRange(range) || !containsFps(range, targetFps)) {
                    continue;
                }
                int lower = range.getLower();
                int upper = range.getUpper();
                if (upper == targetFps
                        && lower >= minimumFps
                        && (variable == null || lower < variable.getLower())) {
                    variable = range;
                }
                if (isNarrowerContaining(range, narrowest)) {
                    narrowest = range;
                }
            }
            return variable != null ? variable : narrowest;
        }

        int preferredMaxLower = Math.min(MAX_PREFERRED_ADAPTIVE_FPS, targetFps - 1);
        Range<Integer> preferredAdaptive = null;
        Range<Integer> tightAdaptive = null;
        Range<Integer> wideAdaptive = null;
        Range<Integer> lockedTarget = null;
        Range<Integer> narrowestContaining = null;
        Range<Integer> closestUpper = null;

        for (Range<Integer> range : available) {
            if (!isValidRange(range)) {
                continue;
            }
            int lower = range.getLower();
            int upper = range.getUpper();

            if (upper == targetFps) {
                if (lower == targetFps) {
                    lockedTarget = range;
                } else if (lower >= MIN_PREFERRED_ADAPTIVE_FPS && lower <= preferredMaxLower) {
                    if (preferredAdaptive == null || lower < preferredAdaptive.getLower()) {
                        preferredAdaptive = range;
                    }
                } else if (lower > preferredMaxLower && lower < targetFps) {
                    if (tightAdaptive == null || lower < tightAdaptive.getLower()) {
                        tightAdaptive = range;
                    }
                } else if (lower >= MIN_FALLBACK_ADAPTIVE_FPS && lower < MIN_PREFERRED_ADAPTIVE_FPS) {
                    if (wideAdaptive == null || lower > wideAdaptive.getLower()) {
                        wideAdaptive = range;
                    }
                }
            }

            if (containsFps(range, targetFps) && isNarrowerContaining(range, narrowestContaining)) {
                narrowestContaining = range;
            }

            if (isCloserFallback(range, closestUpper, targetFps)) {
                closestUpper = range;
            }
        }

        if (preferredAdaptive != null) return preferredAdaptive;
        if (tightAdaptive != null) return tightAdaptive;
        if (wideAdaptive != null) return wideAdaptive;
        if (lockedTarget != null) return lockedTarget;
        if (narrowestContaining != null) return narrowestContaining;
        return closestUpper;
    }

    /**
     * Picks a valid advertised FPS range closest to locked {@code targetFps} when low-light
     * adaptive FPS is disabled, avoiding hardcoded unadvertised ranges such as {@code [30, 60]}.
     */
    @Nullable
    public static Range<Integer> selectStandardFpsRange(
            @Nullable Range<Integer>[] available,
            int targetFps
    ) {
        if (available == null || available.length == 0 || targetFps <= 0) {
            return null;
        }
        Range<Integer> locked = null;
        Range<Integer> narrowest = null;
        Range<Integer> closest = null;
        for (Range<Integer> range : available) {
            if (!isValidRange(range)) {
                continue;
            }
            int lower = range.getLower();
            int upper = range.getUpper();
            if (lower == targetFps && upper == targetFps) {
                locked = range;
                break;
            }
            if (containsFps(range, targetFps) && isNarrowerContaining(range, narrowest)) {
                narrowest = range;
            }
            if (targetFps <= 30 && isCloserFallback(range, closest, targetFps)) {
                closest = range;
            }
        }
        if (locked != null) return locked;
        if (narrowest != null) return narrowest;
        return closest;
    }

    /** Helper returning advertised AE target FPS ranges without throwing on quirky HALs. */
    @Nullable
    public static Range<Integer>[] getAvailableFpsRanges(
            @Nullable CameraCharacteristics characteristics
    ) {
        if (characteristics == null) {
            return null;
        }
        return getSafe(characteristics, CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
    }

    private static boolean isValidRange(@Nullable Range<Integer> range) {
        if (range == null) return false;
        Integer lower = range.getLower();
        Integer upper = range.getUpper();
        return lower != null && upper != null && lower > 0 && upper >= lower;
    }

    private static boolean containsFps(@NonNull Range<Integer> range, int fps) {
        return range.getLower() <= fps && range.getUpper() >= fps;
    }

    private static boolean isNarrowerContaining(
            @NonNull Range<Integer> candidate,
            @Nullable Range<Integer> current
    ) {
        if (current == null) return true;
        int cLower = candidate.getLower();
        int curLower = current.getLower();
        if (cLower != curLower) return cLower > curLower;
        return candidate.getUpper() < current.getUpper();
    }

    private static boolean isCloserFallback(
            @NonNull Range<Integer> candidate,
            @Nullable Range<Integer> current,
            int targetFps
    ) {
        if (current == null) return true;
        int cDiff = Math.abs(candidate.getUpper() - targetFps);
        int curDiff = Math.abs(current.getUpper() - targetFps);
        if (cDiff != curDiff) return cDiff < curDiff;
        boolean cBelowOrEqual = candidate.getUpper() <= targetFps;
        boolean curBelowOrEqual = current.getUpper() <= targetFps;
        if (cBelowOrEqual != curBelowOrEqual) return cBelowOrEqual;
        int cBandDist = distanceToPreferredLower(candidate.getLower());
        int curBandDist = distanceToPreferredLower(current.getLower());
        if (cBandDist != curBandDist) return cBandDist < curBandDist;
        return candidate.getLower() < current.getLower();
    }

    private static int distanceToPreferredLower(int lower) {
        if (lower < MIN_PREFERRED_ADAPTIVE_FPS) {
            return MIN_PREFERRED_ADAPTIVE_FPS - lower;
        }
        if (lower > MAX_PREFERRED_ADAPTIVE_FPS) {
            return lower - MAX_PREFERRED_ADAPTIVE_FPS;
        }
        return 0;
    }

    private static boolean contains(@Nullable int[] values, int target) {
        if (values == null) return false;
        for (int value : values) {
            if (value == target) return true;
        }
        return false;
    }

    @Nullable
    private static <T> T getSafe(
            @NonNull CameraCharacteristics characteristics,
            @NonNull CameraCharacteristics.Key<T> key
    ) {
        try {
            return characteristics.get(key);
        } catch (Throwable e) {
            FileLog.e("RoundVideoCameraTuning failed reading " + key.getName(), e);
            return null;
        }
    }

    private static boolean setSafe(
            @NonNull CaptureRequest.Builder builder,
            @NonNull CaptureRequest.Key<Integer> key,
            int value
    ) {
        if (value == MODE_UNSET) {
            return false;
        }
        try {
            builder.set(key, value);
            return true;
        } catch (IllegalArgumentException | UnsupportedOperationException | SecurityException e) {
            FileLog.e("RoundVideoCameraTuning failed setting " + key.getName() + "=" + value, e);
            return false;
        }
    }
}
