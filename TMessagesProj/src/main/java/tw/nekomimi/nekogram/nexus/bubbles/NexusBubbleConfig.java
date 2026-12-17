package tw.nekomimi.nekogram.nexus.bubbles;

import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLog;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Persistent configuration and local asset management for Nexus Bubble Studio.
 * Uses isolated SharedPreferences ({@value #PREFS_NAME}) and files under
 * {@code ApplicationLoader.getFilesDirFixed()/nexus_bubbles/}.
 */
public final class NexusBubbleConfig {

    public static final String PREFS_NAME = "nexus_bubble_config";
    public static final String BUBBLES_DIR_NAME = "nexus_bubbles";

    public static final int MAX_ASSET_DIMENSION_PX = 512;
    public static final int MAX_SAVED_PRESETS = 32;

    private static final String KEY_ENABLED = "enabled";
    private static final String KEY_SAME_FOR_BOTH = "same_for_both";
    private static final String KEY_STYLE_OUT = "style_out";
    private static final String KEY_STYLE_IN = "style_in";
    private static final String KEY_SAVED_PRESETS = "saved_presets";

    public static final boolean DEFAULT_ENABLED = false;
    public static final boolean DEFAULT_SAME_FOR_BOTH = false;

    private static final Object LOCK = new Object();
    @Nullable
    private static Context loadedContext;
    private static boolean loaded;

    private static volatile boolean enabled = DEFAULT_ENABLED;
    private static volatile boolean sameForBoth = DEFAULT_SAME_FOR_BOTH;
    private static volatile NexusBubbleStyle outStyle = new NexusBubbleStyle();
    private static volatile NexusBubbleStyle inStyle = new NexusBubbleStyle();
    private static volatile int configVersion = 1;

    public static final class SavedPreset {
        @NonNull
        public final String id;
        @NonNull
        public final String name;
        @NonNull
        public final NexusBubbleStyle style;

        public SavedPreset(@NonNull String id, @NonNull String name, @NonNull NexusBubbleStyle style) {
            this.id = id;
            this.name = name;
            this.style = style;
        }
    }

    private NexusBubbleConfig() {
    }

    /**
     * Fast hot-path check used by MessageDrawable. Zero allocations when disabled.
     */
    public static boolean isEnabled() {
        ensureLoaded();
        return enabled;
    }

    public static void setEnabled(boolean value) {
        synchronized (LOCK) {
            ensureLoadedLocked();
            enabled = value;
            configVersion++;
            SharedPreferences prefs = getPreferences();
            if (prefs != null) {
                prefs.edit().putBoolean(KEY_ENABLED, value).apply();
            }
        }
    }

    public static boolean isSameForBoth() {
        ensureLoaded();
        return sameForBoth;
    }

    public static void setSameForBoth(boolean value) {
        synchronized (LOCK) {
            ensureLoadedLocked();
            sameForBoth = value;
            configVersion++;
            SharedPreferences prefs = getPreferences();
            if (prefs != null) {
                prefs.edit().putBoolean(KEY_SAME_FOR_BOTH, value).apply();
            }
        }
    }

    public static int getConfigVersion() {
        return configVersion;
    }

    /**
     * Returns the active style for {@code isOut} if Bubble Studio is enabled AND the style is customized,
     * otherwise returns {@code null} so MessageDrawable uses stock rendering with zero overhead.
     */
    @Nullable
    public static NexusBubbleStyle getActiveStyle(boolean isOut) {
        ensureLoaded();
        if (!enabled) {
            return null;
        }
        NexusBubbleStyle s = (sameForBoth || isOut) ? outStyle : inStyle;
        if (s == null || !s.isCustomized()) {
            return null;
        }
        return s;
    }

    /**
     * Returns a defensive copy of the stored style for editing.
     */
    @NonNull
    public static NexusBubbleStyle getStyleCopy(boolean isOut) {
        ensureLoaded();
        NexusBubbleStyle s = (sameForBoth || isOut) ? outStyle : inStyle;
        return s != null ? s.copy() : new NexusBubbleStyle();
    }

    public static void setStyle(boolean isOut, @NonNull NexusBubbleStyle style) {
        NexusBubbleStyle sanitized = style.copy().clamp();
        synchronized (LOCK) {
            ensureLoadedLocked();
            if (sameForBoth || isOut) {
                outStyle = sanitized;
                saveStyleLocked(KEY_STYLE_OUT, sanitized);
            } else {
                inStyle = sanitized;
                saveStyleLocked(KEY_STYLE_IN, sanitized);
            }
            configVersion++;
        }
        NexusBubbleRenderer.clearMissingAssets();
    }

    public static void applyStyleToTarget(boolean isOut, @NonNull NexusBubbleStyle style) {
        setStyle(isOut, style);
    }

    @NonNull
    public static List<SavedPreset> getSavedPresets() {
        synchronized (LOCK) {
            ensureLoadedLocked();
            List<SavedPreset> list = new ArrayList<>();
            SharedPreferences prefs = getPreferences();
            if (prefs == null) {
                return list;
            }
            String raw = prefs.getString(KEY_SAVED_PRESETS, null);
            if (raw == null || raw.isEmpty()) {
                return list;
            }
            try {
                JSONArray array = new JSONArray(raw);
                for (int i = 0; i < array.length(); i++) {
                    JSONObject item = array.optJSONObject(i);
                    if (item == null) {
                        continue;
                    }
                    String id = item.optString("id", "");
                    String name = item.optString("name", "");
                    JSONObject styleObj = item.optJSONObject("style");
                    if (id.isEmpty() || name.isEmpty() || styleObj == null) {
                        continue;
                    }
                    list.add(new SavedPreset(id, name, NexusBubbleStyle.fromJson(styleObj, true)));
                }
            } catch (Throwable e) {
                FileLog.e("NexusBubbleConfig getSavedPresets failed", e);
            }
            return list;
        }
    }

    @NonNull
    public static SavedPreset saveUserPreset(@NonNull String name, @NonNull NexusBubbleStyle style) {
        String trimmedName = name.trim();
        if (trimmedName.isEmpty()) {
            trimmedName = "Custom";
        }
        if (trimmedName.length() > 48) {
            trimmedName = trimmedName.substring(0, 48);
        }
        SavedPreset created = new SavedPreset(
                UUID.randomUUID().toString(),
                trimmedName,
                style.copy().clamp()
        );
        synchronized (LOCK) {
            List<SavedPreset> current = getSavedPresets();
            current.add(0, created);
            while (current.size() > MAX_SAVED_PRESETS) {
                current.remove(current.size() - 1);
            }
            persistSavedPresetsLocked(current);
        }
        return created;
    }

    public static boolean deleteUserPreset(@NonNull String presetId) {
        synchronized (LOCK) {
            List<SavedPreset> current = getSavedPresets();
            boolean removed = false;
            for (int i = current.size() - 1; i >= 0; i--) {
                if (presetId.equals(current.get(i).id)) {
                    current.remove(i);
                    removed = true;
                }
            }
            if (removed) {
                persistSavedPresetsLocked(current);
            }
            return removed;
        }
    }

    @Nullable
    public static File getBubblesDir() {
        File base = null;
        try {
            base = ApplicationLoader.getFilesDirFixed();
        } catch (Throwable ignored) {
        }
        if (base == null && ApplicationLoader.applicationContext != null) {
            base = ApplicationLoader.applicationContext.getFilesDir();
        }
        if (base == null) {
            return null;
        }
        File dir = new File(base, BUBBLES_DIR_NAME);
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return dir;
    }

    /**
     * Resolves a stored asset filename strictly inside the {@code nexus_bubbles} directory.
     * Rejects path traversal attempts or files outside the bubbles directory.
     */
    @Nullable
    public static File resolveAssetFile(@Nullable String assetNameOrPath) {
        return resolveAssetFile(assetNameOrPath, getBubblesDir());
    }

    @Nullable
    public static File resolveAssetFile(@Nullable String assetNameOrPath, @Nullable File bubblesDir) {
        if (assetNameOrPath == null || assetNameOrPath.trim().isEmpty() || bubblesDir == null) {
            return null;
        }
        String cleanName = assetNameOrPath.trim();
        if (cleanName.contains("..") || cleanName.contains("/") || cleanName.contains("\\")) {
            return null;
        }
        try {
            File canonicalDir = bubblesDir.getCanonicalFile();
            File candidate = new File(canonicalDir, cleanName).getCanonicalFile();
            String dirPath = canonicalDir.getPath();
            String candidatePath = candidate.getPath();
            if (!candidatePath.startsWith(dirPath + File.separator)) {
                return null;
            }
            return candidate;
        } catch (Throwable e) {
            return null;
        }
    }

    /**
     * Scales {@code source} down to at most {@value #MAX_ASSET_DIMENSION_PX}x{@value #MAX_ASSET_DIMENSION_PX}
     * and saves it as a transparent PNG in {@code nexus_bubbles/}. Returns the safe filename.
     */
    @Nullable
    public static String saveBitmapAsset(@NonNull String prefix, @NonNull Bitmap source) {
        return saveBitmapAsset(prefix, source, getBubblesDir());
    }

    @Nullable
    public static String saveBitmapAsset(@NonNull String prefix, @NonNull Bitmap source, @Nullable File bubblesDir) {
        if (bubblesDir == null || source.isRecycled() || source.getWidth() <= 0 || source.getHeight() <= 0) {
            return null;
        }
        if (!bubblesDir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            bubblesDir.mkdirs();
        }
        Bitmap toSave = scaleDownIfNeeded(source, MAX_ASSET_DIMENSION_PX);
        String safePrefix = sanitizePrefix(prefix);
        String fileName = safePrefix + "_" + System.currentTimeMillis() + "_" + UUID.randomUUID().toString().substring(0, 8) + ".png";
        File outFile = new File(bubblesDir, fileName);
        try (FileOutputStream fos = new FileOutputStream(outFile)) {
            if (!toSave.compress(Bitmap.CompressFormat.PNG, 100, fos)) {
                //noinspection ResultOfMethodCallIgnored
                outFile.delete();
                return null;
            }
            fos.flush();
            return fileName;
        } catch (Throwable e) {
            FileLog.e("NexusBubbleConfig saveBitmapAsset failed", e);
            //noinspection ResultOfMethodCallIgnored
            outFile.delete();
            return null;
        } finally {
            if (toSave != source && !toSave.isRecycled()) {
                toSave.recycle();
            }
        }
    }

    /**
     * Safely decodes an image from a content {@link Uri}, downscaling to <= 512x512 px,
     * and saves it as a local PNG asset inside {@code nexus_bubbles/}.
     */
    @Nullable
    public static String importImageFromUri(@NonNull Context context, @NonNull Uri uri, @NonNull String prefix) {
        ContentResolver resolver = context.getContentResolver();
        if (resolver == null) {
            return null;
        }
        try {
            BitmapFactory.Options boundsOpts = new BitmapFactory.Options();
            boundsOpts.inJustDecodeBounds = true;
            try (InputStream is = resolver.openInputStream(uri)) {
                if (is == null) {
                    return null;
                }
                BitmapFactory.decodeStream(is, null, boundsOpts);
            }
            if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) {
                return null;
            }
            int sampleSize = calculateInSampleSize(boundsOpts.outWidth, boundsOpts.outHeight, MAX_ASSET_DIMENSION_PX);
            BitmapFactory.Options decodeOpts = new BitmapFactory.Options();
            decodeOpts.inSampleSize = sampleSize;
            decodeOpts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap decoded;
            try (InputStream is = resolver.openInputStream(uri)) {
                if (is == null) {
                    return null;
                }
                decoded = BitmapFactory.decodeStream(is, null, decodeOpts);
            }
            if (decoded == null) {
                return null;
            }
            try {
                return saveBitmapAsset(prefix, decoded);
            } finally {
                if (!decoded.isRecycled()) {
                    decoded.recycle();
                }
            }
        } catch (Throwable e) {
            FileLog.e("NexusBubbleConfig importImageFromUri failed", e);
            return null;
        }
    }

    @NonNull
    public static Bitmap scaleDownIfNeeded(@NonNull Bitmap source, int maxDim) {
        int w = source.getWidth();
        int h = source.getHeight();
        if (w <= maxDim && h <= maxDim) {
            return source;
        }
        float scale = Math.min((float) maxDim / w, (float) maxDim / h);
        int targetW = Math.max(1, Math.round(w * scale));
        int targetH = Math.max(1, Math.round(h * scale));
        return Bitmap.createScaledBitmap(source, targetW, targetH, true);
    }

    public static int calculateInSampleSize(int width, int height, int maxDim) {
        int sample = 1;
        while ((width / sample) > maxDim * 2 || (height / sample) > maxDim * 2) {
            sample *= 2;
        }
        return sample;
    }

    public static void resetCacheForTesting() {
        synchronized (LOCK) {
            loaded = false;
            loadedContext = null;
            enabled = DEFAULT_ENABLED;
            sameForBoth = DEFAULT_SAME_FOR_BOTH;
            outStyle = new NexusBubbleStyle();
            inStyle = new NexusBubbleStyle();
            configVersion++;
        }
        NexusBubbleRenderer.clearBitmapCache();
    }

    private static void saveStyleLocked(@NonNull String key, @NonNull NexusBubbleStyle style) {
        SharedPreferences prefs = getPreferences();
        if (prefs == null) {
            return;
        }
        try {
            prefs.edit().putString(key, style.toJson(true).toString()).apply();
        } catch (Throwable e) {
            FileLog.e("NexusBubbleConfig saveStyle failed", e);
        }
    }

    private static void persistSavedPresetsLocked(@NonNull List<SavedPreset> presets) {
        SharedPreferences prefs = getPreferences();
        if (prefs == null) {
            return;
        }
        try {
            JSONArray array = new JSONArray();
            for (SavedPreset preset : presets) {
                JSONObject item = new JSONObject();
                item.put("id", preset.id);
                item.put("name", preset.name);
                item.put("style", preset.style.toJson(true));
                array.put(item);
            }
            prefs.edit().putString(KEY_SAVED_PRESETS, array.toString()).apply();
        } catch (Throwable e) {
            FileLog.e("NexusBubbleConfig persistSavedPresets failed", e);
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
            enabled = prefs.getBoolean(KEY_ENABLED, DEFAULT_ENABLED);
            sameForBoth = prefs.getBoolean(KEY_SAME_FOR_BOTH, DEFAULT_SAME_FOR_BOTH);
            outStyle = parseStoredStyle(prefs.getString(KEY_STYLE_OUT, null));
            inStyle = parseStoredStyle(prefs.getString(KEY_STYLE_IN, null));
        } catch (Throwable e) {
            FileLog.e("NexusBubbleConfig load failed", e);
        }
    }

    @NonNull
    private static NexusBubbleStyle parseStoredStyle(@Nullable String raw) {
        if (raw == null || raw.isEmpty()) {
            return new NexusBubbleStyle();
        }
        try {
            return NexusBubbleStyle.fromJson(new JSONObject(raw), true);
        } catch (Throwable e) {
            return new NexusBubbleStyle();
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
            FileLog.e("NexusBubbleConfig getSharedPreferences failed", e);
            return null;
        }
    }

    @NonNull
    private static String sanitizePrefix(@NonNull String prefix) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < prefix.length(); i++) {
            char c = prefix.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_') {
                sb.append(c);
            }
        }
        return sb.length() == 0 ? "asset" : sb.toString();
    }
}
