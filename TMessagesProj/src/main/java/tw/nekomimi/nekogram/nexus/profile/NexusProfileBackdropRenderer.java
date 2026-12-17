package tw.nekomimi.nekogram.nexus.profile;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;

import androidx.annotation.ColorInt;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.Utilities;

/**
 * Offscreen renderer for Nexus Profile Studio backdrops and Liquid Glass card/button surfaces.
 * Produces compact, GPU-upscaled bitmaps with CENTER_CROP scaling, stack blur, dim veil,
 * and enhanced frosted/tinted {@code sectionsBitmap} for {@code ProfileBackdrop}.
 */
public final class NexusProfileBackdropRenderer {

    private static final int MAX_RENDER_LONG_SIDE = 360;
    private static final float[] SHEEN_POSITIONS = new float[]{0f, 0.42f, 1f};
    private static final float[] RIM_POSITIONS = new float[]{0f, 0.5f, 1f};

    private static final ThreadLocal<SheenScratch> SHEEN_SCRATCH = new ThreadLocal<SheenScratch>() {
        @Override
        protected SheenScratch initialValue() {
            return new SheenScratch();
        }
    };

    private static final class SheenScratch {
        final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final RectF insetRect = new RectF();
        final Path roundRectPath = new Path();
        final float[] roundRectRadii = new float[8];
        final int[] sheenColors = new int[3];
        final int[] rimColors = new int[3];
        final Matrix shaderMatrix = new Matrix();

        @Nullable
        LinearGradient sheenGradient;
        @Nullable
        LinearGradient rimGradient;
        int cachedGlassStrength = Integer.MIN_VALUE;
        int cachedAccentColor;
        boolean cachedAdaptiveButtons;
        boolean cachedIsLightBackdrop;

        SheenScratch() {
            strokePaint.setStyle(Paint.Style.STROKE);
        }

        void ensureGradients(int liquidGlassStrength, @ColorInt int accentColor,
                             boolean adaptiveButtons, boolean isLightBackdrop) {
            if (sheenGradient != null && rimGradient != null
                    && cachedGlassStrength == liquidGlassStrength
                    && cachedAccentColor == accentColor
                    && cachedAdaptiveButtons == adaptiveButtons
                    && cachedIsLightBackdrop == isLightBackdrop) {
                return;
            }
            cachedGlassStrength = liquidGlassStrength;
            cachedAccentColor = accentColor;
            cachedAdaptiveButtons = adaptiveButtons;
            cachedIsLightBackdrop = isLightBackdrop;

            float strength = Math.max(0f, Math.min(1f, liquidGlassStrength / 100f));
            sheenColors[0] = ColorUtils.setAlphaComponent(
                    adaptiveButtons ? ColorUtils.blendARGB(Color.WHITE, accentColor, 0.18f) : Color.WHITE,
                    Math.round((isLightBackdrop ? 0x42 : 0x2A) * strength));
            sheenColors[1] = ColorUtils.setAlphaComponent(
                    Color.WHITE,
                    Math.round((isLightBackdrop ? 0x12 : 0x08) * strength));
            sheenColors[2] = ColorUtils.setAlphaComponent(
                    adaptiveButtons ? accentColor : Color.WHITE,
                    Math.round((isLightBackdrop ? 0x14 : 0x18) * strength));
            sheenGradient = new LinearGradient(
                    0f, 0f, 0f, 1f,
                    sheenColors,
                    SHEEN_POSITIONS,
                    Shader.TileMode.CLAMP);

            rimColors[0] = NexusPaletteExtractor.computeGlassRimTopColor(
                    accentColor, isLightBackdrop, liquidGlassStrength, adaptiveButtons);
            rimColors[1] = ColorUtils.setAlphaComponent(Color.WHITE, Math.round(0x10 * strength));
            rimColors[2] = NexusPaletteExtractor.computeGlassRimBottomColor(
                    accentColor, isLightBackdrop, liquidGlassStrength, adaptiveButtons);
            rimGradient = new LinearGradient(
                    0f, 0f, 0f, 1f,
                    rimColors,
                    RIM_POSITIONS,
                    Shader.TileMode.CLAMP);
        }
    }

    public static final class RenderOutput {
        @NonNull public final Bitmap backdropBitmap;
        @NonNull public final Bitmap sectionsBitmap;

        public RenderOutput(@NonNull Bitmap backdropBitmap, @NonNull Bitmap sectionsBitmap) {
            this.backdropBitmap = backdropBitmap;
            this.sectionsBitmap = sectionsBitmap;
        }
    }

    private NexusProfileBackdropRenderer() {
    }

    @NonNull
    public static RenderOutput renderCustomImage(
            @NonNull Bitmap source,
            int targetWidth,
            int targetHeight,
            int blurRadius,
            int dimAlphaPercent,
            int liquidGlassStrength,
            @ColorInt int accentColor,
            boolean adaptiveButtons,
            boolean isLightBackdrop) {
        int[] dims = computeWorkingSize(targetWidth, targetHeight);
        int bw = dims[0];
        int bh = dims[1];

        Bitmap backdrop = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(backdrop);
        drawCenterCrop(canvas, source, bw, bh);

        int scaledBlur = scaleBlurRadius(blurRadius, bw, bh, targetWidth, targetHeight);
        if (scaledBlur > 0) {
            safeStackBlur(backdrop, scaledBlur);
        }
        applyDimOverlay(canvas, bw, bh, dimAlphaPercent);

        Bitmap sections = buildSectionsBitmap(
                backdrop, bw, bh, liquidGlassStrength, accentColor, adaptiveButtons, isLightBackdrop);
        return new RenderOutput(backdrop, sections);
    }

    @NonNull
    public static RenderOutput renderPreset(
            @NonNull NexusProfileConfig.BackdropMode preset,
            int targetWidth,
            int targetHeight,
            int blurRadius,
            int dimAlphaPercent,
            int liquidGlassStrength,
            @ColorInt int accentColor,
            boolean adaptiveButtons,
            boolean isLightBackdrop) {
        int[] dims = computeWorkingSize(targetWidth, targetHeight);
        int bw = dims[0];
        int bh = dims[1];

        Bitmap backdrop = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(backdrop);
        drawPresetMesh(canvas, preset, bw, bh);

        int scaledBlur = scaleBlurRadius(blurRadius, bw, bh, targetWidth, targetHeight);
        if (scaledBlur > 0) {
            safeStackBlur(backdrop, Math.max(2, scaledBlur));
        }
        applyDimOverlay(canvas, bw, bh, dimAlphaPercent);

        Bitmap sections = buildSectionsBitmap(
                backdrop, bw, bh, liquidGlassStrength, accentColor, adaptiveButtons, isLightBackdrop);
        return new RenderOutput(backdrop, sections);
    }

    /**
     * Draws a multi-stop luminous mesh gradient for one of the built-in Nexus Profile Studio presets.
     */
    public static void drawPresetMesh(
            @NonNull Canvas canvas,
            @NonNull NexusProfileConfig.BackdropMode preset,
            int width,
            int height) {
        if (width <= 0 || height <= 0) {
            return;
        }
        int[] c = preset.gradientColors;
        int c0 = c.length > 0 ? c[0] : NexusPaletteExtractor.DEFAULT_PRIMARY;
        int c1 = c.length > 1 ? c[1] : c0;
        int c2 = c.length > 2 ? c[2] : c1;
        int c3 = c.length > 3 ? c[3] : c2;

        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        paint.setShader(new LinearGradient(
                0f, 0f, width * 0.85f, height,
                new int[]{c0, c1, c3},
                new float[]{0f, 0.52f, 1f},
                Shader.TileMode.CLAMP));
        canvas.drawRect(0f, 0f, width, height, paint);

        // Upper luminous aurora / silk orb
        float r1 = Math.max(width, height) * 0.62f;
        paint.setShader(new RadialGradient(
                width * 0.22f, height * 0.18f, r1,
                new int[]{ColorUtils.setAlphaComponent(c2, 0xCC), ColorUtils.setAlphaComponent(c2, 0x00)},
                new float[]{0f, 1f},
                Shader.TileMode.CLAMP));
        canvas.drawRect(0f, 0f, width, height, paint);

        // Lower counter-glow orb
        float r2 = Math.max(width, height) * 0.58f;
        paint.setShader(new RadialGradient(
                width * 0.82f, height * 0.68f, r2,
                new int[]{ColorUtils.setAlphaComponent(c3, 0xB8), ColorUtils.setAlphaComponent(c3, 0x00)},
                new float[]{0f, 1f},
                Shader.TileMode.CLAMP));
        canvas.drawRect(0f, 0f, width, height, paint);

        // Subtle diagonal liquid-glass light ribbon
        paint.setShader(new LinearGradient(
                width * 0.1f, height * 0.05f, width * 0.9f, height * 0.45f,
                new int[]{0x00FFFFFF, preset.defaultLight ? 0x38FFFFFF : 0x1EFFFFFF, 0x00FFFFFF},
                new float[]{0f, 0.48f, 1f},
                Shader.TileMode.CLAMP));
        canvas.drawRect(0f, 0f, width, height, paint);
    }

    /**
     * Draws a translucent Liquid Glass specular sheen and crisp top/bottom rim on a rounded card or button.
     */
    public static void drawLiquidGlassSheen(
            @NonNull Canvas canvas,
            @NonNull RectF rect,
            float topRadius,
            float bottomRadius,
            float alpha,
            int liquidGlassStrength,
            @ColorInt int accentColor,
            boolean adaptiveButtons,
            boolean isLightBackdrop) {
        if (alpha <= 0.01f || liquidGlassStrength <= 0 || rect.width() <= 1f || rect.height() <= 1f) {
            return;
        }
        float clampedAlpha = Math.max(0f, Math.min(1f, alpha));
        float strength = Math.max(0f, Math.min(1f, liquidGlassStrength / 100f));
        if (clampedAlpha * strength <= 0.01f) {
            return;
        }
        SheenScratch s = SHEEN_SCRATCH.get();
        if (s == null) {
            return;
        }
        s.ensureGradients(liquidGlassStrength, accentColor, adaptiveButtons, isLightBackdrop);
        if (s.sheenGradient == null || s.rimGradient == null) {
            return;
        }

        int alphaInt = Math.max(0, Math.min(255, Math.round(clampedAlpha * 255f)));
        s.shaderMatrix.setScale(1f, rect.height());
        s.shaderMatrix.postTranslate(0f, rect.top);

        s.sheenGradient.setLocalMatrix(s.shaderMatrix);
        s.sheenPaint.setShader(s.sheenGradient);
        s.sheenPaint.setAlpha(alphaInt);
        drawRoundRectShape(canvas, rect, topRadius, bottomRadius, s.sheenPaint, s);

        float strokeWidth = Math.max(1f, AndroidUtilities.dpf2(0.85f));
        s.rimGradient.setLocalMatrix(s.shaderMatrix);
        s.strokePaint.setStrokeWidth(strokeWidth);
        s.strokePaint.setShader(s.rimGradient);
        s.strokePaint.setAlpha(alphaInt);

        float halfStroke = strokeWidth * 0.5f;
        s.insetRect.set(
                rect.left + halfStroke,
                rect.top + halfStroke,
                rect.right - halfStroke,
                rect.bottom - halfStroke);
        if (s.insetRect.width() > 0f && s.insetRect.height() > 0f) {
            drawRoundRectShape(canvas, s.insetRect,
                    Math.max(0f, topRadius - halfStroke),
                    Math.max(0f, bottomRadius - halfStroke),
                    s.strokePaint,
                    s);
        }
    }

    @NonNull
    private static Bitmap buildSectionsBitmap(
            @NonNull Bitmap backdrop,
            int bw,
            int bh,
            int liquidGlassStrength,
            @ColorInt int accentColor,
            boolean adaptiveButtons,
            boolean isLightBackdrop) {
        float strength = Math.max(0f, Math.min(1f, liquidGlassStrength / 100f));
        Bitmap sections = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(sections);

        // Enhance saturation & adjust brightness so cards/buttons clearly separate from the backdrop
        ColorMatrix matrix = new ColorMatrix();
        matrix.setSaturation(1.12f + 0.34f * strength);
        ColorMatrix brightness = new ColorMatrix();
        float scale = isLightBackdrop
                ? (0.96f + 0.08f * strength)
                : (0.82f - 0.08f * strength);
        brightness.setScale(scale, scale, scale, 1f);
        matrix.postConcat(brightness);

        Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        paint.setColorFilter(new ColorMatrixColorFilter(matrix));
        canvas.drawBitmap(backdrop, 0f, 0f, paint);

        // Extra frosted refraction blur for Liquid Glass cards and header buttons
        int glassBlur = Math.max(4, Math.round(6f + 12f * strength));
        safeStackBlur(sections, glassBlur);

        // Adaptive translucent glass tint overlay
        if (strength > 0.01f) {
            int tintColor;
            if (adaptiveButtons) {
                int base = isLightBackdrop
                        ? ColorUtils.blendARGB(Color.WHITE, accentColor, 0.24f)
                        : ColorUtils.blendARGB(accentColor, Color.BLACK, 0.42f);
                int alpha = Math.round((isLightBackdrop ? 0.26f : 0.20f) * strength * 255f);
                tintColor = ColorUtils.setAlphaComponent(base, alpha);
            } else {
                int base = isLightBackdrop ? Color.WHITE : 0xFF0E131D;
                int alpha = Math.round((isLightBackdrop ? 0.28f : 0.24f) * strength * 255f);
                tintColor = ColorUtils.setAlphaComponent(base, alpha);
            }
            Paint tintPaint = new Paint();
            tintPaint.setColor(tintColor);
            canvas.drawRect(0f, 0f, bw, bh, tintPaint);

            // Soft luminous glass sheen across the sections surface
            Paint sheenPaint = new Paint();
            sheenPaint.setShader(new LinearGradient(
                    0f, 0f, bw, bh,
                    new int[]{
                            ColorUtils.setAlphaComponent(Color.WHITE, Math.round((isLightBackdrop ? 42 : 28) * strength)),
                            0x00FFFFFF,
                            ColorUtils.setAlphaComponent(adaptiveButtons ? accentColor : Color.WHITE, Math.round(22 * strength))
                    },
                    new float[]{0f, 0.5f, 1f},
                    Shader.TileMode.CLAMP));
            canvas.drawRect(0f, 0f, bw, bh, sheenPaint);
        }

        return sections;
    }

    private static void drawCenterCrop(@NonNull Canvas canvas, @NonNull Bitmap source, int dstW, int dstH) {
        int srcW = source.getWidth();
        int srcH = source.getHeight();
        if (srcW <= 0 || srcH <= 0 || dstW <= 0 || dstH <= 0) {
            return;
        }
        float scale = Math.max((float) dstW / srcW, (float) dstH / srcH);
        float dx = (dstW - srcW * scale) * 0.5f;
        float dy = (dstH - srcH * scale) * 0.5f;
        Matrix m = new Matrix();
        m.setScale(scale, scale);
        m.postTranslate(dx, dy);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
        canvas.drawBitmap(source, m, p);
    }

    private static void applyDimOverlay(@NonNull Canvas canvas, int width, int height, int dimAlphaPercent) {
        int clamped = NexusProfileConfig.clampDimAlpha(dimAlphaPercent);
        if (clamped <= 0) {
            return;
        }
        Paint dimPaint = new Paint();
        dimPaint.setColor(ColorUtils.setAlphaComponent(Color.BLACK, Math.round(clamped * 255f / 100f)));
        canvas.drawRect(0f, 0f, width, height, dimPaint);
    }

    private static int[] computeWorkingSize(int targetWidth, int targetHeight) {
        int w = Math.max(1, targetWidth);
        int h = Math.max(1, targetHeight);
        int longest = Math.max(w, h);
        if (longest <= MAX_RENDER_LONG_SIDE) {
            return new int[]{w, h};
        }
        float scale = (float) MAX_RENDER_LONG_SIDE / longest;
        return new int[]{
                Math.max(16, Math.round(w * scale)),
                Math.max(16, Math.round(h * scale))
        };
    }

    private static int scaleBlurRadius(int blurRadius, int bw, int bh, int targetW, int targetH) {
        int clamped = NexusProfileConfig.clampBlurRadius(blurRadius);
        if (clamped <= 0) {
            return 0;
        }
        int targetLong = Math.max(1, Math.max(targetW, targetH));
        int workLong = Math.max(1, Math.max(bw, bh));
        float ratio = (float) workLong / targetLong;
        // Preserve visual blur feel when working at downscaled resolution
        return Math.max(1, Math.round(clamped * Math.max(0.45f, ratio * 1.4f)));
    }

    private static void safeStackBlur(@NonNull Bitmap bitmap, int radius) {
        if (radius <= 0 || bitmap.isRecycled()) {
            return;
        }
        try {
            Utilities.stackBlurBitmap(bitmap, Math.min(radius, 35));
        } catch (UnsatisfiedLinkError ignored) {
            // Unit-test / JVM environment without native lib
        }
    }

    private static void drawRoundRectShape(
            @NonNull Canvas canvas,
            @NonNull RectF rect,
            float topRadius,
            float bottomRadius,
            @NonNull Paint paint,
            @NonNull SheenScratch s) {
        if (topRadius <= 0f && bottomRadius <= 0f) {
            canvas.drawRect(rect, paint);
        } else if (Math.abs(topRadius - bottomRadius) < 0.01f) {
            canvas.drawRoundRect(rect, topRadius, topRadius, paint);
        } else {
            float[] radii = s.roundRectRadii;
            radii[0] = topRadius;
            radii[1] = topRadius;
            radii[2] = topRadius;
            radii[3] = topRadius;
            radii[4] = bottomRadius;
            radii[5] = bottomRadius;
            radii[6] = bottomRadius;
            radii[7] = bottomRadius;
            s.roundRectPath.rewind();
            s.roundRectPath.addRoundRect(rect, radii, Path.Direction.CW);
            canvas.drawPath(s.roundRectPath, paint);
        }
    }
}
