package tw.nekomimi.nekogram.nexus.profile;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;

import androidx.annotation.ColorInt;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLog;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Isolated configuration and storage for Nexus Profile Studio.
 * Uses dedicated {@link SharedPreferences} ({@value #PREFS_NAME}) and stores custom
 * backdrop imagery under {@code <filesDir>/nexus_profile/backdrop.jpg}.
 */
public final class NexusProfileConfig {

    public static final String PREFS_NAME = "nexus_profile_config";

    private static final String KEY_ENABLED = "custom_backdrop_enabled";
    private static final String KEY_MODE = "backdrop_mode";
    private static final String KEY_BLUR_RADIUS = "blur_radius";
    private static final String KEY_DIM_ALPHA = "dim_alpha";
    private static final String KEY_LIQUID_GLASS_STRENGTH = "liquid_glass_strength";
    private static final String KEY_ADAPTIVE_BUTTONS = "adaptive_buttons_enabled";
    private static final String KEY_PALETTE_PRIMARY = "palette_primary";
    private static final String KEY_PALETTE_SECONDARY = "palette_secondary";
    private static final String KEY_PALETTE_ACCENT = "palette_accent";
    private static final String KEY_PALETTE_LIGHT = "palette_is_light";

    public static final boolean DEFAULT_ENABLED = false;
    public static final int MIN_BLUR_RADIUS = 0;
    public static final int MAX_BLUR_RADIUS = 25;
    public static final int DEFAULT_BLUR_RADIUS = 8;

    public static final int MIN_DIM_ALPHA = 0;
    public static final int MAX_DIM_ALPHA = 70;
    public static final int DEFAULT_DIM_ALPHA = 22;

    public static final int MIN_LIQUID_GLASS_STRENGTH = 0;
    public static final int MAX_LIQUID_GLASS_STRENGTH = 100;
    public static final int DEFAULT_LIQUID_GLASS_STRENGTH = 75;

    public static final boolean DEFAULT_ADAPTIVE_BUTTONS = true;
    public static final int MAX_IMPORT_DIMENSION = 1440;

    private static final String BACKDROP_DIR_NAME = "nexus_profile";
    private static final String BACKDROP_FILE_NAME = "backdrop.jpg";

    public enum BackdropMode {
        NONE(
                "NONE",
                NexusPaletteExtractor.DEFAULT_PRIMARY,
                NexusPaletteExtractor.DEFAULT_SECONDARY,
                NexusPaletteExtractor.DEFAULT_ACCENT,
                false,
                new int[]{0xFF1C2942, 0xFF2D436B, 0xFF162033}
        ),
        CUSTOM_IMAGE(
                "CUSTOM_IMAGE",
                NexusPaletteExtractor.DEFAULT_PRIMARY,
                NexusPaletteExtractor.DEFAULT_SECONDARY,
                NexusPaletteExtractor.DEFAULT_ACCENT,
                false,
                new int[]{0xFF1C2942, 0xFF2D436B, 0xFF162033}
        ),
        PRESET_AURORA(
                "PRESET_AURORA",
                0xFF0E2A3A,
                0xFF18666B,
                0xFF4FFFD1,
                false,
                new int[]{0xFF0A192F, 0xFF124E66, 0xFF2EC4B6, 0xFF7B2CBF}
        ),
        PRESET_MIDNIGHT_GLASS(
                "PRESET_MIDNIGHT_GLASS",
                0xFF11182E,
                0xFF22335C,
                0xFF6EA8FF,
                false,
                new int[]{0xFF090D1A, 0xFF162344, 0xFF27427A, 0xFF1A1F38}
        ),
        PRESET_SUNSET_SILK(
                "PRESET_SUNSET_SILK",
                0xFF5A2547,
                0xFFC95A52,
                0xFFFFAD66,
                false,
                new int[]{0xFF2B1331, 0xFF7B2D52, 0xFFD96459, 0xFFF2AE72}
        ),
        PRESET_WINTER_FROST(
                "PRESET_WINTER_FROST",
                0xFFBFD7EC,
                0xFFE4F0FA,
                0xFF3E84D6,
                true,
                new int[]{0xFFDCECF9, 0xFFB8D4EE, 0xFF8EB8E5, 0xFFEAF3FC}
        ),
        PRESET_CYBER_NEON(
                "PRESET_CYBER_NEON",
                0xFF1A0F33,
                0xFF47166B,
                0xFFFF49C1,
                false,
                new int[]{0xFF0C071A, 0xFF2E1059, 0xFF00C2FF, 0xFFFF2E9F}
        );

        public final String storageKey;
        @ColorInt public final int defaultPrimary;
        @ColorInt public final int defaultSecondary;
        @ColorInt public final int defaultAccent;
        public final boolean defaultLight;
        @ColorInt public final int[] gradientColors;

        BackdropMode(
                String storageKey,
                @ColorInt int defaultPrimary,
                @ColorInt int defaultSecondary,
                @ColorInt int defaultAccent,
                boolean defaultLight,
                @ColorInt int[] gradientColors) {
            this.storageKey = storageKey;
            this.defaultPrimary = defaultPrimary;
            this.defaultSecondary = defaultSecondary;
            this.defaultAccent = defaultAccent;
            this.defaultLight = defaultLight;
            this.gradientColors = gradientColors;
        }

        public boolean isPreset() {
            return this == PRESET_AURORA
                    || this == PRESET_MIDNIGHT_GLASS
                    || this == PRESET_SUNSET_SILK
                    || this == PRESET_WINTER_FROST
                    || this == PRESET_CYBER_NEON;
        }

        @NonNull
        public static BackdropMode fromKey(@Nullable String key) {
            if (key == null) {
                return NONE;
            }
            for (BackdropMode mode : values()) {
                if (mode.storageKey.equals(key)) {
                    return mode;
                }
            }
            return NONE;
        }

        @NonNull
        public static BackdropMode[] presets() {
            return new BackdropMode[]{
                    PRESET_AURORA,
                    PRESET_MIDNIGHT_GLASS,
                    PRESET_SUNSET_SILK,
                    PRESET_WINTER_FROST,
                    PRESET_CYBER_NEON
            };
        }
    }

    private static final Object LOCK = new Object();
    private static final AtomicLong CONFIG_VERSION = new AtomicLong(1L);

    @Nullable
    private static Context loadedContext;
    private static boolean loaded;

    private static volatile boolean customBackdropEnabled = DEFAULT_ENABLED;
    private static volatile BackdropMode backdropMode = BackdropMode.NONE;
    private static volatile int blurRadius = DEFAULT_BLUR_RADIUS;
    private static volatile int dimAlpha = DEFAULT_DIM_ALPHA;
    private static volatile int liquidGlassStrength = DEFAULT_LIQUID_GLASS_STRENGTH;
    private static volatile boolean adaptiveButtonsEnabled = DEFAULT_ADAPTIVE_BUTTONS;
    @ColorInt private static volatile int primaryColor = NexusPaletteExtractor.DEFAULT_PRIMARY;
    @ColorInt private static volatile int secondaryColor = NexusPaletteExtractor.DEFAULT_SECONDARY;
    @ColorInt private static volatile int accentColor = NexusPaletteExtractor.DEFAULT_ACCENT;
    private static volatile boolean isLightBackdrop = false;

    private NexusProfileConfig() {
    }

    public static long getConfigVersion() {
        return CONFIG_VERSION.get();
    }

    public static boolean isCustomBackdropEnabled() {
        ensureLoaded();
        if (!customBackdropEnabled) {
            return false;
        }
        BackdropMode mode = backdropMode;
        if (mode == BackdropMode.NONE) {
            return false;
        }
        if (mode == BackdropMode.CUSTOM_IMAGE) {
            return hasCustomBackdropFile();
        }
        return true;
    }

    public static boolean isCustomBackdropToggleOn() {
        ensureLoaded();
        return customBackdropEnabled;
    }

    public static void setCustomBackdropEnabled(boolean enabled) {
        synchronized (LOCK) {
            ensureLoadedLocked();
            customBackdropEnabled = enabled;
            if (enabled && backdropMode == BackdropMode.NONE) {
                if (hasCustomBackdropFile()) {
                    backdropMode = BackdropMode.CUSTOM_IMAGE;
                } else {
                    applyPresetPaletteLocked(BackdropMode.PRESET_AURORA);
                    backdropMode = BackdropMode.PRESET_AURORA;
                }
            }
            persistAllLocked();
            CONFIG_VERSION.incrementAndGet();
        }
    }

    @NonNull
    public static BackdropMode getBackdropMode() {
        ensureLoaded();
        return backdropMode;
    }

    public static void setBackdropMode(@NonNull BackdropMode mode) {
        synchronized (LOCK) {
            ensureLoadedLocked();
            backdropMode = mode;
            if (mode == BackdropMode.NONE) {
                customBackdropEnabled = false;
            } else {
                customBackdropEnabled = true;
                if (mode.isPreset()) {
                    applyPresetPaletteLocked(mode);
                }
            }
            persistAllLocked();
            CONFIG_VERSION.incrementAndGet();
        }
    }

    public static int getBlurRadius() {
        ensureLoaded();
        return blurRadius;
    }

    public static void setBlurRadius(int radius) {
        int clamped = clampBlurRadius(radius);
        synchronized (LOCK) {
            ensureLoadedLocked();
            if (blurRadius == clamped) {
                return;
            }
            blurRadius = clamped;
            SharedPreferences prefs = getPreferences();
            if (prefs != null) {
                prefs.edit().putInt(KEY_BLUR_RADIUS, clamped).apply();
            }
            CONFIG_VERSION.incrementAndGet();
        }
    }

    public static int getDimAlpha() {
        ensureLoaded();
        return dimAlpha;
    }

    public static void setDimAlpha(int percent) {
        int clamped = clampDimAlpha(percent);
        synchronized (LOCK) {
            ensureLoadedLocked();
            if (dimAlpha == clamped) {
                return;
            }
            dimAlpha = clamped;
            SharedPreferences prefs = getPreferences();
            if (prefs != null) {
                prefs.edit().putInt(KEY_DIM_ALPHA, clamped).apply();
            }
            CONFIG_VERSION.incrementAndGet();
        }
    }

    public static int getLiquidGlassStrength() {
        ensureLoaded();
        return liquidGlassStrength;
    }

    public static void setLiquidGlassStrength(int strength) {
        int clamped = clampLiquidGlassStrength(strength);
        synchronized (LOCK) {
            ensureLoadedLocked();
            if (liquidGlassStrength == clamped) {
                return;
            }
            liquidGlassStrength = clamped;
            SharedPreferences prefs = getPreferences();
            if (prefs != null) {
                prefs.edit().putInt(KEY_LIQUID_GLASS_STRENGTH, clamped).apply();
            }
            CONFIG_VERSION.incrementAndGet();
        }
    }

    public static boolean isAdaptiveButtonsEnabled() {
        ensureLoaded();
        return adaptiveButtonsEnabled;
    }

    public static void setAdaptiveButtonsEnabled(boolean enabled) {
        synchronized (LOCK) {
            ensureLoadedLocked();
            if (adaptiveButtonsEnabled == enabled) {
                return;
            }
            adaptiveButtonsEnabled = enabled;
            SharedPreferences prefs = getPreferences();
            if (prefs != null) {
                prefs.edit().putBoolean(KEY_ADAPTIVE_BUTTONS, enabled).apply();
            }
            CONFIG_VERSION.incrementAndGet();
        }
    }

    @ColorInt
    public static int getPrimaryColor() {
        ensureLoaded();
        return primaryColor;
    }

    @ColorInt
    public static int getSecondaryColor() {
        ensureLoaded();
        return secondaryColor;
    }

    @ColorInt
    public static int getAccentColor() {
        ensureLoaded();
        return accentColor;
    }

    public static boolean isLightBackdrop() {
        ensureLoaded();
        return isLightBackdrop;
    }

    public static boolean isEffectiveLightBackdrop() {
        ensureLoaded();
        return NexusPaletteExtractor.isEffectiveLightBackdrop(
                primaryColor, secondaryColor, isLightBackdrop, dimAlpha);
    }

    @NonNull
    public static NexusPaletteExtractor.PaletteResult getCachedPalette() {
        ensureLoaded();
        boolean effectiveLight = isEffectiveLightBackdrop();
        return NexusPaletteExtractor.buildResult(
                primaryColor,
                secondaryColor,
                accentColor,
                effectiveLight,
                liquidGlassStrength,
                adaptiveButtonsEnabled
        );
    }

    public static void setPalette(@ColorInt int primary, @ColorInt int secondary, @ColorInt int accent, boolean light) {
        synchronized (LOCK) {
            ensureLoadedLocked();
            primaryColor = primary;
            secondaryColor = secondary;
            accentColor = accent;
            isLightBackdrop = light;
            SharedPreferences prefs = getPreferences();
            if (prefs != null) {
                prefs.edit()
                        .putInt(KEY_PALETTE_PRIMARY, primary)
                        .putInt(KEY_PALETTE_SECONDARY, secondary)
                        .putInt(KEY_PALETTE_ACCENT, accent)
                        .putBoolean(KEY_PALETTE_LIGHT, light)
                        .apply();
            }
            CONFIG_VERSION.incrementAndGet();
        }
    }

    @NonNull
    public static File getCustomBackdropFile() {
        File root = ApplicationLoader.getFilesDirFixed();
        File dir = new File(root, BACKDROP_DIR_NAME);
        return new File(dir, BACKDROP_FILE_NAME);
    }

    public static boolean hasCustomBackdropFile() {
        try {
            File file = getCustomBackdropFile();
            return file.exists() && file.length() > 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Decodes a user-selected image URI with safe downsampling (&lt;= 1440px), persists it into
     * internal storage, extracts its adaptive palette, and activates {@link BackdropMode#CUSTOM_IMAGE}.
     * Must be called on a background thread.
     */
    @Nullable
    public static Bitmap importCustomBackdropImage(@NonNull Context context, @NonNull Uri uri) {
        Bitmap decoded = decodeSampledBitmap(context, uri, MAX_IMPORT_DIMENSION);
        if (decoded == null) {
            return null;
        }
        if (!saveCustomBackdropBitmap(decoded)) {
            decoded.recycle();
            return null;
        }
        return decoded;
    }

    /**
     * Saves the provided bitmap to internal storage, extracts its adaptive palette, and activates
     * {@link BackdropMode#CUSTOM_IMAGE}.
     */
    public static boolean saveCustomBackdropBitmap(@NonNull Bitmap bitmap) {
        if (bitmap.isRecycled() || bitmap.getWidth() <= 0 || bitmap.getHeight() <= 0) {
            return false;
        }
        File target = getCustomBackdropFile();
        File dir = target.getParentFile();
        if (dir != null && !dir.exists() && !dir.mkdirs()) {
            return false;
        }
        File tmp = new File(dir, BACKDROP_FILE_NAME + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)) {
                return false;
            }
            out.flush();
        } catch (Throwable e) {
            FileLog.e("NexusProfileConfig saveCustomBackdropBitmap failed", e);
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return false;
        }
        if (target.exists() && !target.delete()) {
            FileLog.e("NexusProfileConfig could not replace existing backdrop");
        }
        if (!tmp.renameTo(target)) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return false;
        }

        NexusPaletteExtractor.PaletteResult palette = NexusPaletteExtractor.extract(bitmap);
        synchronized (LOCK) {
            ensureLoadedLocked();
            customBackdropEnabled = true;
            backdropMode = BackdropMode.CUSTOM_IMAGE;
            primaryColor = palette.primaryColor;
            secondaryColor = palette.secondaryColor;
            accentColor = palette.accentColor;
            isLightBackdrop = palette.isLightBackdrop;
            persistAllLocked();
            CONFIG_VERSION.incrementAndGet();
        }
        return true;
    }

    @Nullable
    public static Bitmap loadCustomBackdropBitmap() {
        File file = getCustomBackdropFile();
        if (!file.exists() || file.length() <= 0) {
            return null;
        }
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                return null;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, MAX_IMPORT_DIMENSION);
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            return BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
        } catch (Throwable e) {
            FileLog.e("NexusProfileConfig loadCustomBackdropBitmap failed", e);
            return null;
        }
    }

    public static void resetToDefaults() {
        synchronized (LOCK) {
            ensureLoadedLocked();
            customBackdropEnabled = DEFAULT_ENABLED;
            backdropMode = BackdropMode.NONE;
            blurRadius = DEFAULT_BLUR_RADIUS;
            dimAlpha = DEFAULT_DIM_ALPHA;
            liquidGlassStrength = DEFAULT_LIQUID_GLASS_STRENGTH;
            adaptiveButtonsEnabled = DEFAULT_ADAPTIVE_BUTTONS;
            primaryColor = NexusPaletteExtractor.DEFAULT_PRIMARY;
            secondaryColor = NexusPaletteExtractor.DEFAULT_SECONDARY;
            accentColor = NexusPaletteExtractor.DEFAULT_ACCENT;
            isLightBackdrop = false;

            try {
                File file = getCustomBackdropFile();
                if (file.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    file.delete();
                }
            } catch (Throwable ignored) {
            }

            SharedPreferences prefs = getPreferences();
            if (prefs != null) {
                prefs.edit().clear().apply();
            }
            CONFIG_VERSION.incrementAndGet();
        }
    }

    public static int clampBlurRadius(int radius) {
        return Math.max(MIN_BLUR_RADIUS, Math.min(MAX_BLUR_RADIUS, radius));
    }

    public static int clampDimAlpha(int percent) {
        return Math.max(MIN_DIM_ALPHA, Math.min(MAX_DIM_ALPHA, percent));
    }

    public static int clampLiquidGlassStrength(int strength) {
        return Math.max(MIN_LIQUID_GLASS_STRENGTH, Math.min(MAX_LIQUID_GLASS_STRENGTH, strength));
    }

    public static void resetCacheForTesting() {
        synchronized (LOCK) {
            loaded = false;
            loadedContext = null;
            customBackdropEnabled = DEFAULT_ENABLED;
            backdropMode = BackdropMode.NONE;
            blurRadius = DEFAULT_BLUR_RADIUS;
            dimAlpha = DEFAULT_DIM_ALPHA;
            liquidGlassStrength = DEFAULT_LIQUID_GLASS_STRENGTH;
            adaptiveButtonsEnabled = DEFAULT_ADAPTIVE_BUTTONS;
            primaryColor = NexusPaletteExtractor.DEFAULT_PRIMARY;
            secondaryColor = NexusPaletteExtractor.DEFAULT_SECONDARY;
            accentColor = NexusPaletteExtractor.DEFAULT_ACCENT;
            isLightBackdrop = false;
            CONFIG_VERSION.incrementAndGet();
        }
    }

    private static void applyPresetPaletteLocked(@NonNull BackdropMode preset) {
        primaryColor = preset.defaultPrimary;
        secondaryColor = preset.defaultSecondary;
        accentColor = preset.defaultAccent;
        isLightBackdrop = preset.defaultLight;
    }

    private static void persistAllLocked() {
        SharedPreferences prefs = getPreferences();
        if (prefs == null) {
            return;
        }
        prefs.edit()
                .putBoolean(KEY_ENABLED, customBackdropEnabled)
                .putString(KEY_MODE, backdropMode.storageKey)
                .putInt(KEY_BLUR_RADIUS, blurRadius)
                .putInt(KEY_DIM_ALPHA, dimAlpha)
                .putInt(KEY_LIQUID_GLASS_STRENGTH, liquidGlassStrength)
                .putBoolean(KEY_ADAPTIVE_BUTTONS, adaptiveButtonsEnabled)
                .putInt(KEY_PALETTE_PRIMARY, primaryColor)
                .putInt(KEY_PALETTE_SECONDARY, secondaryColor)
                .putInt(KEY_PALETTE_ACCENT, accentColor)
                .putBoolean(KEY_PALETTE_LIGHT, isLightBackdrop)
                .apply();
    }

    private static void ensureLoaded() {
        Context context = ApplicationLoader.applicationContext;
        if (loaded && context == loadedContext) {
            return;
        }
        synchronized (LOCK) {
            ensureLoadedLocked();
        }
    }

    private static void ensureLoadedLocked() {
        Context context = ApplicationLoader.applicationContext;
        if (loaded && context == loadedContext) {
            return;
        }
        loadedContext = context;
        loaded = true;
        SharedPreferences prefs = getPreferences();
        if (prefs == null) {
            return;
        }
        try {
            customBackdropEnabled = prefs.getBoolean(KEY_ENABLED, DEFAULT_ENABLED);
            backdropMode = BackdropMode.fromKey(prefs.getString(KEY_MODE, BackdropMode.NONE.storageKey));
            blurRadius = clampBlurRadius(prefs.getInt(KEY_BLUR_RADIUS, DEFAULT_BLUR_RADIUS));
            dimAlpha = clampDimAlpha(prefs.getInt(KEY_DIM_ALPHA, DEFAULT_DIM_ALPHA));
            liquidGlassStrength = clampLiquidGlassStrength(prefs.getInt(KEY_LIQUID_GLASS_STRENGTH, DEFAULT_LIQUID_GLASS_STRENGTH));
            adaptiveButtonsEnabled = prefs.getBoolean(KEY_ADAPTIVE_BUTTONS, DEFAULT_ADAPTIVE_BUTTONS);
            primaryColor = prefs.getInt(KEY_PALETTE_PRIMARY, backdropMode.defaultPrimary);
            secondaryColor = prefs.getInt(KEY_PALETTE_SECONDARY, backdropMode.defaultSecondary);
            accentColor = prefs.getInt(KEY_PALETTE_ACCENT, backdropMode.defaultAccent);
            isLightBackdrop = prefs.getBoolean(KEY_PALETTE_LIGHT, backdropMode.defaultLight);
        } catch (Throwable e) {
            FileLog.e("NexusProfileConfig load failed", e);
        }
    }

    @Nullable
    private static SharedPreferences getPreferences() {
        Context context = ApplicationLoader.applicationContext;
        if (context == null) {
            return null;
        }
        try {
            return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        } catch (Throwable e) {
            FileLog.e("NexusProfileConfig getSharedPreferences failed", e);
            return null;
        }
    }

    @Nullable
    private static Bitmap decodeSampledBitmap(@NonNull Context context, @NonNull Uri uri, int maxDim) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (InputStream is = context.getContentResolver().openInputStream(uri)) {
                if (is == null) {
                    return null;
                }
                BitmapFactory.decodeStream(is, null, bounds);
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                return null;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, maxDim);
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap decoded;
            try (InputStream is = context.getContentResolver().openInputStream(uri)) {
                if (is == null) {
                    return null;
                }
                decoded = BitmapFactory.decodeStream(is, null, opts);
            }
            if (decoded == null) {
                return null;
            }
            int longest = Math.max(decoded.getWidth(), decoded.getHeight());
            if (longest > maxDim) {
                float scale = (float) maxDim / longest;
                int w = Math.max(1, Math.round(decoded.getWidth() * scale));
                int h = Math.max(1, Math.round(decoded.getHeight() * scale));
                Bitmap scaled = Bitmap.createScaledBitmap(decoded, w, h, true);
                if (scaled != decoded) {
                    decoded.recycle();
                }
                return scaled;
            }
            return decoded;
        } catch (Throwable e) {
            FileLog.e("NexusProfileConfig decodeSampledBitmap failed", e);
            return null;
        }
    }

    private static int computeInSampleSize(int width, int height, int maxDim) {
        int inSampleSize = 1;
        int longest = Math.max(width, height);
        while (longest / (inSampleSize * 2) >= maxDim) {
            inSampleSize *= 2;
        }
        return inSampleSize;
    }
}
