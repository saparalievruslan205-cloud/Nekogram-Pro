package tw.nekomimi.nekogram.playback;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.Utilities;
import org.telegram.tgnet.TLRPC;

import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executor;

/**
 * Thread-safe local LRU store for remembering playback positions of long video and audio messages.
 */
public class MediaPlaybackResumeStore {

    public static final String PREFS_NAME = "pro_media_resume_store";
    public static final String KEY_ENABLED = "enabled";
    public static final String KEY_ENTRIES_JSON = "entries_json";

    public static final int MAX_ENTRIES = 500;
    public static final long MIN_DURATION_MS = 3 * 60 * 1000L;
    public static final long MIN_SAVE_POSITION_MS = 10_000L;
    public static final float MIN_SAVE_POSITION_RATIO = 0.03f;
    public static final float COMPLETION_THRESHOLD_RATIO = 0.95f;
    public static final long COMPLETION_REMAINING_MS = 15_000L;
    public static final long RESUME_BACKOFF_MS = 2_000L;
    public static final long DISK_FLUSH_INTERVAL_MS = 5_000L;
    public static final long MAX_ENTRY_AGE_MS = 90L * 24L * 60L * 60L * 1000L;

    public interface Clock {
        long elapsedRealtimeMs();
        long currentTimeMs();
    }

    private static final Clock SYSTEM_CLOCK = new Clock() {
        @Override
        public long elapsedRealtimeMs() {
            return SystemClock.elapsedRealtime();
        }

        @Override
        public long currentTimeMs() {
            return System.currentTimeMillis();
        }
    };

    private static final Executor DEFAULT_EXECUTOR = command -> {
        if (Utilities.globalQueue != null) {
            Utilities.globalQueue.postRunnable(command);
        } else {
            command.run();
        }
    };

    public static final class Entry {
        public final long positionMs;
        public final long durationMs;
        public final long updatedAtMs;

        public Entry(long positionMs, long durationMs, long updatedAtMs) {
            this.positionMs = positionMs;
            this.durationMs = durationMs;
            this.updatedAtMs = updatedAtMs;
        }
    }

    private static volatile MediaPlaybackResumeStore instance;

    public static MediaPlaybackResumeStore getInstance() {
        MediaPlaybackResumeStore local = instance;
        if (local == null) {
            synchronized (MediaPlaybackResumeStore.class) {
                local = instance;
                if (local == null) {
                    instance = local = new MediaPlaybackResumeStore(null, MAX_ENTRIES, SYSTEM_CLOCK, DEFAULT_EXECUTOR, true);
                }
            }
        }
        return local;
    }

    private final Object lock = new Object();
    private final Object persistWriteLock = new Object();
    private final int maxEntries;
    private final Clock clock;
    private final Executor persistExecutor;
    private final boolean lazyResolvePrefs;
    private final LinkedHashMap<String, Entry> entries;

    private SharedPreferences preferences;
    private boolean loaded;
    private boolean enabled = true;
    private boolean enabledOverriddenBeforeLoad;
    private boolean dirty;
    private long lastDiskFlushElapsedMs = Long.MIN_VALUE;
    private long writeGeneration;
    private volatile long latestQueuedGeneration;

    public MediaPlaybackResumeStore(SharedPreferences preferences, int maxEntries, Clock clock, Executor persistExecutor) {
        this(preferences, maxEntries, clock, persistExecutor, false);
    }

    private MediaPlaybackResumeStore(SharedPreferences preferences, int maxEntries, Clock clock, Executor persistExecutor, boolean lazyResolvePrefs) {
        this.preferences = preferences;
        this.maxEntries = Math.max(1, maxEntries);
        this.clock = clock != null ? clock : SYSTEM_CLOCK;
        this.persistExecutor = persistExecutor != null ? persistExecutor : DEFAULT_EXECUTOR;
        this.lazyResolvePrefs = lazyResolvePrefs;
        this.entries = new LinkedHashMap<String, Entry>(64, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, MediaPlaybackResumeStore.Entry> eldest) {
                return size() > MediaPlaybackResumeStore.this.maxEntries;
            }
        };
    }

    /**
     * Checks privacy and content eligibility for remembering playback position.
     * Excludes secret chats, self-destructing/view-once media (TTL), unpurchased paid media,
     * sponsored messages, and noforwards/protected messages.
     */
    public static boolean isEligible(MessageObject messageObject) {
        if (messageObject == null) {
            return false;
        }
        if (DialogObject.isEncryptedDialog(messageObject.getDialogId())) {
            return false;
        }
        if (messageObject.isSecretMedia() || messageObject.isSponsored()) {
            return false;
        }
        TLRPC.Message owner = messageObject.messageOwner;
        if (owner != null) {
            if (owner instanceof TLRPC.TL_message_secret) {
                return false;
            }
            if (owner.ttl > 0 || owner.noforwards) {
                return false;
            }
            TLRPC.MessageMedia media = MessageObject.getMedia(owner);
            if (media != null) {
                if (media.ttl_seconds != 0) {
                    return false;
                }
                if (media instanceof TLRPC.TL_messageMediaPaidMedia) {
                    if (media.extended_media == null || media.extended_media.isEmpty()) {
                        return false;
                    }
                    for (int i = 0; i < media.extended_media.size(); i++) {
                        if (media.extended_media.get(i) instanceof TLRPC.TL_messageExtendedMediaPreview) {
                            return false;
                        }
                    }
                }
            }
        }
        if (messageObject.hasPaidMediaPreview() || messageObject.hasExtendedMediaPreview()) {
            return false;
        }
        return true;
    }

    public static String buildKey(MessageObject messageObject) {
        if (!isEligible(messageObject)) {
            return null;
        }
        TLRPC.Document document = messageObject.getDocument();
        long documentId = document != null ? document.id : 0L;
        return buildKey(messageObject.currentAccount, documentId, messageObject.getDialogId(), messageObject.getId());
    }

    public static String buildKey(int account, long documentId, long dialogId, int messageId) {
        if (documentId != 0L) {
            return "doc:" + account + ":" + documentId;
        }
        if (dialogId != 0L || messageId != 0) {
            return "msg:" + account + ":" + dialogId + ":" + messageId;
        }
        return null;
    }

    public static boolean isEligibleDuration(long durationMs) {
        return durationMs >= MIN_DURATION_MS;
    }

    /**
     * Minimum playback position before saving/resuming: max(10s, 3% of duration).
     */
    public static long minSavePositionMs(long durationMs) {
        if (durationMs <= 0L) {
            return MIN_SAVE_POSITION_MS;
        }
        long ratioMs = Math.round(durationMs * (double) MIN_SAVE_POSITION_RATIO);
        return Math.max(MIN_SAVE_POSITION_MS, ratioMs);
    }

    public static boolean isCompleted(long positionMs, long durationMs) {
        if (durationMs <= 0L) {
            return false;
        }
        if (positionMs >= durationMs) {
            return true;
        }
        if (positionMs <= 0L) {
            return false;
        }
        long remainingMs = durationMs - positionMs;
        float ratio = positionMs / (float) durationMs;
        return remainingMs < COMPLETION_REMAINING_MS || ratio >= COMPLETION_THRESHOLD_RATIO;
    }

    public static boolean shouldSavePosition(long positionMs, long durationMs) {
        return isEligibleDuration(durationMs)
                && positionMs >= minSavePositionMs(durationMs)
                && !isCompleted(positionMs, durationMs);
    }

    public static long computeResumePositionMs(long savedPositionMs, long durationMs) {
        if (savedPositionMs < minSavePositionMs(durationMs)) {
            return -1L;
        }
        if (durationMs > 0L) {
            if (!isEligibleDuration(durationMs) || isCompleted(savedPositionMs, durationMs)) {
                return -1L;
            }
        }
        long targetMs = Math.max(0L, savedPositionMs - RESUME_BACKOFF_MS);
        if (durationMs > 0L && targetMs >= durationMs) {
            return -1L;
        }
        return targetMs;
    }

    public static String formatTimestamp(long positionMs) {
        long clamped = Math.max(0L, positionMs);
        long totalSeconds = clamped / 1000L;
        long hours = totalSeconds / 3600L;
        long minutes = (totalSeconds % 3600L) / 60L;
        long seconds = totalSeconds % 60L;
        if (hours > 0L) {
            return String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds);
        }
        return String.format(Locale.US, "%02d:%02d", minutes, seconds);
    }

    public boolean isEnabled() {
        Runnable persistTask;
        boolean result;
        synchronized (lock) {
            persistTask = ensureLoadedLocked();
            result = enabled;
        }
        dispatchPersist(persistTask);
        return result;
    }

    public void setEnabled(boolean enabled) {
        final SharedPreferences prefs;
        final Runnable persistTask;
        final boolean changed;
        synchronized (lock) {
            persistTask = ensureLoadedLocked();
            changed = this.enabled != enabled;
            if (changed) {
                this.enabled = enabled;
                if (!loaded) {
                    enabledOverriddenBeforeLoad = true;
                }
            }
            prefs = preferences;
        }
        dispatchPersist(persistTask);
        if (changed && prefs != null) {
            persistExecutor.execute(() -> {
                try {
                    prefs.edit().putBoolean(KEY_ENABLED, enabled).apply();
                } catch (Exception ignored) {
                }
            });
        }
    }

    public void recordProgress(String key, long positionMs, long durationMs) {
        updateProgressInternal(key, positionMs, durationMs, false);
    }

    public void savePositionImmediate(String key, long positionMs, long durationMs) {
        updateProgressInternal(key, positionMs, durationMs, true);
    }

    public long getResumePositionMs(String key, long currentDurationMs) {
        if (key == null || key.isEmpty()) {
            return -1L;
        }
        Runnable persistTask = null;
        long result = -1L;
        synchronized (lock) {
            persistTask = ensureLoadedLocked();
            if (!enabled) {
                // fall through to execute any load-time pruning flush
            } else {
                Entry entry = entries.get(key);
                if (entry != null) {
                    long effectiveDuration = currentDurationMs > 0L ? currentDurationMs : entry.durationMs;
                    long targetMs = computeResumePositionMs(entry.positionMs, effectiveDuration);
                    if (targetMs < 0L) {
                        if (effectiveDuration > 0L && (!isEligibleDuration(effectiveDuration) || isCompleted(entry.positionMs, effectiveDuration))) {
                            entries.remove(key);
                            dirty = true;
                            persistTask = prepareFlushLocked(clock.elapsedRealtimeMs());
                        }
                    } else {
                        result = targetMs;
                    }
                }
            }
        }
        dispatchPersist(persistTask);
        return result;
    }

    public long getSavedRawPositionMs(String key) {
        if (key == null || key.isEmpty()) {
            return -1L;
        }
        Runnable persistTask;
        long result;
        synchronized (lock) {
            persistTask = ensureLoadedLocked();
            Entry entry = entries.get(key);
            result = entry != null ? entry.positionMs : -1L;
        }
        dispatchPersist(persistTask);
        return result;
    }

    public int size() {
        Runnable persistTask;
        int result;
        synchronized (lock) {
            persistTask = ensureLoadedLocked();
            result = entries.size();
        }
        dispatchPersist(persistTask);
        return result;
    }

    public void clear(String key) {
        if (key == null || key.isEmpty()) {
            return;
        }
        Runnable persistTask;
        synchronized (lock) {
            persistTask = ensureLoadedLocked();
            if (entries.remove(key) != null) {
                dirty = true;
                persistTask = prepareFlushLocked(clock.elapsedRealtimeMs());
            }
        }
        dispatchPersist(persistTask);
    }

    /**
     * Removes all saved playback positions belonging to {@code account} (e.g. on logout).
     */
    public void clearAccount(int account) {
        final String docPrefix = "doc:" + account + ":";
        final String msgPrefix = "msg:" + account + ":";
        Runnable persistTask;
        synchronized (lock) {
            persistTask = ensureLoadedLocked();
            boolean removed = false;
            Iterator<String> it = entries.keySet().iterator();
            while (it.hasNext()) {
                String k = it.next();
                if (k != null && (k.startsWith(docPrefix) || k.startsWith(msgPrefix))) {
                    it.remove();
                    removed = true;
                }
            }
            if (removed) {
                dirty = true;
                persistTask = prepareFlushLocked(clock.elapsedRealtimeMs());
            }
        }
        dispatchPersist(persistTask);
    }

    public void clearAll() {
        final SharedPreferences prefs;
        final long generation;
        synchronized (lock) {
            ensureLoadedLocked();
            entries.clear();
            dirty = false;
            lastDiskFlushElapsedMs = clock.elapsedRealtimeMs();
            generation = ++writeGeneration;
            latestQueuedGeneration = generation;
            prefs = preferences;
        }
        if (prefs != null) {
            persistExecutor.execute(() -> {
                synchronized (persistWriteLock) {
                    if (generation != latestQueuedGeneration) {
                        return;
                    }
                    try {
                        prefs.edit().remove(KEY_ENTRIES_JSON).apply();
                    } catch (Exception ignored) {
                    }
                }
            });
        }
    }

    public void flush() {
        Runnable persistTask;
        synchronized (lock) {
            persistTask = ensureLoadedLocked();
            if (dirty) {
                persistTask = prepareFlushLocked(clock.elapsedRealtimeMs());
            }
        }
        dispatchPersist(persistTask);
    }

    private void updateProgressInternal(String key, long positionMs, long durationMs, boolean immediate) {
        if (key == null || key.isEmpty() || !isEligibleDuration(durationMs)) {
            return;
        }
        Runnable persistTask;
        synchronized (lock) {
            persistTask = ensureLoadedLocked();
            if (!enabled) {
                // still run any pending load-pruning flush outside lock
            } else {
                long nowElapsed = clock.elapsedRealtimeMs();
                if (isCompleted(positionMs, durationMs)) {
                    if (entries.remove(key) != null) {
                        dirty = true;
                        persistTask = prepareFlushLocked(nowElapsed);
                    }
                } else if (positionMs < minSavePositionMs(durationMs)) {
                    if (immediate && dirty) {
                        persistTask = prepareFlushLocked(nowElapsed);
                    }
                } else {
                    Entry existing = entries.get(key);
                    if (existing == null || existing.positionMs != positionMs || existing.durationMs != durationMs) {
                        entries.put(key, new Entry(positionMs, durationMs, clock.currentTimeMs()));
                        dirty = true;
                    }
                    if (dirty && (immediate
                            || lastDiskFlushElapsedMs == Long.MIN_VALUE
                            || nowElapsed < lastDiskFlushElapsedMs
                            || nowElapsed - lastDiskFlushElapsedMs >= DISK_FLUSH_INTERVAL_MS)) {
                        persistTask = prepareFlushLocked(nowElapsed);
                    }
                }
            }
        }
        dispatchPersist(persistTask);
    }

    /**
     * Captures a shallow copy of entries in LRU order under {@link #lock} and returns a
     * background runnable that serializes JSON and writes via {@code apply()} outside {@link #lock}.
     */
    private Runnable prepareFlushLocked(long nowElapsed) {
        final SharedPreferences prefs = preferences;
        if (prefs == null) {
            return null;
        }
        final List<Map.Entry<String, Entry>> snapshot = new ArrayList<>(entries.size());
        for (Map.Entry<String, Entry> item : entries.entrySet()) {
            Entry value = item.getValue();
            if (value != null) {
                snapshot.add(new AbstractMap.SimpleImmutableEntry<>(item.getKey(), value));
            }
        }
        dirty = false;
        lastDiskFlushElapsedMs = nowElapsed;
        final long generation = ++writeGeneration;
        latestQueuedGeneration = generation;
        return () -> {
            if (generation != latestQueuedGeneration) {
                return;
            }
            final String json = serializeSnapshot(snapshot);
            synchronized (persistWriteLock) {
                if (generation != latestQueuedGeneration) {
                    return;
                }
                try {
                    prefs.edit().putString(KEY_ENTRIES_JSON, json).apply();
                } catch (Exception ignored) {
                }
            }
        };
    }

    private void dispatchPersist(Runnable persistTask) {
        if (persistTask != null) {
            persistExecutor.execute(persistTask);
        }
    }

    private Runnable ensureLoadedLocked() {
        if (loaded) {
            return null;
        }
        if (preferences == null && lazyResolvePrefs) {
            Context context = ApplicationLoader.applicationContext;
            if (context == null) {
                return null;
            }
            preferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        }
        if (preferences == null) {
            loaded = true;
            return null;
        }
        loaded = true;
        boolean pruned = false;
        try {
            if (!enabledOverriddenBeforeLoad) {
                enabled = preferences.getBoolean(KEY_ENABLED, true);
            }
            String json = preferences.getString(KEY_ENTRIES_JSON, null);
            if (json != null && !json.isEmpty()) {
                pruned = parseEntriesLocked(json);
            }
        } catch (Exception ignored) {
            entries.clear();
        }
        if (pruned) {
            dirty = true;
            return prepareFlushLocked(clock.elapsedRealtimeMs());
        }
        return null;
    }

    private static String serializeSnapshot(List<Map.Entry<String, Entry>> snapshot) {
        JSONArray array = new JSONArray();
        for (int i = 0; i < snapshot.size(); i++) {
            Map.Entry<String, Entry> item = snapshot.get(i);
            Entry value = item.getValue();
            if (value == null) {
                continue;
            }
            try {
                JSONObject obj = new JSONObject();
                obj.put("k", item.getKey());
                obj.put("p", value.positionMs);
                obj.put("d", value.durationMs);
                obj.put("t", value.updatedAtMs);
                array.put(obj);
            } catch (Exception ignored) {
            }
        }
        return array.toString();
    }

    private boolean parseEntriesLocked(String json) {
        boolean pruned = false;
        long nowWallMs = clock.currentTimeMs();
        try {
            JSONArray array = new JSONArray(json);
            LinkedHashMap<String, Entry> loadedEntries = new LinkedHashMap<>();
            for (int i = 0; i < array.length(); i++) {
                JSONObject obj = array.optJSONObject(i);
                if (obj == null) {
                    pruned = true;
                    continue;
                }
                String key = obj.optString("k", null);
                long positionMs = obj.optLong("p", -1L);
                long durationMs = obj.optLong("d", -1L);
                long updatedAtMs = obj.optLong("t", 0L);
                if (key == null || key.isEmpty() || !shouldSavePosition(positionMs, durationMs)) {
                    pruned = true;
                    continue;
                }
                if (updatedAtMs > 0L && nowWallMs > updatedAtMs && (nowWallMs - updatedAtMs) > MAX_ENTRY_AGE_MS) {
                    pruned = true;
                    continue;
                }
                loadedEntries.remove(key);
                loadedEntries.put(key, new Entry(positionMs, durationMs, updatedAtMs));
            }
            if (!entries.isEmpty()) {
                for (Map.Entry<String, Entry> existing : entries.entrySet()) {
                    loadedEntries.remove(existing.getKey());
                    loadedEntries.put(existing.getKey(), existing.getValue());
                }
            }
            entries.clear();
            int skip = Math.max(0, loadedEntries.size() - maxEntries);
            if (skip > 0) {
                pruned = true;
            }
            Iterator<Map.Entry<String, Entry>> it = loadedEntries.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, Entry> next = it.next();
                if (skip > 0) {
                    skip--;
                    continue;
                }
                entries.put(next.getKey(), next.getValue());
            }
        } catch (Exception ignored) {
        }
        return pruned;
    }
}
