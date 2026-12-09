package tw.nekomimi.nekogram.search;

import android.text.TextUtils;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.telegram.messenger.MessageObject;
import org.telegram.tgnet.TLRPC;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Pattern;

/**
 * Pure parsing, TLRPC filter mapping, date-preset calculation, pagination helpers,
 * and client-side message matching logic for combined in-chat search.
 */
public final class CombinedChatSearchFilter {

    private static final Pattern MULTI_SPACE = Pattern.compile("\\s+");
    private static final Pattern URL_FALLBACK = Pattern.compile("(?i)(https?://\\S+|www\\.\\S+)");

    private CombinedChatSearchFilter() {
    }

    public static final class ParsedQuery {
        @NonNull
        public final String serverQuery;
        @NonNull
        public final List<String> exactPhrases;

        public ParsedQuery(@NonNull String serverQuery, @NonNull List<String> exactPhrases) {
            this.serverQuery = serverQuery;
            this.exactPhrases = Collections.unmodifiableList(exactPhrases);
        }

        public boolean hasExactPhrases() {
            return !exactPhrases.isEmpty();
        }
    }

    /**
     * Parses quoted phrases ({@code "..."}, {@code «...»}, {@code “...”}) from {@code rawText},
     * building an unquoted query string for Telegram's server-side search and a deduplicated list
     * of exact phrases to verify case-insensitively on the client.
     */
    @NonNull
    public static ParsedQuery parseQuery(@Nullable String rawText, boolean exactPhraseToggle) {
        if (rawText == null) {
            return new ParsedQuery("", Collections.emptyList());
        }
        String trimmed = rawText.trim();
        if (trimmed.isEmpty()) {
            return new ParsedQuery("", Collections.emptyList());
        }

        StringBuilder serverBuilder = new StringBuilder(trimmed.length());
        ArrayList<String> phrases = new ArrayList<>();
        LinkedHashSet<String> seenLower = new LinkedHashSet<>();

        int i = 0;
        int len = trimmed.length();
        while (i < len) {
            char c = trimmed.charAt(i);
            char closing = matchingClosingQuote(c);
            if (closing != 0) {
                int closeIdx = trimmed.indexOf(closing, i + 1);
                if (closeIdx > i) {
                    String inner = normalizeWhitespace(trimmed.substring(i + 1, closeIdx));
                    if (!inner.isEmpty()) {
                        String lower = inner.toLowerCase(Locale.ROOT);
                        if (seenLower.add(lower)) {
                            phrases.add(inner);
                        }
                        if (serverBuilder.length() > 0 && serverBuilder.charAt(serverBuilder.length() - 1) != ' ') {
                            serverBuilder.append(' ');
                        }
                        serverBuilder.append(inner);
                        serverBuilder.append(' ');
                    }
                    i = closeIdx + 1;
                    continue;
                }
            }
            serverBuilder.append(c);
            i++;
        }

        String serverQuery = normalizeWhitespace(serverBuilder.toString());
        if (exactPhraseToggle && phrases.isEmpty() && !serverQuery.isEmpty()) {
            String fullPhrase = serverQuery;
            if (seenLower.add(fullPhrase.toLowerCase(Locale.ROOT))) {
                phrases.add(fullPhrase);
            }
        }
        return new ParsedQuery(serverQuery, phrases);
    }

    @NonNull
    public static String stripQuotes(@Nullable String rawText) {
        if (rawText == null || rawText.isEmpty()) {
            return "";
        }
        return parseQuery(rawText, false).serverQuery;
    }

    private static char matchingClosingQuote(char open) {
        if (open == '"') return '"';
        if (open == '\u00AB') return '\u00BB'; // « »
        if (open == '\u201C') return '\u201D'; // “ ”
        return 0;
    }

    @NonNull
    private static String normalizeWhitespace(@Nullable String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        return MULTI_SPACE.matcher(text).replaceAll(" ").trim();
    }

    /**
     * Maps {@link CombinedChatSearchQuery.MediaType} to a non-null {@link TLRPC.MessagesFilter}
     * suitable for {@link TLRPC.TL_messages_search#filter}.
     */
    @NonNull
    public static TLRPC.MessagesFilter toMessagesFilter(@Nullable CombinedChatSearchQuery.MediaType mediaType) {
        TLRPC.MessagesFilter nullable = toNullableMessagesFilter(mediaType);
        return nullable != null ? nullable : new TLRPC.TL_inputMessagesFilterEmpty();
    }

    /**
     * Maps {@link CombinedChatSearchQuery.MediaType} to a {@link TLRPC.MessagesFilter}, returning
     * {@code null} for {@link CombinedChatSearchQuery.MediaType#ALL}.
     */
    @Nullable
    public static TLRPC.MessagesFilter toNullableMessagesFilter(@Nullable CombinedChatSearchQuery.MediaType mediaType) {
        if (mediaType == null || mediaType == CombinedChatSearchQuery.MediaType.ALL) {
            return null;
        }
        switch (mediaType) {
            case PHOTO_VIDEO:
                return new TLRPC.TL_inputMessagesFilterPhotoVideo();
            case FILES:
                return new TLRPC.TL_inputMessagesFilterDocument();
            case LINKS:
                return new TLRPC.TL_inputMessagesFilterUrl();
            case VOICE_ROUND:
                return new TLRPC.TL_inputMessagesFilterRoundVoice();
            case MUSIC:
                return new TLRPC.TL_inputMessagesFilterMusic();
            case GIF:
                return new TLRPC.TL_inputMessagesFilterGif();
            case LOCATION:
                return new TLRPC.TL_inputMessagesFilterGeo();
            case MENTIONS:
                return new TLRPC.TL_inputMessagesFilterMyMentions();
            case ALL:
            default:
                return null;
        }
    }

    /**
     * Client-side predicate verifying exact phrases (in message text and caption),
     * date bounds, forwarded-only flag, sender peer ID, and media type.
     */
    public static boolean matches(@Nullable MessageObject messageObject, @Nullable CombinedChatSearchQuery query) {
        if (messageObject == null || messageObject.messageOwner == null) {
            return false;
        }
        if (query == null) {
            return true;
        }
        TLRPC.Message owner = messageObject.messageOwner;

        if (query.forwardedOnly && owner.fwd_from == null) {
            return false;
        }

        int msgDate = owner.date;
        if (query.dateFromSec > 0 && msgDate < query.dateFromSec) {
            return false;
        }
        if (query.dateToSec > 0 && msgDate > query.dateToSec) {
            return false;
        }

        if (query.fromPeerId != 0L) {
            long senderId = extractSenderPeerId(messageObject);
            if (senderId != query.fromPeerId) {
                return false;
            }
        }

        if (query.mediaType != CombinedChatSearchQuery.MediaType.ALL && !matchesMediaType(messageObject, query.mediaType)) {
            return false;
        }

        ParsedQuery parsed = parseQuery(query.rawText, query.exactPhrase);
        if (parsed.hasExactPhrases()) {
            String body = owner.message != null ? owner.message.toLowerCase(Locale.ROOT) : "";
            String caption = messageObject.caption != null ? messageObject.caption.toString().toLowerCase(Locale.ROOT) : "";
            for (int i = 0; i < parsed.exactPhrases.size(); i++) {
                String phraseLower = parsed.exactPhrases.get(i).toLowerCase(Locale.ROOT);
                if (!body.contains(phraseLower) && !caption.contains(phraseLower)) {
                    return false;
                }
            }
        }
        return true;
    }

    static long extractSenderPeerId(@NonNull MessageObject messageObject) {
        TLRPC.Message owner = messageObject.messageOwner;
        if (owner != null && owner.from_id != null) {
            long id = MessageObject.getPeerId(owner.from_id);
            if (id != 0L) {
                return id;
            }
        }
        return messageObject.getFromChatId();
    }

    static boolean matchesMediaType(@NonNull MessageObject messageObject, @NonNull CombinedChatSearchQuery.MediaType mediaType) {
        TLRPC.Message owner = messageObject.messageOwner;
        switch (mediaType) {
            case ALL:
                return true;
            case PHOTO_VIDEO:
                // WebPage link previews with webpage.photo report isPhoto()==true in MessageObject,
                // but belong to LINKS rather than actual photo/video messages.
                if (owner != null && owner.media instanceof TLRPC.TL_messageMediaWebPage) {
                    return false;
                }
                return (messageObject.isPhoto() || messageObject.isVideo())
                        && !messageObject.isGif()
                        && !messageObject.isNewGif()
                        && !messageObject.isRoundVideo();
            case FILES:
                return messageObject.getDocument() != null
                        && !messageObject.isVideo()
                        && !messageObject.isMusic()
                        && !messageObject.isVoice()
                        && !messageObject.isRoundVideo()
                        && !messageObject.isGif()
                        && !messageObject.isNewGif()
                        && !messageObject.isAnyKindOfSticker();
            case LINKS:
                return hasLink(messageObject);
            case VOICE_ROUND:
                return messageObject.isVoice() || messageObject.isRoundVideo();
            case MUSIC:
                return messageObject.isMusic();
            case GIF:
                return messageObject.isGif() || messageObject.isNewGif();
            case LOCATION:
                return owner != null && (owner.media instanceof TLRPC.TL_messageMediaGeo
                        || owner.media instanceof TLRPC.TL_messageMediaGeoLive
                        || owner.media instanceof TLRPC.TL_messageMediaVenue);
            case MENTIONS:
                return owner != null && owner.mentioned;
            default:
                return true;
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
        if (!TextUtils.isEmpty(owner.message) && URL_FALLBACK.matcher(owner.message).find()) {
            return true;
        }
        return messageObject.caption != null
                && messageObject.caption.length() > 0
                && URL_FALLBACK.matcher(messageObject.caption).find();
    }

    public static boolean shouldStopScanningOlderMessages(int oldestRawMessageDateSec, @Nullable CombinedChatSearchQuery query) {
        return query != null
                && query.dateFromSec > 0
                && oldestRawMessageDateSec > 0
                && oldestRawMessageDateSec < query.dateFromSec;
    }

    public static boolean shouldAutoFetchNextPage(
            int totalMatchedInBurst,
            int targetMatchesInBurst,
            int pagesFetchedInBurst,
            int maxAutoPages,
            boolean endReached,
            int oldestRawMessageDateSec,
            @Nullable CombinedChatSearchQuery query
    ) {
        if (endReached) {
            return false;
        }
        if (pagesFetchedInBurst >= maxAutoPages) {
            return false;
        }
        if (totalMatchedInBurst >= targetMatchesInBurst) {
            return false;
        }
        return !shouldStopScanningOlderMessages(oldestRawMessageDateSec, query);
    }

    /**
     * Decides whether a failed server search with a media filter should automatically fall back
     * to {@link TLRPC.TL_inputMessagesFilterEmpty} with client-side media type filtering.
     */
    public static boolean shouldFallbackToEmptyFilterOnError(
            boolean hasError,
            boolean alreadyUsingEmptyFilter,
            @Nullable CombinedChatSearchQuery query,
            int pagesFetchedInAttempt
    ) {
        return hasError
                && !alreadyUsingEmptyFilter
                && query != null
                && query.hasMediaType()
                && pagesFetchedInAttempt <= 1;
    }

    /**
     * Detects when Telegram's server ignored {@code max_date} (common for media filters) and
     * returned a full page of messages strictly newer than {@link CombinedChatSearchQuery#dateToSec}.
     */
    public static boolean didServerIgnoreMaxDate(
            int newestRawDateSec,
            int oldestRawDateSec,
            int rawCount,
            @Nullable CombinedChatSearchQuery query,
            boolean alreadyAlignedToDateTo
    ) {
        return !alreadyAlignedToDateTo
                && rawCount > 0
                && query != null
                && query.dateToSec > 0
                && newestRawDateSec > query.dateToSec
                && oldestRawDateSec > query.dateToSec;
    }

    /**
     * Returns the auto-pagination page budget for a burst. Media-filtered or empty-filter fallback
     * searches get a higher budget so sparse media ranges are still found.
     */
    public static int maxAutoPagesForQuery(@Nullable CombinedChatSearchQuery query, boolean forceEmptyFilter) {
        if (forceEmptyFilter || (query != null && query.hasMediaType())) {
            return CombinedChatSearchEngine.MAX_AUTO_PAGES_MEDIA;
        }
        return CombinedChatSearchEngine.MAX_AUTO_PAGES_PER_BURST;
    }

    /**
     * Determines whether the current peer has no further search pages to fetch without needing
     * {@code limit + 1}.
     */
    public static boolean isPageEndReached(
            int rawCount,
            int limit,
            boolean isFullMessagesNotSlice,
            int lastRawId,
            int sentOffsetId
    ) {
        return rawCount <= 0
                || isFullMessagesNotSlice
                || rawCount < limit
                || lastRawId == 0
                || (sentOffsetId != 0 && lastRawId == sentOffsetId);
    }

    public static int startOfDaySec(int epochSec, @NonNull TimeZone timeZone) {
        Calendar cal = Calendar.getInstance(timeZone);
        cal.setTimeInMillis(epochSec * 1000L);
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        return (int) Math.max(0L, cal.getTimeInMillis() / 1000L);
    }

    public static int endOfDaySec(int epochSec, @NonNull TimeZone timeZone) {
        Calendar cal = Calendar.getInstance(timeZone);
        cal.setTimeInMillis(epochSec * 1000L);
        cal.set(Calendar.HOUR_OF_DAY, 23);
        cal.set(Calendar.MINUTE, 59);
        cal.set(Calendar.SECOND, 59);
        cal.set(Calendar.MILLISECOND, 0);
        return (int) Math.max(0L, cal.getTimeInMillis() / 1000L);
    }

    @NonNull
    public static int[] presetToday(long nowMillis, @NonNull TimeZone timeZone) {
        int nowSec = (int) Math.max(0L, nowMillis / 1000L);
        return new int[]{startOfDaySec(nowSec, timeZone), endOfDaySec(nowSec, timeZone)};
    }

    @NonNull
    public static int[] presetLastDays(int days, long nowMillis, @NonNull TimeZone timeZone) {
        int safeDays = Math.max(1, days);
        Calendar cal = Calendar.getInstance(timeZone);
        cal.setTimeInMillis(nowMillis);
        cal.set(Calendar.HOUR_OF_DAY, 23);
        cal.set(Calendar.MINUTE, 59);
        cal.set(Calendar.SECOND, 59);
        cal.set(Calendar.MILLISECOND, 0);
        int endSec = (int) Math.max(0L, cal.getTimeInMillis() / 1000L);

        cal.add(Calendar.DAY_OF_YEAR, -(safeDays - 1));
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        int startSec = (int) Math.max(0L, cal.getTimeInMillis() / 1000L);
        return new int[]{startSec, endSec};
    }

    @NonNull
    public static int[] presetThisYear(long nowMillis, @NonNull TimeZone timeZone) {
        Calendar cal = Calendar.getInstance(timeZone);
        cal.setTimeInMillis(nowMillis);
        cal.set(Calendar.HOUR_OF_DAY, 23);
        cal.set(Calendar.MINUTE, 59);
        cal.set(Calendar.SECOND, 59);
        cal.set(Calendar.MILLISECOND, 0);
        int endSec = (int) Math.max(0L, cal.getTimeInMillis() / 1000L);

        cal.set(Calendar.MONTH, Calendar.JANUARY);
        cal.set(Calendar.DAY_OF_MONTH, 1);
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        int startSec = (int) Math.max(0L, cal.getTimeInMillis() / 1000L);
        return new int[]{startSec, endSec};
    }
}
