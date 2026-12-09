package tw.nekomimi.nekogram.helpers;

import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.Nullable;

import org.telegram.messenger.ImageReceiver;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.Cells.ContextLinkCell;
import org.telegram.ui.Cells.StickerEmojiCell;
import org.telegram.ui.Components.AnimatedFileDrawable;
import org.telegram.ui.Components.BackupImageView;
import org.telegram.ui.Components.RLottieDrawable;

/**
 * Determines whether a sticker or GIF cell has a fully loaded (non-blurred) preview image,
 * and tracks short-lived tap state across delegate boundaries that do not pass the tapped view.
 */
public final class MediaPreviewState {

    public static final long TAP_FRESHNESS_MS = 1000L;

    private static long lastStickerTapDocId;
    private static boolean lastStickerTapPreviewReady;
    private static long lastStickerTapElapsedMs;

    private static String lastGifTapKey;
    private static boolean lastGifTapPreviewReady;
    private static long lastGifTapElapsedMs;

    private MediaPreviewState() {
    }

    /**
     * Returns {@code true} only when the receiver has a decoded primary image or animation frame,
     * never for blurred thumbnails or SVG placeholders.
     */
    public static boolean isPreviewReady(@Nullable ImageReceiver receiver) {
        if (receiver == null) {
            return false;
        }
        return isDrawableReady(receiver.getMediaDrawable()) || isDrawableReady(receiver.getImageDrawable());
    }

    static boolean isDrawableReady(@Nullable Drawable drawable) {
        if (drawable == null) {
            return false;
        }
        if (drawable instanceof RLottieDrawable) {
            return ((RLottieDrawable) drawable).hasBitmap();
        }
        if (drawable instanceof AnimatedFileDrawable) {
            return ((AnimatedFileDrawable) drawable).hasBitmap();
        }
        if (drawable instanceof BitmapDrawable) {
            Bitmap bitmap = ((BitmapDrawable) drawable).getBitmap();
            return bitmap != null && !bitmap.isRecycled();
        }
        return true;
    }

    /**
     * Extracts the primary {@link ImageReceiver} from known sticker/GIF cell views and checks
     * whether its preview is ready.
     */
    public static boolean isViewPreviewReady(@Nullable View view) {
        if (view == null) {
            return false;
        }
        if (view instanceof StickerEmojiCell) {
            return isPreviewReady(((StickerEmojiCell) view).getImageView());
        }
        if (view instanceof ContextLinkCell) {
            return isPreviewReady(((ContextLinkCell) view).getPhotoImage());
        }
        if (view instanceof BackupImageView) {
            return isPreviewReady(((BackupImageView) view).getImageReceiver());
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0, count = group.getChildCount(); i < count; i++) {
                View child = group.getChildAt(i);
                if (child instanceof BackupImageView) {
                    return isPreviewReady(((BackupImageView) child).getImageReceiver());
                }
            }
        }
        return false;
    }

    public static void recordStickerTap(@Nullable TLRPC.Document document, boolean previewReady) {
        recordStickerTap(document, previewReady, SystemClock.elapsedRealtime());
    }

    static void recordStickerTap(@Nullable TLRPC.Document document, boolean previewReady, long elapsedMs) {
        if (document == null || document.id == 0) {
            return;
        }
        lastStickerTapDocId = document.id;
        lastStickerTapPreviewReady = previewReady;
        lastStickerTapElapsedMs = elapsedMs;
    }

    @Nullable
    public static Boolean consumeStickerTap(@Nullable TLRPC.Document document) {
        return consumeStickerTap(document, SystemClock.elapsedRealtime());
    }

    @Nullable
    static Boolean consumeStickerTap(@Nullable TLRPC.Document document, long nowElapsedMs) {
        if (document == null || document.id == 0 || lastStickerTapDocId == 0) {
            return null;
        }
        long ageMs = nowElapsedMs - lastStickerTapElapsedMs;
        if (document.id == lastStickerTapDocId && ageMs >= 0 && ageMs <= TAP_FRESHNESS_MS) {
            boolean result = lastStickerTapPreviewReady;
            clearStickerTap();
            return result;
        }
        if (ageMs < 0 || ageMs > TAP_FRESHNESS_MS) {
            clearStickerTap();
        }
        return null;
    }

    public static void recordGifTap(@Nullable Object gif, boolean previewReady) {
        recordGifTap(gif, previewReady, SystemClock.elapsedRealtime());
    }

    static void recordGifTap(@Nullable Object gif, boolean previewReady, long elapsedMs) {
        String key = resolveGifKey(gif);
        if (key == null) {
            return;
        }
        lastGifTapKey = key;
        lastGifTapPreviewReady = previewReady;
        lastGifTapElapsedMs = elapsedMs;
    }

    @Nullable
    public static Boolean consumeGifTap(@Nullable Object gif) {
        return consumeGifTap(gif, SystemClock.elapsedRealtime());
    }

    @Nullable
    static Boolean consumeGifTap(@Nullable Object gif, long nowElapsedMs) {
        String key = resolveGifKey(gif);
        if (key == null || lastGifTapKey == null) {
            return null;
        }
        long ageMs = nowElapsedMs - lastGifTapElapsedMs;
        if (key.equals(lastGifTapKey) && ageMs >= 0 && ageMs <= TAP_FRESHNESS_MS) {
            boolean result = lastGifTapPreviewReady;
            clearGifTap();
            return result;
        }
        if (ageMs < 0 || ageMs > TAP_FRESHNESS_MS) {
            clearGifTap();
        }
        return null;
    }

    @Nullable
    private static String resolveGifKey(@Nullable Object gif) {
        if (gif instanceof TLRPC.Document) {
            long id = ((TLRPC.Document) gif).id;
            return id != 0 ? "doc:" + id : null;
        }
        if (gif instanceof TLRPC.BotInlineResult) {
            TLRPC.BotInlineResult result = (TLRPC.BotInlineResult) gif;
            if (result.document != null && result.document.id != 0) {
                return "doc:" + result.document.id;
            }
            if (result.id != null && !result.id.isEmpty()) {
                return "inline:" + result.id;
            }
        }
        return null;
    }

    private static void clearStickerTap() {
        lastStickerTapDocId = 0;
        lastStickerTapPreviewReady = false;
        lastStickerTapElapsedMs = 0;
    }

    private static void clearGifTap() {
        lastGifTapKey = null;
        lastGifTapPreviewReady = false;
        lastGifTapElapsedMs = 0;
    }

    public static void clearForTesting() {
        clearStickerTap();
        clearGifTap();
    }
}
