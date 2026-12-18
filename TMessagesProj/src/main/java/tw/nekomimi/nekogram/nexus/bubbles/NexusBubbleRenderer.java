package tw.nekomimi.nekogram.nexus.bubbles;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.util.LruCache;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.Utilities;

import java.io.File;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * High-performance 120fps renderer for Nexus Bubble Studio.
 * Zero per-frame Paint/Path/Shader allocations; uses an LruCache for custom PNG/WebP bitmaps
 * strictly bounded to <= 512x512 px.
 */
public final class NexusBubbleRenderer {

    private static final int BITMAP_CACHE_BYTES = 6 * 1024 * 1024; // 6 MB
    private static final int MAX_MISSING_ASSETS = 128;

    private static final Object CACHE_LOCK = new Object();
    private static final LruCache<String, Bitmap> BITMAP_CACHE = new LruCache<String, Bitmap>(BITMAP_CACHE_BYTES) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return value == null ? 0 : value.getByteCount();
        }
    };
    private static final LinkedHashSet<String> MISSING_ASSETS = new LinkedHashSet<>();
    private static final Set<String> IN_FLIGHT_LOADS = new HashSet<>();
    private static int cacheGeneration = 0;
    private static final AtomicBoolean NOTIFY_PENDING = new AtomicBoolean(false);

    private static final ThreadLocal<RenderScratch> SCRATCH = new ThreadLocal<RenderScratch>() {
        @Override
        protected RenderScratch initialValue() {
            return new RenderScratch();
        }
    };

    private static final class RenderScratch {
        final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint effectPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint bitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        final Paint decorPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint decorStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        final Path bubblePath = new Path();
        final Path decorPath = new Path();
        final RectF bodyRect = new RectF();
        final RectF tempRectF = new RectF();
        final Rect srcRect = new Rect();
        final Rect dstRect = new Rect();
        final Matrix shaderMatrix = new Matrix();
        final int[] nineSliceSrcX = new int[4];
        final int[] nineSliceSrcY = new int[4];
        final int[] nineSliceDstX = new int[4];
        final int[] nineSliceDstY = new int[4];

        int lastGradColor1;
        int lastGradColor2;
        LinearGradient cachedUnitGradient;

        int lastGlassColor1;
        int lastGlassColor2;
        LinearGradient cachedGlassGradient;

        RenderScratch() {
            fillPaint.setStyle(Paint.Style.FILL);
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeJoin(Paint.Join.ROUND);
            strokePaint.setStrokeCap(Paint.Cap.ROUND);
            effectPaint.setStyle(Paint.Style.FILL);
            decorPaint.setStyle(Paint.Style.FILL);
            decorStrokePaint.setStyle(Paint.Style.STROKE);
            decorStrokePaint.setStrokeJoin(Paint.Join.ROUND);
            decorStrokePaint.setStrokeCap(Paint.Cap.ROUND);
        }

        LinearGradient getUnitGradient(int c1, int c2) {
            if (cachedUnitGradient == null || lastGradColor1 != c1 || lastGradColor2 != c2) {
                lastGradColor1 = c1;
                lastGradColor2 = c2;
                cachedUnitGradient = new LinearGradient(0f, 0f, 1f, 0f, c1, c2, Shader.TileMode.CLAMP);
            }
            return cachedUnitGradient;
        }

        LinearGradient getGlassGradient(int c1, int c2) {
            if (cachedGlassGradient == null || lastGlassColor1 != c1 || lastGlassColor2 != c2) {
                lastGlassColor1 = c1;
                lastGlassColor2 = c2;
                cachedGlassGradient = new LinearGradient(0f, 0f, 0f, 1f, c1, c2, Shader.TileMode.CLAMP);
            }
            return cachedGlassGradient;
        }
    }

    private NexusBubbleRenderer() {
    }

    public static void clearBitmapCache() {
        synchronized (CACHE_LOCK) {
            cacheGeneration++;
            BITMAP_CACHE.evictAll();
            MISSING_ASSETS.clear();
            IN_FLIGHT_LOADS.clear();
        }
    }

    public static void clearMissingAssets() {
        synchronized (CACHE_LOCK) {
            MISSING_ASSETS.clear();
        }
    }

    /**
     * Renders a styled message bubble directly into {@code canvas}.
     */
    public static void drawBubble(
            @NonNull Canvas canvas,
            @NonNull Rect bounds,
            boolean isOut,
            boolean isMedia,
            boolean isTopNear,
            boolean isBottomNear,
            boolean botButtonsBottom,
            boolean isSelected,
            int drawableAlpha,
            int fallbackThemeColor,
            @Nullable Paint themePaint,
            @Nullable Shader themeGradientShader,
            @Nullable Matrix themeMatrix,
            int themeTopY,
            @NonNull NexusBubbleStyle style
    ) {
        if (bounds.width() <= 0 || bounds.height() <= 0 || drawableAlpha <= 0) {
            return;
        }
        RenderScratch s = SCRATCH.get();
        if (s == null) {
            return;
        }

        float density = Math.max(1f, AndroidUtilities.density);
        float pad = 2f * density;
        float tailInset = isMedia ? pad : 8f * density;

        float left = bounds.left + (isOut ? pad : tailInset);
        float right = bounds.right - (isOut ? tailInset : pad);
        float top = bounds.top + pad;
        float bottom = bounds.bottom - pad;
        if (right <= left + 2f || bottom <= top + 2f) {
            return;
        }
        s.bodyRect.set(left, top, right, bottom);

        float opacityFactor = (drawableAlpha / 255f) * (style.opacityPercent / 100f);
        int effectiveAlpha = Math.max(0, Math.min(255, Math.round(opacityFactor * 255f)));

        buildBubblePath(s.bubblePath, s.bodyRect, bounds, s.tempRectF, style, isOut, isMedia, isTopNear, isBottomNear, botButtonsBottom, density);

        // 1. Drop shadow (GPU-friendly layered soft fill)
        if (style.shadowEnabled && effectiveAlpha > 20) {
            int shadowAlpha = Math.round(34 * (drawableAlpha / 255f));
            s.effectPaint.setStyle(Paint.Style.FILL);
            s.effectPaint.setShader(null);
            s.effectPaint.setColor(ColorUtils.setAlphaComponent(0xFF000000, shadowAlpha));
            canvas.save();
            canvas.translate(0f, 1.5f * density);
            canvas.drawPath(s.bubblePath, s.effectPaint);
            canvas.restore();
        }

        // 2. Soft outer glow (GPU-friendly 3-pass halo, no software BlurMaskFilter stalls)
        if (style.glowEnabled && drawableAlpha > 20) {
            s.effectPaint.setShader(null);
            s.effectPaint.setStyle(Paint.Style.STROKE);
            s.effectPaint.setStrokeJoin(Paint.Join.ROUND);
            s.effectPaint.setStrokeCap(Paint.Cap.ROUND);
            int baseGlow = style.glowColor;
            float aScale = drawableAlpha / 255f;
            s.effectPaint.setColor(ColorUtils.setAlphaComponent(baseGlow, Math.round(28 * aScale)));
            s.effectPaint.setStrokeWidth(7f * density);
            canvas.drawPath(s.bubblePath, s.effectPaint);

            s.effectPaint.setColor(ColorUtils.setAlphaComponent(baseGlow, Math.round(48 * aScale)));
            s.effectPaint.setStrokeWidth(4f * density);
            canvas.drawPath(s.bubblePath, s.effectPaint);

            s.effectPaint.setColor(ColorUtils.setAlphaComponent(baseGlow, Math.round(80 * aScale)));
            s.effectPaint.setStrokeWidth(2f * density);
            canvas.drawPath(s.bubblePath, s.effectPaint);
            s.effectPaint.setStyle(Paint.Style.FILL);
        }

        // 3. Main bubble fill
        drawBubbleFill(canvas, s, style, fallbackThemeColor, themePaint, themeGradientShader, themeMatrix, themeTopY, effectiveAlpha, drawableAlpha, density);

        // 4. Side accent stripe (clipped inside bubble)
        if (style.accentStripeEnabled) {
            int save = canvas.save();
            canvas.clipPath(s.bubblePath);
            float stripeW = 3.5f * density;
            float inset = 2.5f * density;
            if (isOut) {
                s.tempRectF.set(s.bodyRect.right - stripeW - inset, s.bodyRect.top + inset * 2f, s.bodyRect.right - inset, s.bodyRect.bottom - inset * 2f);
            } else {
                s.tempRectF.set(s.bodyRect.left + inset, s.bodyRect.top + inset * 2f, s.bodyRect.left + inset + stripeW, s.bodyRect.bottom - inset * 2f);
            }
            s.decorPaint.setShader(null);
            s.decorPaint.setColor(applyAlpha(style.accentStripeColor, drawableAlpha));
            canvas.drawRoundRect(s.tempRectF, stripeW * 0.5f, stripeW * 0.5f, s.decorPaint);
            canvas.restoreToCount(save);
        }

        // 5. Custom 9-slice frame
        if (style.customFramePath != null) {
            Bitmap frameBmp = getCachedBitmap(style.customFramePath);
            if (frameBmp != null) {
                s.bitmapPaint.setAlpha(drawableAlpha);
                drawNineSlice(canvas, frameBmp, s.bodyRect, style.frameInsetPercent, s);
            }
        }

        // 6. Border stroke
        if (style.strokeWidthDp > 0.01f) {
            float strokePx = style.strokeWidthDp * density;
            s.strokePaint.setShader(null);
            s.strokePaint.setStrokeWidth(strokePx);
            s.strokePaint.setColor(applyAlpha(style.strokeColor, drawableAlpha));
            canvas.drawPath(s.bubblePath, s.strokePaint);
        }

        // 7. Custom hand-drawn doodle layer
        if (style.customDoodlePath != null) {
            Bitmap doodleBmp = getCachedBitmap(style.customDoodlePath);
            if (doodleBmp != null) {
                s.bitmapPaint.setAlpha(drawableAlpha);
                s.srcRect.set(0, 0, doodleBmp.getWidth(), doodleBmp.getHeight());
                s.dstRect.set(
                        Math.round(s.bodyRect.left),
                        Math.round(s.bodyRect.top),
                        Math.round(s.bodyRect.right),
                        Math.round(s.bodyRect.bottom)
                );
                canvas.drawBitmap(doodleBmp, s.srcRect, s.dstRect, s.bitmapPaint);
            }
        }

        // Only the first (or standalone) bubble has room for a protruding ornament.
        // Keep this a draw-time decision so the preset and standalone previews are unchanged.
        boolean allowOrnamentOverflow = !isTopNear;

        // 8. Built-in vector ornaments
        if (style.ornamentType != NexusBubbleStyle.ORNAMENT_NONE) {
            drawOrnament(canvas, s, style, isOut, allowOrnamentOverflow, drawableAlpha, density);
        }

        // 9. Custom sticker on corner/edge
        if (style.customStickerPath != null) {
            Bitmap stickerBmp = getCachedBitmap(style.customStickerPath);
            if (stickerBmp != null) {
                drawCustomSticker(canvas, s, stickerBmp, style, allowOrnamentOverflow, drawableAlpha, density);
            }
        }

        // 10. Selected message highlight
        if (isSelected) {
            s.effectPaint.setShader(null);
            s.effectPaint.setStyle(Paint.Style.FILL);
            s.effectPaint.setColor(ColorUtils.setAlphaComponent(0xFF3B82F6, Math.round(52 * (drawableAlpha / 255f))));
            canvas.drawPath(s.bubblePath, s.effectPaint);
        }
    }

    private static void drawBubbleFill(
            @NonNull Canvas canvas,
            @NonNull RenderScratch s,
            @NonNull NexusBubbleStyle style,
            int fallbackThemeColor,
            @Nullable Paint themePaint,
            @Nullable Shader themeGradientShader,
            @Nullable Matrix themeMatrix,
            int themeTopY,
            int effectiveAlpha,
            int drawableAlpha,
            float density
    ) {
        switch (style.fillType) {
            case NexusBubbleStyle.FILL_SOLID: {
                s.fillPaint.setShader(null);
                s.fillPaint.setColor(applyAlpha(style.fillColor1, effectiveAlpha));
                canvas.drawPath(s.bubblePath, s.fillPaint);
                break;
            }
            case NexusBubbleStyle.FILL_GRADIENT: {
                int c1 = applyAlpha(style.fillColor1, effectiveAlpha);
                int c2 = applyAlpha(style.fillColor2, effectiveAlpha);
                LinearGradient grad = s.getUnitGradient(c1, c2);
                configureAngleGradientMatrix(s.shaderMatrix, s.bodyRect, style.gradientAngle);
                grad.setLocalMatrix(s.shaderMatrix);
                s.fillPaint.setShader(grad);
                s.fillPaint.setColor(0xFFFFFFFF);
                s.fillPaint.setAlpha(255);
                canvas.drawPath(s.bubblePath, s.fillPaint);
                break;
            }
            case NexusBubbleStyle.FILL_TRANSPARENT_GLASS: {
                int topTint = ColorUtils.blendARGB(style.fillColor1, 0xFFFFFFFF, 0.35f);
                int botTint = style.fillColor2;
                int c1 = applyAlpha(topTint, effectiveAlpha);
                int c2 = applyAlpha(botTint, Math.max(24, Math.round(effectiveAlpha * 0.78f)));
                LinearGradient glassGrad = s.getGlassGradient(c1, c2);
                s.shaderMatrix.reset();
                s.shaderMatrix.setScale(1f, Math.max(1f, s.bodyRect.height()));
                s.shaderMatrix.postTranslate(0f, s.bodyRect.top);
                glassGrad.setLocalMatrix(s.shaderMatrix);
                s.fillPaint.setShader(glassGrad);
                s.fillPaint.setColor(0xFFFFFFFF);
                s.fillPaint.setAlpha(255);
                canvas.drawPath(s.bubblePath, s.fillPaint);

                // Subtle frosted top specular highlight inside bubble
                int save = canvas.save();
                canvas.clipPath(s.bubblePath);
                s.decorPaint.setShader(null);
                s.decorPaint.setColor(ColorUtils.setAlphaComponent(0xFFFFFFFF, Math.round(48 * (drawableAlpha / 255f))));
                s.tempRectF.set(s.bodyRect.left, s.bodyRect.top, s.bodyRect.right, s.bodyRect.top + Math.min(18f * density, s.bodyRect.height() * 0.38f));
                canvas.drawRect(s.tempRectF, s.decorPaint);
                canvas.restoreToCount(save);
                break;
            }
            case NexusBubbleStyle.FILL_THEME_DEFAULT:
            default: {
                if (themeGradientShader != null && themePaint != null) {
                    if (themeMatrix != null) {
                        themeMatrix.reset();
                        themeMatrix.postTranslate(0, -themeTopY);
                        themeGradientShader.setLocalMatrix(themeMatrix);
                    }
                    s.fillPaint.setShader(themeGradientShader);
                    s.fillPaint.setColor(0xFFFFFFFF);
                    s.fillPaint.setAlpha(effectiveAlpha);
                } else {
                    s.fillPaint.setShader(null);
                    int baseColor = themePaint != null ? themePaint.getColor() : fallbackThemeColor;
                    if (baseColor == 0) {
                        baseColor = fallbackThemeColor;
                    }
                    s.fillPaint.setColor(applyAlpha(baseColor, effectiveAlpha));
                }
                canvas.drawPath(s.bubblePath, s.fillPaint);
                break;
            }
        }
    }

    private static void configureAngleGradientMatrix(@NonNull Matrix m, @NonNull RectF rect, int angleDeg) {
        double rad = Math.toRadians(angleDeg);
        float cos = (float) Math.cos(rad);
        float sin = (float) Math.sin(rad);
        float cx = rect.centerX();
        float cy = rect.centerY();
        float span = Math.abs(rect.width() * cos) + Math.abs(rect.height() * sin);
        if (span < 1f) {
            span = 1f;
        }
        m.reset();
        m.postTranslate(-0.5f, 0f);
        m.postScale(span, span);
        m.postRotate(angleDeg);
        m.postTranslate(cx, cy);
    }

    private static void buildBubblePath(
            @NonNull Path path,
            @NonNull RectF body,
            @NonNull Rect fullBounds,
            @NonNull RectF arcRect,
            @NonNull NexusBubbleStyle style,
            boolean isOut,
            boolean isMedia,
            boolean isTopNear,
            boolean isBottomNear,
            boolean botButtonsBottom,
            float density
    ) {
        path.rewind();
        float w = body.width();
        float h = body.height();
        float maxRad = Math.min(w, h) * 0.5f;

        if (style.tailMode == NexusBubbleStyle.TAIL_CUT_CORNERS) {
            float cut = Math.min(Math.max(4f * density, style.cornerRadiusDp * density * 0.65f), maxRad * 0.85f);
            path.moveTo(body.left + cut, body.top);
            path.lineTo(body.right - cut, body.top);
            path.lineTo(body.right, body.top + cut);
            path.lineTo(body.right, body.bottom - cut);
            path.lineTo(body.right - cut, body.bottom);
            path.lineTo(body.left + cut, body.bottom);
            path.lineTo(body.left, body.bottom - cut);
            path.lineTo(body.left, body.top + cut);
            path.close();
            return;
        }

        if (style.tailMode == NexusBubbleStyle.TAIL_CAPSULE) {
            path.addRoundRect(body, maxRad, maxRad, Path.Direction.CW);
            return;
        }

        float rad = Math.min(style.cornerRadiusDp * density, maxRad);
        float nearRad = Math.min(6f * density, rad);

        if (style.tailMode == NexusBubbleStyle.TAIL_NONE || isMedia) {
            path.addRoundRect(body, rad, rad, Path.Direction.CW);
            return;
        }

        // TAIL_CLASSIC
        float pad = 2f * density;
        float smallRad = Math.min(6f * density, maxRad);
        float bottomRad = botButtonsBottom ? nearRad : rad;
        float topSideRad = isTopNear ? nearRad : rad;

        if (isOut) {
            path.moveTo(fullBounds.right - 2.6f * density, body.bottom);
            path.lineTo(body.left + bottomRad, body.bottom);
            if (bottomRad > 0.5f) {
                arcRect.set(body.left, body.bottom - bottomRad * 2f, body.left + bottomRad * 2f, body.bottom);
                path.arcTo(arcRect, 90f, 90f, false);
            }
            path.lineTo(body.left, body.top + rad);
            if (rad > 0.5f) {
                arcRect.set(body.left, body.top, body.left + rad * 2f, body.top + rad * 2f);
                path.arcTo(arcRect, 180f, 90f, false);
            }
            path.lineTo(body.right - topSideRad, body.top);
            if (topSideRad > 0.5f) {
                arcRect.set(body.right - topSideRad * 2f, body.top, body.right, body.top + topSideRad * 2f);
                path.arcTo(arcRect, 270f, 90f, false);
            }
            float tailStart = Math.max(body.top + topSideRad, body.bottom - smallRad - 3f * density);
            path.lineTo(body.right, tailStart);
            arcRect.set(body.right, body.bottom - smallRad * 2f - 9f * density, body.right + density + smallRad * 2f, body.bottom - density);
            path.arcTo(arcRect, 180f, -83f, false);
        } else {
            path.moveTo(fullBounds.left + 2.6f * density, body.bottom);
            path.lineTo(body.right - bottomRad, body.bottom);
            if (bottomRad > 0.5f) {
                arcRect.set(body.right - bottomRad * 2f, body.bottom - bottomRad * 2f, body.right, body.bottom);
                path.arcTo(arcRect, 90f, -90f, false);
            }
            path.lineTo(body.right, body.top + rad);
            if (rad > 0.5f) {
                arcRect.set(body.right - rad * 2f, body.top, body.right, body.top + rad * 2f);
                path.arcTo(arcRect, 0f, -90f, false);
            }
            path.lineTo(body.left + topSideRad, body.top);
            if (topSideRad > 0.5f) {
                arcRect.set(body.left, body.top, body.left + topSideRad * 2f, body.top + topSideRad * 2f);
                path.arcTo(arcRect, 270f, -90f, false);
            }
            float tailStart = Math.max(body.top + topSideRad, body.bottom - smallRad - 3f * density);
            path.lineTo(body.left, tailStart);
            arcRect.set(body.left - density - smallRad * 2f, body.bottom - smallRad * 2f - 9f * density, body.left, body.bottom - density);
            path.arcTo(arcRect, 0f, 83f, false);
        }
        path.close();
    }

    private static void drawNineSlice(
            @NonNull Canvas canvas,
            @NonNull Bitmap bmp,
            @NonNull RectF dst,
            int insetPercent,
            @NonNull RenderScratch s
    ) {
        int bw = bmp.getWidth();
        int bh = bmp.getHeight();
        if (bw < 3 || bh < 3) {
            return;
        }
        int sx = Math.max(1, Math.min(bw / 2 - 1, bw * insetPercent / 100));
        int sy = Math.max(1, Math.min(bh / 2 - 1, bh * insetPercent / 100));

        int dl = Math.round(dst.left);
        int dt = Math.round(dst.top);
        int dr = Math.round(dst.right);
        int db = Math.round(dst.bottom);
        int dw = dr - dl;
        int dh = db - dt;
        if (dw <= 0 || dh <= 0) {
            return;
        }

        int dx = Math.min(sx, dw / 2);
        int dy = Math.min(sy, dh / 2);

        int[] srcX = s.nineSliceSrcX;
        srcX[0] = 0;
        srcX[1] = sx;
        srcX[2] = bw - sx;
        srcX[3] = bw;

        int[] srcY = s.nineSliceSrcY;
        srcY[0] = 0;
        srcY[1] = sy;
        srcY[2] = bh - sy;
        srcY[3] = bh;

        int[] dstX = s.nineSliceDstX;
        dstX[0] = dl;
        dstX[1] = dl + dx;
        dstX[2] = dr - dx;
        dstX[3] = dr;

        int[] dstY = s.nineSliceDstY;
        dstY[0] = dt;
        dstY[1] = dt + dy;
        dstY[2] = db - dy;
        dstY[3] = db;

        for (int row = 0; row < 3; row++) {
            if (srcY[row + 1] <= srcY[row] || dstY[row + 1] <= dstY[row]) {
                continue;
            }
            for (int col = 0; col < 3; col++) {
                if (srcX[col + 1] <= srcX[col] || dstX[col + 1] <= dstX[col]) {
                    continue;
                }
                s.srcRect.set(srcX[col], srcY[row], srcX[col + 1], srcY[row + 1]);
                s.dstRect.set(dstX[col], dstY[row], dstX[col + 1], dstY[row + 1]);
                canvas.drawBitmap(bmp, s.srcRect, s.dstRect, s.bitmapPaint);
            }
        }
    }

    private static void drawCustomSticker(
            @NonNull Canvas canvas,
            @NonNull RenderScratch s,
            @NonNull Bitmap bmp,
            @NonNull NexusBubbleStyle style,
            boolean allowOverflow,
            int drawableAlpha,
            float density
    ) {
        float targetSize = style.stickerSizeDp * density;
        float aspect = bmp.getWidth() / (float) Math.max(1, bmp.getHeight());
        float drawW = aspect >= 1f ? targetSize : targetSize * aspect;
        float drawH = aspect >= 1f ? targetSize / aspect : targetSize;

        float cx;
        float cy;
        switch (style.stickerAnchor) {
            case NexusBubbleStyle.ANCHOR_TOP_LEFT:
                cx = s.bodyRect.left + drawW * 0.25f;
                cy = s.bodyRect.top + drawH * 0.1f;
                break;
            case NexusBubbleStyle.ANCHOR_TOP_CENTER:
                cx = s.bodyRect.centerX();
                cy = s.bodyRect.top;
                break;
            case NexusBubbleStyle.ANCHOR_BOTTOM_LEFT:
                cx = s.bodyRect.left + drawW * 0.25f;
                cy = s.bodyRect.bottom - drawH * 0.1f;
                break;
            case NexusBubbleStyle.ANCHOR_BOTTOM_RIGHT:
                cx = s.bodyRect.right - drawW * 0.25f;
                cy = s.bodyRect.bottom - drawH * 0.1f;
                break;
            case NexusBubbleStyle.ANCHOR_TOP_RIGHT:
            default:
                cx = s.bodyRect.right - drawW * 0.25f;
                cy = s.bodyRect.top + drawH * 0.1f;
                break;
        }
        cx += style.stickerOffsetXDp * density;
        cy += style.stickerOffsetYDp * density;

        s.srcRect.set(0, 0, bmp.getWidth(), bmp.getHeight());
        s.dstRect.set(
                Math.round(cx - drawW * 0.5f),
                Math.round(cy - drawH * 0.5f),
                Math.round(cx + drawW * 0.5f),
                Math.round(cy + drawH * 0.5f)
        );
        if (!allowOverflow && (s.dstRect.left < s.bodyRect.left || s.dstRect.top < s.bodyRect.top
                || s.dstRect.right > s.bodyRect.right || s.dstRect.bottom > s.bodyRect.bottom)) {
            return;
        }
        s.bitmapPaint.setAlpha(drawableAlpha);
        canvas.drawBitmap(bmp, s.srcRect, s.dstRect, s.bitmapPaint);
    }

    private static void drawOrnament(
            @NonNull Canvas canvas,
            @NonNull RenderScratch s,
            @NonNull NexusBubbleStyle style,
            boolean isOut,
            boolean allowOverflow,
            int alpha,
            float d
    ) {
        switch (style.ornamentType) {
            case NexusBubbleStyle.ORNAMENT_CAPYBARA:
                if (allowOverflow) {
                    drawCapybaraOrnament(canvas, s, isOut, alpha, d);
                }
                break;
            case NexusBubbleStyle.ORNAMENT_CAT_EARS:
                drawCatEarsOrnament(canvas, s, isOut, allowOverflow, alpha, d);
                break;
            case NexusBubbleStyle.ORNAMENT_WINTER_ICICLES:
                drawWinterIciclesOrnament(canvas, s, allowOverflow, alpha, d);
                break;
            case NexusBubbleStyle.ORNAMENT_SAKURA:
                drawSakuraOrnament(canvas, s, isOut, allowOverflow, alpha, d);
                break;
            case NexusBubbleStyle.ORNAMENT_PIXEL_RPG:
                drawPixelRpgOrnament(canvas, s, style, alpha, d);
                break;
            case NexusBubbleStyle.ORNAMENT_CYBER_HUD:
                drawCyberHudOrnament(canvas, s, style, allowOverflow, alpha, d);
                break;
            default:
                break;
        }
    }

    /**
     * Cute capybara peeking on top corner with a mandarin orange & green leaf balanced on its head!
     * Kept within MessageDrawable bounds (>= bodyRect.top - 1.8dp) so ChatMessageCell never clips it.
     */
    private static void drawCapybaraOrnament(Canvas canvas, RenderScratch s, boolean isOut, int alpha, float d) {
        float u = 0.72f * d;
        float cx = isOut ? (s.bodyRect.right - 20f * d) : (s.bodyRect.left + 20f * d);
        float cy = s.bodyRect.top + 10.2f * d;

        // Tiny rounded ears
        s.decorPaint.setShader(null);
        s.decorPaint.setColor(applyAlpha(0xFF8D5B3C, alpha));
        canvas.drawCircle(cx - 8f * u, cy - 5.5f * u, 3.2f * u, s.decorPaint);
        canvas.drawCircle(cx + 7f * u, cy - 5.5f * u, 3.2f * u, s.decorPaint);

        // Chubby rounded head
        s.decorPaint.setColor(applyAlpha(0xFFA9744F, alpha));
        s.tempRectF.set(cx - 12f * u, cy - 7.5f * u, cx + 12f * u, cy + 7.5f * u);
        canvas.drawRoundRect(s.tempRectF, 7f * u, 6.5f * u, s.decorPaint);

        // Soft lighter snout
        s.decorPaint.setColor(applyAlpha(0xFFC99B72, alpha));
        s.tempRectF.set(cx - 6.5f * u, cy - 1.5f * u, cx + 6.5f * u, cy + 5.8f * u);
        canvas.drawOval(s.tempRectF, s.decorPaint);

        // Peaceful closed/half-closed eyes & nose
        s.decorStrokePaint.setColor(applyAlpha(0xFF3E2723, alpha));
        s.decorStrokePaint.setStrokeWidth(1.2f * d);
        canvas.drawLine(cx - 6.5f * u, cy - 1.8f * u, cx - 3.5f * u, cy - 1.8f * u, s.decorStrokePaint);
        canvas.drawLine(cx + 3.5f * u, cy - 1.8f * u, cx + 6.5f * u, cy - 1.8f * u, s.decorStrokePaint);

        // Cute nose dot
        s.decorPaint.setColor(applyAlpha(0xFF3E2723, alpha));
        canvas.drawCircle(cx, cy + 1.3f * u, 1.4f * u, s.decorPaint);

        // Rosy cheeks
        s.decorPaint.setColor(applyAlpha(0x88FF8A80, alpha));
        canvas.drawCircle(cx - 7.5f * u, cy + 1.5f * u, 2.0f * u, s.decorPaint);
        canvas.drawCircle(cx + 7.5f * u, cy + 1.5f * u, 2.0f * u, s.decorPaint);

        // Mandarin orange balanced on head!
        s.decorPaint.setColor(applyAlpha(0xFFFF9800, alpha));
        canvas.drawCircle(cx + 0.5f * u, cy - 10.2f * u, 4.1f * u, s.decorPaint);
        // Orange highlight
        s.decorPaint.setColor(applyAlpha(0x99FFE082, alpha));
        canvas.drawCircle(cx - 0.8f * u, cy - 11.4f * u, 1.2f * u, s.decorPaint);
        // Tiny green leaf on mandarin (top stays >= bodyRect.top - 1.5dp)
        s.decorPaint.setColor(applyAlpha(0xFF4CAF50, alpha));
        s.tempRectF.set(cx + 1.2f * u, cy - 15.6f * u, cx + 6.2f * u, cy - 12.6f * u);
        canvas.drawOval(s.tempRectF, s.decorPaint);
    }

    /**
     * Playful cat ears on top + subtle paw print on opposite bottom corner.
     * Kept within MessageDrawable bounds (>= bodyRect.top - 1.5dp) so ChatMessageCell never clips the ear tips.
     */
    private static void drawCatEarsOrnament(Canvas canvas, RenderScratch s, boolean isOut, boolean allowOverflow, int alpha, float d) {
        if (allowOverflow) {
            float baseLeft = isOut ? (s.bodyRect.right - 36f * d) : (s.bodyRect.left + 12f * d);
            float topY = s.bodyRect.top + 7.5f * d;
            drawSingleCatEar(canvas, s, baseLeft, topY, alpha, d);
            drawSingleCatEar(canvas, s, baseLeft + 14.5f * d, topY, alpha, d);
        }

        // Tiny cat paw print on opposite bottom corner
        float pawX = isOut ? (s.bodyRect.left + 12f * d) : (s.bodyRect.right - 12f * d);
        float pawY = s.bodyRect.bottom - 10f * d;
        s.decorPaint.setShader(null);
        s.decorPaint.setColor(applyAlpha(0x88EC407A, alpha));
        canvas.drawCircle(pawX, pawY + 1.5f * d, 3.0f * d, s.decorPaint);
        canvas.drawCircle(pawX - 3.6f * d, pawY - 2.2f * d, 1.4f * d, s.decorPaint);
        canvas.drawCircle(pawX - 1.2f * d, pawY - 3.5f * d, 1.4f * d, s.decorPaint);
        canvas.drawCircle(pawX + 1.4f * d, pawY - 3.5f * d, 1.4f * d, s.decorPaint);
        canvas.drawCircle(pawX + 3.6f * d, pawY - 2.2f * d, 1.4f * d, s.decorPaint);
    }

    private static void drawSingleCatEar(Canvas canvas, RenderScratch s, float x, float topY, int alpha, float d) {
        s.decorPath.rewind();
        s.decorPath.moveTo(x, topY);
        s.decorPath.quadTo(x + 1.5f * d, topY - 9.0f * d, x + 5.8f * d, topY - 8.5f * d);
        s.decorPath.quadTo(x + 10.0f * d, topY - 8.0f * d, x + 11.2f * d, topY);
        s.decorPath.close();
        s.decorPaint.setShader(null);
        s.decorPaint.setColor(applyAlpha(0xFFF48FB1, alpha));
        canvas.drawPath(s.decorPath, s.decorPaint);

        // Inner pink ear
        s.decorPath.rewind();
        s.decorPath.moveTo(x + 2.5f * d, topY - 0.8f * d);
        s.decorPath.quadTo(x + 3.8f * d, topY - 6.0f * d, x + 5.8f * d, topY - 5.6f * d);
        s.decorPath.quadTo(x + 7.8f * d, topY - 5.2f * d, x + 8.7f * d, topY - 0.8f * d);
        s.decorPath.close();
        s.decorPaint.setColor(applyAlpha(0xFFFFCDD2, alpha));
        canvas.drawPath(s.decorPath, s.decorPaint);
    }

    /**
     * Snow cap resting along the top of the bubble + hanging translucent icicles.
     */
    private static void drawWinterIciclesOrnament(Canvas canvas, RenderScratch s, boolean allowOverflow, int alpha, float d) {
        float left = s.bodyRect.left + 8f * d;
        float right = s.bodyRect.right - 8f * d;
        if (right <= left + 16f * d) {
            return;
        }
        float top = s.bodyRect.top;

        // Soft snow cap bar
        s.decorPaint.setShader(null);
        s.decorPaint.setColor(applyAlpha(0xEEF0F9FF, alpha));
        s.tempRectF.set(left, allowOverflow ? top - 2.5f * d : top, right, top + 3.5f * d);
        canvas.drawRoundRect(s.tempRectF, 3f * d, 3f * d, s.decorPaint);

        // Hanging icicles spaced across top edge
        float span = right - left;
        int count = Math.max(2, Math.min(6, (int) (span / (28f * d))));
        float step = span / (count + 1);
        s.decorPaint.setColor(applyAlpha(0xCCE0F7FA, alpha));
        for (int i = 1; i <= count; i++) {
            float ix = left + step * i;
            float icicleLen = ((i % 2 == 0) ? 9.5f : 6.5f) * d;
            float halfW = ((i % 2 == 0) ? 3.2f : 2.4f) * d;
            s.decorPath.rewind();
            s.decorPath.moveTo(ix - halfW, top + 2.5f * d);
            s.decorPath.lineTo(ix + halfW, top + 2.5f * d);
            s.decorPath.lineTo(ix, top + 2.5f * d + icicleLen);
            s.decorPath.close();
            canvas.drawPath(s.decorPath, s.decorPaint);
        }

        if (allowOverflow) {
            // Tiny sparkle above the top right corner.
            drawTinySparkle(canvas, s, right - 4f * d, top - 2f * d, 3.2f * d, applyAlpha(0xFFFFFFFF, alpha), d);
        }
    }

    /**
     * Cherry blossom flowers on corner + floating petals.
     */
    private static void drawSakuraOrnament(Canvas canvas, RenderScratch s, boolean isOut, boolean allowOverflow, int alpha, float d) {
        if (allowOverflow) {
            float fx = isOut ? (s.bodyRect.right - 10f * d) : (s.bodyRect.left + 10f * d);
            float fy = s.bodyRect.top + 4f * d;
            drawSakuraFlower(canvas, s, fx, fy, 5.5f * d, alpha);
            drawSakuraFlower(canvas, s, fx + (isOut ? -11f : 11f) * d, fy - 2f * d, 3.8f * d, alpha);
        }

        // Floating petals on opposite corner
        float px = isOut ? (s.bodyRect.left + 12f * d) : (s.bodyRect.right - 12f * d);
        float py = s.bodyRect.bottom - 9f * d;
        s.decorPaint.setShader(null);
        s.decorPaint.setColor(applyAlpha(0xDDFFB3C6, alpha));
        s.tempRectF.set(px - 3.5f * d, py - 2f * d, px + 3.5f * d, py + 2f * d);
        canvas.save();
        canvas.rotate(-25f, px, py);
        canvas.drawOval(s.tempRectF, s.decorPaint);
        canvas.restore();

        s.tempRectF.set(px + 5f * d, py - 5f * d, px + 10.5f * d, py - 1.5f * d);
        canvas.save();
        canvas.rotate(20f, px + 7.5f * d, py - 3f * d);
        canvas.drawOval(s.tempRectF, s.decorPaint);
        canvas.restore();
    }

    private static void drawSakuraFlower(Canvas canvas, RenderScratch s, float cx, float cy, float r, int alpha) {
        s.decorPaint.setShader(null);
        s.decorPaint.setColor(applyAlpha(0xFFFFD6E0, alpha));
        for (int i = 0; i < 5; i++) {
            double angle = Math.toRadians(i * 72.0 - 90.0);
            float px = cx + (float) Math.cos(angle) * r * 0.65f;
            float py = cy + (float) Math.sin(angle) * r * 0.65f;
            canvas.drawCircle(px, py, r * 0.48f, s.decorPaint);
        }
        s.decorPaint.setColor(applyAlpha(0xFFFFC107, alpha));
        canvas.drawCircle(cx, cy, r * 0.28f, s.decorPaint);
    }

    /**
     * Retro pixel RPG dialog box inner bevel and 4 corner pixel studs.
     */
    private static void drawPixelRpgOrnament(Canvas canvas, RenderScratch s, NexusBubbleStyle style, int alpha, float d) {
        float inset = 3.5f * d;
        if (s.bodyRect.width() < inset * 4f || s.bodyRect.height() < inset * 4f) {
            return;
        }
        s.decorStrokePaint.setColor(applyAlpha(ColorUtils.blendARGB(style.strokeColor, 0xFFFFFFFF, 0.25f), Math.round(alpha * 0.65f)));
        s.decorStrokePaint.setStrokeWidth(1.2f * d);
        s.tempRectF.set(s.bodyRect.left + inset, s.bodyRect.top + inset, s.bodyRect.right - inset, s.bodyRect.bottom - inset);
        canvas.drawRect(s.tempRectF, s.decorStrokePaint);

        // 4 pixel corner studs
        float stud = 3.5f * d;
        s.decorPaint.setShader(null);
        s.decorPaint.setColor(applyAlpha(style.accentStripeEnabled ? style.accentStripeColor : 0xFFF59E0B, alpha));
        canvas.drawRect(s.bodyRect.left + 1.5f * d, s.bodyRect.top + 1.5f * d, s.bodyRect.left + 1.5f * d + stud, s.bodyRect.top + 1.5f * d + stud, s.decorPaint);
        canvas.drawRect(s.bodyRect.right - 1.5f * d - stud, s.bodyRect.top + 1.5f * d, s.bodyRect.right - 1.5f * d, s.bodyRect.top + 1.5f * d + stud, s.decorPaint);
        canvas.drawRect(s.bodyRect.left + 1.5f * d, s.bodyRect.bottom - 1.5f * d - stud, s.bodyRect.left + 1.5f * d + stud, s.bodyRect.bottom - 1.5f * d, s.decorPaint);
        canvas.drawRect(s.bodyRect.right - 1.5f * d - stud, s.bodyRect.bottom - 1.5f * d - stud, s.bodyRect.right - 1.5f * d, s.bodyRect.bottom - 1.5f * d, s.decorPaint);
    }

    /**
     * Neon cyber HUD corner brackets & technical tick accents.
     */
    private static void drawCyberHudOrnament(Canvas canvas, RenderScratch s, NexusBubbleStyle style, boolean allowOverflow, int alpha, float d) {
        int neon = applyAlpha(style.glowEnabled ? style.glowColor : 0xFF00F5D4, alpha);
        s.decorStrokePaint.setColor(neon);
        s.decorStrokePaint.setStrokeWidth(1.8f * d);

        float t = s.bodyRect.top - 1f * d;
        float r = s.bodyRect.right + 1f * d;
        if (allowOverflow) {
            float len = Math.min(10f * d, Math.min(s.bodyRect.width(), s.bodyRect.height()) * 0.28f);
            float l = s.bodyRect.left - 1f * d;
            float b = s.bodyRect.bottom + 1f * d;

            // Top-left and bottom-right brackets sit outside the bubble.
            canvas.drawLine(l, t + len, l, t, s.decorStrokePaint);
            canvas.drawLine(l, t, l + len, t, s.decorStrokePaint);
            canvas.drawLine(r - len, b, r, b, s.decorStrokePaint);
            canvas.drawLine(r, b, r, b - len, s.decorStrokePaint);
        }

        // Top-right technical tick dashes
        s.decorPaint.setShader(null);
        s.decorPaint.setColor(neon);
        float tickY = t + 2f * d;
        canvas.drawRect(r - 12f * d, tickY, r - 8f * d, tickY + 1.8f * d, s.decorPaint);
        canvas.drawRect(r - 6f * d, tickY, r - 4f * d, tickY + 1.8f * d, s.decorPaint);
    }

    private static void drawTinySparkle(Canvas canvas, RenderScratch s, float cx, float cy, float r, int color, float d) {
        s.decorStrokePaint.setColor(color);
        s.decorStrokePaint.setStrokeWidth(1.1f * d);
        canvas.drawLine(cx - r, cy, cx + r, cy, s.decorStrokePaint);
        canvas.drawLine(cx, cy - r, cx, cy + r, s.decorStrokePaint);
    }

    @Nullable
    static Bitmap getCachedBitmap(@Nullable String assetName) {
        if (assetName == null || assetName.isEmpty()) {
            return null;
        }
        final int generation;
        synchronized (CACHE_LOCK) {
            Bitmap cached = BITMAP_CACHE.get(assetName);
            if (cached != null && !cached.isRecycled()) {
                return cached;
            }
            if (MISSING_ASSETS.contains(assetName)) {
                return null;
            }
            if (!IN_FLIGHT_LOADS.add(assetName)) {
                return null;
            }
            generation = cacheGeneration;
        }
        enqueueAssetDecode(assetName, generation);
        return null;
    }

    private static void enqueueAssetDecode(@NonNull String assetName, int generation) {
        Runnable task = () -> {
            Bitmap decoded = null;
            try {
                File file = NexusBubbleConfig.resolveAssetFile(assetName);
                if (file != null && file.isFile()) {
                    decoded = decodeBoundedBitmap(file, NexusBubbleConfig.MAX_ASSET_DIMENSION_PX);
                }
            } catch (Throwable ignored) {
                decoded = null;
            }
            boolean loaded = false;
            synchronized (CACHE_LOCK) {
                IN_FLIGHT_LOADS.remove(assetName);
                if (generation != cacheGeneration) {
                    if (decoded != null && !decoded.isRecycled()) {
                        decoded.recycle();
                    }
                    return;
                }
                if (decoded != null && !decoded.isRecycled()) {
                    MISSING_ASSETS.remove(assetName);
                    BITMAP_CACHE.put(assetName, decoded);
                    loaded = true;
                } else {
                    recordMissingAssetLocked(assetName);
                }
            }
            if (loaded) {
                notifyAssetLoaded();
            }
        };
        if (Utilities.globalQueue != null) {
            Utilities.globalQueue.postRunnable(task);
        } else {
            synchronized (CACHE_LOCK) {
                IN_FLIGHT_LOADS.remove(assetName);
            }
        }
    }

    private static void recordMissingAssetLocked(@NonNull String assetName) {
        MISSING_ASSETS.remove(assetName);
        while (MISSING_ASSETS.size() >= MAX_MISSING_ASSETS) {
            Iterator<String> it = MISSING_ASSETS.iterator();
            if (!it.hasNext()) {
                break;
            }
            it.next();
            it.remove();
        }
        MISSING_ASSETS.add(assetName);
    }

    private static void notifyAssetLoaded() {
        if (!NOTIFY_PENDING.compareAndSet(false, true)) {
            return;
        }
        try {
            AndroidUtilities.runOnUIThread(() -> {
                NOTIFY_PENDING.set(false);
                try {
                    NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.didSetNewTheme, false);
                } catch (Throwable ignored) {
                }
            });
        } catch (Throwable ignored) {
            NOTIFY_PENDING.set(false);
        }
    }

    @Nullable
    private static Bitmap decodeBoundedBitmap(@NonNull File file, int maxDim) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                return null;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = NexusBubbleConfig.calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxDim);
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap bmp = BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
            if (bmp == null) {
                return null;
            }
            if (bmp.getWidth() > maxDim || bmp.getHeight() > maxDim) {
                Bitmap scaled = NexusBubbleConfig.scaleDownIfNeeded(bmp, maxDim);
                if (scaled != bmp && !bmp.isRecycled()) {
                    bmp.recycle();
                }
                return scaled;
            }
            return bmp;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int applyAlpha(int argb, int alpha255) {
        int origA = Color.alpha(argb);
        int combinedA = Math.max(0, Math.min(255, Math.round((origA * alpha255) / 255f)));
        return ColorUtils.setAlphaComponent(argb, combinedA);
    }
}
