package org.telegram.messenger;

import android.app.Application;
import android.content.ComponentCallbacks2;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, manifest = Config.NONE, application = Application.class)
public class GalleryPickerPolicyTest {

    @Test
    public void imageLoaderTrimMemoryRespectsSeverityLevels() throws Exception {
        ImageLoader loader = allocateImageLoaderWithCaches();
        LruCache<BitmapDrawable> memCache = getCache(loader, "memCache");
        LruCache<BitmapDrawable> smallCache = getCache(loader, "smallImagesMemCache");
        LruCache<BitmapDrawable> wallpaperCache = getCache(loader, "wallpaperMemCache");
        LruCache<BitmapDrawable> lottieCache = getCache(loader, "lottieMemCache");

        BitmapDrawable d1 = new BitmapDrawable(RuntimeEnvironment.getApplication().getResources(), Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888));
        BitmapDrawable d2 = new BitmapDrawable(RuntimeEnvironment.getApplication().getResources(), Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888));
        memCache.put("a", d1);
        memCache.put("b", d2);
        smallCache.put("s1", d1);
        smallCache.put("s2", d2);
        wallpaperCache.put("w1", d1);
        lottieCache.put("l1", d1);

        // UI_HIDDEN must not evict wallpaper, lottie, or mem caches.
        loader.trimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN);
        assertNotNull(wallpaperCache.get("w1"));
        assertNotNull(lottieCache.get("l1"));
        assertEquals(2, memCache.size());
        assertEquals(2, smallCache.size());

        // BACKGROUND / RUNNING_LOW evicts lottie and halves mem caches, preserving wallpaper.
        loader.trimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND);
        assertNotNull(wallpaperCache.get("w1"));
        assertNull(lottieCache.get("l1"));
        assertEquals(1, memCache.size());
        assertEquals(1, smallCache.size());

        // RUNNING_CRITICAL / MODERATE clears everything including wallpaper.
        loader.trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL);
        assertNull(wallpaperCache.get("w1"));
        assertEquals(0, memCache.size());
        assertEquals(0, smallCache.size());
    }

    @Test
    public void deletePickedCacheFilesRemovesTempFilesAndIgnoresInvalidPaths() throws Exception {
        File dir = RuntimeEnvironment.getApplication().getCacheDir();
        File f1 = File.createTempFile("picked_test_1_", ".jpg", dir);
        File f2 = File.createTempFile("picked_test_2_", ".mp4", dir);
        assertTrue(f1.exists());
        assertTrue(f2.exists());

        MediaController.deletePickedCacheFiles(Arrays.asList(f1.getAbsolutePath(), null, "", f2.getAbsolutePath(), new File(dir, "missing_file.tmp").getAbsolutePath()));
        assertFalse(f1.exists());
        assertFalse(f2.exists());
    }

    @Test
    public void pickedFileSizeLimitUsesDefaultForInvalidAccount() {
        assertEquals(FileLoader.DEFAULT_MAX_FILE_SIZE, MediaController.getPickedFileSizeLimit(-1));
        assertEquals(FileLoader.DEFAULT_MAX_FILE_SIZE, MediaController.getPickedFileSizeLimit(UserConfig.MAX_ACCOUNT_COUNT + 1));
    }

    private static ImageLoader allocateImageLoaderWithCaches() throws Exception {
        Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
        Field theUnsafe = unsafeClass.getDeclaredField("theUnsafe");
        theUnsafe.setAccessible(true);
        Object unsafe = theUnsafe.get(null);
        Method allocateInstance = unsafeClass.getMethod("allocateInstance", Class.class);
        ImageLoader loader = (ImageLoader) allocateInstance.invoke(unsafe, ImageLoader.class);
        setField(loader, "memCache", new LruCache<BitmapDrawable>(2));
        setField(loader, "smallImagesMemCache", new LruCache<BitmapDrawable>(2));
        setField(loader, "wallpaperMemCache", new LruCache<BitmapDrawable>(2));
        setField(loader, "lottieMemCache", new LruCache<BitmapDrawable>(2));
        return loader;
    }

    @SuppressWarnings("unchecked")
    private static LruCache<BitmapDrawable> getCache(ImageLoader loader, String name) throws Exception {
        Field f = ImageLoader.class.getDeclaredField(name);
        f.setAccessible(true);
        return (LruCache<BitmapDrawable>) f.get(loader);
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }
}
