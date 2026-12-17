package org.telegram.messenger;

import android.content.ComponentCallbacks2;
import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Handler;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.text.TextUtils;
import android.util.SparseArray;
import android.util.SparseIntArray;

import org.telegram.utils.gallery.GalleryChangeScheduler;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** A compact index of MediaStore rows. Only visible rows become PhotoEntry objects. */
public final class PagedGalleryIndex {
    private static final int PAGE_SIZE = 64;
    private static final int CACHE_SIZE = 768;
    private static final int MAX_REQUESTS = 4;
    private static final int PAGE_LOAD_POOL_SIZE = 3;
    private static final int QUICK_PREVIEW_LIMIT = 300;
    private static final int COVER_BATCH_SIZE = 200;
    private static final int IMAGE = MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE;
    private static final int VIDEO = MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO;
    private static final DispatchQueue indexBuildQueue = new DispatchQueue("galleryIndexBuild", true, Process.THREAD_PRIORITY_BACKGROUND);
    private static final ThreadPoolExecutor pageLoadExecutor = createPageLoadExecutor();
    private static PagedGalleryIndex sharedIndex;
    private static CancellationSignal sharedSignal;
    private static CancellationSignal quickSignal;
    private static final ArrayList<Listener> waitingListeners = new ArrayList<>();
    private static final HashSet<Listener> activeListeners = new HashSet<>();
    private static boolean sharedDirty;
    private static boolean needsIncrementalSync;
    private volatile HashMap<String, VolumeCheckpoint> volumeCheckpoints;
    private volatile boolean syncInProgress;
    private static Runnable pendingSharedRefresh;
    private static ContentObserver mediaStoreObserver;
    private static Context observerContext;
    private static Runnable pendingMediaStoreChange;
    private static final GalleryChangeScheduler mediaStoreChangeScheduler = new GalleryChangeScheduler(300, 1000, 2000);
    private static final Object uriLock = new Object();
    private static final ArrayList<Uri> pendingMediaUris = new ArrayList<>();
    private static final HashSet<String> queryingMediaUris = new HashSet<>();
    private static final HashSet<String> repeatMediaQueries = new HashSet<>();
    private static final int MAX_PENDING_MEDIA_URIS = 32;
    private static final int MAX_MEDIA_QUERY_RETRIES = 3;
    private static final int RECENT_MEDIA_QUERY_LIMIT = 128;
    private static final int MAX_RECENT_MEDIA_ENTRIES = 2048;
    private static final int TARGETED_MODIFIED_LIMIT = 128;
    private static final int MAX_MODIFIED_INCREMENTAL_ROWS = 2048;
    static final int INDIVIDUAL_DELETE_NOTIFY_LIMIT = 128;
    static final int BATCH_DELETE_REBUILD_LIMIT = 2048;
    private static final int MAX_REMOVAL_RETRIES = 3;
    private static final Set<Session> activeSessions = Collections.newSetFromMap(new WeakHashMap<>());

    private static ThreadPoolExecutor createPageLoadExecutor() {
        AtomicInteger threadId = new AtomicInteger(1);
        ThreadPoolExecutor executor = new ThreadPoolExecutor(
                PAGE_LOAD_POOL_SIZE, PAGE_LOAD_POOL_SIZE,
                30L, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(),
                r -> {
                    Thread t = new Thread(r, "galleryPageLoader-" + threadId.getAndIncrement());
                    t.setDaemon(true);
                    t.setPriority(Thread.NORM_PRIORITY);
                    return t;
                }
        );
        executor.allowCoreThreadTimeOut(true);
        return executor;
    }

    public static void warmUp(Context context) {
        if (context == null) {
            return;
        }
        final Context appContext = context.getApplicationContext();
        if (!hasGalleryPermission(appContext)) {
            return;
        }
        if (Looper.myLooper() != Looper.getMainLooper()) {
            AndroidUtilities.runOnUIThread(() -> warmUp(appContext));
            return;
        }
        if (sharedIndex == null && quickSignal == null && sharedSignal == null) {
            startQuickPreviewLoad(appContext);
        }
    }

    public static void markNeedsIncrementalSync() {
        if (sharedIndex != null && !sharedIndex.closed) {
            needsIncrementalSync = true;
        }
    }

    private static boolean hasVisibleGalleryListener() {
        for (Listener listener : new ArrayList<>(activeListeners)) {
            if (listener != null && listener.isGalleryVisible()) {
                return true;
            }
        }
        for (Listener listener : new ArrayList<>(waitingListeners)) {
            if (listener != null && listener.isGalleryVisible()) {
                return true;
            }
        }
        return false;
    }

    private static void trimActiveSessions(int targetCacheSize, boolean evictNonSelectedPinned) {
        ArrayList<Session> snapshot;
        synchronized (activeSessions) {
            if (activeSessions.isEmpty()) {
                return;
            }
            snapshot = new ArrayList<>(activeSessions);
        }
        for (int i = 0; i < snapshot.size(); i++) {
            Session session = snapshot.get(i);
            if (session != null) {
                session.trimMemory(targetCacheSize, evictNonSelectedPinned);
            }
        }
    }

    public static void onTrimMemory(int level) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            AndroidUtilities.runOnUIThread(() -> onTrimMemory(level));
            return;
        }
        if (level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            return;
        }
        if (hasVisibleGalleryListener()) {
            if (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
                    || level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE) {
                trimActiveSessions(Session.SESSION_CACHE_SIZE / 4, true);
                if (sharedIndex != null && !sharedIndex.closed) {
                    int trimmed = sharedIndex.trimCacheTo(CACHE_SIZE / 4);
                    if (BuildVars.LOGS_ENABLED) {
                        if (trimmed > 0) {
                            FileLog.d("GalleryPerf: trimMemory level=" + level + " released=false cacheTrimmed=" + trimmed);
                        } else {
                            FileLog.d("GalleryPerf: trimMemory level=" + level + " skipped=visibleGallery");
                        }
                    }
                }
            } else if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
                    || level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
                trimActiveSessions(Session.SESSION_CACHE_SIZE / 2, false);
                if (BuildVars.LOGS_ENABLED) {
                    FileLog.d("GalleryPerf: trimMemory level=" + level + " skipped=visibleGallery");
                }
            } else if (BuildVars.LOGS_ENABLED) {
                FileLog.d("GalleryPerf: trimMemory level=" + level + " skipped=visibleGallery");
            }
            return;
        }
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
                || level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
                || level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
            boolean hadState = sharedIndex != null || sharedSignal != null || quickSignal != null || mediaStoreObserver != null;
            trimActiveSessions(0, true);
            clearSharedIndex();
            if (hadState && BuildVars.LOGS_ENABLED) {
                FileLog.d("GalleryPerf: trimMemory level=" + level + " released=true cacheTrimmed=0");
            }
        }
    }

    static boolean isVisualMediaUri(Uri uri) {
        if (uri == null) {
            return true;
        }
        String authority = uri.getAuthority();
        if (authority != null && !MediaStore.AUTHORITY.equals(authority)) {
            return false;
        }
        List<String> segments = uri.getPathSegments();
        if (segments == null || segments.size() < 2) {
            return false;
        }
        String mediaGroup = segments.get(1);
        return "images".equals(mediaGroup) || "video".equals(mediaGroup);
    }

    private static void registerMediaStoreObserver(Context context) {
        if (mediaStoreObserver != null || context == null) {
            return;
        }
        final Context appContext = context.getApplicationContext();
        ContentResolver resolver = appContext.getContentResolver();
        mediaStoreObserver = new ContentObserver(new Handler(appContext.getMainLooper())) {
            @Override
            public void onChange(boolean selfChange) {
                onGalleryChanged(appContext, null);
            }

            @Override
            public void onChange(boolean selfChange, Uri uri) {
                if (!isVisualMediaUri(uri)) {
                    return;
                }
                onGalleryChanged(appContext, uri);
            }

            @Override
            public void onChange(boolean selfChange, Uri uri, int flags) {
                if (!isVisualMediaUri(uri)) {
                    return;
                }
                onGalleryChanged(appContext, uri);
            }

            @Override
            public void onChange(boolean selfChange, Collection<Uri> uris, int flags) {
                if (uris == null || uris.isEmpty()) {
                    onGalleryChanged(appContext, null);
                    return;
                }
                for (Uri uri : uris) {
                    if (isVisualMediaUri(uri)) {
                        onGalleryChanged(appContext, uri);
                    }
                }
            }
        };
        try {
            resolver.registerContentObserver(Uri.parse("content://media"), true, mediaStoreObserver);
            observerContext = appContext;
        } catch (Throwable e) {
            mediaStoreObserver = null;
            observerContext = null;
            FileLog.e(e);
        }
    }

    private static void unregisterMediaStoreObserver() {
        if (mediaStoreObserver != null && observerContext != null) {
            try {
                observerContext.getContentResolver().unregisterContentObserver(mediaStoreObserver);
            } catch (Throwable e) {
                FileLog.e(e);
            }
        }
        mediaStoreObserver = null;
        observerContext = null;
        if (pendingMediaStoreChange != null) {
            AndroidUtilities.cancelRunOnUIThread(pendingMediaStoreChange);
            pendingMediaStoreChange = null;
        }
        mediaStoreChangeScheduler.cancel();
        synchronized (uriLock) {
            pendingMediaUris.clear();
        }
    }

    private static void maybeUnregisterObserverIfIdle() {
        // Keep the lightweight visual-media observer registered while a shared index
        // exists or is building so incremental updates keep the index warm across
        // picker close/reopen without forcing a full 350k-row rebuild.
        if (sharedIndex != null || sharedSignal != null || quickSignal != null) {
            return;
        }
        if (!activeListeners.isEmpty() || !waitingListeners.isEmpty()) {
            return;
        }
        unregisterMediaStoreObserver();
    }

    private static void clearSharedIndex() {
        if (sharedSignal != null) {
            sharedSignal.cancel();
            sharedSignal = null;
        }
        if (quickSignal != null) {
            quickSignal.cancel();
            quickSignal = null;
        }
        if (pendingSharedRefresh != null) {
            AndroidUtilities.cancelRunOnUIThread(pendingSharedRefresh);
            pendingSharedRefresh = null;
        }
        if (sharedIndex != null) {
            sharedIndex.close();
            sharedIndex = null;
        }
        sharedDirty = false;
        needsIncrementalSync = false;
        activeListeners.clear();
        unregisterMediaStoreObserver();
        notifyWaitingListeners(null);
    }

    /** A complete batch mutated the current index. An ordinary load only swaps the instance. */
    public enum Change { BATCH }

    public static final class VolumeCheckpoint {
        public final String version;
        public final long generation;

        public VolumeCheckpoint(String version, long generation) {
            this.version = version;
            this.generation = generation;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof VolumeCheckpoint)) return false;
            VolumeCheckpoint other = (VolumeCheckpoint) o;
            return generation == other.generation && TextUtils.equals(version, other.version);
        }

        @Override
        public int hashCode() {
            int result = version != null ? version.hashCode() : 0;
            result = 31 * result + (int) (generation ^ (generation >>> 32));
            return result;
        }
    }

    interface VolumeCheckpointReader {
        HashMap<String, VolumeCheckpoint> read(Context context);
    }

    static VolumeCheckpointReader volumeCheckpointReader = PagedGalleryIndex::readVolumeCheckpointsDefault;

    // Generation counters are scoped to each concrete volume and reset on a database rebuild.
    // Never call MediaStore.getGeneration(context, MediaStore.VOLUME_EXTERNAL).
    // Capture the checkpoint before the scan, and commit it only after successful sync application.
    static HashMap<String, VolumeCheckpoint> readVolumeCheckpoints(Context context) {
        VolumeCheckpointReader reader = volumeCheckpointReader;
        return reader != null ? reader.read(context) : readVolumeCheckpointsDefault(context);
    }

    private static HashMap<String, VolumeCheckpoint> readVolumeCheckpointsDefault(Context context) {
        if (Build.VERSION.SDK_INT < 30 || context == null) return null;
        try {
            HashMap<String, VolumeCheckpoint> result = new HashMap<>();
            for (String volume : MediaStore.getExternalVolumeNames(context)) {
                if (TextUtils.isEmpty(volume) || MediaStore.VOLUME_EXTERNAL.equals(volume)) {
                    continue;
                }
                String version = MediaStore.getVersion(context, volume);
                if (version == null) return null;
                long generation = MediaStore.getGeneration(context, volume);
                result.put(volume, new VolumeCheckpoint(version, generation));
            }
            return result.isEmpty() ? null : result;
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    HashMap<String, VolumeCheckpoint> getVolumeCheckpointsCopy() {
        HashMap<String, VolumeCheckpoint> current = volumeCheckpoints;
        return current == null ? null : new HashMap<>(current);
    }

    private static boolean hasRestrictedAccess(Context context) {
        return Build.VERSION.SDK_INT >= 33 &&
                (context.checkSelfPermission(android.Manifest.permission.READ_MEDIA_IMAGES) != PackageManager.PERMISSION_GRANTED ||
                 context.checkSelfPermission(android.Manifest.permission.READ_MEDIA_VIDEO) != PackageManager.PERMISSION_GRANTED);
    }

    // Tier 2 + Tier 3 background sync on return from background (never blocks first frame).
    private void checkForMissedChanges(Context context) {
        if (closed || syncInProgress) {
            return;
        }
        syncInProgress = true;
        final Context appContext = context.getApplicationContext();
        indexBuildQueue.postRunnable(() -> {
            try {
                if (closed) {
                    return;
                }
                if (!hasGalleryPermission(appContext)) {
                    AndroidUtilities.runOnUIThread(() -> {
                        if (sharedIndex == this) {
                            clearSharedIndex();
                        }
                    });
                    return;
                }
                HashMap<String, VolumeCheckpoint> now = readVolumeCheckpoints(appContext);
                HashMap<String, VolumeCheckpoint> prev = volumeCheckpoints;
                if (now == null || prev == null) {
                    // API < 30 or generation API unavailable: Tier 3 compact key reconciliation.
                    reconcileCompactKeysOnBackground(appContext, now);
                    return;
                }
                if (now.equals(prev)) {
                    return;
                }
                ArrayList<String> removedVolumes = new ArrayList<>();
                ArrayList<String> rescanVolumes = new ArrayList<>();
                ArrayList<String> deltaVolumes = new ArrayList<>();
                for (String oldVol : prev.keySet()) {
                    if (!now.containsKey(oldVol)) {
                        removedVolumes.add(oldVol);
                    }
                }
                for (Map.Entry<String, VolumeCheckpoint> e : now.entrySet()) {
                    String vol = e.getKey();
                    VolumeCheckpoint nextCp = e.getValue();
                    VolumeCheckpoint oldCp = prev.get(vol);
                    if (oldCp == null || !TextUtils.equals(oldCp.version, nextCp.version)) {
                        rescanVolumes.add(vol);
                    } else if (nextCp.generation != oldCp.generation) {
                        deltaVolumes.add(vol);
                    }
                }
                if (removedVolumes.isEmpty() && rescanVolumes.isEmpty() && deltaVolumes.isEmpty()) {
                    return;
                }
                if (!removedVolumes.isEmpty() || !rescanVolumes.isEmpty()) {
                    // Rescan ONLY affected volumes (DB version changed / volume mounted) and drop removed volumes,
                    // preserving untouched volumes from our in-memory arrays without rescanning them.
                    rescanAffectedVolumesOnBackground(appContext, removedVolumes, rescanVolumes, deltaVolumes, prev, now);
                } else {
                    // Tier 2: same DB versions, query GENERATION_MODIFIED > lastGen per volume + Tier 3 key check for deletions.
                    syncModifiedVolumesOnBackground(appContext, deltaVolumes, prev, now);
                }
            } catch (Throwable e) {
                FileLog.e(e);
                AndroidUtilities.runOnUIThread(() -> {
                    if (sharedIndex == this && !closed) {
                        needsIncrementalSync = true;
                    }
                });
            } finally {
                syncInProgress = false;
            }
        });
    }

    public static void requestShared(Context context, Listener listener) {
        if (context == null) {
            if (listener != null) {
                listener.onIndexReady(null);
            }
            return;
        }
        Context appContext = context.getApplicationContext();
        if (!hasGalleryPermission(appContext)) {
            clearSharedIndex();
            if (listener != null) {
                listener.onIndexReady(null);
            }
            return;
        }
        // Android can silently change the selected set while the app is in the background.
        if (needsIncrementalSync && hasRestrictedAccess(appContext)) clearSharedIndex();
        if (listener != null) {
            activeListeners.add(listener);
        }
        registerMediaStoreObserver(appContext);
        if (sharedIndex != null) {
            if (needsIncrementalSync && !sharedDirty && sharedSignal == null && !sharedIndex.partial) {
                needsIncrementalSync = false;
                sharedIndex.checkForMissedChanges(appContext);
            }
            if (listener != null) {
                listener.onIndexReady(sharedIndex);
            }
            if (!sharedDirty && sharedSignal == null && !sharedIndex.partial) {
                return;
            }
        }
        if (listener != null && !waitingListeners.contains(listener)) {
            waitingListeners.add(listener);
        }
        if (sharedIndex == null && listener != null && quickSignal == null) {
            startQuickPreviewLoad(appContext);
        }
        if (sharedSignal != null || pendingSharedRefresh != null) {
            return;
        }
        startSharedLoad(appContext);
    }

    public static void onGalleryChanged(Context context) {
        onGalleryChanged(context, null);
    }

    // Tier 1: live observer updates scheduled with 300ms / 1000ms / 2000ms policy.
    public static void onGalleryChanged(Context context, Uri uri) {
        if (context == null || !isVisualMediaUri(uri)) {
            return;
        }
        MediaController.markLegacyGalleryDirty();
        synchronized (uriLock) {
            enqueueMediaUri(uri);
        }
        final boolean cheapUpdate = getMediaIdFromUri(uri) >= 0;
        final Context appContext = context.getApplicationContext();
        AndroidUtilities.runOnUIThread(() -> {
            long now = SystemClock.uptimeMillis();
            long runAt = mediaStoreChangeScheduler.onChange(now, cheapUpdate);
            long delay = Math.max(0L, runAt - now);
            if (pendingMediaStoreChange != null) {
                AndroidUtilities.cancelRunOnUIThread(pendingMediaStoreChange);
            }
            pendingMediaStoreChange = () -> {
                pendingMediaStoreChange = null;
                mediaStoreChangeScheduler.onRun(SystemClock.uptimeMillis());
                processDeferredMediaChanges(appContext);
            };
            AndroidUtilities.runOnUIThread(pendingMediaStoreChange, delay);
        });
    }

    // Call only while holding uriLock. The null URI represents a bounded recent scan.
    private static void enqueueMediaUri(Uri uri) {
        if (!pendingMediaUris.contains(uri)) {
            if (pendingMediaUris.size() >= MAX_PENDING_MEDIA_URIS && !queryingMediaUris.contains(requestKey(uri))) {
                // A burst must not silently discard the remaining changes. Reconcile a
                // bounded recent window as well as the item URIs already queued.
                if (!pendingMediaUris.contains(null)) {
                    pendingMediaUris.add(null);
                }
            } else {
                pendingMediaUris.add(uri);
            }
        }
    }

    private static String requestKey(Uri uri) {
        int mediaId = getMediaIdFromUri(uri);
        String volume = getVolumeFromUri(uri);
        return mediaId < 0 ? "latest:" + volume : mediaKey(volume, mediaId);
    }

    private static ArrayList<Uri> takePendingMediaQueries() {
        synchronized (uriLock) {
            ArrayList<Uri> changes = new ArrayList<>();
            // Reserve slots and remove only those notifications in one atomic snapshot.
            // Notifications for in-flight URIs stay pending until that query finishes.
            for (Uri uri : new ArrayList<>(pendingMediaUris)) {
                String key = requestKey(uri);
                if (queryingMediaUris.contains(key)) {
                    repeatMediaQueries.add(key);
                } else if (queryingMediaUris.size() < MAX_REQUESTS) {
                    queryingMediaUris.add(key);
                    pendingMediaUris.remove(uri);
                    changes.add(uri);
                }
            }
            return changes;
        }
    }

    private static void finishMediaQuery(Context context, Uri uri) {
        synchronized (uriLock) {
            String key = requestKey(uri);
            queryingMediaUris.remove(key);
            repeatMediaQueries.remove(key);
            // Never remove from pendingMediaUris here: it may be a newer notification.
        }
        processDeferredMediaChanges(context);
    }

    private static void queryChangedMedia(Context context, Uri uri, int attempt) {
        String volume = getVolumeFromUri(uri);
        int mediaId = getMediaIdFromUri(uri);
        if (!hasGalleryPermission(context) || sharedIndex == null) {
            synchronized (uriLock) {
                if (sharedIndex == null) {
                    enqueueMediaUri(uri);
                }
                queryingMediaUris.remove(requestKey(uri));
                repeatMediaQueries.remove(requestKey(uri));
            }
            return;
        }
        final PagedGalleryIndex targetIndex = sharedIndex;
        Utilities.globalQueue.postRunnable(() -> {
            MediaQueryResult query = null;
            try {
                query = queryMediaEntries(context, volume, mediaId);
            } catch (Throwable e) {
                FileLog.e(e);
            }
            final MediaQueryResult queryResult = query;
            // Prepare any O(N) album compaction off the UI thread (deletions or bucket/date/type relocations).
            PreparedRemoval preparedDelete = null;
            HashMap<String, PreparedRemoval> preparedRelocations = null;
            if (targetIndex != null && !targetIndex.closed && queryResult != null) {
                if (queryResult.emptyCursor && mediaId >= 0) {
                    preparedDelete = targetIndex.prepareRemoval(volume, mediaId);
                } else if (!queryResult.entries.isEmpty()) {
                    for (MediaController.PhotoEntry entry : queryResult.entries) {
                        if (entry != null && entry.mediaStoreUri != null && targetIndex.needsRelocationSnapshot(entry)) {
                            String entryVol = Build.VERSION.SDK_INT >= 29 ? getVolumeFromUri(entry.mediaStoreUri) : "external";
                            PreparedRemoval reloc = targetIndex.prepareRemoval(entryVol, entry.imageId);
                            if (reloc != null) {
                                if (preparedRelocations == null) {
                                    preparedRelocations = new HashMap<>();
                                }
                                preparedRelocations.put(mediaKey(entryVol, entry.imageId), reloc);
                            }
                        }
                    }
                }
            }
            final PreparedRemoval finalPreparedDelete = preparedDelete;
            final HashMap<String, PreparedRemoval> finalPreparedRelocations = preparedRelocations;
            AndroidUtilities.runOnUIThread(() -> {
                ArrayList<MediaController.PhotoEntry> results = queryResult == null ? new ArrayList<>() : queryResult.entries;
                // A quick/full swap or a rescan can finish while the provider is reading.
                // Re-query the current index instead of publishing stale rows or album positions.
                if (targetIndex == null || targetIndex != sharedIndex || targetIndex.closed) {
                    if (sharedIndex != null && !sharedIndex.closed) {
                        queryChangedMedia(context, uri, 0);
                    } else {
                        finishMediaQuery(context, uri);
                    }
                    return;
                }
                boolean removed = reconcileMissingMedia(volume, mediaId, queryResult, finalPreparedDelete);
                if (sharedIndex != null) {
                    for (MediaController.PhotoEntry result : results) {
                        // Collection notifications are a reconciliation of new rows, not
                        // 128 redundant cell/cache invalidations on every picker opening.
                        if (mediaId < 0 && sharedIndex.containsMediaEntry(result)) {
                            continue;
                        }
                        if (finalPreparedRelocations != null && sharedIndex == targetIndex && result.mediaStoreUri != null) {
                            String entryVol = Build.VERSION.SDK_INT >= 29 ? getVolumeFromUri(result.mediaStoreUri) : "external";
                            PreparedRemoval reloc = finalPreparedRelocations.get(mediaKey(entryVol, result.imageId));
                            if (reloc != null) {
                                sharedIndex.applyRelocatedMediaEntry(result, reloc);
                                continue;
                            }
                        }
                        boolean inserted = sharedIndex.applyMediaEntry(result);
                        MediaController.updateGalleryEntry(result);
                        NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.pagedGalleryItemChanged, result, inserted);
                    }
                }
                // A collection event can arrive while a screenshot/video is IS_PENDING.
                // Even a successful query for older rows must retry the bounded window.
                if (!removed && (results.isEmpty() || mediaId < 0) && attempt < MAX_MEDIA_QUERY_RETRIES && sharedIndex != null) {
                    AndroidUtilities.runOnUIThread(() -> queryChangedMedia(context, uri, attempt + 1), 400L + attempt * 300L);
                } else {
                    finishMediaQuery(context, uri);
                }
            });
        });
    }

    private static boolean reconcileMissingMedia(String volume, int mediaId, MediaQueryResult result) {
        return reconcileMissingMedia(volume, mediaId, result, null);
    }

    private static boolean reconcileMissingMedia(String volume, int mediaId, MediaQueryResult result, PreparedRemoval prepared) {
        if (result == null || !result.emptyCursor || mediaId < 0 || sharedIndex == null) {
            return false;
        }
        Runnable notifyDeleted = () -> {
            MediaController.removeGalleryEntry(volume, mediaId);
            // Selection must be purged in the same UI turn, even during picker animations.
            NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.pagedGalleryItemDeleted, volume, mediaId);
        };
        boolean removed = prepared != null
                ? sharedIndex.applyPreparedRemoval(prepared, notifyDeleted, 0)
                : sharedIndex.removeMediaEntry(volume, mediaId);
        if (!removed) {
            return false;
        }
        notifyDeleted.run();
        return true;
    }

    private static final class MediaQueryResult {
        final ArrayList<MediaController.PhotoEntry> entries = new ArrayList<>();
        boolean emptyCursor;
    }

    private static int getMediaIdFromUri(Uri uri) {
        if (uri == null) {
            return -1;
        }
        try {
            String last = uri.getLastPathSegment();
            return last == null ? -1 : Integer.parseInt(last);
        } catch (Exception ignore) {
            return -1;
        }
    }

    private static String getVolumeFromUri(Uri uri) {
        if (uri == null || uri.getPathSegments().isEmpty()) {
            return "external";
        }
        String volume = uri.getPathSegments().get(0);
        return TextUtils.isEmpty(volume) ? "external" : volume;
    }

    private static MediaQueryResult queryMediaEntries(Context context, String requestedVolume, int mediaId) {
        MediaQueryResult result = new MediaQueryResult();
        ArrayList<MediaController.PhotoEntry> entries = result.entries;
        ContentResolver resolver = context.getContentResolver();
        String volume = Build.VERSION.SDK_INT >= 29 ? requestedVolume : "external";
        Uri filesUri = MediaStore.Files.getContentUri(volume);
        ArrayList<String> projectionList = new ArrayList<>(Arrays.asList(
                MediaStore.Files.FileColumns._ID,
                MediaStore.Files.FileColumns.MEDIA_TYPE,
                MediaStore.Files.FileColumns.BUCKET_ID,
                MediaStore.Files.FileColumns.BUCKET_DISPLAY_NAME,
                MediaStore.Files.FileColumns.DATE_ADDED,
                MediaStore.Images.ImageColumns.DATE_TAKEN,
                MediaStore.Files.FileColumns.DATE_MODIFIED,
                MediaStore.Files.FileColumns.DATA,
                MediaStore.Files.FileColumns.MIME_TYPE,
                MediaStore.Files.FileColumns.WIDTH,
                MediaStore.Files.FileColumns.HEIGHT,
                MediaStore.Files.FileColumns.SIZE,
                MediaStore.Video.VideoColumns.DURATION,
                MediaStore.Images.ImageColumns.ORIENTATION
        ));
        if (Build.VERSION.SDK_INT >= 29) {
            projectionList.add(MediaStore.MediaColumns.VOLUME_NAME);
            if (mediaId >= 0) {
                projectionList.add(MediaStore.MediaColumns.IS_PENDING);
            }
        }
        String selection = MediaStore.Files.FileColumns.MEDIA_TYPE + " IN (?, ?) AND " +
                MediaStore.Files.FileColumns.DATA + " IS NOT NULL AND " + MediaStore.Files.FileColumns.DATA + " != ''";
        ArrayList<String> args = new ArrayList<>(Arrays.asList(String.valueOf(IMAGE), String.valueOf(VIDEO)));
        if (Build.VERSION.SDK_INT >= 29 && mediaId < 0) {
            selection += " AND " + MediaStore.MediaColumns.IS_PENDING + " = 0";
        }
        if (mediaId >= 0) {
            selection += " AND " + MediaStore.Files.FileColumns._ID + " = ?";
            args.add(String.valueOf(mediaId));
        }
        // Discovery uses the indexed row ID, not DATE_TAKEN: imported photos may have
        // old or future capture dates. Display order is applied by insertRecent().
        String order = MediaStore.Files.FileColumns._ID + " DESC";
        int limit = mediaId >= 0 ? 1 : RECENT_MEDIA_QUERY_LIMIT;
        Cursor cursor = null;
        try {
            String[] projection = projectionList.toArray(new String[0]);
            String[] selectionArgs = args.toArray(new String[0]);
            if (Build.VERSION.SDK_INT >= 30) {
                Bundle queryArgs = new Bundle();
                queryArgs.putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection);
                queryArgs.putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, selectionArgs);
                queryArgs.putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, order);
                queryArgs.putInt(ContentResolver.QUERY_ARG_LIMIT, limit);
                queryArgs.putString(ContentResolver.QUERY_ARG_SQL_LIMIT, String.valueOf(limit));
                if (mediaId >= 0) {
                    queryArgs.putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE);
                }
                cursor = resolver.query(filesUri, projection, queryArgs, null);
            } else {
                Uri queryUri = Build.VERSION.SDK_INT == 29 && mediaId >= 0 ? MediaStore.setIncludePending(filesUri) : filesUri;
                cursor = resolver.query(queryUri, projection, selection, selectionArgs, order + " LIMIT " + limit);
            }
            if (cursor == null) {
                return result;
            }
            result.emptyCursor = cursor.getCount() == 0;
            int rows = 0;
            while (rows++ < limit && cursor.moveToNext()) {
                if (Build.VERSION.SDK_INT >= 29 && mediaId >= 0 && cursor.getColumnCount() > 15 && cursor.getInt(15) != 0) {
                    // Row is temporarily hidden (IS_PENDING=1); keep it eligible for retry without deleting.
                    continue;
                }
                int id = cursor.getInt(0);
                int type = cursor.getInt(1);
                int bucketId = cursor.isNull(2) ? 0 : cursor.getInt(2);
                String bucketName = cursor.getString(3);
                long dateAdded = cursor.getLong(4);
                long dateTaken = cursor.getLong(5);
                long dateModified = cursor.getLong(6);
                String path = cursor.getString(7);
                if (TextUtils.isEmpty(path)) {
                    continue;
                }
                String mimeType = cursor.getString(8);
                if (TextUtils.isEmpty(mimeType) || type != IMAGE && type != VIDEO) {
                    continue;
                }
                int width = cursor.getInt(9);
                int height = cursor.getInt(10);
                long size = cursor.getLong(11);
                int duration = (int) (cursor.getLong(12) / 1000);
                int orientation = cursor.getInt(13);
                String rowVolume = Build.VERSION.SDK_INT >= 29 ? cursor.getString(14) : "external";
                if (TextUtils.isEmpty(rowVolume)) {
                    rowVolume = volume;
                }
                long date = dateTaken > 0 ? dateTaken / 1000 : dateAdded > 0 ? dateAdded : dateModified;
                boolean video = type == VIDEO;
                MediaController.PhotoEntry entry = new MediaController.PhotoEntry(bucketId, id, date, path,
                        video ? 0 : orientation, video ? duration : 0, video, width, height, size);
                entry.mediaStoreUri = buildMediaUri(rowVolume, id, video);
                entry.bucketName = bucketName;
                entries.add(entry);
                }
            return result;
        } finally {
            if (cursor != null) {
                cursor.close();
            }
        }
    }

    private static Uri buildMediaUri(String volume, int id, boolean video) {
        Uri collection;
        if (Build.VERSION.SDK_INT >= 29) {
            collection = video ? MediaStore.Video.Media.getContentUri(volume) : MediaStore.Images.Media.getContentUri(volume);
        } else {
            collection = video ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI : MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        }
        return android.content.ContentUris.withAppendedId(collection, id);
    }

    private static String mediaKey(String volume, int id) {
        return (volume == null ? "external" : volume) + '\u0000' + id;
    }

    /**
     * Returns a composite (volume, id) Integer key for selection/order maps.
     * Primary volume and legacy entries without a volume URI preserve their exact imageId,
     * while removable/secondary volumes map to a deterministic negative key that never
     * collides with positive primary MediaStore row IDs or reserved sentinels (-1, 0).
     */
    public static Integer photoKey(MediaController.PhotoEntry entry) {
        if (entry == null) {
            return null;
        }
        if (Build.VERSION.SDK_INT < 29 || entry.mediaStoreUri == null) {
            return entry.imageId;
        }
        return photoKey(getVolumeFromUri(entry.mediaStoreUri), entry.imageId);
    }

    public static Integer photoKey(String volume, int id) {
        if (Build.VERSION.SDK_INT < 29 || TextUtils.isEmpty(volume)
                || "external".equals(volume) || "external_primary".equals(volume)) {
            return id;
        }
        int h = 0x811c9dc5;
        for (int i = 0; i < volume.length(); i++) {
            h ^= volume.charAt(i);
            h *= 0x01000193;
        }
        h ^= 0x9e3779b9;
        h ^= id;
        h *= 0x85ebca6b;
        h ^= (h >>> 13);
        h |= 0x80000000;
        if (h == -1 || h == Integer.MIN_VALUE) {
            h = -2;
        }
        return h;
    }

    private boolean containsMediaEntry(MediaController.PhotoEntry entry) {
        String volume = Build.VERSION.SDK_INT >= 29 ? getVolumeFromUri(entry.mediaStoreUri) : "external";
        SparseIntArray positions = basePositionsByVolume.get(volume);
        return positions != null && positions.indexOfKey(entry.imageId) >= 0;
    }

    private static boolean matchesVolume(String requested, String actual) {
        // "external" is MediaStore's aggregate of primary and removable volumes.
        return requested.equals(actual) || "external".equals(requested) && !"internal".equals(actual);
    }

    public static boolean matchesMediaEntry(String volume, int id, MediaController.PhotoEntry entry) {
        // Legacy album/selection entries have only the MediaStore row ID.
        return entry != null && entry.imageId == id && (entry.mediaStoreUri == null
                || matchesVolume(volume, getVolumeFromUri(entry.mediaStoreUri)));
    }

    private static final class DeletedKey {
        final String requestedVolume;
        final String actualVolume;
        final int id;
        final int globalPosition;

        DeletedKey(String requestedVolume, String actualVolume, int id, int globalPosition) {
            this.requestedVolume = requestedVolume;
            this.actualVolume = actualVolume;
            this.id = id;
            this.globalPosition = globalPosition;
        }
    }

    private static final class PreparedRemoval {
        final PagedGalleryIndex owner;
        final int expectedVersion;
        final ArrayList<DeletedKey> deletedKeys;
        final HashSet<Integer> removedGlobals;
        final IdentityHashMap<Album, IntList> compactedPositions;

        PreparedRemoval(PagedGalleryIndex owner, int expectedVersion, ArrayList<DeletedKey> deletedKeys,
                        HashSet<Integer> removedGlobals, IdentityHashMap<Album, IntList> compactedPositions) {
            this.owner = owner;
            this.expectedVersion = expectedVersion;
            this.deletedKeys = deletedKeys;
            this.removedGlobals = removedGlobals;
            this.compactedPositions = compactedPositions;
        }
    }

    private boolean needsRelocation(int basePosition, MediaController.PhotoEntry entry) {
        if (basePosition < 0 || basePosition >= dates.length || entry == null) {
            return false;
        }
        if (entry.dateTaken != dates[basePosition]) {
            return true;
        }
        if (buckets != null && basePosition < buckets.length && entry.bucketId != buckets[basePosition]) {
            return true;
        }
        if (types != null && basePosition < types.length && (entry.isVideo ? VIDEO : IMAGE) != types[basePosition]) {
            return true;
        }
        return false;
    }

    private boolean isChronologicallyRecent(MediaController.PhotoEntry entry) {
        if (entry == null) {
            return false;
        }
        synchronized (stateLock) {
            if (allMedia.positions.size == 0) {
                return true;
            }
            int newestGlobal = allMedia.globalPosition(0);
            if (newestGlobal < 0 || newestGlobal >= dates.length) {
                return true;
            }
            long newestDate = dates[newestGlobal];
            if (entry.dateTaken != newestDate) {
                return entry.dateTaken > newestDate;
            }
            return entry.imageId >= ids[newestGlobal];
        }
    }

    private boolean needsRelocationSnapshot(MediaController.PhotoEntry entry) {
        if (closed || entry == null || entry.mediaStoreUri == null) {
            return false;
        }
        String volume = Build.VERSION.SDK_INT >= 29 ? getVolumeFromUri(entry.mediaStoreUri) : "external";
        int basePosition;
        synchronized (stateLock) {
            SparseIntArray volumePositions = basePositionsByVolume.get(volume);
            basePosition = volumePositions == null ? -2 : volumePositions.get(entry.imageId, -2);
        }
        return basePosition >= 0 && needsRelocation(basePosition, entry) && isChronologicallyRecent(entry);
    }

    /**
     * Computes compacted album IntLists off the UI thread without mutating live state.
     * Safe to invoke from any background queue.
     */
    PreparedRemoval prepareRemoval(String volume, int id) {
        HashMap<String, HashSet<Integer>> single = new HashMap<>(1);
        HashSet<Integer> idSet = new HashSet<>(1);
        idSet.add(id);
        single.put(volume == null ? "external" : volume, idSet);
        return prepareBatchRemoval(single);
    }

    PreparedRemoval prepareBatchRemoval(Map<String, ? extends Collection<Integer>> idsByVolume) {
        if (closed || idsByVolume == null || idsByVolume.isEmpty()) {
            return null;
        }
        final int version;
        final ArrayList<DeletedKey> deletedKeys = new ArrayList<>();
        final HashSet<Integer> removedGlobals = new HashSet<>();
        final IdentityHashMap<Album, IntList> albumSnapshots = new IdentityHashMap<>();
        synchronized (stateLock) {
            if (closed) {
                return null;
            }
            version = structuralVersion;
            for (Map.Entry<String, ? extends Collection<Integer>> req : idsByVolume.entrySet()) {
                String requestedVol = req.getKey();
                Collection<Integer> reqIds = req.getValue();
                if (reqIds == null || reqIds.isEmpty()) {
                    continue;
                }
                for (Map.Entry<String, SparseIntArray> item : basePositionsByVolume.entrySet()) {
                    if (!matchesVolume(requestedVol, item.getKey())) {
                        continue;
                    }
                    SparseIntArray positions = item.getValue();
                    for (Integer idObj : reqIds) {
                        if (idObj == null) continue;
                        int id = idObj;
                        int idx = positions.indexOfKey(id);
                        if (idx >= 0) {
                            int global = positions.valueAt(idx);
                            deletedKeys.add(new DeletedKey(requestedVol, item.getKey(), id, global));
                            if (global >= 0) {
                                removedGlobals.add(global);
                            }
                        }
                    }
                }
            }
            if (deletedKeys.isEmpty()) {
                return null;
            }
            if (!removedGlobals.isEmpty()) {
                for (Album a : albums) albumSnapshots.put(a, a.positions);
                for (Album a : photoAlbums) albumSnapshots.put(a, a.positions);
                albumSnapshots.put(allMedia, allMedia.positions);
                albumSnapshots.put(allPhotos, allPhotos.positions);
                albumSnapshots.put(allVideos, allVideos.positions);
            }
        }
        IdentityHashMap<Album, IntList> compacted = new IdentityHashMap<>(albumSnapshots.size());
        if (!removedGlobals.isEmpty()) {
            for (Map.Entry<Album, IntList> snap : albumSnapshots.entrySet()) {
                IntList oldList = snap.getValue();
                IntList nextList = oldList.copyWithout(removedGlobals);
                if (nextList != oldList) {
                    compacted.put(snap.getKey(), nextList);
                }
            }
        }
        return new PreparedRemoval(this, version, deletedKeys, removedGlobals, compacted);
    }

    /**
     * Applies a background-prepared removal on the UI thread in O(albums) — no O(N) scan on UI.
     * On structuralVersion mismatch, re-enqueues preparation to indexBuildQueue instead of
     * running O(N) compaction synchronously on the UI thread.
     */
    boolean applyRelocatedMediaEntry(MediaController.PhotoEntry result, PreparedRemoval reloc) {
        if (closed || result == null) {
            return false;
        }
        Runnable applyRelocated = () -> {
            if (closed || (sharedIndex != null && sharedIndex != this)) {
                return;
            }
            boolean inserted = applyMediaEntry(result);
            MediaController.updateGalleryEntry(result);
            NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.pagedGalleryItemChanged, result, inserted);
        };
        if (reloc != null) {
            if (!applyPreparedRemoval(reloc, applyRelocated, 0)) {
                return false;
            }
        }
        applyRelocated.run();
        return true;
    }

    private boolean applyPreparedRemoval(PreparedRemoval prepared) {
        return applyPreparedRemoval(prepared, null, 0);
    }

    private boolean applyPreparedRemoval(PreparedRemoval prepared, Runnable onRetryApplied, int retryAttempt) {
        if (closed || prepared == null || prepared.owner != this || prepared.deletedKeys.isEmpty()) {
            return false;
        }
        if (prepared.deletedKeys.size() > BATCH_DELETE_REBUILD_LIMIT) {
            triggerCompactBackgroundRebuild();
            return false;
        }
        if (prepared.expectedVersion != structuralVersion) {
            if (retryAttempt >= MAX_REMOVAL_RETRIES) {
                if (sharedIndex == this && !closed) {
                    needsIncrementalSync = true;
                }
                return false;
            }
            final HashMap<String, HashSet<Integer>> retryMap = new HashMap<>();
            for (int i = 0; i < prepared.deletedKeys.size(); i++) {
                DeletedKey dk = prepared.deletedKeys.get(i);
                retryMap.computeIfAbsent(dk.requestedVolume, k -> new HashSet<>()).add(dk.id);
            }
            final int nextAttempt = retryAttempt + 1;
            indexBuildQueue.postRunnable(() -> {
                if (closed) {
                    return;
                }
                final PreparedRemoval nextPrepared = prepareBatchRemoval(retryMap);
                if (nextPrepared == null || nextPrepared.deletedKeys.isEmpty()) {
                    // A concurrent removal already consumed the old slot. Reconcile from
                    // MediaStore rather than dropping the rest of the batch or reviving it.
                    requestCompactRebuild();
                    return;
                }
                AndroidUtilities.runOnUIThread(() -> {
                    if (closed) {
                        return;
                    }
                    if (applyPreparedRemoval(nextPrepared, onRetryApplied, nextAttempt) && onRetryApplied != null) {
                        onRetryApplied.run();
                    }
                });
            });
            return false;
        }
        final PreparedRemoval resolved = prepared;
        HashSet<Integer> deletedIds = null;
        if (resolved.deletedKeys.size() > 8) {
            deletedIds = new HashSet<>(resolved.deletedKeys.size() * 2);
            for (int i = 0; i < resolved.deletedKeys.size(); i++) {
                deletedIds.add(resolved.deletedKeys.get(i).id);
            }
        }
        final HashSet<Integer> finalDeletedIds = deletedIds;
        boolean found = false;
        HashSet<Album> affected;
        synchronized (stateLock) {
            for (DeletedKey dk : resolved.deletedKeys) {
                SparseIntArray positions = basePositionsByVolume.get(dk.actualVolume);
                if (positions != null && positions.indexOfKey(dk.id) >= 0) {
                    found = true;
                    int global = positions.get(dk.id);
                    if (global >= 0) {
                        cache.remove(global);
                        unavailable.remove(global);
                    }
                    positions.delete(dk.id);
                    recentByKey.remove(mediaKey(dk.actualVolume, dk.id));
                }
            }
            if (!found) {
                return false;
            }
            for (Map.Entry<Album, IntList> entry : resolved.compactedPositions.entrySet()) {
                entry.getKey().positions = entry.getValue();
            }
            affected = new HashSet<>(albums);
            affected.addAll(photoAlbums);
            affected.add(allMedia);
            affected.add(allPhotos);
            affected.add(allVideos);
            for (Album album : affected) {
                if (!album.recentEntries.isEmpty()) {
                    album.recentEntries.removeIf(entry -> matchesAnyDeleted(resolved.deletedKeys, finalDeletedIds, entry));
                }
            }
            albums.removeIf(album -> album != allMedia && album.size() == 0);
            photoAlbums.removeIf(album -> album != allPhotos && album.size() == 0);
            structuralVersion++;
        }
        for (Album album : affected) {
            if (matchesAnyDeleted(resolved.deletedKeys, finalDeletedIds, album.coverPhoto)) {
                album.coverPhoto = getCachedPhoto(album, 0);
                if (album.coverPhoto == null && album.size() > 0) {
                    requestPage(album, 0, new Listener() {
                        @Override
                        public void onIndexReady(PagedGalleryIndex index) {
                        }

                        @Override
                        public void onPageReady() {
                            album.coverPhoto = getCachedPhoto(album, 0);
                            if (album.coverPhoto != null) {
                                NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.pagedGalleryItemChanged, album.coverPhoto, false);
                            }
                        }
                    });
                }
            }
        }
        return true;
    }

    private static boolean matchesAnyDeleted(ArrayList<DeletedKey> deletedKeys, HashSet<Integer> deletedIds, MediaController.PhotoEntry entry) {
        if (entry == null) {
            return false;
        }
        if (deletedIds != null && !deletedIds.contains(entry.imageId)) {
            return false;
        }
        for (int i = 0; i < deletedKeys.size(); i++) {
            DeletedKey dk = deletedKeys.get(i);
            if (matchesMediaEntry(dk.actualVolume, dk.id, entry)) {
                return true;
            }
        }
        return false;
    }

    private boolean removeMediaEntry(String volume, int id) {
        if (closed) {
            return false;
        }
        PreparedRemoval prepared = prepareRemoval(volume, id);
        return prepared != null && applyPreparedRemoval(prepared);
    }

    private void requestCompactRebuild() {
        AndroidUtilities.runOnUIThread(() -> {
            if (!closed && sharedIndex == this) {
                triggerCompactBackgroundRebuild();
            }
        });
    }

    private void triggerCompactBackgroundRebuild() {
        if (closed) {
            return;
        }
        sharedDirty = true;
        if (sharedIndex == this) {
            if (sharedSignal == null) {
                if (hasGalleryPermission(context)) {
                    startSharedLoad(context);
                } else {
                    clearSharedIndex();
                }
            } else if (pendingSharedRefresh == null) {
                scheduleSharedRefresh(context);
            }
        }
    }

    private boolean applyMediaEntry(MediaController.PhotoEntry entry) {
        return applyMediaEntry(entry, false);
    }

    private boolean applyMediaEntry(MediaController.PhotoEntry entry, boolean deferRebuild) {
        if (closed || entry == null || entry.mediaStoreUri == null) {
            return false;
        }
        String volume = Build.VERSION.SDK_INT >= 29 ? entry.mediaStoreUri.getPathSegments().get(0) : "external";
        String key = mediaKey(volume, entry.imageId);
        SparseIntArray volumePositions;
        int basePosition;
        synchronized (stateLock) {
            volumePositions = basePositionsByVolume.get(volume);
            basePosition = volumePositions == null ? -2 : volumePositions.get(entry.imageId, -2);
        }
        if (basePosition >= 0) {
            if (needsRelocation(basePosition, entry)) {
                if (isChronologicallyRecent(entry)) {
                    // Bucket, date, or media type changed and item is >= newest base item:
                    // remove old base slot and re-insert sorted in recentEntries.
                    removeMediaEntry(volume, entry.imageId);
                    synchronized (stateLock) {
                        volumePositions = basePositionsByVolume.get(volume);
                    }
                } else {
                    // Historical item (older than newest base item): update cached metadata in place
                    // and trigger a compact background rebuild/resort rather than promoting to top.
                    boolean wasCached = cache.containsKey(basePosition);
                    cache.remove(basePosition);
                    unavailable.remove(basePosition);
                    if (wasCached) {
                        cache.put(basePosition, entry);
                    }
                    updateCovers(entry);
                    if (!deferRebuild) {
                        triggerCompactBackgroundRebuild();
                    } else {
                        sharedDirty = true;
                    }
                    return false;
                }
            } else {
                boolean wasCached = cache.containsKey(basePosition);
                cache.remove(basePosition);
                unavailable.remove(basePosition);
                if (wasCached) {
                    cache.put(basePosition, entry);
                }
                updateCovers(entry);
                return false;
            }
        }

        MediaController.PhotoEntry previous = recentByKey.get(key);
        if (!isChronologicallyRecent(entry)) {
            if (previous != null) {
                synchronized (stateLock) {
                    recentByKey.remove(key);
                    if (volumePositions != null) {
                        volumePositions.delete(entry.imageId);
                    }
                    allMedia.recentEntries.remove(previous);
                    removeRecentFromOldAlbums(previous);
                    structuralVersion++;
                }
            }
            if (!deferRebuild) {
                triggerCompactBackgroundRebuild();
            } else {
                sharedDirty = true;
            }
            return false;
        }
        if (previous == null && recentByKey.size() >= MAX_RECENT_MEDIA_ENTRIES) {
            sharedDirty = true;
            scheduleSharedRefresh(context);
            return false;
        }
        if (previous != null && (previous.bucketId != entry.bucketId || previous.isVideo != entry.isVideo)) {
            removeRecentFromOldAlbums(previous);
        }
        synchronized (stateLock) {
            recentByKey.put(key, entry);
            if (volumePositions == null) {
                volumePositions = new SparseIntArray();
                basePositionsByVolume.put(volume, volumePositions);
            }
            volumePositions.put(entry.imageId, -1);
            insertRecent(allMedia, entry);
            if (entry.isVideo) {
                insertRecent(allVideos, entry);
                if (!albums.contains(allVideos)) {
                    albums.add(albums.contains(allPhotos) ? 2 : 1, allVideos);
                }
            } else {
                insertRecent(allPhotos, entry);
                if (!albums.contains(allPhotos)) {
                    albums.add(1, allPhotos);
                }
            }

            Album bucket = entry.bucketId == 0 ? allMedia : findBucket(albums, entry.bucketId, false);
            boolean newMediaAlbum = bucket == null && entry.bucketId != 0;
            if (bucket == null) {
                bucket = new Album(entry.bucketId, TextUtils.isEmpty(entry.bucketName) ? "" : entry.bucketName, false, false, new IntList());
                int index = 0;
                while (index < albums.size() && albums.get(index).bucketId == 0) {
                    index++;
                }
                albums.add(index, bucket);
            }
            insertRecent(bucket, entry);

            boolean newPhotoAlbum = false;
            if (!entry.isVideo) {
                Album photoBucket = entry.bucketId == 0 ? allPhotos : findBucket(photoAlbums, entry.bucketId, false);
                newPhotoAlbum = photoBucket == null && entry.bucketId != 0;
                if (photoBucket == null) {
                    photoBucket = new Album(entry.bucketId, bucket.name, false, false, new IntList());
                    int index = 0;
                    while (index < photoAlbums.size() && photoAlbums.get(index).bucketId == 0) {
                        index++;
                    }
                    photoAlbums.add(index, photoBucket);
                }
                insertRecent(photoBucket, entry);
            }
            structuralVersion++;
            updateCovers(entry);
            return previous == null || newMediaAlbum || newPhotoAlbum;
        }
    }

    private void removeRecentFromOldAlbums(MediaController.PhotoEntry previous) {
        if (previous == null) {
            return;
        }
        synchronized (stateLock) {
            if (previous.isVideo) {
                allVideos.recentEntries.remove(previous);
            } else {
                allPhotos.recentEntries.remove(previous);
                Album oldPhotoBucket = findBucket(photoAlbums, previous.bucketId, false);
                if (oldPhotoBucket != null) {
                    oldPhotoBucket.recentEntries.remove(previous);
                }
            }
            Album oldBucket = findBucket(albums, previous.bucketId, false);
            if (oldBucket != null) {
                oldBucket.recentEntries.remove(previous);
            }
            albums.removeIf(album -> album != allMedia && album.size() == 0);
            photoAlbums.removeIf(album -> album != allPhotos && album.size() == 0);
        }
    }

    private static Album findBucket(ArrayList<Album> source, int bucketId, boolean videoOnly) {
        if (bucketId == 0) {
            return null;
        }
        for (Album album : source) {
            if (album.bucketId == bucketId && album.videoOnly == videoOnly) {
                return album;
            }
        }
        return null;
    }

    private static void insertRecent(Album album, MediaController.PhotoEntry entry) {
        if (album == null) {
            return;
        }
        int existing = -1;
        for (int i = 0; i < album.recentEntries.size(); i++) {
            MediaController.PhotoEntry current = album.recentEntries.get(i);
            if (current.mediaStoreUri != null && current.mediaStoreUri.equals(entry.mediaStoreUri)) {
                existing = i;
                break;
            }
        }
        if (existing >= 0) {
            album.recentEntries.remove(existing);
        }
        int position = 0;
        while (position < album.recentEntries.size()
                && (album.recentEntries.get(position).dateTaken > entry.dateTaken
                || album.recentEntries.get(position).dateTaken == entry.dateTaken
                && album.recentEntries.get(position).imageId > entry.imageId)) {
            position++;
        }
        album.recentEntries.add(position, entry);
        if (album.coverPhoto == null || entry.dateTaken >= album.coverPhoto.dateTaken) {
            album.coverPhoto = entry;
        }
    }

    private void updateCovers(MediaController.PhotoEntry entry) {
        updateAlbumCover(allMedia, entry);
        if (entry.isVideo) {
            updateAlbumCover(allVideos, entry);
        } else {
            updateAlbumCover(allPhotos, entry);
        }
        updateBucketCover(albums, entry);
        if (!entry.isVideo) {
            updateBucketCover(photoAlbums, entry);
        }
    }

    private static void updateBucketCover(ArrayList<Album> source, MediaController.PhotoEntry entry) {
        Album bucket = findBucket(source, entry.bucketId, false);
        updateAlbumCover(bucket, entry);
    }

    private static void updateAlbumCover(Album album, MediaController.PhotoEntry entry) {
        if (album != null && (album.coverPhoto == null || album.coverPhoto.mediaStoreUri != null && album.coverPhoto.mediaStoreUri.equals(entry.mediaStoreUri) || entry.dateTaken > album.coverPhoto.dateTaken)) {
            album.coverPhoto = entry;
        }
    }

    public int findPosition(Album album, MediaController.PhotoEntry entry) {
        if (album == null || entry == null) {
            return -1;
        }
        for (int i = 0; i < album.recentEntries.size(); i++) {
            MediaController.PhotoEntry recent = album.recentEntries.get(i);
            if (recent.mediaStoreUri != null && recent.mediaStoreUri.equals(entry.mediaStoreUri)) {
                return i;
            }
        }
        if (entry.mediaStoreUri == null) {
            return -1;
        }
        String volume = Build.VERSION.SDK_INT >= 29 ? getVolumeFromUri(entry.mediaStoreUri) : "external";
        SparseIntArray positions = basePositionsByVolume.get(volume);
        int global = positions == null ? -1 : positions.get(entry.imageId, -1);
        if (global < 0) {
            return -1;
        }
        int local = Arrays.binarySearch(album.positions.values, 0, album.positions.size, global);
        return local < 0 ? -1 : album.recentEntries.size() + local;
    }

    public static void removeSharedListener(Listener listener) {
        waitingListeners.remove(listener);
        activeListeners.remove(listener);
        maybeUnregisterObserverIfIdle();
    }

    public static boolean isSharedRefreshPending() {
        return sharedDirty || sharedSignal != null || pendingSharedRefresh != null;
    }

    private static void scheduleSharedRefresh(Context context) {
        if (pendingSharedRefresh != null) {
            AndroidUtilities.cancelRunOnUIThread(pendingSharedRefresh);
        }
        pendingSharedRefresh = () -> {
            pendingSharedRefresh = null;
            if (sharedDirty && sharedSignal == null) {
                if (hasGalleryPermission(context)) {
                    startSharedLoad(context);
                } else {
                    clearSharedIndex();
                }
            }
        };
        AndroidUtilities.runOnUIThread(pendingSharedRefresh, 15000);
    }

    private static boolean hasGalleryPermission(Context context) {
        if (Build.VERSION.SDK_INT < 23) {
            return true;
        }
        if (Build.VERSION.SDK_INT >= 33) {
            return context.checkSelfPermission(android.Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED ||
                    context.checkSelfPermission(android.Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED ||
                    Build.VERSION.SDK_INT >= 34 && context.checkSelfPermission(android.Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED;
        }
        return context.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    private static void startQuickPreviewLoad(Context context) {
        final Context appContext = context.getApplicationContext();
        final CancellationSignal signal = quickSignal = new CancellationSignal();
        pageLoadExecutor.execute(() -> {
            PagedGalleryIndex preview = null;
            try {
                HashMap<String, VolumeCheckpoint> checkpoints = readVolumeCheckpoints(appContext);
                preview = buildQuick(appContext, signal, QUICK_PREVIEW_LIMIT);
                if (preview != null) {
                    preview.volumeCheckpoints = checkpoints;
                }
            } catch (Throwable e) {
                if (!signal.isCanceled()) {
                    FileLog.e(e);
                }
            }
            final PagedGalleryIndex result = preview;
            AndroidUtilities.runOnUIThread(() -> {
                if (quickSignal != signal) {
                    if (result != null) {
                        result.close();
                    }
                    return;
                }
                quickSignal = null;
                if (result == null) {
                    return;
                }
                if (sharedIndex != null && !sharedIndex.partial) {
                    result.close();
                    return;
                }
                if (sharedIndex == null) {
                    sharedIndex = result;
                    ArrayList<Listener> listeners = new ArrayList<>(waitingListeners);
                    for (Listener listener : listeners) {
                        listener.onIndexReady(result);
                    }
                } else {
                    result.close();
                }
            });
        });
    }

    private static void startSharedLoad(Context context) {
        registerMediaStoreObserver(context);
        if (pendingSharedRefresh != null) {
            AndroidUtilities.cancelRunOnUIThread(pendingSharedRefresh);
            pendingSharedRefresh = null;
        }
        sharedDirty = false;
        needsIncrementalSync = false;
        final CancellationSignal signal = sharedSignal = new CancellationSignal();
        load(context, signal, new Listener() {
            @Override
            public void onIndexReady(PagedGalleryIndex index) {
                if (sharedSignal != signal) {
                    if (index != null) {
                        index.close();
                    }
                    return;
                }
                sharedSignal = null;
                if (quickSignal != null) {
                    quickSignal.cancel();
                    quickSignal = null;
                }
                if (sharedDirty && pendingSharedRefresh == null) {
                    scheduleSharedRefresh(context);
                }
                if (index != null) {
                    PagedGalleryIndex old = sharedIndex;
                    if (old != null) {
                        index.adoptCachedEntries(old);
                    }
                    sharedIndex = index;
                    notifyWaitingListeners(index);
                    if (old != null) {
                        NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.pagedGalleryIndexDidLoad, index);
                        old.close();
                    }
                    processDeferredMediaChanges(context);
                } else {
                    needsIncrementalSync = true;
                    notifyWaitingListeners(sharedIndex);
                    if (sharedIndex != null) {
                        processDeferredMediaChanges(context);
                    }
                }
                maybeUnregisterObserverIfIdle();
            }

            @Override
            public void onPageReady() {
            }
        });
    }

    private static void notifyWaitingListeners(PagedGalleryIndex index) {
        ArrayList<Listener> listeners = new ArrayList<>(waitingListeners);
        waitingListeners.clear();
        for (Listener listener : listeners) {
            listener.onIndexReady(index);
        }
    }

    private static void processDeferredMediaChanges(Context context) {
        if (sharedIndex == null || !hasGalleryPermission(context)) {
            return;
        }
        for (Uri changedUri : takePendingMediaQueries()) {
            queryChangedMedia(context, changedUri, 0);
        }
    }

    public static PagedGalleryIndex current() {
        return sharedIndex != null && !sharedIndex.closed ? sharedIndex : null;
    }

    public static boolean isSharedIndexActive() {
        return mediaStoreObserver != null && (sharedIndex != null && !sharedIndex.closed || sharedSignal != null);
    }

    public interface Listener {
        void onIndexReady(PagedGalleryIndex index);
        void onPageReady();
        default boolean isGalleryVisible() {
            return true;
        }
    }

    public static final class Album {
        public final int bucketId;
        public final String name;
        public final boolean videoOnly;
        public MediaController.PhotoEntry coverPhoto;
        private final boolean allMedia;
        private volatile IntList positions;
        private final ArrayList<MediaController.PhotoEntry> recentEntries = new ArrayList<>();

        private Album(int bucketId, String name, boolean videoOnly, boolean allMedia, IntList positions) {
            this.bucketId = bucketId;
            this.name = name;
            this.videoOnly = videoOnly;
            this.allMedia = allMedia;
            this.positions = positions;
        }

        public int size() {
            return recentEntries.size() + positions.size;
        }

        private int globalPosition(int position) {
            return positions.values[position];
        }
    }

    private static final class IntList {
        private int[] values;
        private int size;

        private IntList() {
            this(16);
        }

        private IntList(int initialCapacity) {
            this.values = new int[Math.max(16, initialCapacity)];
        }

        private void add(int value) {
            if (size == values.length) {
                int[] bigger = new int[values.length * 2];
                System.arraycopy(values, 0, bigger, 0, size);
                values = bigger;
            }
            values[size++] = value;
        }

        private void removeAll(HashSet<Integer> removed) {
            if (removed.isEmpty()) {
                return;
            }
            int remaining = 0;
            for (int i = 0; i < size; i++) {
                if (!removed.contains(values[i])) {
                    values[remaining++] = values[i];
                }
            }
            size = remaining;
        }

        private IntList copyWithout(HashSet<Integer> removed) {
            if (removed == null || removed.isEmpty() || size == 0) {
                return this;
            }
            if (removed.size() == 1) {
                int target = removed.iterator().next();
                int idx = Arrays.binarySearch(values, 0, size, target);
                if (idx < 0) {
                    return this;
                }
                IntList copy = new IntList(Math.max(16, size - 1));
                if (idx > 0) {
                    System.arraycopy(values, 0, copy.values, 0, idx);
                }
                int tail = size - idx - 1;
                if (tail > 0) {
                    System.arraycopy(values, idx + 1, copy.values, idx, tail);
                }
                copy.size = size - 1;
                return copy;
            }
            int removedCount = 0;
            for (int i = 0; i < size; i++) {
                if (removed.contains(values[i])) {
                    removedCount++;
                }
            }
            if (removedCount == 0) {
                return this;
            }
            IntList copy = new IntList(Math.max(16, size - removedCount));
            int dst = 0;
            for (int i = 0; i < size; i++) {
                int v = values[i];
                if (!removed.contains(v)) {
                    copy.values[dst++] = v;
                }
            }
            copy.size = dst;
            return copy;
        }
    }

    private static final class LongList {
        private long[] values;
        private int size;

        private LongList() {
            this(16);
        }

        private LongList(int initialCapacity) {
            this.values = new long[Math.max(16, initialCapacity)];
        }

        private void add(long value) {
            if (size == values.length) {
                long[] bigger = new long[values.length * 2];
                System.arraycopy(values, 0, bigger, 0, size);
                values = bigger;
            }
            values[size++] = value;
        }
    }

    private static final class ByteList {
        private byte[] values;
        private int size;

        private ByteList() {
            this(16);
        }

        private ByteList(int initialCapacity) {
            this.values = new byte[Math.max(16, initialCapacity)];
        }

        private void add(byte value) {
            if (size == values.length) {
                byte[] bigger = new byte[values.length * 2];
                System.arraycopy(values, 0, bigger, 0, size);
                values = bigger;
            }
            values[size++] = value;
        }
    }

    private static final class BucketBuilder {
        final int bucketId;
        final int firstGlobalPos;
        final IntList positions = new IntList();

        BucketBuilder(int bucketId, int firstGlobalPos) {
            this.bucketId = bucketId;
            this.firstGlobalPos = firstGlobalPos;
        }
    }

    private final Context context;
    private final int[] ids;
    private final long[] dates;
    private int[] buckets;
    private byte[] types;
    private final String[] volumeTable;
    private final byte[] volumeIndices;
    private final long[] volumeHashPrefixes;
    private final Object stateLock = new Object();
    private volatile int structuralVersion;
    private final HashMap<String, SparseIntArray> basePositionsByVolume;
    private final ArrayList<Album> albums;
    private final ArrayList<Album> photoAlbums;
    private final Album allMedia;
    private final Album allPhotos;
    private final Album allVideos;
    private final LinkedHashMap<Integer, MediaController.PhotoEntry> cache = new LinkedHashMap<Integer, MediaController.PhotoEntry>(CACHE_SIZE, .75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Integer, MediaController.PhotoEntry> eldest) {
            return size() > CACHE_SIZE;
        }
    };
    private static final int MAX_DEFERRED_PAGES = 16;

    private static final class DeferredPageRequest {
        final Album album;
        final int start;

        DeferredPageRequest(Album album, int start) {
            this.album = album;
            this.start = start;
        }
    }

    private final HashSet<String> inFlight = new HashSet<>();
    private final LinkedHashMap<String, DeferredPageRequest> deferredPages = new LinkedHashMap<>();
    private final HashMap<String, ArrayList<Listener>> pageListeners = new HashMap<>();
    private final HashSet<Integer> unavailable = new HashSet<>();
    private final HashMap<String, MediaController.PhotoEntry> recentByKey = new HashMap<>();
    private boolean partial;
    private boolean closed;

    private PagedGalleryIndex(Context context, int[] ids, long[] dates, String[] volumeTable, byte[] volumeIndices, HashMap<String, SparseIntArray> basePositionsByVolume, ArrayList<Album> albums,
                              ArrayList<Album> photoAlbums, Album allMedia, Album allPhotos, Album allVideos) {
        this.context = context.getApplicationContext();
        this.ids = ids;
        this.dates = dates;
        this.volumeTable = volumeTable;
        this.volumeIndices = volumeIndices;
        this.volumeHashPrefixes = new long[volumeTable.length];
        for (int i = 0; i < volumeTable.length; i++) {
            this.volumeHashPrefixes[i] = computeVolumeHashPrefix(volumeTable[i]);
        }
        this.basePositionsByVolume = basePositionsByVolume;
        this.albums = albums;
        this.photoAlbums = photoAlbums;
        this.allMedia = allMedia;
        this.allPhotos = allPhotos;
        this.allVideos = allVideos;
    }

    public boolean isPartial() {
        return partial;
    }

    public boolean isClosed() {
        return closed;
    }

    private int trimCacheTo(int maxEntries) {
        if (cache.size() <= maxEntries) {
            return 0;
        }
        int trimmed = 0;
        Iterator<Map.Entry<Integer, MediaController.PhotoEntry>> it = cache.entrySet().iterator();
        while (cache.size() > maxEntries && it.hasNext()) {
            it.next();
            it.remove();
            trimmed++;
        }
        return trimmed;
    }

    void adoptCachedEntries(PagedGalleryIndex previous) {
        if (previous == null || previous.closed || closed) {
            return;
        }
        boolean overwriteExisting = previous.partial;
        for (MediaController.PhotoEntry entry : previous.cache.values()) {
            adoptSingleEntry(previous, entry, overwriteExisting);
        }
        for (MediaController.PhotoEntry entry : previous.recentByKey.values()) {
            adoptSingleEntry(previous, entry, overwriteExisting);
        }
    }

    private boolean canAdoptVolume(PagedGalleryIndex previous, String volume) {
        HashMap<String, VolumeCheckpoint> oldCps = previous.volumeCheckpoints;
        HashMap<String, VolumeCheckpoint> newCps = this.volumeCheckpoints;
        if (oldCps == null && newCps == null) {
            return Build.VERSION.SDK_INT < 30;
        }
        if (oldCps == null || newCps == null || TextUtils.isEmpty(volume)) {
            return false;
        }
        VolumeCheckpoint oldCp = oldCps.get(volume);
        VolumeCheckpoint newCp = newCps.get(volume);
        return oldCp != null && newCp != null
                && !TextUtils.isEmpty(oldCp.version)
                && oldCp.equals(newCp);
    }

    private void adoptSingleEntry(PagedGalleryIndex previous, MediaController.PhotoEntry entry, boolean overwriteExisting) {
        if (entry == null || entry.mediaStoreUri == null) {
            return;
        }
        String volume = Build.VERSION.SDK_INT >= 29 ? getVolumeFromUri(entry.mediaStoreUri) : "external";
        if (!canAdoptVolume(previous, volume)) {
            return;
        }
        SparseIntArray positions = basePositionsByVolume.get(volume);
        if (positions == null) {
            return;
        }
        int global = positions.get(entry.imageId, -1);
        if (global >= 0 && (overwriteExisting || !cache.containsKey(global))) {
            cache.put(global, entry);
        }
    }

    private String volumeAt(int global) {
        return volumeTable[volumeIndices[global] & 0xFF];
    }

    private static long computeVolumeHashPrefix(String volume) {
        String v = volume == null ? "external" : volume;
        long hash = 0xcbf29ce484222325L;
        for (int i = 0; i < v.length(); i++) {
            hash ^= v.charAt(i);
            hash *= 0x100000001b3L;
        }
        hash ^= '\u0000';
        hash *= 0x100000001b3L;
        return hash;
    }

    private static long finishStableIdHash(long prefixHash, int id) {
        long hash = prefixHash;
        if (id == Integer.MIN_VALUE) {
            String minStr = "-2147483648";
            for (int i = 0; i < minStr.length(); i++) {
                hash ^= minStr.charAt(i);
                hash *= 0x100000001b3L;
            }
            return hash | Long.MIN_VALUE;
        }
        int val = id;
        if (val < 0) {
            hash ^= '-';
            hash *= 0x100000001b3L;
            val = -val;
        }
        int div = 1;
        int tmp = val;
        while (tmp >= 10) {
            tmp /= 10;
            div *= 10;
        }
        while (div > 0) {
            int digit = val / div;
            val %= div;
            div /= 10;
            hash ^= ('0' + digit);
            hash *= 0x100000001b3L;
        }
        return hash | Long.MIN_VALUE;
    }

    static long computeStableId(String volume, int id) {
        return finishStableIdHash(computeVolumeHashPrefix(volume), id);
    }

    public static void load(Context context, CancellationSignal signal, Listener listener) {
        final Context appContext = context.getApplicationContext();
        indexBuildQueue.postRunnable(() -> {
            PagedGalleryIndex index = null;
            try {
                HashMap<String, VolumeCheckpoint> checkpoints = readVolumeCheckpoints(appContext);
                index = build(appContext, signal);
                if (index != null) index.volumeCheckpoints = checkpoints;
            } catch (Throwable e) {
                if (!signal.isCanceled()) {
                    FileLog.e(e);
                }
            }
            final PagedGalleryIndex result = index;
            AndroidUtilities.runOnUIThread(() -> listener.onIndexReady(result));
        });
    }

    private static HashMap<String, SparseIntArray> buildBasePositionsByVolume(int[] ids, String[] volumeTable, byte[] volumeIndices) {
        int size = ids.length;
        HashMap<String, SparseIntArray> result = new HashMap<>(Math.max(1, volumeTable.length));
        if (size == 0 || volumeTable.length == 0) {
            return result;
        }
        if (volumeTable.length == 1) {
            long[] packed = new long[size];
            for (int pos = 0; pos < size; pos++) {
                packed[pos] = (((long) ids[pos]) << 32) | (pos & 0xFFFFFFFFL);
            }
            Arrays.sort(packed);
            SparseIntArray map = new SparseIntArray(size);
            for (int i = 0; i < size; i++) {
                long p = packed[i];
                map.append((int) (p >>> 32), (int) p);
            }
            result.put(volumeTable[0], map);
            return result;
        }
        int[] counts = new int[volumeTable.length];
        for (int pos = 0; pos < size; pos++) {
            counts[volumeIndices[pos] & 0xFF]++;
        }
        long[][] packedByVol = new long[volumeTable.length][];
        int[] writeIdx = new int[volumeTable.length];
        for (int v = 0; v < volumeTable.length; v++) {
            if (counts[v] > 0) {
                packedByVol[v] = new long[counts[v]];
            }
        }
        for (int pos = 0; pos < size; pos++) {
            int v = volumeIndices[pos] & 0xFF;
            packedByVol[v][writeIdx[v]++] = (((long) ids[pos]) << 32) | (pos & 0xFFFFFFFFL);
        }
        for (int v = 0; v < volumeTable.length; v++) {
            long[] packed = packedByVol[v];
            if (packed == null) {
                continue;
            }
            Arrays.sort(packed);
            SparseIntArray map = new SparseIntArray(packed.length);
            for (int i = 0; i < packed.length; i++) {
                long p = packed[i];
                map.append((int) (p >>> 32), (int) p);
            }
            result.put(volumeTable[v], map);
        }
        return result;
    }

    private static void sortIndicesByDateDescIdDesc(int[] order, int[] scratch, long[] dates, int[] ids, int left, int right) {
        int len = right - left;
        if (len <= 32) {
            for (int i = left + 1; i < right; i++) {
                int key = order[i];
                long keyDate = dates[key];
                int keyId = ids[key];
                int j = i - 1;
                while (j >= left) {
                    int other = order[j];
                    long otherDate = dates[other];
                    if (otherDate > keyDate || (otherDate == keyDate && ids[other] >= keyId)) {
                        break;
                    }
                    order[j + 1] = other;
                    j--;
                }
                order[j + 1] = key;
            }
            return;
        }
        int mid = (left + right) >>> 1;
        sortIndicesByDateDescIdDesc(order, scratch, dates, ids, left, mid);
        sortIndicesByDateDescIdDesc(order, scratch, dates, ids, mid, right);
        int lastLeft = order[mid - 1];
        int firstRight = order[mid];
        if (dates[lastLeft] > dates[firstRight] || (dates[lastLeft] == dates[firstRight] && ids[lastLeft] >= ids[firstRight])) {
            return;
        }
        System.arraycopy(order, left, scratch, left, len);
        int i = left;
        int j = mid;
        int k = left;
        while (i < mid && j < right) {
            int a = scratch[i];
            int b = scratch[j];
            long da = dates[a];
            long db = dates[b];
            if (da > db || (da == db && ids[a] >= ids[b])) {
                order[k++] = a;
                i++;
            } else {
                order[k++] = b;
                j++;
            }
        }
        while (i < mid) {
            order[k++] = scratch[i++];
        }
        while (j < right) {
            order[k++] = scratch[j++];
        }
    }

    private static SparseArray<MediaController.PhotoEntry> fetchCoverEntries(
            Context context, int[] ids, String[] volumeTable, byte[] volumeIndices,
            int[] coverPositions, CancellationSignal signal) {
        SparseArray<MediaController.PhotoEntry> result = new SparseArray<>(coverPositions.length);
        if (coverPositions.length == 0 || (signal != null && signal.isCanceled())) {
            return result;
        }
        ContentResolver resolver = context.getContentResolver();
        String[] baseColumns = {
                MediaStore.Files.FileColumns._ID, MediaStore.Files.FileColumns.MEDIA_TYPE,
                MediaStore.Files.FileColumns.BUCKET_ID, MediaStore.Files.FileColumns.DATA,
                MediaStore.Files.FileColumns.DATE_ADDED, MediaStore.Images.ImageColumns.DATE_TAKEN,
                MediaStore.Files.FileColumns.ORIENTATION, MediaStore.Files.FileColumns.DURATION,
                MediaStore.Files.FileColumns.WIDTH, MediaStore.Files.FileColumns.HEIGHT,
                MediaStore.Files.FileColumns.SIZE,
                MediaStore.Files.FileColumns.BUCKET_DISPLAY_NAME
        };
        String[] columns = baseColumns;
        if (Build.VERSION.SDK_INT >= 29) {
            columns = Arrays.copyOf(baseColumns, baseColumns.length + 1);
            columns[baseColumns.length] = MediaStore.MediaColumns.VOLUME_NAME;
        }
        for (int offset = 0; offset < coverPositions.length; offset += COVER_BATCH_SIZE) {
            if (signal != null && signal.isCanceled()) {
                break;
            }
            int batchLen = Math.min(COVER_BATCH_SIZE, coverPositions.length - offset);
            int[] batch = new int[batchLen];
            System.arraycopy(coverPositions, offset, batch, 0, batchLen);
            ArrayList<String> argList = new ArrayList<>(batchLen + 2);
            String selection = buildPageSelection(ids, volumeTable, volumeIndices, batch, Build.VERSION.SDK_INT >= 29, argList);
            HashMap<String, MediaController.PhotoEntry> loaded = new HashMap<>(batchLen);
            Cursor cursor = null;
            try {
                cursor = resolver.query(MediaStore.Files.getContentUri("external"), columns,
                        selection, argList.toArray(new String[0]), null, signal);
                while (cursor != null && (signal == null || !signal.isCanceled()) && cursor.moveToNext()) {
                    String path = cursor.getString(3);
                    if (TextUtils.isEmpty(path)) {
                        continue;
                    }
                    int id = cursor.getInt(0);
                    boolean isVideo = cursor.getInt(1) == VIDEO;
                    long dateAdded = cursor.getLong(4);
                    long dateTaken = cursor.getLong(5);
                    long date = dateTaken > 0 ? dateTaken / 1000 : dateAdded;
                    String volume = Build.VERSION.SDK_INT >= 29 ? cursor.getString(12) : "external";
                    if (TextUtils.isEmpty(volume)) {
                        volume = "external";
                    }
                    MediaController.PhotoEntry entry = createPhotoEntry(
                            cursor.getInt(2), id, date, path, isVideo,
                            isVideo ? 0 : cursor.getInt(6),
                            isVideo ? (int) (cursor.getLong(7) / 1000) : 0,
                            cursor.getInt(8), cursor.getInt(9), cursor.getLong(10),
                            cursor.getString(11), volume);
                    loaded.put(mediaKey(volume, id), entry);
                }
            } catch (Throwable e) {
                if (signal == null || !signal.isCanceled()) {
                    FileLog.e(e);
                }
            } finally {
                if (cursor != null) {
                    cursor.close();
                }
            }
            for (int global : batch) {
                String volume = volumeTable[volumeIndices[global] & 0xFF];
                MediaController.PhotoEntry entry = loaded.get(mediaKey(volume, ids[global]));
                if (entry != null) {
                    result.put(global, entry);
                }
            }
        }
        return result;
    }

    private static PagedGalleryIndex buildQuick(Context context, CancellationSignal signal, int limit) {
        final long startMs = SystemClock.elapsedRealtime();
        IntList idList = new IntList(limit);
        LongList dateList = new LongList(limit);
        ArrayList<String> volumeTableList = new ArrayList<>();
        HashMap<String, Integer> volumeToIndex = new HashMap<>();
        ByteList volumeIndexList = new ByteList(limit);
        IntList photoPositions = new IntList(limit);
        IntList videoPositions = new IntList(Math.min(limit, 64));
        SparseArray<Album> bucketAlbums = new SparseArray<>();
        SparseArray<Album> photoBucketAlbums = new SparseArray<>();
        ArrayList<Album> albums = new ArrayList<>();
        ArrayList<Album> photoAlbums = new ArrayList<>();
        IntList allPositions = new IntList(limit);
        ArrayList<MediaController.PhotoEntry> preloadedEntries = new ArrayList<>(limit);
        Album allMedia = new Album(0, LocaleController.getString(R.string.AllMedia), false, true, allPositions);
        Album allPhotos = new Album(0, LocaleController.getString(R.string.AllPhotos), false, false, photoPositions);
        Album allVideos = new Album(0, LocaleController.getString(R.string.AllVideos), true, false, videoPositions);

        ContentResolver resolver = context.getContentResolver();
        ArrayList<String> projectionList = new ArrayList<>(Arrays.asList(
                MediaStore.Files.FileColumns._ID,
                MediaStore.Files.FileColumns.MEDIA_TYPE,
                MediaStore.Files.FileColumns.BUCKET_ID,
                MediaStore.Files.FileColumns.BUCKET_DISPLAY_NAME,
                MediaStore.Files.FileColumns.DATE_ADDED,
                MediaStore.Images.ImageColumns.DATE_TAKEN,
                MediaStore.Files.FileColumns.DATE_MODIFIED,
                MediaStore.Files.FileColumns.DATA,
                MediaStore.Files.FileColumns.MIME_TYPE,
                MediaStore.Files.FileColumns.WIDTH,
                MediaStore.Files.FileColumns.HEIGHT,
                MediaStore.Files.FileColumns.SIZE,
                MediaStore.Video.VideoColumns.DURATION,
                MediaStore.Images.ImageColumns.ORIENTATION
        ));
        if (Build.VERSION.SDK_INT >= 29) {
            projectionList.add(MediaStore.MediaColumns.VOLUME_NAME);
        }
        String selection = MediaStore.Files.FileColumns.MEDIA_TYPE + " IN (?, ?) AND " +
                MediaStore.Files.FileColumns.DATA + " IS NOT NULL AND " + MediaStore.Files.FileColumns.DATA + " != '' AND " +
                MediaStore.Files.FileColumns.MIME_TYPE + " IS NOT NULL AND " + MediaStore.Files.FileColumns.MIME_TYPE + " != ''";
        if (Build.VERSION.SDK_INT >= 29) {
            selection += " AND " + MediaStore.MediaColumns.IS_PENDING + " = 0";
        }
        String order = "CASE WHEN " + MediaStore.Images.ImageColumns.DATE_TAKEN + " > 0 THEN " + MediaStore.Images.ImageColumns.DATE_TAKEN + " / 1000 ELSE " + MediaStore.Files.FileColumns.DATE_ADDED + " END DESC, " + MediaStore.Files.FileColumns._ID + " DESC";
        String[] projection = projectionList.toArray(new String[0]);
        String[] selectionArgs = new String[]{String.valueOf(IMAGE), String.valueOf(VIDEO)};
        Uri filesUri = MediaStore.Files.getContentUri("external");
        Cursor cursor = null;
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                Bundle queryArgs = new Bundle();
                queryArgs.putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection);
                queryArgs.putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, selectionArgs);
                queryArgs.putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, order);
                queryArgs.putInt(ContentResolver.QUERY_ARG_LIMIT, limit);
                queryArgs.putString(ContentResolver.QUERY_ARG_SQL_LIMIT, String.valueOf(limit));
                cursor = resolver.query(filesUri, projection, queryArgs, signal);
            } else {
                cursor = resolver.query(filesUri, projection, selection, selectionArgs, order + " LIMIT " + limit, signal);
            }
            if (cursor == null) {
                return null;
            }
            String lastVolume = null;
            byte lastVolumeIdx = 0;
            while (!signal.isCanceled() && idList.size < limit && cursor.moveToNext()) {
                int id = cursor.getInt(0);
                int type = cursor.getInt(1);
                if (type != IMAGE && type != VIDEO) {
                    continue;
                }
                int bucketId = cursor.isNull(2) ? 0 : cursor.getInt(2);
                String bucketName = cursor.getString(3);
                long dateAdded = cursor.getLong(4);
                long dateTaken = cursor.getLong(5);
                long dateModified = cursor.getLong(6);
                String path = cursor.getString(7);
                String mimeType = cursor.getString(8);
                if (TextUtils.isEmpty(path) || TextUtils.isEmpty(mimeType)) {
                    continue;
                }
                long date = dateTaken > 0 ? dateTaken / 1000 : dateAdded > 0 ? dateAdded : dateModified;
                int width = cursor.getInt(9);
                int height = cursor.getInt(10);
                long sizeBytes = cursor.getLong(11);
                int duration = (int) (cursor.getLong(12) / 1000);
                int orientation = cursor.getInt(13);
                String volume = Build.VERSION.SDK_INT >= 29 ? cursor.getString(14) : "external";
                if (TextUtils.isEmpty(volume)) {
                    volume = "external";
                }
                byte volIdx;
                if (volume.equals(lastVolume)) {
                    volIdx = lastVolumeIdx;
                } else {
                    Integer mapped = volumeToIndex.get(volume);
                    if (mapped == null) {
                        if (volumeTableList.size() < 256) {
                            int idx = volumeTableList.size();
                            volumeTableList.add(volume);
                            volumeToIndex.put(volume, idx);
                            volIdx = (byte) idx;
                        } else {
                            volIdx = 0;
                            volume = volumeTableList.get(0);
                        }
                    } else {
                        volIdx = (byte) mapped.intValue();
                        volume = volumeTableList.get(mapped);
                    }
                    lastVolume = volume;
                    lastVolumeIdx = volIdx;
                }
                int position = idList.size;
                idList.add(id);
                dateList.add(date);
                volumeIndexList.add(volIdx);
                allPositions.add(position);
                boolean isVideo = type == VIDEO;
                MediaController.PhotoEntry entry = createPhotoEntry(bucketId, id, date, path, isVideo,
                        isVideo ? 0 : orientation, isVideo ? duration : 0, width, height, sizeBytes, bucketName, lastVolume);
                preloadedEntries.add(entry);
                if (isVideo) {
                    videoPositions.add(position);
                } else {
                    photoPositions.add(position);
                }
                if (allMedia.coverPhoto == null) {
                    allMedia.coverPhoto = entry;
                }
                if (!isVideo && allPhotos.coverPhoto == null) {
                    allPhotos.coverPhoto = entry;
                }
                if (isVideo && allVideos.coverPhoto == null) {
                    allVideos.coverPhoto = entry;
                }
                Album bucket = bucketAlbums.get(bucketId);
                if (bucket == null) {
                    bucket = new Album(bucketId, TextUtils.isEmpty(bucketName) ? "" : bucketName, false, false, new IntList());
                    bucket.coverPhoto = entry;
                    bucketAlbums.put(bucketId, bucket);
                    albums.add(bucket);
                }
                bucket.positions.add(position);
                if (!isVideo) {
                    Album photoBucket = photoBucketAlbums.get(bucketId);
                    if (photoBucket == null) {
                        photoBucket = new Album(bucketId, bucket.name, false, false, new IntList());
                        photoBucket.coverPhoto = entry;
                        photoBucketAlbums.put(bucketId, photoBucket);
                        photoAlbums.add(photoBucket);
                    }
                    photoBucket.positions.add(position);
                }
            }
        } finally {
            if (cursor != null) {
                cursor.close();
            }
        }
        if (signal.isCanceled()) {
            return null;
        }
        int size = idList.size;
        int[] ids = new int[size];
        long[] dates = new long[size];
        byte[] volumeIndices = new byte[size];
        System.arraycopy(idList.values, 0, ids, 0, size);
        System.arraycopy(dateList.values, 0, dates, 0, size);
        System.arraycopy(volumeIndexList.values, 0, volumeIndices, 0, size);
        String[] volumeTable = volumeTableList.toArray(new String[0]);
        HashMap<String, SparseIntArray> basePositionsByVolume = buildBasePositionsByVolume(ids, volumeTable, volumeIndices);
        albums.add(0, allMedia);
        if (photoPositions.size > 0) {
            albums.add(1, allPhotos);
        }
        if (videoPositions.size > 0) {
            albums.add(photoPositions.size > 0 ? 2 : 1, allVideos);
        }
        photoAlbums.add(0, allPhotos);
        PagedGalleryIndex index = new PagedGalleryIndex(context, ids, dates, volumeTable, volumeIndices, basePositionsByVolume, albums, photoAlbums, allMedia, allPhotos, allVideos);
        int[] quickBuckets = new int[size];
        byte[] quickTypes = new byte[size];
        for (int i = 0; i < size && i < preloadedEntries.size(); i++) {
            MediaController.PhotoEntry e = preloadedEntries.get(i);
            quickBuckets[i] = e.bucketId;
            quickTypes[i] = (byte) (e.isVideo ? VIDEO : IMAGE);
        }
        index.buckets = quickBuckets;
        index.types = quickTypes;
        index.partial = true;
        int preloadCount = Math.min(preloadedEntries.size(), CACHE_SIZE);
        for (int i = 0; i < preloadCount; i++) {
            index.cache.put(i, preloadedEntries.get(i));
        }
        if (BuildVars.LOGS_ENABLED) {
            FileLog.d("GalleryPerf: buildQuick total=" + (SystemClock.elapsedRealtime() - startMs) + "ms rows=" + size + " albums=" + albums.size());
        }
        return index;
    }

    private static PagedGalleryIndex build(Context context, CancellationSignal signal) {
        final long buildStartMs = SystemClock.elapsedRealtime();
        ContentResolver resolver = context.getContentResolver();
        String[] projection = Build.VERSION.SDK_INT >= 29
                ? new String[]{
                        MediaStore.Files.FileColumns._ID,
                        MediaStore.Files.FileColumns.MEDIA_TYPE,
                        MediaStore.Files.FileColumns.BUCKET_ID,
                        MediaStore.Files.FileColumns.DATE_ADDED,
                        MediaStore.Images.ImageColumns.DATE_TAKEN,
                        MediaStore.Files.FileColumns.DATE_MODIFIED,
                        MediaStore.MediaColumns.VOLUME_NAME
                }
                : new String[]{
                        MediaStore.Files.FileColumns._ID,
                        MediaStore.Files.FileColumns.MEDIA_TYPE,
                        MediaStore.Files.FileColumns.BUCKET_ID,
                        MediaStore.Files.FileColumns.DATE_ADDED,
                        MediaStore.Images.ImageColumns.DATE_TAKEN,
                        MediaStore.Files.FileColumns.DATE_MODIFIED
                };
        String selection = MediaStore.Files.FileColumns.MEDIA_TYPE + " IN (?, ?) AND " +
                MediaStore.Files.FileColumns.DATA + " IS NOT NULL AND " + MediaStore.Files.FileColumns.DATA + " != '' AND " +
                MediaStore.Files.FileColumns.MIME_TYPE + " IS NOT NULL AND " + MediaStore.Files.FileColumns.MIME_TYPE + " != ''";
        if (Build.VERSION.SDK_INT >= 29) {
            selection += " AND " + MediaStore.MediaColumns.IS_PENDING + " = 0";
        }

        IntList rawIdList;
        ByteList rawTypeList;
        IntList rawBucketList;
        LongList rawDateList;
        ByteList rawVolumeIndexList;
        ArrayList<String> volumeTableList = new ArrayList<>();
        HashMap<String, Integer> volumeToIndex = new HashMap<>();
        boolean alreadySorted = true;
        long queryEndMs;
        long loopEndMs;

        Cursor cursor = null;
        try {
            cursor = resolver.query(MediaStore.Files.getContentUri("external"), projection, selection,
                    new String[]{String.valueOf(IMAGE), String.valueOf(VIDEO)}, null, signal);
            queryEndMs = SystemClock.elapsedRealtime();
            if (cursor == null) {
                return null;
            }
            int estimated = Math.max(16, Math.min(cursor.getCount(), 1_000_000));
            rawIdList = new IntList(estimated);
            rawTypeList = new ByteList(estimated);
            rawBucketList = new IntList(estimated);
            rawDateList = new LongList(estimated);
            rawVolumeIndexList = new ByteList(estimated);

            String lastVolume = null;
            byte lastVolumeIdx = 0;
            long prevDate = Long.MAX_VALUE;
            int prevId = Integer.MAX_VALUE;
            boolean hasPrev = false;

            while (!signal.isCanceled() && cursor.moveToNext()) {
                int id = cursor.getInt(0);
                int type = cursor.getInt(1);
                if (type != IMAGE && type != VIDEO) {
                    continue;
                }
                int bucketId = cursor.isNull(2) ? 0 : cursor.getInt(2);
                long dateAdded = cursor.getLong(3);
                long dateTaken = cursor.getLong(4);
                long dateModified = cursor.getLong(5);
                long date = dateTaken > 0 ? dateTaken / 1000 : dateAdded > 0 ? dateAdded : dateModified;
                String volume = Build.VERSION.SDK_INT >= 29 ? cursor.getString(6) : "external";
                if (TextUtils.isEmpty(volume)) {
                    volume = "external";
                }
                byte volIdx;
                if (volume.equals(lastVolume)) {
                    volIdx = lastVolumeIdx;
                } else {
                    Integer mapped = volumeToIndex.get(volume);
                    if (mapped == null) {
                        if (volumeTableList.size() < 256) {
                            int idx = volumeTableList.size();
                            volumeTableList.add(volume);
                            volumeToIndex.put(volume, idx);
                            volIdx = (byte) idx;
                        } else {
                            volIdx = 0;
                            volume = volumeTableList.get(0);
                        }
                    } else {
                        volIdx = (byte) mapped.intValue();
                        volume = volumeTableList.get(mapped);
                    }
                    lastVolume = volume;
                    lastVolumeIdx = volIdx;
                }
                if (alreadySorted && hasPrev && (date > prevDate || (date == prevDate && id > prevId))) {
                    alreadySorted = false;
                }
                prevDate = date;
                prevId = id;
                hasPrev = true;

                rawIdList.add(id);
                rawTypeList.add((byte) type);
                rawBucketList.add(bucketId);
                rawDateList.add(date);
                rawVolumeIndexList.add(volIdx);
            }
            loopEndMs = SystemClock.elapsedRealtime();
        } finally {
            if (cursor != null) {
                cursor.close();
            }
        }
        if (signal.isCanceled()) {
            return null;
        }

        int size = rawIdList.size;
        int[] rawIds = rawIdList.values;
        byte[] rawTypes = rawTypeList.values;
        int[] rawBuckets = rawBucketList.values;
        long[] rawDates = rawDateList.values;
        byte[] rawVols = rawVolumeIndexList.values;

        int[] order = null;
        if (!alreadySorted && size > 1) {
            order = new int[size];
            for (int i = 0; i < size; i++) {
                order[i] = i;
            }
            int[] scratch = new int[size];
            sortIndicesByDateDescIdDesc(order, scratch, rawDates, rawIds, 0, size);
        }

        int[] ids = new int[size];
        long[] dates = new long[size];
        int[] buckets = new int[size];
        byte[] types = new byte[size];
        byte[] volumeIndices = new byte[size];
        IntList allPositions = new IntList(size);
        IntList photoPositions = new IntList(size);
        IntList videoPositions = new IntList(Math.min(size, 256));
        SparseArray<BucketBuilder> bucketMap = new SparseArray<>();
        SparseArray<BucketBuilder> photoBucketMap = new SparseArray<>();
        ArrayList<BucketBuilder> bucketBuilders = new ArrayList<>();
        ArrayList<BucketBuilder> photoBucketBuilders = new ArrayList<>();
        int allMediaCoverPos = -1;
        int allPhotosCoverPos = -1;
        int allVideosCoverPos = -1;

        for (int pos = 0; pos < size; pos++) {
            int src = order == null ? pos : order[pos];
            int id = rawIds[src];
            long date = rawDates[src];
            byte volIdx = rawVols[src];
            int type = rawTypes[src];
            int bucketId = rawBuckets[src];

            ids[pos] = id;
            dates[pos] = date;
            buckets[pos] = bucketId;
            types[pos] = (byte) type;
            volumeIndices[pos] = volIdx;
            allPositions.add(pos);
            if (allMediaCoverPos < 0) {
                allMediaCoverPos = pos;
            }
            if (type == IMAGE) {
                photoPositions.add(pos);
                if (allPhotosCoverPos < 0) {
                    allPhotosCoverPos = pos;
                }
            } else {
                videoPositions.add(pos);
                if (allVideosCoverPos < 0) {
                    allVideosCoverPos = pos;
                }
            }
            BucketBuilder bucket = bucketMap.get(bucketId);
            if (bucket == null) {
                bucket = new BucketBuilder(bucketId, pos);
                bucketMap.put(bucketId, bucket);
                bucketBuilders.add(bucket);
            }
            bucket.positions.add(pos);
            if (type == IMAGE) {
                BucketBuilder photoBucket = photoBucketMap.get(bucketId);
                if (photoBucket == null) {
                    photoBucket = new BucketBuilder(bucketId, pos);
                    photoBucketMap.put(bucketId, photoBucket);
                    photoBucketBuilders.add(photoBucket);
                }
                photoBucket.positions.add(pos);
            }
        }

        String[] volumeTable = volumeTableList.toArray(new String[0]);
        HashMap<String, SparseIntArray> basePositionsByVolume = buildBasePositionsByVolume(ids, volumeTable, volumeIndices);
        final long sortAndMapEndMs = SystemClock.elapsedRealtime();

        if (signal.isCanceled()) {
            return null;
        }

        HashSet<Integer> coverPosSet = new HashSet<>();
        if (allMediaCoverPos >= 0) coverPosSet.add(allMediaCoverPos);
        if (allPhotosCoverPos >= 0) coverPosSet.add(allPhotosCoverPos);
        if (allVideosCoverPos >= 0) coverPosSet.add(allVideosCoverPos);
        for (int i = 0; i < bucketBuilders.size(); i++) {
            coverPosSet.add(bucketBuilders.get(i).firstGlobalPos);
        }
        for (int i = 0; i < photoBucketBuilders.size(); i++) {
            coverPosSet.add(photoBucketBuilders.get(i).firstGlobalPos);
        }
        int[] coverPositions = new int[coverPosSet.size()];
        int coverIdx = 0;
        for (Integer pos : coverPosSet) {
            coverPositions[coverIdx++] = pos;
        }
        SparseArray<MediaController.PhotoEntry> coverMap = fetchCoverEntries(context, ids, volumeTable, volumeIndices, coverPositions, signal);
        final long coversEndMs = SystemClock.elapsedRealtime();

        if (signal.isCanceled()) {
            return null;
        }

        Album allMedia = new Album(0, LocaleController.getString(R.string.AllMedia), false, true, allPositions);
        allMedia.coverPhoto = allMediaCoverPos >= 0 ? coverMap.get(allMediaCoverPos) : null;
        Album allPhotos = new Album(0, LocaleController.getString(R.string.AllPhotos), false, false, photoPositions);
        allPhotos.coverPhoto = allPhotosCoverPos >= 0 ? coverMap.get(allPhotosCoverPos) : null;
        Album allVideos = new Album(0, LocaleController.getString(R.string.AllVideos), true, false, videoPositions);
        allVideos.coverPhoto = allVideosCoverPos >= 0 ? coverMap.get(allVideosCoverPos) : null;

        ArrayList<Album> albums = new ArrayList<>(bucketBuilders.size() + 3);
        albums.add(allMedia);
        if (photoPositions.size > 0) {
            albums.add(allPhotos);
        }
        if (videoPositions.size > 0) {
            albums.add(allVideos);
        }
        SparseArray<String> resolvedBucketNames = new SparseArray<>(bucketBuilders.size());
        for (int i = 0; i < bucketBuilders.size(); i++) {
            BucketBuilder builder = bucketBuilders.get(i);
            MediaController.PhotoEntry cover = coverMap.get(builder.firstGlobalPos);
            String name = cover != null && !TextUtils.isEmpty(cover.bucketName) ? cover.bucketName : "";
            resolvedBucketNames.put(builder.bucketId, name);
            Album album = new Album(builder.bucketId, name, false, false, builder.positions);
            album.coverPhoto = cover;
            albums.add(album);
        }

        ArrayList<Album> photoAlbums = new ArrayList<>(photoBucketBuilders.size() + 1);
        photoAlbums.add(allPhotos);
        for (int i = 0; i < photoBucketBuilders.size(); i++) {
            BucketBuilder builder = photoBucketBuilders.get(i);
            MediaController.PhotoEntry cover = coverMap.get(builder.firstGlobalPos);
            String name = resolvedBucketNames.get(builder.bucketId);
            if (TextUtils.isEmpty(name) && cover != null && !TextUtils.isEmpty(cover.bucketName)) {
                name = cover.bucketName;
            }
            Album album = new Album(builder.bucketId, name == null ? "" : name, false, false, builder.positions);
            album.coverPhoto = cover;
            photoAlbums.add(album);
        }

        final long ctorStartMs = SystemClock.elapsedRealtime();
        PagedGalleryIndex index = new PagedGalleryIndex(context, ids, dates, volumeTable, volumeIndices, basePositionsByVolume, albums, photoAlbums, allMedia, allPhotos, allVideos);
        index.buckets = buckets;
        index.types = types;
        for (int i = 0; i < coverMap.size() && index.cache.size() < CACHE_SIZE; i++) {
            index.cache.put(coverMap.keyAt(i), coverMap.valueAt(i));
        }
        final long ctorEndMs = SystemClock.elapsedRealtime();

        if (BuildVars.LOGS_ENABLED) {
            FileLog.d("GalleryPerf: build total=" + (ctorEndMs - buildStartMs)
                    + "ms query=" + (queryEndMs - buildStartMs)
                    + "ms loop=" + (loopEndMs - queryEndMs)
                    + "ms sort+map=" + (sortAndMapEndMs - loopEndMs)
                    + "ms covers=" + (coversEndMs - sortAndMapEndMs)
                    + "ms ctor=" + (ctorEndMs - ctorStartMs)
                    + "ms rows=" + size + " albums=" + albums.size()
                    + " coverCount=" + coverPositions.length + " sortedInJava=" + (!alreadySorted));
        }
        return index;
    }

    private static MediaController.PhotoEntry createPhotoEntry(int bucketId, int id, long date, String path, boolean video, int orientation, int duration, int width, int height, long size, String bucketName, String volume) {
        MediaController.PhotoEntry entry = new MediaController.PhotoEntry(bucketId, id, date, path, orientation, duration, video, width, height, size);
        entry.mediaStoreUri = buildMediaUri(volume, id, video);
        entry.bucketName = bucketName;
        return entry;
    }

    public ArrayList<Album> getAlbums() {
        return albums;
    }

    public ArrayList<Album> getPhotoAlbums() {
        return photoAlbums;
    }

    public Album getAllMedia() {
        return allMedia;
    }

    public Album getAllPhotos() {
        return allPhotos;
    }

    public Album getAllVideos() {
        return allVideos;
    }

    public Album findAlbum(int bucketId, boolean videoOnly) {
        for (Album album : albums) {
            if (album.bucketId == bucketId && album.videoOnly == videoOnly) {
                return album;
            }
        }
        return allMedia;
    }

    public Album findPhotoAlbum(int bucketId) {
        if (bucketId != 0) {
            for (Album album : photoAlbums) {
                if (album.bucketId == bucketId) {
                    return album;
                }
            }
        }
        return allPhotos;
    }

    public long getDate(Album album, int position) {
        if (album == null || position < 0 || position >= album.size()) {
            return 0;
        }
        int recentCount = album.recentEntries.size();
        return position < recentCount ? album.recentEntries.get(position).dateTaken : dates[album.globalPosition(position - recentCount)];
    }

    public int getId(Album album, int position) {
        if (album == null || position < 0 || position >= album.size()) {
            return 0;
        }
        int recentCount = album.recentEntries.size();
        return position < recentCount ? album.recentEntries.get(position).imageId : ids[album.globalPosition(position - recentCount)];
    }

    /** Identity must not depend on whether a PhotoEntry page is currently cached. */
    public long getStableId(Album album, int position) {
        int recentCount = album.recentEntries.size();
        if (position < recentCount) {
            MediaController.PhotoEntry entry = album.recentEntries.get(position);
            return computeStableId(getVolumeFromUri(entry.mediaStoreUri), entry.imageId);
        }
        int global = album.globalPosition(position - recentCount);
        int volIdx = volumeIndices[global] & 0xFF;
        long prefix = volIdx < volumeHashPrefixes.length ? volumeHashPrefixes[volIdx] : computeVolumeHashPrefix("external");
        return finishStableIdHash(prefix, ids[global]);
    }

    public MediaController.PhotoEntry getCachedPhoto(Album album, int position) {
        if (album == null || position < 0 || position >= album.size()) {
            return null;
        }
        int recentCount = album.recentEntries.size();
        return position < recentCount ? album.recentEntries.get(position) : cache.get(album.globalPosition(position - recentCount));
    }

    public MediaController.PhotoEntry getPhoto(Album album, int position, Listener listener) {
        MediaController.PhotoEntry entry = getCachedPhoto(album, position);
        if (entry == null && album != null && position >= album.recentEntries.size() && position < album.size() && !unavailable.contains(album.globalPosition(position - album.recentEntries.size()))) {
            requestPage(album, position, listener);
        }
        return entry;
    }

    private void requestPage(Album album, int position, Listener listener) {
        if (closed || position < 0 || position >= album.size()) {
            return;
        }
        int basePosition = position - album.recentEntries.size();
        if (basePosition < 0) {
            return;
        }
        int start = basePosition / PAGE_SIZE * PAGE_SIZE;
        String key = System.identityHashCode(album) + ":" + start;
        if (inFlight.contains(key)) {
            addPageListener(key, listener);
            return;
        }
        if (inFlight.size() >= MAX_REQUESTS) {
            deferredPages.remove(key);
            deferredPages.put(key, new DeferredPageRequest(album, start));
            addPageListener(key, listener);
            while (deferredPages.size() > MAX_DEFERRED_PAGES) {
                String eldestKey = deferredPages.keySet().iterator().next();
                deferredPages.remove(eldestKey);
                if (!inFlight.contains(eldestKey)) {
                    pageListeners.remove(eldestKey);
                }
            }
            return;
        }
        deferredPages.remove(key);
        startPageRequest(album, start, key, listener);
    }

    private void drainDeferredPages() {
        while (!closed && inFlight.size() < MAX_REQUESTS && !deferredPages.isEmpty()) {
            String latestKey = null;
            DeferredPageRequest latestRequest = null;
            for (Map.Entry<String, DeferredPageRequest> entry : deferredPages.entrySet()) {
                latestKey = entry.getKey();
                latestRequest = entry.getValue();
            }
            if (latestKey == null || latestRequest == null) {
                break;
            }
            deferredPages.remove(latestKey);
            if (inFlight.contains(latestKey)) {
                continue;
            }
            startPageRequest(latestRequest.album, latestRequest.start, latestKey, null);
        }
    }

    static String buildPageSelection(int[] ids, String[] volumeTable, byte[] volumeIndices, int[] positions, boolean includeVolume, ArrayList<String> argList) {
        StringBuilder selection = new StringBuilder();
        if (!includeVolume) {
            selection.append(MediaStore.Files.FileColumns._ID).append(" IN (");
            for (int i = 0; i < positions.length; i++) {
                if (i > 0) {
                    selection.append(',');
                }
                selection.append('?');
                argList.add(String.valueOf(ids[positions[i]]));
            }
            selection.append(')');
            return selection.toString();
        }
        LinkedHashMap<String, ArrayList<Integer>> byVolume = new LinkedHashMap<>();
        for (int global : positions) {
            String volume = volumeTable[volumeIndices[global] & 0xFF];
            byVolume.computeIfAbsent(volume, ignored -> new ArrayList<>()).add(ids[global]);
        }
        boolean firstGroup = true;
        for (Map.Entry<String, ArrayList<Integer>> group : byVolume.entrySet()) {
            if (!firstGroup) {
                selection.append(" OR ");
            }
            firstGroup = false;
            selection.append('(').append(MediaStore.Files.FileColumns._ID).append(" IN (");
            ArrayList<Integer> groupIds = group.getValue();
            for (int i = 0; i < groupIds.size(); i++) {
                if (i > 0) {
                    selection.append(',');
                }
                selection.append('?');
                argList.add(String.valueOf(groupIds.get(i)));
            }
            selection.append(") AND ").append(MediaStore.MediaColumns.VOLUME_NAME).append(" = ?)");
            argList.add(group.getKey());
        }
        return selection.toString();
    }

    private void startPageRequest(Album album, int start, String key, Listener listener) {
        int baseSize = album.size() - album.recentEntries.size();
        if (closed || start < 0 || start >= baseSize) {
            pageListeners.remove(key);
            return;
        }
        inFlight.add(key);
        addPageListener(key, listener);
        int end = Math.min(baseSize, start + PAGE_SIZE);
        int[] positions = new int[end - start];
        for (int i = 0; i < positions.length; i++) {
            positions[i] = album.globalPosition(start + i);
        }
        ArrayList<String> argList = new ArrayList<>(positions.length + 2);
        String selection = buildPageSelection(ids, volumeTable, volumeIndices, positions, Build.VERSION.SDK_INT >= 29, argList);
        String[] args = argList.toArray(new String[0]);
        final long enqueueMs = SystemClock.elapsedRealtime();
        pageLoadExecutor.execute(() -> {
            final long startMs = SystemClock.elapsedRealtime();
            HashMap<String, MediaController.PhotoEntry> loaded = new HashMap<>();
            boolean querySucceeded = false;
            Cursor cursor = null;
            try {
                String[] columns = {
                        MediaStore.Files.FileColumns._ID, MediaStore.Files.FileColumns.MEDIA_TYPE,
                        MediaStore.Files.FileColumns.BUCKET_ID, MediaStore.Files.FileColumns.DATA,
                        MediaStore.Files.FileColumns.DATE_ADDED, MediaStore.Images.ImageColumns.DATE_TAKEN,
                        MediaStore.Files.FileColumns.ORIENTATION, MediaStore.Files.FileColumns.DURATION,
                        MediaStore.Files.FileColumns.WIDTH, MediaStore.Files.FileColumns.HEIGHT,
                        MediaStore.Files.FileColumns.SIZE,
                        MediaStore.Files.FileColumns.BUCKET_DISPLAY_NAME
                };
                String[] pageColumns = columns;
                if (Build.VERSION.SDK_INT >= 29) {
                    pageColumns = Arrays.copyOf(columns, columns.length + 1);
                    pageColumns[columns.length] = MediaStore.MediaColumns.VOLUME_NAME;
                }
                cursor = context.getContentResolver().query(MediaStore.Files.getContentUri("external"), pageColumns,
                        selection, args, null);
                querySucceeded = cursor != null;
                while (cursor != null && cursor.moveToNext()) {
                    String path = cursor.getString(3);
                    if (TextUtils.isEmpty(path)) {
                        continue;
                    }
                    int id = cursor.getInt(0);
                    boolean isVideo = cursor.getInt(1) == VIDEO;
                    long dateAdded = cursor.getLong(4);
                    long dateTaken = cursor.getLong(5);
                    long date = dateTaken > 0 ? dateTaken / 1000 : dateAdded;
                    MediaController.PhotoEntry entry = new MediaController.PhotoEntry(cursor.getInt(2), id,
                            date, path, isVideo ? 0 : cursor.getInt(6),
                            isVideo ? (int) (cursor.getLong(7) / 1000) : 0,
                            isVideo, cursor.getInt(8), cursor.getInt(9), cursor.getLong(10));
                    String volume = Build.VERSION.SDK_INT >= 29 ? cursor.getString(12) : "external";
                    if (TextUtils.isEmpty(volume)) {
                        volume = "external";
                    }
                    entry.mediaStoreUri = buildMediaUri(volume, id, isVideo);
                    entry.bucketName = cursor.getString(11);
                    loaded.put(mediaKey(volume, id), entry);
                }
            } catch (Throwable e) {
                querySucceeded = false;
                FileLog.e(e);
            } finally {
                if (cursor != null) {
                    cursor.close();
                }
            }
            if (BuildVars.LOGS_ENABLED) {
                long endMs = SystemClock.elapsedRealtime();
                FileLog.d("GalleryPerf: page start=" + start + " count=" + positions.length
                        + " wait=" + (startMs - enqueueMs) + "ms query=" + (endMs - startMs)
                        + "ms loaded=" + loaded.size());
            }
            final boolean finalQuerySucceeded = querySucceeded;
            AndroidUtilities.runOnUIThread(() -> {
                inFlight.remove(key);
                ArrayList<Listener> listeners = pageListeners.remove(key);
                if (closed) {
                    return;
                }
                for (int global : positions) {
                    String volume = volumeAt(global);
                    SparseIntArray active = basePositionsByVolume.get(volume);
                    if (active == null || active.get(ids[global], -1) != global) {
                        // A deletion/reinsertion may have happened after this page query.
                        continue;
                    }
                    MediaController.PhotoEntry entry = loaded.get(mediaKey(volume, ids[global]));
                    if (entry != null) {
                        cache.put(global, entry);
                    } else if (finalQuerySucceeded) {
                        unavailable.add(global);
                    }
                }
                if (listeners != null) {
                    for (Listener pageListener : listeners) {
                        pageListener.onPageReady();
                    }
                }
                drainDeferredPages();
            });
        });
    }

    private void addPageListener(String key, Listener listener) {
        if (listener == null) {
            return;
        }
        ArrayList<Listener> listeners = pageListeners.computeIfAbsent(key, ignored -> new ArrayList<>());
        if (!listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void removePageListener(Listener listener) {
        for (ArrayList<Listener> listeners : pageListeners.values()) {
            listeners.remove(listener);
        }
        if (this == sharedIndex) {
            activeListeners.remove(listener);
            maybeUnregisterObserverIfIdle();
        }
    }

    // Tier 2: incremental per-volume sync using GENERATION_MODIFIED > lastGen + count-guarded primitive deletion check.
    private void syncModifiedVolumesOnBackground(Context appContext, ArrayList<String> deltaVolumes,
                                                 HashMap<String, VolumeCheckpoint> prev,
                                                 HashMap<String, VolumeCheckpoint> now) {
        final ArrayList<MediaController.PhotoEntry> allModified = new ArrayList<>();
        final HashMap<String, HashSet<Integer>> deletedByVolume = new HashMap<>();
        final HashSet<String> succeededVolumes = new HashSet<>();
        boolean anyFailed = false;
        int remainingBudget = MAX_MODIFIED_INCREMENTAL_ROWS;
        int totalDeletedCount = 0;

        for (String volume : deltaVolumes) {
            if (closed) return;
            VolumeCheckpoint oldCp = prev.get(volume);
            if (oldCp == null) {
                anyFailed = true;
                continue;
            }
            ModifiedQueryResult modResult = queryModifiedSinceOnVolume(appContext, volume, oldCp.generation, remainingBudget);
            if (modResult == null) {
                anyFailed = true;
                continue;
            }
            if (modResult.exceededCap) {
                // > MAX_MODIFIED_INCREMENTAL_ROWS (2048) modified rows: stop materializing PhotoEntries
                // and perform a compact primitive-array background rebuild of affected volumes off UI thread.
                rescanAffectedVolumesOnBackground(appContext, new ArrayList<>(), new ArrayList<>(), deltaVolumes, prev, now);
                return;
            }
            ArrayList<MediaController.PhotoEntry> modified = modResult.entries;
            remainingBudget -= modified.size();

            int knownCount;
            int newAddedCount = 0;
            synchronized (stateLock) {
                SparseIntArray known = basePositionsByVolume.get(volume);
                knownCount = known == null ? 0 : known.size();
                for (int i = 0; i < modified.size(); i++) {
                    MediaController.PhotoEntry e = modified.get(i);
                    if (e != null && (known == null || known.indexOfKey(e.imageId) < 0)) {
                        newAddedCount++;
                    }
                }
            }
            int expectedLiveCount = knownCount + newAddedCount;
            VolumeIdsResult liveResult = queryVolumeIdsIfCountChanged(appContext, volume, expectedLiveCount);
            if (liveResult == null) {
                anyFailed = true;
                continue;
            }
            allModified.addAll(modified);
            if (!liveResult.skippedScan && liveResult.sortedIds != null) {
                HashSet<Integer> missingIds = new HashSet<>();
                int[] liveIds = liveResult.sortedIds;
                synchronized (stateLock) {
                    SparseIntArray known = basePositionsByVolume.get(volume);
                    if (known != null) {
                        // Both sequences are sorted. Walk each once while holding stateLock.
                        int live = 0;
                        for (int i = 0; i < known.size(); i++) {
                            int id = known.keyAt(i);
                            while (live < liveIds.length && liveIds[live] < id) live++;
                            if (live == liveIds.length || liveIds[live] != id) {
                                if (++totalDeletedCount > BATCH_DELETE_REBUILD_LIMIT) {
                                    requestCompactRebuild();
                                    return;
                                }
                                missingIds.add(id);
                            }
                        }
                    }
                }
                if (!missingIds.isEmpty()) {
                    deletedByVolume.put(volume, missingIds);
                }
            }
            succeededVolumes.add(volume);
        }

        final boolean batchDeletionNotify = totalDeletedCount > INDIVIDUAL_DELETE_NOTIFY_LIMIT;

        // Also include relocating modified entries in the off-UI PreparedRemoval.
        HashMap<String, HashSet<Integer>> removalTargets = new HashMap<>();
        for (Map.Entry<String, HashSet<Integer>> e : deletedByVolume.entrySet()) {
            removalTargets.put(e.getKey(), new HashSet<>(e.getValue()));
        }
        for (MediaController.PhotoEntry entry : allModified) {
            if (entry != null && entry.mediaStoreUri != null && needsRelocationSnapshot(entry)) {
                String entryVol = Build.VERSION.SDK_INT >= 29 ? getVolumeFromUri(entry.mediaStoreUri) : "external";
                removalTargets.computeIfAbsent(entryVol, k -> new HashSet<>()).add(entry.imageId);
            }
        }
        final PreparedRemoval preparedRemoval = removalTargets.isEmpty() ? null : prepareBatchRemoval(removalTargets);
        final boolean finalAnyFailed = anyFailed;
        AndroidUtilities.runOnUIThread(() -> {
            if (closed || sharedIndex != this) {
                return;
            }
            Runnable notifyDeletions = () -> {
                if (batchDeletionNotify) {
                    return;
                }
                for (Map.Entry<String, HashSet<Integer>> e : deletedByVolume.entrySet()) {
                    for (Integer id : e.getValue()) {
                        MediaController.removeGalleryEntry(e.getKey(), id);
                        NotificationCenter.getGlobalInstance().postNotificationName(
                                NotificationCenter.pagedGalleryItemDeleted, e.getKey(), id);
                    }
                }
            };
            Runnable applyRest = () -> {
                if (closed || sharedIndex != this) {
                    return;
                }
                boolean anyApplied = false;
                boolean needsHistoricalRebuild = false;
                boolean targetedMode = allModified.size() <= TARGETED_MODIFIED_LIMIT;
                for (MediaController.PhotoEntry entry : allModified) {
                    if (entry == null) continue;
                    boolean beforeDirty = sharedDirty;
                    boolean inserted = applyMediaEntry(entry, true);
                    if (sharedDirty && !beforeDirty) {
                        needsHistoricalRebuild = true;
                    }
                    MediaController.updateGalleryEntry(entry);
                    if (targetedMode && allModified.size() == 1) {
                        NotificationCenter.getGlobalInstance().postNotificationName(
                                NotificationCenter.pagedGalleryItemChanged, entry, inserted);
                    }
                    anyApplied = true;
                }
                // Commit checkpoints ONLY for volumes whose sync succeeded and was applied.
                if (!succeededVolumes.isEmpty()) {
                    HashMap<String, VolumeCheckpoint> updated = volumeCheckpoints == null
                            ? new HashMap<>() : new HashMap<>(volumeCheckpoints);
                    for (String vol : succeededVolumes) {
                        VolumeCheckpoint cp = now.get(vol);
                        if (cp != null) {
                            updated.put(vol, cp);
                        }
                    }
                    volumeCheckpoints = updated;
                }
                if (finalAnyFailed) {
                    needsIncrementalSync = true;
                }
                if (batchDeletionNotify || (anyApplied && !(targetedMode && allModified.size() == 1))) {
                    NotificationCenter.getGlobalInstance().postNotificationName(
                            NotificationCenter.pagedGalleryIndexDidLoad, this, Change.BATCH);
                }
                if (needsHistoricalRebuild) {
                    triggerCompactBackgroundRebuild();
                }
            };

            if (preparedRemoval != null) {
                Runnable onRetryApplied = () -> {
                    notifyDeletions.run();
                    applyRest.run();
                };
                if (applyPreparedRemoval(preparedRemoval, onRetryApplied, 0)) {
                    notifyDeletions.run();
                    applyRest.run();
                }
            } else {
                applyRest.run();
            }
        });
    }

    // Rescan ONLY affected volumes (DB version changed or mounted) and drop removed volumes,
    // preserving untouched volumes from our in-memory primitive arrays without rescanning them.
    private void rescanAffectedVolumesOnBackground(Context appContext,
                                                   ArrayList<String> removedVolumes,
                                                   ArrayList<String> rescanVolumes,
                                                   ArrayList<String> deltaVolumes,
                                                   HashMap<String, VolumeCheckpoint> prev,
                                                   HashMap<String, VolumeCheckpoint> now) {
        HashSet<String> replacedSet = new HashSet<>(removedVolumes);
        replacedSet.addAll(rescanVolumes);
        replacedSet.addAll(deltaVolumes);

        ArrayList<String> volumesToScan = new ArrayList<>(rescanVolumes);
        volumesToScan.addAll(deltaVolumes);

        IntList rawIdList = new IntList(Math.max(16, ids.length));
        ByteList rawTypeList = new ByteList(Math.max(16, ids.length));
        IntList rawBucketList = new IntList(Math.max(16, ids.length));
        LongList rawDateList = new LongList(Math.max(16, ids.length));
        ByteList rawVolumeIndexList = new ByteList(Math.max(16, ids.length));
        ArrayList<String> volumeTableList = new ArrayList<>();
        HashMap<String, Integer> volumeToIndex = new HashMap<>();

        // Published base positions are immutable. Deletions replace the entire IntList.
        // Snapshot its reference and copy only the bounded recent rows under the lock.
        final IntList livePositions;
        final int snapshotVersion;
        synchronized (stateLock) {
            if (closed) return;
            livePositions = allMedia.positions;
            snapshotVersion = structuralVersion;
            for (MediaController.PhotoEntry recent : recentByKey.values()) {
                if (recent == null || recent.mediaStoreUri == null) continue;
                String vol = Build.VERSION.SDK_INT >= 29 ? getVolumeFromUri(recent.mediaStoreUri) : "external";
                if (replacedSet.contains(vol)) continue;
                byte volIdx = internVolume(vol, volumeTableList, volumeToIndex);
                rawIdList.add(recent.imageId);
                rawTypeList.add((byte) (recent.isVideo ? VIDEO : IMAGE));
                rawBucketList.add(recent.bucketId);
                rawDateList.add(recent.dateTaken);
                rawVolumeIndexList.add(volIdx);
            }
        }
        for (int i = 0; i < livePositions.size; i++) {
            int pos = livePositions.values[i];
            String vol = volumeAt(pos);
            if (replacedSet.contains(vol)) continue;
            byte volIdx = internVolume(vol, volumeTableList, volumeToIndex);
            rawIdList.add(ids[pos]);
            rawTypeList.add(types != null && pos < types.length ? types[pos] : (byte) IMAGE);
            rawBucketList.add(buckets != null && pos < buckets.length ? buckets[pos] : 0);
            rawDateList.add(dates[pos]);
            rawVolumeIndexList.add(volIdx);
        }

        // 2. Scan ONLY the affected volumes from MediaStore.
        ContentResolver resolver = appContext.getContentResolver();
        String[] projection = Build.VERSION.SDK_INT >= 29
                ? new String[]{
                        MediaStore.Files.FileColumns._ID,
                        MediaStore.Files.FileColumns.MEDIA_TYPE,
                        MediaStore.Files.FileColumns.BUCKET_ID,
                        MediaStore.Files.FileColumns.DATE_ADDED,
                        MediaStore.Images.ImageColumns.DATE_TAKEN,
                        MediaStore.Files.FileColumns.DATE_MODIFIED,
                        MediaStore.MediaColumns.VOLUME_NAME
                }
                : new String[]{
                        MediaStore.Files.FileColumns._ID,
                        MediaStore.Files.FileColumns.MEDIA_TYPE,
                        MediaStore.Files.FileColumns.BUCKET_ID,
                        MediaStore.Files.FileColumns.DATE_ADDED,
                        MediaStore.Images.ImageColumns.DATE_TAKEN,
                        MediaStore.Files.FileColumns.DATE_MODIFIED
                };
        String selection = MediaStore.Files.FileColumns.MEDIA_TYPE + " IN (?, ?) AND " +
                MediaStore.Files.FileColumns.DATA + " IS NOT NULL AND " + MediaStore.Files.FileColumns.DATA + " != '' AND " +
                MediaStore.Files.FileColumns.MIME_TYPE + " IS NOT NULL AND " + MediaStore.Files.FileColumns.MIME_TYPE + " != ''";
        if (Build.VERSION.SDK_INT >= 29) {
            selection += " AND " + MediaStore.MediaColumns.IS_PENDING + " = 0";
        }
        String[] selArgs = new String[]{String.valueOf(IMAGE), String.valueOf(VIDEO)};
        for (String volume : volumesToScan) {
            if (closed) return;
            Uri filesUri = MediaStore.Files.getContentUri(volume);
            Cursor cursor = null;
            try {
                cursor = resolver.query(filesUri, projection, selection, selArgs, null);
                if (cursor == null) {
                    // Failed to read volume: abort without advancing checkpoints.
                    AndroidUtilities.runOnUIThread(() -> {
                        if (sharedIndex == this && !closed) needsIncrementalSync = true;
                    });
                    return;
                }
                while (!closed && cursor.moveToNext()) {
                    int id = cursor.getInt(0);
                    int type = cursor.getInt(1);
                    if (type != IMAGE && type != VIDEO) continue;
                    int bucketId = cursor.isNull(2) ? 0 : cursor.getInt(2);
                    long dateAdded = cursor.getLong(3);
                    long dateTaken = cursor.getLong(4);
                    long dateModified = cursor.getLong(5);
                    long date = dateTaken > 0 ? dateTaken / 1000 : dateAdded > 0 ? dateAdded : dateModified;
                    String rowVol = Build.VERSION.SDK_INT >= 29 ? cursor.getString(6) : "external";
                    if (TextUtils.isEmpty(rowVol)) rowVol = volume;
                    byte volIdx = internVolume(rowVol, volumeTableList, volumeToIndex);
                    rawIdList.add(id);
                    rawTypeList.add((byte) type);
                    rawBucketList.add(bucketId);
                    rawDateList.add(date);
                    rawVolumeIndexList.add(volIdx);
                }
            } finally {
                if (cursor != null) {
                    cursor.close();
                }
            }
        }
        if (closed) return;

        // 3. Sort and assemble the new index off the UI thread.
        PagedGalleryIndex rebuilt = assembleIndexFromRawArrays(
                appContext, rawIdList, rawTypeList, rawBucketList, rawDateList, rawVolumeIndexList,
                volumeTableList, null);
        if (rebuilt == null) {
            AndroidUtilities.runOnUIThread(() -> {
                if (sharedIndex == this && !closed) needsIncrementalSync = true;
            });
            return;
        }
        rebuilt.volumeCheckpoints = new HashMap<>(now);
        AndroidUtilities.runOnUIThread(() -> {
            if (closed || sharedIndex != this) {
                rebuilt.close();
                return;
            }
            if (snapshotVersion != structuralVersion) {
                rebuilt.close();
                triggerCompactBackgroundRebuild();
                return;
            }
            rebuilt.adoptCachedEntries(this);
            sharedIndex = rebuilt;
            NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.pagedGalleryIndexDidLoad, rebuilt);
            this.close();
        });
    }

    // Tier 3: background compact key reconciliation (catches bulk deletions / permission changes without blocking first frame).
    private void reconcileCompactKeysOnBackground(Context appContext, HashMap<String, VolumeCheckpoint> targetCheckpoints) {
        HashMap<String, int[]> liveKeysByVolume = queryAllCompactKeys(appContext);
        if (liveKeysByVolume == null || closed) {
            if (liveKeysByVolume == null) {
                AndroidUtilities.runOnUIThread(() -> {
                    if (sharedIndex == this && !closed) needsIncrementalSync = true;
                });
            }
            return;
        }
        HashMap<String, HashSet<Integer>> deletedByVolume = new HashMap<>();
        int missingCount = 0;
        int addedCount = 0;
        ArrayList<String> addedSampleVolumes = new ArrayList<>();
        ArrayList<Integer> addedSampleIds = new ArrayList<>();
        synchronized (stateLock) {
            if (closed) return;
            for (Map.Entry<String, SparseIntArray> e : basePositionsByVolume.entrySet()) {
                String vol = e.getKey();
                SparseIntArray known = e.getValue();
                int[] liveSorted = liveKeysByVolume.get(vol);
                int live = 0;
                for (int i = 0; i < known.size(); i++) {
                    int id = known.keyAt(i);
                    while (liveSorted != null && live < liveSorted.length && liveSorted[live] < id) live++;
                    if (liveSorted == null || live == liveSorted.length || liveSorted[live] != id) {
                        if (++missingCount > BATCH_DELETE_REBUILD_LIMIT) {
                            requestCompactRebuild();
                            return;
                        }
                        deletedByVolume.computeIfAbsent(vol, k -> new HashSet<>()).add(id);
                    }
                }
            }
            for (Map.Entry<String, int[]> e : liveKeysByVolume.entrySet()) {
                String vol = e.getKey();
                SparseIntArray known = basePositionsByVolume.get(vol);
                int[] liveIds = e.getValue();
                int cursor = 0;
                for (int id : liveIds) {
                    while (known != null && cursor < known.size() && known.keyAt(cursor) < id) cursor++;
                    if (known == null || cursor == known.size() || known.keyAt(cursor) != id) {
                        if (++addedCount > RECENT_MEDIA_QUERY_LIMIT) {
                            requestCompactRebuild();
                            return;
                        }
                        addedSampleVolumes.add(vol);
                        addedSampleIds.add(id);
                    }
                }
            }
        }
        final boolean batchDeletionNotify = missingCount > INDIVIDUAL_DELETE_NOTIFY_LIMIT;
        ArrayList<MediaController.PhotoEntry> newEntries = new ArrayList<>();
        for (int i = 0; i < addedSampleIds.size(); i++) {
            MediaQueryResult res = queryMediaEntries(appContext, addedSampleVolumes.get(i), addedSampleIds.get(i));
            if (res != null && !res.entries.isEmpty()) {
                newEntries.addAll(res.entries);
            }
        }
        final PreparedRemoval preparedRemoval = missingCount > 0 ? prepareBatchRemoval(deletedByVolume) : null;
        AndroidUtilities.runOnUIThread(() -> {
            if (closed || sharedIndex != this) return;
            Runnable notifyDeletions = () -> {
                if (batchDeletionNotify) {
                    return;
                }
                for (Map.Entry<String, HashSet<Integer>> e : deletedByVolume.entrySet()) {
                    for (Integer id : e.getValue()) {
                        MediaController.removeGalleryEntry(e.getKey(), id);
                        NotificationCenter.getGlobalInstance().postNotificationName(
                                NotificationCenter.pagedGalleryItemDeleted, e.getKey(), id);
                    }
                }
            };
            Runnable applyNew = () -> {
                if (closed || sharedIndex != this) return;
                boolean needsHistoricalRebuild = false;
                for (MediaController.PhotoEntry entry : newEntries) {
                    boolean beforeDirty = sharedDirty;
                    applyMediaEntry(entry, true);
                    if (sharedDirty && !beforeDirty) {
                        needsHistoricalRebuild = true;
                    }
                    MediaController.updateGalleryEntry(entry);
                }
                if (targetCheckpoints != null) {
                    volumeCheckpoints = new HashMap<>(targetCheckpoints);
                }
                if (batchDeletionNotify || !newEntries.isEmpty()) {
                    NotificationCenter.getGlobalInstance().postNotificationName(
                            NotificationCenter.pagedGalleryIndexDidLoad, this, Change.BATCH);
                }
                if (needsHistoricalRebuild) {
                    triggerCompactBackgroundRebuild();
                }
            };
            if (preparedRemoval != null) {
                Runnable onRetryApplied = () -> {
                    notifyDeletions.run();
                    applyNew.run();
                };
                if (applyPreparedRemoval(preparedRemoval, onRetryApplied, 0)) {
                    notifyDeletions.run();
                    applyNew.run();
                }
            } else {
                applyNew.run();
            }
        });
    }

    private static byte internVolume(String volume, ArrayList<String> volumeTableList, HashMap<String, Integer> volumeToIndex) {
        String v = TextUtils.isEmpty(volume) ? "external" : volume;
        Integer mapped = volumeToIndex.get(v);
        if (mapped != null) {
            return (byte) mapped.intValue();
        }
        if (volumeTableList.size() < 256) {
            int idx = volumeTableList.size();
            volumeTableList.add(v);
            volumeToIndex.put(v, idx);
            return (byte) idx;
        }
        return 0;
    }

    private static PagedGalleryIndex assembleIndexFromRawArrays(Context context,
                                                                IntList rawIdList,
                                                                ByteList rawTypeList,
                                                                IntList rawBucketList,
                                                                LongList rawDateList,
                                                                ByteList rawVolumeIndexList,
                                                                ArrayList<String> volumeTableList,
                                                                CancellationSignal signal) {
        int size = rawIdList.size;
        int[] rawIds = rawIdList.values;
        byte[] rawTypes = rawTypeList.values;
        int[] rawBuckets = rawBucketList.values;
        long[] rawDates = rawDateList.values;
        byte[] rawVols = rawVolumeIndexList.values;

        int[] order = null;
        if (size > 1) {
            order = new int[size];
            for (int i = 0; i < size; i++) order[i] = i;
            int[] scratch = new int[size];
            sortIndicesByDateDescIdDesc(order, scratch, rawDates, rawIds, 0, size);
        }

        int[] ids = new int[size];
        long[] dates = new long[size];
        int[] buckets = new int[size];
        byte[] types = new byte[size];
        byte[] volumeIndices = new byte[size];
        IntList allPositions = new IntList(size);
        IntList photoPositions = new IntList(size);
        IntList videoPositions = new IntList(Math.min(size, 256));
        SparseArray<BucketBuilder> bucketMap = new SparseArray<>();
        SparseArray<BucketBuilder> photoBucketMap = new SparseArray<>();
        ArrayList<BucketBuilder> bucketBuilders = new ArrayList<>();
        ArrayList<BucketBuilder> photoBucketBuilders = new ArrayList<>();
        int allMediaCoverPos = -1;
        int allPhotosCoverPos = -1;
        int allVideosCoverPos = -1;

        for (int pos = 0; pos < size; pos++) {
            int src = order == null ? pos : order[pos];
            int id = rawIds[src];
            long date = rawDates[src];
            byte volIdx = rawVols[src];
            int type = rawTypes[src];
            int bucketId = rawBuckets[src];

            ids[pos] = id;
            dates[pos] = date;
            buckets[pos] = bucketId;
            types[pos] = (byte) type;
            volumeIndices[pos] = volIdx;
            allPositions.add(pos);
            if (allMediaCoverPos < 0) allMediaCoverPos = pos;
            if (type == IMAGE) {
                photoPositions.add(pos);
                if (allPhotosCoverPos < 0) allPhotosCoverPos = pos;
            } else {
                videoPositions.add(pos);
                if (allVideosCoverPos < 0) allVideosCoverPos = pos;
            }
            BucketBuilder bucket = bucketMap.get(bucketId);
            if (bucket == null) {
                bucket = new BucketBuilder(bucketId, pos);
                bucketMap.put(bucketId, bucket);
                bucketBuilders.add(bucket);
            }
            bucket.positions.add(pos);
            if (type == IMAGE) {
                BucketBuilder photoBucket = photoBucketMap.get(bucketId);
                if (photoBucket == null) {
                    photoBucket = new BucketBuilder(bucketId, pos);
                    photoBucketMap.put(bucketId, photoBucket);
                    photoBucketBuilders.add(photoBucket);
                }
                photoBucket.positions.add(pos);
            }
        }

        String[] volumeTable = volumeTableList.toArray(new String[0]);
        HashMap<String, SparseIntArray> basePositionsByVolume = buildBasePositionsByVolume(ids, volumeTable, volumeIndices);
        if (signal != null && signal.isCanceled()) return null;

        HashSet<Integer> coverPosSet = new HashSet<>();
        if (allMediaCoverPos >= 0) coverPosSet.add(allMediaCoverPos);
        if (allPhotosCoverPos >= 0) coverPosSet.add(allPhotosCoverPos);
        if (allVideosCoverPos >= 0) coverPosSet.add(allVideosCoverPos);
        for (int i = 0; i < bucketBuilders.size(); i++) coverPosSet.add(bucketBuilders.get(i).firstGlobalPos);
        for (int i = 0; i < photoBucketBuilders.size(); i++) coverPosSet.add(photoBucketBuilders.get(i).firstGlobalPos);
        int[] coverPositions = new int[coverPosSet.size()];
        int coverIdx = 0;
        for (Integer pos : coverPosSet) coverPositions[coverIdx++] = pos;
        SparseArray<MediaController.PhotoEntry> coverMap = fetchCoverEntries(context, ids, volumeTable, volumeIndices, coverPositions, signal);
        if (signal != null && signal.isCanceled()) return null;

        Album allMedia = new Album(0, LocaleController.getString(R.string.AllMedia), false, true, allPositions);
        allMedia.coverPhoto = allMediaCoverPos >= 0 ? coverMap.get(allMediaCoverPos) : null;
        Album allPhotos = new Album(0, LocaleController.getString(R.string.AllPhotos), false, false, photoPositions);
        allPhotos.coverPhoto = allPhotosCoverPos >= 0 ? coverMap.get(allPhotosCoverPos) : null;
        Album allVideos = new Album(0, LocaleController.getString(R.string.AllVideos), true, false, videoPositions);
        allVideos.coverPhoto = allVideosCoverPos >= 0 ? coverMap.get(allVideosCoverPos) : null;

        ArrayList<Album> albums = new ArrayList<>(bucketBuilders.size() + 3);
        albums.add(allMedia);
        if (photoPositions.size > 0) albums.add(allPhotos);
        if (videoPositions.size > 0) albums.add(allVideos);
        SparseArray<String> resolvedBucketNames = new SparseArray<>(bucketBuilders.size());
        for (int i = 0; i < bucketBuilders.size(); i++) {
            BucketBuilder builder = bucketBuilders.get(i);
            MediaController.PhotoEntry cover = coverMap.get(builder.firstGlobalPos);
            String name = cover != null && !TextUtils.isEmpty(cover.bucketName) ? cover.bucketName : "";
            resolvedBucketNames.put(builder.bucketId, name);
            Album album = new Album(builder.bucketId, name, false, false, builder.positions);
            album.coverPhoto = cover;
            albums.add(album);
        }

        ArrayList<Album> photoAlbums = new ArrayList<>(photoBucketBuilders.size() + 1);
        photoAlbums.add(allPhotos);
        for (int i = 0; i < photoBucketBuilders.size(); i++) {
            BucketBuilder builder = photoBucketBuilders.get(i);
            MediaController.PhotoEntry cover = coverMap.get(builder.firstGlobalPos);
            String name = resolvedBucketNames.get(builder.bucketId);
            if (TextUtils.isEmpty(name) && cover != null && !TextUtils.isEmpty(cover.bucketName)) {
                name = cover.bucketName;
            }
            Album album = new Album(builder.bucketId, name == null ? "" : name, false, false, builder.positions);
            album.coverPhoto = cover;
            photoAlbums.add(album);
        }

        PagedGalleryIndex index = new PagedGalleryIndex(context, ids, dates, volumeTable, volumeIndices, basePositionsByVolume, albums, photoAlbums, allMedia, allPhotos, allVideos);
        index.buckets = buckets;
        index.types = types;
        for (int i = 0; i < coverMap.size() && index.cache.size() < CACHE_SIZE; i++) {
            index.cache.put(coverMap.keyAt(i), coverMap.valueAt(i));
        }
        return index;
    }

    private static final class ModifiedQueryResult {
        final ArrayList<MediaController.PhotoEntry> entries;
        final boolean exceededCap;

        ModifiedQueryResult(ArrayList<MediaController.PhotoEntry> entries, boolean exceededCap) {
            this.entries = entries;
            this.exceededCap = exceededCap;
        }
    }

    private static final class VolumeIdsResult {
        final int[] sortedIds;
        final boolean skippedScan;

        VolumeIdsResult(int[] sortedIds, boolean skippedScan) {
            this.sortedIds = sortedIds;
            this.skippedScan = skippedScan;
        }
    }

    private static ModifiedQueryResult queryModifiedSinceOnVolume(Context context, String volume, long generation, int maxRows) {
        ContentResolver resolver = context.getContentResolver();
        Uri filesUri = MediaStore.Files.getContentUri(volume);
        String[] projection = new String[]{
                MediaStore.Files.FileColumns._ID,
                MediaStore.Files.FileColumns.MEDIA_TYPE,
                MediaStore.Files.FileColumns.BUCKET_ID,
                MediaStore.Files.FileColumns.BUCKET_DISPLAY_NAME,
                MediaStore.Files.FileColumns.DATE_ADDED,
                MediaStore.Images.ImageColumns.DATE_TAKEN,
                MediaStore.Files.FileColumns.DATE_MODIFIED,
                MediaStore.Files.FileColumns.DATA,
                MediaStore.Files.FileColumns.MIME_TYPE,
                MediaStore.Files.FileColumns.WIDTH,
                MediaStore.Files.FileColumns.HEIGHT,
                MediaStore.Files.FileColumns.SIZE,
                MediaStore.Video.VideoColumns.DURATION,
                MediaStore.Images.ImageColumns.ORIENTATION,
                MediaStore.MediaColumns.VOLUME_NAME
        };
        String selection = MediaStore.Files.FileColumns.MEDIA_TYPE + " IN (?, ?) AND " +
                MediaStore.Files.FileColumns.DATA + " IS NOT NULL AND " + MediaStore.Files.FileColumns.DATA + " != '' AND " +
                MediaStore.MediaColumns.IS_PENDING + " = 0 AND " +
                MediaStore.MediaColumns.GENERATION_MODIFIED + " > ?";
        String[] args = new String[]{String.valueOf(IMAGE), String.valueOf(VIDEO), String.valueOf(generation)};
        ArrayList<MediaController.PhotoEntry> entries = new ArrayList<>();
        Cursor cursor = null;
        try {
            cursor = resolver.query(filesUri, projection, selection, args, null);
            if (cursor == null) {
                return null;
            }
            while (cursor.moveToNext()) {
                int id = cursor.getInt(0);
                int type = cursor.getInt(1);
                if (type != IMAGE && type != VIDEO) continue;
                String path = cursor.getString(7);
                String mimeType = cursor.getString(8);
                if (TextUtils.isEmpty(path) || TextUtils.isEmpty(mimeType)) continue;
                if (entries.size() >= maxRows) {
                    // Hard cap reached inside cursor loop: stop materializing PhotoEntry objects immediately.
                    return new ModifiedQueryResult(entries, true);
                }
                int bucketId = cursor.isNull(2) ? 0 : cursor.getInt(2);
                String bucketName = cursor.getString(3);
                long dateAdded = cursor.getLong(4);
                long dateTaken = cursor.getLong(5);
                long dateModified = cursor.getLong(6);
                long date = dateTaken > 0 ? dateTaken / 1000 : dateAdded > 0 ? dateAdded : dateModified;
                boolean video = type == VIDEO;
                String rowVol = cursor.getColumnCount() > 14 ? cursor.getString(14) : volume;
                if (TextUtils.isEmpty(rowVol)) rowVol = volume;
                MediaController.PhotoEntry entry = createPhotoEntry(
                        bucketId, id, date, path, video,
                        video ? 0 : cursor.getInt(13),
                        video ? (int) (cursor.getLong(12) / 1000) : 0,
                        cursor.getInt(9), cursor.getInt(10), cursor.getLong(11),
                        bucketName, rowVol);
                entries.add(entry);
            }
            return new ModifiedQueryResult(entries, false);
        } catch (Throwable e) {
            FileLog.e(e);
            return null;
        } finally {
            if (cursor != null) {
                cursor.close();
            }
        }
    }

    private static VolumeIdsResult queryVolumeIdsIfCountChanged(Context context, String volume, int expectedLiveCount) {
        ContentResolver resolver = context.getContentResolver();
        Uri filesUri = MediaStore.Files.getContentUri(volume);
        String[] projection = new String[]{MediaStore.Files.FileColumns._ID};
        String selection = MediaStore.Files.FileColumns.MEDIA_TYPE + " IN (?, ?) AND " +
                MediaStore.Files.FileColumns.DATA + " IS NOT NULL AND " + MediaStore.Files.FileColumns.DATA + " != '' AND " +
                MediaStore.Files.FileColumns.MIME_TYPE + " IS NOT NULL AND " + MediaStore.Files.FileColumns.MIME_TYPE + " != ''";
        if (Build.VERSION.SDK_INT >= 29) {
            selection += " AND " + MediaStore.MediaColumns.IS_PENDING + " = 0";
        }
        String[] args = new String[]{String.valueOf(IMAGE), String.valueOf(VIDEO)};
        Cursor cursor = null;
        try {
            cursor = resolver.query(filesUri, projection, selection, args, null);
            if (cursor == null) {
                return null;
            }
            int liveCount = cursor.getCount();
            if (liveCount == expectedLiveCount) {
                // Row count matches knownCount + newAddedCount: zero deletions, skip full cursor scan.
                return new VolumeIdsResult(null, true);
            }
            IntList liveList = new IntList(Math.max(16, liveCount));
            while (cursor.moveToNext()) {
                liveList.add(cursor.getInt(0));
            }
            int[] sorted = Arrays.copyOf(liveList.values, liveList.size);
            Arrays.sort(sorted);
            return new VolumeIdsResult(sorted, false);
        } catch (Throwable e) {
            FileLog.e(e);
            return null;
        } finally {
            if (cursor != null) {
                cursor.close();
            }
        }
    }

    private static HashMap<String, int[]> queryAllCompactKeys(Context context) {
        ContentResolver resolver = context.getContentResolver();
        Uri filesUri = MediaStore.Files.getContentUri("external");
        String[] projection = Build.VERSION.SDK_INT >= 29
                ? new String[]{MediaStore.Files.FileColumns._ID, MediaStore.MediaColumns.VOLUME_NAME}
                : new String[]{MediaStore.Files.FileColumns._ID};
        String selection = MediaStore.Files.FileColumns.MEDIA_TYPE + " IN (?, ?) AND " +
                MediaStore.Files.FileColumns.DATA + " IS NOT NULL AND " + MediaStore.Files.FileColumns.DATA + " != '' AND " +
                MediaStore.Files.FileColumns.MIME_TYPE + " IS NOT NULL AND " + MediaStore.Files.FileColumns.MIME_TYPE + " != ''";
        if (Build.VERSION.SDK_INT >= 29) {
            selection += " AND " + MediaStore.MediaColumns.IS_PENDING + " = 0";
        }
        String[] args = new String[]{String.valueOf(IMAGE), String.valueOf(VIDEO)};
        Cursor cursor = null;
        try {
            cursor = resolver.query(filesUri, projection, selection, args, null);
            if (cursor == null) {
                return null;
            }
            HashMap<String, IntList> listsByVol = new HashMap<>();
            while (cursor.moveToNext()) {
                int id = cursor.getInt(0);
                String vol = Build.VERSION.SDK_INT >= 29 && cursor.getColumnCount() > 1 ? cursor.getString(1) : "external";
                if (TextUtils.isEmpty(vol)) vol = "external";
                listsByVol.computeIfAbsent(vol, k -> new IntList()).add(id);
            }
            HashMap<String, int[]> sortedByVol = new HashMap<>(listsByVol.size());
            for (Map.Entry<String, IntList> e : listsByVol.entrySet()) {
                IntList list = e.getValue();
                int[] arr = Arrays.copyOf(list.values, list.size);
                Arrays.sort(arr);
                sortedByVol.put(e.getKey(), arr);
            }
            return sortedByVol;
        } catch (Throwable e) {
            FileLog.e(e);
            return null;
        } finally {
            if (cursor != null) {
                cursor.close();
            }
        }
    }

    /** Returns the composite (volume, id) Integer selection key without needing PhotoEntry to be cached. */
    public Integer getPhotoKey(Album album, int position) {
        if (album == null || position < 0 || position >= album.size()) {
            return null;
        }
        int recentCount = album.recentEntries.size();
        if (position < recentCount) {
            return photoKey(album.recentEntries.get(position));
        }
        int global = album.globalPosition(position - recentCount);
        String vol = Build.VERSION.SDK_INT >= 29 ? volumeAt(global) : "external";
        return photoKey(vol, ids[global]);
    }

    /** Returns the stable (volume, id) key for a row without needing its PhotoEntry to be cached. */
    public String getMediaKey(Album album, int position) {
        if (album == null || position < 0 || position >= album.size()) {
            return null;
        }
        int recentCount = album.recentEntries.size();
        if (position < recentCount) {
            MediaController.PhotoEntry entry = album.recentEntries.get(position);
            if (entry == null) return null;
            String vol = Build.VERSION.SDK_INT >= 29 ? getVolumeFromUri(entry.mediaStoreUri) : "external";
            return mediaKey(vol, entry.imageId);
        }
        int global = album.globalPosition(position - recentCount);
        String vol = Build.VERSION.SDK_INT >= 29 ? volumeAt(global) : "external";
        return mediaKey(vol, ids[global]);
    }

    static MediaController.PhotoEntry copyBasePhotoEntry(MediaController.PhotoEntry src) {
        if (src == null) return null;
        MediaController.PhotoEntry copy = new MediaController.PhotoEntry(
                src.bucketId, src.imageId, src.dateTaken, src.path,
                src.orientation, src.duration, src.isVideo,
                src.width, src.height, src.size);
        copy.mediaStoreUri = src.mediaStoreUri;
        copy.bucketName = src.bucketName;
        copy.invert = src.invert;
        return copy;
    }

    static boolean hasUserEdits(MediaController.PhotoEntry entry) {
        if (entry == null) return false;
        return !TextUtils.isEmpty(entry.caption)
                || entry.imagePath != null
                || entry.thumbPath != null
                || entry.filterPath != null
                || entry.paintPath != null
                || entry.croppedPaintPath != null
                || entry.fullPaintPath != null
                || entry.coverPath != null
                || entry.coverPhoto != null
                || entry.isFiltered
                || entry.isPainted
                || entry.isCropped
                || entry.cropState != null
                || entry.savedFilterState != null
                || entry.editedInfo != null
                || (entry.stickers != null && !entry.stickers.isEmpty())
                || (entry.mediaEntities != null && !entry.mediaEntities.isEmpty())
                || (entry.croppedMediaEntities != null && !entry.croppedMediaEntities.isEmpty())
                || (entry.entities != null && !entry.entities.isEmpty())
                || entry.ttl != 0
                || entry.effectId != 0
                || entry.highQuality != null
                || entry.isMuted
                || entry.hasSpoiler
                || entry.starsAmount != 0
                || entry.discardLivePhoto != null;
    }

    /**
     * Per-picker session overlay that isolates mutable PhotoEntry instances (crops, stickers,
     * captions, filters) from the global 768-item LRU and from other concurrent picker sessions.
     */
    public static final class Session {
        static final int SESSION_CACHE_SIZE = 512;
        static final int MAX_NON_SELECTED_PINNED_ENTRIES = 64;
        private final LinkedHashMap<String, MediaController.PhotoEntry> pinnedEntries =
                new LinkedHashMap<>(32, 0.75f, true);
        private final HashSet<String> explicitlyPinnedKeys = new HashSet<>();
        private final HashMap<String, String> knownVolumeVersions = new HashMap<>();
        private PagedGalleryIndex lastSyncedIndex;
        private final LinkedHashMap<String, MediaController.PhotoEntry> sessionCache =
                new LinkedHashMap<String, MediaController.PhotoEntry>(128, 0.75f, true) {
                    @Override
                    protected boolean removeEldestEntry(Map.Entry<String, MediaController.PhotoEntry> eldest) {
                        if (size() <= SESSION_CACHE_SIZE) {
                            return false;
                        }
                        if (hasUserEdits(eldest.getValue())) {
                            pinnedEntries.put(eldest.getKey(), eldest.getValue());
                            evictExcessNonSelectedPinned();
                        }
                        return true;
                    }
                };

        public Session() {
            synchronized (activeSessions) {
                activeSessions.add(this);
            }
        }

        private void syncVolumeVersions(PagedGalleryIndex index) {
            if (index == null || index == lastSyncedIndex) {
                return;
            }
            lastSyncedIndex = index;
            HashMap<String, VolumeCheckpoint> checkpoints = index.volumeCheckpoints;
            if (checkpoints == null) {
                return;
            }
            if (!knownVolumeVersions.isEmpty()) {
                ArrayList<String> removedVols = null;
                for (String knownVol : knownVolumeVersions.keySet()) {
                    if (!checkpoints.containsKey(knownVol)) {
                        if (removedVols == null) {
                            removedVols = new ArrayList<>();
                        }
                        removedVols.add(knownVol);
                    }
                }
                if (removedVols != null) {
                    for (int i = 0; i < removedVols.size(); i++) {
                        String vol = removedVols.get(i);
                        invalidateVolume(vol);
                        knownVolumeVersions.remove(vol);
                    }
                }
            }
            for (Map.Entry<String, VolumeCheckpoint> e : checkpoints.entrySet()) {
                String vol = e.getKey();
                VolumeCheckpoint cp = e.getValue();
                if (vol == null || cp == null) {
                    continue;
                }
                String prevVersion = knownVolumeVersions.get(vol);
                if (prevVersion != null && !TextUtils.equals(prevVersion, cp.version)) {
                    // MediaStore DB version changed on this volume: row IDs may be reused.
                    invalidateVolume(vol);
                }
                knownVolumeVersions.put(vol, cp.version);
            }
        }

        /**
         * Run before adopting the new volume versions. A quick preview cannot prove deletion.
         * Only MediaStore rows belong to this index, never camera captures or search results.
         */
        public boolean reconcileSelection(PagedGalleryIndex index, Map<Object, Object> selected, List<Object> order) {
            if (index == null || index.partial || index.closed || selected.isEmpty()) {
                return false;
            }
            boolean changed = false;
            Iterator<Map.Entry<Object, Object>> items = selected.entrySet().iterator();
            while (items.hasNext()) {
                Object value = items.next().getValue();
                if (!(value instanceof MediaController.PhotoEntry)) continue;
                MediaController.PhotoEntry entry = (MediaController.PhotoEntry) value;
                if (entry.mediaStoreUri == null || entry.imageId < 0) continue;
                String volume = Build.VERSION.SDK_INT >= 29 ? getVolumeFromUri(entry.mediaStoreUri) : "external";
                String previousVersion = knownVolumeVersions.get(volume);
                VolumeCheckpoint current = index.volumeCheckpoints == null ? null : index.volumeCheckpoints.get(volume);
                boolean reusedIds = previousVersion != null && current != null
                        && !TextUtils.equals(previousVersion, current.version);
                if (!reusedIds && index.containsMediaEntry(entry)) continue;

                items.remove();
                String key = mediaKey(volume, entry.imageId);
                explicitlyPinnedKeys.remove(key);
                pinnedEntries.remove(key);
                sessionCache.remove(key);
                changed = true;
            }
            if (changed) order.removeIf(key -> !selected.containsKey(key));
            return changed;
        }

        public void onIndexUpdated(PagedGalleryIndex index) {
            if (index == null) {
                lastSyncedIndex = null;
                sessionCache.clear();
                return;
            }
            // Force version re-check even if same index instance had checkpoints refreshed.
            if (lastSyncedIndex == index) {
                lastSyncedIndex = null;
            }
            syncVolumeVersions(index);
            // Evict unedited non-pinned sessionCache entries so batch metadata updates are reflected.
            Iterator<Map.Entry<String, MediaController.PhotoEntry>> it = sessionCache.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, MediaController.PhotoEntry> entry = it.next();
                if (!pinnedEntries.containsKey(entry.getKey()) && !hasUserEdits(entry.getValue())) {
                    it.remove();
                }
            }
        }

        public void invalidateVolume(String volume) {
            if (TextUtils.isEmpty(volume)) {
                return;
            }
            String prefix = volume + '\u0000';
            pinnedEntries.keySet().removeIf(k -> k != null && k.startsWith(prefix));
            explicitlyPinnedKeys.removeIf(k -> k != null && k.startsWith(prefix));
            sessionCache.keySet().removeIf(k -> k != null && k.startsWith(prefix));
        }

        private void evictExcessNonSelectedPinned() {
            int nonSelectedCount = pinnedEntries.size() - explicitlyPinnedKeys.size();
            if (nonSelectedCount <= MAX_NON_SELECTED_PINNED_ENTRIES) {
                return;
            }
            Iterator<Map.Entry<String, MediaController.PhotoEntry>> it = pinnedEntries.entrySet().iterator();
            while (nonSelectedCount > MAX_NON_SELECTED_PINNED_ENTRIES && it.hasNext()) {
                Map.Entry<String, MediaController.PhotoEntry> entry = it.next();
                if (!explicitlyPinnedKeys.contains(entry.getKey())) {
                    it.remove();
                    nonSelectedCount--;
                }
            }
        }

        public void trimMemory(int targetSessionCacheSize, boolean evictNonSelectedPinned) {
            int limit = Math.max(0, targetSessionCacheSize);
            if (sessionCache.size() > limit) {
                Iterator<Map.Entry<String, MediaController.PhotoEntry>> it = sessionCache.entrySet().iterator();
                while (sessionCache.size() > limit && it.hasNext()) {
                    Map.Entry<String, MediaController.PhotoEntry> entry = it.next();
                    if (!evictNonSelectedPinned && hasUserEdits(entry.getValue())) {
                        pinnedEntries.put(entry.getKey(), entry.getValue());
                    }
                    it.remove();
                }
            }
            if (evictNonSelectedPinned) {
                Iterator<Map.Entry<String, MediaController.PhotoEntry>> it = pinnedEntries.entrySet().iterator();
                while (it.hasNext()) {
                    Map.Entry<String, MediaController.PhotoEntry> entry = it.next();
                    if (!explicitlyPinnedKeys.contains(entry.getKey())) {
                        it.remove();
                    }
                }
            } else {
                evictExcessNonSelectedPinned();
            }
        }

        public MediaController.PhotoEntry getPhoto(PagedGalleryIndex index, Album album, int position, Listener listener) {
            if (index == null || index.isClosed() || album == null || position < 0 || position >= album.size()) {
                return null;
            }
            syncVolumeVersions(index);
            String key = index.getMediaKey(album, position);
            if (key != null) {
                MediaController.PhotoEntry pinned = pinnedEntries.get(key);
                if (pinned != null) {
                    return pinned;
                }
                MediaController.PhotoEntry cached = sessionCache.get(key);
                if (cached != null) {
                    return cached;
                }
            }
            MediaController.PhotoEntry template = index.getPhoto(album, position, listener);
            if (template == null) {
                return null;
            }
            MediaController.PhotoEntry isolated = copyBasePhotoEntry(template);
            if (key != null) {
                sessionCache.put(key, isolated);
            }
            return isolated;
        }

        public MediaController.PhotoEntry getCachedPhoto(PagedGalleryIndex index, Album album, int position) {
            if (index == null || index.isClosed() || album == null || position < 0 || position >= album.size()) {
                return null;
            }
            syncVolumeVersions(index);
            String key = index.getMediaKey(album, position);
            if (key != null) {
                MediaController.PhotoEntry pinned = pinnedEntries.get(key);
                if (pinned != null) return pinned;
                MediaController.PhotoEntry cached = sessionCache.get(key);
                if (cached != null) return cached;
            }
            MediaController.PhotoEntry template = index.getCachedPhoto(album, position);
            if (template == null) return null;
            MediaController.PhotoEntry isolated = copyBasePhotoEntry(template);
            if (key != null) {
                sessionCache.put(key, isolated);
            }
            return isolated;
        }

        public void pin(MediaController.PhotoEntry entry) {
            if (entry == null) return;
            String vol = Build.VERSION.SDK_INT >= 29 ? getVolumeFromUri(entry.mediaStoreUri) : "external";
            String key = mediaKey(vol, entry.imageId);
            explicitlyPinnedKeys.add(key);
            pinnedEntries.put(key, entry);
            sessionCache.put(key, entry);
        }

        public void unpin(MediaController.PhotoEntry entry) {
            if (entry == null) return;
            String vol = Build.VERSION.SDK_INT >= 29 ? getVolumeFromUri(entry.mediaStoreUri) : "external";
            String key = mediaKey(vol, entry.imageId);
            explicitlyPinnedKeys.remove(key);
            if (!hasUserEdits(entry)) {
                pinnedEntries.remove(key);
            } else {
                evictExcessNonSelectedPinned();
            }
        }

        private static void applyMetadataUpdate(MediaController.PhotoEntry target, MediaController.PhotoEntry updated) {
            target.bucketId = updated.bucketId;
            target.bucketName = updated.bucketName;
            target.dateTaken = updated.dateTaken;
            target.path = updated.path;
            target.mediaStoreUri = updated.mediaStoreUri;
            target.width = updated.width;
            target.height = updated.height;
            target.size = updated.size;
            target.duration = updated.duration;
            target.orientation = updated.orientation;
            target.isVideo = updated.isVideo;
            target.invert = updated.invert;
        }

        public void onItemUpdated(MediaController.PhotoEntry updated) {
            if (updated == null) return;
            String vol = Build.VERSION.SDK_INT >= 29 ? getVolumeFromUri(updated.mediaStoreUri) : "external";
            String key = mediaKey(vol, updated.imageId);
            MediaController.PhotoEntry pinned = pinnedEntries.get(key);
            if (pinned != null) {
                applyMetadataUpdate(pinned, updated);
            }
            MediaController.PhotoEntry cached = sessionCache.get(key);
            if (cached != null && cached != pinned) {
                applyMetadataUpdate(cached, updated);
            }
        }

        public void onItemDeleted(String volume, int id) {
            Iterator<Map.Entry<String, MediaController.PhotoEntry>> pit = pinnedEntries.entrySet().iterator();
            while (pit.hasNext()) {
                Map.Entry<String, MediaController.PhotoEntry> e = pit.next();
                if (matchesMediaEntry(volume, id, e.getValue())) {
                    explicitlyPinnedKeys.remove(e.getKey());
                    pit.remove();
                }
            }
            sessionCache.values().removeIf(e -> matchesMediaEntry(volume, id, e));
        }

        public int pinnedCount() {
            return pinnedEntries.size();
        }

        public int cachedCount() {
            return sessionCache.size();
        }

        public void close() {
            synchronized (activeSessions) {
                activeSessions.remove(this);
            }
            pinnedEntries.clear();
            explicitlyPinnedKeys.clear();
            sessionCache.clear();
            knownVolumeVersions.clear();
            lastSyncedIndex = null;
        }
    }

    public Session createSession() {
        return new Session();
    }

    public void close() {
        closed = true;
        cache.clear();
        inFlight.clear();
        deferredPages.clear();
        pageListeners.clear();
        unavailable.clear();
        synchronized (stateLock) {
            recentByKey.clear();
            basePositionsByVolume.clear();
        }
    }
}
