package tw.nekomimi.nekogram.nexus.avatarframe;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.util.LruCache;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.Utilities;

import java.io.File;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * High-performance renderer for Nexus Avatar Frame Studio.
 * Zero per-frame Paint/Path/RectF/Matrix allocations via {@link ThreadLocal} scratch state,
 * and bounded {@link LruCache} for custom PNG/WebP and doodle overlays (<= 512x512 px).
 */
public final class NexusAvatarFrameRenderer {

    /**
     * Ratio between the doodle canvas diameter and the circular avatar diameter.
     * Shared with {@link NexusAvatarDoodleView} so strokes align identically at 24dp..120dp.
     */
    public static final float DOODLE_CANVAS_RATIO = 1.32f;

    private static final int MAX_DECODE_PX = NexusAvatarFrameConfig.MAX_IMAGE_SIZE_PX;
    private static final int BITMAP_CACHE_KB = 8 * 1024; // 8 MB cap
    static final int MAX_MISSING_PATHS = 128;

    private static final Object CACHE_LOCK = new Object();
    private static final LruCache<String, Bitmap> BITMAP_CACHE = new LruCache<String, Bitmap>(BITMAP_CACHE_KB) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return Math.max(1, value.getByteCount() / 1024);
        }
    };
    private static final LinkedHashSet<String> MISSING_PATHS = new LinkedHashSet<>();
    private static final Set<String> IN_FLIGHT_LOADS = new HashSet<>();
    private static int cacheGeneration = 0;
    private static final AtomicBoolean NOTIFY_PENDING = new AtomicBoolean(false);

    private static final ThreadLocal<DrawScratch> SCRATCH = new ThreadLocal<DrawScratch>() {
        @Override
        protected DrawScratch initialValue() {
            return new DrawScratch();
        }
    };

    private NexusAvatarFrameRenderer() {
    }

    /**
     * Draws the active configured frame around the circular avatar bounds.
     * Fast-path called from {@link org.telegram.messenger.ImageReceiver#draw}.
     */
    public static void draw(@NonNull Canvas canvas, float x, float y, float w, float h, float alpha) {
        if (alpha <= 0.01f || w <= 0f || h <= 0f) {
            return;
        }
        NexusAvatarFrameStyle style = NexusAvatarFrameConfig.getActiveStyle();
        if (!style.hasVisibleContent()) {
            return;
        }
        draw(canvas, x, y, w, h, alpha, style);
    }

    /**
     * Draws a specific {@link NexusAvatarFrameStyle} around the circular avatar bounds.
     * Used by both the global hook and the live preview in {@link NexusAvatarFrameEditorActivity}.
     */
    public static void draw(@NonNull Canvas canvas, float x, float y, float w, float h, float alpha,
                            @Nullable NexusAvatarFrameStyle style) {
        if (style == null || alpha <= 0.01f || w <= 0f || h <= 0f || !style.hasVisibleContent()) {
            return;
        }
        float effectiveAlpha = Math.max(0f, Math.min(1f, alpha * style.alpha));
        if (effectiveAlpha <= 0.01f) {
            return;
        }

        DrawScratch s = SCRATCH.get();
        if (s == null) {
            return;
        }

        float cx = x + w * 0.5f;
        float cy = y + h * 0.5f;
        float radius = Math.min(w, h) * 0.5f;
        if (radius < 2f) {
            return;
        }

        // Proportional stroke scaling so frames look crisp from 24dp to 120dp+
        float dp = AndroidUtilities.density > 0f ? AndroidUtilities.density : 2f;
        float baseRadiusDp = radius / dp;
        float sizeScale = Math.max(0.62f, Math.min(1.55f, baseRadiusDp / 24f));
        float strokePx = Math.max(1.2f, Math.min(radius * 0.22f, style.strokeWidthDp * dp * sizeScale));

        // 1. Vector preset layer
        switch (style.presetId) {
            case NexusAvatarFrameStyle.PRESET_NEON_RING:
                drawNeonRing(canvas, s, cx, cy, radius, strokePx, effectiveAlpha, style);
                break;
            case NexusAvatarFrameStyle.PRESET_WINTER_FROST:
                drawWinterFrost(canvas, s, cx, cy, radius, strokePx, effectiveAlpha, style, baseRadiusDp);
                break;
            case NexusAvatarFrameStyle.PRESET_CAT_EARS:
                drawCatEars(canvas, s, cx, cy, radius, strokePx, effectiveAlpha, style, baseRadiusDp);
                break;
            case NexusAvatarFrameStyle.PRESET_CAPYBARA_CROWN:
                drawCapybaraCrown(canvas, s, cx, cy, radius, strokePx, effectiveAlpha, style, baseRadiusDp);
                break;
            case NexusAvatarFrameStyle.PRESET_SAKURA_WREATH:
                drawSakuraWreath(canvas, s, cx, cy, radius, strokePx, effectiveAlpha, style, baseRadiusDp);
                break;
            case NexusAvatarFrameStyle.PRESET_CYBER_ORBIT:
                drawCyberOrbit(canvas, s, cx, cy, radius, strokePx, effectiveAlpha, style, baseRadiusDp);
                break;
            case NexusAvatarFrameStyle.PRESET_LIQUID_GLASS:
                drawLiquidGlass(canvas, s, cx, cy, radius, strokePx, effectiveAlpha, style);
                break;
            case NexusAvatarFrameStyle.PRESET_CUSTOM:
                if (style.glowIntensity > 0.01f) {
                    drawSoftGlowRings(canvas, s, cx, cy, radius, strokePx, effectiveAlpha, style);
                }
                break;
            case NexusAvatarFrameStyle.PRESET_NONE:
            default:
                break;
        }

        // 2. Custom PNG/WebP overlay layer
        if (style.hasCustomImage() && style.imageAlpha > 0.01f) {
            Bitmap frameBmp = getCachedBitmap(style.customFrameImagePath);
            if (frameBmp != null && !frameBmp.isRecycled()) {
                drawOverlayBitmap(canvas, s, frameBmp, cx, cy, radius * 2f * style.imageScale,
                        style.imageRotation, effectiveAlpha * style.imageAlpha);
            }
        }

        // 3. Finger-drawn doodle overlay layer
        if (style.hasCustomDoodle()) {
            Bitmap doodleBmp = getCachedBitmap(style.customDoodlePath);
            if (doodleBmp != null && !doodleBmp.isRecycled()) {
                drawOverlayBitmap(canvas, s, doodleBmp, cx, cy, radius * 2f * DOODLE_CANVAS_RATIO,
                        0f, effectiveAlpha);
            }
        }
    }

    public static void invalidateCache(@Nullable String path) {
        if (path == null) {
            return;
        }
        synchronized (CACHE_LOCK) {
            cacheGeneration++;
            BITMAP_CACHE.remove(path);
            MISSING_PATHS.remove(path);
            IN_FLIGHT_LOADS.remove(path);
        }
    }

    public static void clearMissingPaths() {
        synchronized (CACHE_LOCK) {
            MISSING_PATHS.clear();
        }
    }

    public static void clearCache() {
        synchronized (CACHE_LOCK) {
            cacheGeneration++;
            BITMAP_CACHE.evictAll();
            MISSING_PATHS.clear();
            IN_FLIGHT_LOADS.clear();
        }
    }

    static int getMissingPathsSizeForTesting() {
        synchronized (CACHE_LOCK) {
            return MISSING_PATHS.size();
        }
    }

    @Nullable
    static Bitmap getCachedBitmap(@Nullable String path) {
        if (path == null || path.isEmpty()) {
            return null;
        }
        final int generation;
        synchronized (CACHE_LOCK) {
            Bitmap cached = BITMAP_CACHE.get(path);
            if (cached != null && !cached.isRecycled()) {
                return cached;
            }
            if (MISSING_PATHS.contains(path)) {
                return null;
            }
            if (!IN_FLIGHT_LOADS.add(path)) {
                return null;
            }
            generation = cacheGeneration;
        }
        enqueueBitmapDecode(path, generation, null);
        return null;
    }

    static void loadBitmapAsync(@Nullable String path, @NonNull Utilities.Callback<Bitmap> onLoaded) {
        if (path == null || path.isEmpty()) {
            return;
        }
        final int generation;
        synchronized (CACHE_LOCK) {
            Bitmap cached = BITMAP_CACHE.get(path);
            if (cached != null && !cached.isRecycled()) {
                onLoaded.run(cached);
                return;
            }
            if (MISSING_PATHS.contains(path)) {
                return;
            }
            generation = cacheGeneration;
        }
        enqueueBitmapDecode(path, generation, onLoaded);
    }

    private static void enqueueBitmapDecode(@NonNull String path, int generation, @Nullable Utilities.Callback<Bitmap> callback) {
        Runnable task = () -> {
            Bitmap normalized = decodeFileOffUiThread(path);
            boolean loaded = false;
            synchronized (CACHE_LOCK) {
                IN_FLIGHT_LOADS.remove(path);
                if (generation != cacheGeneration) {
                    if (normalized != null && !normalized.isRecycled()) {
                        normalized.recycle();
                    }
                    return;
                }
                if (normalized != null && !normalized.isRecycled()) {
                    MISSING_PATHS.remove(path);
                    BITMAP_CACHE.put(path, normalized);
                    loaded = true;
                } else {
                    recordMissingPathLocked(path);
                }
            }
            if (loaded) {
                if (callback != null) {
                    final Bitmap result = normalized;
                    try {
                        AndroidUtilities.runOnUIThread(() -> {
                            if (!result.isRecycled()) {
                                callback.run(result);
                            }
                        });
                    } catch (Throwable ignored) {
                    }
                }
                notifyAvatarFrameLoaded();
            }
        };
        if (Utilities.globalQueue != null) {
            Utilities.globalQueue.postRunnable(task);
        } else {
            synchronized (CACHE_LOCK) {
                IN_FLIGHT_LOADS.remove(path);
            }
        }
    }

    @Nullable
    private static Bitmap decodeFileOffUiThread(@NonNull String path) {
        File file = new File(path);
        if (!file.isFile() || file.length() <= 0 || file.length() > NexusAvatarFrameCodec.MAX_FILE_BYTES * 2L) {
            return null;
        }
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(path, bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                return null;
            }
            int sample = 1;
            int maxDim = Math.max(bounds.outWidth, bounds.outHeight);
            while (maxDim / (sample * 2) >= MAX_DECODE_PX) {
                sample *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap decoded = BitmapFactory.decodeFile(path, opts);
            if (decoded == null) {
                return null;
            }
            Bitmap normalized = NexusAvatarFrameConfig.downscaleIfNeeded(decoded, MAX_DECODE_PX);
            if (normalized != decoded && !decoded.isRecycled()) {
                decoded.recycle();
            }
            return normalized;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void recordMissingPathLocked(@NonNull String path) {
        MISSING_PATHS.remove(path);
        while (MISSING_PATHS.size() >= MAX_MISSING_PATHS) {
            Iterator<String> it = MISSING_PATHS.iterator();
            if (!it.hasNext()) {
                break;
            }
            it.next();
            it.remove();
        }
        MISSING_PATHS.add(path);
    }

    private static void notifyAvatarFrameLoaded() {
        if (!NOTIFY_PENDING.compareAndSet(false, true)) {
            return;
        }
        try {
            AndroidUtilities.runOnUIThread(() -> {
                NOTIFY_PENDING.set(false);
                try {
                    NotificationCenter.getInstance(UserConfig.selectedAccount).postNotificationName(
                            NotificationCenter.updateInterfaces, MessagesController.UPDATE_MASK_AVATAR);
                } catch (Throwable ignored) {
                }
            });
        } catch (Throwable ignored) {
            NOTIFY_PENDING.set(false);
        }
    }

    private static void drawOverlayBitmap(Canvas canvas, DrawScratch s, Bitmap bitmap,
                                          float cx, float cy, float targetSize, float rotation, float alpha) {
        int bmpW = bitmap.getWidth();
        int bmpH = bitmap.getHeight();
        if (bmpW <= 0 || bmpH <= 0 || targetSize <= 0f) {
            return;
        }
        float scale = targetSize / Math.max(bmpW, bmpH);
        float drawW = bmpW * scale;
        float drawH = bmpH * scale;
        s.rect.set(cx - drawW * 0.5f, cy - drawH * 0.5f, cx + drawW * 0.5f, cy + drawH * 0.5f);
        s.bitmapPaint.setAlpha(toAlphaInt(alpha));
        if (Math.abs(rotation) > 0.1f) {
            canvas.save();
            canvas.rotate(rotation, cx, cy);
            canvas.drawBitmap(bitmap, null, s.rect, s.bitmapPaint);
            canvas.restore();
        } else {
            canvas.drawBitmap(bitmap, null, s.rect, s.bitmapPaint);
        }
    }

    private static void drawSoftGlowRings(Canvas canvas, DrawScratch s, float cx, float cy,
                                          float radius, float strokePx, float alpha,
                                          NexusAvatarFrameStyle style) {
        if (style.glowIntensity <= 0.01f) {
            return;
        }
        Shader shader = s.getSweepShader(style.primaryColor, style.secondaryColor, cx, cy, style.gradientAngle);
        s.strokePaint.setShader(shader);
        s.strokePaint.setStrokeCap(Paint.Cap.ROUND);
        float glow = style.glowIntensity;
        for (int i = 0; i < 3; i++) {
            float extra = strokePx * (0.75f + i * 0.65f);
            float a = alpha * glow * (0.28f - i * 0.08f);
            if (a <= 0.01f) {
                continue;
            }
            float glowWidth = strokePx + extra;
            float glowR = Math.max(1f, radius - glowWidth * 0.5f - 0.5f);
            s.strokePaint.setStrokeWidth(glowWidth);
            s.strokePaint.setAlpha(toAlphaInt(a));
            canvas.drawCircle(cx, cy, glowR, s.strokePaint);
        }
        s.strokePaint.setShader(null);
    }

    // 1. NEON_RING
    private static void drawNeonRing(Canvas canvas, DrawScratch s, float cx, float cy,
                                     float radius, float strokePx, float alpha,
                                     NexusAvatarFrameStyle style) {
        drawSoftGlowRings(canvas, s, cx, cy, radius, strokePx, alpha, style);

        float ringR = Math.max(1f, radius - strokePx * 0.55f - 0.5f);
        Shader shader = s.getSweepShader(style.primaryColor, style.secondaryColor, cx, cy, style.gradientAngle);
        s.strokePaint.setShader(shader);
        s.strokePaint.setStrokeCap(Paint.Cap.ROUND);
        s.strokePaint.setStrokeWidth(strokePx);
        s.strokePaint.setAlpha(toAlphaInt(alpha));
        canvas.drawCircle(cx, cy, ringR, s.strokePaint);
        s.strokePaint.setShader(null);

        // Crisp bright neon core filament
        s.strokePaint.setColor(Color.WHITE);
        s.strokePaint.setStrokeWidth(Math.max(0.8f, strokePx * 0.28f));
        s.strokePaint.setAlpha(toAlphaInt(alpha * 0.65f));
        canvas.drawCircle(cx, cy, ringR, s.strokePaint);
    }

    // 2. WINTER_FROST
    private static void drawWinterFrost(Canvas canvas, DrawScratch s, float cx, float cy,
                                        float radius, float strokePx, float alpha,
                                        NexusAvatarFrameStyle style, float baseRadiusDp) {
        drawSoftGlowRings(canvas, s, cx, cy, radius, strokePx * 1.1f, alpha * 0.9f, style);

        Shader shader = s.getSweepShader(style.primaryColor, style.secondaryColor, cx, cy, style.gradientAngle);
        s.strokePaint.setShader(shader);
        s.strokePaint.setStrokeCap(Paint.Cap.ROUND);
        s.strokePaint.setStrokeWidth(strokePx);
        s.strokePaint.setAlpha(toAlphaInt(alpha));
        float ringR = Math.max(1f, radius - strokePx * 0.55f - 0.5f);
        canvas.drawCircle(cx, cy, ringR, s.strokePaint);
        s.strokePaint.setShader(null);

        // Inner icy rim
        s.strokePaint.setColor(0xFFEFFFFF);
        s.strokePaint.setStrokeWidth(Math.max(0.8f, strokePx * 0.35f));
        s.strokePaint.setAlpha(toAlphaInt(alpha * 0.8f));
        canvas.drawCircle(cx, cy, ringR - strokePx * 0.35f, s.strokePaint);

        // Crisp 6-arm snowflakes around the rim
        float flakeScale = baseRadiusDp >= 26f ? 1f : 0.85f;
        float mainFlakeR = Math.max(3.2f, radius * 0.17f * flakeScale);
        float angleOffset = style.gradientAngle * 0.35f;
        drawSnowflake(canvas, s, cx, cy, ringR, -42f + angleOffset, mainFlakeR, alpha, style.primaryColor);
        drawSnowflake(canvas, s, cx, cy, ringR, 138f + angleOffset, mainFlakeR * 0.88f, alpha, style.secondaryColor);
        if (baseRadiusDp >= 20f) {
            drawSnowflake(canvas, s, cx, cy, ringR, -135f + angleOffset, mainFlakeR * 0.65f, alpha * 0.9f, 0xFFFFFFFF);
            drawSnowflake(canvas, s, cx, cy, ringR, 48f + angleOffset, mainFlakeR * 0.62f, alpha * 0.85f, 0xFFFFFFFF);
        }

        // Ice crystal sparkle dots
        s.fillPaint.setShader(null);
        s.fillPaint.setColor(Color.WHITE);
        s.fillPaint.setAlpha(toAlphaInt(alpha * 0.85f));
        float dotR = Math.max(1.2f, strokePx * 0.42f);
        drawPolarDot(canvas, s.fillPaint, cx, cy, ringR + strokePx * 0.25f, -88f + angleOffset, dotR);
        drawPolarDot(canvas, s.fillPaint, cx, cy, ringR + strokePx * 0.25f, 92f + angleOffset, dotR * 0.85f);
    }

    private static void drawSnowflake(Canvas canvas, DrawScratch s, float cx, float cy,
                                      float ringR, float deg, float flakeR, float alpha, int tintColor) {
        double rad = Math.toRadians(deg);
        float fx = cx + (float) (Math.cos(rad) * ringR);
        float fy = cy + (float) (Math.sin(rad) * ringR);

        // Soft ice halo behind snowflake
        s.fillPaint.setShader(null);
        s.fillPaint.setColor(tintColor);
        s.fillPaint.setAlpha(toAlphaInt(alpha * 0.32f));
        canvas.drawCircle(fx, fy, flakeR * 1.15f, s.fillPaint);

        // 6 crystal arms + tiny V-branches
        s.strokePaint.setShader(null);
        s.strokePaint.setColor(Color.WHITE);
        s.strokePaint.setStrokeCap(Paint.Cap.ROUND);
        s.strokePaint.setStrokeWidth(Math.max(1f, flakeR * 0.22f));
        s.strokePaint.setAlpha(toAlphaInt(alpha));

        for (int i = 0; i < 3; i++) {
            double a = Math.toRadians(i * 60.0 + 15.0);
            float dx = (float) (Math.cos(a) * flakeR);
            float dy = (float) (Math.sin(a) * flakeR);
            canvas.drawLine(fx - dx, fy - dy, fx + dx, fy + dy, s.strokePaint);
        }

        if (flakeR >= 6f) {
            s.strokePaint.setStrokeWidth(Math.max(0.8f, flakeR * 0.14f));
            float branchLen = flakeR * 0.34f;
            float branchStart = flakeR * 0.56f;
            for (int i = 0; i < 6; i++) {
                double a = Math.toRadians(i * 60.0 + 15.0);
                float bx = fx + (float) (Math.cos(a) * branchStart);
                float by = fy + (float) (Math.sin(a) * branchStart);
                double b1 = a + Math.toRadians(40.0);
                double b2 = a - Math.toRadians(40.0);
                canvas.drawLine(bx, by, bx + (float) (Math.cos(b1) * branchLen),
                        by + (float) (Math.sin(b1) * branchLen), s.strokePaint);
                canvas.drawLine(bx, by, bx + (float) (Math.cos(b2) * branchLen),
                        by + (float) (Math.sin(b2) * branchLen), s.strokePaint);
            }
        }
    }

    // 3. CAT_EARS
    private static void drawCatEars(Canvas canvas, DrawScratch s, float cx, float cy,
                                    float radius, float strokePx, float alpha,
                                    NexusAvatarFrameStyle style, float baseRadiusDp) {
        drawSoftGlowRings(canvas, s, cx, cy, radius, strokePx * 0.85f, alpha * 0.75f, style);

        float ringR = Math.max(1f, radius - strokePx * 0.55f - 0.5f);

        // Draw left & right cat ears perched on top-left and top-right of the circle
        drawSingleCatEar(canvas, s, cx, cy, ringR, -126f, -1, strokePx, alpha, style);
        drawSingleCatEar(canvas, s, cx, cy, ringR, -54f, 1, strokePx, alpha, style);

        // Main soft gradient circular rim on top of ear bases
        Shader shader = s.getSweepShader(style.primaryColor, style.secondaryColor, cx, cy, style.gradientAngle);
        s.strokePaint.setShader(shader);
        s.strokePaint.setStrokeCap(Paint.Cap.ROUND);
        s.strokePaint.setStrokeWidth(strokePx);
        s.strokePaint.setAlpha(toAlphaInt(alpha));
        canvas.drawCircle(cx, cy, ringR, s.strokePaint);
        s.strokePaint.setShader(null);

        // Subtle cute cheek sparkles on larger avatars
        if (baseRadiusDp >= 24f) {
            s.fillPaint.setShader(null);
            s.fillPaint.setColor(style.secondaryColor);
            s.fillPaint.setAlpha(toAlphaInt(alpha * 0.85f));
            float dotR = Math.max(1.3f, strokePx * 0.45f);
            drawPolarDot(canvas, s.fillPaint, cx, cy, ringR + strokePx * 0.35f, 155f, dotR);
            drawPolarDot(canvas, s.fillPaint, cx, cy, ringR + strokePx * 0.35f, 25f, dotR);
        }
    }

    private static void drawSingleCatEar(Canvas canvas, DrawScratch s, float cx, float cy,
                                         float ringR, float centerDeg, int sideSign,
                                         float strokePx, float alpha, NexusAvatarFrameStyle style) {
        double radLeft = Math.toRadians(centerDeg - 19f);
        double radRight = Math.toRadians(centerDeg + 19f);
        double radTip = Math.toRadians(centerDeg + sideSign * 2f);

        float earHeight = ringR * 0.27f;
        float x1 = cx + (float) (Math.cos(radLeft) * (ringR - strokePx * 0.2f));
        float y1 = cy + (float) (Math.sin(radLeft) * (ringR - strokePx * 0.2f));
        float x2 = cx + (float) (Math.cos(radRight) * (ringR - strokePx * 0.2f));
        float y2 = cy + (float) (Math.sin(radRight) * (ringR - strokePx * 0.2f));
        float tipX = cx + (float) (Math.cos(radTip) * (ringR + earHeight));
        float tipY = cy + (float) (Math.sin(radTip) * (ringR + earHeight));

        // Outer ear triangle with soft rounded sides
        s.path.rewind();
        s.path.moveTo(x1, y1);
        s.path.quadTo((x1 + tipX) * 0.5f + sideSign * ringR * 0.02f, (y1 + tipY) * 0.5f, tipX, tipY);
        s.path.quadTo((x2 + tipX) * 0.5f - sideSign * ringR * 0.02f, (y2 + tipY) * 0.5f, x2, y2);
        s.path.close();

        s.fillPaint.setShader(null);
        s.fillPaint.setColor(style.primaryColor);
        s.fillPaint.setAlpha(toAlphaInt(alpha));
        canvas.drawPath(s.path, s.fillPaint);

        // Inner cute ear triangle
        float ix1 = x1 + (tipX - x1) * 0.28f + (x2 - x1) * 0.16f;
        float iy1 = y1 + (tipY - y1) * 0.28f + (y2 - y1) * 0.16f;
        float ix2 = x2 + (tipX - x2) * 0.28f + (x1 - x2) * 0.16f;
        float iy2 = y2 + (tipY - y2) * 0.28f + (y1 - y2) * 0.16f;
        float itipX = (x1 + x2) * 0.5f + (tipX - (x1 + x2) * 0.5f) * 0.72f;
        float itipY = (y1 + y2) * 0.5f + (tipY - (y1 + y2) * 0.5f) * 0.72f;

        s.path.rewind();
        s.path.moveTo(ix1, iy1);
        s.path.lineTo(itipX, itipY);
        s.path.lineTo(ix2, iy2);
        s.path.close();

        s.fillPaint.setColor(style.secondaryColor);
        s.fillPaint.setAlpha(toAlphaInt(alpha * 0.92f));
        canvas.drawPath(s.path, s.fillPaint);
    }

    // 4. CAPYBARA_CROWN (cozy golden-warm rim + tangerine & green leaf perched on top)
    private static void drawCapybaraCrown(Canvas canvas, DrawScratch s, float cx, float cy,
                                          float radius, float strokePx, float alpha,
                                          NexusAvatarFrameStyle style, float baseRadiusDp) {
        drawSoftGlowRings(canvas, s, cx, cy, radius, strokePx, alpha * 0.85f, style);

        float ringR = Math.max(1f, radius - strokePx * 0.55f - 0.5f);
        Shader shader = s.getSweepShader(style.primaryColor, style.secondaryColor, cx, cy, style.gradientAngle);
        s.strokePaint.setShader(shader);
        s.strokePaint.setStrokeCap(Paint.Cap.ROUND);
        s.strokePaint.setStrokeWidth(strokePx);
        s.strokePaint.setAlpha(toAlphaInt(alpha));
        canvas.drawCircle(cx, cy, ringR, s.strokePaint);
        s.strokePaint.setShader(null);

        // Cozy tangerine perched at the top (-90 deg)
        float tangR = Math.max(3.5f, ringR * (baseRadiusDp >= 24f ? 0.175f : 0.19f));
        float tx = cx;
        float ty = cy - ringR - tangR * 0.25f;

        // Warm drop shadow under tangerine
        s.fillPaint.setShader(null);
        s.fillPaint.setColor(0x558D4E00);
        s.fillPaint.setAlpha(toAlphaInt(alpha * 0.45f));
        canvas.drawCircle(tx, ty + tangR * 0.18f, tangR * 1.05f, s.fillPaint);

        // Tangerine body (slightly oblate oval)
        s.rect.set(tx - tangR * 1.12f, ty - tangR * 0.92f, tx + tangR * 1.12f, ty + tangR * 0.92f);
        s.fillPaint.setColor(0xFFFF8F00);
        s.fillPaint.setAlpha(toAlphaInt(alpha));
        canvas.drawOval(s.rect, s.fillPaint);

        // Warm highlight crescent
        s.rect.set(tx - tangR * 0.72f, ty - tangR * 0.65f, tx - tangR * 0.08f, ty - tangR * 0.15f);
        s.fillPaint.setColor(0xFFFFD54F);
        s.fillPaint.setAlpha(toAlphaInt(alpha * 0.85f));
        canvas.drawOval(s.rect, s.fillPaint);

        // Tiny stem + fresh green leaf
        s.strokePaint.setColor(0xFF5D4037);
        s.strokePaint.setStrokeWidth(Math.max(1f, tangR * 0.18f));
        s.strokePaint.setAlpha(toAlphaInt(alpha));
        canvas.drawLine(tx, ty - tangR * 0.82f, tx + tangR * 0.08f, ty - tangR * 1.25f, s.strokePaint);

        s.path.rewind();
        float lx = tx + tangR * 0.08f;
        float ly = ty - tangR * 1.05f;
        s.path.moveTo(lx, ly);
        s.path.quadTo(lx + tangR * 0.75f, ly - tangR * 0.65f, lx + tangR * 1.15f, ly - tangR * 0.12f);
        s.path.quadTo(lx + tangR * 0.6f, ly + tangR * 0.18f, lx, ly);
        s.path.close();

        s.fillPaint.setColor(0xFF66BB6A);
        s.fillPaint.setAlpha(toAlphaInt(alpha));
        canvas.drawPath(s.path, s.fillPaint);

        // Cozy warm accent dots on left/right
        if (baseRadiusDp >= 22f) {
            s.fillPaint.setColor(style.secondaryColor);
            s.fillPaint.setAlpha(toAlphaInt(alpha * 0.9f));
            float dotR = Math.max(1.2f, strokePx * 0.42f);
            drawPolarDot(canvas, s.fillPaint, cx, cy, ringR, -145f, dotR);
            drawPolarDot(canvas, s.fillPaint, cx, cy, ringR, -35f, dotR);
        }
    }

    // 5. SAKURA_WREATH
    private static void drawSakuraWreath(Canvas canvas, DrawScratch s, float cx, float cy,
                                         float radius, float strokePx, float alpha,
                                         NexusAvatarFrameStyle style, float baseRadiusDp) {
        drawSoftGlowRings(canvas, s, cx, cy, radius, strokePx * 0.9f, alpha * 0.75f, style);

        float ringR = Math.max(1f, radius - strokePx * 0.55f - 0.5f);
        Shader shader = s.getSweepShader(style.primaryColor, style.secondaryColor, cx, cy, style.gradientAngle);
        s.strokePaint.setShader(shader);
        s.strokePaint.setStrokeCap(Paint.Cap.ROUND);
        s.strokePaint.setStrokeWidth(strokePx);
        s.strokePaint.setAlpha(toAlphaInt(alpha));
        canvas.drawCircle(cx, cy, ringR, s.strokePaint);
        s.strokePaint.setShader(null);

        // Sakura blossoms at top-right and bottom-left
        float blossomR = Math.max(3.6f, ringR * (baseRadiusDp >= 24f ? 0.175f : 0.16f));
        float offset = style.gradientAngle * 0.3f;
        drawSakuraBlossom(canvas, s, cx, cy, ringR, -38f + offset, blossomR, alpha, style.primaryColor, style.secondaryColor);
        drawSakuraBlossom(canvas, s, cx, cy, ringR, 142f + offset, blossomR * 0.85f, alpha, style.secondaryColor, style.primaryColor);
        if (baseRadiusDp >= 24f) {
            drawSakuraBlossom(canvas, s, cx, cy, ringR, -12f + offset, blossomR * 0.58f, alpha * 0.92f, style.secondaryColor, style.primaryColor);
            drawSakuraBlossom(canvas, s, cx, cy, ringR, 168f + offset, blossomR * 0.55f, alpha * 0.88f, style.primaryColor, style.secondaryColor);
        }
    }

    private static void drawSakuraBlossom(Canvas canvas, DrawScratch s, float cx, float cy,
                                          float ringR, float deg, float r, float alpha,
                                          int petalColor, int innerColor) {
        double rad = Math.toRadians(deg);
        float bx = cx + (float) (Math.cos(rad) * ringR);
        float by = cy + (float) (Math.sin(rad) * ringR);

        s.fillPaint.setShader(null);
        s.fillPaint.setColor(petalColor);
        s.fillPaint.setAlpha(toAlphaInt(alpha));

        for (int i = 0; i < 5; i++) {
            double a = Math.toRadians(i * 72.0 - 90.0);
            float px = bx + (float) (Math.cos(a) * r * 0.55f);
            float py = by + (float) (Math.sin(a) * r * 0.55f);
            canvas.drawCircle(px, py, r * 0.45f, s.fillPaint);
        }

        // Soft inner glow + golden center stamen
        s.fillPaint.setColor(innerColor);
        s.fillPaint.setAlpha(toAlphaInt(alpha * 0.85f));
        canvas.drawCircle(bx, by, r * 0.34f, s.fillPaint);

        s.fillPaint.setColor(0xFFFFD54F);
        s.fillPaint.setAlpha(toAlphaInt(alpha));
        canvas.drawCircle(bx, by, r * 0.2f, s.fillPaint);
    }

    // 6. CYBER_ORBIT
    private static void drawCyberOrbit(Canvas canvas, DrawScratch s, float cx, float cy,
                                       float radius, float strokePx, float alpha,
                                       NexusAvatarFrameStyle style, float baseRadiusDp) {
        drawSoftGlowRings(canvas, s, cx, cy, radius, strokePx, alpha * 0.85f, style);

        float ringR = Math.max(1f, radius - strokePx * 0.55f - 0.5f);
        Shader shader = s.getSweepShader(style.primaryColor, style.secondaryColor, cx, cy, style.gradientAngle);
        s.strokePaint.setShader(shader);
        s.strokePaint.setStrokeCap(Paint.Cap.ROUND);
        s.strokePaint.setStrokeWidth(strokePx * 0.9f);
        s.strokePaint.setAlpha(toAlphaInt(alpha));

        // Segmented dual orbital arcs
        s.rect.set(cx - ringR, cy - ringR, cx + ringR, cy + ringR);
        float baseAngle = style.gradientAngle;
        canvas.drawArc(s.rect, baseAngle, 145f, false, s.strokePaint);
        canvas.drawArc(s.rect, baseAngle + 180f, 145f, false, s.strokePaint);

        // Inner thin telemetry track (kept strictly inside avatar bounds so views never clip it)
        float orbitR = Math.max(1f, ringR - strokePx * 0.72f);
        s.rect.set(cx - orbitR, cy - orbitR, cx + orbitR, cy + orbitR);
        s.strokePaint.setStrokeWidth(Math.max(0.8f, strokePx * 0.32f));
        s.strokePaint.setAlpha(toAlphaInt(alpha * 0.65f));
        canvas.drawArc(s.rect, baseAngle + 150f, 38f, false, s.strokePaint);
        canvas.drawArc(s.rect, baseAngle + 330f, 38f, false, s.strokePaint);
        s.strokePaint.setShader(null);

        // Two glowing satellites
        float satR = Math.max(1.8f, strokePx * (baseRadiusDp >= 24f ? 0.75f : 0.62f));
        drawSatellite(canvas, s, cx, cy, orbitR, baseAngle + 152f, satR, style.primaryColor, alpha);
        drawSatellite(canvas, s, cx, cy, orbitR, baseAngle + 332f, satR * 0.85f, style.secondaryColor, alpha);
    }

    private static void drawSatellite(Canvas canvas, DrawScratch s, float cx, float cy,
                                      float orbitR, float deg, float satR, int color, float alpha) {
        double rad = Math.toRadians(deg);
        float sx = cx + (float) (Math.cos(rad) * orbitR);
        float sy = cy + (float) (Math.sin(rad) * orbitR);

        s.fillPaint.setShader(null);
        s.fillPaint.setColor(color);
        s.fillPaint.setAlpha(toAlphaInt(alpha * 0.4f));
        canvas.drawCircle(sx, sy, satR * 1.75f, s.fillPaint);

        s.fillPaint.setAlpha(toAlphaInt(alpha));
        canvas.drawCircle(sx, sy, satR, s.fillPaint);

        s.fillPaint.setColor(Color.WHITE);
        s.fillPaint.setAlpha(toAlphaInt(alpha * 0.9f));
        canvas.drawCircle(sx, sy, satR * 0.45f, s.fillPaint);
    }

    // 7. LIQUID_GLASS
    private static void drawLiquidGlass(Canvas canvas, DrawScratch s, float cx, float cy,
                                        float radius, float strokePx, float alpha,
                                        NexusAvatarFrameStyle style) {
        float ringR = Math.max(1f, radius - strokePx * 0.6f - 0.5f);

        // Subtle frosted aura kept strictly inside bounds
        if (style.glowIntensity > 0.01f) {
            float auraWidth = strokePx * 1.6f;
            float auraR = Math.max(1f, radius - auraWidth * 0.5f - 0.5f);
            s.strokePaint.setShader(null);
            s.strokePaint.setColor(style.secondaryColor);
            s.strokePaint.setStrokeWidth(auraWidth);
            s.strokePaint.setAlpha(toAlphaInt(alpha * style.glowIntensity * 0.25f));
            canvas.drawCircle(cx, cy, auraR, s.strokePaint);
        }

        // Translucent frosted glass body
        Shader shader = s.getSweepShader(style.primaryColor, style.secondaryColor, cx, cy, style.gradientAngle);
        s.strokePaint.setShader(shader);
        s.strokePaint.setStrokeCap(Paint.Cap.ROUND);
        s.strokePaint.setStrokeWidth(strokePx * 1.1f);
        s.strokePaint.setAlpha(toAlphaInt(alpha * 0.58f));
        canvas.drawCircle(cx, cy, ringR, s.strokePaint);
        s.strokePaint.setShader(null);

        // Crisp outer hairline edge
        s.strokePaint.setColor(Color.WHITE);
        s.strokePaint.setStrokeWidth(Math.max(0.8f, strokePx * 0.28f));
        s.strokePaint.setAlpha(toAlphaInt(alpha * 0.72f));
        canvas.drawCircle(cx, cy, ringR + strokePx * 0.4f, s.strokePaint);

        // Specular glossy highlight arc (top-left) + counter-reflection (bottom-right)
        s.rect.set(cx - ringR, cy - ringR, cx + ringR, cy + ringR);
        s.strokePaint.setColor(Color.WHITE);
        s.strokePaint.setStrokeCap(Paint.Cap.ROUND);
        s.strokePaint.setStrokeWidth(Math.max(1.2f, strokePx * 0.55f));
        s.strokePaint.setAlpha(toAlphaInt(alpha * 0.92f));
        canvas.drawArc(s.rect, -148f + (style.gradientAngle - 135f) * 0.3f, 68f, false, s.strokePaint);

        s.strokePaint.setStrokeWidth(Math.max(0.9f, strokePx * 0.35f));
        s.strokePaint.setAlpha(toAlphaInt(alpha * 0.52f));
        canvas.drawArc(s.rect, 32f + (style.gradientAngle - 135f) * 0.3f, 44f, false, s.strokePaint);
    }

    private static void drawPolarDot(Canvas canvas, Paint paint, float cx, float cy,
                                     float r, float deg, float dotR) {
        double rad = Math.toRadians(deg);
        canvas.drawCircle(cx + (float) (Math.cos(rad) * r), cy + (float) (Math.sin(rad) * r), dotR, paint);
    }

    private static int toAlphaInt(float alpha) {
        return Math.max(0, Math.min(255, Math.round(alpha * 255f)));
    }

    private static final class DrawScratch {
        final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint bitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        final Path path = new Path();
        final RectF rect = new RectF();
        final Matrix shaderMatrix = new Matrix();
        final int[] sweepColors = new int[3];

        @Nullable
        SweepGradient cachedSweep;
        int cachedPrimary;
        int cachedSecondary;

        DrawScratch() {
            strokePaint.setStyle(Paint.Style.STROKE);
            fillPaint.setStyle(Paint.Style.FILL);
        }

        Shader getSweepShader(int primary, int secondary, float cx, float cy, float angleDeg) {
            if (cachedSweep == null || cachedPrimary != primary || cachedSecondary != secondary) {
                cachedPrimary = primary;
                cachedSecondary = secondary;
                sweepColors[0] = primary;
                sweepColors[1] = secondary;
                sweepColors[2] = primary;
                cachedSweep = new SweepGradient(0f, 0f, sweepColors, null);
            }
            shaderMatrix.reset();
            shaderMatrix.postRotate(angleDeg);
            shaderMatrix.postTranslate(cx, cy);
            cachedSweep.setLocalMatrix(shaderMatrix);
            return cachedSweep;
        }
    }
}
