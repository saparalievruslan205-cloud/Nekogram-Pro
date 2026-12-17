package tw.nekomimi.nekogram.nexus.ui;

import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.AndroidUtilities.dpf2;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Build;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.telegram.messenger.Utilities;
import org.telegram.ui.ActionBar.Theme;

import java.lang.ref.WeakReference;
import java.util.ArrayList;

import tw.nekomimi.nekogram.nexus.NexusVisualConfig;

/**
 * Lightweight, non-interactive falling snowflakes overlay rendered inside
 * the chat message input island ({@code ChatInputViewsContainer}).
 * Styled after {@link org.telegram.ui.Components.SnowflakesEffect} and
 * tuned for the compact height and rounded clipping of the input panel.
 */
public final class InputSnowflakesOverlay {

    static final long FRAME_INTERVAL_MS = 16L; // ~60 FPS cap
    private static final long MAX_DELTA_MS = 66L;
    private static final long POWER_SAVE_CHECK_INTERVAL_MS = 2000L;
    private static final int TEXTURE_SIZE_DP = 10;
    private static final int MIN_PARTICLES = 8;
    private static final int MAX_PARTICLES = 16;
    private static final int DARK_SNOW_COLOR = 0xFFE8F4FF;
    private static final int LIGHT_SNOW_COLOR = 0xFF5FA8F5;
    private static final int DARK_DRIFT_FRONT_COLOR = 0xFFFFFFFF;
    private static final int DARK_DRIFT_BACK_COLOR = 0xFFDCEEFF;
    private static final int LIGHT_DRIFT_FRONT_COLOR = 0xFFFFFFFF;
    private static final int LIGHT_DRIFT_BACK_COLOR = 0xFFC7E0FA;
    private static final int LIGHT_DRIFT_RIM_COLOR = 0xFF9AC5F4;

    private static final class Particle {
        float x;
        float y;
        float speedY;
        float driftX;
        float swayAmp;
        float swayFreq;
        float swayPhase;
        float radius;
        float scale;
        float baseAlpha;
        int type;
    }

    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint driftBackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint driftFrontPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint driftRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path clipPath = new Path();
    private final Path backDriftPath = new Path();
    private final Path frontDriftPath = new Path();
    private final Path frontRimPath = new Path();
    private final RectF clipRectF = new RectF();
    private final Rect scheduledBounds = new Rect();
    private final ArrayList<Particle> particles = new ArrayList<>(MAX_PARTICLES);
    private final ArrayList<Particle> pool = new ArrayList<>(MAX_PARTICLES);

    @Nullable
    private WeakReference<View> hostRef;
    @Nullable
    private PowerManager cachedPowerManager;
    private boolean cachedPowerSaveMode;
    private long lastPowerSaveCheckMs;
    private boolean invalidateScheduled;

    @Nullable
    private Bitmap crystalBitmap;
    private int currentColor;
    private boolean currentDarkTheme;
    private long lastFrameTimeMs;
    private int lastBoundsWidth;
    private int lastBoundsHeight;
    private int driftCacheWidth;
    private int driftCacheHeight;

    private final View.OnAttachStateChangeListener attachStateListener = new View.OnAttachStateChangeListener() {
        @Override
        public void onViewAttachedToWindow(@NonNull View v) {
        }

        @Override
        public void onViewDetachedFromWindow(@NonNull View v) {
            pause();
        }
    };

    private final Runnable invalidateRunnable = () -> {
        invalidateScheduled = false;
        View host = hostRef != null ? hostRef.get() : null;
        if (host == null || !NexusVisualConfig.isInputPanelSnowflakesEnabled() || !isHostVisible(host)) {
            pause();
            return;
        }
        if (isPowerSaveMode(host, SystemClock.uptimeMillis())) {
            pauseAnimationOnly();
            host.invalidate(scheduledBounds.left, scheduledBounds.top, scheduledBounds.right, scheduledBounds.bottom);
            return;
        }
        host.invalidate(scheduledBounds.left, scheduledBounds.top, scheduledBounds.right, scheduledBounds.bottom);
    };

    public InputSnowflakesOverlay() {
        dotPaint.setStyle(Paint.Style.FILL);
        driftBackPaint.setStyle(Paint.Style.FILL);
        driftFrontPaint.setStyle(Paint.Style.FILL);
        driftRimPaint.setStyle(Paint.Style.STROKE);
        driftRimPaint.setStrokeCap(Paint.Cap.ROUND);
        driftRimPaint.setStrokeWidth(Math.max(1f, dpf2(0.85f)));
        updateColors();
    }

    public void updateColors() {
        final boolean dark = Theme.isCurrentThemeDark();
        final int targetColor = dark ? DARK_SNOW_COLOR : LIGHT_SNOW_COLOR;
        if (currentColor != targetColor || currentDarkTheme != dark) {
            currentColor = targetColor;
            currentDarkTheme = dark;
            dotPaint.setColor(targetColor);
            bitmapPaint.setColorFilter(new PorterDuffColorFilter(targetColor, PorterDuff.Mode.SRC_IN));
            driftBackPaint.setColor(dark ? DARK_DRIFT_BACK_COLOR : LIGHT_DRIFT_BACK_COLOR);
            driftFrontPaint.setColor(dark ? DARK_DRIFT_FRONT_COLOR : LIGHT_DRIFT_FRONT_COLOR);
            driftRimPaint.setColor(dark ? DARK_DRIFT_FRONT_COLOR : LIGHT_DRIFT_RIM_COLOR);
        }
    }

    public void pause() {
        lastPowerSaveCheckMs = 0L;
        pauseAnimationOnly();
    }

    public void onWindowVisibilityChanged(int visibility) {
        if (visibility != View.VISIBLE) {
            pause();
        }
    }

    public void onVisibilityChanged(int visibility) {
        if (visibility != View.VISIBLE) {
            pause();
        }
    }

    public void onDetachedFromWindow() {
        pause();
        detachHostListener();
    }

    private void pauseAnimationOnly() {
        lastFrameTimeMs = 0L;
        if (invalidateScheduled) {
            invalidateScheduled = false;
            View host = hostRef != null ? hostRef.get() : null;
            if (host != null) {
                host.removeCallbacks(invalidateRunnable);
            }
        }
        if (!particles.isEmpty()) {
            for (int i = 0; i < particles.size() && pool.size() < MAX_PARTICLES; i++) {
                pool.add(particles.get(i));
            }
            particles.clear();
        }
    }

    private void bindHost(@NonNull View host) {
        View current = hostRef != null ? hostRef.get() : null;
        if (current == host) {
            return;
        }
        detachHostListener();
        hostRef = new WeakReference<>(host);
        host.addOnAttachStateChangeListener(attachStateListener);
    }

    private void detachHostListener() {
        View current = hostRef != null ? hostRef.get() : null;
        if (current != null) {
            current.removeCallbacks(invalidateRunnable);
            current.removeOnAttachStateChangeListener(attachStateListener);
        }
        invalidateScheduled = false;
        hostRef = null;
    }

    private static boolean isHostVisible(@NonNull View host) {
        return host.isAttachedToWindow()
                && host.getVisibility() == View.VISIBLE
                && host.getWindowVisibility() == View.VISIBLE
                && host.isShown();
    }

    private boolean isPowerSaveMode(@NonNull View host, long nowMs) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) {
            return false;
        }
        if (lastPowerSaveCheckMs != 0L && (nowMs - lastPowerSaveCheckMs) < POWER_SAVE_CHECK_INTERVAL_MS) {
            return cachedPowerSaveMode;
        }
        lastPowerSaveCheckMs = nowMs;
        try {
            if (cachedPowerManager == null) {
                Context appCtx = host.getContext() != null ? host.getContext().getApplicationContext() : null;
                if (appCtx == null) {
                    appCtx = host.getContext();
                }
                if (appCtx != null) {
                    cachedPowerManager = (PowerManager) appCtx.getSystemService(Context.POWER_SERVICE);
                }
            }
            cachedPowerSaveMode = cachedPowerManager != null && cachedPowerManager.isPowerSaveMode();
        } catch (Throwable ignored) {
            cachedPowerSaveMode = false;
        }
        return cachedPowerSaveMode;
    }

    public void draw(@NonNull View host, @NonNull Canvas canvas, @Nullable Rect bounds, float cornerRadiusPx, float alphaFactor) {
        if (!NexusVisualConfig.isInputPanelSnowflakesEnabled()
                || !isHostVisible(host)
                || bounds == null
                || bounds.isEmpty()
                || alphaFactor <= 0.01f) {
            pause();
            return;
        }

        final int width = bounds.width();
        final int height = bounds.height();
        if (width <= dp(8) || height <= dp(8)) {
            pause();
            return;
        }

        bindHost(host);
        updateColors();

        final long nowMs = SystemClock.uptimeMillis();
        final float clampedAlphaFactor = Math.min(1f, Math.max(0f, alphaFactor));

        clipRectF.set(bounds);
        clipPath.rewind();
        clipPath.addRoundRect(clipRectF, cornerRadiusPx, cornerRadiusPx, Path.Direction.CW);

        if (isPowerSaveMode(host, nowMs)) {
            pauseAnimationOnly();
            canvas.save();
            canvas.clipPath(clipPath);
            canvas.translate(bounds.left, bounds.top);
            drawStaticSnowdrifts(canvas, width, height, clampedAlphaFactor);
            canvas.restore();
            return;
        }

        final boolean shouldAdvance;
        final float dtSec;
        if (lastFrameTimeMs == 0L) {
            shouldAdvance = true;
            dtSec = FRAME_INTERVAL_MS / 1000f;
            lastFrameTimeMs = nowMs;
        } else {
            long elapsedMs = nowMs - lastFrameTimeMs;
            if (elapsedMs >= FRAME_INTERVAL_MS) {
                shouldAdvance = true;
                long clampedMs = Math.min(MAX_DELTA_MS, elapsedMs);
                dtSec = clampedMs / 1000f;
                lastFrameTimeMs = nowMs;
            } else {
                shouldAdvance = false;
                dtSec = 0f;
            }
        }

        final int targetCount = Math.min(MAX_PARTICLES, Math.max(MIN_PARTICLES, width / dp(28)));
        final boolean boundsResized = Math.abs(width - lastBoundsWidth) > dp(24) || Math.abs(height - lastBoundsHeight) > dp(24);
        if (particles.isEmpty() || boundsResized) {
            seedInitialParticles(width, height, targetCount);
            lastBoundsWidth = width;
            lastBoundsHeight = height;
        } else if (shouldAdvance && particles.size() < targetCount && Utilities.random.nextFloat() > 0.65f) {
            particles.add(obtainParticle(width, height, false));
        }

        final float maxThemeAlpha = currentDarkTheme ? 0.68f : 0.52f;
        final float effectiveAlpha = clampedAlphaFactor * maxThemeAlpha;

        canvas.save();
        canvas.clipPath(clipPath);
        canvas.translate(bounds.left, bounds.top);

        drawStaticSnowdrifts(canvas, width, height, clampedAlphaFactor);

        final float pad = dp(4);
        for (int i = 0; i < particles.size(); i++) {
            Particle p = particles.get(i);
            if (shouldAdvance) {
                p.swayPhase += p.swayFreq * dtSec;
                p.y += p.speedY * dtSec;
                p.x += (p.driftX + (float) Math.sin(p.swayPhase) * p.swayAmp) * dtSec;

                if (p.y > height + pad) {
                    resetParticle(p, width, height, false);
                } else if (p.x < -pad) {
                    p.x = width + pad;
                } else if (p.x > width + pad) {
                    p.x = -pad;
                }
            }

            final float progress = height > 0 ? p.y / height : 0f;
            final float verticalFade;
            if (progress < 0.22f) {
                verticalFade = Math.max(0f, progress / 0.22f);
            } else if (progress > 0.74f) {
                verticalFade = Math.max(0f, (1f - progress) / 0.26f);
            } else {
                verticalFade = 1f;
            }

            final int drawAlpha = (int) (255f * p.baseAlpha * verticalFade * effectiveAlpha);
            if (drawAlpha <= 2) {
                continue;
            }

            if (p.type == 0) {
                dotPaint.setAlpha(drawAlpha);
                canvas.drawCircle(p.x, p.y, p.radius, dotPaint);
            } else {
                Bitmap bmp = getCrystalBitmap();
                if (bmp != null) {
                    bitmapPaint.setAlpha(drawAlpha);
                    final float halfW = bmp.getWidth() * 0.5f;
                    final float halfH = bmp.getHeight() * 0.5f;
                    canvas.save();
                    canvas.scale(p.scale, p.scale, p.x, p.y);
                    canvas.drawBitmap(bmp, p.x - halfW, p.y - halfH, bitmapPaint);
                    canvas.restore();
                }
            }
        }

        canvas.restore();
        scheduleNextFrame(host, bounds, nowMs);
    }

    private void scheduleNextFrame(@NonNull View host, @NonNull Rect bounds, long nowMs) {
        scheduledBounds.set(bounds);
        if (invalidateScheduled) {
            return;
        }
        long elapsed = lastFrameTimeMs > 0L ? Math.max(0L, nowMs - lastFrameTimeMs) : 0L;
        long delayMs = Math.max(1L, FRAME_INTERVAL_MS - elapsed);
        invalidateScheduled = true;
        host.postOnAnimationDelayed(invalidateRunnable, delayMs);
    }

    private void drawStaticSnowdrifts(@NonNull Canvas canvas, int width, int height, float alphaFactor) {
        if (width != driftCacheWidth || height != driftCacheHeight) {
            rebuildDriftPaths(width, height);
            driftCacheWidth = width;
            driftCacheHeight = height;
        }
        final int backAlpha = (int) (255f * alphaFactor * (currentDarkTheme ? 0.16f : 0.42f));
        final int frontAlpha = (int) (255f * alphaFactor * (currentDarkTheme ? 0.34f : 0.78f));
        final int rimAlpha = (int) (255f * alphaFactor * (currentDarkTheme ? 0.52f : 0.45f));

        if (backAlpha > 1) {
            driftBackPaint.setAlpha(backAlpha);
            canvas.drawPath(backDriftPath, driftBackPaint);
        }
        if (frontAlpha > 1) {
            driftFrontPaint.setAlpha(frontAlpha);
            canvas.drawPath(frontDriftPath, driftFrontPaint);
        }
        if (rimAlpha > 1) {
            driftRimPaint.setAlpha(rimAlpha);
            canvas.drawPath(frontRimPath, driftRimPaint);
        }
    }

    private void rebuildDriftPaths(int width, int height) {
        final float w = width;
        final float h = height;
        final float maxDrift = Math.min(dpf2(6.5f), h * 0.16f);
        final float baseBack = h - maxDrift * 0.62f;
        final float baseFront = h - maxDrift * 0.42f;

        backDriftPath.rewind();
        backDriftPath.moveTo(0f, h);
        backDriftPath.lineTo(0f, baseBack - maxDrift * 0.18f);
        backDriftPath.cubicTo(
                w * 0.14f, baseBack - maxDrift * 0.48f,
                w * 0.28f, baseBack + maxDrift * 0.22f,
                w * 0.44f, baseBack - maxDrift * 0.26f
        );
        backDriftPath.cubicTo(
                w * 0.60f, baseBack - maxDrift * 0.62f,
                w * 0.78f, baseBack + maxDrift * 0.18f,
                w, baseBack - maxDrift * 0.30f
        );
        backDriftPath.lineTo(w, h);
        backDriftPath.close();

        frontDriftPath.rewind();
        frontDriftPath.moveTo(0f, h);
        frontDriftPath.lineTo(0f, baseFront + maxDrift * 0.05f);
        frontDriftPath.cubicTo(
                w * 0.18f, baseFront - maxDrift * 0.42f,
                w * 0.34f, baseFront + maxDrift * 0.26f,
                w * 0.52f, baseFront - maxDrift * 0.18f
        );
        frontDriftPath.cubicTo(
                w * 0.70f, baseFront - maxDrift * 0.56f,
                w * 0.86f, baseFront + maxDrift * 0.14f,
                w, baseFront - maxDrift * 0.12f
        );
        frontDriftPath.lineTo(w, h);
        frontDriftPath.close();

        frontRimPath.rewind();
        frontRimPath.moveTo(0f, baseFront + maxDrift * 0.05f);
        frontRimPath.cubicTo(
                w * 0.18f, baseFront - maxDrift * 0.42f,
                w * 0.34f, baseFront + maxDrift * 0.26f,
                w * 0.52f, baseFront - maxDrift * 0.18f
        );
        frontRimPath.cubicTo(
                w * 0.70f, baseFront - maxDrift * 0.56f,
                w * 0.86f, baseFront + maxDrift * 0.14f,
                w, baseFront - maxDrift * 0.12f
        );
    }

    private void seedInitialParticles(int width, int height, int count) {
        for (int i = 0; i < particles.size() && pool.size() < MAX_PARTICLES; i++) {
            pool.add(particles.get(i));
        }
        particles.clear();
        for (int i = 0; i < count; i++) {
            particles.add(obtainParticle(width, height, true));
        }
    }

    private Particle obtainParticle(int width, int height, boolean randomY) {
        Particle p = pool.isEmpty() ? new Particle() : pool.remove(pool.size() - 1);
        resetParticle(p, width, height, randomY);
        return p;
    }

    private void resetParticle(Particle p, int width, int height, boolean randomY) {
        p.x = Utilities.random.nextFloat() * width;
        p.y = randomY ? Utilities.random.nextFloat() * height : -dpf2(2f + Utilities.random.nextFloat() * 4f);
        p.speedY = dpf2(12f + Utilities.random.nextFloat() * 14f);
        p.driftX = dpf2((Utilities.random.nextFloat() - 0.5f) * 8f);
        p.swayAmp = dpf2(3f + Utilities.random.nextFloat() * 5f);
        p.swayFreq = 1.4f + Utilities.random.nextFloat() * 1.8f;
        p.swayPhase = Utilities.random.nextFloat() * 6.283185f;
        p.type = Utilities.random.nextFloat() < 0.58f ? 0 : 1;
        p.radius = dpf2(1.0f + Utilities.random.nextFloat() * 1.15f);
        p.scale = 0.55f + Utilities.random.nextFloat() * 0.55f;
        p.baseAlpha = 0.55f + Utilities.random.nextFloat() * 0.45f;
    }

    @Nullable
    private Bitmap getCrystalBitmap() {
        if (crystalBitmap != null && !crystalBitmap.isRecycled()) {
            return crystalBitmap;
        }
        final int size = Math.max(8, dp(TEXTURE_SIZE_DP));
        final Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        final Canvas c = new Canvas(bmp);
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0xFFFFFFFF);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeWidth(Math.max(1f, dpf2(0.7f)));

        final float cx = size * 0.5f;
        final float cy = size * 0.5f;
        final float arm = size * 0.36f;
        final float branchLen = arm * 0.36f;
        final float branchOrigin = arm * 0.58f;

        for (int i = 0; i < 6; i++) {
            double rad = Math.toRadians(i * 60.0);
            float cos = (float) Math.cos(rad);
            float sin = (float) Math.sin(rad);
            c.drawLine(cx, cy, cx + cos * arm, cy + sin * arm, p);

            float bx = cx + cos * branchOrigin;
            float by = cy + sin * branchOrigin;
            double leftRad = rad + Math.toRadians(45.0);
            double rightRad = rad - Math.toRadians(45.0);
            c.drawLine(bx, by, bx + (float) Math.cos(leftRad) * branchLen, by + (float) Math.sin(leftRad) * branchLen, p);
            c.drawLine(bx, by, bx + (float) Math.cos(rightRad) * branchLen, by + (float) Math.sin(rightRad) * branchLen, p);
        }

        crystalBitmap = bmp;
        return crystalBitmap;
    }
}
