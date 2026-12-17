package org.telegram.ui;

import java.util.Arrays;
import java.util.function.IntToLongFunction;

/** Folder identity and return position owned by one dialogs page, never by a chat picker. */
final class DialogsFolderState {
    static final int MAX_FALLBACK_NEIGHBORS = 6;

    private int filterId = -1;
    private int scrollPosition = -1;
    private int scrollOffset;
    private long scrollDialogId;
    private long[] fallbackDialogIds;

    int getFilterId() {
        return filterId;
    }

    void selectFilter(int id) {
        if (filterId != id) {
            filterId = id;
            clearScroll();
        }
    }

    // Entries retain controller indices; -1 marks a hidden or unavailable folder.
    int resolveFilterIndex(int[] availableFilterIds) {
        int first = -1;
        for (int i = 0; i < availableFilterIds.length; i++) {
            if (availableFilterIds[i] < 0) {
                continue;
            }
            if (first < 0) {
                first = i;
            }
            if (availableFilterIds[i] == filterId) {
                return i;
            }
        }
        selectFilter(first < 0 ? -1 : availableFilterIds[first]);
        return first;
    }

    void saveScroll(int position, int offset, long dialogId) {
        saveScroll(position, offset, dialogId, null);
    }

    void saveScroll(int position, int offset, long dialogId, long[] fallbackIds) {
        // Keep the pre-navigation anchor through repeated background updates.
        if (scrollPosition < 0 && position >= 0) {
            scrollPosition = position;
            scrollOffset = offset;
            scrollDialogId = dialogId;
            fallbackDialogIds = fallbackIds != null && fallbackIds.length > 0
                    ? Arrays.copyOf(fallbackIds, fallbackIds.length)
                    : null;
        }
    }

    /**
     * Collects neighboring dialog IDs around {@code anchorPosition} so scroll restoration can
     * anchor on the closest remaining neighbor if the primary dialog disappears (for example,
     * after being marked read in unread-only mode). Prefers dialogs immediately below the anchor
     * (which slide into its visual slot), then dialogs immediately above.
     */
    static long[] collectFallbackDialogIds(
            int anchorPosition,
            int itemCount,
            IntToLongFunction dialogIdAtPosition
    ) {
        if (anchorPosition < 0 || itemCount <= 0 || dialogIdAtPosition == null) {
            return null;
        }
        long primaryId = anchorPosition < itemCount ? dialogIdAtPosition.applyAsLong(anchorPosition) : 0;
        long[] buffer = new long[MAX_FALLBACK_NEIGHBORS * 2];
        int count = 0;
        int belowCollected = 0;
        for (int i = anchorPosition + 1; i < itemCount && belowCollected < MAX_FALLBACK_NEIGHBORS; i++) {
            long id = dialogIdAtPosition.applyAsLong(i);
            if (id != 0 && id != primaryId && !containsId(buffer, count, id)) {
                buffer[count++] = id;
                belowCollected++;
            }
        }
        int aboveCollected = 0;
        for (int i = anchorPosition - 1; i >= 0 && aboveCollected < MAX_FALLBACK_NEIGHBORS; i--) {
            long id = dialogIdAtPosition.applyAsLong(i);
            if (id != 0 && id != primaryId && !containsId(buffer, count, id)) {
                buffer[count++] = id;
                aboveCollected++;
            }
        }
        return count > 0 ? Arrays.copyOf(buffer, count) : null;
    }

    private static boolean containsId(long[] ids, int length, long target) {
        for (int i = 0; i < length; i++) {
            if (ids[i] == target) {
                return true;
            }
        }
        return false;
    }

    int getScrollOffset() {
        return scrollOffset;
    }

    int resolveScrollPosition(int itemCount, IntToLongFunction dialogIdAtPosition) {
        if (scrollPosition < 0 || itemCount <= 0) {
            return -1;
        }
        if (scrollDialogId != 0 || (fallbackDialogIds != null && fallbackDialogIds.length > 0)) {
            int bestFallbackRank = Integer.MAX_VALUE;
            int bestFallbackPos = -1;
            for (int i = 0; i < itemCount; i++) {
                long id = dialogIdAtPosition.applyAsLong(i);
                if (id == 0) {
                    continue;
                }
                if (scrollDialogId != 0 && id == scrollDialogId) {
                    return i;
                }
                if (fallbackDialogIds != null) {
                    for (int r = 0; r < fallbackDialogIds.length && r < bestFallbackRank; r++) {
                        if (fallbackDialogIds[r] == id) {
                            bestFallbackRank = r;
                            bestFallbackPos = i;
                            break;
                        }
                    }
                }
            }
            if (bestFallbackPos >= 0) {
                return bestFallbackPos;
            }
        }
        return Math.min(scrollPosition, itemCount - 1);
    }

    void clearScroll() {
        scrollPosition = -1;
        scrollDialogId = 0;
        fallbackDialogIds = null;
    }
}
