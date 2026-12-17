package org.telegram.ui;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;

/**
 * A contiguous, resident sliding window over the paged gallery for {@link PhotoViewer}.
 * <ul>
 *     <li>Preloads the current and neighbouring pages with priority in the swipe direction.</li>
 *     <li>Never inserts {@code null} entries and never triggers synchronous MediaStore I/O on UI.</li>
 *     <li>Preserves the relative order and identity of already-resolved entries while the viewer
 *     is open, preventing duplicates or jumps if MediaStore changes in the background.</li>
 * </ul>
 * Only PhotoViewer moves the window, together with its current and pending indices.
 */
public final class PagedGalleryPhotoList extends AbstractList<Object> implements PhotoViewer.SharedLocalsList {
    private static final int RADIUS = 32;
    private static final int FORWARD_RADIUS = 48;
    private static final int BACKWARD_RADIUS = 24;
    private static final int PREFETCH = 8;
    private static final int PREFETCH_PAGE_STEP = 64;

    public interface Lookup {
        Object get(int position);
    }

    public interface Position {
        int find(Object entry);
    }

    private final Lookup lookup;
    private final Position position;
    private ArrayList<Object> photos = new ArrayList<>();
    private int lastAnchor = -1;
    private int swipeDirection = 1; // +1 forward (right), -1 backward (left)

    public PagedGalleryPhotoList(Object clicked, Lookup lookup, Position position) {
        this.lookup = lookup;
        this.position = position;
        if (clicked != null) {
            photos.add(clicked);
            center(0);
        }
    }

    @Override
    public Object get(int index) {
        return photos.get(index);
    }

    @Override
    public int size() {
        return photos.size();
    }

    public int gridPosition(int index) {
        if (position == null || index < 0 || index >= photos.size()) {
            return -1;
        }
        Object entry = photos.get(index);
        return entry == null ? -1 : position.find(entry);
    }

    public int getSwipeDirection() {
        return swipeDirection;
    }

    /** Returns the new local index of the very same photo, even after MediaStore inserts. */
    public int center(int index) {
        if (lookup == null || index < 0 || index >= photos.size()) {
            return index;
        }
        int anchor = gridPosition(index);
        if (anchor < 0) {
            return index;
        }
        if (lastAnchor >= 0 && anchor != lastAnchor) {
            swipeDirection = anchor > lastAnchor ? 1 : -1;
        }
        lastAnchor = anchor;

        boolean nearLeft = index <= PREFETCH;
        boolean nearRight = index + PREFETCH >= photos.size() - 1;
        if (!nearLeft && !nearRight) {
            // Still prefetch ahead in the active swipe direction if the far edge is approaching.
            prefetchAhead(anchor, swipeDirection);
            return index;
        }

        Object current = photos.get(index);
        if (current == null) {
            return index;
        }

        int rightRadius = swipeDirection >= 0 ? FORWARD_RADIUS : BACKWARD_RADIUS;
        int leftRadius = swipeDirection < 0 ? FORWARD_RADIUS : BACKWARD_RADIUS;

        IdentityHashMap<Object, Boolean> seen = new IdentityHashMap<>(rightRadius + leftRadius + 2);
        seen.put(current, Boolean.TRUE);

        ArrayList<Object> right = new ArrayList<>(rightRadius);
        ArrayList<Object> left = new ArrayList<>(leftRadius);

        // Expand in the swipe direction first so async page requests prioritize the user's trajectory.
        if (swipeDirection >= 0) {
            int reachedRight = expandRight(index, anchor, rightRadius, seen, right);
            prefetchAhead(anchor + reachedRight, 1);
            expandLeft(index, anchor, leftRadius, seen, left);
        } else {
            int reachedLeft = expandLeft(index, anchor, leftRadius, seen, left);
            prefetchAhead(anchor - reachedLeft, -1);
            expandRight(index, anchor, rightRadius, seen, right);
        }

        Collections.reverse(left);
        ArrayList<Object> next = new ArrayList<>(left.size() + 1 + right.size());
        next.addAll(left);
        int local = next.size();
        next.add(current);
        next.addAll(right);
        photos = next;
        return local;
    }

    private int expandRight(int index, int anchor, int maxRadius, IdentityHashMap<Object, Boolean> seen, ArrayList<Object> out) {
        int reached = 0;
        for (int distance = 1; distance <= maxRadius; distance++) {
            Object entry = resolve(index + distance, anchor + distance);
            if (entry == null) {
                break;
            }
            if (seen.put(entry, Boolean.TRUE) == null) {
                out.add(entry);
            }
            reached = distance;
        }
        return reached;
    }

    private int expandLeft(int index, int anchor, int maxRadius, IdentityHashMap<Object, Boolean> seen, ArrayList<Object> out) {
        int reached = 0;
        for (int distance = 1; distance <= maxRadius && distance <= anchor; distance++) {
            Object entry = resolve(index - distance, anchor - distance);
            if (entry == null) {
                break;
            }
            if (seen.put(entry, Boolean.TRUE) == null) {
                out.add(entry);
            }
            reached = distance;
        }
        return reached;
    }

    private void prefetchAhead(int edgeAnchor, int direction) {
        int nextPos = edgeAnchor + direction;
        if (nextPos >= 0) {
            // Trigger async page load for the immediate next page if not yet cached.
            if (lookup.get(nextPos) != null) {
                int nextPagePos = edgeAnchor + direction * PREFETCH_PAGE_STEP;
                if (nextPagePos >= 0) {
                    lookup.get(nextPagePos);
                }
            }
        }
    }

    private Object resolve(int oldIndex, int gridIndex) {
        if (gridIndex < 0) {
            return null;
        }
        // Preserve edits and fixed order on the viewer's pinned entries, even if the page LRU evicted them.
        if (oldIndex >= 0 && oldIndex < photos.size() && gridPosition(oldIndex) == gridIndex) {
            return photos.get(oldIndex);
        }
        return lookup.get(gridIndex);
    }
}
