package org.telegram.messenger;

import android.app.Application;
import android.content.Context;
import android.database.MatrixCursor;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, manifest = Config.NONE, application = Application.class, shadows = {
        org.telegram.ui.Components.MediaPreviewLifecycleTest.ShadowLocaleController.class
})
public class GalleryPickerPolicyTest {

    private static final String[] PHOTO_COLUMNS = new String[] {
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.BUCKET_ID,
            MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Images.Media.DATA,
            MediaStore.Images.Media.DATE_MODIFIED,
            MediaStore.Images.Media.ORIENTATION,
            MediaStore.Images.Media.WIDTH,
            MediaStore.Images.Media.HEIGHT,
            MediaStore.Images.Media.SIZE
    };

    private static final String[] VIDEO_COLUMNS = new String[] {
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.BUCKET_ID,
            MediaStore.Video.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Video.Media.DATA,
            MediaStore.Video.Media.DATE_MODIFIED,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.WIDTH,
            MediaStore.Video.Media.HEIGHT,
            MediaStore.Video.Media.SIZE
    };

    private Context previousContext;
    private Handler previousHandler;

    @Before
    public void setUp() {
        previousContext = ApplicationLoader.applicationContext;
        previousHandler = ApplicationLoader.applicationHandler;
        Application app = RuntimeEnvironment.getApplication();
        ApplicationLoader.applicationContext = app;
        ApplicationLoader.applicationHandler = new Handler(Looper.getMainLooper());
        resetLegacyGalleryState();
    }

    @After
    public void tearDown() {
        resetLegacyGalleryState();
        ApplicationLoader.applicationContext = previousContext;
        ApplicationLoader.applicationHandler = previousHandler;
    }

    private void resetLegacyGalleryState() {
        MediaController.allMediaAlbumEntry = null;
        MediaController.allPhotosAlbumEntry = null;
        MediaController.allVideosAlbumEntry = null;
        MediaController.allMediaAlbums = new ArrayList<>();
        MediaController.allPhotoAlbums = new ArrayList<>();
        ReflectionHelpers.setStaticField(MediaController.class, "legacyAlbumsDirty", false);
        ReflectionHelpers.setStaticField(MediaController.class, "galleryLoadInProgress", false);
        ReflectionHelpers.setStaticField(MediaController.class, "galleryReloadPending", false);
        ArrayList<?> pending = ReflectionHelpers.getStaticField(MediaController.class, "pendingGalleryGuids");
        if (pending != null) {
            pending.clear();
        }
    }

    @Test
    public void shouldLoadLegacyGalleryPolicyChecksPermissionCacheAndDirty() {
        assertFalse(MediaController.shouldLoadLegacyGallery(false, false, false));
        assertFalse(MediaController.shouldLoadLegacyGallery(false, true, false));
        assertFalse(MediaController.shouldLoadLegacyGallery(true, true, false));

        assertTrue(MediaController.shouldLoadLegacyGallery(false, false, true));
        assertTrue(MediaController.shouldLoadLegacyGallery(false, true, true));
        assertFalse(MediaController.shouldLoadLegacyGallery(true, false, true));
        assertTrue(MediaController.shouldLoadLegacyGallery(true, true, true));
    }

    @Test
    public void dirtyFlagCausesLoadGalleryPhotosAlbumsToReloadInsteadOfReturningStaleCache() throws Exception {
        MediaController.PhotoEntry stalePhoto = new MediaController.PhotoEntry(1, 101, 1000L, "/sdcard/DCIM/Camera/stale.jpg", 0, 0, false, 100, 100, 100);
        MediaController.AlbumEntry staleAlbum = new MediaController.AlbumEntry(0, "All Media", stalePhoto);
        staleAlbum.addPhoto(stalePhoto);
        MediaController.allMediaAlbumEntry = staleAlbum;
        MediaController.allMediaAlbums = new ArrayList<>();
        MediaController.allMediaAlbums.add(staleAlbum);
        MediaController.allPhotoAlbums = new ArrayList<>();

        AtomicInteger cachedCallbacks = new AtomicInteger();
        NotificationCenter.NotificationCenterDelegate cachedObserver = (id, account, args) -> {
            if (id == NotificationCenter.albumsDidLoad && ((Integer) args[0]) == 77) {
                cachedCallbacks.incrementAndGet();
            }
        };
        NotificationCenter.getGlobalInstance().addObserver(cachedObserver, NotificationCenter.albumsDidLoad);
        try {
            // Clean cache returns immediately without starting background load.
            MediaController.loadGalleryPhotosAlbums(77);
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(1, cachedCallbacks.get());
            assertFalse((Boolean) ReflectionHelpers.getStaticField(MediaController.class, "galleryLoadInProgress"));
        } finally {
            NotificationCenter.getGlobalInstance().removeObserver(cachedObserver, NotificationCenter.albumsDidLoad);
        }

        // Mark dirty (e.g. MediaStore changed while shared PagedGalleryIndex was active).
        MediaController.markLegacyGalleryDirty();
        assertTrue(MediaController.isLegacyGalleryDirty());

        CountDownLatch reloadLatch = new CountDownLatch(1);
        NotificationCenter.NotificationCenterDelegate reloadObserver = (id, account, args) -> {
            if (id == NotificationCenter.albumsDidLoad && ((Integer) args[0]) == 78) {
                reloadLatch.countDown();
            }
        };
        NotificationCenter.getGlobalInstance().addObserver(reloadObserver, NotificationCenter.albumsDidLoad);
        try {
            int beforeGen = ReflectionHelpers.getStaticField(MediaController.class, "galleryLoadGeneration");
            MediaController.loadGalleryPhotosAlbums(78);
            int afterGen = ReflectionHelpers.getStaticField(MediaController.class, "galleryLoadGeneration");
            assertEquals("Dirty cache must trigger a new background load generation", beforeGen + 1, afterGen);
            assertFalse("Dirty flag must be cleared once reload starts", MediaController.isLegacyGalleryDirty());

            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (reloadLatch.getCount() > 0 && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle();
                Thread.sleep(10);
            }
            assertEquals("Reload should finish and broadcast albumsDidLoad", 0, reloadLatch.getCount());
        } finally {
            NotificationCenter.getGlobalInstance().removeObserver(reloadObserver, NotificationCenter.albumsDidLoad);
        }
    }

    @Test
    public void twoStageCursorCollectionLoadsInitialBatchThenExpandsUpToMaxLimit() {
        assertEquals(1000, MediaController.INITIAL_GALLERY_ENTRIES_PER_TYPE);
        assertEquals(5000, MediaController.MAX_GALLERY_ENTRIES_PER_TYPE);

        MatrixCursor photosStage1 = buildPhotoCursor(1200);
        MatrixCursor videosStage1 = buildVideoCursor(150);
        MediaController.GalleryBatchResult stage1 = MediaController.collectGalleryBatchFromCursors(
                photosStage1,
                videosStage1,
                MediaController.INITIAL_GALLERY_ENTRIES_PER_TYPE,
                "/sdcard/DCIM/Camera/",
                false,
                "All Photos",
                "All Media",
                "All Videos");
        assertNotNull(stage1.allPhotosAlbum);
        assertNotNull(stage1.allVideosAlbum);
        assertNotNull(stage1.allMediaAlbum);
        assertEquals(1000, stage1.allPhotosAlbum.photos.size());
        assertEquals(150, stage1.allVideosAlbum.photos.size());
        assertEquals(1150, stage1.allMediaAlbum.photos.size());
        assertTrue("Stage 1 must signal hasMore when cursor exceeds initial limit", stage1.hasMore);

        MatrixCursor photosStage2 = buildPhotoCursor(1200);
        MatrixCursor videosStage2 = buildVideoCursor(150);
        MediaController.GalleryBatchResult stage2 = MediaController.collectGalleryBatchFromCursors(
                photosStage2,
                videosStage2,
                MediaController.MAX_GALLERY_ENTRIES_PER_TYPE,
                "/sdcard/DCIM/Camera/",
                false,
                "All Photos",
                "All Media",
                "All Videos");
        assertEquals(1200, stage2.allPhotosAlbum.photos.size());
        assertEquals(150, stage2.allVideosAlbum.photos.size());
        assertEquals(1350, stage2.allMediaAlbum.photos.size());
        assertFalse("Stage 2 should not signal hasMore when all items fit within max limit", stage2.hasMore);
    }

    @Test
    public void twoStageCursorCollectionSkipsSecondStageForSmallLibrariesAndCapsAtMax() {
        MatrixCursor smallPhotos = buildPhotoCursor(25);
        MatrixCursor smallVideos = buildVideoCursor(10);
        MediaController.GalleryBatchResult smallResult = MediaController.collectGalleryBatchFromCursors(
                smallPhotos,
                smallVideos,
                MediaController.INITIAL_GALLERY_ENTRIES_PER_TYPE,
                "/sdcard/DCIM/Camera/",
                false,
                "All Photos",
                "All Media",
                "All Videos");
        assertEquals(35, smallResult.allMediaAlbum.photos.size());
        assertFalse(smallResult.hasMore);

        MatrixCursor hugePhotos = buildPhotoCursor(5200);
        MediaController.GalleryBatchResult cappedResult = MediaController.collectGalleryBatchFromCursors(
                hugePhotos,
                null,
                MediaController.MAX_GALLERY_ENTRIES_PER_TYPE,
                "/sdcard/DCIM/Camera/",
                false,
                "All Photos",
                "All Media",
                "All Videos");
        assertEquals(MediaController.MAX_GALLERY_ENTRIES_PER_TYPE, cappedResult.allPhotosAlbum.photos.size());
        assertEquals(MediaController.MAX_GALLERY_ENTRIES_PER_TYPE, cappedResult.allMediaAlbum.photos.size());
        assertTrue(cappedResult.hasMore);
    }

    private static MatrixCursor buildPhotoCursor(int count) {
        MatrixCursor cursor = new MatrixCursor(PHOTO_COLUMNS, count);
        for (int i = 0; i < count; i++) {
            int id = count - i;
            cursor.addRow(new Object[] {
                    id,
                    10,
                    "Camera",
                    "/sdcard/DCIM/Camera/IMG_" + id + ".jpg",
                    1_700_000_000L - i,
                    0,
                    1080,
                    1920,
                    102400L
            });
        }
        return cursor;
    }

    private static MatrixCursor buildVideoCursor(int count) {
        MatrixCursor cursor = new MatrixCursor(VIDEO_COLUMNS, count);
        for (int i = 0; i < count; i++) {
            int id = 100_000 + count - i;
            cursor.addRow(new Object[] {
                    id,
                    10,
                    "Camera",
                    "/sdcard/DCIM/Camera/VID_" + id + ".mp4",
                    1_700_000_000L - i,
                    5000L,
                    1080,
                    1920,
                    512000L
            });
        }
        return cursor;
    }
}
