package tw.nekomimi.nekogram.nexus.bubbles;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.view.MotionEvent;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.telegram.messenger.AndroidUtilities;

import java.util.ArrayList;
import java.util.List;

/**
 * Interactive finger-drawing canvas overlay for painting transparent doodles onto a bubble.
 * Supports brush color, brush width, eraser, undo, clear, and bounded PNG bitmap export.
 */
public class NexusDoodleCanvasView extends View {

    private static final class Stroke {
        final Path path = new Path();
        final int color;
        final float widthPx;
        final boolean eraser;

        Stroke(int color, float widthPx, boolean eraser) {
            this.color = color;
            this.widthPx = widthPx;
            this.eraser = eraser;
        }
    }

    private final List<Stroke> strokes = new ArrayList<>();
    @Nullable
    private Stroke currentStroke;
    private float lastX;
    private float lastY;

    private int brushColor = 0xFFFFFFFF;
    private float brushWidthDp = 5f;
    private boolean eraserMode = false;

    @Nullable
    private NexusBubbleStyle previewStyle;
    private boolean previewIsOut = true;
    private int previewFallbackColor = 0xFF4A78D0;

    @Nullable
    private Bitmap layerBitmap;
    @Nullable
    private Canvas layerCanvas;
    private boolean layerDirty = true;

    private final Rect bubbleBounds = new Rect();
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint eraserPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint guideBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint layerDrawPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);

    public NexusDoodleCanvasView(@NonNull Context context) {
        super(context);
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);

        eraserPaint.setStyle(Paint.Style.STROKE);
        eraserPaint.setStrokeCap(Paint.Cap.ROUND);
        eraserPaint.setStrokeJoin(Paint.Join.ROUND);
        eraserPaint.setColor(Color.TRANSPARENT);
        eraserPaint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));

        guideBorderPaint.setStyle(Paint.Style.STROKE);
        guideBorderPaint.setStrokeWidth(AndroidUtilities.dp(1));
        guideBorderPaint.setColor(0x44FFFFFF);
    }

    public void setPreviewStyle(@Nullable NexusBubbleStyle style, boolean isOut, int fallbackColor) {
        if (style != null) {
            NexusBubbleStyle copy = style.copy();
            copy.customDoodlePath = null;
            this.previewStyle = copy;
        } else {
            this.previewStyle = null;
        }
        this.previewIsOut = isOut;
        this.previewFallbackColor = fallbackColor;
        invalidate();
    }

    public void setBrushColor(int color) {
        this.brushColor = color;
        this.eraserMode = false;
    }

    public int getBrushColor() {
        return brushColor;
    }

    public void setBrushWidthDp(float dp) {
        this.brushWidthDp = Math.max(2f, Math.min(18f, dp));
    }

    public float getBrushWidthDp() {
        return brushWidthDp;
    }

    public void setEraserMode(boolean eraser) {
        this.eraserMode = eraser;
    }

    public boolean isEraserMode() {
        return eraserMode;
    }

    public boolean canUndo() {
        return !strokes.isEmpty();
    }

    public void undo() {
        if (!strokes.isEmpty()) {
            strokes.remove(strokes.size() - 1);
            layerDirty = true;
            invalidate();
        }
    }

    public void clearAll() {
        if (!strokes.isEmpty()) {
            strokes.clear();
            layerDirty = true;
            invalidate();
        }
    }

    public boolean hasStrokes() {
        return !strokes.isEmpty();
    }

    /**
     * Exports the drawn doodle cropped to the bubble area as a transparent Bitmap (<= 512x512).
     */
    @Nullable
    public Bitmap exportDoodleBitmap() {
        if (strokes.isEmpty() || bubbleBounds.width() <= 0 || bubbleBounds.height() <= 0) {
            return null;
        }
        ensureLayerRendered();
        if (layerBitmap == null) {
            return null;
        }
        int left = Math.max(0, bubbleBounds.left);
        int top = Math.max(0, bubbleBounds.top);
        int width = Math.min(layerBitmap.getWidth() - left, bubbleBounds.width());
        int height = Math.min(layerBitmap.getHeight() - top, bubbleBounds.height());
        if (width <= 0 || height <= 0) {
            return null;
        }
        Bitmap cropped = Bitmap.createBitmap(layerBitmap, left, top, width, height);
        Bitmap scaled = NexusBubbleConfig.scaleDownIfNeeded(cropped, NexusBubbleConfig.MAX_ASSET_DIMENSION_PX);
        if (scaled != cropped && !cropped.isRecycled()) {
            cropped.recycle();
        }
        return scaled;
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        int padX = AndroidUtilities.dp(18);
        int padY = AndroidUtilities.dp(22);
        bubbleBounds.set(padX, padY, Math.max(padX + 10, w - padX), Math.max(padY + 10, h - padY));
        recycleLayer();
        if (w > 0 && h > 0) {
            layerBitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            layerCanvas = new Canvas(layerBitmap);
            layerDirty = true;
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        recycleLayer();
    }

    private void recycleLayer() {
        if (layerBitmap != null && !layerBitmap.isRecycled()) {
            layerBitmap.recycle();
        }
        layerBitmap = null;
        layerCanvas = null;
    }

    private void ensureLayerRendered() {
        if (!layerDirty || layerCanvas == null || layerBitmap == null) {
            return;
        }
        layerBitmap.eraseColor(Color.TRANSPARENT);
        for (int i = 0; i < strokes.size(); i++) {
            Stroke st = strokes.get(i);
            if (st.eraser) {
                eraserPaint.setStrokeWidth(st.widthPx);
                layerCanvas.drawPath(st.path, eraserPaint);
            } else {
                strokePaint.setColor(st.color);
                strokePaint.setStrokeWidth(st.widthPx);
                layerCanvas.drawPath(st.path, strokePaint);
            }
        }
        layerDirty = false;
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        super.onDraw(canvas);
        if (bubbleBounds.width() <= 0 || bubbleBounds.height() <= 0) {
            return;
        }
        // Background preview of the bubble so user sees placement
        if (previewStyle != null) {
            NexusBubbleRenderer.drawBubble(
                    canvas,
                    bubbleBounds,
                    previewIsOut,
                    false,
                    false,
                    false,
                    false,
                    false,
                    255,
                    previewFallbackColor,
                    null,
                    null,
                    null,
                    0,
                    previewStyle
            );
        } else {
            canvas.drawRect(bubbleBounds, guideBorderPaint);
        }

        ensureLayerRendered();
        if (layerBitmap != null && !layerBitmap.isRecycled()) {
            canvas.drawBitmap(layerBitmap, 0f, 0f, layerDrawPaint);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        float x = event.getX();
        float y = event.getY();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                getParent().requestDisallowInterceptTouchEvent(true);
                float widthPx = brushWidthDp * Math.max(1f, AndroidUtilities.density);
                currentStroke = new Stroke(brushColor, widthPx, eraserMode);
                currentStroke.path.moveTo(x, y);
                currentStroke.path.lineTo(x + 0.1f, y + 0.1f);
                strokes.add(currentStroke);
                lastX = x;
                lastY = y;
                layerDirty = true;
                invalidate();
                return true;

            case MotionEvent.ACTION_MOVE:
                if (currentStroke != null) {
                    float midX = (lastX + x) * 0.5f;
                    float midY = (lastY + y) * 0.5f;
                    currentStroke.path.quadTo(lastX, lastY, midX, midY);
                    lastX = x;
                    lastY = y;
                    layerDirty = true;
                    invalidate();
                }
                return true;

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (currentStroke != null) {
                    currentStroke.path.lineTo(x, y);
                    currentStroke = null;
                    layerDirty = true;
                    invalidate();
                }
                return true;

            default:
                return super.onTouchEvent(event);
        }
    }
}
