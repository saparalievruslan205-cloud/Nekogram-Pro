package tw.nekomimi.nekogram.nexus.avatarframe;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.telegram.messenger.AndroidUtilities;

import java.util.ArrayList;
import java.util.List;

/**
 * Interactive finger-drawing canvas placed directly over the circular avatar preview.
 * Supports brush color, brush width, true transparent eraser, Undo, Clear, and
 * 512x512 transparent PNG export aligned to {@link NexusAvatarFrameRenderer#DOODLE_CANVAS_RATIO}.
 */
public class NexusAvatarDoodleView extends View {

    public static final int EXPORT_SIZE_PX = 512;

    private static final class Stroke {
        final List<Float> xs = new ArrayList<>();
        final List<Float> ys = new ArrayList<>();
        final int color;
        final float widthRatio;
        final boolean eraser;

        Stroke(int color, float widthRatio, boolean eraser) {
            this.color = color;
            this.widthRatio = widthRatio;
            this.eraser = eraser;
        }
    }

    private final List<Stroke> strokes = new ArrayList<>();
    @Nullable
    private Stroke activeStroke;
    @Nullable
    private Bitmap baseBitmap;

    private int brushColor = 0xFF00E5FF;
    private float brushSizeDp = 6f;
    private boolean eraserMode = false;
    private boolean showGuideCircle = true;

    private final Paint drawPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint eraserPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint guidePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path scratchPath = new Path();
    private final RectF canvasRect = new RectF();

    @Nullable
    private Runnable onDoodleChangedListener;

    public NexusAvatarDoodleView(Context context) {
        super(context);
        // Software layer ensures PorterDuff.Mode.CLEAR erases to real transparency
        setLayerType(LAYER_TYPE_SOFTWARE, null);

        drawPaint.setStyle(Paint.Style.STROKE);
        drawPaint.setStrokeCap(Paint.Cap.ROUND);
        drawPaint.setStrokeJoin(Paint.Join.ROUND);

        eraserPaint.setStyle(Paint.Style.STROKE);
        eraserPaint.setStrokeCap(Paint.Cap.ROUND);
        eraserPaint.setStrokeJoin(Paint.Join.ROUND);
        eraserPaint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));

        guidePaint.setStyle(Paint.Style.STROKE);
        guidePaint.setColor(0x66FFFFFF);
        guidePaint.setStrokeWidth(AndroidUtilities.dpf2(1.2f));
        guidePaint.setPathEffect(new DashPathEffect(new float[]{AndroidUtilities.dpf2(5f), AndroidUtilities.dpf2(4f)}, 0f));
    }

    public void setBrushColor(int color) {
        this.brushColor = color;
    }

    public int getBrushColor() {
        return brushColor;
    }

    public void setBrushSizeDp(float dp) {
        this.brushSizeDp = Math.max(2f, Math.min(20f, dp));
    }

    public float getBrushSizeDp() {
        return brushSizeDp;
    }

    public void setEraserMode(boolean eraser) {
        this.eraserMode = eraser;
    }

    public boolean isEraserMode() {
        return eraserMode;
    }

    public void setShowGuideCircle(boolean show) {
        if (showGuideCircle != show) {
            showGuideCircle = show;
            invalidate();
        }
    }

    public void setBaseBitmap(@Nullable Bitmap bitmap) {
        this.baseBitmap = bitmap;
        invalidate();
        notifyChanged();
    }

    public void setOnDoodleChangedListener(@Nullable Runnable listener) {
        this.onDoodleChangedListener = listener;
    }

    public boolean canUndo() {
        return !strokes.isEmpty();
    }

    public boolean hasContent() {
        return !strokes.isEmpty() || (baseBitmap != null && !baseBitmap.isRecycled());
    }

    public void undo() {
        if (!strokes.isEmpty()) {
            strokes.remove(strokes.size() - 1);
            invalidate();
            notifyChanged();
        }
    }

    public void clear() {
        strokes.clear();
        activeStroke = null;
        baseBitmap = null;
        invalidate();
        notifyChanged();
    }

    /**
     * Exports the current doodle drawing to a transparent 512x512 ARGB_8888 bitmap,
     * or returns {@code null} if nothing is drawn.
     */
    @Nullable
    public Bitmap exportBitmap() {
        if (!hasContent()) {
            return null;
        }
        Bitmap out = Bitmap.createBitmap(EXPORT_SIZE_PX, EXPORT_SIZE_PX, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        RectF dst = new RectF(0, 0, EXPORT_SIZE_PX, EXPORT_SIZE_PX);
        renderStrokesToCanvas(c, dst);
        return out;
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        float side = Math.min(w, h);
        float left = (w - side) * 0.5f;
        float top = (h - side) * 0.5f;
        canvasRect.set(left, top, left + side, top + side);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled() || canvasRect.width() <= 0f) {
            return false;
        }
        float nx = (event.getX() - canvasRect.left) / canvasRect.width();
        float ny = (event.getY() - canvasRect.top) / canvasRect.height();

        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                float widthPx = AndroidUtilities.dpf2(brushSizeDp);
                float widthRatio = widthPx / Math.max(1f, canvasRect.width());
                activeStroke = new Stroke(brushColor, widthRatio, eraserMode);
                activeStroke.xs.add(nx);
                activeStroke.ys.add(ny);
                strokes.add(activeStroke);
                invalidate();
                return true;

            case MotionEvent.ACTION_MOVE:
                if (activeStroke != null) {
                    int last = activeStroke.xs.size() - 1;
                    if (last < 0 || Math.hypot(nx - activeStroke.xs.get(last), ny - activeStroke.ys.get(last)) >= 0.004f) {
                        activeStroke.xs.add(nx);
                        activeStroke.ys.add(ny);
                        invalidate();
                    }
                }
                return true;

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(false);
                }
                activeStroke = null;
                invalidate();
                notifyChanged();
                return true;
            default:
                return super.onTouchEvent(event);
        }
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        super.onDraw(canvas);
        if (canvasRect.width() <= 0f) {
            return;
        }
        renderStrokesToCanvas(canvas, canvasRect);

        if (showGuideCircle) {
            float cx = canvasRect.centerX();
            float cy = canvasRect.centerY();
            float avatarRadius = (canvasRect.width() * 0.5f) / NexusAvatarFrameRenderer.DOODLE_CANVAS_RATIO;
            canvas.drawCircle(cx, cy, avatarRadius, guidePaint);
        }
    }

    private void renderStrokesToCanvas(Canvas canvas, RectF bounds) {
        if (baseBitmap != null && !baseBitmap.isRecycled()) {
            canvas.drawBitmap(baseBitmap, null, bounds, bitmapPaint);
        }

        float w = bounds.width();
        float h = bounds.height();
        float left = bounds.left;
        float top = bounds.top;

        for (int i = 0; i < strokes.size(); i++) {
            Stroke stroke = strokes.get(i);
            int count = stroke.xs.size();
            if (count == 0) {
                continue;
            }
            Paint p = stroke.eraser ? eraserPaint : drawPaint;
            if (!stroke.eraser) {
                p.setColor(stroke.color);
            }
            float strokePx = Math.max(2f, stroke.widthRatio * w);
            p.setStrokeWidth(strokePx);

            if (count == 1) {
                float px = left + stroke.xs.get(0) * w;
                float py = top + stroke.ys.get(0) * h;
                if (stroke.eraser) {
                    canvas.drawPoint(px, py, p);
                } else {
                    p.setStyle(Paint.Style.FILL);
                    canvas.drawCircle(px, py, strokePx * 0.5f, p);
                    p.setStyle(Paint.Style.STROKE);
                }
                continue;
            }

            scratchPath.rewind();
            float prevX = left + stroke.xs.get(0) * w;
            float prevY = top + stroke.ys.get(0) * h;
            scratchPath.moveTo(prevX, prevY);
            for (int j = 1; j < count; j++) {
                float curX = left + stroke.xs.get(j) * w;
                float curY = top + stroke.ys.get(j) * h;
                float midX = (prevX + curX) * 0.5f;
                float midY = (prevY + curY) * 0.5f;
                scratchPath.quadTo(prevX, prevY, midX, midY);
                prevX = curX;
                prevY = curY;
            }
            scratchPath.lineTo(prevX, prevY);
            canvas.drawPath(scratchPath, p);
        }
    }

    private void notifyChanged() {
        if (onDoodleChangedListener != null) {
            onDoodleChangedListener.run();
        }
    }
}
