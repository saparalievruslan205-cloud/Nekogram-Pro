package tw.nekomimi.nekogram.nexus.push;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.text.TextUtils;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.UserConfig;

import java.lang.reflect.Method;
import java.util.Locale;

/**
 * Isolated preferences and OEM ROM detection for Nexus reliable background push delivery.
 * Stored in its own {@code nexus_push_config} SharedPreferences file without modifying NekoConfig.
 */
public final class NexusPushConfig {

    public static final String PREFS_NAME = "nexus_push_config";
    public static final String PREFS_NOTIFICATIONS = "Notifications";
    public static final String PREFS_MAIN_CONFIG = "mainconfig";

    public static final String KEY_KEEP_ALIVE_FOREGROUND = "keep_alive_foreground";
    public static final String KEY_AGGRESSIVE_RECONNECT = "aggressive_reconnect";
    public static final String KEY_WATCHDOG_INTERVAL_MINUTES = "watchdog_interval_minutes";
    public static final String KEY_PUSH_SERVICE = "pushService";
    public static final String KEY_PUSH_CONNECTION = "pushConnection";
    public static final String KEY_BACKGROUND_CONNECTION = "backgroundConnection";

    public static final boolean DEFAULT_KEEP_ALIVE_FOREGROUND = true;
    public static final boolean DEFAULT_AGGRESSIVE_RECONNECT = true;
    public static final int DEFAULT_WATCHDOG_INTERVAL_MINUTES = 15;
    public static final int MIN_WATCHDOG_INTERVAL_MINUTES = 5;
    public static final int MAX_WATCHDOG_INTERVAL_MINUTES = 120;

    public static final String ROM_HYPEROS = "HyperOS";
    public static final String ROM_MIUI = "MIUI";
    public static final String ROM_COLOROS = "ColorOS";
    public static final String ROM_REALMEUI = "RealmeUI";
    public static final String ROM_OXYGENOS = "OxygenOS";
    public static final String ROM_ORIGINOS = "OriginOS";
    public static final String ROM_FUNTOUCHOS = "FuntouchOS";
    public static final String ROM_HARMONYOS = "HarmonyOS";
    public static final String ROM_EMUI = "EMUI";
    public static final String ROM_MAGICOS = "MagicOS";
    public static final String ROM_FLYME = "Flyme";

    private static volatile String cachedRomName;

    @VisibleForTesting
    interface PropertyReader {
        @Nullable
        String get(@NonNull String key);
    }

    private NexusPushConfig() {
    }

    @Nullable
    private static SharedPreferences getPreferences() {
        return getSharedPreferencesSafe(PREFS_NAME);
    }

    @Nullable
    private static SharedPreferences getNotificationsPreferences(int account) {
        return getSharedPreferencesSafe(account <= 0 ? PREFS_NOTIFICATIONS : PREFS_NOTIFICATIONS + account);
    }

    @Nullable
    private static SharedPreferences getMainPreferences(int account) {
        return getSharedPreferencesSafe(account <= 0 ? PREFS_MAIN_CONFIG : PREFS_MAIN_CONFIG + account);
    }

    @Nullable
    private static SharedPreferences getSharedPreferencesSafe(@NonNull String name) {
        Context context = ApplicationLoader.applicationContext;
        if (context == null) {
            return null;
        }
        try {
            return context.getSharedPreferences(name, Context.MODE_PRIVATE);
        } catch (Throwable ignored) {
            // Direct Boot (LOCKED_BOOT_COMPLETED) or unavailable storage: fall back to safe defaults.
            return null;
        }
    }

    public static boolean isKeepAliveForegroundEnabled() {
        SharedPreferences prefs = getPreferences();
        return prefs == null
                ? DEFAULT_KEEP_ALIVE_FOREGROUND
                : prefs.getBoolean(KEY_KEEP_ALIVE_FOREGROUND, DEFAULT_KEEP_ALIVE_FOREGROUND);
    }

    /**
     * Single source of truth for enabling or disabling Nexus keep-alive foreground push mode.
     * Synchronizes Telegram's {@code pushService} preference so enabling in Nexus Settings is
     * never silently blocked by stale {@code pushService}/{@code keepAliveService} flags, and
     * disabling stops the service cleanly.
     */
    public static void setKeepAliveForegroundEnabled(boolean enabled) {
        SharedPreferences prefs = getPreferences();
        if (prefs != null) {
            prefs.edit().putBoolean(KEY_KEEP_ALIVE_FOREGROUND, enabled).apply();
        }
        SharedPreferences globalNotif = getNotificationsPreferences(0);
        if (globalNotif != null) {
            globalNotif.edit().putBoolean(KEY_PUSH_SERVICE, enabled).apply();
        }
        int selectedAccount = UserConfig.selectedAccount;
        if (selectedAccount > 0) {
            SharedPreferences selectedNotif = getNotificationsPreferences(selectedAccount);
            if (selectedNotif != null) {
                selectedNotif.edit().putBoolean(KEY_PUSH_SERVICE, enabled).apply();
            }
        }
    }

    /**
     * Single source of truth for whether the background push service is effectively enabled.
     */
    public static boolean isPushServiceEnabled() {
        SharedPreferences globalNotif = getNotificationsPreferences(0);
        if (globalNotif != null && globalNotif.contains(KEY_PUSH_SERVICE)) {
            return globalNotif.getBoolean(KEY_PUSH_SERVICE, DEFAULT_KEEP_ALIVE_FOREGROUND);
        }
        return isKeepAliveForegroundEnabled();
    }

    /**
     * Single source of truth for whether {@code NotificationsService} should run as a foreground
     * keep-alive service.
     */
    public static boolean isEffectiveForegroundPushEnabled() {
        return isPushServiceEnabled() && isKeepAliveForegroundEnabled();
    }

    /**
     * Single source of truth for whether MTProto push connection is enabled for the given account,
     * respecting per-account and global {@code pushConnection} user preferences.
     */
    public static boolean isAccountPushConnectionEnabled(int account) {
        SharedPreferences accountNotif = getNotificationsPreferences(account);
        if (accountNotif != null && accountNotif.contains(KEY_PUSH_CONNECTION)) {
            return accountNotif.getBoolean(KEY_PUSH_CONNECTION, true);
        }
        SharedPreferences globalNotif = account <= 0 ? accountNotif : getNotificationsPreferences(0);
        if (globalNotif != null && globalNotif.contains(KEY_PUSH_CONNECTION)) {
            return globalNotif.getBoolean(KEY_PUSH_CONNECTION, true);
        }
        SharedPreferences mainPrefs = getMainPreferences(account);
        if (mainPrefs != null && mainPrefs.contains(KEY_BACKGROUND_CONNECTION)) {
            return mainPrefs.getBoolean(KEY_BACKGROUND_CONNECTION, true);
        }
        // Match stock Telegram's default (pushConnection = true): forks without official
        // Telegram FCM sender access rely on the MTProto push connection for background pushes.
        return true;
    }

    public static boolean isAggressiveReconnectEnabled() {
        SharedPreferences prefs = getPreferences();
        return prefs == null
                ? DEFAULT_AGGRESSIVE_RECONNECT
                : prefs.getBoolean(KEY_AGGRESSIVE_RECONNECT, DEFAULT_AGGRESSIVE_RECONNECT);
    }

    public static void setAggressiveReconnectEnabled(boolean enabled) {
        SharedPreferences prefs = getPreferences();
        if (prefs != null) {
            prefs.edit().putBoolean(KEY_AGGRESSIVE_RECONNECT, enabled).apply();
        }
    }

    public static int getWatchdogIntervalMinutes() {
        SharedPreferences prefs = getPreferences();
        int value = prefs == null
                ? DEFAULT_WATCHDOG_INTERVAL_MINUTES
                : prefs.getInt(KEY_WATCHDOG_INTERVAL_MINUTES, DEFAULT_WATCHDOG_INTERVAL_MINUTES);
        return clampWatchdogInterval(value);
    }

    public static void setWatchdogIntervalMinutes(int minutes) {
        SharedPreferences prefs = getPreferences();
        if (prefs != null) {
            prefs.edit().putInt(KEY_WATCHDOG_INTERVAL_MINUTES, clampWatchdogInterval(minutes)).apply();
        }
    }

    public static int clampWatchdogInterval(int minutes) {
        return Math.max(MIN_WATCHDOG_INTERVAL_MINUTES, Math.min(MAX_WATCHDOG_INTERVAL_MINUTES, minutes));
    }

    public static boolean isChineseRomDetected() {
        return !TextUtils.isEmpty(getDetectedRomName());
    }

    @NonNull
    public static String getDetectedRomName() {
        String cached = cachedRomName;
        if (cached != null) {
            return cached;
        }
        String detected = detectRomName(
                Build.MANUFACTURER,
                Build.BRAND,
                Build.DISPLAY,
                NexusPushConfig::readSystemProperty
        );
        cachedRomName = detected;
        return detected;
    }

    @VisibleForTesting
    static void resetCacheForTests() {
        cachedRomName = null;
    }

    @VisibleForTesting
    @NonNull
    static String detectRomName(
            @Nullable String manufacturer,
            @Nullable String brand,
            @Nullable String display,
            @NonNull PropertyReader props
    ) {
        String mfr = normalize(manufacturer);
        String br = normalize(brand);
        String disp = normalize(display);

        // Xiaomi / Redmi / POCO: HyperOS or MIUI
        if (!isEmpty(props.get("ro.mi.os.version.name")) || !isEmpty(props.get("ro.mi.os.version.code"))) {
            return ROM_HYPEROS;
        }
        if (!isEmpty(props.get("ro.miui.ui.version.name")) || !isEmpty(props.get("ro.miui.ui.version.code"))) {
            return disp.contains("hyperos") ? ROM_HYPEROS : ROM_MIUI;
        }
        if (mfr.contains("xiaomi") || mfr.contains("redmi") || mfr.contains("poco")
                || br.contains("xiaomi") || br.contains("redmi") || br.contains("poco")) {
            return disp.contains("hyperos") ? ROM_HYPEROS : ROM_MIUI;
        }

        // Huawei / Honor: HarmonyOS, MagicOS, EMUI
        if (!isEmpty(props.get("hw_sc.build.platform.version"))
                || !isEmpty(props.get("ro.build.ohos.version"))) {
            return ROM_HARMONYOS;
        }
        if (!isEmpty(props.get("ro.build.version.magic"))) {
            return ROM_MAGICOS;
        }
        if (!isEmpty(props.get("ro.build.version.emui"))) {
            return (mfr.contains("honor") || br.contains("honor")) ? ROM_MAGICOS : ROM_EMUI;
        }
        if (mfr.contains("huawei") || br.contains("huawei")) {
            return disp.contains("harmony") ? ROM_HARMONYOS : ROM_EMUI;
        }
        if (mfr.contains("honor") || br.contains("honor")) {
            return ROM_MAGICOS;
        }

        // OPPO / Realme / OnePlus: ColorOS, RealmeUI, OxygenOS
        if (!isEmpty(props.get("ro.build.version.realmeui"))) {
            return ROM_REALMEUI;
        }
        if (!isEmpty(props.get("ro.build.version.oplusrom"))
                || !isEmpty(props.get("ro.build.version.opporom"))) {
            if (mfr.contains("realme") || br.contains("realme")) {
                return ROM_REALMEUI;
            }
            if (mfr.contains("oneplus") || br.contains("oneplus")) {
                return !isEmpty(props.get("ro.oxygen.version")) ? ROM_OXYGENOS : ROM_COLOROS;
            }
            return ROM_COLOROS;
        }
        if (!isEmpty(props.get("ro.oxygen.version")) || !isEmpty(props.get("ro.rom.version")) && (mfr.contains("oneplus") || br.contains("oneplus"))) {
            return ROM_OXYGENOS;
        }
        if (mfr.contains("realme") || br.contains("realme")) {
            return ROM_REALMEUI;
        }
        if (mfr.contains("oppo") || br.contains("oppo")) {
            return ROM_COLOROS;
        }
        if (mfr.contains("oneplus") || br.contains("oneplus")) {
            return ROM_OXYGENOS;
        }

        // Vivo / iQOO: OriginOS or FuntouchOS
        String vivoOsName = normalize(props.get("ro.vivo.os.name"));
        String vivoOsDisplay = normalize(props.get("ro.vivo.os.build.display.id"));
        if (!vivoOsName.isEmpty() || !vivoOsDisplay.isEmpty() || !isEmpty(props.get("ro.vivo.os.version"))) {
            if (vivoOsName.contains("origin") || vivoOsDisplay.contains("origin") || disp.contains("origin")) {
                return ROM_ORIGINOS;
            }
            return ROM_FUNTOUCHOS;
        }
        if (mfr.contains("vivo") || br.contains("vivo") || mfr.contains("iqoo") || br.contains("iqoo")) {
            return disp.contains("origin") ? ROM_ORIGINOS : ROM_FUNTOUCHOS;
        }

        // Meizu: Flyme
        if (disp.contains("flyme")
                || !isEmpty(props.get("ro.flyme.published"))
                || !isEmpty(props.get("ro.meizu.product.model"))
                || mfr.contains("meizu")
                || br.contains("meizu")) {
            return ROM_FLYME;
        }

        return "";
    }

    @NonNull
    private static String normalize(@Nullable String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.US);
    }

    private static boolean isEmpty(@Nullable String value) {
        return value == null || value.trim().isEmpty();
    }

    @Nullable
    private static String readSystemProperty(@NonNull String key) {
        try {
            Class<?> systemProperties = Class.forName("android.os.SystemProperties");
            Method get = systemProperties.getMethod("get", String.class, String.class);
            Object result = get.invoke(null, key, "");
            return result instanceof String ? (String) result : null;
        } catch (Throwable ignored) {
            return null;
        }
    }
}
