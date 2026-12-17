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
    /** Stock Telegram round-video AAC mono bitrate (64 kbps, 48 kHz). */
    public static final int AUDIO_BITRATE_STANDARD = 64_000;
    /** Enhanced Pro round-video AAC mono bitrate (96 kbps, 48 kHz). */
    public static final int AUDIO_BITRATE_ENHANCED = 96_000;
    private static final String KEY_ENABLED = "enabled";
    private static final String KEY_SHADER_ENHANCEMENT = "shader_enhancement";
    private static final String KEY_LOW_LIGHT_ADAPTIVE_FPS = "low_light_adaptive_fps";
    private static final String KEY_BT709_COLOR_TAGS = "bt709_color_tags";
    private static final String KEY_SHADER_STRENGTH = "shader_strength";
    private static final String KEY_HIGH_PROFILE_AVOID_PRE_Q = "high_profile_avoid_pre_q";

    private static final Object LOCK = new Object();
    @Nullable
    private static Context loadedContext;
    private static boolean loaded;
    private static volatile boolean enabled = true;
    private static volatile boolean shaderEnhancement = true;
    private static volatile boolean lowLightAdaptiveFps = true;
    private static volatile boolean bt709ColorTags = false;
    private static volatile float shaderStrength = RoundVideoGlShader.DEFAULT_ENHANCE_STRENGTH;
    private static volatile boolean highProfileAvoidPreQ = false;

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

    /** Returns the preferred AAC mono audio bitrate (96 kbps when quality tuning is enabled, 64 kbps otherwise). */
    public static int getPreferredAudioBitrate() {
        return resolveAudioBitrate(isEnabled());
    }

    /** Pure helper resolving the AAC mono audio bitrate from the quality tuning toggle. */
    public static int resolveAudioBitrate(boolean qualityEnabled) {
        return qualityEnabled ? AUDIO_BITRATE_ENHANCED : AUDIO_BITRATE_STANDARD;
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

    /** Hidden A/B switch for BT.709 VUI color tags (disabled by default to match upstream RGB->YUV). */
    public static boolean isBt709ColorTagsEnabled() {
        ensureLoaded();
        return enabled && bt709ColorTags;
    }

    public static void setBt709ColorTagsEnabled(boolean value) {
        synchronized (LOCK) {
            ensureLoadedLocked();
            bt709ColorTags = value;
            SharedPreferences prefs = getPreferences();
            if (prefs != null) {
                prefs.edit().putBoolean(KEY_BT709_COLOR_TAGS, value).apply();
            }
        }
    }

    /** Hidden blend strength in {@code [0, 1]} for future UI slider control. */
    public static float getShaderStrength() {
        ensureLoaded();
        return RoundVideoGlShader.clampStrength(shaderStrength);
    }

    public static void setShaderStrength(float value) {
        float clamped = RoundVideoGlShader.clampStrength(value);
        synchronized (LOCK) {
            ensureLoadedLocked();
            shaderStrength = clamped;
            SharedPreferences prefs = getPreferences();
            if (prefs != null) {
                prefs.edit().putFloat(KEY_SHADER_STRENGTH, clamped).apply();
            }
        }
    }

    /** Returns {@code true} if non-monotonic video PTS (B-frames) were observed on API < 29. */
    public static boolean isHighProfileAvoidedPreQ() {
        ensureLoaded();
        return highProfileAvoidPreQ;
    }

    public static void markHighProfileNonMonotonicPtsDetected() {
        synchronized (LOCK) {
            ensureLoadedLocked();
            if (highProfileAvoidPreQ) {
                return;
            }
            highProfileAvoidPreQ = true;
            SharedPreferences prefs = getPreferences();
            if (prefs != null) {
                prefs.edit().putBoolean(KEY_HIGH_PROFILE_AVOID_PRE_Q, true).apply();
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
            bt709ColorTags = false;
            shaderStrength = RoundVideoGlShader.DEFAULT_ENHANCE_STRENGTH;
            highProfileAvoidPreQ = false;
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
            bt709ColorTags = prefs.getBoolean(KEY_BT709_COLOR_TAGS, false);
            shaderStrength = RoundVideoGlShader.clampStrength(
                    prefs.getFloat(KEY_SHADER_STRENGTH, RoundVideoGlShader.DEFAULT_ENHANCE_STRENGTH)
            );
            highProfileAvoidPreQ = prefs.getBoolean(KEY_HIGH_PROFILE_AVOID_PRE_Q, false);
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
