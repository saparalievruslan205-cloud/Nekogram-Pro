package tw.nekomimi.nekogram.nexus.push;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.provider.Settings;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Helper for launching Chinese OEM background/autostart and Android battery optimization screens
 * with safe fallbacks to the standard application details screen.
 */
public final class NexusRomOptimizationHelper {

    private NexusRomOptimizationHelper() {
    }

    public static boolean isIgnoringBatteryOptimizations(@Nullable Context context) {
        if (context == null) {
            return false;
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return true;
        }
        try {
            PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(context.getPackageName());
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean hasAutoStartSettings(@Nullable Context context) {
        if (context == null) {
            return false;
        }
        return findFirstResolvable(context, buildAutoStartIntents(context)) != null;
    }

    public static boolean hasBackgroundActivitySettings(@Nullable Context context) {
        if (context == null) {
            return false;
        }
        return findFirstResolvable(context, buildBackgroundActivityIntents(context)) != null;
    }

    /**
     * Opens the OEM autostart manager screen (MIUI/HyperOS, ColorOS/RealmeUI, OriginOS/Funtouch,
     * EMUI/HarmonyOS/MagicOS, Flyme), falling back safely to app details settings.
     */
    public static boolean openAutoStartSettings(@Nullable Context context) {
        if (context == null) {
            return false;
        }
        if (tryStartFirst(context, buildAutoStartIntents(context))) {
            return true;
        }
        return openAppDetailsSettings(context);
    }

    /**
     * Requests ignoring battery optimizations directly for this package, falling back to the
     * system battery optimization list or app details settings.
     */
    @SuppressLint("BatteryLife")
    public static boolean openBatteryOptimizationSettings(@Nullable Context context) {
        if (context == null) {
            return false;
        }
        List<Intent> intents = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Intent direct = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            direct.setData(Uri.parse("package:" + context.getPackageName()));
            intents.add(direct);
            intents.add(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        }
        if (tryStartFirst(context, intents)) {
            return true;
        }
        return openAppDetailsSettings(context);
    }

    /**
     * Opens the OEM background activity / battery saver restriction screen, falling back to
     * Android battery optimization settings and then app details settings.
     */
    public static boolean openBackgroundActivitySettings(@Nullable Context context) {
        if (context == null) {
            return false;
        }
        if (tryStartFirst(context, buildBackgroundActivityIntents(context))) {
            return true;
        }
        return openBatteryOptimizationSettings(context);
    }

    /**
     * Safe universal fallback: opens Android's App Info screen for this app.
     */
    public static boolean openAppDetailsSettings(@Nullable Context context) {
        if (context == null) {
            return false;
        }
        Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
        intent.setData(Uri.parse("package:" + context.getPackageName()));
        return tryStart(context, intent);
    }

    @NonNull
    private static List<Intent> buildAutoStartIntents(@NonNull Context context) {
        List<Intent> intents = new ArrayList<>();
        String pkg = context.getPackageName();

        // Xiaomi / HyperOS / MIUI
        intents.add(component("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"));
        intents.add(component("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity")
                .putExtra("extra_pkgname", pkg));

        // OPPO / Realme / OnePlus (ColorOS / RealmeUI / OxygenOS)
        intents.add(component("com.oplus.safecenter", "com.oplus.safecenter.permission.startup.StartupAppListActivity"));
        intents.add(component("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"));
        intents.add(component("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"));
        intents.add(component("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity"));

        // Vivo / iQOO (OriginOS / FuntouchOS)
        intents.add(component("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"));
        intents.add(component("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"));
        intents.add(component("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"));

        // Huawei / Honor (HarmonyOS / EMUI / MagicOS)
        intents.add(component("com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"));
        intents.add(component("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"));
        intents.add(component("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"));
        intents.add(component("com.huawei.systemmanager", "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity"));

        // Meizu (Flyme)
        intents.add(component("com.meizu.safe", "com.meizu.safe.permission.SmartBGActivity"));
        intents.add(component("com.meizu.safe", "com.meizu.safe.security.SHOW_APPSEC")
                .putExtra("packageName", pkg));

        return intents;
    }

    @NonNull
    private static List<Intent> buildBackgroundActivityIntents(@NonNull Context context) {
        List<Intent> intents = new ArrayList<>();
        String pkg = context.getPackageName();

        // Xiaomi / HyperOS / MIUI battery saver per-app screen
        Intent miuiPower = component("com.miui.powerkeeper", "com.miui.powerkeeper.ui.HiddenAppsConfigActivity");
        miuiPower.putExtra("package_name", pkg);
        miuiPower.putExtra("package_label", pkg);
        intents.add(miuiPower);
        intents.add(component("com.miui.powerkeeper", "com.miui.powerkeeper.ui.HiddenAppsContainerManagementActivity"));

        // OPPO / Realme / OnePlus background freeze / battery
        intents.add(component("com.oplus.battery", "com.oplus.powermanager.fuelgaue.PowerUsageModelActivity"));
        intents.add(component("com.coloros.oppoguardelf", "com.coloros.powermanager.fuelgaue.PowerUsageModelActivity"));
        intents.add(component("com.coloros.oppoguardelf", "com.coloros.powermanager.fuelgaue.PowerConsumptionActivity"));

        // Vivo / iQOO high background power consumption
        intents.add(component("com.vivo.abe", "com.vivo.applicationbehaviorengine.ui.ExcessivePowerManagerActivity"));
        intents.add(component("com.iqoo.powersaving", "com.iqoo.powersaving.PowerSavingManagerActivity"));

        // Huawei / Honor protected apps / launch management
        intents.add(component("com.hihonor.systemmanager", "com.hihonor.systemmanager.power.ui.HwPowerManagerActivity"));
        intents.add(component("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"));

        return intents;
    }

    @NonNull
    private static Intent component(@NonNull String pkg, @NonNull String cls) {
        Intent intent = new Intent();
        intent.setComponent(new ComponentName(pkg, cls));
        return intent;
    }

    @Nullable
    private static Intent findFirstResolvable(@NonNull Context context, @NonNull List<Intent> intents) {
        PackageManager pm = context.getPackageManager();
        if (pm == null) {
            return null;
        }
        for (Intent intent : intents) {
            try {
                ResolveInfo info = pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY);
                if (info != null && info.activityInfo != null && info.activityInfo.exported) {
                    return intent;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static boolean tryStartFirst(@NonNull Context context, @NonNull List<Intent> intents) {
        PackageManager pm = context.getPackageManager();
        for (Intent intent : intents) {
            try {
                if (pm != null && pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY) == null) {
                    continue;
                }
                if (tryStart(context, intent)) {
                    return true;
                }
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    private static boolean tryStart(@NonNull Context context, @NonNull Intent intent) {
        try {
            if (!(context instanceof Activity)) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            }
            context.startActivity(intent);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }
}
