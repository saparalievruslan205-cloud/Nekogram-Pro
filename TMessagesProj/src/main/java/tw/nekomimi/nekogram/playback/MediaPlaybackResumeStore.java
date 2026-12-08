package tw.nekomimi.nekogram.playback;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.Utilities;
import org.telegram.tgnet.TLRPC;

import java.util.Iterator;
import java.util.LinkedHashMap;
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
    public static final float COMPLETION_THRESHOLD_RATIO = 0.95f;
    public static final long COMPLETION_REMAINING_MS = 15_000L;
    public static final long RESUME_BACKOFF_MS = 2_000L;
    public static final long DISK_FLUSH_INTERVAL_MS = 5_000L;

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

    public static String buildKey(MessageObject messageObject) {
        if (messageObject == null) {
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
                && positionMs >= MIN_SAVE_POSITION_MS
                && !isCompleted(positionMs, durationMs);
    }

    public static long computeResumePositionMs(long savedPositionMs, long durationMs) {
        if (savedPositionMs < MIN_SAVE_POSITION_MS) {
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
        synchronized (lock) {
            ensureLoadedLocked();
            return enabled;
        }
    }

    public void setEnabled(boolean enabled) {
        final SharedPreferences prefs;
        synchronized (lock) {
            ensureLoadedLocked();
            if (this.enabled == enabled) {
                return;
            }
            this.enabled = enabled;
            if (!loaded) {
                enabledOverriddenBeforeLoad = true;
            }
            prefs = preferences;
        }
        if (prefs != null) {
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
        synchronized (lock) {
            ensureLoadedLocked();
            if (!enabled) {
                return -1L;
            }
            Entry entry = entries.get(key);
            if (entry == null) {
                return -1L;
            }
            long effectiveDuration = currentDurationMs > 0L ? currentDurationMs : entry.durationMs;
            long targetMs = computeResumePositionMs(entry.positionMs, effectiveDuration);
            if (targetMs < 0L) {
                if (effectiveDuration > 0L && (!isEligibleDuration(effectiveDuration) || isCompleted(entry.positionMs, effectiveDuration))) {
                    entries.remove(key);
                    dirty = true;
                    flushLocked(clock.elapsedRealtimeMs());
                }
                return -1L;
            }
            return targetMs;
        }
    }

    public long getSavedRawPositionMs(String key) {
        if (key == null || key.isEmpty()) {
            return -1L;
        }
        synchronized (lock) {
            ensureLoadedLocked();
            Entry entry = entries.get(key);
            return entry != null ? entry.positionMs : -1L;
        }
    }

    public int size() {
        synchronized (lock) {
            ensureLoadedLocked();
            return entries.size();
        }
    }

    public void clear(String key) {
        if (key == null || key.isEmpty()) {
            return;
        }
        synchronized (lock) {
            ensureLoadedLocked();
            if (entries.remove(key) != null) {
                dirty = true;
                flushLocked(clock.elapsedRealtimeMs());
            }
        }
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
                if (generation != latestQueuedGeneration) {
                    return;
                }
                try {
                    prefs.edit().remove(KEY_ENTRIES_JSON).apply();
                } catch (Exception ignored) {
                }
            });
        }
    }

    public void flush() {
        synchronized (lock) {
            ensureLoadedLocked();
            if (dirty) {
                flushLocked(clock.elapsedRealtimeMs());
            }
        }
    }

    private void updateProgressInternal(String key, long positionMs, long durationMs, boolean immediate) {
        if (key == null || key.isEmpty() || !isEligibleDuration(durationMs)) {
            return;
        }
        synchronized (lock) {
            ensureLoadedLocked();
            if (!enabled) {
                return;
            }
            long nowElapsed = clock.elapsedRealtimeMs();
            if (isCompleted(positionMs, durationMs)) {
                if (entries.remove(key) != null) {
                    dirty = true;
                    flushLocked(nowElapsed);
                }
                return;
            }
            if (positionMs < MIN_SAVE_POSITION_MS) {
                if (immediate && dirty) {
                    flushLocked(nowElapsed);
                }
                return;
            }
            Entry existing = entries.get(key);
            if (existing == null || existing.positionMs != positionMs || existing.durationMs != durationMs) {
                entries.put(key, new Entry(positionMs, durationMs, clock.currentTimeMs()));
                dirty = true;
            }
            if (dirty && (immediate
                    || lastDiskFlushElapsedMs == Long.MIN_VALUE
                    || nowElapsed < lastDiskFlushElapsedMs
                    || nowElapsed - lastDiskFlushElapsedMs >= DISK_FLUSH_INTERVAL_MS)) {
                flushLocked(nowElapsed);
            }
        }
    }

    private void flushLocked(long nowElapsed) {
        SharedPreferences prefs = preferences;
        if (prefs == null) {
            return;
        }
        String snapshot = serializeEntriesLocked();
        dirty = false;
        lastDiskFlushElapsedMs = nowElapsed;
        final long generation = ++writeGeneration;
        latestQueuedGeneration = generation;
        persistExecutor.execute(() -> {
            if (generation != latestQueuedGeneration) {
                return;
            }
            try {
                prefs.edit().putString(KEY_ENTRIES_JSON, snapshot).apply();
            } catch (Exception ignored) {
            }
        });
    }

    private void ensureLoadedLocked() {
        if (loaded) {
            return;
        }
        if (preferences == null && lazyResolvePrefs) {
            Context context = ApplicationLoader.applicationContext;
            if (context == null) {
                return;
            }
            preferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        }
        if (preferences == null) {
            loaded = true;
            return;
        }
        loaded = true;
        try {
            if (!enabledOverriddenBeforeLoad) {
                enabled = preferences.getBoolean(KEY_ENABLED, true);
            }
            String json = preferences.getString(KEY_ENTRIES_JSON, null);
            if (json != null && !json.isEmpty()) {
                parseEntriesLocked(json);
            }
        } catch (Exception ignored) {
            entries.clear();
        }
    }

    private String serializeEntriesLocked() {
        JSONArray array = new JSONArray();
        for (Map.Entry<String, Entry> item : entries.entrySet()) {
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

    private void parseEntriesLocked(String json) {
        try {
            JSONArray array = new JSONArray(json);
            LinkedHashMap<String, Entry> loadedEntries = new LinkedHashMap<>();
            for (int i = 0; i < array.length(); i++) {
                JSONObject obj = array.optJSONObject(i);
                if (obj == null) {
                    continue;
                }
                String key = obj.optString("k", null);
                long positionMs = obj.optLong("p", -1L);
                long durationMs = obj.optLong("d", -1L);
                long updatedAtMs = obj.optLong("t", 0L);
                if (key == null || key.isEmpty() || !shouldSavePosition(positionMs, durationMs)) {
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
    }
}
