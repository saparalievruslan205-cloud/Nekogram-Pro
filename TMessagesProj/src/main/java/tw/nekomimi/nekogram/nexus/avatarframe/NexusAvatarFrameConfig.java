package tw.nekomimi.nekogram.nexus.avatarframe;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLog;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Isolated persistence for Nexus Avatar Frame Studio.
 * Uses dedicated {@link SharedPreferences} ({@value #PREFS_NAME}) and local directory
 * {@code ApplicationLoader.getFilesDirFixed()/nexus_avatar_frames/}.
 */
public final class NexusAvatarFrameConfig {

    public static final String PREFS_NAME = "nexus_avatar_frame_config";
    public static final String FRAMES_DIR_NAME = "nexus_avatar_frames";
    public static final int MAX_SAVED_PRESETS = 24;
    public static final int MAX_IMAGE_SIZE_PX = 512;
    public static final int MAX_RAW_IMPORT_BYTES = 10 * 1024 * 1024;

    private static final String KEY_ENABLED = "enabled";
    private static final String KEY_ACTIVE_STYLE = "active_style";
    private static final String KEY_SAVED_PRESETS = "saved_presets";

    private static final Object LOCK = new Object();
    @Nullable
    private static Context loadedContext;
    private static boolean loaded;
    private static volatile boolean enabled = false;
    @NonNull
    private static volatile NexusAvatarFrameStyle activeStyle = NexusAvatarFrameStyle.createDefault();
    @NonNull
    private static List<NexusAvatarFrameStyle> savedPresets = new ArrayList<>();

    private NexusAvatarFrameConfig() {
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
        NexusAvatarFrameRenderer.clearMissingPaths();
    }

    @NonNull
    public static NexusAvatarFrameStyle getActiveStyle() {
        ensureLoaded();
        return activeStyle;
    }

    public static void setActiveStyle(@NonNull NexusAvatarFrameStyle style) {
        synchronized (LOCK) {
            ensureLoadedLocked();
            activeStyle = style;
            SharedPreferences prefs = getPreferences();
            if (prefs != null) {
                prefs.edit().putString(KEY_ACTIVE_STYLE, style.toJson(true).toString()).apply();
            }
        }
        NexusAvatarFrameRenderer.clearMissingPaths();
    }

    @NonNull
    public static List<NexusAvatarFrameStyle> getSavedPresets() {
        synchronized (LOCK) {
            ensureLoadedLocked();
            return Collections.unmodifiableList(new ArrayList<>(savedPresets));
        }
    }

    @NonNull
    public static NexusAvatarFrameStyle savePreset(@NonNull NexusAvatarFrameStyle preset) {
        synchronized (LOCK) {
            ensureLoadedLocked();
            String id = preset.id.isEmpty() ? UUID.randomUUID().toString() : preset.id;
            String name = preset.name.isEmpty() ? preset.presetId : preset.name;
            NexusAvatarFrameStyle normalized = preset.toBuilder()
                    .setId(id)
                    .setName(name)
                    .build();

            int existingIndex = -1;
            for (int i = 0; i < savedPresets.size(); i++) {
                if (id.equals(savedPresets.get(i).id)) {
                    existingIndex = i;
                    break;
                }
            }
            if (existingIndex >= 0) {
                savedPresets.set(existingIndex, normalized);
            } else {
                savedPresets.add(0, normalized);
                while (savedPresets.size() > MAX_SAVED_PRESETS) {
                    savedPresets.remove(savedPresets.size() - 1);
                }
            }
            persistSavedPresetsLocked();
            return normalized;
        }
    }

    public static boolean deletePreset(@Nullable String presetId) {
        if (presetId == null || presetId.isEmpty()) {
            return false;
        }
        synchronized (LOCK) {
            ensureLoadedLocked();
            boolean removed = false;
            for (int i = savedPresets.size() - 1; i >= 0; i--) {
                if (presetId.equals(savedPresets.get(i).id)) {
                    savedPresets.remove(i);
                    removed = true;
                }
            }
            if (removed) {
                persistSavedPresetsLocked();
                cleanupOrphanFilesLocked();
            }
            return removed;
        }
    }

    @NonNull
    public static File getFramesDir() {
        File base = null;
        try {
            base = ApplicationLoader.getFilesDirFixed();
        } catch (Throwable ignored) {
        }
        if (base == null && ApplicationLoader.applicationContext != null) {
            base = ApplicationLoader.applicationContext.getFilesDir();
        }
        if (base == null) {
            base = new File(System.getProperty("java.io.tmpdir", "/tmp"));
        }
        File dir = new File(base, FRAMES_DIR_NAME);
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return dir;
    }

    /**
     * Scales bitmap down to fit within {@value #MAX_IMAGE_SIZE_PX}x{@value #MAX_IMAGE_SIZE_PX}
     * and writes it as PNG into {@link #getFramesDir()}.
     */
    @Nullable
    public static String saveBitmapToFramesDir(@NonNull Bitmap bitmap, @NonNull String prefix) {
        Bitmap scaled = downscaleIfNeeded(bitmap, MAX_IMAGE_SIZE_PX);
        File dir = getFramesDir();
        String safePrefix = prefix.replaceAll("[^a-zA-Z0-9_-]", "");
        if (safePrefix.isEmpty()) {
            safePrefix = "frame";
        }
        File outFile = new File(dir, safePrefix + "_" + UUID.randomUUID().toString().replace("-", "") + ".png");
        try (FileOutputStream fos = new FileOutputStream(outFile)) {
            if (!scaled.compress(Bitmap.CompressFormat.PNG, 100, fos)) {
                return null;
            }
            fos.flush();
            NexusAvatarFrameRenderer.invalidateCache(outFile.getAbsolutePath());
            return outFile.getAbsolutePath();
        } catch (Throwable e) {
            FileLog.e("NexusAvatarFrameConfig saveBitmapToFramesDir failed", e);
            return null;
        } finally {
            if (scaled != bitmap && !scaled.isRecycled()) {
                scaled.recycle();
            }
        }
    }

    /**
     * Safely decodes an image stream (PNG/WebP/etc.) with bounded memory and scales it
     * to fit within {@value #MAX_IMAGE_SIZE_PX}x{@value #MAX_IMAGE_SIZE_PX}.
     */
    @Nullable
    public static Bitmap decodeAndNormalizeImage(@NonNull InputStream inputStream) throws IOException {
        byte[] raw = readStreamBounded(inputStream, MAX_RAW_IMPORT_BYTES);
        if (raw == null || raw.length == 0) {
            return null;
        }
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(raw, 0, raw.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return null;
        }
        int sampleSize = 1;
        int maxDim = Math.max(bounds.outWidth, bounds.outHeight);
        while (maxDim / (sampleSize * 2) >= MAX_IMAGE_SIZE_PX) {
            sampleSize *= 2;
        }
        BitmapFactory.Options decodeOpts = new BitmapFactory.Options();
        decodeOpts.inSampleSize = sampleSize;
        decodeOpts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap decoded = BitmapFactory.decodeByteArray(raw, 0, raw.length, decodeOpts);
        if (decoded == null) {
            return null;
        }
        Bitmap normalized = downscaleIfNeeded(decoded, MAX_IMAGE_SIZE_PX);
        if (normalized != decoded && !decoded.isRecycled()) {
            decoded.recycle();
        }
        return normalized;
    }

    @NonNull
    public static Bitmap downscaleIfNeeded(@NonNull Bitmap source, int maxDimension) {
        int w = source.getWidth();
        int h = source.getHeight();
        if (w <= maxDimension && h <= maxDimension) {
            return source;
        }
        float scale = Math.min((float) maxDimension / w, (float) maxDimension / h);
        int targetW = Math.max(1, Math.round(w * scale));
        int targetH = Math.max(1, Math.round(h * scale));
        return Bitmap.createScaledBitmap(source, targetW, targetH, true);
    }

    @Nullable
    public static byte[] readStreamBounded(@NonNull InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int total = 0;
        int read;
        while ((read = in.read(buffer)) != -1) {
            total += read;
            if (total > maxBytes) {
                return null;
            }
            bos.write(buffer, 0, read);
        }
        return bos.toByteArray();
    }

    public static void resetCacheForTesting() {
        synchronized (LOCK) {
            loaded = false;
            loadedContext = null;
            enabled = false;
            activeStyle = NexusAvatarFrameStyle.createDefault();
            savedPresets = new ArrayList<>();
        }
        NexusAvatarFrameRenderer.clearCache();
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
        enabled = false;
        activeStyle = NexusAvatarFrameStyle.createDefault();
        savedPresets = new ArrayList<>();

        SharedPreferences prefs = getPreferences();
        if (prefs == null) {
            return;
        }
        try {
            enabled = prefs.getBoolean(KEY_ENABLED, false);
            String activeJson = prefs.getString(KEY_ACTIVE_STYLE, null);
            if (activeJson != null && !activeJson.isEmpty()) {
                activeStyle = NexusAvatarFrameStyle.fromJson(new JSONObject(activeJson), true);
            }
            String presetsJson = prefs.getString(KEY_SAVED_PRESETS, null);
            if (presetsJson != null && !presetsJson.isEmpty()) {
                JSONArray arr = new JSONArray(presetsJson);
                int count = Math.min(arr.length(), MAX_SAVED_PRESETS);
                for (int i = 0; i < count; i++) {
                    JSONObject item = arr.optJSONObject(i);
                    if (item != null) {
                        savedPresets.add(NexusAvatarFrameStyle.fromJson(item, true));
                    }
                }
            }
        } catch (Throwable e) {
            FileLog.e("NexusAvatarFrameConfig load failed", e);
        }
    }

    private static void persistSavedPresetsLocked() {
        SharedPreferences prefs = getPreferences();
        if (prefs == null) {
            return;
        }
        JSONArray arr = new JSONArray();
        for (int i = 0; i < savedPresets.size(); i++) {
            arr.put(savedPresets.get(i).toJson(true));
        }
        prefs.edit().putString(KEY_SAVED_PRESETS, arr.toString()).apply();
    }

    private static void cleanupOrphanFilesLocked() {
        try {
            File dir = getFramesDir();
            File[] files = dir.listFiles();
            if (files == null || files.length == 0) {
                return;
            }
            Set<String> referenced = new HashSet<>();
            addReferencedPaths(referenced, activeStyle);
            for (int i = 0; i < savedPresets.size(); i++) {
                addReferencedPaths(referenced, savedPresets.get(i));
            }
            for (File file : files) {
                if (file.isFile() && !referenced.contains(file.getAbsolutePath())) {
                    //noinspection ResultOfMethodCallIgnored
                    file.delete();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void addReferencedPaths(Set<String> out, @Nullable NexusAvatarFrameStyle style) {
        if (style == null) {
            return;
        }
        if (style.customFrameImagePath != null) {
            out.add(style.customFrameImagePath);
        }
        if (style.customDoodlePath != null) {
            out.add(style.customDoodlePath);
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
            FileLog.e("NexusAvatarFrameConfig getSharedPreferences failed", e);
            return null;
        }
    }
}
