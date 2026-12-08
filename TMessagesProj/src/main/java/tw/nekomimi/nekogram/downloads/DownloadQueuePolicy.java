package tw.nekomimi.nekogram.downloads;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pure, testable queue ordering, state classification, and pause/resume policy
 * for Nekogram Pro's Download Queue Manager.
 */
public final class DownloadQueuePolicy {

    public static final int LOADER_STATE_IDLE = 0;
    public static final int LOADER_STATE_ACTIVE = 1;
    public static final int LOADER_STATE_QUEUED = 2;
    public static final int LOADER_STATE_STARTING = 3;

    public static final int FAIL_REASON_CANCELLED = 1;

    private DownloadQueuePolicy() {
    }

    public enum ItemState {
        ACTIVE,
        QUEUED,
        PAUSED
    }

    public static final class QueueSummary {
        public final int totalCount;
        public final int activeCount;
        public final int queuedCount;
        public final int pausedCount;
        public final boolean allPaused;

        public QueueSummary(int activeCount, int queuedCount, int pausedCount) {
            this.activeCount = Math.max(0, activeCount);
            this.queuedCount = Math.max(0, queuedCount);
            this.pausedCount = Math.max(0, pausedCount);
            this.totalCount = this.activeCount + this.queuedCount + this.pausedCount;
            this.allPaused = this.totalCount > 0 && this.activeCount == 0 && this.queuedCount == 0;
        }

        public boolean hasRunningDownloads() {
            return activeCount > 0 || queuedCount > 0;
        }

        public boolean isEmpty() {
            return totalCount == 0;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof QueueSummary)) return false;
            QueueSummary that = (QueueSummary) o;
            return totalCount == that.totalCount
                    && activeCount == that.activeCount
                    && queuedCount == that.queuedCount
                    && pausedCount == that.pausedCount
                    && allPaused == that.allPaused;
        }

        @Override
        public int hashCode() {
            int result = activeCount;
            result = 31 * result + queuedCount;
            result = 31 * result + pausedCount;
            return result;
        }

        @Override
        public String toString() {
            return "QueueSummary{total=" + totalCount
                    + ", active=" + activeCount
                    + ", queued=" + queuedCount
                    + ", paused=" + pausedCount
                    + ", allPaused=" + allPaused + '}';
        }
    }

    public static String documentKey(int dcId, long documentId, String fallbackFileName) {
        if (documentId != 0L) {
            return dcId + "_" + documentId;
        }
        if (fallbackFileName != null && !fallbackFileName.isEmpty()) {
            return fallbackFileName;
        }
        return null;
    }

    /**
     * Moves the element at {@code index} to the front of {@code queue} (index 0).
     *
     * @return {@code true} if the order changed ({@code index > 0}), {@code false} otherwise.
     */
    public static <T> boolean moveIndexToFront(List<T> queue, int index) {
        if (queue == null || index <= 0 || index >= queue.size()) {
            return false;
        }
        T item = queue.remove(index);
        queue.add(0, item);
        return true;
    }

    /**
     * Moves the first matching element in {@code queue} to index 0.
     *
     * @return {@code true} if the order changed, {@code false} if missing or already first.
     */
    public static <T> boolean moveToFront(List<T> queue, T item) {
        if (queue == null || item == null) {
            return false;
        }
        int index = queue.indexOf(item);
        return moveIndexToFront(queue, index);
    }

    /**
     * Swaps elements at {@code index1} and {@code index2} if both are within bounds and distinct.
     */
    public static <T> boolean swapItems(List<T> queue, int index1, int index2) {
        if (queue == null || index1 == index2 || index1 < 0 || index2 < 0
                || index1 >= queue.size() || index2 >= queue.size()) {
            return false;
        }
        T first = queue.get(index1);
        queue.set(index1, queue.get(index2));
        queue.set(index2, first);
        return true;
    }

    public static ItemState classifyItem(boolean isPausedFlag, int loaderState, int assignedActiveSoFar, int maxActiveHint) {
        if (isPausedFlag || loaderState == LOADER_STATE_IDLE) {
            return ItemState.PAUSED;
        }
        if (loaderState == LOADER_STATE_ACTIVE) {
            return ItemState.ACTIVE;
        }
        if (loaderState == LOADER_STATE_QUEUED) {
            return ItemState.QUEUED;
        }
        int limit = Math.max(1, maxActiveHint);
        return assignedActiveSoFar < limit ? ItemState.ACTIVE : ItemState.QUEUED;
    }

    public static List<ItemState> classifyQueue(List<Boolean> pausedFlags, List<Integer> loaderStates, int maxActiveHint) {
        if (pausedFlags == null || loaderStates == null) {
            return Collections.emptyList();
        }
        int count = Math.min(pausedFlags.size(), loaderStates.size());
        if (count == 0) {
            return Collections.emptyList();
        }
        List<ItemState> result = new ArrayList<>(count);
        int activeCount = 0;
        for (int i = 0; i < count; i++) {
            boolean paused = Boolean.TRUE.equals(pausedFlags.get(i));
            int loaderState = loaderStates.get(i) != null ? loaderStates.get(i) : LOADER_STATE_IDLE;
            if (!paused && loaderState == LOADER_STATE_ACTIVE) {
                activeCount++;
            }
        }
        int assignedActive = activeCount;
        for (int i = 0; i < count; i++) {
            boolean paused = Boolean.TRUE.equals(pausedFlags.get(i));
            int loaderState = loaderStates.get(i) != null ? loaderStates.get(i) : LOADER_STATE_IDLE;
            ItemState state = classifyItem(paused, loaderState, assignedActive, maxActiveHint);
            if (state == ItemState.ACTIVE && loaderState == LOADER_STATE_STARTING) {
                assignedActive++;
            }
            result.add(state);
        }
        return result;
    }

    public static QueueSummary summarizeStates(Collection<ItemState> states) {
        if (states == null || states.isEmpty()) {
            return new QueueSummary(0, 0, 0);
        }
        int active = 0;
        int queued = 0;
        int paused = 0;
        for (ItemState state : states) {
            if (state == ItemState.ACTIVE) {
                active++;
            } else if (state == ItemState.QUEUED) {
                queued++;
            } else if (state == ItemState.PAUSED) {
                paused++;
            }
        }
        return new QueueSummary(active, queued, paused);
    }

    public static long computeSpeedBytesPerSec(long previousBytes, long previousTimeMs, long currentBytes, long currentTimeMs) {
        long dt = currentTimeMs - previousTimeMs;
        long db = currentBytes - previousBytes;
        if (dt <= 0L || db <= 0L) {
            return 0L;
        }
        if (db > Long.MAX_VALUE / 1000L) {
            return (db / dt) * 1000L;
        }
        return (db * 1000L) / dt;
    }

    public static int computeProgressPercent(long downloadedBytes, long totalBytes) {
        if (totalBytes <= 0L || downloadedBytes <= 0L) {
            return 0;
        }
        if (downloadedBytes >= totalBytes) {
            return 100;
        }
        return (int) Math.min(100L, Math.max(0L, (downloadedBytes * 100L) / totalBytes));
    }

    /**
     * Thread-safe state tracker for paused queue items, global pause flag, and
     * suppression of asynchronous pause-triggered {@code reason == 1} cancel callbacks
     * (including fast pause-then-resume races).
     */
    public static final class QueueState {
        private final Object lock = new Object();
        private final Set<String> pausedKeys = new LinkedHashSet<>();
        private final Map<String, Integer> pendingPauseCancels = new HashMap<>();
        private boolean queuePaused;

        public List<String> pauseAll(List<String> keys) {
            List<String> paused = new ArrayList<>();
            synchronized (lock) {
                if (keys != null) {
                    for (String key : keys) {
                        if (key != null && !key.isEmpty()) {
                            pausedKeys.add(key);
                            paused.add(key);
                        }
                    }
                }
                queuePaused = !paused.isEmpty();
            }
            return paused;
        }

        public List<String> resumeAll(List<String> keys) {
            List<String> toResume = new ArrayList<>();
            synchronized (lock) {
                queuePaused = false;
                if (keys != null) {
                    for (String key : keys) {
                        if (key != null && !key.isEmpty()) {
                            pausedKeys.remove(key);
                            toResume.add(key);
                        }
                    }
                }
                pausedKeys.clear();
            }
            return toResume;
        }

        public boolean pauseItem(String key, Collection<String> allQueueKeys) {
            if (key == null || key.isEmpty()) {
                return false;
            }
            synchronized (lock) {
                pausedKeys.add(key);
                updateGlobalPausedFlagLocked(allQueueKeys);
                return true;
            }
        }

        public void resumeItem(String key) {
            synchronized (lock) {
                if (key != null && !key.isEmpty()) {
                    pausedKeys.remove(key);
                }
                queuePaused = false;
            }
        }

        public <T> boolean prioritizeItem(List<T> queue, int index, String key) {
            if (queue == null || index < 0 || index >= queue.size()) {
                return false;
            }
            moveIndexToFront(queue, index);
            resumeItem(key);
            return true;
        }

        public void removeItem(String key, Collection<String> remainingQueueKeys) {
            synchronized (lock) {
                if (key != null && !key.isEmpty()) {
                    pausedKeys.remove(key);
                    pendingPauseCancels.remove(key);
                }
                if (remainingQueueKeys == null || remainingQueueKeys.isEmpty()) {
                    queuePaused = false;
                } else {
                    updateGlobalPausedFlagLocked(remainingQueueKeys);
                }
            }
        }

        public void clearItem(String key) {
            if (key == null || key.isEmpty()) {
                return;
            }
            synchronized (lock) {
                pausedKeys.remove(key);
                pendingPauseCancels.remove(key);
            }
        }

        public void notePauseCancelDispatched(String key) {
            if (key == null || key.isEmpty()) {
                return;
            }
            synchronized (lock) {
                Integer current = pendingPauseCancels.get(key);
                pendingPauseCancels.put(key, current == null ? 1 : current + 1);
            }
        }

        /**
         * Returns {@code true} if an asynchronous {@code onDownloadFail(msg, reason)} originated
         * from a queue pause (rather than a real failure or explicit user cancellation) and
         * therefore the item must stay in {@code downloadingFiles} and SQLite.
         */
        public boolean consumeIgnoredCancelFailure(String key, int reason) {
            if (reason != FAIL_REASON_CANCELLED || key == null || key.isEmpty()) {
                return false;
            }
            synchronized (lock) {
                Integer pending = pendingPauseCancels.get(key);
                if (pending != null && pending > 0) {
                    if (pending == 1) {
                        pendingPauseCancels.remove(key);
                    } else {
                        pendingPauseCancels.put(key, pending - 1);
                    }
                    return true;
                }
                return pausedKeys.contains(key);
            }
        }

        public boolean isPaused(String key) {
            if (key == null || key.isEmpty()) {
                return false;
            }
            synchronized (lock) {
                return pausedKeys.contains(key);
            }
        }

        public boolean isQueuePausedFlag() {
            synchronized (lock) {
                return queuePaused;
            }
        }

        public Set<String> getPausedKeysSnapshot() {
            synchronized (lock) {
                return new LinkedHashSet<>(pausedKeys);
            }
        }

        public void retainKeys(Collection<String> validKeys) {
            synchronized (lock) {
                if (validKeys == null || validKeys.isEmpty()) {
                    pausedKeys.clear();
                    pendingPauseCancels.clear();
                    queuePaused = false;
                    return;
                }
                Set<String> validSet = new LinkedHashSet<>(validKeys);
                pausedKeys.retainAll(validSet);
                pendingPauseCancels.keySet().retainAll(validSet);
                updateGlobalPausedFlagLocked(validSet);
            }
        }

        public void clear() {
            synchronized (lock) {
                pausedKeys.clear();
                pendingPauseCancels.clear();
                queuePaused = false;
            }
        }

        private void updateGlobalPausedFlagLocked(Collection<String> allQueueKeys) {
            if (allQueueKeys == null || allQueueKeys.isEmpty()) {
                queuePaused = false;
                return;
            }
            boolean hasAnyKey = false;
            for (String k : allQueueKeys) {
                if (k == null || k.isEmpty()) {
                    continue;
                }
                hasAnyKey = true;
                if (!pausedKeys.contains(k)) {
                    queuePaused = false;
                    return;
                }
            }
            queuePaused = hasAnyKey;
        }
    }
}
