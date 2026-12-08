package tw.nekomimi.nekogram.bookmarks;

import android.text.TextUtils;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONException;
import org.json.JSONObject;
import org.telegram.messenger.MessageObject;
import org.telegram.tgnet.TLRPC;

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
    }

    @NonNull
    public LocalBookmarkEntry withNote(@Nullable String newNote) {
        return new LocalBookmarkEntry(
                account,
                dialogId,
                topicId,
                messageId,
                createdAt,
                messageDate,
                senderName,
                previewText,
                contentType,
                newNote
        );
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
        return new LocalBookmarkEntry(
                account,
                dialogId,
                topicId,
                messageId,
                createdAt,
                messageDate,
                senderName,
                previewText,
                contentType,
                note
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
                && senderName.equals(that.senderName)
                && previewText.equals(that.previewText)
                && contentType == that.contentType
                && note.equals(that.note);
    }

    @Override
    public int hashCode() {
        return Objects.hash(account, dialogId, topicId, messageId, createdAt, messageDate, senderName, previewText, contentType, note);
    }
}
