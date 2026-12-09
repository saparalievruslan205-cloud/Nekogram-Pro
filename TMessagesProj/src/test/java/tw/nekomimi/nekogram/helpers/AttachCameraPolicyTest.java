package tw.nekomimi.nekogram.helpers;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;
import org.telegram.messenger.ApplicationLoader;

import tw.nekomimi.nekogram.NekoConfig;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, manifest = Config.NONE, application = Application.class)
public class AttachCameraPolicyTest {

    private Context previousContext;

    @Before
    public void setUp() {
        previousContext = ApplicationLoader.applicationContext;
        Application app = RuntimeEnvironment.getApplication();
        ApplicationLoader.applicationContext = app;
        app.getSharedPreferences("nekoconfig", Context.MODE_PRIVATE).edit().clear().commit();
        NekoConfig.loadConfig(false);
        SharedPreferences nekoPrefs = ReflectionHelpers.getStaticField(NekoConfig.class, "preferences");
        if (nekoPrefs != null) {
            nekoPrefs.edit().clear().commit();
        }
        NekoConfig.importConfigs("{}");
    }

    @After
    public void tearDown() {
        if (ApplicationLoader.applicationContext != null) {
            ApplicationLoader.applicationContext
                    .getSharedPreferences("nekoconfig", Context.MODE_PRIVATE)
                    .edit()
                    .clear()
                    .commit();
            NekoConfig.importConfigs("{}");
        }
        ApplicationLoader.applicationContext = previousContext;
    }

    @Test
    public void disableInstantCameraDefaultsToTrueOnCleanInstallAndUntouchedUpgrade() {
        assertTrue(AttachCameraPolicy.DEFAULT_DISABLE_INSTANT_CAMERA);
        assertTrue(AttachCameraPolicy.resolveDisableInstantCamera(false, false));
        assertTrue(AttachCameraPolicy.resolveDisableInstantCamera(false, true));
        assertTrue(NekoConfig.disableInstantCamera);
    }

    @Test
    public void disableInstantCameraPreservesExplicitUserChoiceAndRoundTripsBackup() {
        assertFalse(AttachCameraPolicy.resolveDisableInstantCamera(true, false));
        assertTrue(AttachCameraPolicy.resolveDisableInstantCamera(true, true));

        NekoConfig.toggleDisableInstantCamera();
        assertFalse(NekoConfig.disableInstantCamera);

        NekoConfig.loadConfig(true);
        assertFalse(NekoConfig.disableInstantCamera);

        String exported = NekoConfig.exportConfigs();
        assertTrue(exported.contains("\"disableInstantCamera\":false"));

        // Importing an empty backup (without the key) restores the Pro default (true).
        NekoConfig.importConfigs("{}");
        assertTrue(NekoConfig.disableInstantCamera);

        // Importing a backup with an explicit false restores false.
        NekoConfig.importConfigs(exported);
        assertFalse(NekoConfig.disableInstantCamera);
    }

    @Test
    public void autoStartGalleryCameraIsStrictlyBlockedWhenDisabled() {
        assertFalse(AttachCameraPolicy.shouldAutoStartGalleryCamera(true, true, true));
        assertFalse(AttachCameraPolicy.shouldAutoStartGalleryCamera(true, true, false));
        assertFalse(AttachCameraPolicy.shouldAutoStartGalleryCamera(false, false, true));
        assertFalse(AttachCameraPolicy.shouldAutoStartGalleryCamera(true, false, false));

        assertTrue(AttachCameraPolicy.shouldAutoStartGalleryCamera(true, false, true));
    }

    @Test
    public void cameraTileInGridIsHiddenWhenInstantCameraDisabled() {
        assertFalse(AttachCameraPolicy.shouldShowCameraTileInGrid(true, true));
        assertFalse(AttachCameraPolicy.shouldShowCameraTileInGrid(false, false));
        assertFalse(AttachCameraPolicy.shouldShowCameraTileInGrid(false, true));
        assertTrue(AttachCameraPolicy.shouldShowCameraTileInGrid(true, false));
    }

    @Test
    public void bottomBarCameraButtonShownOnlyWhenDisabledAndBottomBarHasGallery() {
        assertTrue(AttachCameraPolicy.shouldShowBottomBarCameraButton(true, true, true, true));

        assertFalse(AttachCameraPolicy.shouldShowBottomBarCameraButton(false, true, true, true));
        assertFalse(AttachCameraPolicy.shouldShowBottomBarCameraButton(true, false, true, true));
        assertFalse(AttachCameraPolicy.shouldShowBottomBarCameraButton(true, true, false, true));
        assertFalse(AttachCameraPolicy.shouldShowBottomBarCameraButton(true, true, true, false));
    }

    @Test
    public void floatingCameraButtonActsStrictlyAsFallbackWhenBottomBarUnavailable() {
        // Hidden in normal chat attach where Camera lives in bottom bar.
        assertFalse(AttachCameraPolicy.shouldShowFloatingCameraButton(true, true, true, true, false, false));

        // Shown in avatar/photo picker modes where bottom bar is hidden.
        assertTrue(AttachCameraPolicy.shouldShowFloatingCameraButton(true, true, false, false, false, false));
        assertTrue(AttachCameraPolicy.shouldShowFloatingCameraButton(true, true, false, true, false, false));
        assertTrue(AttachCameraPolicy.shouldShowFloatingCameraButton(true, true, true, false, false, false));

        // Hidden when items are selected, camera is already open, needCamera is false, or instant camera is on.
        assertFalse(AttachCameraPolicy.shouldShowFloatingCameraButton(true, true, false, false, true, false));
        assertFalse(AttachCameraPolicy.shouldShowFloatingCameraButton(true, true, false, false, false, true));
        assertFalse(AttachCameraPolicy.shouldShowFloatingCameraButton(false, true, false, false, false, false));
        assertFalse(AttachCameraPolicy.shouldShowFloatingCameraButton(true, false, false, false, false, false));
    }

    @Test
    public void positionZeroLongClickSelectsPhotoWhenCameraTileAbsent() {
        // No camera tile (disableInstantCamera == true): position 0 is the first photo!
        assertFalse(AttachCameraPolicy.shouldHandleLongClickAsExternalCamera(0, false, true));
        assertFalse(AttachCameraPolicy.shouldHandleLongClickAsExternalCamera(1, false, true));

        // Camera tile present in main gallery album: position 0 opens external system camera.
        assertTrue(AttachCameraPolicy.shouldHandleLongClickAsExternalCamera(0, true, true));
        assertFalse(AttachCameraPolicy.shouldHandleLongClickAsExternalCamera(1, true, true));
        assertFalse(AttachCameraPolicy.shouldHandleLongClickAsExternalCamera(0, true, false));
    }

    @Test
    public void releaseOnCloseAndGalleryPermissionBadgeMatchDisableInstantCamera() {
        assertTrue(AttachCameraPolicy.shouldReleaseCameraOnClose(true));
        assertFalse(AttachCameraPolicy.shouldReleaseCameraOnClose(false));

        assertFalse(AttachCameraPolicy.shouldRequireCameraPermissionForGalleryBadge(true));
        assertTrue(AttachCameraPolicy.shouldRequireCameraPermissionForGalleryBadge(false));
    }

    @Test
    public void disableInstantCameraMigrationPreservesLegacyBehaviorForUpgrades() {
        // Fresh install without stored key -> true
        assertTrue(AttachCameraPolicy.resolveDisableInstantCamera(false, false, false));
        // Upgrade from older version without stored key -> false (legacy default)
        assertFalse(AttachCameraPolicy.resolveDisableInstantCamera(false, false, true));
        // Explicit user choice always wins
        assertTrue(AttachCameraPolicy.resolveDisableInstantCamera(true, true, true));
        assertFalse(AttachCameraPolicy.resolveDisableInstantCamera(true, false, false));

        // End-to-end NekoConfig upgrade simulation: other keys exist, disableInstantCamera absent
        SharedPreferences nekoPrefs = ReflectionHelpers.getStaticField(NekoConfig.class, "preferences");
        nekoPrefs.edit()
                .clear()
                .putBoolean("askBeforeCall", true)
                .commit();
        NekoConfig.loadConfig(true);
        assertFalse(NekoConfig.disableInstantCamera);
        assertTrue(nekoPrefs.contains(AttachCameraPolicy.PREF_KEY_DISABLE_INSTANT_CAMERA));
    }

    @Test
    public void adapterPositionMappingIsConsistentAcrossAllGridCombinations() {
        final int itemsPerRow = 3;

        // 1. No camera tile, no avatar constructor (e.g. non-gallery album or instant camera disabled)
        assertEquals(0, AttachCameraPolicy.mapAdapterPositionToPhotoIndex(0, false, false, itemsPerRow, false));
        assertEquals(1, AttachCameraPolicy.mapAdapterPositionToPhotoIndex(1, false, false, itemsPerRow, false));
        assertEquals(5, AttachCameraPolicy.mapAdapterPositionToPhotoIndex(5, false, false, itemsPerRow, false));
        assertFalse(AttachCameraPolicy.isAvatarConstructorPosition(0, false, false, itemsPerRow, false));

        // 2. No camera tile, WITH avatar constructor -> pos 0 is constructor, pos 1 is photo 0
        assertTrue(AttachCameraPolicy.isAvatarConstructorPosition(0, false, false, itemsPerRow, true));
        assertEquals(-1, AttachCameraPolicy.mapAdapterPositionToPhotoIndex(0, false, false, itemsPerRow, true));
        assertEquals(0, AttachCameraPolicy.mapAdapterPositionToPhotoIndex(1, false, false, itemsPerRow, true));
        assertEquals(1, AttachCameraPolicy.mapAdapterPositionToPhotoIndex(2, false, false, itemsPerRow, true));

        // 3. Camera tile WITHOUT space row, no avatar constructor -> pos 0 is camera, pos 1 is photo 0
        assertEquals(-1, AttachCameraPolicy.mapAdapterPositionToPhotoIndex(0, true, false, itemsPerRow, false));
        assertEquals(0, AttachCameraPolicy.mapAdapterPositionToPhotoIndex(1, true, false, itemsPerRow, false));
        assertEquals(1, AttachCameraPolicy.mapAdapterPositionToPhotoIndex(2, true, false, itemsPerRow, false));

        // 4. Camera tile WITH space row (pos 3), no avatar constructor -> pos 0 camera, 1->0, 2->1, 3 space, 4->2, 5->3
        assertEquals(-1, AttachCameraPolicy.mapAdapterPositionToPhotoIndex(0, true, true, itemsPerRow, false));
        assertEquals(0, AttachCameraPolicy.mapAdapterPositionToPhotoIndex(1, true, true, itemsPerRow, false));
        assertEquals(1, AttachCameraPolicy.mapAdapterPositionToPhotoIndex(2, true, true, itemsPerRow, false));
        assertEquals(-1, AttachCameraPolicy.mapAdapterPositionToPhotoIndex(3, true, true, itemsPerRow, false));
        assertEquals(2, AttachCameraPolicy.mapAdapterPositionToPhotoIndex(4, true, true, itemsPerRow, false));
        assertEquals(3, AttachCameraPolicy.mapAdapterPositionToPhotoIndex(5, true, true, itemsPerRow, false));

        // 5. Camera tile WITH space row (pos 3) AND avatar constructor -> pos 0 camera, pos 1 constructor, pos 2->0, pos 3 space, pos 4->1
        assertEquals(-1, AttachCameraPolicy.mapAdapterPositionToPhotoIndex(0, true, true, itemsPerRow, true));
        assertTrue(AttachCameraPolicy.isAvatarConstructorPosition(1, true, true, itemsPerRow, true));
        assertEquals(-1, AttachCameraPolicy.mapAdapterPositionToPhotoIndex(1, true, true, itemsPerRow, true));
        assertEquals(0, AttachCameraPolicy.mapAdapterPositionToPhotoIndex(2, true, true, itemsPerRow, true));
        assertEquals(-1, AttachCameraPolicy.mapAdapterPositionToPhotoIndex(3, true, true, itemsPerRow, true));
        assertEquals(1, AttachCameraPolicy.mapAdapterPositionToPhotoIndex(4, true, true, itemsPerRow, true));
        assertEquals(2, AttachCameraPolicy.mapAdapterPositionToPhotoIndex(5, true, true, itemsPerRow, true));
    }
}
