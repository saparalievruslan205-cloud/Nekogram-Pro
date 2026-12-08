package tw.nekomimi.nekogram.helpers;

import android.app.Application;
import android.content.Context;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.telegram.messenger.ApplicationLoader;

import tw.nekomimi.nekogram.NekoConfig;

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
}
