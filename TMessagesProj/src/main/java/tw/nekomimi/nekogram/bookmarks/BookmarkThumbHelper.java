package tw.nekomimi.nekogram.bookmarks;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.text.TextUtils;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.telegram.messenger.FileLoader;
import org.telegram.messenger.ImageLocation;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.R;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.Components.BackupImageView;

import java.util.ArrayList;
import java.util.Locale;

/**
 * Thumbnail resolution, formatting, and accessibility helpers for redesigned personal bookmarks.
 */
public final class BookmarkThumbHelper {

    public static final String FILTER_THUMB = "160_160";
    public static final String FILTER_THUMB_BLUR = "160_160_b2";
    public static final String FILTER_BAR_THUMB = "80_80";
    public static final String FILTER_BAR_THUMB_BLUR = "80_80_b2";
    public static final String FILTER_STRIPPED = "b";

    private BookmarkThumbHelper() {
    }

    @Nullable
    public static TLRPC.TL_photoStrippedSize decodeStrippedSize(@NonNull LocalBookmarkEntry entry) {
        byte[] bytes = entry.decodeStrippedThumbBytes();
        if (bytes == null || bytes.length == 0) {
            return null;
        }
        TLRPC.TL_photoStrippedSize size = new TLRPC.TL_photoStrippedSize();
        size.type = "i";
        size.bytes = bytes;
        return size;
    }

    public static void bindThumbnail(
            @NonNull BackupImageView imageView,
            @NonNull LocalBookmarkEntry entry,
            @Nullable MessageObject messageObject,
            @Nullable TLRPC.TL_photoStrippedSize strippedSize,
            @Nullable Drawable placeholder,
            boolean compactBar
    ) {
        boolean blur = entry.hasSpoiler || entry.isSelfDestruct
                || (messageObject != null && messageObject.hasMediaSpoilers());
        String filter = compactBar
                ? (blur ? FILTER_BAR_THUMB_BLUR : FILTER_BAR_THUMB)
                : (blur ? FILTER_THUMB_BLUR : FILTER_THUMB);

        ImageLocation thumbLoc = strippedSize != null
                ? ImageLocation.getForPhoto(strippedSize, null)
                : null;
        String thumbFilter = thumbLoc != null ? FILTER_STRIPPED : null;

        ImageLocation mainLoc = null;
        Object parentObj = messageObject != null ? messageObject : entry;

        if (messageObject != null && messageObject.messageOwner != null && !entry.isSelfDestruct) {
            mainLoc = resolveMainLocation(messageObject, compactBar ? dp(40) : dp(160));
            if (thumbLoc == null) {
                TLRPC.PhotoSize msgStripped = findStrippedPhotoSize(messageObject);
                if (msgStripped != null) {
                    thumbLoc = ImageLocation.getForPhoto(msgStripped, null);
                    thumbFilter = FILTER_STRIPPED;
                }
            }
        }

        if (mainLoc != null) {
            imageView.setImage(mainLoc, filter, thumbLoc, thumbFilter, placeholder, null, 0, 1, parentObj);
        } else if (thumbLoc != null) {
            imageView.setImage(thumbLoc, FILTER_STRIPPED, placeholder, parentObj);
        } else {
            imageView.setImageDrawable(placeholder);
        }
    }

    @Nullable
    private static ImageLocation resolveMainLocation(@NonNull MessageObject messageObject, int targetSizePx) {
        TLRPC.Message owner = messageObject.messageOwner;
        if (owner == null || owner.media == null) {
            return null;
        }
        // Photo message
        if (owner.media instanceof TLRPC.TL_messageMediaPhoto && owner.media.photo != null) {
            TLRPC.PhotoSize size = FileLoader.getClosestPhotoSizeWithSize(owner.media.photo.sizes, targetSizePx);
            if (size != null && !(size instanceof TLRPC.TL_photoStrippedSize)) {
                return ImageLocation.getForObject(size, owner.media.photo);
            }
        }
        // Document (video, gif, round video, sticker, image document)
        TLRPC.Document doc = messageObject.getDocument();
        if (doc != null && doc.thumbs != null && !doc.thumbs.isEmpty()) {
            TLRPC.PhotoSize size = FileLoader.getClosestPhotoSizeWithSize(doc.thumbs, targetSizePx);
            if (size != null && !(size instanceof TLRPC.TL_photoStrippedSize)) {
                return ImageLocation.getForObject(size, doc);
            }
        }
        // WebPage preview photo
        if (owner.media instanceof TLRPC.TL_messageMediaWebPage
                && owner.media.webpage != null
                && owner.media.webpage.photo != null) {
            TLRPC.PhotoSize size = FileLoader.getClosestPhotoSizeWithSize(owner.media.webpage.photo.sizes, targetSizePx);
            if (size != null && !(size instanceof TLRPC.TL_photoStrippedSize)) {
                return ImageLocation.getForObject(size, owner.media.webpage.photo);
            }
        }
        // Fallback to messageObject.photoThumbs
        if (messageObject.photoThumbs != null && !messageObject.photoThumbs.isEmpty() && messageObject.photoThumbsObject != null) {
            TLRPC.PhotoSize size = FileLoader.getClosestPhotoSizeWithSize(messageObject.photoThumbs, targetSizePx);
            if (size != null && !(size instanceof TLRPC.TL_photoStrippedSize)) {
                return ImageLocation.getForObject(size, messageObject.photoThumbsObject);
            }
        }
        return null;
    }

    @Nullable
    private static TLRPC.PhotoSize findStrippedPhotoSize(@NonNull MessageObject messageObject) {
        TLRPC.PhotoSize s = findStrippedInList(messageObject.photoThumbs);
        if (s != null) {
            return s;
        }
        TLRPC.Message owner = messageObject.messageOwner;
        if (owner != null && owner.media != null) {
            if (owner.media.photo != null) {
                s = findStrippedInList(owner.media.photo.sizes);
                if (s != null) {
                    return s;
                }
            }
            TLRPC.Document doc = messageObject.getDocument();
            if (doc != null) {
                s = findStrippedInList(doc.thumbs);
                if (s != null) {
                    return s;
                }
            }
            if (owner.media instanceof TLRPC.TL_messageMediaWebPage
                    && owner.media.webpage != null
                    && owner.media.webpage.photo != null) {
                return findStrippedInList(owner.media.webpage.photo.sizes);
            }
        }
        return null;
    }

    @Nullable
    private static TLRPC.PhotoSize findStrippedInList(@Nullable ArrayList<TLRPC.PhotoSize> sizes) {
        if (sizes == null) {
            return null;
        }
        for (int i = 0; i < sizes.size(); i++) {
            TLRPC.PhotoSize size = sizes.get(i);
            if (size instanceof TLRPC.TL_photoStrippedSize && size.bytes != null && size.bytes.length > 0) {
                return size;
            }
        }
        return null;
    }

    public static boolean hasLinkPreviewPhoto(@NonNull LocalBookmarkEntry entry, @Nullable MessageObject msg) {
        if (entry.contentType != LocalBookmarkEntry.ContentType.LINK) {
            return false;
        }
        if (!entry.strippedThumb.isEmpty()) {
            return true;
        }
        if (msg != null && msg.messageOwner != null
                && msg.messageOwner.media instanceof TLRPC.TL_messageMediaWebPage
                && msg.messageOwner.media.webpage != null
                && msg.messageOwner.media.webpage.photo != null) {
            return true;
        }
        return false;
    }

    @NonNull
    public static String formatDuration(int durationSec) {
        if (durationSec <= 0) {
            return "";
        }
        int hours = durationSec / 3600;
        int minutes = (durationSec % 3600) / 60;
        int seconds = durationSec % 60;
        if (hours > 0) {
            return String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds);
        }
        return String.format(Locale.US, "%d:%02d", minutes, seconds);
    }

    @NonNull
    public static String formatRelativeDate(int messageDateSec) {
        if (messageDateSec <= 0) {
            return "";
        }
        return LocaleController.formatDateAudio(messageDateSec, false);
    }

    @NonNull
    public static String extractDomain(@Nullable MessageObject msg, @NonNull LocalBookmarkEntry entry) {
        String candidate = null;
        if (msg != null && msg.messageOwner != null
                && msg.messageOwner.media instanceof TLRPC.TL_messageMediaWebPage
                && msg.messageOwner.media.webpage != null) {
            TLRPC.WebPage wp = msg.messageOwner.media.webpage;
            if (!TextUtils.isEmpty(wp.site_name)) {
                return wp.site_name;
            }
            candidate = !TextUtils.isEmpty(wp.url) ? wp.url : wp.display_url;
        }
        if (TextUtils.isEmpty(candidate)) {
            candidate = entry.previewText;
        }
        if (TextUtils.isEmpty(candidate)) {
            return "";
        }
        String trimmed = candidate.trim();
        int httpIdx = trimmed.indexOf("http://");
        int httpsIdx = trimmed.indexOf("https://");
        int start = httpsIdx >= 0 ? httpsIdx : httpIdx;
        if (start >= 0) {
            int end = start;
            while (end < trimmed.length() && !Character.isWhitespace(trimmed.charAt(end))) {
                end++;
            }
            String url = trimmed.substring(start, end);
            try {
                String host = Uri.parse(url).getHost();
                if (!TextUtils.isEmpty(host)) {
                    return host.startsWith("www.") ? host.substring(4) : host;
                }
            } catch (Exception ignored) {
            }
        }
        return "";
    }

    public static int colorForExtension(@Nullable String ext) {
        if (ext == null || ext.isEmpty()) {
            return 0xFF4E8EE9;
        }
        switch (ext.toLowerCase(Locale.ROOT)) {
            case "pdf":
            case "ppt":
            case "pptx":
                return 0xFFE05353;
            case "xls":
            case "xlsx":
            case "csv":
            case "apk":
                return 0xFF42A85F;
            case "zip":
            case "rar":
            case "7z":
            case "tar":
            case "gz":
                return 0xFFE59736;
            case "mp3":
            case "flac":
            case "wav":
            case "ogg":
            case "m4a":
                return 0xFF9C5DE0;
            case "doc":
            case "docx":
            case "txt":
            case "rtf":
            default:
                return 0xFF4E8EE9;
        }
    }

    @NonNull
    public static String buildMediaContentDescription(@NonNull LocalBookmarkEntry entry) {
        StringBuilder sb = new StringBuilder();
        sb.append(kindLabel(entry));
        if (entry.durationSec > 0) {
            int min = entry.durationSec / 60;
            int sec = entry.durationSec % 60;
            sb.append(", ");
            if (min > 0) {
                sb.append(LocaleController.formatString(R.string.ProBookmarkA11yMinutesSeconds, min, sec));
            } else {
                sb.append(LocaleController.formatString(R.string.ProBookmarkA11ySeconds, sec));
            }
        }
        if (!entry.senderName.isEmpty()) {
            sb.append(", ");
            sb.append(LocaleController.formatString(R.string.ProBookmarkA11yFrom, entry.senderName));
        }
        return sb.toString();
    }

    @NonNull
    public static String kindLabel(@NonNull LocalBookmarkEntry entry) {
        switch (entry.mediaKind) {
            case LocalBookmarkEntry.KIND_PHOTO:
                return LocaleController.getString(R.string.ProBookmarkKindPhoto);
            case LocalBookmarkEntry.KIND_VIDEO:
                return LocaleController.getString(R.string.ProBookmarkKindVideo);
            case LocalBookmarkEntry.KIND_GIF:
                return LocaleController.getString(R.string.ProBookmarkKindGif);
            case LocalBookmarkEntry.KIND_ROUND:
                return LocaleController.getString(R.string.ProBookmarkKindRound);
            case LocalBookmarkEntry.KIND_VOICE:
                return LocaleController.getString(R.string.ProBookmarkKindVoice);
            case LocalBookmarkEntry.KIND_MUSIC:
                return LocaleController.getString(R.string.ProBookmarkKindMusic);
            case LocalBookmarkEntry.KIND_STICKER:
                return LocaleController.getString(R.string.ProBookmarkKindSticker);
            default:
                return LocalBookmarksSheet.labelForType(entry.contentType);
        }
    }
}
