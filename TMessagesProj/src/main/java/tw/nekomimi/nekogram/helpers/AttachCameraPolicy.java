package tw.nekomimi.nekogram.helpers;

/**
 * Pure policy decisions governing gallery camera auto-start, bottom-bar Camera button visibility,
 * fallback floating button visibility, camera release lifecycle, and grid index handling.
 */
public final class AttachCameraPolicy {

    public static final boolean DEFAULT_DISABLE_INSTANT_CAMERA = true;
    public static final String PREF_KEY_DISABLE_INSTANT_CAMERA = "disableInstantCamera";

    private AttachCameraPolicy() {
    }

    /**
     * Resolves {@code disableInstantCamera} preserving any explicitly saved user choice while
     * defaulting clean installs and untouched upgrades to {@code true}.
     */
    public static boolean resolveDisableInstantCamera(boolean hasStoredValue, boolean storedValue) {
        return hasStoredValue ? storedValue : DEFAULT_DISABLE_INSTANT_CAMERA;
    }

    /**
     * Whether opening/showing/resuming the attach gallery may touch {@code CameraController} or
     * create a {@code CameraView} automatically without an explicit tap on a Camera button.
     */
    public static boolean shouldAutoStartGalleryCamera(boolean needCamera, boolean disableInstantCamera, boolean inappCamera) {
        return needCamera && !disableInstantCamera && inappCamera;
    }

    /**
     * Whether position 0 of the gallery grid should reserve a live camera preview tile.
     */
    public static boolean shouldShowCameraTileInGrid(boolean needCamera, boolean disableInstantCamera) {
        return needCamera && !disableInstantCamera;
    }

    /**
     * Whether the bottom glass attach bar should display a dedicated "Camera" tab right next to
     * "Gallery".
     */
    public static boolean shouldShowBottomBarCameraButton(
            boolean needCamera,
            boolean disableInstantCamera,
            boolean typeButtonsAvailable,
            boolean galleryButtonVisible
    ) {
        return needCamera && disableInstantCamera && typeButtonsAvailable && galleryButtonVisible;
    }

    /**
     * Whether the fallback floating camera button over the gallery grid should be visible.
     * Hidden whenever the Camera button is available in the bottom tab bar, items are selected,
     * or the camera overlay is already open.
     */
    public static boolean shouldShowFloatingCameraButton(
            boolean needCamera,
            boolean disableInstantCamera,
            boolean typeButtonsAvailable,
            boolean galleryButtonInBottomBar,
            boolean hasSelectedItems,
            boolean cameraOpened
    ) {
        if (!needCamera || !disableInstantCamera || hasSelectedItems || cameraOpened) {
            return false;
        }
        return !shouldShowBottomBarCameraButton(needCamera, disableInstantCamera, typeButtonsAvailable, galleryButtonInBottomBar);
    }

    /**
     * Whether closing/hiding the in-app camera must immediately destroy {@code CameraView} and
     * release hardware camera resources (so system flashlight and other apps are not blocked).
     */
    public static boolean shouldReleaseCameraOnClose(boolean disableInstantCamera) {
        return disableInstantCamera;
    }

    /**
     * Whether long-clicking grid item {@code position} opens the external system camera instead of
     * starting multi-photo range selection.
     */
    public static boolean shouldHandleLongClickAsExternalCamera(
            int position,
            boolean adapterHasCameraSlot,
            boolean isGalleryAlbum
    ) {
        return position == 0 && adapterHasCameraSlot && isGalleryAlbum;
    }

    /**
     * Whether the Gallery tab error badge ("!") should require {@code CAMERA} permission.
     * When instant gallery camera is disabled, camera permission belongs solely to the Camera tab.
     */
    public static boolean shouldRequireCameraPermissionForGalleryBadge(boolean disableInstantCamera) {
        return !disableInstantCamera;
    }
}
