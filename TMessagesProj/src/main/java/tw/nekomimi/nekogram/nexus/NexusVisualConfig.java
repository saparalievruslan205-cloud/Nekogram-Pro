package tw.nekomimi.nekogram.nexus;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.Nullable;

import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLog;

/**
 * Persistent visual customization preferences for Nexus features.
 * Stored in dedicated {@link SharedPreferences} ({@value #PREFS_NAME}).
 */
public final class NexusVisualConfig {

    public static final String PREFS_NAME = "nexus_visual_config";
    private static final String KEY_INPUT_PANEL_SNOWFLAKES = "input_panel_snowflakes";
    public static final boolean DEFAULT_INPUT_PANEL_SNOWFLAKES = true;

    private static final Object LOCK = new Object();
    @Nullable
    private static Context loadedContext;
    private static boolean loaded;
    private static volatile boolean inputPanelSnowflakes = DEFAULT_INPUT_PANEL_SNOWFLAKES;

    private NexusVisualConfig() {
    }

    public static boolean isInputPanelSnowflakesEnabled() {
        ensureLoaded();
        return inputPanelSnowflakes;
    }

    public static void setInputPanelSnowflakesEnabled(boolean enabled) {
        synchronized (LOCK) {
            ensureLoadedLocked();
            inputPanelSnowflakes = enabled;
            SharedPreferences prefs = getPreferences();
            if (prefs != null) {
                prefs.edit().putBoolean(KEY_INPUT_PANEL_SNOWFLAKES, enabled).apply();
            }
        }
    }

    public static boolean toggleInputPanelSnowflakes() {
        boolean next = !isInputPanelSnowflakesEnabled();
        setInputPanelSnowflakesEnabled(next);
        return next;
    }

    public static void resetCacheForTesting() {
        synchronized (LOCK) {
            loaded = false;
            loadedContext = null;
            inputPanelSnowflakes = DEFAULT_INPUT_PANEL_SNOWFLAKES;
        }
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
            inputPanelSnowflakes = prefs.getBoolean(KEY_INPUT_PANEL_SNOWFLAKES, DEFAULT_INPUT_PANEL_SNOWFLAKES);
        } catch (Throwable e) {
            FileLog.e("NexusVisualConfig load failed", e);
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
            FileLog.e("NexusVisualConfig getSharedPreferences failed", e);
            return null;
        }
    }
}
