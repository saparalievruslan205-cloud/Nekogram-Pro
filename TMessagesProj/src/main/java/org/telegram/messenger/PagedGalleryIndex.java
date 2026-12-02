package org.telegram.messenger;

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
import android.provider.MediaStore;
import android.text.TextUtils;
import android.util.SparseArray;
import android.util.SparseIntArray;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** A compact index of MediaStore rows. Only visible rows become PhotoEntry objects. */
public final class PagedGalleryIndex {
    private static final int PAGE_SIZE = 64;
    private static final int CACHE_SIZE = 768;
    private static final int MAX_REQUESTS = 4;
    private static final int IMAGE = MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE;
    private static final int VIDEO = MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO;
    private static final DispatchQueue galleryIndexQueue = new DispatchQueue("galleryIndexQueue");
    private static PagedGalleryIndex sharedIndex;
    private static CancellationSignal sharedSignal;
    private static final ArrayList<Listener> waitingListeners = new ArrayList<>();
    private static final HashSet<Listener> activeListeners = new HashSet<>();
    private static boolean sharedDirty;
    private static long sharedIndexGeneration = -1L;
    private static Runnable pendingSharedRefresh;
    private static ContentObserver mediaStoreObserver;
    private static Context observerContext;
    private static Runnable pendingMediaStoreChange;
    private static final Object uriLock = new Object();
    private static final ArrayList<Uri> pendingMediaUris = new ArrayList<>();
    private static final HashSet<String> queryingMediaUris = new HashSet<>();
    private static final HashSet<String> repeatMediaQueries = new HashSet<>();
    private static final int MAX_PENDING_MEDIA_URIS = 32;
    private static final int MAX_MEDIA_QUERY_RETRIES = 3;
    private static final int RECENT_MEDIA_QUERY_LIMIT = 128;
    private static final int MAX_RECENT_MEDIA_ENTRIES = 2048;

    public static void warmUp(Context context) {
        if (context != null && hasGalleryPermission(context)) {
            requestShared(context, null);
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
        synchronized (uriLock) {
            pendingMediaUris.clear();
        }
    }

    private static void maybeUnregisterObserverIfIdle() {
        if (!activeListeners.isEmpty() || !waitingListeners.isEmpty()) {
            return;
        }
        if (sharedIndex != null && !sharedIndex.pageListeners.isEmpty()) {
            for (ArrayList<Listener> listeners : sharedIndex.pageListeners.values()) {
                if (!listeners.isEmpty()) {
                    return;
                }
            }
        }
        unregisterMediaStoreObserver();
        if (sharedIndex != null) {
            sharedDirty = true;
        }
    }

    private static void clearSharedIndex() {
        if (sharedSignal != null) {
            sharedSignal.cancel();
            sharedSignal = null;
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
        sharedIndexGeneration = -1L;
        activeListeners.clear();
        unregisterMediaStoreObserver();
        notifyWaitingListeners(null);
    }

    private static long getMediaStoreGeneration(Context context) {
        if (Build.VERSION.SDK_INT >= 30 && context != null) {
            try {
                return MediaStore.getGeneration(context, MediaStore.VOLUME_EXTERNAL);
            } catch (Throwable ignore) {
            }
        }
        return -1L;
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
        if (listener != null) {
            activeListeners.add(listener);
            registerMediaStoreObserver(appContext);
        }
        if (sharedIndex != null) {
            if (sharedDirty && sharedSignal == null && Build.VERSION.SDK_INT >= 30 && sharedIndexGeneration >= 0) {
                long currentGen = getMediaStoreGeneration(appContext);
                if (currentGen == sharedIndexGeneration) {
                    sharedDirty = false;
                }
            }
            if (listener != null) {
                listener.onIndexReady(sharedIndex);
            }
            if (!sharedDirty && sharedSignal == null) {
                return;
            }
        }
        if (listener != null && !waitingListeners.contains(listener)) {
            waitingListeners.add(listener);
        }
        if (sharedSignal != null || pendingSharedRefresh != null) {
            return;
        }
        startSharedLoad(appContext);
    }

    public static void onGalleryChanged(Context context) {
        onGalleryChanged(context, null);
    }

    public static void onGalleryChanged(Context context, Uri uri) {
        if (context == null || !isVisualMediaUri(uri)) {
            return;
        }
        synchronized (uriLock) {
            enqueueMediaUri(uri);
        }
        Context appContext = context.getApplicationContext();
        AndroidUtilities.runOnUIThread(() -> {
            if (pendingMediaStoreChange != null) {
                AndroidUtilities.cancelRunOnUIThread(pendingMediaStoreChange);
            }
            pendingMediaStoreChange = () -> {
                pendingMediaStoreChange = null;
                processDeferredMediaChanges(appContext);
            };
            AndroidUtilities.runOnUIThread(pendingMediaStoreChange, 300);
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
        Utilities.globalQueue.postRunnable(() -> {
            MediaQueryResult query = null;
            try {
                query = queryMediaEntries(context, volume, mediaId);
            } catch (Throwable e) {
                FileLog.e(e);
            }
            MediaQueryResult queryResult = query;
            AndroidUtilities.runOnUIThread(() -> {
                ArrayList<MediaController.PhotoEntry> results = queryResult == null ? new ArrayList<>() : queryResult.entries;
                boolean removed = reconcileMissingMedia(volume, mediaId, queryResult);
                if (sharedIndex != null) {
                    for (MediaController.PhotoEntry result : results) {
                        // Collection notifications are a reconciliation of new rows, not
                        // 128 redundant cell/cache invalidations on every picker opening.
                        if (mediaId < 0 && sharedIndex.containsMediaEntry(result)) {
                            continue;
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
        if (result == null || !result.emptyCursor || mediaId < 0 || sharedIndex == null || !sharedIndex.removeMediaEntry(volume, mediaId)) {
            return false;
        }
        MediaController.removeGalleryEntry(volume, mediaId);
        // Selection must be purged in the same UI turn, even during picker animations.
        NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.pagedGalleryItemDeleted, volume, mediaId);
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

    private boolean containsMediaEntry(MediaController.PhotoEntry entry) {
        String volume = Build.VERSION.SDK_INT >= 29 ? entry.mediaStoreUri.getPathSegments().get(0) : "external";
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

    private boolean removeMediaEntry(String volume, int id) {
        if (closed) {
            return false;
        }
        HashSet<Integer> removedPositions = new HashSet<>();
        boolean found = false;
        for (Map.Entry<String, SparseIntArray> item : basePositionsByVolume.entrySet()) {
            SparseIntArray positions = item.getValue();
            if (matchesVolume(volume, item.getKey()) && positions.indexOfKey(id) >= 0) {
                found = true;
                int global = positions.get(id);
                if (global >= 0) {
                    removedPositions.add(global);
                    cache.remove(global);
                    unavailable.remove(global);
                }
                positions.delete(id);
                recentByKey.remove(mediaKey(item.getKey(), id));
            }
        }
        if (!found) {
            return false;
        }
        // Keep global row IDs stable for in-flight pages; compact only album positions.
        HashSet<Album> affected = new HashSet<>(albums);
        affected.addAll(photoAlbums);
        affected.add(allMedia);
        affected.add(allPhotos);
        affected.add(allVideos);
        for (Album album : affected) {
            album.positions.removeAll(removedPositions);
            album.recentEntries.removeIf(entry -> matchesMediaEntry(volume, id, entry));
            if (matchesMediaEntry(volume, id, album.coverPhoto)) {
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
        albums.removeIf(album -> album != allMedia && album.size() == 0);
        photoAlbums.removeIf(album -> album != allPhotos && album.size() == 0);
        return true;
    }

    private boolean applyMediaEntry(MediaController.PhotoEntry entry) {
        if (closed || entry == null || entry.mediaStoreUri == null) {
            return false;
        }
        String volume = Build.VERSION.SDK_INT >= 29 ? entry.mediaStoreUri.getPathSegments().get(0) : "external";
        String key = mediaKey(volume, entry.imageId);
        SparseIntArray volumePositions = basePositionsByVolume.get(volume);
        int basePosition = volumePositions == null ? -2 : volumePositions.get(entry.imageId, -2);
        if (basePosition >= 0) {
            boolean wasCached = cache.containsKey(basePosition);
            cache.remove(basePosition);
            unavailable.remove(basePosition);
            if (wasCached) {
                cache.put(basePosition, entry);
            }
            updateCovers(entry);
            return false;
        }

        MediaController.PhotoEntry previous = recentByKey.get(key);
        if (previous == null && recentByKey.size() >= MAX_RECENT_MEDIA_ENTRIES) {
            sharedDirty = true;
            scheduleSharedRefresh(context);
            return false;
        }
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
        updateCovers(entry);
        return previous == null || newMediaAlbum || newPhotoAlbum;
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
        String volume = Build.VERSION.SDK_INT >= 29 ? entry.mediaStoreUri.getPathSegments().get(0) : "external";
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

    private static void startSharedLoad(Context context) {
        if (pendingSharedRefresh != null) {
            AndroidUtilities.cancelRunOnUIThread(pendingSharedRefresh);
            pendingSharedRefresh = null;
        }
        sharedDirty = false;
        final long startGeneration = getMediaStoreGeneration(context);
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
                if (sharedDirty && pendingSharedRefresh == null) {
                    scheduleSharedRefresh(context);
                }
                if (index != null) {
                    PagedGalleryIndex old = sharedIndex;
                    sharedIndex = index;
                    sharedIndexGeneration = startGeneration;
                    notifyWaitingListeners(index);
                    if (old != null) {
                        NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.pagedGalleryIndexDidLoad);
                        old.close();
                    }
                    processDeferredMediaChanges(context);
                } else {
                    notifyWaitingListeners(sharedIndex);
                    if (sharedIndex != null) {
                        processDeferredMediaChanges(context);
                    }
                }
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

    public static boolean isSharedIndexActive() {
        return mediaStoreObserver != null && (sharedIndex != null && !sharedIndex.closed || sharedSignal != null);
    }

    public interface Listener {
        void onIndexReady(PagedGalleryIndex index);
        void onPageReady();
    }

    public static final class Album {
        public final int bucketId;
        public final String name;
        public final boolean videoOnly;
        public MediaController.PhotoEntry coverPhoto;
        private final boolean allMedia;
        private final IntList positions;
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
        private int[] values = new int[16];
        private int size;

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
    }

    private static final class LongList {
        private long[] values = new long[16];
        private int size;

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
        private byte[] values = new byte[16];
        private int size;

        private void add(byte value) {
            if (size == values.length) {
                byte[] bigger = new byte[values.length * 2];
                System.arraycopy(values, 0, bigger, 0, size);
                values = bigger;
            }
            values[size++] = value;
        }
    }

    private final Context context;
    private final int[] ids;
    private final long[] dates;
    private final String[] volumeTable;
    private final byte[] volumeIndices;
    private final long[] stableIds;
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
    private boolean closed;

    private PagedGalleryIndex(Context context, int[] ids, long[] dates, String[] volumeTable, byte[] volumeIndices, HashMap<String, SparseIntArray> basePositionsByVolume, ArrayList<Album> albums,
                              ArrayList<Album> photoAlbums, Album allMedia, Album allPhotos, Album allVideos) {
        this.context = context.getApplicationContext();
        this.ids = ids;
        this.dates = dates;
        this.volumeTable = volumeTable;
        this.volumeIndices = volumeIndices;
        this.stableIds = new long[ids.length];
        for (int i = 0; i < ids.length; i++) {
            this.stableIds[i] = computeStableId(volumeTable[volumeIndices[i] & 0xFF], ids[i]);
        }
        this.basePositionsByVolume = basePositionsByVolume;
        this.albums = albums;
        this.photoAlbums = photoAlbums;
        this.allMedia = allMedia;
        this.allPhotos = allPhotos;
        this.allVideos = allVideos;
    }

    private String volumeAt(int global) {
        return volumeTable[volumeIndices[global] & 0xFF];
    }

    private static long computeStableId(String volume, int id) {
        String key = mediaKey(volume, id);
        long hash = 0xcbf29ce484222325L;
        for (int i = 0; i < key.length(); i++) {
            hash ^= key.charAt(i);
            hash *= 0x100000001b3L;
        }
        return hash | Long.MIN_VALUE;
    }

    public static void load(Context context, CancellationSignal signal, Listener listener) {
        final Context appContext = context.getApplicationContext();
        galleryIndexQueue.postRunnable(() -> {
            PagedGalleryIndex index = null;
            try {
                index = build(appContext, signal);
            } catch (Throwable e) {
                if (!signal.isCanceled()) {
                    FileLog.e(e);
                }
            }
            final PagedGalleryIndex result = index;
            AndroidUtilities.runOnUIThread(() -> listener.onIndexReady(result));
        });
    }

    private static PagedGalleryIndex build(Context context, CancellationSignal signal) {
        IntList idList = new IntList();
        LongList dateList = new LongList();
        ArrayList<String> volumeTableList = new ArrayList<>();
        HashMap<String, Integer> volumeToIndex = new HashMap<>();
        ByteList volumeIndexList = new ByteList();
        HashMap<String, SparseIntArray> basePositionsByVolume = new HashMap<>();
        IntList photoPositions = new IntList();
        IntList videoPositions = new IntList();
        SparseArray<Album> bucketAlbums = new SparseArray<>();
        SparseArray<Album> photoBucketAlbums = new SparseArray<>();
        ArrayList<Album> albums = new ArrayList<>();
        ArrayList<Album> photoAlbums = new ArrayList<>();
        IntList allPositions = new IntList();
        Album allMedia = new Album(0, LocaleController.getString(R.string.AllMedia), false, true, allPositions);
        Album allPhotos = new Album(0, LocaleController.getString(R.string.AllPhotos), false, false, photoPositions);
        Album allVideos = new Album(0, LocaleController.getString(R.string.AllVideos), true, false, videoPositions);
        ContentResolver resolver = context.getContentResolver();
        ArrayList<String> projection = new ArrayList<>(Arrays.asList(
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
            projection.add(MediaStore.MediaColumns.VOLUME_NAME);
        }
        String selection = MediaStore.Files.FileColumns.MEDIA_TYPE + " IN (?, ?) AND " +
                MediaStore.Files.FileColumns.DATA + " IS NOT NULL AND " + MediaStore.Files.FileColumns.DATA + " != ''";
        if (Build.VERSION.SDK_INT >= 29) {
            selection += " AND " + MediaStore.MediaColumns.IS_PENDING + " = 0";
        }
        Cursor cursor = null;
        try {
            cursor = resolver.query(MediaStore.Files.getContentUri("external"), projection.toArray(new String[0]), selection,
                    new String[]{String.valueOf(IMAGE), String.valueOf(VIDEO)},
                    "CASE WHEN " + MediaStore.Images.ImageColumns.DATE_TAKEN + " > 0 THEN " + MediaStore.Images.ImageColumns.DATE_TAKEN + " / 1000 ELSE " + MediaStore.Files.FileColumns.DATE_ADDED + " END DESC, " + MediaStore.Files.FileColumns._ID + " DESC",
                    signal);
            if (cursor == null) {
                return null;
            }
            while (!signal.isCanceled() && cursor.moveToNext()) {
                int id = cursor.getInt(0);
                int type = cursor.getInt(1);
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
                long size = cursor.getLong(11);
                int duration = (int) (cursor.getLong(12) / 1000);
                int orientation = cursor.getInt(13);
                String volume = Build.VERSION.SDK_INT >= 29 ? cursor.getString(14) : "external";
                if (TextUtils.isEmpty(volume)) {
                    volume = "external";
                }
                Integer volIdx = volumeToIndex.get(volume);
                if (volIdx == null) {
                    if (volumeTableList.size() < 256) {
                        volIdx = volumeTableList.size();
                        volumeTableList.add(volume);
                        volumeToIndex.put(volume, volIdx);
                    } else {
                        volIdx = 0;
                        volume = volumeTableList.get(0);
                    }
                } else {
                    volume = volumeTableList.get(volIdx);
                }
                int position = idList.size;
                idList.add(id);
                dateList.add(date);
                volumeIndexList.add((byte) volIdx.intValue());
                basePositionsByVolume.computeIfAbsent(volume, ignored -> new SparseIntArray()).put(id, position);
                allPositions.add(position);
                if (type == IMAGE) {
                    photoPositions.add(position);
                } else {
                    videoPositions.add(position);
                }
                if (allMedia.coverPhoto == null || type == IMAGE && allPhotos.coverPhoto == null || type == VIDEO && allVideos.coverPhoto == null) {
                    MediaController.PhotoEntry cover = createPhotoEntry(bucketId, id, date, path, type == VIDEO, orientation, duration, width, height, size, bucketName, volume);
                    if (allMedia.coverPhoto == null) {
                        allMedia.coverPhoto = cover;
                    }
                    if (type == IMAGE && allPhotos.coverPhoto == null) {
                        allPhotos.coverPhoto = cover;
                    }
                    if (type == VIDEO && allVideos.coverPhoto == null) {
                        allVideos.coverPhoto = cover;
                    }
                }
                Album bucket = bucketAlbums.get(bucketId);
                if (bucket == null) {
                    bucket = new Album(bucketId, TextUtils.isEmpty(bucketName) ? "" : bucketName, false, false, new IntList());
                    bucket.coverPhoto = createPhotoEntry(bucketId, id, date, path, type == VIDEO, orientation, duration, width, height, size, bucketName, volume);
                    bucketAlbums.put(bucketId, bucket);
                    albums.add(bucket);
                }
                bucket.positions.add(position);
                if (type == IMAGE) {
                    Album photoBucket = photoBucketAlbums.get(bucketId);
                    if (photoBucket == null) {
                        photoBucket = new Album(bucketId, bucket.name, false, false, new IntList());
                        photoBucket.coverPhoto = createPhotoEntry(bucketId, id, date, path, false, orientation, 0, width, height, size, bucketName, volume);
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
        albums.add(0, allMedia);
        if (photoPositions.size > 0) {
            albums.add(1, allPhotos);
        }
        if (videoPositions.size > 0) {
            albums.add(photoPositions.size > 0 ? 2 : 1, allVideos);
        }
        photoAlbums.add(0, allPhotos);
        return new PagedGalleryIndex(context, ids, dates, volumeTable, volumeIndices, basePositionsByVolume, albums, photoAlbums, allMedia, allPhotos, allVideos);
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
        return stableIds[album.globalPosition(position - recentCount)];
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
        galleryIndexQueue.postRunnable(() -> {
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

    public void close() {
        closed = true;
        cache.clear();
        inFlight.clear();
        deferredPages.clear();
        pageListeners.clear();
        unavailable.clear();
        recentByKey.clear();
        basePositionsByVolume.clear();
    }
}
