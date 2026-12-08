package tw.nekomimi.nekogram.bookmarks;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.UserConfig;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Thread-safe local storage for per-chat message bookmarks ("personal pins").
 * Persists JSON arrays per {@code (dialogId, topicId)} scope inside per-account
 * {@link SharedPreferences} so reading or updating one chat stays O(k) for that chat.
 */
public final class LocalBookmarksManager {

    public static final int MAX_BOOKMARKS_PER_CHAT = 500;
    private static final String PREFS_PREFIX = "nekogram_pro_bookmarks_";
    private static final String SCOPE_PREFIX = "scope_";

    public enum SortOrder {
        ADDED_DESC,
        ADDED_ASC,
        MESSAGE_DATE_DESC,
        MESSAGE_DATE_ASC
    }

    private static final Object INSTANCES_LOCK = new Object();
    private static final LocalBookmarksManager[] INSTANCES = new LocalBookmarksManager[UserConfig.MAX_ACCOUNT_COUNT];

    private final int account;
    @Nullable
    private SharedPreferences preferences;
    private final boolean injectedPreferences;
    private final Map<String, LinkedHashMap<Integer, LocalBookmarkEntry>> scopeCache = new HashMap<>();

    @NonNull
    public static LocalBookmarksManager getInstance(int account) {
        int safeAccount = (account >= 0 && account < UserConfig.MAX_ACCOUNT_COUNT) ? account : 0;
        synchronized (INSTANCES_LOCK) {
            LocalBookmarksManager instance = INSTANCES[safeAccount];
            if (instance == null) {
                instance = new LocalBookmarksManager(safeAccount, null, false);
                INSTANCES[safeAccount] = instance;
            }
            return instance;
        }
    }

    @NonNull
    public static LocalBookmarksManager createForTesting(int account, @Nullable SharedPreferences preferences) {
        return new LocalBookmarksManager(account, preferences, true);
    }

    private LocalBookmarksManager(int account, @Nullable SharedPreferences preferences, boolean injectedPreferences) {
        this.account = account;
        this.preferences = preferences;
        this.injectedPreferences = injectedPreferences;
    }

    @Nullable
    private SharedPreferences getPreferences() {
        if (injectedPreferences) {
            return preferences;
        }
        if (preferences == null) {
            Context ctx = ApplicationLoader.applicationContext;
            if (ctx != null) {
                preferences = ctx.getSharedPreferences(PREFS_PREFIX + account, Context.MODE_PRIVATE);
            }
        }
        return preferences;
    }

    @NonNull
    static String scopeKey(long dialogId, long topicId) {
        return SCOPE_PREFIX + dialogId + "_" + topicId;
    }

    @NonNull
    private LinkedHashMap<Integer, LocalBookmarkEntry> loadScopeLocked(long dialogId, long topicId) {
        String key = scopeKey(dialogId, topicId);
        LinkedHashMap<Integer, LocalBookmarkEntry> map = scopeCache.get(key);
        if (map != null) {
            return map;
        }
        map = new LinkedHashMap<>();
        SharedPreferences prefs = getPreferences();
        if (prefs != null) {
            String raw = prefs.getString(key, null);
            if (raw != null && !raw.isEmpty()) {
                try {
                    JSONArray array = new JSONArray(raw);
                    for (int i = 0; i < array.length(); i++) {
                        JSONObject item = array.optJSONObject(i);
                        LocalBookmarkEntry entry = LocalBookmarkEntry.fromJson(item, account);
                        if (entry != null && entry.dialogId == dialogId && entry.topicId == topicId) {
                            map.put(entry.messageId, entry);
                        }
                    }
                } catch (JSONException e) {
                    if (ApplicationLoader.applicationContext != null) {
                        FileLog.e("LocalBookmarksManager: failed to parse bookmarks for " + key, e);
                    }
                }
            }
        }
        scopeCache.put(key, map);
        return map;
    }

    private void persistScopeLocked(long dialogId, long topicId, @NonNull Map<Integer, LocalBookmarkEntry> map) {
        SharedPreferences prefs = getPreferences();
        if (prefs == null) {
            return;
        }
        String key = scopeKey(dialogId, topicId);
        if (map.isEmpty()) {
            prefs.edit().remove(key).apply();
            return;
        }
        JSONArray array = new JSONArray();
        for (LocalBookmarkEntry entry : map.values()) {
            try {
                array.put(entry.toJson());
            } catch (JSONException e) {
                if (ApplicationLoader.applicationContext != null) {
                    FileLog.e("LocalBookmarksManager: failed to serialize bookmark " + entry.messageId, e);
                }
            }
        }
        prefs.edit().putString(key, array.toString()).apply();
    }

    @NonNull
    public synchronized LocalBookmarkEntry addOrUpdate(@NonNull LocalBookmarkEntry entry) {
        if (entry.messageId == 0 || entry.dialogId == 0L) {
            return entry;
        }
        LocalBookmarkEntry normalized = entry.account == account
                ? entry
                : new LocalBookmarkEntry(
                        account,
                        entry.dialogId,
                        entry.topicId,
                        entry.messageId,
                        entry.createdAt,
                        entry.messageDate,
                        entry.senderName,
                        entry.previewText,
                        entry.contentType,
                        entry.note
                );
        LinkedHashMap<Integer, LocalBookmarkEntry> map = loadScopeLocked(normalized.dialogId, normalized.topicId);
        map.put(normalized.messageId, normalized);
        trimToLimitLocked(map);
        persistScopeLocked(normalized.dialogId, normalized.topicId, map);
        return normalized;
    }

    private static void trimToLimitLocked(@NonNull LinkedHashMap<Integer, LocalBookmarkEntry> map) {
        while (map.size() > MAX_BOOKMARKS_PER_CHAT) {
            Integer oldestId = null;
            long oldestCreatedAt = Long.MAX_VALUE;
            for (LocalBookmarkEntry entry : map.values()) {
                if (oldestId == null || entry.createdAt < oldestCreatedAt) {
                    oldestId = entry.messageId;
                    oldestCreatedAt = entry.createdAt;
                }
            }
            if (oldestId == null) {
                break;
            }
            map.remove(oldestId);
        }
    }

    public synchronized boolean remove(long dialogId, long topicId, int messageId) {
        if (dialogId == 0L || messageId == 0) {
            return false;
        }
        LinkedHashMap<Integer, LocalBookmarkEntry> map = loadScopeLocked(dialogId, topicId);
        LocalBookmarkEntry removed = map.remove(messageId);
        if (removed != null) {
            persistScopeLocked(dialogId, topicId, map);
            return true;
        }
        return false;
    }

    /**
     * Toggles the bookmark state for the entry's {@code (dialogId, topicId, messageId)}.
     *
     * @return {@code true} if the bookmark was added, {@code false} if it was removed.
     */
    public synchronized boolean toggle(@NonNull LocalBookmarkEntry entry) {
        if (entry.dialogId == 0L || entry.messageId == 0) {
            return false;
        }
        LinkedHashMap<Integer, LocalBookmarkEntry> map = loadScopeLocked(entry.dialogId, entry.topicId);
        if (map.containsKey(entry.messageId)) {
            map.remove(entry.messageId);
            persistScopeLocked(entry.dialogId, entry.topicId, map);
            return false;
        }
        addOrUpdate(entry);
        return true;
    }

    public synchronized boolean isBookmarked(long dialogId, long topicId, int messageId) {
        if (dialogId == 0L || messageId == 0) {
            return false;
        }
        return loadScopeLocked(dialogId, topicId).containsKey(messageId);
    }

    @Nullable
    public synchronized LocalBookmarkEntry getBookmark(long dialogId, long topicId, int messageId) {
        if (dialogId == 0L || messageId == 0) {
            return null;
        }
        return loadScopeLocked(dialogId, topicId).get(messageId);
    }

    public synchronized int getCountForChat(long dialogId, long topicId) {
        if (dialogId == 0L) {
            return 0;
        }
        return loadScopeLocked(dialogId, topicId).size();
    }

    @Nullable
    public synchronized LocalBookmarkEntry getLatestForChat(long dialogId, long topicId) {
        if (dialogId == 0L) {
            return null;
        }
        LinkedHashMap<Integer, LocalBookmarkEntry> map = loadScopeLocked(dialogId, topicId);
        LocalBookmarkEntry latest = null;
        for (LocalBookmarkEntry entry : map.values()) {
            if (latest == null
                    || entry.createdAt > latest.createdAt
                    || (entry.createdAt == latest.createdAt && entry.messageId > latest.messageId)) {
                latest = entry;
            }
        }
        return latest;
    }

    @NonNull
    public synchronized Map<LocalBookmarkEntry.ContentType, Integer> getTypeCountsForChat(long dialogId, long topicId) {
        EnumMap<LocalBookmarkEntry.ContentType, Integer> counts = new EnumMap<>(LocalBookmarkEntry.ContentType.class);
        for (LocalBookmarkEntry.ContentType type : LocalBookmarkEntry.ContentType.values()) {
            counts.put(type, 0);
        }
        if (dialogId == 0L) {
            return counts;
        }
        for (LocalBookmarkEntry entry : loadScopeLocked(dialogId, topicId).values()) {
            Integer prev = counts.get(entry.contentType);
            counts.put(entry.contentType, (prev != null ? prev : 0) + 1);
        }
        return counts;
    }

    @NonNull
    public synchronized List<LocalBookmarkEntry> getBookmarksForChat(long dialogId, long topicId) {
        return getBookmarksForChat(dialogId, topicId, null, null, SortOrder.ADDED_DESC);
    }

    @NonNull
    public synchronized List<LocalBookmarkEntry> getBookmarksForChat(
            long dialogId,
            long topicId,
            @Nullable String query,
            @Nullable LocalBookmarkEntry.ContentType contentType,
            @Nullable SortOrder sortOrder
    ) {
        if (dialogId == 0L) {
            return Collections.emptyList();
        }
        return filterAndSort(loadScopeLocked(dialogId, topicId).values(), query, contentType, sortOrder);
    }

    /**
     * Collects bookmarks across every topic scope for a forum/dialog (including {@code topicId == 0}).
     */
    @NonNull
    public synchronized List<LocalBookmarkEntry> getBookmarksForDialogAllTopics(
            long dialogId,
            @Nullable String query,
            @Nullable LocalBookmarkEntry.ContentType contentType,
            @Nullable SortOrder sortOrder
    ) {
        if (dialogId == 0L) {
            return Collections.emptyList();
        }
        String dialogPrefix = SCOPE_PREFIX + dialogId + "_";
        SharedPreferences prefs = getPreferences();
        if (prefs != null) {
            Map<String, ?> all = prefs.getAll();
            if (all != null) {
                for (String key : all.keySet()) {
                    if (key != null && key.startsWith(dialogPrefix) && !scopeCache.containsKey(key)) {
                        try {
                            long parsedTopicId = Long.parseLong(key.substring(dialogPrefix.length()));
                            loadScopeLocked(dialogId, parsedTopicId);
                        } catch (NumberFormatException ignored) {
                        }
                    }
                }
            }
        }
        ArrayList<LocalBookmarkEntry> combined = new ArrayList<>();
        for (Map.Entry<String, LinkedHashMap<Integer, LocalBookmarkEntry>> entry : scopeCache.entrySet()) {
            if (entry.getKey().startsWith(dialogPrefix)) {
                combined.addAll(entry.getValue().values());
            }
        }
        return filterAndSort(combined, query, contentType, sortOrder);
    }

    @Nullable
    public synchronized LocalBookmarkEntry updateNote(long dialogId, long topicId, int messageId, @Nullable String note) {
        if (dialogId == 0L || messageId == 0) {
            return null;
        }
        LinkedHashMap<Integer, LocalBookmarkEntry> map = loadScopeLocked(dialogId, topicId);
        LocalBookmarkEntry existing = map.get(messageId);
        if (existing == null) {
            return null;
        }
        LocalBookmarkEntry updated = existing.withNote(note);
        map.put(messageId, updated);
        persistScopeLocked(dialogId, topicId, map);
        return updated;
    }

    public synchronized int clearChatBookmarks(long dialogId, long topicId) {
        if (dialogId == 0L) {
            return 0;
        }
        LinkedHashMap<Integer, LocalBookmarkEntry> map = loadScopeLocked(dialogId, topicId);
        int removedCount = map.size();
        if (removedCount > 0) {
            map.clear();
            persistScopeLocked(dialogId, topicId, map);
        }
        return removedCount;
    }

    public synchronized void clearMemoryCache() {
        scopeCache.clear();
    }

    @NonNull
    public static List<LocalBookmarkEntry> filterAndSort(
            @Nullable Collection<LocalBookmarkEntry> entries,
            @Nullable String query,
            @Nullable LocalBookmarkEntry.ContentType contentType,
            @Nullable SortOrder sortOrder
    ) {
        if (entries == null || entries.isEmpty()) {
            return new ArrayList<>();
        }
        String normalizedQuery = query != null ? query.trim().toLowerCase(Locale.ROOT) : "";
        boolean hasQuery = !normalizedQuery.isEmpty();

        ArrayList<LocalBookmarkEntry> result = new ArrayList<>(entries.size());
        for (LocalBookmarkEntry entry : entries) {
            if (entry == null) {
                continue;
            }
            if (contentType != null && entry.contentType != contentType) {
                continue;
            }
            if (hasQuery && !matchesQuery(entry, normalizedQuery)) {
                continue;
            }
            result.add(entry);
        }

        SortOrder order = sortOrder != null ? sortOrder : SortOrder.ADDED_DESC;
        result.sort(comparatorFor(order));
        return result;
    }

    private static boolean matchesQuery(@NonNull LocalBookmarkEntry entry, @NonNull String lowerQuery) {
        return entry.previewText.toLowerCase(Locale.ROOT).contains(lowerQuery)
                || entry.senderName.toLowerCase(Locale.ROOT).contains(lowerQuery)
                || entry.note.toLowerCase(Locale.ROOT).contains(lowerQuery);
    }

    @NonNull
    private static Comparator<LocalBookmarkEntry> comparatorFor(@NonNull SortOrder order) {
        switch (order) {
            case ADDED_ASC:
                return (a, b) -> {
                    int cmp = Long.compare(a.createdAt, b.createdAt);
                    return cmp != 0 ? cmp : Integer.compare(a.messageId, b.messageId);
                };
            case MESSAGE_DATE_DESC:
                return (a, b) -> {
                    int cmp = Integer.compare(b.messageDate, a.messageDate);
                    if (cmp != 0) return cmp;
                    cmp = Long.compare(b.createdAt, a.createdAt);
                    return cmp != 0 ? cmp : Integer.compare(b.messageId, a.messageId);
                };
            case MESSAGE_DATE_ASC:
                return (a, b) -> {
                    int cmp = Integer.compare(a.messageDate, b.messageDate);
                    if (cmp != 0) return cmp;
                    cmp = Long.compare(a.createdAt, b.createdAt);
                    return cmp != 0 ? cmp : Integer.compare(a.messageId, b.messageId);
                };
            case ADDED_DESC:
            default:
                return (a, b) -> {
                    int cmp = Long.compare(b.createdAt, a.createdAt);
                    return cmp != 0 ? cmp : Integer.compare(b.messageId, a.messageId);
                };
        }
    }
}
