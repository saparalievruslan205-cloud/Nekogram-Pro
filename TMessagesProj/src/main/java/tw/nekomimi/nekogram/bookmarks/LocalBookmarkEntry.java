package tw.nekomimi.nekogram.bookmarks;

import android.text.TextUtils;
import android.util.Base64;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONException;
import org.json.JSONObject;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.MessageObject;
import org.telegram.tgnet.TLRPC;

import java.util.ArrayList;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Immutable representation of a local, private per-chat message bookmark.
 */
public final class LocalBookmarkEntry {

    public static final int MAX_PREVIEW_LENGTH = 240;
    public static final int MAX_SENDER_LENGTH = 80;
    public static final int MAX_NOTE_LENGTH = 200;
    public static final int MAX_FILE_NAME_LENGTH = 120;
    public static final int MAX_MIME_EXT_LENGTH = 12;
    public static final int MAX_STRIPPED_THUMB_BYTES = 2048;

    public static final String KIND_PHOTO = "photo";
    public static final String KIND_VIDEO = "video";
    public static final String KIND_GIF = "gif";
    public static final String KIND_ROUND = "round";
    public static final String KIND_VOICE = "voice";
    public static final String KIND_MUSIC = "music";
    public static final String KIND_FILE = "file";
    public static final String KIND_LINK = "link";
    public static final String KIND_STICKER = "sticker";

    private static final Pattern WHITESPACE_PATTERN = Pattern.compile("\\s+");
    private static final Pattern URL_PATTERN = Pattern.compile("(?i)(https?://\\S+|www\\.\\S+)");

    public enum ContentType {
        TEXT,
        MEDIA,
        FILE,
        LINK,
        VOICE_AUDIO,
        OTHER;

        @NonNull
        public static ContentType fromString(@Nullable String raw) {
            if (raw == null || raw.isEmpty()) {
                return OTHER;
            }
            try {
                return ContentType.valueOf(raw.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ignored) {
                return OTHER;
            }
        }
    }

    public final int account;
    public final long dialogId;
    public final long topicId;
    public final int messageId;
    public final long createdAt;
    public final int messageDate;
    @NonNull
    public final String senderName;
    @NonNull
    public final String previewText;
    @NonNull
    public final ContentType contentType;
    @NonNull
    public final String note;

    // Optional v2 rich metadata (omitted from JSON when empty/zero/false)
    @NonNull
    public final String mediaKind;
    public final int mediaW;
    public final int mediaH;
    public final int durationSec;
    @NonNull
    public final String fileName;
    public final long fileSize;
    @NonNull
    public final String mimeExt;
    public final boolean hasSpoiler;
    public final boolean isSelfDestruct;
    public final long groupedId;
    public final int albumCount;
    @NonNull
    public final String strippedThumb;

    public LocalBookmarkEntry(
            int account,
            long dialogId,
            long topicId,
            int messageId,
            long createdAt,
            int messageDate,
            @Nullable String senderName,
            @Nullable String previewText,
            @Nullable ContentType contentType,
            @Nullable String note
    ) {
        this(
                account, dialogId, topicId, messageId, createdAt, messageDate,
                senderName, previewText, contentType, note,
                "", 0, 0, 0, "", 0L, "", false, false, 0L, 0, ""
        );
    }

    public LocalBookmarkEntry(
            int account,
            long dialogId,
            long topicId,
            int messageId,
            long createdAt,
            int messageDate,
            @Nullable String senderName,
            @Nullable String previewText,
            @Nullable ContentType contentType,
            @Nullable String note,
            @Nullable String mediaKind,
            int mediaW,
            int mediaH,
            int durationSec,
            @Nullable String fileName,
            long fileSize,
            @Nullable String mimeExt,
            boolean hasSpoiler,
            boolean isSelfDestruct,
            long groupedId,
            int albumCount,
            @Nullable String strippedThumb
    ) {
        this.account = account;
        this.dialogId = dialogId;
        this.topicId = topicId;
        this.messageId = messageId;
        this.createdAt = Math.max(0L, createdAt);
        this.messageDate = Math.max(0, messageDate);
        this.senderName = normalizeAndTruncate(senderName, MAX_SENDER_LENGTH);
        this.previewText = normalizeAndTruncate(previewText, MAX_PREVIEW_LENGTH);
        this.contentType = contentType != null ? contentType : ContentType.OTHER;
        this.note = normalizeAndTruncate(note, MAX_NOTE_LENGTH);

        this.mediaKind = mediaKind != null ? mediaKind.trim().toLowerCase(Locale.ROOT) : "";
        this.mediaW = Math.max(0, mediaW);
        this.mediaH = Math.max(0, mediaH);
        this.durationSec = Math.max(0, durationSec);
        this.fileName = normalizeAndTruncate(fileName, MAX_FILE_NAME_LENGTH);
        this.fileSize = Math.max(0L, fileSize);
        this.mimeExt = normalizeAndTruncate(mimeExt, MAX_MIME_EXT_LENGTH).toLowerCase(Locale.ROOT);
        this.hasSpoiler = hasSpoiler;
        this.isSelfDestruct = isSelfDestruct;
        this.groupedId = groupedId;
        this.albumCount = Math.max(0, albumCount);
        this.strippedThumb = sanitizeStrippedThumbBase64(strippedThumb);
    }

    @NonNull
    public LocalBookmarkEntry withNote(@Nullable String newNote) {
        return new LocalBookmarkEntry(
                account, dialogId, topicId, messageId, createdAt, messageDate,
                senderName, previewText, contentType, newNote,
                mediaKind, mediaW, mediaH, durationSec, fileName, fileSize, mimeExt,
                hasSpoiler, isSelfDestruct, groupedId, albumCount, strippedThumb
        );
    }

    @NonNull
    public LocalBookmarkEntry withAccount(int newAccount) {
        return new LocalBookmarkEntry(
                newAccount, dialogId, topicId, messageId, createdAt, messageDate,
                senderName, previewText, contentType, note,
                mediaKind, mediaW, mediaH, durationSec, fileName, fileSize, mimeExt,
                hasSpoiler, isSelfDestruct, groupedId, albumCount, strippedThumb
        );
    }

    /**
     * Returns a privacy-redacted copy suitable for secret chats (no plaintext preview, sender,
     * file name, or stripped thumbnail persisted in plain SharedPreferences).
     */
    @NonNull
    public LocalBookmarkEntry redactedForEncryptedDialog() {
        return new LocalBookmarkEntry(
                account, dialogId, topicId, messageId, createdAt, messageDate,
                "", "", contentType, note,
                mediaKind, mediaW, mediaH, durationSec, "", fileSize, mimeExt,
                hasSpoiler, isSelfDestruct, groupedId, albumCount, ""
        );
    }

    public boolean isVisualMedia() {
        return contentType == ContentType.MEDIA
                || KIND_PHOTO.equals(mediaKind)
                || KIND_VIDEO.equals(mediaKind)
                || KIND_GIF.equals(mediaKind)
                || KIND_ROUND.equals(mediaKind);
    }

    public boolean isVideoLike() {
        return KIND_VIDEO.equals(mediaKind) || KIND_ROUND.equals(mediaKind);
    }

    @NonNull
    public static LocalBookmarkEntry fromMessage(
            int account,
            long dialogId,
            long topicId,
            long createdAt,
            @NonNull MessageObject messageObject,
            @Nullable String senderName,
            @Nullable String fallbackLabel,
            int albumCount
    ) {
        ContentType type = classifyContentType(messageObject);
        String kind = classifyMediaKind(messageObject);
        String preview = extractPreviewText(messageObject, fallbackLabel);
        int msgDate = messageObject.messageOwner != null ? messageObject.messageOwner.date : 0;

        int[] dims = extractMediaDimensions(messageObject);
        int duration = extractDurationSec(messageObject);
        String docName = extractFileName(messageObject);
        long docSize = extractFileSize(messageObject);
        String ext = extractMimeExt(messageObject, docName);
        boolean spoiler = messageObject.hasMediaSpoilers();
        boolean selfDestruct = isSelfDestructMessage(messageObject);
        long grpId = messageObject.getGroupId();
        int safeAlbumCount = grpId != 0L && albumCount > 1 ? albumCount : 0;
        String thumbB64 = extractStrippedThumbBase64(messageObject);

        LocalBookmarkEntry entry = new LocalBookmarkEntry(
                account,
                dialogId,
                topicId,
                messageObject.getId(),
                createdAt,
                msgDate,
                senderName,
                preview,
                type,
                "",
                kind,
                dims[0],
                dims[1],
                duration,
                docName,
                docSize,
                ext,
                spoiler,
                selfDestruct,
                grpId,
                safeAlbumCount,
                thumbB64
        );
        if (DialogObject.isEncryptedDialog(dialogId)) {
            return entry.redactedForEncryptedDialog();
        }
        return entry;
    }

    @NonNull
    public JSONObject toJson() throws JSONException {
        JSONObject obj = new JSONObject();
        obj.put("account", account);
        obj.put("dialogId", dialogId);
        obj.put("topicId", topicId);
        obj.put("messageId", messageId);
        obj.put("createdAt", createdAt);
        obj.put("messageDate", messageDate);
        obj.put("senderName", senderName);
        obj.put("previewText", previewText);
        obj.put("contentType", contentType.name());
        if (!note.isEmpty()) {
            obj.put("note", note);
        }
        if (!mediaKind.isEmpty()) {
            obj.put("mediaKind", mediaKind);
        }
        if (mediaW > 0) {
            obj.put("mediaW", mediaW);
        }
        if (mediaH > 0) {
            obj.put("mediaH", mediaH);
        }
        if (durationSec > 0) {
            obj.put("durationSec", durationSec);
        }
        if (!fileName.isEmpty()) {
            obj.put("fileName", fileName);
        }
        if (fileSize > 0L) {
            obj.put("fileSize", fileSize);
        }
        if (!mimeExt.isEmpty()) {
            obj.put("mimeExt", mimeExt);
        }
        if (hasSpoiler) {
            obj.put("hasSpoiler", true);
        }
        if (isSelfDestruct) {
            obj.put("isSelfDestruct", true);
        }
        if (groupedId != 0L) {
            obj.put("groupedId", groupedId);
        }
        if (albumCount > 0) {
            obj.put("albumCount", albumCount);
        }
        if (!strippedThumb.isEmpty()) {
            obj.put("strippedThumb", strippedThumb);
        }
        return obj;
    }

    @Nullable
    public static LocalBookmarkEntry fromJson(@Nullable JSONObject obj, int fallbackAccount) {
        if (obj == null) {
            return null;
        }
        int messageId = obj.optInt("messageId", 0);
        long dialogId = obj.optLong("dialogId", 0L);
        if (messageId == 0 || dialogId == 0L) {
            return null;
        }
        int account = obj.has("account") ? obj.optInt("account", fallbackAccount) : fallbackAccount;
        long topicId = obj.optLong("topicId", 0L);
        long createdAt = obj.optLong("createdAt", 0L);
        int messageDate = obj.optInt("messageDate", 0);
        String senderName = obj.optString("senderName", "");
        String previewText = obj.optString("previewText", "");
        ContentType contentType = ContentType.fromString(obj.optString("contentType", ContentType.OTHER.name()));
        String note = obj.optString("note", "");

        String mediaKind = obj.optString("mediaKind", "");
        int mediaW = obj.optInt("mediaW", 0);
        int mediaH = obj.optInt("mediaH", 0);
        int durationSec = obj.optInt("durationSec", 0);
        String fileName = obj.optString("fileName", "");
        long fileSize = obj.optLong("fileSize", 0L);
        String mimeExt = obj.optString("mimeExt", "");
        boolean hasSpoiler = obj.optBoolean("hasSpoiler", false);
        boolean isSelfDestruct = obj.optBoolean("isSelfDestruct", false);
        long groupedId = obj.optLong("groupedId", 0L);
        int albumCount = obj.optInt("albumCount", 0);
        String strippedThumb = obj.optString("strippedThumb", "");

        return new LocalBookmarkEntry(
                account, dialogId, topicId, messageId, createdAt, messageDate,
                senderName, previewText, contentType, note,
                mediaKind, mediaW, mediaH, durationSec, fileName, fileSize, mimeExt,
                hasSpoiler, isSelfDestruct, groupedId, albumCount, strippedThumb
        );
    }

    @NonNull
    public static ContentType classifyContentType(@Nullable MessageObject messageObject) {
        if (messageObject == null || messageObject.messageOwner == null) {
            return ContentType.OTHER;
        }
        if (messageObject.isVoice() || messageObject.isRoundVideo() || messageObject.isMusic()) {
            return ContentType.VOICE_AUDIO;
        }
        if (messageObject.isPhoto() || messageObject.isVideo() || messageObject.isGif() || messageObject.isNewGif()) {
            return ContentType.MEDIA;
        }
        if (messageObject.getDocument() != null && !messageObject.isAnyKindOfSticker()) {
            return ContentType.FILE;
        }
        if (hasLink(messageObject)) {
            return ContentType.LINK;
        }
        if (!TextUtils.isEmpty(extractRawText(messageObject))) {
            return ContentType.TEXT;
        }
        return ContentType.OTHER;
    }

    @NonNull
    public static String classifyMediaKind(@Nullable MessageObject messageObject) {
        if (messageObject == null || messageObject.messageOwner == null) {
            return "";
        }
        if (messageObject.isRoundVideo()) {
            return KIND_ROUND;
        }
        if (messageObject.isVoice()) {
            return KIND_VOICE;
        }
        if (messageObject.isMusic()) {
            return KIND_MUSIC;
        }
        if (messageObject.isGif() || messageObject.isNewGif()) {
            return KIND_GIF;
        }
        if (messageObject.isVideo()) {
            return KIND_VIDEO;
        }
        if (messageObject.isPhoto()) {
            return KIND_PHOTO;
        }
        if (messageObject.isAnyKindOfSticker()) {
            return KIND_STICKER;
        }
        if (messageObject.getDocument() != null) {
            return KIND_FILE;
        }
        if (hasLink(messageObject)) {
            return KIND_LINK;
        }
        return "";
    }

    @NonNull
    private static int[] extractMediaDimensions(@NonNull MessageObject messageObject) {
        TLRPC.Document doc = messageObject.getDocument();
        if (doc != null && doc.attributes != null) {
            for (int i = 0; i < doc.attributes.size(); i++) {
                TLRPC.DocumentAttribute attr = doc.attributes.get(i);
                if (attr instanceof TLRPC.TL_documentAttributeVideo) {
                    if (attr.w > 0 && attr.h > 0) {
                        return new int[]{attr.w, attr.h};
                    }
                } else if (attr instanceof TLRPC.TL_documentAttributeImageSize) {
                    if (attr.w > 0 && attr.h > 0) {
                        return new int[]{attr.w, attr.h};
                    }
                }
            }
        }
        if (messageObject.photoThumbs != null && !messageObject.photoThumbs.isEmpty()) {
            TLRPC.PhotoSize largest = FileLoader.getClosestPhotoSizeWithSize(messageObject.photoThumbs, 1280);
            if (largest != null && largest.w > 0 && largest.h > 0) {
                return new int[]{largest.w, largest.h};
            }
        }
        TLRPC.Message owner = messageObject.messageOwner;
        if (owner != null && owner.media instanceof TLRPC.TL_messageMediaPhoto && owner.media.photo != null) {
            TLRPC.PhotoSize largest = FileLoader.getClosestPhotoSizeWithSize(owner.media.photo.sizes, 1280);
            if (largest != null && largest.w > 0 && largest.h > 0) {
                return new int[]{largest.w, largest.h};
            }
        }
        return new int[]{0, 0};
    }

    private static int extractDurationSec(@NonNull MessageObject messageObject) {
        double dur = messageObject.getDuration();
        if (dur > 0) {
            return (int) Math.round(dur);
        }
        TLRPC.Document doc = messageObject.getDocument();
        if (doc != null && doc.attributes != null) {
            for (int i = 0; i < doc.attributes.size(); i++) {
                TLRPC.DocumentAttribute attr = doc.attributes.get(i);
                if (attr instanceof TLRPC.TL_documentAttributeVideo || attr instanceof TLRPC.TL_documentAttributeAudio) {
                    if (attr.duration > 0) {
                        return (int) Math.round(attr.duration);
                    }
                }
            }
        }
        return 0;
    }

    @NonNull
    private static String extractFileName(@NonNull MessageObject messageObject) {
        String name = messageObject.getDocumentName();
        return name != null ? name : "";
    }

    private static long extractFileSize(@NonNull MessageObject messageObject) {
        TLRPC.Document doc = messageObject.getDocument();
        return doc != null ? Math.max(0L, doc.size) : 0L;
    }

    @NonNull
    private static String extractMimeExt(@NonNull MessageObject messageObject, @Nullable String docName) {
        if (docName != null && !docName.isEmpty()) {
            int dot = docName.lastIndexOf('.');
            if (dot >= 0 && dot < docName.length() - 1) {
                String ext = docName.substring(dot + 1).trim();
                if (!ext.isEmpty() && ext.length() <= MAX_MIME_EXT_LENGTH) {
                    return ext.toLowerCase(Locale.ROOT);
                }
            }
        }
        TLRPC.Document doc = messageObject.getDocument();
        if (doc != null && !TextUtils.isEmpty(doc.mime_type)) {
            int slash = doc.mime_type.lastIndexOf('/');
            if (slash >= 0 && slash < doc.mime_type.length() - 1) {
                String sub = doc.mime_type.substring(slash + 1).trim();
                int plus = sub.indexOf('+');
                if (plus > 0) {
                    sub = sub.substring(0, plus);
                }
                if (!sub.isEmpty() && sub.length() <= MAX_MIME_EXT_LENGTH) {
                    return sub.toLowerCase(Locale.ROOT);
                }
            }
        }
        return "";
    }

    private static boolean isSelfDestructMessage(@NonNull MessageObject messageObject) {
        TLRPC.Message owner = messageObject.messageOwner;
        if (owner == null) {
            return false;
        }
        if (owner.ttl > 0) {
            return true;
        }
        return owner.media != null && owner.media.ttl_seconds > 0;
    }

    @NonNull
    public static String extractStrippedThumbBase64(@Nullable MessageObject messageObject) {
        if (messageObject == null || messageObject.messageOwner == null) {
            return "";
        }
        if (isSelfDestructMessage(messageObject)) {
            return "";
        }
        byte[] stripped = findStrippedThumbBytes(messageObject);
        if (stripped == null || stripped.length == 0 || stripped.length > MAX_STRIPPED_THUMB_BYTES) {
            return "";
        }
        return Base64.encodeToString(stripped, Base64.NO_WRAP);
    }

    @Nullable
    private static byte[] findStrippedThumbBytes(@NonNull MessageObject messageObject) {
        byte[] bytes = findStrippedInSizes(messageObject.photoThumbs);
        if (bytes != null) {
            return bytes;
        }
        TLRPC.Message owner = messageObject.messageOwner;
        if (owner == null || owner.media == null) {
            return null;
        }
        if (owner.media.photo != null) {
            bytes = findStrippedInSizes(owner.media.photo.sizes);
            if (bytes != null) {
                return bytes;
            }
        }
        TLRPC.Document doc = messageObject.getDocument();
        if (doc != null) {
            bytes = findStrippedInSizes(doc.thumbs);
            if (bytes != null) {
                return bytes;
            }
        }
        if (owner.media instanceof TLRPC.TL_messageMediaWebPage
                && owner.media.webpage != null
                && owner.media.webpage.photo != null) {
            return findStrippedInSizes(owner.media.webpage.photo.sizes);
        }
        return null;
    }

    @Nullable
    private static byte[] findStrippedInSizes(@Nullable ArrayList<TLRPC.PhotoSize> sizes) {
        if (sizes == null) {
            return null;
        }
        for (int i = 0; i < sizes.size(); i++) {
            TLRPC.PhotoSize size = sizes.get(i);
            if (size instanceof TLRPC.TL_photoStrippedSize && size.bytes != null && size.bytes.length > 0) {
                return size.bytes;
            }
        }
        return null;
    }

    @NonNull
    private static String sanitizeStrippedThumbBase64(@Nullable String base64) {
        if (base64 == null || base64.isEmpty()) {
            return "";
        }
        String trimmed = base64.trim();
        // Base64 of 2048 bytes is at most 2732 chars
        if (trimmed.length() > 2800) {
            return "";
        }
        try {
            byte[] decoded = Base64.decode(trimmed, Base64.DEFAULT);
            if (decoded == null || decoded.length == 0 || decoded.length > MAX_STRIPPED_THUMB_BYTES) {
                return "";
            }
        } catch (IllegalArgumentException ignored) {
            return "";
        }
        return trimmed;
    }

    @Nullable
    public byte[] decodeStrippedThumbBytes() {
        if (strippedThumb.isEmpty()) {
            return null;
        }
        try {
            byte[] decoded = Base64.decode(strippedThumb, Base64.DEFAULT);
            return (decoded != null && decoded.length > 0 && decoded.length <= MAX_STRIPPED_THUMB_BYTES) ? decoded : null;
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    public static boolean hasLink(@Nullable MessageObject messageObject) {
        if (messageObject == null || messageObject.messageOwner == null) {
            return false;
        }
        TLRPC.Message owner = messageObject.messageOwner;
        if (owner.media instanceof TLRPC.TL_messageMediaWebPage) {
            TLRPC.WebPage webPage = owner.media.webpage;
            if (webPage != null && !(webPage instanceof TLRPC.TL_webPageEmpty)) {
                return true;
            }
        }
        if (owner.entities != null) {
            for (int i = 0; i < owner.entities.size(); i++) {
                TLRPC.MessageEntity entity = owner.entities.get(i);
                if (entity instanceof TLRPC.TL_messageEntityUrl || entity instanceof TLRPC.TL_messageEntityTextUrl) {
                    return true;
                }
            }
        }
        String text = owner.message;
        if (text != null && !text.isEmpty() && URL_PATTERN.matcher(text).find()) {
            return true;
        }
        CharSequence caption = messageObject.caption;
        return caption != null && caption.length() > 0 && URL_PATTERN.matcher(caption).find();
    }

    @NonNull
    public static String extractPreviewText(@Nullable MessageObject messageObject, @Nullable String fallbackLabel) {
        if (messageObject == null) {
            return normalizeAndTruncate(fallbackLabel, MAX_PREVIEW_LENGTH);
        }
        String raw = extractRawText(messageObject);
        if (!raw.isEmpty()) {
            return normalizeAndTruncate(raw, MAX_PREVIEW_LENGTH);
        }
        if (messageObject.isMusic()) {
            String title = messageObject.getMusicTitle(false);
            if (!TextUtils.isEmpty(title)) {
                return normalizeAndTruncate(title, MAX_PREVIEW_LENGTH);
            }
        }
        String docName = messageObject.getDocumentName();
        if (!TextUtils.isEmpty(docName)) {
            return normalizeAndTruncate(docName, MAX_PREVIEW_LENGTH);
        }
        TLRPC.Message owner = messageObject.messageOwner;
        if (owner != null && owner.media instanceof TLRPC.TL_messageMediaWebPage && owner.media.webpage != null) {
            TLRPC.WebPage page = owner.media.webpage;
            if (!TextUtils.isEmpty(page.title)) {
                return normalizeAndTruncate(page.title, MAX_PREVIEW_LENGTH);
            }
            if (!TextUtils.isEmpty(page.display_url)) {
                return normalizeAndTruncate(page.display_url, MAX_PREVIEW_LENGTH);
            }
            if (!TextUtils.isEmpty(page.url)) {
                return normalizeAndTruncate(page.url, MAX_PREVIEW_LENGTH);
            }
        }
        if (messageObject.messageText != null && messageObject.messageText.length() > 0) {
            return normalizeAndTruncate(messageObject.messageText.toString(), MAX_PREVIEW_LENGTH);
        }
        return normalizeAndTruncate(fallbackLabel, MAX_PREVIEW_LENGTH);
    }

    @NonNull
    private static String extractRawText(@NonNull MessageObject messageObject) {
        if (messageObject.caption != null && messageObject.caption.length() > 0) {
            String cap = messageObject.caption.toString().trim();
            if (!cap.isEmpty()) {
                return cap;
            }
        }
        if (messageObject.messageOwner != null && !TextUtils.isEmpty(messageObject.messageOwner.message)) {
            String msg = messageObject.messageOwner.message.trim();
            if (!msg.isEmpty()) {
                return msg;
            }
        }
        return "";
    }

    @NonNull
    public static String normalizeAndTruncate(@Nullable String input, int maxLength) {
        if (input == null || input.isEmpty() || maxLength <= 0) {
            return "";
        }
        String collapsed = WHITESPACE_PATTERN.matcher(input).replaceAll(" ").trim();
        if (collapsed.length() <= maxLength) {
            return collapsed;
        }
        if (maxLength == 1) {
            return "…";
        }
        int end = maxLength - 1;
        if (Character.isHighSurrogate(collapsed.charAt(end - 1)) && end > 1) {
            end--;
        }
        return collapsed.substring(0, end).trim() + "…";
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof LocalBookmarkEntry)) return false;
        LocalBookmarkEntry that = (LocalBookmarkEntry) o;
        return account == that.account
                && dialogId == that.dialogId
                && topicId == that.topicId
                && messageId == that.messageId
                && createdAt == that.createdAt
                && messageDate == that.messageDate
                && mediaW == that.mediaW
                && mediaH == that.mediaH
                && durationSec == that.durationSec
                && fileSize == that.fileSize
                && hasSpoiler == that.hasSpoiler
                && isSelfDestruct == that.isSelfDestruct
                && groupedId == that.groupedId
                && albumCount == that.albumCount
                && senderName.equals(that.senderName)
                && previewText.equals(that.previewText)
                && contentType == that.contentType
                && note.equals(that.note)
                && mediaKind.equals(that.mediaKind)
                && fileName.equals(that.fileName)
                && mimeExt.equals(that.mimeExt)
                && strippedThumb.equals(that.strippedThumb);
    }

    @Override
    public int hashCode() {
        return Objects.hash(
                account, dialogId, topicId, messageId, createdAt, messageDate,
                senderName, previewText, contentType, note,
                mediaKind, mediaW, mediaH, durationSec, fileName, fileSize, mimeExt,
                hasSpoiler, isSelfDestruct, groupedId, albumCount, strippedThumb
        );
    }
}
