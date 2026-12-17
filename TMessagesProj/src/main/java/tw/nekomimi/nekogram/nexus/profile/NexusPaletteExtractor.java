package tw.nekomimi.nekogram.nexus.profile;

import android.graphics.Bitmap;
import android.graphics.Color;

import androidx.annotation.ColorInt;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.Utilities;

/**
 * Dependency-free adaptive palette extractor for Nexus Profile Studio.
 * Downsamples source images to 48x48, performs HSL bucket quantization with
 * muddy-gray suppression, and derives WCAG-readable text and Liquid Glass tint colors.
 */
public final class NexusPaletteExtractor {

    public static final int SAMPLE_SIZE = 48;

    @ColorInt
    public static final int DEFAULT_PRIMARY = 0xFF1C2942;
    @ColorInt
    public static final int DEFAULT_SECONDARY = 0xFF2D436B;
    @ColorInt
    public static final int DEFAULT_ACCENT = 0xFF59B2FF;

    @ColorInt
    public static final int TEXT_LIGHT = 0xFFFFFFFF;
    @ColorInt
    public static final int TEXT_LIGHT_SUB = 0xCCFFFFFF;
    @ColorInt
    public static final int TEXT_DARK = 0xFF12161E;
    @ColorInt
    public static final int TEXT_DARK_SUB = 0xB812161E;

    private static final int HUE_BINS = 24;
    private static final int SAT_BINS = 3;
    private static final int LIGHT_BINS = 3;
    private static final int CHROMATIC_BUCKETS = HUE_BINS * SAT_BINS * LIGHT_BINS;
    private static final int NEUTRAL_BINS = 4;
    private static final int TOTAL_BUCKETS = CHROMATIC_BUCKETS + NEUTRAL_BINS;

    public interface Callback {
        void onPaletteExtracted(@NonNull PaletteResult result);
    }

    public static final class PaletteResult {
        @ColorInt public final int primaryColor;
        @ColorInt public final int secondaryColor;
        @ColorInt public final int accentColor;
        public final boolean isLightBackdrop;
        @ColorInt public final int onGlassTextColor;
        @ColorInt public final int onGlassSubtextColor;
        @ColorInt public final int glassTintColor;
        @ColorInt public final int glassRimTopColor;
        @ColorInt public final int glassRimBottomColor;

        public PaletteResult(
                @ColorInt int primaryColor,
                @ColorInt int secondaryColor,
                @ColorInt int accentColor,
                boolean isLightBackdrop,
                @ColorInt int onGlassTextColor,
                @ColorInt int onGlassSubtextColor,
                @ColorInt int glassTintColor,
                @ColorInt int glassRimTopColor,
                @ColorInt int glassRimBottomColor) {
            this.primaryColor = primaryColor;
            this.secondaryColor = secondaryColor;
            this.accentColor = accentColor;
            this.isLightBackdrop = isLightBackdrop;
            this.onGlassTextColor = onGlassTextColor;
            this.onGlassSubtextColor = onGlassSubtextColor;
            this.glassTintColor = glassTintColor;
            this.glassRimTopColor = glassRimTopColor;
            this.glassRimBottomColor = glassRimBottomColor;
        }
    }

    private NexusPaletteExtractor() {
    }

    public static void extractAsync(@Nullable Bitmap source, @NonNull Callback callback) {
        if (source == null || source.isRecycled()) {
            AndroidUtilities.runOnUIThread(() -> callback.onPaletteExtracted(defaultResult()));
            return;
        }
        final Bitmap snapshot = downsample(source);
        Utilities.globalQueue.postRunnable(() -> {
            final PaletteResult result = extractFromSampled(snapshot);
            if (snapshot != null && snapshot != source && !snapshot.isRecycled()) {
                snapshot.recycle();
            }
            AndroidUtilities.runOnUIThread(() -> callback.onPaletteExtracted(result));
        });
    }

    @NonNull
    public static PaletteResult extract(@Nullable Bitmap source) {
        if (source == null || source.isRecycled() || source.getWidth() <= 0 || source.getHeight() <= 0) {
            return defaultResult();
        }
        Bitmap sampled = downsample(source);
        try {
            return extractFromSampled(sampled);
        } finally {
            if (sampled != null && sampled != source && !sampled.isRecycled()) {
                sampled.recycle();
            }
        }
    }

    @Nullable
    private static Bitmap downsample(@NonNull Bitmap source) {
        int w = source.getWidth();
        int h = source.getHeight();
        if (w <= 0 || h <= 0) {
            return null;
        }
        if (w <= SAMPLE_SIZE && h <= SAMPLE_SIZE) {
            return source;
        }
        float scale = Math.min((float) SAMPLE_SIZE / w, (float) SAMPLE_SIZE / h);
        int dstW = Math.max(1, Math.round(w * scale));
        int dstH = Math.max(1, Math.round(h * scale));
        return Bitmap.createScaledBitmap(source, dstW, dstH, true);
    }

    @NonNull
    private static PaletteResult extractFromSampled(@Nullable Bitmap bitmap) {
        if (bitmap == null || bitmap.isRecycled() || bitmap.getWidth() <= 0 || bitmap.getHeight() <= 0) {
            return defaultResult();
        }
        final int w = bitmap.getWidth();
        final int h = bitmap.getHeight();
        final int[] pixels = new int[w * h];
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h);

        final int[] count = new int[TOTAL_BUCKETS];
        final long[] sumR = new long[TOTAL_BUCKETS];
        final long[] sumG = new long[TOTAL_BUCKETS];
        final long[] sumB = new long[TOTAL_BUCKETS];
        final float[] hsl = new float[3];

        int validPixels = 0;
        int chromaticPixels = 0;
        double luminanceSum = 0.0;

        for (int pixel : pixels) {
            int alpha = Color.alpha(pixel);
            if (alpha < 128) {
                continue;
            }
            int r = Color.red(pixel);
            int g = Color.green(pixel);
            int b = Color.blue(pixel);
            int opaque = Color.rgb(r, g, b);
            validPixels++;
            luminanceSum += ColorUtils.calculateLuminance(opaque);

            ColorUtils.RGBToHSL(r, g, b, hsl);
            float hue = hsl[0];
            float sat = hsl[1];
            float light = hsl[2];

            int bucket;
            if (sat < 0.14f || light < 0.06f || light > 0.95f) {
                int lBin = Math.min(NEUTRAL_BINS - 1, Math.max(0, (int) (light * NEUTRAL_BINS)));
                bucket = CHROMATIC_BUCKETS + lBin;
            } else {
                chromaticPixels++;
                int hBin = ((int) (hue / (360f / HUE_BINS))) % HUE_BINS;
                int sBin = Math.min(SAT_BINS - 1, Math.max(0, (int) ((sat - 0.14f) / 0.86f * SAT_BINS)));
                int lBin = Math.min(LIGHT_BINS - 1, Math.max(0, (int) (light * LIGHT_BINS)));
                bucket = (hBin * SAT_BINS + sBin) * LIGHT_BINS + lBin;
            }
            count[bucket]++;
            sumR[bucket] += r;
            sumG[bucket] += g;
            sumB[bucket] += b;
        }

        if (validPixels == 0) {
            return defaultResult();
        }

        final int[] bucketColor = new int[TOTAL_BUCKETS];
        final float[][] bucketHsl = new float[TOTAL_BUCKETS][3];
        for (int i = 0; i < TOTAL_BUCKETS; i++) {
            if (count[i] > 0) {
                int r = (int) (sumR[i] / count[i]);
                int g = (int) (sumG[i] / count[i]);
                int b = (int) (sumB[i] / count[i]);
                bucketColor[i] = Color.rgb(r, g, b);
                ColorUtils.RGBToHSL(r, g, b, bucketHsl[i]);
            }
        }

        boolean preferChromatic = chromaticPixels >= validPixels * 0.15f;
        int primaryIdx = -1;
        double bestPrimaryScore = -1.0;
        for (int i = 0; i < TOTAL_BUCKETS; i++) {
            if (count[i] == 0) {
                continue;
            }
            boolean isNeutral = i >= CHROMATIC_BUCKETS;
            if (preferChromatic && isNeutral) {
                continue;
            }
            float sat = bucketHsl[i][1];
            float light = bucketHsl[i][2];
            double mudPenalty = (!isNeutral && sat < 0.24f && light > 0.25f && light < 0.72f) ? 0.65 : 1.0;
            double score = count[i] * (0.75 + sat * 0.55) * mudPenalty;
            if (score > bestPrimaryScore) {
                bestPrimaryScore = score;
                primaryIdx = i;
            }
        }
        if (primaryIdx < 0) {
            for (int i = 0; i < TOTAL_BUCKETS; i++) {
                if (count[i] > 0 && (primaryIdx < 0 || count[i] > count[primaryIdx])) {
                    primaryIdx = i;
                }
            }
        }
        final int primaryColor = primaryIdx >= 0 ? bucketColor[primaryIdx] : DEFAULT_PRIMARY;
        final float[] primaryHsl = new float[3];
        ColorUtils.colorToHSL(primaryColor, primaryHsl);

        int secondaryIdx = -1;
        double bestSecondaryScore = -1.0;
        for (int i = 0; i < TOTAL_BUCKETS; i++) {
            if (count[i] == 0 || i == primaryIdx) {
                continue;
            }
            float hueDiff = hueDistance(primaryHsl[0], bucketHsl[i][0]);
            float lightDiff = Math.abs(primaryHsl[2] - bucketHsl[i][2]);
            if (hueDiff < 26f && lightDiff < 0.16f) {
                continue;
            }
            double score = count[i] * (0.8 + bucketHsl[i][1] * 0.6) * (1.0 + Math.min(hueDiff, 120f) / 180.0);
            if (score > bestSecondaryScore) {
                bestSecondaryScore = score;
                secondaryIdx = i;
            }
        }
        final int secondaryColor = secondaryIdx >= 0
                ? bucketColor[secondaryIdx]
                : deriveCompanionColor(primaryColor);

        int accentIdx = -1;
        double bestAccentScore = -1.0;
        for (int i = 0; i < CHROMATIC_BUCKETS; i++) {
            if (count[i] == 0) {
                continue;
            }
            float sat = bucketHsl[i][1];
            float light = bucketHsl[i][2];
            // Suppress muddy gray / near-black / washed-out white from becoming accent
            if (sat < 0.28f || light < 0.20f || light > 0.82f) {
                continue;
            }
            double vibrancy = (0.35 + sat * 1.55) * (1.0 - Math.abs(light - 0.54) * 1.15);
            double weight = Math.sqrt((double) count[i] / validPixels);
            double score = vibrancy * (0.45 + weight * 1.25);
            if (score > bestAccentScore) {
                bestAccentScore = score;
                accentIdx = i;
            }
        }

        final double avgLuminance = luminanceSum / validPixels;
        final boolean isLightBackdrop = avgLuminance > 0.54;

        final int accentColor;
        if (accentIdx >= 0) {
            accentColor = polishAccentColor(bucketColor[accentIdx], isLightBackdrop);
        } else {
            accentColor = deriveFallbackAccent(primaryColor, isLightBackdrop);
        }

        return buildResult(primaryColor, secondaryColor, accentColor, isLightBackdrop,
                NexusProfileConfig.DEFAULT_LIQUID_GLASS_STRENGTH, true);
    }

    @NonNull
    public static PaletteResult buildResult(
            @ColorInt int primaryColor,
            @ColorInt int secondaryColor,
            @ColorInt int accentColor,
            boolean isLightBackdrop,
            int liquidGlassStrength,
            boolean adaptiveButtons) {
        int effectiveBg = ColorUtils.blendARGB(primaryColor, secondaryColor, 0.35f);
        int onGlassText = chooseReadableTextColor(effectiveBg, isLightBackdrop);
        int onGlassSubtext = onGlassText == TEXT_LIGHT ? TEXT_LIGHT_SUB : TEXT_DARK_SUB;
        int glassTint = computeAdaptiveButtonTint(primaryColor, secondaryColor, accentColor,
                isLightBackdrop, liquidGlassStrength, adaptiveButtons);
        int rimTop = computeGlassRimTopColor(accentColor, isLightBackdrop, liquidGlassStrength, adaptiveButtons);
        int rimBottom = computeGlassRimBottomColor(accentColor, isLightBackdrop, liquidGlassStrength, adaptiveButtons);
        return new PaletteResult(
                primaryColor,
                secondaryColor,
                accentColor,
                isLightBackdrop,
                onGlassText,
                onGlassSubtext,
                glassTint,
                rimTop,
                rimBottom
        );
    }

    @NonNull
    public static PaletteResult defaultResult() {
        return buildResult(DEFAULT_PRIMARY, DEFAULT_SECONDARY, DEFAULT_ACCENT, false,
                NexusProfileConfig.DEFAULT_LIQUID_GLASS_STRENGTH, true);
    }

    /**
     * Evaluates whether the backdrop remains visually light after applying the configured dim overlay.
     */
    public static boolean isEffectiveLightBackdrop(@ColorInt int primaryColor, @ColorInt int secondaryColor,
                                                   boolean rawIsLight, int dimAlphaPercent) {
        int clampedDim = Math.max(0, Math.min(70, dimAlphaPercent));
        int base = ColorUtils.blendARGB(primaryColor, secondaryColor, 0.4f);
        int dimmed = ColorUtils.blendARGB(base, Color.BLACK, clampedDim / 100f);
        double lum = ColorUtils.calculateLuminance(dimmed);
        if (rawIsLight) {
            return lum > 0.42;
        }
        return lum > 0.56;
    }

    /**
     * Chooses WCAG-readable text/icon color (white vs deep charcoal) against the given background color.
     */
    @ColorInt
    public static int chooseReadableTextColor(@ColorInt int backgroundColor, boolean preferDarkOnTie) {
        int opaqueBg = ColorUtils.setAlphaComponent(backgroundColor, 0xFF);
        double whiteContrast = ColorUtils.calculateContrast(TEXT_LIGHT, opaqueBg);
        double darkContrast = ColorUtils.calculateContrast(TEXT_DARK, opaqueBg);
        if (Math.abs(whiteContrast - darkContrast) < 0.25) {
            return preferDarkOnTie ? TEXT_DARK : TEXT_LIGHT;
        }
        return whiteContrast >= darkContrast ? TEXT_LIGHT : TEXT_DARK;
    }

    /**
     * Computes a semi-transparent Liquid Glass button fill tint that harmonizes with the backdrop.
     */
    @ColorInt
    public static int computeAdaptiveButtonTint(
            @ColorInt int primaryColor,
            @ColorInt int secondaryColor,
            @ColorInt int accentColor,
            boolean isLightBackdrop,
            int liquidGlassStrength,
            boolean adaptiveButtons) {
        float strength = Math.max(0f, Math.min(1f, liquidGlassStrength / 100f));
        if (!adaptiveButtons) {
            int neutral = isLightBackdrop ? 0xFFFFFFFF : 0xFF101520;
            int alpha = Math.round((isLightBackdrop ? 0.34f : 0.28f + 0.14f * strength) * 255f);
            return ColorUtils.setAlphaComponent(neutral, Math.max(24, Math.min(220, alpha)));
        }
        int baseMix = ColorUtils.blendARGB(primaryColor, accentColor, 0.48f);
        int shifted = isLightBackdrop
                ? ColorUtils.blendARGB(baseMix, Color.WHITE, 0.38f)
                : ColorUtils.blendARGB(baseMix, Color.BLACK, 0.28f);
        float alphaFraction = 0.22f + 0.24f * strength;
        return ColorUtils.setAlphaComponent(shifted, Math.round(alphaFraction * 255f));
    }

    @ColorInt
    public static int computeGlassRimTopColor(
            @ColorInt int accentColor,
            boolean isLightBackdrop,
            int liquidGlassStrength,
            boolean adaptiveButtons) {
        float strength = Math.max(0f, Math.min(1f, liquidGlassStrength / 100f));
        int base = adaptiveButtons
                ? ColorUtils.blendARGB(Color.WHITE, accentColor, isLightBackdrop ? 0.28f : 0.22f)
                : Color.WHITE;
        float alpha = (isLightBackdrop ? 0.38f : 0.20f) + 0.36f * strength;
        return ColorUtils.setAlphaComponent(base, Math.round(Math.min(0.75f, alpha) * 255f));
    }

    @ColorInt
    public static int computeGlassRimBottomColor(
            @ColorInt int accentColor,
            boolean isLightBackdrop,
            int liquidGlassStrength,
            boolean adaptiveButtons) {
        float strength = Math.max(0f, Math.min(1f, liquidGlassStrength / 100f));
        int base = adaptiveButtons
                ? ColorUtils.blendARGB(isLightBackdrop ? Color.BLACK : Color.WHITE, accentColor, 0.35f)
                : (isLightBackdrop ? Color.BLACK : Color.WHITE);
        float alpha = 0.08f + 0.16f * strength;
        return ColorUtils.setAlphaComponent(base, Math.round(Math.min(0.38f, alpha) * 255f));
    }

    @ColorInt
    private static int polishAccentColor(@ColorInt int rawAccent, boolean isLightBackdrop) {
        float[] hsl = new float[3];
        ColorUtils.colorToHSL(rawAccent, hsl);
        hsl[1] = Math.max(0.42f, Math.min(0.88f, hsl[1] * 1.12f));
        if (isLightBackdrop) {
            hsl[2] = Math.max(0.30f, Math.min(0.54f, hsl[2]));
        } else {
            hsl[2] = Math.max(0.48f, Math.min(0.72f, hsl[2]));
        }
        return ColorUtils.HSLToColor(hsl);
    }

    @ColorInt
    private static int deriveCompanionColor(@ColorInt int primaryColor) {
        float[] hsl = new float[3];
        ColorUtils.colorToHSL(primaryColor, hsl);
        hsl[0] = (hsl[0] + 24f) % 360f;
        hsl[1] = Math.min(1f, hsl[1] * 1.08f);
        hsl[2] = hsl[2] > 0.5f ? Math.max(0.18f, hsl[2] - 0.14f) : Math.min(0.82f, hsl[2] + 0.14f);
        return ColorUtils.HSLToColor(hsl);
    }

    @ColorInt
    private static int deriveFallbackAccent(@ColorInt int primaryColor, boolean isLightBackdrop) {
        float[] hsl = new float[3];
        ColorUtils.colorToHSL(primaryColor, hsl);
        if (hsl[1] < 0.15f) {
            return isLightBackdrop ? 0xFF2E6FD9 : 0xFF66B2FF;
        }
        hsl[1] = Math.max(0.50f, Math.min(0.85f, hsl[1] + 0.25f));
        hsl[2] = isLightBackdrop ? 0.44f : 0.62f;
        return ColorUtils.HSLToColor(hsl);
    }

    private static float hueDistance(float h1, float h2) {
        float diff = Math.abs(h1 - h2) % 360f;
        return diff > 180f ? 360f - diff : diff;
    }
}
