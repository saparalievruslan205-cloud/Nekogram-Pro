package org.telegram.messenger;

import android.app.Application;
import android.content.ComponentCallbacks2;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.AbstractCursor;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.util.SparseIntArray;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowContentResolver;
import org.robolectric.util.ReflectionHelpers;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, manifest = Config.NONE, application = Application.class, shadows = {
        org.telegram.ui.Components.MediaPreviewLifecycleTest.ShadowLocaleController.class
})
public class PagedGalleryIndexTest {
    private Context context;

    @Before
    public void setUp() throws Exception {
        context = RuntimeEnvironment.getApplication();
        ApplicationLoader.applicationContext = context;
        ApplicationLoader.applicationHandler = new Handler(Looper.getMainLooper());
        shadowOf((Application) context).grantPermissions(android.Manifest.permission.READ_EXTERNAL_STORAGE);
        field(null, "pendingMediaUris", ArrayList.class).clear();
        field(null, "queryingMediaUris", HashSet.class).clear();
        field(null, "repeatMediaQueries", HashSet.class).clear();
        field(null, "waitingListeners", ArrayList.class).clear();
        field(null, "activeListeners", HashSet.class).clear();
        invoke(null, "unregisterMediaStoreObserver");
        setStatic("sharedIndex", null);
        setStatic("sharedSignal", null);
        setStatic("quickSignal", null);
        setStatic("sharedDirty", false);
        setStatic("needsIncrementalSync", false);
        setStatic("pendingMediaStoreChange", null);
        PagedGalleryIndex.volumeCheckpointReader = null;
        MediaController.allMediaAlbums.clear();
        MediaController.allPhotoAlbums.clear();
        MediaController.allMediaAlbumEntry = null;
        MediaController.allPhotosAlbumEntry = null;
        MediaController.allVideosAlbumEntry = null;
        NotificationCenter center = NotificationCenter.getGlobalInstance();
        field(center, "postponeCallbackList", ArrayList.class).clear();
        setField(center, "animationInProgressCount", 0);
    }

    @Test
    public void reservesSnapshotAndKeepsNotificationArrivingDuringQuery() throws Exception {
        Uri uri = uri(10);
        enqueue(uri);
        assertEquals(Arrays.asList(uri), takePending());
        assertTrue(field(null, "pendingMediaUris", ArrayList.class).isEmpty());

        enqueue(uri);
        assertTrue(takePending().isEmpty());
        assertEquals(Arrays.asList(uri), field(null, "pendingMediaUris", ArrayList.class));
        assertEquals(1, field(null, "repeatMediaQueries", HashSet.class).size());

        invoke(null, "finishMediaQuery", context, uri);
        assertEquals(Arrays.asList(uri), takePending());
        assertTrue(field(null, "repeatMediaQueries", HashSet.class).isEmpty());
    }

    @Test
    public void retainsSpecificUrisWhenAllQuerySlotsAreBusy() throws Exception {
        for (int i = 1; i <= 6; i++) enqueue(uri(i));
        assertEquals(4, takePending().size());
        assertEquals(Arrays.asList(uri(5), uri(6)), field(null, "pendingMediaUris", ArrayList.class));
        invoke(null, "finishMediaQuery", context, uri(1));
        assertEquals(Arrays.asList(uri(5)), takePending());
        assertEquals(Arrays.asList(uri(6)), field(null, "pendingMediaUris", ArrayList.class));
    }

    @Test
    public void doesNotLoseInFlightUriWhenPendingQueueIsFull() throws Exception {
        Uri active = uri(10);
        enqueue(active);
        takePending();
        for (int i = 100; i < 132; i++) enqueue(uri(i));
        enqueue(active);
        assertTrue(field(null, "pendingMediaUris", ArrayList.class).contains(active));
    }

    @Test
    public void concurrentNotificationsSurviveSnapshotAndCompletion() throws Exception {
        Uri uri = uri(10);
        enqueue(uri);
        takePending();
        AtomicReference<Throwable> error = new AtomicReference<>();
        CountDownLatch start = new CountDownLatch(1);
        Thread observer = new Thread(() -> {
            try {
                start.await();
                for (int i = 0; i < 1000; i++) {
                    PagedGalleryIndex.onGalleryChanged(context, uri);
                }
            } catch (Throwable e) {
                error.set(e);
            }
        });
        observer.start();
        start.countDown();
        for (int i = 0; i < 100; i++) takePending();
        observer.join(5000);
        assertFalse(observer.isAlive());
        assertNull(error.get());
        invoke(null, "finishMediaQuery", context, uri);
        assertEquals(Arrays.asList(uri), takePending());
    }

    @Test
    public void removesBaseRowWithoutShiftingOtherRowsOrStableIds() throws Exception {
        MediaController.PhotoEntry first = entry(30, false);
        MediaController.PhotoEntry removed = entry(20, false);
        MediaController.PhotoEntry last = entry(10, true);
        PagedGalleryIndex index = index(first, removed, last);
        long stable = index.getStableId(index.getAllMedia(), 2);
        assertTrue((Boolean) invoke(index, "removeMediaEntry", "external_primary", 20));
        assertEquals(2, index.getAllMedia().size());
        assertEquals(30, index.getId(index.getAllMedia(), 0));
        assertEquals(10, index.getId(index.getAllMedia(), 1));
        assertEquals(stable, index.getStableId(index.getAllMedia(), 1));
        assertEquals(1, index.findPosition(index.getAllMedia(), last));
        assertEquals(-1, index.findPosition(index.getAllMedia(), removed));
        assertFalse(field(index, "cache", LinkedHashMap.class).containsKey(1));
        assertEquals(1, index.getAllPhotos().size());
        assertEquals(1, index.getAllVideos().size());
        assertSame(last, index.getCachedPhoto(index.getAllMedia(), 1));
    }

    @Test
    public void removesIndexedRowEvenWhenItsPhotoEntryIsNotCached() throws Exception {
        PagedGalleryIndex index = index(entry(10, false));
        field(index, "cache", LinkedHashMap.class).clear();
        assertTrue((Boolean) invoke(index, "removeMediaEntry", "external_primary", 10));
        assertEquals(0, index.getAllMedia().size());
        assertEquals(1, index.getAlbums().size());
        assertEquals(1, index.getPhotoAlbums().size());
        assertNull(index.getAllMedia().coverPhoto);
    }

    @Test
    public void removesRecentInsertionFromAllAlbumsAndCanReinsertIt() throws Exception {
        PagedGalleryIndex index = index();
        MediaController.PhotoEntry photo = entry(10, false);
        assertTrue((Boolean) invoke(index, "applyMediaEntry", photo));
        assertTrue((Boolean) invoke(index, "removeMediaEntry", "external_primary", 10));
        assertEquals(0, index.getAllMedia().size());
        assertEquals(0, index.getAllPhotos().size());
        assertTrue(field(index, "recentByKey", HashMap.class).isEmpty());
        assertEquals(1, index.getAlbums().size());
        assertTrue((Boolean) invoke(index, "applyMediaEntry", photo));
        assertEquals(1, index.getAllMedia().size());
        assertEquals(0, index.findPosition(index.getAllMedia(), photo));
        assertTrue(index.getAlbums().contains(index.getAllPhotos()));
    }

    @Test
    public void updatesCoversAndPrunesOnlyEmptyAlbums() throws Exception {
        MediaController.PhotoEntry first = entry(20, false);
        MediaController.PhotoEntry next = entry(10, false);
        PagedGalleryIndex index = index(first, next);
        invoke(index, "removeMediaEntry", "external", 20);
        assertSame(next, index.getAllMedia().coverPhoto);
        assertSame(next, index.getAllPhotos().coverPhoto);
        assertSame(next, index.findAlbum(7, false).coverPhoto);
        assertSame(next, index.findPhotoAlbum(7).coverPhoto);
        invoke(index, "removeMediaEntry", "external", 10);
        assertEquals(Arrays.asList(index.getAllMedia()), index.getAlbums());
        assertEquals(Arrays.asList(index.getAllPhotos()), index.getPhotoAlbums());
    }

    @Test
    public void deletionHonorsVolumeAndAggregateExternalAlias() throws Exception {
        MediaController.PhotoEntry primary = entry(10, false);
        MediaController.PhotoEntry sd = entry(10, false);
        sd.mediaStoreUri = Uri.parse("content://media/abcd-1234/images/media/10");
        PagedGalleryIndex index = index(primary, sd);
        assertTrue((Boolean) invoke(index, "removeMediaEntry", "external_primary", 10));
        assertEquals(1, index.getAllMedia().size());
        assertSame(sd, index.getCachedPhoto(index.getAllMedia(), 0));
        assertFalse(PagedGalleryIndex.matchesMediaEntry("external_primary", 10, sd));
        assertTrue((Boolean) invoke(index, "removeMediaEntry", "external", 10));
        assertEquals(0, index.getAllMedia().size());
    }

    @Test
    public void successfulEmptyQueryDeletesKnownRowAndNotifiesSynchronously() throws Exception {
        PagedGalleryIndex index = index(entry(10, false));
        setStatic("sharedIndex", index);
        NotificationCenter center = NotificationCenter.getGlobalInstance();
        AtomicReference<Object[]> deleted = new AtomicReference<>();
        center.addObserver((id, account, args) -> deleted.set(args), NotificationCenter.pagedGalleryItemDeleted);
        // Both mechanisms normally delay notifications. Deletion must bypass both.
        field(center, "postponeCallbackList", ArrayList.class).add((NotificationCenter.PostponeNotificationCallback) (id, account, args) -> true);
        setField(center, "animationInProgressCount", 1);
        assertTrue((Boolean) invoke(null, "reconcileMissingMedia", "external", 10, queryResult(true)));
        assertEquals(0, index.getAllMedia().size());
        assertArrayEquals(new Object[]{"external", 10}, deleted.get());
    }

    @Test
    public void emptyQueryForUnknownRowIsStillEligibleForRetry() throws Exception {
        PagedGalleryIndex index = index(entry(10, false));
        setStatic("sharedIndex", index);
        assertFalse((Boolean) invoke(null, "reconcileMissingMedia", "external", 99, queryResult(true)));
        assertEquals(1, index.getAllMedia().size());
    }

    @Test
    public void knownDeletedRowFinishesAfterOneProviderQueryWithoutRetry() throws Exception {
        PagedGalleryIndex index = index(entry(10, false));
        setStatic("sharedIndex", index);
        TestProvider provider = new TestProvider();
        provider.returnEmpty = true;
        ShadowContentResolver.registerProviderInternal("media", provider);
        enqueue(uri(10));
        invoke(null, "processDeferredMediaChanges", context);
        drainProviderQueue();
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(4));
        drainProviderQueue();
        assertEquals(1, provider.queries.get());
        assertEquals(0, index.getAllMedia().size());
        assertTrue(field(null, "queryingMediaUris", HashSet.class).isEmpty());
    }

    @Test
    public void notYetPublishedRowGetsAllBoundedRetries() throws Exception {
        PagedGalleryIndex index = index(entry(10, false));
        setStatic("sharedIndex", index);
        TestProvider provider = new TestProvider();
        provider.returnEmpty = true;
        ShadowContentResolver.registerProviderInternal("media", provider);
        enqueue(uri(99));
        invoke(null, "processDeferredMediaChanges", context);
        finishRetries();
        assertEquals(4, provider.queries.get());
        assertEquals(1, index.getAllMedia().size());
        assertTrue(field(null, "queryingMediaUris", HashSet.class).isEmpty());
    }

    @Test
    public void notificationDuringFinalRetryStartsAnotherQueryAndFindsPublishedRow() throws Exception {
        PagedGalleryIndex index = index();
        setStatic("sharedIndex", index);
        TestProvider provider = new TestProvider();
        provider.publishAfterQueries = 4;
        provider.onFinalEmptyQuery = () -> PagedGalleryIndex.onGalleryChanged(context, uri(99));
        ShadowContentResolver.registerProviderInternal("media", provider);
        enqueue(uri(99));
        invoke(null, "processDeferredMediaChanges", context);
        finishRetries();
        drainProviderQueue();
        assertEquals(5, provider.queries.get());
        assertEquals(1, index.getAllMedia().size());
        assertEquals(99, index.getId(index.getAllMedia(), 0));
        assertTrue(field(null, "queryingMediaUris", HashSet.class).isEmpty());
        assertTrue(field(null, "pendingMediaUris", ArrayList.class).isEmpty());
    }

    @Test
    public void providerFailureNeverDeletesKnownRowEvenAfterRetries() throws Exception {
        PagedGalleryIndex index = index(entry(10, false));
        setStatic("sharedIndex", index);
        TestProvider provider = new TestProvider();
        provider.failQuery = true;
        ShadowContentResolver.registerProviderInternal("media", provider);
        enqueue(uri(10));
        invoke(null, "processDeferredMediaChanges", context);
        finishRetries();
        assertEquals(4, provider.queries.get());
        assertEquals(1, index.getAllMedia().size());
        assertTrue(field(null, "queryingMediaUris", HashSet.class).isEmpty());
    }

    private void finishRetries() throws Exception {
        for (int attempt = 0; attempt <= 3; attempt++) {
            drainProviderQueue();
            if (attempt < 3) shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1100));
        }
    }

    private void drainProviderQueue() throws Exception {
        CountDownLatch finished = new CountDownLatch(1);
        Utilities.globalQueue.postRunnable(finished::countDown);
        assertTrue("Provider queue did not finish", finished.await(5, TimeUnit.SECONDS));
        shadowOf(Looper.getMainLooper()).idle();
    }

    @Test
    public void nullCursorFailureAndCollectionQueryDoNotDeleteKnownRows() throws Exception {
        PagedGalleryIndex index = index(entry(10, false));
        setStatic("sharedIndex", index);
        assertFalse((Boolean) invoke(null, "reconcileMissingMedia", "external", 10, null));
        assertFalse((Boolean) invoke(null, "reconcileMissingMedia", "external", 10, queryResult(false)));
        assertFalse((Boolean) invoke(null, "reconcileMissingMedia", "external", -1, queryResult(true)));
        assertEquals(1, index.getAllMedia().size());
    }

    @Test
    public void distinguishesZeroRowsFromNullCursorAndFilteredRows() throws Exception {
        TestProvider provider = new TestProvider();
        ShadowContentResolver.registerProviderInternal("media", provider);
        provider.cursor = new MatrixCursor(new String[15]);
        assertTrue(field(invoke(null, "queryMediaEntries", context, "external", 10), "emptyCursor", Boolean.class));
        provider.cursor = null;
        assertFalse(field(invoke(null, "queryMediaEntries", context, "external", 10), "emptyCursor", Boolean.class));
        provider.cursor = new MatrixCursor(new String[15]);
        provider.cursor.addRow(new Object[]{10, 1, 7, "Camera", 1, 0, 1, "", "image/jpeg", 1, 1, 1, 0, 0, "external_primary"});
        Object result = invoke(null, "queryMediaEntries", context, "external", 10);
        assertFalse(field(result, "emptyCursor", Boolean.class));
        assertTrue(field(result, "entries", ArrayList.class).isEmpty());
    }

    @Test
    public void removesLegacyAlbumRowAndCoverTogether() throws Exception {
        MediaController.PhotoEntry removed = entry(20, false);
        removed.mediaStoreUri = null; // Entries produced by the legacy full scanner.
        MediaController.PhotoEntry next = entry(10, false);
        MediaController.AlbumEntry all = new MediaController.AlbumEntry(0, "All", removed);
        MediaController.AlbumEntry bucket = new MediaController.AlbumEntry(7, "Camera", removed);
        for (MediaController.AlbumEntry album : Arrays.asList(all, bucket)) {
            album.addPhoto(removed);
            album.addPhoto(next);
        }
        MediaController.allMediaAlbumEntry = all;
        MediaController.allMediaAlbums.addAll(Arrays.asList(all, bucket));
        MediaController.removeGalleryEntry("external", 20);
        assertEquals(Arrays.asList(next), all.photos);
        assertNull(all.photosByIds.get(20));
        assertSame(next, all.coverPhoto);
        MediaController.removeGalleryEntry("external", 10);
        assertEquals(Arrays.asList(all), MediaController.allMediaAlbums);
        assertNull(all.coverPhoto);
    }

    @Test
    public void inFlightPageCannotResurrectDeletedAndReinsertedBaseRow() throws Exception {
        MediaController.PhotoEntry first = entry(20, false);
        MediaController.PhotoEntry removed = entry(10, false);
        PagedGalleryIndex index = index(first, removed);
        field(index, "cache", LinkedHashMap.class).remove(1);
        TestProvider provider = new TestProvider();
        provider.entered = new CountDownLatch(1);
        provider.release = new CountDownLatch(1);
        provider.cursor = new MatrixCursor(new String[]{"_id", "media_type", "bucket_id", "_data", "date_added", "datetaken", "orientation", "duration", "width", "height", "_size", "bucket_display_name", "volume_name"});
        provider.cursor.addRow(new Object[]{20, 1, 7, "/media/20", 20, 0, 0, 0, 1, 1, 10, "Camera", "external_primary"});
        provider.cursor.addRow(new Object[]{10, 1, 7, "/media/10", 10, 0, 0, 0, 1, 1, 10, "Camera", "external_primary"});
        ShadowContentResolver.registerProviderInternal("media", provider);
        CountDownLatch completed = new CountDownLatch(1);
        index.getPhoto(index.getAllMedia(), 1, new PagedGalleryIndex.Listener() {
            @Override public void onIndexReady(PagedGalleryIndex ready) { }
            @Override public void onPageReady() { completed.countDown(); }
        });
        try {
            assertTrue(provider.entered.await(5, TimeUnit.SECONDS));
            assertTrue((Boolean) invoke(index, "removeMediaEntry", "external", 10));
            removed.dateTaken = 30;
            assertTrue((Boolean) invoke(index, "applyMediaEntry", removed));
        } finally {
            provider.release.countDown();
        }
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (completed.getCount() > 0 && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle();
            Thread.sleep(10);
        }
        assertEquals(0, completed.getCount());
        assertFalse(field(index, "cache", LinkedHashMap.class).containsKey(1));
        assertEquals(2, index.getAllMedia().size());
        assertSame(removed, index.getCachedPhoto(index.getAllMedia(), 0));
    }

    @Test
    public void legacyObserversSkipFullReloadWhenPagedIndexIsActive() throws Exception {
        setStatic("sharedIndex", index());
        // Register the real paged observer without starting an index scan.
        invoke(null, "registerMediaStoreObserver", context);
        shadowOf(Looper.getMainLooper()).idle();
        for (String name : Arrays.asList("GalleryObserverInternal", "GalleryObserverExternal")) {
            Constructor<?> constructor = Class.forName(MediaController.class.getName() + "$" + name).getDeclaredConstructor();
            constructor.setAccessible(true);
            ((android.database.ContentObserver) constructor.newInstance()).onChange(false);
        }
        shadowOf(Looper.getMainLooper()).idle();
        assertNull(field(MediaController.class, "refreshGalleryRunnable", Object.class));
        assertFalse(field(MediaController.class, "galleryLoadInProgress", Boolean.class));
    }

    @Test
    public void failedPageQueryDoesNotPoisonUnavailableAndCanRetry() throws Exception {
        MediaController.PhotoEntry first = entry(10, false);
        PagedGalleryIndex index = index(first);
        field(index, "cache", LinkedHashMap.class).clear();
        TestProvider provider = new TestProvider();
        provider.failQuery = true;
        ShadowContentResolver.registerProviderInternal("media", provider);

        CountDownLatch failedAttempt = new CountDownLatch(1);
        assertNull(index.getPhoto(index.getAllMedia(), 0, new PagedGalleryIndex.Listener() {
            @Override public void onIndexReady(PagedGalleryIndex ready) { }
            @Override public void onPageReady() { failedAttempt.countDown(); }
        }));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (failedAttempt.getCount() > 0 && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle();
            Thread.sleep(10);
        }
        assertEquals(0, failedAttempt.getCount());
        assertTrue(field(index, "unavailable", HashSet.class).isEmpty());

        provider.failQuery = false;
        provider.cursor = new MatrixCursor(new String[]{"_id", "media_type", "bucket_id", "_data", "date_added", "datetaken", "orientation", "duration", "width", "height", "_size", "bucket_display_name", "volume_name"});
        provider.cursor.addRow(new Object[]{10, 1, 7, "/media/10", 10, 0, 0, 0, 1, 1, 10, "Camera", "external_primary"});
        CountDownLatch retryAttempt = new CountDownLatch(1);
        assertNull(index.getPhoto(index.getAllMedia(), 0, new PagedGalleryIndex.Listener() {
            @Override public void onIndexReady(PagedGalleryIndex ready) { }
            @Override public void onPageReady() { retryAttempt.countDown(); }
        }));
        deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (retryAttempt.getCount() > 0 && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle();
            Thread.sleep(10);
        }
        assertEquals(0, retryAttempt.getCount());
        assertNotNull(index.getCachedPhoto(index.getAllMedia(), 0));
    }

    @Test
    public void deferredPageRequestDrainsAutomaticallyWhenInFlightSlotFrees() throws Exception {
        MediaController.PhotoEntry[] entries = new MediaController.PhotoEntry[320];
        for (int i = 0; i < entries.length; i++) {
            entries[i] = entry(1000 - i, i % 3 == 0);
        }
        PagedGalleryIndex index = index(entries);
        field(index, "cache", LinkedHashMap.class).clear();
        TestProvider provider = new TestProvider();
        provider.entered = new CountDownLatch(1);
        provider.release = new CountDownLatch(1);
        provider.cursor = new MatrixCursor(new String[]{"_id", "media_type", "bucket_id", "_data", "date_added", "datetaken", "orientation", "duration", "width", "height", "_size", "bucket_display_name", "volume_name"});
        ShadowContentResolver.registerProviderInternal("media", provider);

        for (int page = 0; page < 4; page++) {
            index.getPhoto(index.getAllMedia(), page * 64, null);
        }
        assertTrue(provider.entered.await(5, TimeUnit.SECONDS));

        CountDownLatch fifthPageReady = new CountDownLatch(1);
        index.getPhoto(index.getAllMedia(), 4 * 64, new PagedGalleryIndex.Listener() {
            @Override public void onIndexReady(PagedGalleryIndex ready) { }
            @Override public void onPageReady() { fifthPageReady.countDown(); }
        });
        assertEquals(1, field(index, "deferredPages", LinkedHashMap.class).size());

        provider.entered = null;
        provider.release.countDown();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (fifthPageReady.getCount() > 0 && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle();
            Thread.sleep(10);
        }
        assertEquals(0, fifthPageReady.getCount());
        assertEquals(5, provider.queries.get());
        assertTrue(field(index, "deferredPages", LinkedHashMap.class).isEmpty());
    }

    @Test
    public void filtersNonVisualMediaUris() {
        assertTrue(PagedGalleryIndex.isVisualMediaUri(null));
        assertTrue(PagedGalleryIndex.isVisualMediaUri(Uri.parse("content://media/external/images/media/10")));
        assertTrue(PagedGalleryIndex.isVisualMediaUri(Uri.parse("content://media/external_primary/video/media/20")));
        assertFalse(PagedGalleryIndex.isVisualMediaUri(Uri.parse("content://media/external/audio/media/30")));
        assertFalse(PagedGalleryIndex.isVisualMediaUri(Uri.parse("content://media/external/downloads/40")));
        assertFalse(PagedGalleryIndex.isVisualMediaUri(Uri.parse("content://media/external/file/50")));
        assertFalse(PagedGalleryIndex.isVisualMediaUri(Uri.parse("content://media/external")));
        assertFalse(PagedGalleryIndex.isVisualMediaUri(Uri.parse("content://other.authority/external/images/media/10")));
    }

    @Test
    public void closingAndReopeningWithoutChangesReusesSharedIndexWithoutRebuild() throws Exception {
        PagedGalleryIndex existing = index(entry(10, false));
        setStatic("sharedIndex", existing);
        TestProvider provider = new TestProvider();
        ShadowContentResolver.registerProviderInternal("media", provider);

        AtomicReference<PagedGalleryIndex> firstReceived = new AtomicReference<>();
        PagedGalleryIndex.Listener listener1 = new PagedGalleryIndex.Listener() {
            @Override public void onIndexReady(PagedGalleryIndex index) { firstReceived.set(index); }
            @Override public void onPageReady() { }
        };
        assertNull(field(null, "mediaStoreObserver", Object.class));
        PagedGalleryIndex.requestShared(context, listener1);
        assertSame(existing, firstReceived.get());
        assertNotNull(field(null, "mediaStoreObserver", Object.class));
        assertTrue(PagedGalleryIndex.isSharedIndexActive());

        // Closing the picker keeps the lightweight visual observer and clean sharedIndex.
        PagedGalleryIndex.removeSharedListener(listener1);
        assertNotNull(field(null, "mediaStoreObserver", Object.class));
        assertTrue(PagedGalleryIndex.isSharedIndexActive());
        assertFalse(field(null, "sharedDirty", Boolean.class));

        // Reopening without changes delivers the exact same sharedIndex with zero MediaStore queries.
        AtomicReference<PagedGalleryIndex> secondReceived = new AtomicReference<>();
        PagedGalleryIndex.Listener listener2 = new PagedGalleryIndex.Listener() {
            @Override public void onIndexReady(PagedGalleryIndex index) { secondReceived.set(index); }
            @Override public void onPageReady() { }
        };
        PagedGalleryIndex.requestShared(context, listener2);
        assertSame(existing, secondReceived.get());
        assertNull(field(null, "sharedSignal", Object.class));
        assertNull(field(null, "quickSignal", Object.class));
        assertEquals(0, provider.queries.get());
        PagedGalleryIndex.removeSharedListener(listener2);
    }

    @Test
    public void pageRequestDoesNotWaitForBlockedIndexBuildQueue() throws Exception {
        MediaController.PhotoEntry first = entry(10, false);
        PagedGalleryIndex existing = index(first);
        field(existing, "cache", LinkedHashMap.class).clear();

        TestProvider provider = new TestProvider();
        provider.cursor = new MatrixCursor(new String[]{"_id", "media_type", "bucket_id", "_data", "date_added", "datetaken", "orientation", "duration", "width", "height", "_size", "bucket_display_name", "volume_name"});
        provider.cursor.addRow(new Object[]{10, 1, 7, "/media/10", 10, 0, 0, 0, 1, 1, 10, "Camera", "external_primary"});
        ShadowContentResolver.registerProviderInternal("media", provider);

        DispatchQueue buildQueue = field(null, "indexBuildQueue", DispatchQueue.class);
        CountDownLatch buildStarted = new CountDownLatch(1);
        CountDownLatch releaseBuild = new CountDownLatch(1);
        buildQueue.postRunnable(() -> {
            buildStarted.countDown();
            try {
                releaseBuild.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        assertTrue("indexBuildQueue did not start blocking task", buildStarted.await(5, TimeUnit.SECONDS));

        try {
            CountDownLatch pageReady = new CountDownLatch(1);
            assertNull(existing.getPhoto(existing.getAllMedia(), 0, new PagedGalleryIndex.Listener() {
                @Override public void onIndexReady(PagedGalleryIndex index) { }
                @Override public void onPageReady() { pageReady.countDown(); }
            }));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (pageReady.getCount() > 0 && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle();
                Thread.sleep(10);
            }
            assertEquals("Page request must finish while indexBuildQueue is blocked", 0, pageReady.getCount());
            assertNotNull(existing.getCachedPhoto(existing.getAllMedia(), 0));
        } finally {
            releaseBuild.countDown();
        }
    }

    @Test
    public void legacyGalleryLoaderIsBoundedAndSkippedByCheckGalleryWhenPagedActive() throws Exception {
        assertEquals(1000, MediaController.INITIAL_GALLERY_ENTRIES_PER_TYPE);
        assertEquals(5000, MediaController.MAX_GALLERY_ENTRIES_PER_TYPE);

        // Verify updateGalleryEntry trims legacy albums to MAX_GALLERY_ENTRIES_PER_TYPE (*2 for allMedia).
        MediaController.AlbumEntry allMedia = new MediaController.AlbumEntry(0, "All Media", null);
        MediaController.AlbumEntry allPhotos = new MediaController.AlbumEntry(0, "All Photos", null);
        for (int i = 1; i <= MediaController.MAX_GALLERY_ENTRIES_PER_TYPE + 50; i++) {
            MediaController.PhotoEntry e = entry(i, false);
            allMedia.addPhoto(e);
            allPhotos.addPhoto(e);
        }
        MediaController.allMediaAlbumEntry = allMedia;
        MediaController.allPhotosAlbumEntry = allPhotos;
        MediaController.allMediaAlbums.add(allMedia);
        MediaController.allPhotoAlbums.add(allPhotos);

        MediaController.updateGalleryEntry(entry(99999, false));
        assertTrue(MediaController.allPhotosAlbumEntry.photos.size() <= MediaController.MAX_GALLERY_ENTRIES_PER_TYPE);
        assertTrue(MediaController.allMediaAlbumEntry.photos.size() <= MediaController.MAX_GALLERY_ENTRIES_PER_TYPE * 2);

        // Verify checkGallery skips legacy MediaStore scan when paged index is active.
        PagedGalleryIndex existing = index(entry(10, false));
        setStatic("sharedIndex", existing);
        invoke(null, "registerMediaStoreObserver", context);
        TestProvider provider = new TestProvider();
        ShadowContentResolver.registerProviderInternal("media", provider);

        MediaController.checkGallery();
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3));
        drainProviderQueue();
        assertEquals(0, provider.queries.get());
        assertTrue(field(null, "needsIncrementalSync", Boolean.class));
    }

    @Test
    public void stableIdWithoutAllocationMatchesLegacyFnvHashAndMatchesRecentEntries() throws Exception {
        MediaController.PhotoEntry e1 = entry(123456, false);
        MediaController.PhotoEntry e2 = entry(0, true);
        MediaController.PhotoEntry e3 = entry(Integer.MAX_VALUE, false);
        PagedGalleryIndex idx = index(e1, e2, e3);
        int[] testIds = {123456, 0, Integer.MAX_VALUE, -1, Integer.MIN_VALUE};
        for (int id : testIds) {
            String key = "external_primary\u0000" + id;
            long expected = 0xcbf29ce484222325L;
            for (int i = 0; i < key.length(); i++) {
                expected ^= key.charAt(i);
                expected *= 0x100000001b3L;
            }
            expected |= Long.MIN_VALUE;
            assertEquals(expected, PagedGalleryIndex.computeStableId("external_primary", id));
        }
        assertEquals(PagedGalleryIndex.computeStableId("external_primary", 123456), idx.getStableId(idx.getAllMedia(), 0));
        assertEquals(PagedGalleryIndex.computeStableId("external_primary", 0), idx.getStableId(idx.getAllMedia(), 1));
        assertEquals(PagedGalleryIndex.computeStableId("external_primary", Integer.MAX_VALUE), idx.getStableId(idx.getAllMedia(), 2));
    }

    @Test
    public void buildSortsUnsortedRowsInJavaFetchesAlbumCoversAndAdoptsCache() throws Exception {
        TestProvider provider = new TestProvider();
        provider.syntheticRowCount = 500;
        provider.syntheticUnsorted = true;
        ShadowContentResolver.registerProviderInternal("media", provider);

        PagedGalleryIndex quick = (PagedGalleryIndex) invoke(null, "buildQuick", context, new CancellationSignal(), 50);
        assertNotNull(quick);
        assertTrue(quick.isPartial());
        assertEquals(50, quick.getAllMedia().size());
        assertNotNull(quick.getCachedPhoto(quick.getAllMedia(), 0));

        PagedGalleryIndex full = (PagedGalleryIndex) invoke(null, "build", context, new CancellationSignal());
        assertNotNull(full);
        assertFalse(full.isPartial());
        assertEquals(500, full.getAllMedia().size());
        assertEquals(500, full.getId(full.getAllMedia(), 0));
        assertEquals(1, full.getId(full.getAllMedia(), 499));
        assertNotNull(full.getAllMedia().coverPhoto);
        assertNotNull(full.findAlbum(100, false).coverPhoto);
        assertEquals("Album_100", full.findAlbum(100, false).name);

        // Story album descriptors must never allocate one PhotoEntry per row or query each bucket.
        int queriesBeforeAlbums = provider.queries.get();
        GalleryAlbums story = new GalleryAlbums();
        story.update(full, false);
        assertSame(full, story.index());
        assertSame(full.getAllMedia(), story.album(story.allMedia));
        assertEquals(500, story.album(story.allMedia).size());
        for (MediaController.AlbumEntry album : story.mediaAlbums) {
            assertTrue(album.photos.isEmpty());
        }
        story.update(full, true);
        assertSame(full.getAllPhotos(), story.album(story.allMedia));
        assertEquals(queriesBeforeAlbums, provider.queries.get());

        // Cache adoption transfers preloaded quick entries into the full index.
        MediaController.PhotoEntry cachedFromQuick = quick.getCachedPhoto(quick.getAllMedia(), 25);
        assertNotNull(cachedFromQuick);
        full.adoptCachedEntries(quick);
        assertSame(cachedFromQuick, full.getCachedPhoto(full.getAllMedia(), 25));
    }

    @Test
    public void revokedPermissionClearsSharedIndexAndUnregistersObserver() throws Exception {
        PagedGalleryIndex existing = index(entry(10, false));
        setStatic("sharedIndex", existing);
        invoke(null, "registerMediaStoreObserver", context);
        shadowOf((Application) context).denyPermissions(android.Manifest.permission.READ_EXTERNAL_STORAGE);

        AtomicReference<PagedGalleryIndex> received = new AtomicReference<>(existing);
        PagedGalleryIndex.requestShared(context, new PagedGalleryIndex.Listener() {
            @Override public void onIndexReady(PagedGalleryIndex index) { received.set(index); }
            @Override public void onPageReady() { }
        });

        assertNull(received.get());
        assertNull(field(null, "sharedIndex", Object.class));
        assertNull(field(null, "mediaStoreObserver", Object.class));
        assertTrue(field(existing, "closed", Boolean.class));
    }

    @Test
    public void pendingRowIsNotDeletedByReconcileMissingMedia() throws Exception {
        PagedGalleryIndex index = index(entry(10, false));
        setStatic("sharedIndex", index);
        TestProvider provider = new TestProvider();
        provider.cursor = new MatrixCursor(new String[16]);
        provider.cursor.addRow(new Object[]{10, 1, 7, "Camera", 1, 0, 1, "/media/10", "image/jpeg", 1, 1, 1, 0, 0, "external_primary", 1});
        ShadowContentResolver.registerProviderInternal("media", provider);

        Object result = invoke(null, "queryMediaEntries", context, "external_primary", 10);
        assertFalse(field(result, "emptyCursor", Boolean.class));
        assertTrue(field(result, "entries", ArrayList.class).isEmpty());
        assertFalse((Boolean) invoke(null, "reconcileMissingMedia", "external_primary", 10, result));
        assertEquals(1, index.getAllMedia().size());
    }

    @Test
    public void buildPageSelectionUsesInClauseGroupedByVolume() {
        int[] ids = {10, 20, 30};
        String[] volumeTable = {"external_primary", "abcd-1234"};
        byte[] volumeIndices = {0, 0, 1};
        int[] positions = {0, 1, 2};

        ArrayList<String> argsNoVol = new ArrayList<>();
        String sqlNoVol = PagedGalleryIndex.buildPageSelection(ids, volumeTable, volumeIndices, positions, false, argsNoVol);
        assertEquals("_id IN (?,?,?)", sqlNoVol);
        assertEquals(Arrays.asList("10", "20", "30"), argsNoVol);

        ArrayList<String> argsWithVol = new ArrayList<>();
        String sqlWithVol = PagedGalleryIndex.buildPageSelection(ids, volumeTable, volumeIndices, positions, true, argsWithVol);
        assertEquals("(_id IN (?,?) AND volume_name = ?) OR (_id IN (?) AND volume_name = ?)", sqlWithVol);
        assertEquals(Arrays.asList("10", "20", "external_primary", "30", "abcd-1234"), argsWithVol);
    }

    @Test
    public void buildIndex350kDescendingIdsBenchmark() throws Exception {
        final int totalRows = 350_000;
        TestProvider provider = new TestProvider();
        provider.syntheticRowCount = totalRows;
        ShadowContentResolver.registerProviderInternal("media", provider);

        CancellationSignal signal = new CancellationSignal();
        long startNs = System.nanoTime();
        PagedGalleryIndex built = (PagedGalleryIndex) invoke(null, "build", context, signal);
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs);
        System.out.println("GALLERY_BENCHMARK_350K_MS=" + elapsedMs);

        assertNotNull(built);
        assertEquals(totalRows, built.getAllMedia().size());
        assertEquals(totalRows, built.getId(built.getAllMedia(), 0));
        assertEquals(1, built.getId(built.getAllMedia(), totalRows - 1));
        assertNotNull(built.getAllMedia().coverPhoto);
        assertEquals("Album_100", built.findAlbum(100, false).name);
        assertTrue("350k index build should complete without O(n^2) blowup (took " + elapsedMs + "ms)", elapsedMs < 5000);

        provider.syntheticUnsorted = true;
        long unsortedStartNs = System.nanoTime();
        PagedGalleryIndex unsortedBuilt = (PagedGalleryIndex) invoke(null, "build", context, new CancellationSignal());
        long unsortedElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - unsortedStartNs);
        System.out.println("GALLERY_BENCHMARK_350K_UNSORTED_MS=" + unsortedElapsedMs);
        assertNotNull(unsortedBuilt);
        assertEquals(totalRows, unsortedBuilt.getAllMedia().size());
        assertEquals(totalRows, unsortedBuilt.getId(unsortedBuilt.getAllMedia(), 0));
        assertEquals(1, unsortedBuilt.getId(unsortedBuilt.getAllMedia(), totalRows - 1));
        assertTrue("350k unsorted Java-sorted build should stay fast (took " + unsortedElapsedMs + "ms)", unsortedElapsedMs < 5000);
    }

    @Test
    public void coldRequestSharedDeliversQuickPreviewBeforeFullBuildCompletes() throws Exception {
        TestProvider provider = new TestProvider();
        provider.syntheticRowCount = 500;
        provider.blockFullBuildEntered = new CountDownLatch(1);
        provider.blockFullBuildRelease = new CountDownLatch(1);
        ShadowContentResolver.registerProviderInternal("media", provider);

        ArrayList<PagedGalleryIndex> received = new ArrayList<>();
        CountDownLatch quickReady = new CountDownLatch(1);
        CountDownLatch fullReady = new CountDownLatch(1);
        AtomicReference<Object[]> indexDidLoadArgs = new AtomicReference<>();
        NotificationCenter.NotificationCenterDelegate indexLoadedObserver = (id, account, args) -> indexDidLoadArgs.set(args);
        NotificationCenter.getGlobalInstance().addObserver(indexLoadedObserver, NotificationCenter.pagedGalleryIndexDidLoad);
        PagedGalleryIndex.Listener listener = new PagedGalleryIndex.Listener() {
            @Override
            public void onIndexReady(PagedGalleryIndex index) {
                if (index == null) return;
                received.add(index);
                if (index.isPartial()) {
                    quickReady.countDown();
                } else {
                    fullReady.countDown();
                }
            }

            @Override
            public void onPageReady() {
            }
        };

        PagedGalleryIndex.requestShared(context, listener);
        try {
            assertTrue("Full build should start in background", provider.blockFullBuildEntered.await(5, TimeUnit.SECONDS));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (quickReady.getCount() > 0 && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle();
                Thread.sleep(10);
            }
            assertEquals("Quick preview must arrive while full build is still blocked", 0, quickReady.getCount());
            PagedGalleryIndex quick = received.get(0);
            assertTrue(quick.isPartial());
            assertEquals(300, quick.getAllMedia().size());
            MediaController.PhotoEntry quickEntry = quick.getCachedPhoto(quick.getAllMedia(), 10);
            assertNotNull(quickEntry);

            provider.blockFullBuildRelease.countDown();
            deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (fullReady.getCount() > 0 && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle();
                Thread.sleep(10);
            }
            assertEquals("Full index must arrive after unblocking", 0, fullReady.getCount());
            assertEquals("Listener must receive partial once and full once", 2, received.size());
            PagedGalleryIndex full = received.get(1);
            assertFalse(full.isPartial());
            assertEquals(500, full.getAllMedia().size());
            assertSame("Full index must adopt cached entries from quick preview", quickEntry, full.getCachedPhoto(full.getAllMedia(), 10));

            Object[] notified = indexDidLoadArgs.get();
            assertNotNull("pagedGalleryIndexDidLoad must be posted when upgrading from quick index", notified);
            assertTrue(notified.length > 0);
            assertSame(full, notified[0]);
            assertFalse("Screen already showing full index must skip redundant reload",
                    org.telegram.ui.Components.ChatAttachAlertPhotoLayout.shouldReloadOnIndexDidLoad(notified, full));
            assertTrue("Screen showing an older index must still reload",
                    org.telegram.ui.Components.ChatAttachAlertPhotoLayout.shouldReloadOnIndexDidLoad(notified, quick));
            assertFalse(org.telegram.ui.Components.ChatAttachAlertPhotoLayout.shouldReloadOnIndexDidLoad(notified, null));
        } finally {
            provider.blockFullBuildRelease.countDown();
            NotificationCenter.getGlobalInstance().removeObserver(indexLoadedObserver, NotificationCenter.pagedGalleryIndexDidLoad);
            PagedGalleryIndex.removeSharedListener(listener);
        }
    }

    @Test
    public void onTrimMemoryBackgroundReleasesClosedIndexAndRebuildsOnNextRequest() throws Exception {
        PagedGalleryIndex existing = index(entry(10, false));
        setStatic("sharedIndex", existing);
        PagedGalleryIndex.Listener initialListener = new PagedGalleryIndex.Listener() {
            @Override public void onIndexReady(PagedGalleryIndex index) { }
            @Override public void onPageReady() { }
        };
        PagedGalleryIndex.requestShared(context, initialListener);
        PagedGalleryIndex.removeSharedListener(initialListener);
        assertTrue(PagedGalleryIndex.isSharedIndexActive());

        PagedGalleryIndex.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND);
        assertFalse(PagedGalleryIndex.isSharedIndexActive());
        assertNull(field(null, "sharedIndex", Object.class));
        assertNull(field(null, "mediaStoreObserver", Object.class));
        assertTrue(field(existing, "closed", Boolean.class));

        TestProvider provider = new TestProvider();
        provider.syntheticRowCount = 20;
        ShadowContentResolver.registerProviderInternal("media", provider);

        AtomicReference<PagedGalleryIndex> rebuilt = new AtomicReference<>();
        CountDownLatch fullReady = new CountDownLatch(1);
        PagedGalleryIndex.Listener reopenListener = new PagedGalleryIndex.Listener() {
            @Override
            public void onIndexReady(PagedGalleryIndex index) {
                if (index != null && !index.isPartial()) {
                    rebuilt.set(index);
                    fullReady.countDown();
                }
            }

            @Override
            public void onPageReady() {
            }
        };
        PagedGalleryIndex.requestShared(context, reopenListener);
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (fullReady.getCount() > 0 && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle();
                Thread.sleep(10);
            }
            assertEquals("Index must rebuild after being released by onTrimMemory", 0, fullReady.getCount());
            assertNotNull(rebuilt.get());
            assertNotSame(existing, rebuilt.get());
            assertEquals(20, rebuilt.get().getAllMedia().size());
            assertTrue(PagedGalleryIndex.isSharedIndexActive());
        } finally {
            PagedGalleryIndex.removeSharedListener(reopenListener);
        }
    }

    @Test
    public void onTrimMemoryWhileGalleryOpenKeepsIndexAndTrimsCacheOnCritical() throws Exception {
        MediaController.PhotoEntry[] entries = new MediaController.PhotoEntry[300];
        for (int i = 0; i < entries.length; i++) {
            entries[i] = entry(1000 - i, false);
        }
        PagedGalleryIndex existing = index(entries);
        setStatic("sharedIndex", existing);
        PagedGalleryIndex.Listener activeListener = new PagedGalleryIndex.Listener() {
            @Override public void onIndexReady(PagedGalleryIndex index) { }
            @Override public void onPageReady() { }
        };
        PagedGalleryIndex.requestShared(context, activeListener);
        try {
            PagedGalleryIndex.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND);
            assertTrue(PagedGalleryIndex.isSharedIndexActive());
            assertSame(existing, field(null, "sharedIndex", Object.class));
            assertFalse(field(existing, "closed", Boolean.class));
            assertEquals(300, field(existing, "cache", LinkedHashMap.class).size());

            PagedGalleryIndex.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL);
            assertTrue(PagedGalleryIndex.isSharedIndexActive());
            assertSame(existing, field(null, "sharedIndex", Object.class));
            assertFalse(field(existing, "closed", Boolean.class));
            assertEquals(192, field(existing, "cache", LinkedHashMap.class).size());
            // Access-order LRU: oldest entries (0..107) evicted, newest (108..299) kept.
            assertNull(existing.getCachedPhoto(existing.getAllMedia(), 0));
            assertNotNull(existing.getCachedPhoto(existing.getAllMedia(), 299));
        } finally {
            PagedGalleryIndex.removeSharedListener(activeListener);
        }
    }

    @Test
    public void onTrimMemoryUiHiddenDoesNotReleaseAnything() throws Exception {
        PagedGalleryIndex existing = index(entry(10, false), entry(9, false));
        setStatic("sharedIndex", existing);
        PagedGalleryIndex.Listener listener = new PagedGalleryIndex.Listener() {
            @Override public void onIndexReady(PagedGalleryIndex index) { }
            @Override public void onPageReady() { }
        };
        PagedGalleryIndex.requestShared(context, listener);
        PagedGalleryIndex.removeSharedListener(listener);

        PagedGalleryIndex.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN);
        assertTrue(PagedGalleryIndex.isSharedIndexActive());
        assertSame(existing, field(null, "sharedIndex", Object.class));
        assertFalse(field(existing, "closed", Boolean.class));
        assertEquals(2, field(existing, "cache", LinkedHashMap.class).size());
    }

    @Test
    public void onTrimMemoryBackgroundReleasesIndexWhenOnlyHiddenListenerIsAttached() throws Exception {
        PagedGalleryIndex existing = index(entry(10, false));
        setStatic("sharedIndex", existing);
        PagedGalleryIndex.Listener hiddenListener = new PagedGalleryIndex.Listener() {
            @Override public void onIndexReady(PagedGalleryIndex index) { }
            @Override public void onPageReady() { }
            @Override public boolean isGalleryVisible() { return false; }
        };
        PagedGalleryIndex.requestShared(context, hiddenListener);
        assertTrue(PagedGalleryIndex.isSharedIndexActive());
        assertFalse(existing.isClosed());

        // Listener is still attached (sheet hidden, not destroyed), yet memory must be released.
        PagedGalleryIndex.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND);
        assertFalse(PagedGalleryIndex.isSharedIndexActive());
        assertNull(field(null, "sharedIndex", Object.class));
        assertNull(field(null, "mediaStoreObserver", Object.class));
        assertTrue(existing.isClosed());
    }

    @Test
    public void onTrimMemoryBackgroundKeepsIndexWhenVisibleListenerIsAttached() throws Exception {
        PagedGalleryIndex existing = index(entry(10, false));
        setStatic("sharedIndex", existing);
        PagedGalleryIndex.Listener visibleListener = new PagedGalleryIndex.Listener() {
            @Override public void onIndexReady(PagedGalleryIndex index) { }
            @Override public void onPageReady() { }
            @Override public boolean isGalleryVisible() { return true; }
        };
        PagedGalleryIndex.requestShared(context, visibleListener);
        try {
            PagedGalleryIndex.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND);
            assertTrue(PagedGalleryIndex.isSharedIndexActive());
            assertSame(existing, field(null, "sharedIndex", Object.class));
            assertFalse(existing.isClosed());
        } finally {
            PagedGalleryIndex.removeSharedListener(visibleListener);
        }
    }

    @Test
    public void onTrimMemoryBackgroundNotifiesHiddenWaitingListenerWithNullAndNextRequestRebuilds() throws Exception {
        TestProvider provider = new TestProvider();
        provider.syntheticRowCount = 25;
        provider.blockFullBuildEntered = new CountDownLatch(1);
        provider.blockFullBuildRelease = new CountDownLatch(1);
        ShadowContentResolver.registerProviderInternal("media", provider);

        AtomicReference<PagedGalleryIndex> hiddenResult = new AtomicReference<>(index(entry(1, false)));
        CountDownLatch hiddenNotifiedNull = new CountDownLatch(1);
        PagedGalleryIndex.Listener hiddenWaiting = new PagedGalleryIndex.Listener() {
            @Override
            public void onIndexReady(PagedGalleryIndex index) {
                hiddenResult.set(index);
                if (index == null) {
                    hiddenNotifiedNull.countDown();
                }
            }

            @Override public void onPageReady() { }
            @Override public boolean isGalleryVisible() { return false; }
        };

        PagedGalleryIndex.requestShared(context, hiddenWaiting);
        try {
            assertTrue("Full build should be in flight", provider.blockFullBuildEntered.await(5, TimeUnit.SECONDS));
            PagedGalleryIndex.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND);
            assertEquals("Hidden waiting listener must receive null on trim", 0, hiddenNotifiedNull.getCount());
            assertNull(hiddenResult.get());
            assertFalse(PagedGalleryIndex.isSharedIndexActive());
        } finally {
            provider.blockFullBuildRelease.countDown();
        }

        // Unblock provider for fresh rebuild on reopen.
        provider.blockFullBuildEntered = null;
        provider.blockFullBuildRelease = null;
        AtomicReference<PagedGalleryIndex> rebuilt = new AtomicReference<>();
        CountDownLatch fullReady = new CountDownLatch(1);
        PagedGalleryIndex.Listener reopenListener = new PagedGalleryIndex.Listener() {
            @Override
            public void onIndexReady(PagedGalleryIndex index) {
                if (index != null && !index.isPartial()) {
                    rebuilt.set(index);
                    fullReady.countDown();
                }
            }

            @Override public void onPageReady() { }
            @Override public boolean isGalleryVisible() { return true; }
        };
        PagedGalleryIndex.requestShared(context, reopenListener);
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (fullReady.getCount() > 0 && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle();
                Thread.sleep(10);
            }
            assertEquals("Reopen after trim must rebuild index", 0, fullReady.getCount());
            assertNotNull(rebuilt.get());
            assertEquals(25, rebuilt.get().getAllMedia().size());
            assertFalse(rebuilt.get().isClosed());
        } finally {
            PagedGalleryIndex.removeSharedListener(reopenListener);
        }
    }

    @Test
    public void shouldReloadIndexOnInitDetectsNullAndClosedIndex() throws Exception {
        PagedGalleryIndex open = index(entry(10, false));
        assertTrue(org.telegram.ui.Components.ChatAttachAlertPhotoLayout.shouldReloadIndexOnInit(null));
        assertFalse(org.telegram.ui.Components.ChatAttachAlertPhotoLayout.shouldReloadIndexOnInit(open));
        open.close();
        assertTrue(open.isClosed());
        assertTrue(org.telegram.ui.Components.ChatAttachAlertPhotoLayout.shouldReloadIndexOnInit(open));
    }

    @Test
    public void legacyStartGalleryLoadCapsEntriesAtMaxPerType() throws Exception {
        TestProvider provider = new TestProvider();
        provider.syntheticRowCount = 5500;
        ShadowContentResolver.registerProviderInternal("media", provider);

        CountDownLatch loaded = new CountDownLatch(2);
        NotificationCenter.NotificationCenterDelegate observer = (id, account, args) -> loaded.countDown();
        NotificationCenter.getGlobalInstance().addObserver(observer, NotificationCenter.albumsDidLoad);
        try {
            MediaController.loadGalleryPhotosAlbums(42);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (loaded.getCount() > 0 && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle();
                Thread.sleep(15);
            }
            assertEquals("Legacy gallery load did not finish", 0, loaded.getCount());
            assertNotNull(MediaController.allPhotosAlbumEntry);
            assertNotNull(MediaController.allVideosAlbumEntry);
            assertNotNull(MediaController.allMediaAlbumEntry);
            assertEquals(MediaController.MAX_GALLERY_ENTRIES_PER_TYPE, MediaController.allPhotosAlbumEntry.photos.size());
            assertEquals(MediaController.MAX_GALLERY_ENTRIES_PER_TYPE, MediaController.allVideosAlbumEntry.photos.size());
            assertEquals(MediaController.MAX_GALLERY_ENTRIES_PER_TYPE * 2, MediaController.allMediaAlbumEntry.photos.size());
        } finally {
            NotificationCenter.getGlobalInstance().removeObserver(observer, NotificationCenter.albumsDidLoad);
        }
    }

    private static Uri uri(int id) {
        return Uri.parse("content://media/external/images/media/" + id);
    }

    private static MediaController.PhotoEntry entry(int id, boolean video) {
        MediaController.PhotoEntry entry = new MediaController.PhotoEntry(7, id, id, "/media/" + id, 0, video, 1, 1, 10);
        entry.mediaStoreUri = Uri.parse("content://media/external_primary/" + (video ? "video" : "images") + "/media/" + id);
        entry.bucketName = "Camera";
        return entry;
    }

    private void enqueue(Uri uri) throws Exception {
        synchronized (field(null, "uriLock", Object.class)) {
            invoke(null, "enqueueMediaUri", uri);
        }
    }

    @SuppressWarnings("unchecked")
    private static ArrayList<Uri> takePending() throws Exception {
        return (ArrayList<Uri>) invoke(null, "takePendingMediaQueries");
    }

    private PagedGalleryIndex index(MediaController.PhotoEntry... entries) throws Exception {
        PagedGalleryIndex.Album media = album(0, "All Media", true);
        PagedGalleryIndex.Album photos = album(0, "All Photos", false);
        PagedGalleryIndex.Album videos = album(0, "All Videos", false);
        PagedGalleryIndex.Album bucket = album(7, "Camera", false);
        PagedGalleryIndex.Album photoBucket = album(7, "Camera", false);
        HashMap<String, SparseIntArray> positions = new HashMap<>();
        int[] ids = new int[entries.length];
        long[] dates = new long[entries.length];
        ArrayList<String> volumeTableList = new ArrayList<>();
        HashMap<String, Integer> volumeToIndex = new HashMap<>();
        byte[] volumeIndices = new byte[entries.length];
        for (int i = 0; i < entries.length; i++) {
            MediaController.PhotoEntry entry = entries[i];
            ids[i] = entry.imageId;
            dates[i] = entry.dateTaken;
            String vol = entry.mediaStoreUri.getPathSegments().get(0);
            Integer volIdx = volumeToIndex.get(vol);
            if (volIdx == null) {
                volIdx = volumeTableList.size();
                volumeTableList.add(vol);
                volumeToIndex.put(vol, volIdx);
            }
            volumeIndices[i] = (byte) volIdx.intValue();
            positions.computeIfAbsent(vol, ignored -> new SparseIntArray()).put(ids[i], i);
            for (PagedGalleryIndex.Album album : Arrays.asList(media, entry.isVideo ? videos : photos, bucket)) {
                invoke(field(album, "positions", Object.class), "add", i);
                if (album.coverPhoto == null) album.coverPhoto = entry;
            }
            if (!entry.isVideo) {
                invoke(field(photoBucket, "positions", Object.class), "add", i);
                if (photoBucket.coverPhoto == null) photoBucket.coverPhoto = entry;
            }
        }
        String[] volumeTable = volumeTableList.toArray(new String[0]);
        ArrayList<PagedGalleryIndex.Album> albums = new ArrayList<>();
        albums.add(media);
        if (photos.size() > 0) albums.add(photos);
        if (videos.size() > 0) albums.add(videos);
        if (bucket.size() > 0) albums.add(bucket);
        ArrayList<PagedGalleryIndex.Album> photoAlbums = new ArrayList<>();
        photoAlbums.add(photos);
        if (photoBucket.size() > 0) photoAlbums.add(photoBucket);
        Constructor<?> constructor = PagedGalleryIndex.class.getDeclaredConstructors()[0];
        constructor.setAccessible(true);
        PagedGalleryIndex index = (PagedGalleryIndex) constructor.newInstance(context, ids, dates, volumeTable, volumeIndices, positions, albums, photoAlbums, media, photos, videos);
        LinkedHashMap<Integer, MediaController.PhotoEntry> cache = field(index, "cache", LinkedHashMap.class);
        for (int i = 0; i < entries.length; i++) cache.put(i, entries[i]);
        return index;
    }

    private static PagedGalleryIndex.Album album(int bucket, String name, boolean all) throws Exception {
        Constructor<?> listConstructor = Class.forName(PagedGalleryIndex.class.getName() + "$IntList").getDeclaredConstructor();
        listConstructor.setAccessible(true);
        Constructor<?> constructor = PagedGalleryIndex.Album.class.getDeclaredConstructors()[0];
        constructor.setAccessible(true);
        return (PagedGalleryIndex.Album) constructor.newInstance(bucket, name, false, all, listConstructor.newInstance());
    }

    private static Object queryResult(boolean empty) throws Exception {
        Constructor<?> constructor = Class.forName(PagedGalleryIndex.class.getName() + "$MediaQueryResult").getDeclaredConstructor();
        constructor.setAccessible(true);
        Object result = constructor.newInstance();
        setField(result, "emptyCursor", empty);
        return result;
    }

    private static Object invoke(Object target, String name, Object... args) throws Exception {
        Class<?> type = target == null ? PagedGalleryIndex.class : target.getClass();
        for (Method method : type.getDeclaredMethods()) {
            if (method.getName().equals(name) && method.getParameterCount() == args.length) {
                method.setAccessible(true);
                try {
                    return method.invoke(target, args);
                } catch (InvocationTargetException e) {
                    if (e.getCause() instanceof Exception) throw (Exception) e.getCause();
                    throw e;
                }
            }
        }
        throw new NoSuchMethodException(name);
    }

    private static <T> T field(Object target, String name, Class<T> type) throws Exception {
        Class<?> owner = target == null ? PagedGalleryIndex.class : target instanceof Class ? (Class<?>) target : target.getClass();
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return type.cast(field.get(target instanceof Class ? null : target));
    }

    private static void setStatic(String name, Object value) throws Exception {
        setField(PagedGalleryIndex.class, name, value);
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = (target instanceof Class ? (Class<?>) target : target.getClass()).getDeclaredField(name);
        field.setAccessible(true);
        field.set(target instanceof Class ? null : target, value);
    }

    public static class TestProvider extends ContentProvider {
        MatrixCursor cursor;
        CountDownLatch entered;
        CountDownLatch release;
        boolean returnEmpty;
        boolean failQuery;
        AtomicInteger queries = new AtomicInteger();
        int publishAfterQueries;
        Runnable onFinalEmptyQuery;
        int syntheticRowCount;
        boolean syntheticUnsorted;
        CountDownLatch blockFullBuildEntered;
        CountDownLatch blockFullBuildRelease;

        @Override public boolean onCreate() { return true; }
        @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
            int count = queries.incrementAndGet();
            if (syntheticRowCount > 0) {
                if (selection != null && selection.contains("_id IN (")) {
                    return buildSyntheticIdLookupCursor(projection, args);
                }
                if (order == null && blockFullBuildEntered != null) {
                    blockFullBuildEntered.countDown();
                    try {
                        if (!blockFullBuildRelease.await(5, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("Full build was not released");
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(e);
                    }
                }
                int limit = syntheticRowCount;
                boolean sortedByProvider = false;
                if (order != null) {
                    sortedByProvider = true;
                    int idx = order.lastIndexOf("LIMIT ");
                    if (idx >= 0) {
                        try {
                            limit = Math.min(limit, Integer.parseInt(order.substring(idx + 6).trim()));
                        } catch (NumberFormatException ignore) {
                        }
                    }
                }
                return new SyntheticMediaCursor(projection, syntheticRowCount, limit, syntheticUnsorted && !sortedByProvider);
            }
            if (publishAfterQueries > 0) {
                MatrixCursor result = new MatrixCursor(projection);
                if (count == publishAfterQueries) onFinalEmptyQuery.run();
                if (count > publishAfterQueries) {
                    if (projection.length > 15) {
                        result.addRow(new Object[]{99, 1, 7, "Camera", 99, 0, 99, "/media/99", "image/jpeg", 1, 1, 10, 0, 0, "external_primary", 0});
                    } else {
                        result.addRow(new Object[]{99, 1, 7, "Camera", 99, 0, 99, "/media/99", "image/jpeg", 1, 1, 10, 0, 0, "external_primary"});
                    }
                }
                return result;
            }
            if (failQuery) throw new IllegalStateException("Provider temporarily unavailable");
            if (returnEmpty) return new MatrixCursor(projection);
            if (entered != null) {
                entered.countDown();
                try {
                    if (!release.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Page query was not released");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
            }
            return cursor;
        }
        @Override public String getType(Uri uri) { return null; }
        @Override public Uri insert(Uri uri, ContentValues values) { return null; }
        @Override public int delete(Uri uri, String selection, String[] args) { return 0; }
        @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { return 0; }

        private Cursor buildSyntheticIdLookupCursor(String[] projection, String[] args) {
            MatrixCursor result = new MatrixCursor(projection);
            if (args == null) return result;
            for (String arg : args) {
                int id;
                try {
                    id = Integer.parseInt(arg);
                } catch (NumberFormatException ignore) {
                    continue;
                }
                if (id < 1 || id > syntheticRowCount) continue;
                int rowPos = syntheticRowCount - id;
                Object[] row = new Object[projection.length];
                for (int c = 0; c < projection.length; c++) {
                    row[c] = syntheticColumnValue(projection[c], rowPos, syntheticRowCount);
                }
                result.addRow(row);
            }
            return result;
        }
    }

    private static Object syntheticColumnValue(String col, int pos, int totalRows) {
        int id = totalRows - pos;
        int bucket = 100 + (id % 20);
        boolean video = (id % 10 == 0);
        long dateSec = 1_700_000_000L + id;
        switch (col) {
            case "_id": return id;
            case "media_type": return video ? 3 : 1;
            case "bucket_id": return bucket;
            case "bucket_display_name": return "Album_" + bucket;
            case "date_added": return dateSec;
            case "datetaken": return dateSec * 1000L;
            case "date_modified": return dateSec;
            case "_data": return "/storage/emulated/0/DCIM/Album_" + bucket + "/IMG_" + id + (video ? ".mp4" : ".jpg");
            case "mime_type": return video ? "video/mp4" : "image/jpeg";
            case "width": return 1920;
            case "height": return 1080;
            case "_size": return 102400L;
            case "duration": return video ? 15000L : 0L;
            case "orientation": return 0;
            case "volume_name": return "external_primary";
            default: return 0;
        }
    }

    private static final class SyntheticMediaCursor extends AbstractCursor {
        private final String[] columns;
        private final int totalRows;
        private final int limit;
        private final boolean unsorted;

        SyntheticMediaCursor(String[] columns, int totalRows, int limit, boolean unsorted) {
            this.columns = columns;
            this.totalRows = totalRows;
            this.limit = Math.min(totalRows, limit);
            this.unsorted = unsorted;
        }

        private int logicalPos() {
            int p = getPosition();
            if (!unsorted) {
                return p;
            }
            // Deterministic permutation (reverse + shuffle-like stride) to exercise Java sort.
            return (totalRows - 1 - p);
        }

        @Override public int getCount() { return limit; }
        @Override public String[] getColumnNames() { return columns; }

        @Override public String getString(int column) {
            Object val = syntheticColumnValue(columns[column], logicalPos(), totalRows);
            return val == null ? null : String.valueOf(val);
        }

        @Override public short getShort(int column) { return (short) getInt(column); }

        @Override public int getInt(int column) {
            Object val = syntheticColumnValue(columns[column], logicalPos(), totalRows);
            return val instanceof Number ? ((Number) val).intValue() : 0;
        }

        @Override public long getLong(int column) {
            Object val = syntheticColumnValue(columns[column], logicalPos(), totalRows);
            return val instanceof Number ? ((Number) val).longValue() : 0L;
        }

        @Override public float getFloat(int column) { return 0f; }
        @Override public double getDouble(int column) { return 0d; }
        @Override public boolean isNull(int column) { return false; }
    }

    @Test
    public void warmUpOnlyStartsQuickPreviewAndSkipsWithoutPermission() throws Exception {
        shadowOf((Application) context).denyPermissions(android.Manifest.permission.READ_EXTERNAL_STORAGE);
        PagedGalleryIndex.warmUp(context);
        assertNull(field(null, "quickSignal", Object.class));
        assertNull(field(null, "sharedSignal", Object.class));
        assertNull(field(null, "sharedIndex", Object.class));

        shadowOf((Application) context).grantPermissions(android.Manifest.permission.READ_EXTERNAL_STORAGE);
        TestProvider provider = new TestProvider();
        provider.syntheticRowCount = 500;
        ShadowContentResolver.registerProviderInternal("media", provider);

        PagedGalleryIndex.warmUp(context);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (field(null, "sharedIndex", Object.class) == null && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle();
            Thread.sleep(10);
        }
        PagedGalleryIndex warmed = field(null, "sharedIndex", PagedGalleryIndex.class);
        assertNotNull("warmUp should build bounded quick preview", warmed);
        assertTrue("warmUp must only build partial quick preview, not full scan", warmed.isPartial());
        assertNull("warmUp must not start full MediaStore scan", field(null, "sharedSignal", Object.class));
        assertFalse("warmUp must not suppress legacy observers via shared index", PagedGalleryIndex.isSharedIndexActive());
    }

    @Test
    public void onGalleryChangedMarksLegacyAlbumsDirty() {
        ReflectionHelpers.setStaticField(MediaController.class, "legacyAlbumsDirty", false);
        assertFalse(MediaController.isLegacyGalleryDirty());

        PagedGalleryIndex.onGalleryChanged(context, Uri.parse("content://media/external/images/media/42"));
        assertTrue(MediaController.isLegacyGalleryDirty());
    }

    @Test
    public void preparedRemovalDoesNotMutateLiveAlbumPositionsUntilApplied() throws Exception {
        MediaController.PhotoEntry e1 = entry(30, false);
        MediaController.PhotoEntry e2 = entry(20, false);
        MediaController.PhotoEntry e3 = entry(10, false);
        PagedGalleryIndex index = index(e1, e2, e3);
        Object originalPositions = field(index.getAllMedia(), "positions", Object.class);

        Object prepared = index.prepareRemoval("external_primary", 20);
        assertNotNull(prepared);
        // Live album state must remain untouched during background preparation.
        assertSame(originalPositions, field(index.getAllMedia(), "positions", Object.class));
        assertEquals(3, index.getAllMedia().size());

        // Applying on UI swaps compacted IntList in O(albums).
        assertTrue((Boolean) invoke(index, "applyPreparedRemoval", prepared));
        assertNotSame(originalPositions, field(index.getAllMedia(), "positions", Object.class));
        assertEquals(2, index.getAllMedia().size());
        assertEquals(30, index.getId(index.getAllMedia(), 0));
        assertEquals(10, index.getId(index.getAllMedia(), 1));
    }

    @Test
    public void applyMediaEntryRelocatesWhenBucketOrDateChanges() throws Exception {
        MediaController.PhotoEntry e1 = entry(30, false);
        e1.bucketId = 7;
        e1.dateTaken = 100L;
        MediaController.PhotoEntry e2 = entry(20, false);
        e2.bucketId = 7;
        e2.dateTaken = 50L;
        PagedGalleryIndex index = index(e1, e2);
        setField(index, "buckets", new int[]{7, 7});
        setField(index, "types", new byte[]{1, 1});

        // Update id=20 to move to bucket 99 and jump ahead in date (200L > 100L).
        MediaController.PhotoEntry moved = entry(20, false);
        moved.bucketId = 99;
        moved.bucketName = "Moved";
        moved.dateTaken = 200L;
        assertTrue((Boolean) invoke(index, "applyMediaEntry", moved));

        assertEquals(2, index.getAllMedia().size());
        assertEquals("Relocated newer entry must sort before older entry", 20, index.getId(index.getAllMedia(), 0));
        assertEquals(30, index.getId(index.getAllMedia(), 1));
        assertEquals(1, index.findAlbum(7, false).size());
        assertEquals(1, index.findAlbum(99, false).size());
        assertEquals(20, index.getId(index.findAlbum(99, false), 0));
    }

    @Test
    public void sessionIsolatesEditsAcrossPickersAndSurvivesLruEviction() throws Exception {
        MediaController.PhotoEntry e1 = entry(101, false);
        MediaController.PhotoEntry e2 = entry(102, false);
        PagedGalleryIndex index = index(e1, e2);

        PagedGalleryIndex.Session chatA = index.createSession();
        PagedGalleryIndex.Session chatB = index.createSession();

        MediaController.PhotoEntry a1 = chatA.getPhoto(index, index.getAllMedia(), 0, null);
        MediaController.PhotoEntry b1 = chatB.getPhoto(index, index.getAllMedia(), 0, null);
        assertNotNull(a1);
        assertNotNull(b1);
        assertNotSame("Two picker sessions must not share mutable PhotoEntry instances", a1, b1);

        a1.caption = "Edited in Chat A";
        a1.isCropped = true;
        assertNull("Chat A edits must not leak into Chat B", b1.caption);
        assertFalse(b1.isCropped);
        assertNull("Chat A edits must not pollute global index cache", index.getCachedPhoto(index.getAllMedia(), 0).caption);

        // Evict global LRU cache completely: Chat A's edited entry must remain intact.
        field(index, "cache", LinkedHashMap.class).clear();
        chatA.pin(a1);
        MediaController.PhotoEntry a1Again = chatA.getPhoto(index, index.getAllMedia(), 0, null);
        assertSame("Pinned/edited entry must survive global LRU eviction", a1, a1Again);
        assertEquals("Edited in Chat A", a1Again.caption);

        // Metadata update from MediaStore must preserve user edits.
        MediaController.PhotoEntry refreshed = entry(101, false);
        refreshed.size = 999999L;
        chatA.onItemUpdated(refreshed);
        assertEquals(999999L, a1Again.size);
        assertEquals("Edited in Chat A", a1Again.caption);
        assertTrue(a1Again.isCropped);

        // Deletion purges entry from session.
        chatA.onItemDeleted("external_primary", 101);
        assertEquals(0, chatA.pinnedCount());

        chatA.close();
        chatB.close();
    }

    @Test
    public void perVolumeGenerationSyncCommitsCheckpointOnlyAfterSuccess() throws Exception {
        MediaController.PhotoEntry e1 = entry(10, false);
        MediaController.PhotoEntry e2 = entry(20, false);
        PagedGalleryIndex index = index(e1, e2);
        HashMap<String, PagedGalleryIndex.VolumeCheckpoint> initialCp = new HashMap<>();
        initialCp.put("external_primary", new PagedGalleryIndex.VolumeCheckpoint("v1", 100L));
        setField(index, "volumeCheckpoints", initialCp);
        setStatic("sharedIndex", index);

        // Provider fails on delta query -> checkpoint must NOT advance and needsIncrementalSync must be set.
        TestProvider failingProvider = new TestProvider();
        failingProvider.failQuery = true;
        ShadowContentResolver.registerProviderInternal("media", failingProvider);
        PagedGalleryIndex.volumeCheckpointReader = ctx -> {
            HashMap<String, PagedGalleryIndex.VolumeCheckpoint> next = new HashMap<>();
            next.put("external_primary", new PagedGalleryIndex.VolumeCheckpoint("v1", 105L));
            return next;
        };

        invoke(index, "checkForMissedChanges", context);
        drainIndexBuildQueue();
        assertEquals(100L, index.getVolumeCheckpointsCopy().get("external_primary").generation);
        assertTrue("Failed sync must keep needsIncrementalSync=true", field(null, "needsIncrementalSync", Boolean.class));

        // Now provider succeeds: returns id=30 as modified since gen 100, and live IDs = {10, 30} (20 deleted).
        setStatic("needsIncrementalSync", false);
        ContentProvider deltaProvider = new ContentProvider() {
            @Override public boolean onCreate() { return true; }
            @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
                MatrixCursor c = new MatrixCursor(projection);
                if (selection != null && selection.contains("generation_modified")) {
                    c.addRow(new Object[]{30, 1, 7, "Camera", 300L, 0L, 300L, "/media/30.jpg", "image/jpeg", 100, 100, 50L, 0L, 0, "external_primary"});
                } else if (projection.length == 1 && "_id".equals(projection[0])) {
                    c.addRow(new Object[]{10});
                    c.addRow(new Object[]{30});
                }
                return c;
            }
            @Override public String getType(Uri uri) { return null; }
            @Override public Uri insert(Uri uri, ContentValues values) { return null; }
            @Override public int delete(Uri uri, String s, String[] a) { return 0; }
            @Override public int update(Uri uri, ContentValues v, String s, String[] a) { return 0; }
        };
        ShadowContentResolver.registerProviderInternal("media", deltaProvider);

        invoke(index, "checkForMissedChanges", context);
        drainIndexBuildQueue();

        assertEquals(105L, index.getVolumeCheckpointsCopy().get("external_primary").generation);
        assertEquals(2, index.getAllMedia().size());
        assertEquals(30, index.getId(index.getAllMedia(), 0));
        assertEquals(10, index.getId(index.getAllMedia(), 1));
    }

    @Test
    public void dbVersionChangeRescansOnlyAffectedVolume() throws Exception {
        MediaController.PhotoEntry primary = entry(10, false);
        MediaController.PhotoEntry sd = entry(20, false);
        sd.mediaStoreUri = Uri.parse("content://media/sd-card/images/media/20");
        PagedGalleryIndex index = index(primary, sd);
        setField(index, "buckets", new int[]{7, 8});
        setField(index, "types", new byte[]{1, 1});
        HashMap<String, PagedGalleryIndex.VolumeCheckpoint> initialCp = new HashMap<>();
        initialCp.put("external_primary", new PagedGalleryIndex.VolumeCheckpoint("v1", 50L));
        initialCp.put("sd-card", new PagedGalleryIndex.VolumeCheckpoint("v1", 10L));
        setField(index, "volumeCheckpoints", initialCp);
        setStatic("sharedIndex", index);

        // Only sd-card changes its DB version to v2; external_primary is untouched.
        PagedGalleryIndex.volumeCheckpointReader = ctx -> {
            HashMap<String, PagedGalleryIndex.VolumeCheckpoint> next = new HashMap<>();
            next.put("external_primary", new PagedGalleryIndex.VolumeCheckpoint("v1", 50L));
            next.put("sd-card", new PagedGalleryIndex.VolumeCheckpoint("v2", 1L));
            return next;
        };

        ArrayList<String> queriedPaths = new ArrayList<>();
        ContentProvider volumeProvider = new ContentProvider() {
            @Override public boolean onCreate() { return true; }
            @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
                queriedPaths.add(uri.toString());
                MatrixCursor c = new MatrixCursor(projection);
                if (uri.toString().contains("sd-card")) {
                    // Replacement row on sd-card: id=99
                    c.addRow(new Object[]{99, 1, 8, 999L, 0L, 999L, "sd-card"});
                }
                return c;
            }
            @Override public String getType(Uri uri) { return null; }
            @Override public Uri insert(Uri uri, ContentValues values) { return null; }
            @Override public int delete(Uri uri, String s, String[] a) { return 0; }
            @Override public int update(Uri uri, ContentValues v, String s, String[] a) { return 0; }
        };
        ShadowContentResolver.registerProviderInternal("media", volumeProvider);

        invoke(index, "checkForMissedChanges", context);
        drainIndexBuildQueue();

        PagedGalleryIndex updated = PagedGalleryIndex.current();
        assertNotNull(updated);
        assertNotSame(index, updated);
        assertEquals(2, updated.getAllMedia().size());
        assertEquals(99, updated.getId(updated.getAllMedia(), 0));
        assertEquals(10, updated.getId(updated.getAllMedia(), 1));
        assertEquals("v2", updated.getVolumeCheckpointsCopy().get("sd-card").version);
        for (String queried : queriedPaths) {
            assertFalse("Untouched external_primary must NOT be rescanned: " + queried, queried.contains("external_primary"));
        }
    }

    @Test
    public void tier3CompactKeyReconciliationRemovesDeletedRowsOffUiThread() throws Exception {
        MediaController.PhotoEntry e1 = entry(10, false);
        MediaController.PhotoEntry e2 = entry(20, false);
        MediaController.PhotoEntry e3 = entry(30, false);
        PagedGalleryIndex index = index(e1, e2, e3);
        // No volumeCheckpoints (simulates API < 30 fallback to Tier 3).
        setField(index, "volumeCheckpoints", null);
        setStatic("sharedIndex", index);

        ContentProvider compactProvider = new ContentProvider() {
            @Override public boolean onCreate() { return true; }
            @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
                MatrixCursor c = new MatrixCursor(projection);
                // Only id=10 remains in MediaStore; 20 and 30 were bulk-deleted.
                if (projection.length == 2) {
                    c.addRow(new Object[]{10, "external_primary"});
                } else {
                    c.addRow(new Object[]{10});
                }
                return c;
            }
            @Override public String getType(Uri uri) { return null; }
            @Override public Uri insert(Uri uri, ContentValues values) { return null; }
            @Override public int delete(Uri uri, String s, String[] a) { return 0; }
            @Override public int update(Uri uri, ContentValues v, String s, String[] a) { return 0; }
        };
        ShadowContentResolver.registerProviderInternal("media", compactProvider);

        invoke(index, "checkForMissedChanges", context);
        drainIndexBuildQueue();

        assertEquals(1, index.getAllMedia().size());
        assertEquals(10, index.getId(index.getAllMedia(), 0));
    }

    @Test
    public void incrementalSyncStopsReadingCursorAtCapAndTriggersCompactRebuild() throws Exception {
        MediaController.PhotoEntry e1 = entry(10, false);
        PagedGalleryIndex index = index(e1);
        setField(index, "buckets", new int[]{7});
        setField(index, "types", new byte[]{1});
        HashMap<String, PagedGalleryIndex.VolumeCheckpoint> initialCp = new HashMap<>();
        initialCp.put("external_primary", new PagedGalleryIndex.VolumeCheckpoint("v1", 100L));
        setField(index, "volumeCheckpoints", initialCp);
        setStatic("sharedIndex", index);

        PagedGalleryIndex.volumeCheckpointReader = ctx -> {
            HashMap<String, PagedGalleryIndex.VolumeCheckpoint> next = new HashMap<>();
            next.put("external_primary", new PagedGalleryIndex.VolumeCheckpoint("v1", 200L));
            return next;
        };

        AtomicInteger modifiedRowsRead = new AtomicInteger();
        AtomicInteger compactRescanCalls = new AtomicInteger();
        ContentProvider bulkProvider = new ContentProvider() {
            @Override public boolean onCreate() { return true; }
            @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
                if (selection != null && selection.contains("generation_modified")) {
                    // Simulate 5000 modified rows — cursor loop MUST stop at cap (2048 + 1 check).
                    return new AbstractCursor() {
                        @Override public int getCount() { return 5000; }
                        @Override public String[] getColumnNames() { return projection; }
                        @Override public boolean onMove(int oldPosition, int newPosition) {
                            modifiedRowsRead.incrementAndGet();
                            return true;
                        }
                        @Override public int getInt(int col) {
                            int id = 1000 + getPosition();
                            if (col == 0) return id;
                            if (col == 1) return 1; // IMAGE
                            if (col == 2) return 7;
                            return 100;
                        }
                        @Override public long getLong(int col) { return 5000L + getPosition(); }
                        @Override public String getString(int col) {
                            if (col == 3) return "Camera";
                            if (col == 7) return "/media/" + (1000 + getPosition()) + ".jpg";
                            if (col == 8) return "image/jpeg";
                            if (col == 14) return "external_primary";
                            return "";
                        }
                        @Override public short getShort(int col) { return 0; }
                        @Override public float getFloat(int col) { return 0; }
                        @Override public double getDouble(int col) { return 0; }
                        @Override public boolean isNull(int col) { return false; }
                    };
                }
                if (selection != null && selection.contains("_id IN (")) {
                    MatrixCursor covers = new MatrixCursor(projection);
                    covers.addRow(new Object[]{777, 1, 7, "/media/777.jpg", 999L, 0L, 0, 0L, 100, 100, 10L, "Camera", "external_primary"});
                    return covers;
                }
                // Compact rescan query (7 columns, no generation_modified)
                compactRescanCalls.incrementAndGet();
                MatrixCursor compact = new MatrixCursor(projection);
                compact.addRow(new Object[]{777, 1, 7, 999L, 0L, 999L, "external_primary"});
                return compact;
            }
            @Override public String getType(Uri uri) { return null; }
            @Override public Uri insert(Uri uri, ContentValues values) { return null; }
            @Override public int delete(Uri uri, String s, String[] a) { return 0; }
            @Override public int update(Uri uri, ContentValues v, String s, String[] a) { return 0; }
        };
        ShadowContentResolver.registerProviderInternal("media", bulkProvider);

        invoke(index, "checkForMissedChanges", context);
        drainIndexBuildQueue();

        assertTrue("Cursor loop must stop at 2048 cap, read=" + modifiedRowsRead.get(), modifiedRowsRead.get() <= 2050);
        assertEquals("Exceeding cap must trigger compact background rescan", 1, compactRescanCalls.get());
        PagedGalleryIndex rebuilt = PagedGalleryIndex.current();
        assertNotNull(rebuilt);
        assertNotSame(index, rebuilt);
        assertEquals(1, rebuilt.getAllMedia().size());
        assertEquals(777, rebuilt.getId(rebuilt.getAllMedia(), 0));
    }

    @Test
    public void incrementalSyncSkipsVolumeIdScanWhenRowCountMatches() throws Exception {
        MediaController.PhotoEntry e1 = entry(10, false);
        MediaController.PhotoEntry e2 = entry(20, false);
        PagedGalleryIndex index = index(e1, e2);
        HashMap<String, PagedGalleryIndex.VolumeCheckpoint> initialCp = new HashMap<>();
        initialCp.put("external_primary", new PagedGalleryIndex.VolumeCheckpoint("v1", 100L));
        setField(index, "volumeCheckpoints", initialCp);
        setStatic("sharedIndex", index);

        PagedGalleryIndex.volumeCheckpointReader = ctx -> {
            HashMap<String, PagedGalleryIndex.VolumeCheckpoint> next = new HashMap<>();
            next.put("external_primary", new PagedGalleryIndex.VolumeCheckpoint("v1", 101L));
            return next;
        };

        AtomicInteger idCursorMoves = new AtomicInteger();
        ContentProvider addOnlyProvider = new ContentProvider() {
            @Override public boolean onCreate() { return true; }
            @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
                if (selection != null && selection.contains("generation_modified")) {
                    MatrixCursor c = new MatrixCursor(projection);
                    c.addRow(new Object[]{30, 1, 7, "Camera", 300L, 0L, 300L, "/media/30.jpg", "image/jpeg", 100, 100, 50L, 0L, 0, "external_primary"});
                    return c;
                }
                // Count is 3 == known(2) + newAdded(1): cursor rows must NOT be iterated.
                return new AbstractCursor() {
                    @Override public int getCount() { return 3; }
                    @Override public String[] getColumnNames() { return projection; }
                    @Override public boolean onMove(int oldPosition, int newPosition) {
                        idCursorMoves.incrementAndGet();
                        return true;
                    }
                    @Override public int getInt(int col) { return (getPosition() + 1) * 10; }
                    @Override public String getString(int col) { return ""; }
                    @Override public short getShort(int col) { return 0; }
                    @Override public long getLong(int col) { return 0; }
                    @Override public float getFloat(int col) { return 0; }
                    @Override public double getDouble(int col) { return 0; }
                    @Override public boolean isNull(int col) { return false; }
                };
            }
            @Override public String getType(Uri uri) { return null; }
            @Override public Uri insert(Uri uri, ContentValues values) { return null; }
            @Override public int delete(Uri uri, String s, String[] a) { return 0; }
            @Override public int update(Uri uri, ContentValues v, String s, String[] a) { return 0; }
        };
        ShadowContentResolver.registerProviderInternal("media", addOnlyProvider);

        invoke(index, "checkForMissedChanges", context);
        drainIndexBuildQueue();

        assertEquals("Routine add-only sync must not iterate full volume _id cursor", 0, idCursorMoves.get());
        assertEquals(3, index.getAllMedia().size());
        assertEquals(30, index.getId(index.getAllMedia(), 0));
    }

    @Test
    public void applyPreparedRemovalReEnqueuesOffUiThreadOnVersionMismatch() throws Exception {
        MediaController.PhotoEntry e1 = entry(30, false);
        MediaController.PhotoEntry e2 = entry(20, false);
        MediaController.PhotoEntry e3 = entry(10, false);
        PagedGalleryIndex index = index(e1, e2, e3);

        Object prepared = index.prepareRemoval("external_primary", 20);
        assertNotNull(prepared);

        // Simulate a concurrent structural mutation before applyPreparedRemoval runs on UI.
        int currentVersion = field(index, "structuralVersion", Integer.class);
        setField(index, "structuralVersion", currentVersion + 1);

        // Must NOT run O(N) synchronously on UI thread: returns false immediately and leaves live album intact.
        assertFalse((Boolean) invoke(index, "applyPreparedRemoval", prepared));
        assertEquals(3, index.getAllMedia().size());

        // Once background indexBuildQueue finishes re-preparing and posts back to UI, removal is applied.
        drainIndexBuildQueue();
        assertEquals(2, index.getAllMedia().size());
        assertEquals(30, index.getId(index.getAllMedia(), 0));
        assertEquals(10, index.getId(index.getAllMedia(), 1));
    }

    @Test
    public void historicalPhotoUpdateDoesNotJumpAboveNewerBasePhotos() throws Exception {
        MediaController.PhotoEntry photo2026 = entry(30, false);
        photo2026.bucketId = 7;
        photo2026.dateTaken = 2000L;
        MediaController.PhotoEntry photo2022 = entry(20, false);
        photo2022.bucketId = 7;
        photo2022.dateTaken = 1000L;
        PagedGalleryIndex index = index(photo2026, photo2022);
        setField(index, "buckets", new int[]{7, 7});
        setField(index, "types", new byte[]{1, 1});

        // Relocate/update the 2022 photo (bucket changes and date changes to 1050L, still < 2000L).
        MediaController.PhotoEntry updated2022 = entry(20, false);
        updated2022.bucketId = 99;
        updated2022.bucketName = "Archive";
        updated2022.dateTaken = 1050L;
        updated2022.size = 77777L;

        assertFalse((Boolean) invoke(index, "applyMediaEntry", updated2022));
        // 2026 photo must remain at index 0; 2022 photo must NOT be promoted into recentEntries above it.
        assertEquals(2, index.getAllMedia().size());
        assertEquals(30, index.getId(index.getAllMedia(), 0));
        assertEquals(20, index.getId(index.getAllMedia(), 1));
        assertEquals(77777L, index.getCachedPhoto(index.getAllMedia(), 1).size);
        assertTrue("Historical relocation must schedule background rebuild", field(null, "sharedDirty", Boolean.class));
    }

    @Test
    public void sessionUpdatesIsVideoAndInvalidatesOnDbVersionChange() throws Exception {
        MediaController.PhotoEntry primary = entry(10, false);
        MediaController.PhotoEntry sd = entry(20, false);
        sd.mediaStoreUri = Uri.parse("content://media/sd-card/images/media/20");
        PagedGalleryIndex idx1 = index(primary, sd);
        HashMap<String, PagedGalleryIndex.VolumeCheckpoint> cp1 = new HashMap<>();
        cp1.put("external_primary", new PagedGalleryIndex.VolumeCheckpoint("v1", 10L));
        cp1.put("sd-card", new PagedGalleryIndex.VolumeCheckpoint("v1", 5L));
        setField(idx1, "volumeCheckpoints", cp1);

        PagedGalleryIndex.Session session = idx1.createSession();
        MediaController.PhotoEntry sPrimary = session.getPhoto(idx1, idx1.getAllMedia(), 0, null);
        MediaController.PhotoEntry sSd = session.getPhoto(idx1, idx1.getAllMedia(), 1, null);
        assertNotNull(sPrimary);
        assertNotNull(sSd);
        assertFalse(sPrimary.isVideo);
        session.pin(sPrimary);
        session.pin(sSd);

        // onItemUpdated must propagate isVideo changes.
        MediaController.PhotoEntry updatedPrimary = entry(10, true);
        updatedPrimary.mediaStoreUri = primary.mediaStoreUri;
        updatedPrimary.duration = 42;
        session.onItemUpdated(updatedPrimary);
        assertTrue("Session.onItemUpdated must update isVideo", sPrimary.isVideo);
        assertEquals(42, sPrimary.duration);

        // Now sd-card DB version changes from v1 -> v2 (IDs can be reused), while external_primary stays v1.
        MediaController.PhotoEntry sdReused = entry(20, true);
        sdReused.mediaStoreUri = Uri.parse("content://media/sd-card/video/media/20");
        sdReused.path = "/sd/new_video_20.mp4";
        PagedGalleryIndex idx2 = index(primary, sdReused);
        HashMap<String, PagedGalleryIndex.VolumeCheckpoint> cp2 = new HashMap<>();
        cp2.put("external_primary", new PagedGalleryIndex.VolumeCheckpoint("v1", 10L));
        cp2.put("sd-card", new PagedGalleryIndex.VolumeCheckpoint("v2", 1L));
        setField(idx2, "volumeCheckpoints", cp2);

        MediaController.PhotoEntry primaryAfter = session.getPhoto(idx2, idx2.getAllMedia(), 0, null);
        MediaController.PhotoEntry sdAfter = session.getPhoto(idx2, idx2.getAllMedia(), 1, null);
        assertSame("Untouched volume pinned entry must be preserved", sPrimary, primaryAfter);
        assertNotSame("DB version change must invalidate cached/pinned entries for that volume", sSd, sdAfter);
        assertEquals("/sd/new_video_20.mp4", sdAfter.path);
        assertTrue(sdAfter.isVideo);

        session.close();
    }

    @Test
    public void sessionBoundsNonSelectedPinnedEntriesAndTrimsOnMemoryPressure() throws Exception {
        MediaController.PhotoEntry[] entries = new MediaController.PhotoEntry[100];
        for (int i = 0; i < entries.length; i++) {
            entries[i] = entry(1000 - i, false);
        }
        PagedGalleryIndex idx = index(entries);
        setStatic("sharedIndex", idx);

        PagedGalleryIndex.Session session = idx.createSession();
        // Explicitly pin (select) entry 0.
        MediaController.PhotoEntry selected = session.getPhoto(idx, idx.getAllMedia(), 0, null);
        selected.caption = "Selected";
        session.pin(selected);

        // Pin then unpin 80 edited entries (non-selected edited entries should be capped at 64).
        for (int i = 1; i <= 80; i++) {
            MediaController.PhotoEntry edited = session.getPhoto(idx, idx.getAllMedia(), i, null);
            edited.caption = "Draft " + i;
            session.pin(edited);
            session.unpin(edited);
        }
        assertTrue("Non-selected pinned entries must be bounded (1 selected + <=64 non-selected), got " + session.pinnedCount(),
                session.pinnedCount() <= 1 + PagedGalleryIndex.Session.MAX_NON_SELECTED_PINNED_ENTRIES);
        assertSame("Explicitly selected entry must remain pinned", selected, session.getCachedPhoto(idx, idx.getAllMedia(), 0));

        // Simulate critical memory trim while gallery is visible: evicts non-selected pinned entries, keeps selected.
        PagedGalleryIndex.Listener visibleListener = new PagedGalleryIndex.Listener() {
            @Override public void onIndexReady(PagedGalleryIndex index) {}
            @Override public void onPageReady() {}
            @Override public boolean isGalleryVisible() { return true; }
        };
        PagedGalleryIndex.requestShared(context, visibleListener);
        try {
            PagedGalleryIndex.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL);
            assertEquals("Critical memory trim must evict non-selected pinned entries while preserving selected", 1, session.pinnedCount());
            assertSame(selected, session.getCachedPhoto(idx, idx.getAllMedia(), 0));
        } finally {
            PagedGalleryIndex.removeSharedListener(visibleListener);
            session.close();
        }
    }

    @Test
    public void photoKeySeparatesIdenticalIdsAcrossVolumes() throws Exception {
        MediaController.PhotoEntry primary = entry(42, false);
        MediaController.PhotoEntry sd1 = entry(42, false);
        sd1.mediaStoreUri = Uri.parse("content://media/abcd-1234/images/media/42");
        MediaController.PhotoEntry sd2 = entry(42, false);
        sd2.mediaStoreUri = Uri.parse("content://media/efgh-5678/images/media/42");

        Integer kPrimary = PagedGalleryIndex.photoKey(primary);
        Integer kSd1 = PagedGalleryIndex.photoKey(sd1);
        Integer kSd2 = PagedGalleryIndex.photoKey(sd2);

        assertEquals(Integer.valueOf(42), kPrimary);
        assertNotNull(kSd1);
        assertNotNull(kSd2);
        assertNotEquals("Same numeric ID on SD card must not collide with primary volume", kPrimary, kSd1);
        assertNotEquals("Same numeric ID on two different SD cards must not collide", kSd1, kSd2);
        assertNotEquals(Integer.valueOf(-1), kSd1);
        assertNotEquals(Integer.valueOf(0), kSd1);

        PagedGalleryIndex idx = index(primary, sd1);
        assertEquals(kPrimary, idx.getPhotoKey(idx.getAllMedia(), 0));
        assertEquals(kSd1, idx.getPhotoKey(idx.getAllMedia(), 1));
    }

    @Test
    public void sdCardPhotoKeySelectionRoundTripAndNullGuard() throws Exception {
        MediaController.PhotoEntry primary = entry(42, false);
        MediaController.PhotoEntry sd = entry(42, false);
        sd.mediaStoreUri = Uri.parse("content://media/abcd-1234/images/media/42");
        sd.path = "/storage/abcd-1234/DCIM/42.jpg";

        PagedGalleryIndex idx = index(primary, sd);
        Integer kPrimary = PagedGalleryIndex.photoKey(primary);
        Integer kSd = PagedGalleryIndex.photoKey(sd);
        assertNotNull(kPrimary);
        assertNotNull(kSd);
        assertNotEquals(kPrimary, kSd);
        assertEquals(kSd, idx.getPhotoKey(idx.getAllMedia(), 1));
        assertNull(PagedGalleryIndex.photoKey((MediaController.PhotoEntry) null));

        // Simulate PhotoPickerActivity / ChatAttachAlertPhotoLayoutPreview selection toggle round-trip.
        HashMap<Object, Object> selectedPhotos = new HashMap<>();
        ArrayList<Object> selectedPhotosOrder = new ArrayList<>();

        // Select both primary and SD entries sharing raw imageId=42.
        selectedPhotos.put(kPrimary, primary);
        selectedPhotosOrder.add(kPrimary);
        selectedPhotos.put(kSd, sd);
        selectedPhotosOrder.add(kSd);

        assertEquals(2, selectedPhotos.size());
        assertEquals(2, selectedPhotosOrder.size());
        assertSame(primary, selectedPhotos.get(idx.getPhotoKey(idx.getAllMedia(), 0)));
        assertSame(sd, selectedPhotos.get(idx.getPhotoKey(idx.getAllMedia(), 1)));

        // Uncheck SD entry using photoKey: must remove only SD entry, never touch primary.
        Object sdKey = PagedGalleryIndex.photoKey(sd);
        int orderIdx = selectedPhotosOrder.indexOf(sdKey);
        assertEquals(1, orderIdx);
        selectedPhotosOrder.remove(orderIdx);
        selectedPhotos.remove(sdKey);
        assertEquals(1, selectedPhotos.size());
        assertTrue(selectedPhotos.containsKey(kPrimary));
        assertFalse(selectedPhotos.containsKey(kSd));

        // Re-check SD entry: must re-add under composite key, never create duplicate raw-ID entry.
        selectedPhotos.put(sdKey, sd);
        selectedPhotosOrder.add(sdKey);
        assertEquals(2, selectedPhotosOrder.size());
        assertEquals(1, selectedPhotosOrder.indexOf(sdKey));
        assertFalse("Raw imageId must only appear once (for primary)", selectedPhotosOrder.indexOf(42) != selectedPhotosOrder.lastIndexOf(42));
    }

    @Test
    public void adoptCachedEntriesSkipsVolumesWithChangedOrMissingDbVersion() throws Exception {
        MediaController.PhotoEntry oldPrimary = entry(10, false);
        oldPrimary.path = "/primary/old_10.jpg";
        MediaController.PhotoEntry oldSd = entry(20, false);
        oldSd.mediaStoreUri = Uri.parse("content://media/sd-card/images/media/20");
        oldSd.path = "/sd/stale_20.jpg";

        PagedGalleryIndex oldIdx = index(oldPrimary, oldSd);
        HashMap<String, PagedGalleryIndex.VolumeCheckpoint> oldCp = new HashMap<>();
        oldCp.put("external_primary", new PagedGalleryIndex.VolumeCheckpoint("v1", 10L));
        oldCp.put("sd-card", new PagedGalleryIndex.VolumeCheckpoint("v1", 5L));
        setField(oldIdx, "volumeCheckpoints", oldCp);

        // New index after sd-card DB rebuild (v1 -> v2) where _ID=20 was reused for a different file.
        MediaController.PhotoEntry newPrimary = entry(10, false);
        MediaController.PhotoEntry newSdReused = entry(20, false);
        newSdReused.mediaStoreUri = Uri.parse("content://media/sd-card/images/media/20");
        PagedGalleryIndex rebuilt = index(newPrimary, newSdReused);
        field(rebuilt, "cache", LinkedHashMap.class).clear();
        HashMap<String, PagedGalleryIndex.VolumeCheckpoint> newCp = new HashMap<>();
        newCp.put("external_primary", new PagedGalleryIndex.VolumeCheckpoint("v1", 10L));
        newCp.put("sd-card", new PagedGalleryIndex.VolumeCheckpoint("v2", 1L));
        setField(rebuilt, "volumeCheckpoints", newCp);

        rebuilt.adoptCachedEntries(oldIdx);

        assertSame("Same DB version volume should adopt cached entry",
                oldPrimary, rebuilt.getCachedPhoto(rebuilt.getAllMedia(), 0));
        assertNull("Changed DB version volume must NOT adopt stale cached entry for reused _ID",
                rebuilt.getCachedPhoto(rebuilt.getAllMedia(), 1));

        // A mass rename can change generation without replacing the database.
        field(rebuilt, "cache", LinkedHashMap.class).clear();
        newCp.put("external_primary", new PagedGalleryIndex.VolumeCheckpoint("v1", 12L));
        rebuilt.adoptCachedEntries(oldIdx);
        assertNull(rebuilt.getCachedPhoto(rebuilt.getAllMedia(), 0));

        // Missing checkpoint in rebuilt index must also refuse adoption.
        PagedGalleryIndex rebuiltMissingCp = index(newPrimary, newSdReused);
        field(rebuiltMissingCp, "cache", LinkedHashMap.class).clear();
        setField(rebuiltMissingCp, "volumeCheckpoints", null);
        rebuiltMissingCp.adoptCachedEntries(oldIdx);
        assertNull(rebuiltMissingCp.getCachedPhoto(rebuiltMissingCp.getAllMedia(), 0));
        assertNull(rebuiltMissingCp.getCachedPhoto(rebuiltMissingCp.getAllMedia(), 1));
    }

    @Test
    public void preparedRemovalCannotCrossIndexesWithEqualStructuralVersion() throws Exception {
        PagedGalleryIndex old = index(entry(20, false), entry(10, false));
        PagedGalleryIndex replacement = index(entry(10, false), entry(20, false));
        Object prepared = old.prepareRemoval("external_primary", 20);
        assertNotNull(prepared);
        assertFalse((Boolean) invoke(replacement, "applyPreparedRemoval", prepared));
        assertEquals(1, replacement.findPosition(replacement.getAllMedia(), entry(20, false)));
        assertEquals(2, old.getAllMedia().size());
    }

    @Test
    public void selectionSurvivesQuickPreviewAndDropsDeletedOrReusedRowsOnly() throws Exception {
        MediaController.PhotoEntry primary = entry(42, false);
        MediaController.PhotoEntry sd = entry(42, false);
        sd.mediaStoreUri = Uri.parse("content://media/abcd-1234/images/media/42");
        MediaController.PhotoEntry camera = entry(-3, false);
        camera.mediaStoreUri = null;
        PagedGalleryIndex.Session session = new PagedGalleryIndex.Session();
        HashMap<Object, Object> selected = new HashMap<>();
        ArrayList<Object> order = new ArrayList<>();
        for (MediaController.PhotoEntry photo : Arrays.asList(sd, camera, primary)) {
            Integer key = PagedGalleryIndex.photoKey(photo);
            selected.put(key, photo);
            order.add(key);
            session.pin(photo);
        }
        PagedGalleryIndex quick = index(primary);
        setField(quick, "partial", true);
        assertFalse(session.reconcileSelection(quick, selected, order));
        assertEquals(3, order.size());

        PagedGalleryIndex full = index(primary);
        HashMap<String, PagedGalleryIndex.VolumeCheckpoint> versions = new HashMap<>();
        versions.put("external_primary", new PagedGalleryIndex.VolumeCheckpoint("v1", 10L));
        setField(full, "volumeCheckpoints", versions);
        assertTrue(session.reconcileSelection(full, selected, order));
        session.onIndexUpdated(full);
        assertEquals(Arrays.asList(-3, 42), order);
        assertSame(primary, selected.get(42));
        assertEquals(2, session.pinnedCount());

        PagedGalleryIndex replaced = index(entry(42, false));
        HashMap<String, PagedGalleryIndex.VolumeCheckpoint> next = new HashMap<>();
        next.put("external_primary", new PagedGalleryIndex.VolumeCheckpoint("v2", 1L));
        setField(replaced, "volumeCheckpoints", next);
        assertTrue(session.reconcileSelection(replaced, selected, order));
        assertEquals(Arrays.asList(-3), order);
        assertSame(camera, selected.get(-3));
        session.close();
    }

    @Test
    public void massDeletionSuppressesPerItemSpamAndRebuildsAboveThreshold() throws Exception {
        // 1. Medium batch (150 deleted, > 128 and <= 2048): batch removal + single pagedGalleryIndexDidLoad, 0 per-item spam.
        MediaController.PhotoEntry[] mediumEntries = new MediaController.PhotoEntry[160];
        for (int i = 0; i < 160; i++) {
            mediumEntries[i] = entry(160 - i, false);
        }
        PagedGalleryIndex mediumIdx = index(mediumEntries);
        setField(mediumIdx, "volumeCheckpoints", null);
        setStatic("sharedIndex", mediumIdx);

        AtomicInteger deletedNotifs = new AtomicInteger();
        AtomicInteger didLoadNotifs = new AtomicInteger();
        AtomicReference<Object[]> batchArgs = new AtomicReference<>();
        NotificationCenter.NotificationCenterDelegate delegate = (id, account, args) -> {
            if (id == NotificationCenter.pagedGalleryItemDeleted) {
                deletedNotifs.incrementAndGet();
            } else if (id == NotificationCenter.pagedGalleryIndexDidLoad) {
                batchArgs.set(args);
                didLoadNotifs.incrementAndGet();
            }
        };
        NotificationCenter.getGlobalInstance().addObserver(delegate, NotificationCenter.pagedGalleryItemDeleted);
        NotificationCenter.getGlobalInstance().addObserver(delegate, NotificationCenter.pagedGalleryIndexDidLoad);
        try {
            ContentProvider mediumProvider = new ContentProvider() {
                @Override public boolean onCreate() { return true; }
                @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
                    MatrixCursor c = new MatrixCursor(projection);
                    // Only IDs 1..10 remain; 150 items were deleted.
                    for (int id = 1; id <= 10; id++) {
                        if (projection.length == 2) {
                            c.addRow(new Object[]{id, "external_primary"});
                        } else {
                            c.addRow(new Object[]{id});
                        }
                    }
                    return c;
                }
                @Override public String getType(Uri uri) { return null; }
                @Override public Uri insert(Uri uri, ContentValues values) { return null; }
                @Override public int delete(Uri uri, String s, String[] a) { return 0; }
                @Override public int update(Uri uri, ContentValues v, String s, String[] a) { return 0; }
            };
            ShadowContentResolver.registerProviderInternal("media", mediumProvider);

            invoke(mediumIdx, "checkForMissedChanges", context);
            drainIndexBuildQueue();

            assertEquals("Medium deletion must apply batch removal", 10, mediumIdx.getAllMedia().size());
            assertEquals("Medium deletion (>128) must NOT spam per-item pagedGalleryItemDeleted", 0, deletedNotifs.get());
            assertEquals("Medium deletion (>128) must post a single pagedGalleryIndexDidLoad", 1, didLoadNotifs.get());

            assertSame(mediumIdx, batchArgs.get()[0]);
            assertTrue("The picker must consume the actual in-place batch event",
                    org.telegram.ui.Components.ChatAttachAlertPhotoLayout.shouldReloadOnIndexDidLoad(batchArgs.get(), mediumIdx));

            // 2. Large batch (2050 deleted, > 2048): triggers compact background rebuild instead of UI-thread removal loop.
            deletedNotifs.set(0);
            didLoadNotifs.set(0);
            MediaController.PhotoEntry[] largeEntries = new MediaController.PhotoEntry[2055];
            for (int i = 0; i < largeEntries.length; i++) {
                largeEntries[i] = entry(largeEntries.length - i, false);
            }
            PagedGalleryIndex largeIdx = index(largeEntries);
            setField(largeIdx, "volumeCheckpoints", null);
            setStatic("sharedIndex", largeIdx);
            setStatic("sharedDirty", false);
            // Set an active sharedSignal so triggerCompactBackgroundRebuild marks sharedDirty and schedules refresh without racing.
            setStatic("sharedSignal", new CancellationSignal());

            ContentProvider largeProvider = new ContentProvider() {
                @Override public boolean onCreate() { return true; }
                @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
                    MatrixCursor c = new MatrixCursor(projection);
                    // Only IDs 1..5 remain; 2050 items deleted (> 2048 threshold).
                    for (int id = 1; id <= 5; id++) {
                        if (projection.length == 2) {
                            c.addRow(new Object[]{id, "external_primary"});
                        } else {
                            c.addRow(new Object[]{id});
                        }
                    }
                    return c;
                }
                @Override public String getType(Uri uri) { return null; }
                @Override public Uri insert(Uri uri, ContentValues values) { return null; }
                @Override public int delete(Uri uri, String s, String[] a) { return 0; }
                @Override public int update(Uri uri, ContentValues v, String s, String[] a) { return 0; }
            };
            ShadowContentResolver.registerProviderInternal("media", largeProvider);

            invoke(largeIdx, "checkForMissedChanges", context);
            drainIndexBuildQueue();

            assertEquals("Large deletion (>2048) must NOT spam per-item pagedGalleryItemDeleted", 0, deletedNotifs.get());
            assertTrue("Large deletion (>2048) must trigger compact background rebuild", field(null, "sharedDirty", Boolean.class));
            assertEquals("Large deletion must not mutate old index synchronously on UI thread", 2055, largeIdx.getAllMedia().size());
        } finally {
            NotificationCenter.getGlobalInstance().removeObserver(delegate, NotificationCenter.pagedGalleryItemDeleted);
            NotificationCenter.getGlobalInstance().removeObserver(delegate, NotificationCenter.pagedGalleryIndexDidLoad);
            Runnable pending = field(null, "pendingSharedRefresh", Runnable.class);
            if (pending != null) {
                AndroidUtilities.cancelRunOnUIThread(pending);
                setStatic("pendingSharedRefresh", null);
            }
            setStatic("sharedSignal", null);
        }
    }

    @Test
    public void relocationStructuralVersionMismatchDefersCleanlyWithoutSyncRemoval() throws Exception {
        MediaController.PhotoEntry e1 = entry(30, false);
        e1.bucketId = 1;
        e1.dateTaken = 3000L;
        MediaController.PhotoEntry e2 = entry(20, false);
        e2.bucketId = 1;
        e2.dateTaken = 2000L;
        MediaController.PhotoEntry e3 = entry(10, false);
        e3.bucketId = 1;
        e3.dateTaken = 1000L;

        PagedGalleryIndex idx = index(e1, e2, e3);
        setStatic("sharedIndex", idx);

        // Prepare relocation removal for id=20 at structuralVersion=V.
        Object staleReloc = invoke(idx, "prepareRemoval", "external_primary", 20);
        assertNotNull(staleReloc);

        // Bump structuralVersion before applying relocation (simulating concurrent mutation).
        int beforeVersion = field(idx, "structuralVersion", Integer.class);
        setField(idx, "structuralVersion", beforeVersion + 1);

        MediaController.PhotoEntry relocated = entry(20, false);
        relocated.bucketId = 2;
        relocated.dateTaken = 4000L;

        AtomicInteger changedNotifs = new AtomicInteger();
        NotificationCenter.NotificationCenterDelegate delegate = (id, account, args) -> {
            if (id == NotificationCenter.pagedGalleryItemChanged) {
                changedNotifs.incrementAndGet();
            }
        };
        NotificationCenter.getGlobalInstance().addObserver(delegate, NotificationCenter.pagedGalleryItemChanged);
        try {
            Method applyRelocMethod = PagedGalleryIndex.class.getDeclaredMethod(
                    "applyRelocatedMediaEntry", MediaController.PhotoEntry.class, staleReloc.getClass());
            applyRelocMethod.setAccessible(true);
            boolean appliedImmediately = (Boolean) applyRelocMethod.invoke(idx, relocated, staleReloc);

            assertFalse("Stale PreparedRemoval must defer instead of synchronously mutating on UI thread", appliedImmediately);
            assertSame("Relocated bucket must not be created synchronously before background retry", idx.getAllMedia(), idx.findAlbum(2, false));
            assertEquals("No itemChanged notification before deferred retry completes", 0, changedNotifs.get());

            // Drain background retry queue and UI looper: removal + re-insertion should now complete cleanly.
            drainIndexBuildQueue();

            PagedGalleryIndex.Album relocatedAlbum = idx.findAlbum(2, false);
            assertNotSame("Relocated bucket must exist after deferred retry", idx.getAllMedia(), relocatedAlbum);
            assertEquals(2, relocatedAlbum.bucketId);
            assertEquals(1, relocatedAlbum.size());
            assertEquals(20, idx.getId(idx.getAllMedia(), 0));
            assertEquals(3, idx.getAllMedia().size());
            assertEquals("Deferred retry must emit pagedGalleryItemChanged once", 1, changedNotifs.get());
        } finally {
            NotificationCenter.getGlobalInstance().removeObserver(delegate, NotificationCenter.pagedGalleryItemChanged);
        }
    }

    private void drainIndexBuildQueue() throws Exception {
        DispatchQueue queue = field(null, "indexBuildQueue", DispatchQueue.class);
        CountDownLatch finished = new CountDownLatch(1);
        queue.postRunnable(finished::countDown);
        assertTrue("indexBuildQueue did not finish", finished.await(5, TimeUnit.SECONDS));
        shadowOf(Looper.getMainLooper()).idle();
    }
}
