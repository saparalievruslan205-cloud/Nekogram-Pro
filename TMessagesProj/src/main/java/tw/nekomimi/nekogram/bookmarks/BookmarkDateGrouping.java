package tw.nekomimi.nekogram.bookmarks;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.TimeZone;

/**
 * Pure date-bucket grouping helper for {@link LocalBookmarksSheet}.
 * Groups sorted bookmark entries into "Today", "This week", and "Earlier" sections.
 */
public final class BookmarkDateGrouping {

    public enum Bucket {
        TODAY,
        THIS_WEEK,
        EARLIER
    }

    public static final class ListItem {
        public final boolean isHeader;
        @Nullable
        public final Bucket bucket;
        @Nullable
        public final LocalBookmarkEntry entry;

        private ListItem(@NonNull Bucket bucket) {
            this.isHeader = true;
            this.bucket = bucket;
            this.entry = null;
        }

        private ListItem(@NonNull LocalBookmarkEntry entry) {
            this.isHeader = false;
            this.bucket = null;
            this.entry = entry;
        }

        public long stableId() {
            if (isHeader && bucket != null) {
                return -1000L - bucket.ordinal();
            }
            if (entry != null) {
                return (((long) entry.messageId) & 0xffffffffL) ^ entry.dialogId;
            }
            return 0L;
        }

        @NonNull
        public static ListItem header(@NonNull Bucket bucket) {
            return new ListItem(bucket);
        }

        @NonNull
        public static ListItem entry(@NonNull LocalBookmarkEntry entry) {
            return new ListItem(entry);
        }
    }

    private BookmarkDateGrouping() {
    }

    @NonNull
    public static Bucket bucketForTimestampSec(long timestampSec, long nowMillis, @NonNull TimeZone timeZone) {
        if (timestampSec <= 0L) {
            return Bucket.EARLIER;
        }
        Calendar cal = Calendar.getInstance(timeZone);
        cal.setTimeInMillis(nowMillis);
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        long startOfTodaySec = cal.getTimeInMillis() / 1000L;
        if (timestampSec >= startOfTodaySec) {
            return Bucket.TODAY;
        }
        cal.add(Calendar.DAY_OF_YEAR, -6);
        long startOfWeekSec = cal.getTimeInMillis() / 1000L;
        if (timestampSec >= startOfWeekSec) {
            return Bucket.THIS_WEEK;
        }
        return Bucket.EARLIER;
    }

    @NonNull
    public static List<ListItem> groupByDate(
            @Nullable List<LocalBookmarkEntry> sortedEntries,
            @NonNull LocalBookmarksManager.SortOrder sortOrder,
            long nowMillis,
            @NonNull TimeZone timeZone
    ) {
        ArrayList<ListItem> out = new ArrayList<>();
        if (sortedEntries == null || sortedEntries.isEmpty()) {
            return out;
        }
        boolean useMessageDate = sortOrder == LocalBookmarksManager.SortOrder.MESSAGE_DATE_DESC
                || sortOrder == LocalBookmarksManager.SortOrder.MESSAGE_DATE_ASC;
        Bucket lastBucket = null;
        for (int i = 0; i < sortedEntries.size(); i++) {
            LocalBookmarkEntry entry = sortedEntries.get(i);
            if (entry == null) {
                continue;
            }
            long tsSec = useMessageDate
                    ? entry.messageDate
                    : (entry.createdAt > 0L ? entry.createdAt / 1000L : entry.messageDate);
            Bucket bucket = bucketForTimestampSec(tsSec, nowMillis, timeZone);
            if (bucket != lastBucket) {
                out.add(ListItem.header(bucket));
                lastBucket = bucket;
            }
            out.add(ListItem.entry(entry));
        }
        return out;
    }
}
