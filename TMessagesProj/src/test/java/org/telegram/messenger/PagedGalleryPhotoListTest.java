package org.telegram.messenger;

import org.junit.Test;
import org.telegram.ui.PagedGalleryPhotoList;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

public class PagedGalleryPhotoListTest {

    @Test
    public void nullClickedOrCallbacksNeverCrashOrExposeNullEntries() {
        PagedGalleryPhotoList empty = new PagedGalleryPhotoList(null, pos -> "x", entry -> 0);
        assertEquals(0, empty.size());
        assertEquals(-1, empty.gridPosition(0));
        assertEquals(0, empty.center(0));

        PagedGalleryPhotoList noCallbacks = new PagedGalleryPhotoList("item0", null, null);
        assertEquals(1, noCallbacks.size());
        assertEquals("item0", noCallbacks.get(0));
        assertEquals(-1, noCallbacks.gridPosition(0));
        assertEquals(0, noCallbacks.center(0));
    }

    @Test
    public void stopsAtCacheMissWithoutInsertingNullsAndExpandsWhenPageArrives() {
        List<String> backing = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            backing.add("photo_" + i);
        }
        Map<Integer, String> resident = new HashMap<>();
        for (int i = 0; i < 20; i++) {
            resident.put(i, backing.get(i));
        }
        List<Integer> lookupCalls = new ArrayList<>();
        PagedGalleryPhotoList window = new PagedGalleryPhotoList(
                backing.get(10),
                pos -> {
                    lookupCalls.add(pos);
                    return resident.get(pos);
                },
                entry -> backing.indexOf(entry)
        );
        assertEquals(20, window.size());
        for (int i = 0; i < window.size(); i++) {
            assertNotNull("Window must never contain null", window.get(i));
        }
        assertTrue("Cache miss at edge must trigger async lookup for position 20", lookupCalls.contains(20));

        // Simulate next page arriving and re-centering at the right edge.
        for (int i = 20; i < 100; i++) {
            resident.put(i, backing.get(i));
        }
        int newLocal = window.center(window.size() - 1);
        assertEquals("photo_19", window.get(newLocal));
        assertTrue("Window must expand forward once page arrives", window.size() > 20);
        assertEquals("photo_20", window.get(newLocal + 1));
    }

    @Test
    public void prioritizesExpansionAndPrefetchInSwipeDirection() {
        List<String> backing = new ArrayList<>();
        for (int i = 0; i < 300; i++) {
            backing.add("photo_" + i);
        }
        List<Integer> lookupOrder = new ArrayList<>();
        PagedGalleryPhotoList window = new PagedGalleryPhotoList(
                backing.get(150),
                pos -> {
                    lookupOrder.add(pos);
                    return pos >= 0 && pos < backing.size() ? backing.get(pos) : null;
                },
                entry -> backing.indexOf(entry)
        );
        int local150 = window.indexOf("photo_150");
        assertTrue(local150 >= 0);

        // Swipe backward (left) near the left edge.
        lookupOrder.clear();
        int movedLeft = window.center(Math.max(0, local150 - 20));
        assertEquals(-1, window.getSwipeDirection());
        assertFalse(lookupOrder.isEmpty());
        int anchorAfterLeft = window.gridPosition(movedLeft);
        assertTrue("First lookup after swiping left should prioritize left direction",
                lookupOrder.get(0) < anchorAfterLeft);

        // Swipe forward (right) near the right edge.
        lookupOrder.clear();
        int movedRight = window.center(window.size() - 1);
        assertEquals(1, window.getSwipeDirection());
        assertFalse(lookupOrder.isEmpty());
        int anchorAfterRight = window.gridPosition(movedRight);
        assertTrue("First lookup after swiping right should prioritize right direction",
                lookupOrder.get(0) > anchorAfterRight);
    }

    @Test
    public void preservesOrderAndAvoidsDuplicatesWhenBackingListShifts() {
        List<Object> backing = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            backing.add(new Object());
        }
        Object clicked = backing.get(20);
        PagedGalleryPhotoList window = new PagedGalleryPhotoList(
                clicked,
                pos -> pos >= 0 && pos < backing.size() ? backing.get(pos) : null,
                backing::indexOf
        );
        // Simulate MediaStore inserting 5 new photos at the front while viewer is open.
        for (int i = 0; i < 5; i++) {
            backing.add(0, new Object());
        }
        int local = window.indexOf(clicked);
        int updatedLocal = window.center(local);
        assertSame("Same photo object must stay at returned local index", clicked, window.get(updatedLocal));

        IdentityHashMap<Object, Boolean> unique = new IdentityHashMap<>();
        for (int i = 0; i < window.size(); i++) {
            Object item = window.get(i);
            assertNotNull(item);
            assertNull("Window must never contain duplicate entries", unique.put(item, Boolean.TRUE));
        }
    }

    @Test
    public void keepsPinnedEntryInstanceEvenWhenLookupReturnsDifferentCopy() {
        Object pinnedNeighbor = new Object();
        List<Object> backing = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            backing.add(i == 11 ? pinnedNeighbor : new Object());
        }
        HashSet<Integer> returnFreshCopy = new HashSet<>();
        PagedGalleryPhotoList window = new PagedGalleryPhotoList(
                backing.get(10),
                pos -> {
                    if (pos < 0 || pos >= backing.size()) return null;
                    if (returnFreshCopy.contains(pos)) return new Object();
                    return backing.get(pos);
                },
                entry -> backing.indexOf(entry)
        );
        // Even if lookup would return a new copy after LRU eviction, the window keeps pinnedNeighbor
        // as long as position 11 remains within the resident window radius.
        returnFreshCopy.add(11);
        int local18 = window.indexOf(backing.get(18));
        assertTrue(local18 >= 0);
        int moved = window.center(local18);
        assertTrue(moved >= 0);
        boolean foundPinned = false;
        for (int i = 0; i < window.size(); i++) {
            if (window.get(i) == pinnedNeighbor) {
                foundPinned = true;
                break;
            }
        }
        assertTrue("Pinned neighbor entry must be preserved across recentering", foundPinned);
    }
}
