package tw.nekomimi.nekogram.roundvideo;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.Nullable;

import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLog;

/**
 * Isolated persistent preferences for Nekogram Pro round-video quality enhancements.
 * Stored in its own {@link SharedPreferences} file so settings UI wiring stays decoupled.
 */
public final class RoundVideoQualityConfig {

    public static final String PREFS_NAME = "pro_round_video_quality";
    private static final String KEY_ENABLED = "enabled";
    private static final String KEY_SHADER_ENHANCEMENT = "shader_enhancement";
    private static final String KEY_LOW_LIGHT_ADAPTIVE_FPS = "low_light_adaptive_fps";

    private static final Object LOCK = new Object();
    @Nullable
    private static Context loadedContext;
    private static boolean loaded;
    private static volatile boolean enabled = true;
    private static volatile boolean shaderEnhancement = true;
    private static volatile boolean lowLightAdaptiveFps = true;

    private RoundVideoQualityConfig() {
    }

    public static boolean isEnabled() {
        ensureLoaded();
        return enabled;
    }

    public static void setEnabled(boolean value) {
        synchronized (LOCK) {
            ensureLoadedLocked();
            enabled = value;
            SharedPreferences prefs = getPreferences();
            if (prefs != null) {
                prefs.edit().putBoolean(KEY_ENABLED, value).apply();
            }
        }
    }

    public static boolean isShaderEnhancementEnabled() {
        ensureLoaded();
        return enabled && shaderEnhancement;
    }

    public static void setShaderEnhancementEnabled(boolean value) {
        synchronized (LOCK) {
            ensureLoadedLocked();
            shaderEnhancement = value;
            SharedPreferences prefs = getPreferences();
            if (prefs != null) {
                prefs.edit().putBoolean(KEY_SHADER_ENHANCEMENT, value).apply();
            }
        }
    }

    public static boolean isLowLightAdaptiveFpsEnabled() {
        ensureLoaded();
        return enabled && lowLightAdaptiveFps;
    }

    public static void setLowLightAdaptiveFpsEnabled(boolean value) {
        synchronized (LOCK) {
            ensureLoadedLocked();
            lowLightAdaptiveFps = value;
            SharedPreferences prefs = getPreferences();
            if (prefs != null) {
                prefs.edit().putBoolean(KEY_LOW_LIGHT_ADAPTIVE_FPS, value).apply();
            }
        }
    }

    /** Clears the in-memory cache so the next read re-loads from {@link SharedPreferences}. */
    public static void resetCacheForTesting() {
        synchronized (LOCK) {
            loaded = false;
            loadedContext = null;
            enabled = true;
            shaderEnhancement = true;
            lowLightAdaptiveFps = true;
        }
    }

    private static void ensureLoaded() {
        Context context = ApplicationLoader.applicationContext;
        if (loaded && loadedContext == context) {
            return;
        }
        synchronized (LOCK) {
            ensureLoadedLocked();
        }
    }

    private static void ensureLoadedLocked() {
        Context context = ApplicationLoader.applicationContext;
        if (loaded && loadedContext == context) {
            return;
        }
        loadedContext = context;
        if (context == null) {
            return;
        }
        try {
            SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            enabled = prefs.getBoolean(KEY_ENABLED, true);
            shaderEnhancement = prefs.getBoolean(KEY_SHADER_ENHANCEMENT, true);
            lowLightAdaptiveFps = prefs.getBoolean(KEY_LOW_LIGHT_ADAPTIVE_FPS, true);
            loaded = true;
        } catch (Throwable e) {
            FileLog.e("RoundVideoQualityConfig load failed", e);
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
            FileLog.e("RoundVideoQualityConfig getSharedPreferences failed", e);
            return null;
        }
    }
}
