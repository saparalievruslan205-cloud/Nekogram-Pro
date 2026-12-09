package tw.nekomimi.nekogram.bookmarks;

import org.junit.Test;

import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.List;
import java.util.TimeZone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

public class BookmarkDateGroupingTest {

    @Test
    public void classifiesTimestampsIntoTodayThisWeekAndEarlier() {
        TimeZone utc = TimeZone.getTimeZone("UTC");
        Calendar cal = Calendar.getInstance(utc);
        cal.set(2026, Calendar.APRIL, 15, 14, 30, 0);
        cal.set(Calendar.MILLISECOND, 0);
        long nowMs = cal.getTimeInMillis();
        long nowSec = nowMs / 1000L;

        // Same day
        assertEquals(BookmarkDateGrouping.Bucket.TODAY, BookmarkDateGrouping.bucketForTimestampSec(nowSec - 3600, nowMs, utc));
        // Yesterday (1 day ago)
        assertEquals(BookmarkDateGrouping.Bucket.THIS_WEEK, BookmarkDateGrouping.bucketForTimestampSec(nowSec - 86400, nowMs, utc));
        // 6 days ago (still within 7-day window)
        assertEquals(BookmarkDateGrouping.Bucket.THIS_WEEK, BookmarkDateGrouping.bucketForTimestampSec(nowSec - 6 * 86400L, nowMs, utc));
        // 8 days ago -> earlier
        assertEquals(BookmarkDateGrouping.Bucket.EARLIER, BookmarkDateGrouping.bucketForTimestampSec(nowSec - 8 * 86400L, nowMs, utc));
        // Invalid / zero timestamp -> earlier
        assertEquals(BookmarkDateGrouping.Bucket.EARLIER, BookmarkDateGrouping.bucketForTimestampSec(0L, nowMs, utc));
    }

    @Test
    public void groupsSortedEntriesWithSectionHeadersAndStableIds() {
        TimeZone utc = TimeZone.getTimeZone("UTC");
        Calendar cal = Calendar.getInstance(utc);
        cal.set(2026, Calendar.APRIL, 15, 14, 30, 0);
        cal.set(Calendar.MILLISECOND, 0);
        long nowMs = cal.getTimeInMillis();
        int nowSec = (int) (nowMs / 1000L);

        LocalBookmarkEntry today1 = new LocalBookmarkEntry(0, -1001L, 0L, 10, nowMs - 10_000L, nowSec - 10, "A", "today 1", LocalBookmarkEntry.ContentType.TEXT, "");
        LocalBookmarkEntry today2 = new LocalBookmarkEntry(0, -1001L, 0L, 11, nowMs - 20_000L, nowSec - 20, "B", "today 2", LocalBookmarkEntry.ContentType.MEDIA, "");
        LocalBookmarkEntry week1 = new LocalBookmarkEntry(0, -1001L, 0L, 12, nowMs - 2 * 86400_000L, nowSec - 2 * 86400, "C", "week 1", LocalBookmarkEntry.ContentType.FILE, "");
        LocalBookmarkEntry old1 = new LocalBookmarkEntry(0, -1001L, 0L, 13, nowMs - 20 * 86400_000L, nowSec - 20 * 86400, "D", "old 1", LocalBookmarkEntry.ContentType.LINK, "");

        List<BookmarkDateGrouping.ListItem> items = BookmarkDateGrouping.groupByDate(
                Arrays.asList(today1, today2, week1, old1),
                LocalBookmarksManager.SortOrder.ADDED_DESC,
                nowMs,
                utc
        );

        // Expect: [TODAY header, today1, today2, THIS_WEEK header, week1, EARLIER header, old1]
        assertEquals(7, items.size());
        assertTrue(items.get(0).isHeader);
        assertEquals(BookmarkDateGrouping.Bucket.TODAY, items.get(0).bucket);
        assertFalse(items.get(1).isHeader);
        assertEquals(10, items.get(1).entry.messageId);
        assertEquals(11, items.get(2).entry.messageId);
        assertTrue(items.get(3).isHeader);
        assertEquals(BookmarkDateGrouping.Bucket.THIS_WEEK, items.get(3).bucket);
        assertEquals(12, items.get(4).entry.messageId);
        assertTrue(items.get(5).isHeader);
        assertEquals(BookmarkDateGrouping.Bucket.EARLIER, items.get(5).bucket);
        assertEquals(13, items.get(6).entry.messageId);

        // Distinct stable IDs across headers and entries
        assertNotEquals(items.get(0).stableId(), items.get(3).stableId());
        assertNotEquals(items.get(1).stableId(), items.get(2).stableId());

        // Empty list returns empty
        assertTrue(BookmarkDateGrouping.groupByDate(Collections.emptyList(), LocalBookmarksManager.SortOrder.ADDED_DESC, nowMs, utc).isEmpty());
    }
}
