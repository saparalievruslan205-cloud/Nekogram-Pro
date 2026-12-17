package org.telegram.utils.gallery;

/**
 * When an update runs after MediaStore change notifications, which come in bursts (a photo is
 * inserted pending, then published; an import notifies for every file). Times in milliseconds.
 * <p>
 * Cheap (incremental) updates: the first change runs soon, later ones join the planned update, and
 * a stream of changes gets at most one update per {@link #minInterval}. Full scans: one update
 * after the burst is over, as the gallery always did.
 */
public final class GalleryChangeScheduler {

    private final long firstDelay;
    private final long minInterval;
    private final long quietDelay;

    private long scheduledAt = -1;
    private long lastRunAt = Long.MIN_VALUE / 2;

    public GalleryChangeScheduler(long firstDelay, long minInterval, long quietDelay) {
        this.firstDelay = firstDelay;
        this.minInterval = minInterval;
        this.quietDelay = quietDelay;
    }

    /** @return the time the update should run at: the caller posts it there, replacing an earlier post */
    public long onChange(long now, boolean cheapUpdates) {
        if (!cheapUpdates) {
            scheduledAt = now + quietDelay;
            return scheduledAt;
        }
        if (scheduledAt < 0) {
            scheduledAt = Math.max(now + firstDelay, lastRunAt + minInterval);
        }
        return scheduledAt;
    }

    public void onRun(long now) {
        scheduledAt = -1;
        lastRunAt = now;
    }

    public void cancel() {
        scheduledAt = -1;
    }

    public boolean isScheduled() {
        return scheduledAt >= 0;
    }
}
