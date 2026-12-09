package tw.nekomimi.nekogram.search;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/**
 * Immutable state describing a combined in-chat search query and active filters.
 */
public final class CombinedChatSearchQuery {

    public enum MediaType {
        ALL,
        PHOTO_VIDEO,
        FILES,
        LINKS,
        VOICE_ROUND,
        MUSIC,
        GIF,
        LOCATION,
        MENTIONS
    }

    public static final CombinedChatSearchQuery EMPTY = new CombinedChatSearchQuery(
            "",
            false,
            0L,
            "",
            MediaType.ALL,
            0,
            0,
            false
    );

    @NonNull
    public final String rawText;
    public final boolean exactPhrase;
    /** Positive for user ID, negative for chat/channel ID, {@code 0} when unset. */
    public final long fromPeerId;
    @NonNull
    public final String fromPeerName;
    @NonNull
    public final MediaType mediaType;
    /** Inclusive start timestamp (epoch seconds), or {@code 0} when unset. */
    public final int dateFromSec;
    /** Inclusive end timestamp (epoch seconds), or {@code 0} when unset. */
    public final int dateToSec;
    public final boolean forwardedOnly;

    public CombinedChatSearchQuery(
            @Nullable String rawText,
            boolean exactPhrase,
            long fromPeerId,
            @Nullable String fromPeerName,
            @Nullable MediaType mediaType,
            int dateFromSec,
            int dateToSec,
            boolean forwardedOnly
    ) {
        this.rawText = rawText != null ? rawText : "";
        this.exactPhrase = exactPhrase;
        this.fromPeerId = fromPeerId;
        this.fromPeerName = (fromPeerId != 0L && fromPeerName != null) ? fromPeerName.trim() : "";
        this.mediaType = mediaType != null ? mediaType : MediaType.ALL;
        int safeFrom = Math.max(0, dateFromSec);
        int safeTo = Math.max(0, dateToSec);
        if (safeFrom > 0 && safeTo > 0 && safeFrom > safeTo) {
            int tmp = safeFrom;
            safeFrom = safeTo;
            safeTo = tmp;
        }
        this.dateFromSec = safeFrom;
        this.dateToSec = safeTo;
        this.forwardedOnly = forwardedOnly;
    }

    public boolean hasFromPeer() {
        return fromPeerId != 0L;
    }

    public boolean hasMediaType() {
        return mediaType != MediaType.ALL;
    }

    public boolean hasDateRange() {
        return dateFromSec > 0 || dateToSec > 0;
    }

    public boolean hasExactPhraseActive() {
        return exactPhrase || CombinedChatSearchFilter.parseQuery(rawText, false).hasExactPhrases();
    }

    public int getActiveFilterCount() {
        int count = 0;
        if (hasExactPhraseActive()) count++;
        if (hasFromPeer()) count++;
        if (hasMediaType()) count++;
        if (hasDateRange()) count++;
        if (forwardedOnly) count++;
        return count;
    }

    public boolean hasAnyActiveFilter() {
        return getActiveFilterCount() > 0;
    }

    /**
     * Returns {@code true} when results require client-side filtering or server date-range bounds
     * handled by {@link CombinedChatSearchEngine}.
     */
    public boolean requiresClientFiltering() {
        return hasDateRange()
                || hasMediaType()
                || hasFromPeer()
                || forwardedOnly
                || CombinedChatSearchFilter.parseQuery(rawText, exactPhrase).hasExactPhrases();
    }

    public boolean hasSearchCriteria() {
        return !rawText.trim().isEmpty() || hasFromPeer() || hasMediaType() || hasDateRange() || forwardedOnly;
    }

    @NonNull
    public CombinedChatSearchQuery withRawText(@Nullable String newRawText) {
        return new CombinedChatSearchQuery(newRawText, exactPhrase, fromPeerId, fromPeerName, mediaType, dateFromSec, dateToSec, forwardedOnly);
    }

    @NonNull
    public CombinedChatSearchQuery withExactPhrase(boolean enabled) {
        return new CombinedChatSearchQuery(rawText, enabled, fromPeerId, fromPeerName, mediaType, dateFromSec, dateToSec, forwardedOnly);
    }

    @NonNull
    public CombinedChatSearchQuery withFromPeer(long peerId, @Nullable String peerName) {
        return new CombinedChatSearchQuery(rawText, exactPhrase, peerId, peerName, mediaType, dateFromSec, dateToSec, forwardedOnly);
    }

    @NonNull
    public CombinedChatSearchQuery withMediaType(@Nullable MediaType newMediaType) {
        return new CombinedChatSearchQuery(rawText, exactPhrase, fromPeerId, fromPeerName, newMediaType, dateFromSec, dateToSec, forwardedOnly);
    }

    @NonNull
    public CombinedChatSearchQuery withDateRange(int newDateFromSec, int newDateToSec) {
        return new CombinedChatSearchQuery(rawText, exactPhrase, fromPeerId, fromPeerName, mediaType, newDateFromSec, newDateToSec, forwardedOnly);
    }

    @NonNull
    public CombinedChatSearchQuery withForwardedOnly(boolean enabled) {
        return new CombinedChatSearchQuery(rawText, exactPhrase, fromPeerId, fromPeerName, mediaType, dateFromSec, dateToSec, enabled);
    }

    @NonNull
    public CombinedChatSearchQuery clearFiltersKeepingText() {
        return new CombinedChatSearchQuery(
                CombinedChatSearchFilter.stripQuotes(rawText),
                false,
                0L,
                "",
                MediaType.ALL,
                0,
                0,
                false
        );
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof CombinedChatSearchQuery)) return false;
        CombinedChatSearchQuery that = (CombinedChatSearchQuery) o;
        return exactPhrase == that.exactPhrase
                && fromPeerId == that.fromPeerId
                && dateFromSec == that.dateFromSec
                && dateToSec == that.dateToSec
                && forwardedOnly == that.forwardedOnly
                && rawText.equals(that.rawText)
                && fromPeerName.equals(that.fromPeerName)
                && mediaType == that.mediaType;
    }

    @Override
    public int hashCode() {
        return Objects.hash(rawText, exactPhrase, fromPeerId, fromPeerName, mediaType, dateFromSec, dateToSec, forwardedOnly);
    }
}
