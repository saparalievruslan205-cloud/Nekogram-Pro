package org.telegram.messenger;

import android.app.Activity;
import android.app.DownloadManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.Nullable;

import java.io.File;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.telegram.messenger.regular.BuildConfig;
import org.telegram.messenger.regular.R;
import org.telegram.ui.ActionBar.AlertDialog;

/** Downloads a Pro release in the app and hands the APK to Android's installer. */
final class ProUpdateDownloader {
    private static final String PREFS = "pro_update_download";
    private static final String KEY_ID = "download_id";
    private static final String KEY_VERSION = "version_code";
    private static final long POLL_DELAY_MS = 500;
    private static final Pattern APK_FILE_PATTERN = Pattern.compile("Nekogram-Pro-([0-9]+)\\.apk");

    private ProUpdateDownloader() {
    }

    static void cleanupOldUpdates(Context context) {
        cleanupOldUpdates(context, BuildConfig.VERSION_CODE);
    }

    static void cleanupOldUpdates(Context context, int currentVersionCode) {
        if (context == null) {
            return;
        }
        try {
            SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            long savedId = prefs.getLong(KEY_ID, -1);
            int savedVersion = prefs.getInt(KEY_VERSION, -1);
            if (savedVersion > 0 && savedVersion <= currentVersionCode) {
                if (savedId >= 0) {
                    DownloadManager manager = (DownloadManager) context.getSystemService(Context.DOWNLOAD_SERVICE);
                    if (manager != null) {
                        try {
                            manager.remove(savedId);
                        } catch (Exception e) {
                            FileLog.e(e);
                        }
                    }
                }
                prefs.edit().clear().apply();
            }
            File downloadsDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
            if (downloadsDir != null && downloadsDir.isDirectory()) {
                File[] files = downloadsDir.listFiles();
                if (files != null) {
                    for (File file : files) {
                        if (file == null || !file.isFile()) {
                            continue;
                        }
                        Matcher matcher = APK_FILE_PATTERN.matcher(file.getName());
                        if (!matcher.matches()) {
                            continue;
                        }
                        try {
                            int fileVersion = Integer.parseInt(matcher.group(1));
                            if (fileVersion <= currentVersionCode) {
                                file.delete();
                            }
                        } catch (NumberFormatException ignored) {
                        }
                    }
                }
            }
        } catch (Exception e) {
            FileLog.e(e);
        }
    }

    static void show(Activity activity, ProUpdateManager.ProUpdate update) {
        if (activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        DownloadManager manager = (DownloadManager) activity.getSystemService(Context.DOWNLOAD_SERVICE);
        if (manager == null) {
            showError(activity);
            return;
        }
        SharedPreferences prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        long id = prefs.getLong(KEY_ID, -1);
        int version = prefs.getInt(KEY_VERSION, -1);
        if (id >= 0 && version != update.versionCode) {
            manager.remove(id);
            clear(activity, id);
            id = -1;
        }
        String apkName = "Nekogram-Pro-" + update.versionCode + ".apk";
        if (id < 0) {
            try {
                File downloadsDir = activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                if (downloadsDir != null) {
                    File existingApk = new File(downloadsDir, apkName);
                    if (existingApk.exists()) {
                        existingApk.delete();
                    }
                }
                DownloadManager.Request request = new DownloadManager.Request(Uri.parse(update.downloadUrl));
                request.setTitle(ApplicationLoaderImpl.getAppName(activity));
                request.setMimeType("application/vnd.android.package-archive");
                request.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                request.setDestinationInExternalFilesDir(activity, Environment.DIRECTORY_DOWNLOADS, apkName);
                id = manager.enqueue(request);
                prefs.edit().putLong(KEY_ID, id).putInt(KEY_VERSION, update.versionCode).apply();
            } catch (Exception e) {
                FileLog.e(e);
                showError(activity);
                return;
            }
        }

        final long downloadId = id;
        Handler handler = new Handler(Looper.getMainLooper());
        AlertDialog progress = new AlertDialog.Builder(activity)
                .setTitle(ApplicationLoaderImpl.getAppName(activity))
                .setMessage(LocaleController.getString(R.string.ProUpdateDownloading))
                .setNegativeButton(LocaleController.getString(R.string.ProUpdateCancel), (dialog, which) -> {
                    manager.remove(downloadId);
                    clear(activity, downloadId);
                })
                .create();
        Runnable poll = new Runnable() {
            @Override
            public void run() {
                if (activity.isFinishing() || activity.isDestroyed() || !progress.isShowing()) {
                    return;
                }
                try (Cursor cursor = manager.query(new DownloadManager.Query().setFilterById(downloadId))) {
                    if (cursor == null || !cursor.moveToFirst()) {
                        manager.remove(downloadId);
                        clear(activity, downloadId);
                        dismissSafely(progress);
                        showError(activity);
                        return;
                    }
                    int status = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
                    if (status == DownloadManager.STATUS_SUCCESSFUL) {
                        dismissSafely(progress);
                        try {
                            File downloadsDir = activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                            File apk = downloadsDir == null ? null : new File(downloadsDir, apkName);
                            int signingFlags = getSigningFlags();
                            PackageInfo info = apk == null ? null
                                    : activity.getPackageManager().getPackageArchiveInfo(apk.getAbsolutePath(), signingFlags);
                            long archiveVersion = info == null ? -1 : Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                                    ? info.getLongVersionCode() : info.versionCode;
                            if (apk == null || !apk.isFile() || apk.length() == 0 || info == null
                                    || !activity.getPackageName().equals(info.packageName)
                                    || archiveVersion != update.versionCode) {
                                deleteQuietly(apk);
                                manager.remove(downloadId);
                                clear(activity, downloadId);
                                showError(activity);
                                return;
                            }
                            if (!hasMatchingSigningCertificate(activity, apk, info)) {
                                deleteQuietly(apk);
                                manager.remove(downloadId);
                                clear(activity, downloadId);
                                showError(activity, getSignatureMismatchMessage());
                                return;
                            }
                            Uri uri = manager.getUriForDownloadedFile(downloadId);
                            if (uri == null) {
                                clear(activity, downloadId);
                                showError(activity);
                                return;
                            }
                            Intent install = new Intent(Intent.ACTION_VIEW);
                            install.setDataAndType(uri, "application/vnd.android.package-archive");
                            install.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                            activity.startActivity(install);
                            clear(activity, downloadId);
                        } catch (Exception e) {
                            FileLog.e(e);
                            showError(activity);
                        }
                        return;
                    }
                    if (status == DownloadManager.STATUS_FAILED) {
                        manager.remove(downloadId);
                        clear(activity, downloadId);
                        dismissSafely(progress);
                        showError(activity);
                        return;
                    }
                    long bytes = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR));
                    long total = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES));
                    String amount = AndroidUtilities.formatFileSize(bytes);
                    progress.setMessage(total > 0
                            ? LocaleController.formatString(R.string.ProUpdateProgress, amount, AndroidUtilities.formatFileSize(total),
                                    (int) Math.min(100, bytes * 100 / total))
                            : LocaleController.formatString(R.string.ProUpdateProgressUnknown, amount));
                    handler.postDelayed(this, POLL_DELAY_MS);
                } catch (Exception e) {
                    FileLog.e(e);
                    dismissSafely(progress);
                    showError(activity);
                }
            }
        };
        progress.setOnDismissListener(dialog -> handler.removeCallbacks(poll));
        try {
            progress.show();
        } catch (Exception e) {
            FileLog.e(e);
            return;
        }
        handler.post(poll);
    }

    @SuppressWarnings("deprecation")
    private static int getSigningFlags() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                ? PackageManager.GET_SIGNING_CERTIFICATES
                : PackageManager.GET_SIGNATURES;
    }

    static boolean shouldAllowSigningCertDigests(@Nullable Set<String> installedDigests,
                                                 @Nullable Set<String> archiveDigests) {
        if (installedDigests == null || installedDigests.isEmpty()
                || archiveDigests == null || archiveDigests.isEmpty()) {
            return true;
        }
        return installedDigests.equals(archiveDigests);
    }

    static boolean hasMatchingSigningCertificate(Context context, @Nullable PackageInfo archiveInfo) {
        return hasMatchingSigningCertificate(context, null, archiveInfo);
    }

    @SuppressWarnings("deprecation")
    static boolean hasMatchingSigningCertificate(Context context, @Nullable File apkFile, @Nullable PackageInfo archiveInfo) {
        if (context == null || archiveInfo == null) {
            FileLog.w("ProUpdateDownloader: skipping signing cert check (context or archiveInfo is null)");
            return true;
        }
        try {
            PackageManager pm = context.getPackageManager();
            PackageInfo installedInfo = pm.getPackageInfo(context.getPackageName(), getSigningFlags());
            Set<String> installedDigests = extractSigningCertDigests(installedInfo);
            if (installedDigests.isEmpty() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                PackageInfo legacyInstalled = pm.getPackageInfo(context.getPackageName(), PackageManager.GET_SIGNATURES);
                installedDigests = extractSigningCertDigests(legacyInstalled);
            }
            Set<String> archiveDigests = extractSigningCertDigests(archiveInfo);
            if (archiveDigests.isEmpty() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && apkFile != null) {
                PackageInfo legacyArchive = pm.getPackageArchiveInfo(apkFile.getAbsolutePath(), PackageManager.GET_SIGNATURES);
                archiveDigests = extractSigningCertDigests(legacyArchive);
            }
            if (installedDigests.isEmpty() || archiveDigests.isEmpty()) {
                FileLog.w("ProUpdateDownloader: skipping signing cert check (installed=" + installedDigests.size()
                        + ", archive=" + archiveDigests.size() + ")");
                return true;
            }
            return shouldAllowSigningCertDigests(installedDigests, archiveDigests);
        } catch (Exception e) {
            FileLog.e(e);
            FileLog.w("ProUpdateDownloader: skipping signing cert check due to exception");
            return true;
        }
    }

    @SuppressWarnings("deprecation")
    static Set<String> extractSigningCertDigests(@Nullable PackageInfo info) {
        Set<String> digests = new HashSet<>();
        if (info == null) {
            return digests;
        }
        Signature[] signatures = null;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            SigningInfo signingInfo = info.signingInfo;
            if (signingInfo != null) {
                signatures = signingInfo.getApkContentsSigners();
                if (signatures == null || signatures.length == 0) {
                    signatures = signingInfo.getSigningCertificateHistory();
                }
            }
            if (signatures == null || signatures.length == 0) {
                signatures = info.signatures;
            }
        } else {
            signatures = info.signatures;
        }
        if (signatures == null) {
            return digests;
        }
        for (Signature signature : signatures) {
            if (signature == null) {
                continue;
            }
            String digest = sha256Hex(signature.toByteArray());
            if (digest != null) {
                digests.add(digest);
            }
        }
        return digests;
    }

    @Nullable
    private static String sha256Hex(@Nullable byte[] data) {
        if (data == null || data.length == 0) {
            return null;
        }
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(data);
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                sb.append(String.format(Locale.US, "%02x", b & 0xff));
            }
            return sb.toString();
        } catch (Exception e) {
            FileLog.e(e);
            return null;
        }
    }

    private static void deleteQuietly(@Nullable File file) {
        if (file != null && file.exists()) {
            try {
                file.delete();
            } catch (Exception ignored) {
            }
        }
    }

    private static String getSignatureMismatchMessage() {
        Locale locale = LocaleController.getInstance().getCurrentLocale();
        if (locale != null && "ru".equalsIgnoreCase(locale.getLanguage())) {
            return "Подпись скачанного APK не совпадает с установленным приложением. Обновление отклонено.";
        }
        return "Downloaded APK signature does not match the installed app. Update rejected.";
    }

    private static void dismissSafely(AlertDialog dialog) {
        if (dialog.isShowing()) {
            try {
                dialog.dismiss();
            } catch (Exception ignored) {
            }
        }
    }

    private static void clear(Context context, long id) {
        if (context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_ID, -1) == id) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply();
        }
    }

    private static void showError(Activity activity) {
        showError(activity, LocaleController.getString(R.string.ProUpdateDownloadFailed));
    }

    private static void showError(Activity activity, String message) {
        if (!activity.isFinishing() && !activity.isDestroyed()) {
            try {
                new AlertDialog.Builder(activity)
                        .setTitle(ApplicationLoaderImpl.getAppName(activity))
                        .setMessage(message)
                        .setPositiveButton(LocaleController.getString(R.string.ProUpdateOK), null)
                        .show();
            } catch (Exception e) {
                FileLog.e(e);
            }
        }
    }
}
