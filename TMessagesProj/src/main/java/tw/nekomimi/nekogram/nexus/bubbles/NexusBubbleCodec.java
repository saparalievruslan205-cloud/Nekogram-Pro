package tw.nekomimi.nekogram.nexus.bubbles;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Base64;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * Compact, security-hardened codec for exporting and importing {@code .nexusbubble} presets.
 * Enforces strict size (<= 1.5 MiB), dimension (<= 512x512 px per layer), schema, and path safety limits.
 */
public final class NexusBubbleCodec {

    public static final String FORMAT_ID = "nexusbubble";
    public static final int FORMAT_VERSION = 1;
    public static final String FILE_EXTENSION = ".nexusbubble";
    public static final String CLIPBOARD_PREFIX = "NEXUSBUBBLE1:";

    /** Maximum total encoded payload size: 1.5 MiB. */
    public static final int MAX_PAYLOAD_BYTES = 1536 * 1024;
    /** Maximum single decoded image layer size: 512 KiB. */
    public static final int MAX_LAYER_BYTES = 512 * 1024;
    /** Maximum width or height per decoded image layer. */
    public static final int MAX_LAYER_DIMENSION_PX = 512;
    /** Maximum preset name length. */
    public static final int MAX_NAME_LENGTH = 48;

    private static final byte[] PNG_SIGNATURE = new byte[]{
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    };

    private NexusBubbleCodec() {
    }

    public static final class CodecException extends Exception {
        public CodecException(@NonNull String message) {
            super(message);
        }

        public CodecException(@NonNull String message, @Nullable Throwable cause) {
            super(message, cause);
        }
    }

    public static final class DecodedPreset {
        @NonNull
        public final String name;
        @NonNull
        public final NexusBubbleStyle style;
        @Nullable
        public final byte[] stickerPng;
        @Nullable
        public final byte[] framePng;
        @Nullable
        public final byte[] doodlePng;

        public DecodedPreset(
                @NonNull String name,
                @NonNull NexusBubbleStyle style,
                @Nullable byte[] stickerPng,
                @Nullable byte[] framePng,
                @Nullable byte[] doodlePng
        ) {
            this.name = name;
            this.style = style;
            this.stickerPng = stickerPng;
            this.framePng = framePng;
            this.doodlePng = doodlePng;
        }
    }

    public static final class ImportedPreset {
        @NonNull
        public final String name;
        @NonNull
        public final NexusBubbleStyle style;

        public ImportedPreset(@NonNull String name, @NonNull NexusBubbleStyle style) {
            this.name = name;
            this.style = style;
        }
    }

    /**
     * Exports a preset into a compact JSON string (with optional clipboard prefix).
     */
    @NonNull
    public static String exportPreset(
            @NonNull String name,
            @NonNull NexusBubbleStyle style,
            @Nullable File assetsDir,
            boolean withClipboardPrefix
    ) throws CodecException {
        try {
            NexusBubbleStyle clean = style.copy().clamp();
            JSONObject root = new JSONObject();
            root.put("format", FORMAT_ID);
            root.put("version", FORMAT_VERSION);
            root.put("name", sanitizeName(name));
            root.put("style", clean.toJson(false));

            JSONObject layers = new JSONObject();
            encodeLayerIfPresent(layers, "sticker", clean.customStickerPath, assetsDir);
            encodeLayerIfPresent(layers, "frame", clean.customFramePath, assetsDir);
            encodeLayerIfPresent(layers, "doodle", clean.customDoodlePath, assetsDir);
            if (layers.length() > 0) {
                root.put("layers", layers);
            }

            String json = root.toString();
            String output = withClipboardPrefix ? (CLIPBOARD_PREFIX + json) : json;
            byte[] encodedBytes = output.getBytes(StandardCharsets.UTF_8);
            if (encodedBytes.length > MAX_PAYLOAD_BYTES) {
                throw new CodecException("Exported preset exceeds maximum size limit of 1.5 MB");
            }
            return output;
        } catch (CodecException e) {
            throw e;
        } catch (Throwable e) {
            throw new CodecException("Failed to export preset", e);
        }
    }

    /**
     * Decodes and validates a {@code .nexusbubble} payload in memory without touching the filesystem.
     */
    @NonNull
    public static DecodedPreset decodePreset(@Nullable String rawPayload) throws CodecException {
        if (rawPayload == null) {
            throw new CodecException("Empty preset payload");
        }
        byte[] rawBytes = rawPayload.getBytes(StandardCharsets.UTF_8);
        return decodePreset(rawBytes);
    }

    @NonNull
    public static DecodedPreset decodePreset(@Nullable byte[] rawBytes) throws CodecException {
        if (rawBytes == null || rawBytes.length == 0) {
            throw new CodecException("Empty preset payload");
        }
        if (rawBytes.length > MAX_PAYLOAD_BYTES) {
            throw new CodecException("Preset exceeds maximum allowed size (1.5 MB)");
        }
        String text = new String(rawBytes, StandardCharsets.UTF_8).trim();
        if (text.startsWith(CLIPBOARD_PREFIX)) {
            text = text.substring(CLIPBOARD_PREFIX.length()).trim();
        }
        if (text.isEmpty() || text.charAt(0) != '{') {
            throw new CodecException("Invalid preset format");
        }

        final JSONObject root;
        try {
            root = new JSONObject(text);
        } catch (JSONException e) {
            throw new CodecException("Malformed preset JSON", e);
        }

        String format = root.optString("format", "");
        if (!FORMAT_ID.equals(format)) {
            throw new CodecException("Unsupported preset format: " + format);
        }
        int version = root.optInt("version", -1);
        if (version != FORMAT_VERSION) {
            throw new CodecException("Unsupported preset version: " + version);
        }

        JSONObject styleObj = root.optJSONObject("style");
        if (styleObj == null) {
            throw new CodecException("Missing style definition");
        }
        validateColorFields(styleObj);

        // Strictly disallow any local file paths from untrusted JSON
        NexusBubbleStyle style = NexusBubbleStyle.fromJson(styleObj, false);
        style.customStickerPath = null;
        style.customFramePath = null;
        style.customDoodlePath = null;

        String name = sanitizeName(root.optString("name", "Imported"));

        byte[] stickerBytes = null;
        byte[] frameBytes = null;
        byte[] doodleBytes = null;
        JSONObject layers = root.optJSONObject("layers");
        if (layers != null) {
            stickerBytes = decodeValidatedLayer(layers.optString("sticker", null), "sticker");
            frameBytes = decodeValidatedLayer(layers.optString("frame", null), "frame");
            doodleBytes = decodeValidatedLayer(layers.optString("doodle", null), "doodle");
        }

        return new DecodedPreset(name, style, stickerBytes, frameBytes, doodleBytes);
    }

    /**
     * Decodes, validates, and materializes any image layers into safe freshly-named files inside {@code assetsDir}.
     */
    @NonNull
    public static ImportedPreset importPreset(@Nullable String rawPayload, @Nullable File assetsDir) throws CodecException {
        DecodedPreset decoded = decodePreset(rawPayload);
        return materializeDecodedPreset(decoded, assetsDir);
    }

    @NonNull
    public static ImportedPreset importPreset(@Nullable byte[] rawBytes, @Nullable File assetsDir) throws CodecException {
        DecodedPreset decoded = decodePreset(rawBytes);
        return materializeDecodedPreset(decoded, assetsDir);
    }

    @NonNull
    private static ImportedPreset materializeDecodedPreset(
            @NonNull DecodedPreset decoded,
            @Nullable File assetsDir
    ) throws CodecException {
        NexusBubbleStyle style = decoded.style.copy();
        style.customStickerPath = null;
        style.customFramePath = null;
        style.customDoodlePath = null;

        if (decoded.stickerPng != null || decoded.framePng != null || decoded.doodlePng != null) {
            if (assetsDir == null) {
                throw new CodecException("Asset storage directory unavailable");
            }
            if (!assetsDir.exists()) {
                //noinspection ResultOfMethodCallIgnored
                assetsDir.mkdirs();
            }
            if (decoded.stickerPng != null) {
                style.customStickerPath = writeSafeLayerFile(assetsDir, "sticker", decoded.stickerPng);
            }
            if (decoded.framePng != null) {
                style.customFramePath = writeSafeLayerFile(assetsDir, "frame", decoded.framePng);
            }
            if (decoded.doodlePng != null) {
                style.customDoodlePath = writeSafeLayerFile(assetsDir, "doodle", decoded.doodlePng);
            }
        }
        return new ImportedPreset(decoded.name, style.clamp());
    }

    private static void encodeLayerIfPresent(
            @NonNull JSONObject layers,
            @NonNull String key,
            @Nullable String assetName,
            @Nullable File assetsDir
    ) throws CodecException {
        if (assetName == null || assetName.isEmpty() || assetsDir == null) {
            return;
        }
        File file = NexusBubbleConfig.resolveAssetFile(assetName, assetsDir);
        if (file == null || !file.isFile()) {
            return;
        }
        if (file.length() <= 0 || file.length() > MAX_LAYER_BYTES) {
            throw new CodecException("Layer " + key + " exceeds size limit");
        }
        byte[] data = readFileBytes(file, MAX_LAYER_BYTES);
        int[] wh = new int[2];
        if (!readImageDimensions(data, wh)
                || wh[0] <= 0 || wh[1] <= 0
                || wh[0] > MAX_LAYER_DIMENSION_PX || wh[1] > MAX_LAYER_DIMENSION_PX) {
            throw new CodecException("Layer " + key + " exceeds 512x512 limit");
        }
        try {
            layers.put(key, Base64.encodeToString(data, Base64.NO_WRAP));
        } catch (JSONException e) {
            throw new CodecException("Failed to encode layer " + key, e);
        }
    }

    @Nullable
    private static byte[] decodeValidatedLayer(@Nullable String base64, @NonNull String layerName) throws CodecException {
        if (base64 == null || base64.trim().isEmpty()) {
            return null;
        }
        // Quick pre-check on base64 length (~4/3 expansion)
        if (base64.length() > (MAX_LAYER_BYTES * 4 / 3) + 64) {
            throw new CodecException("Layer " + layerName + " exceeds size limit");
        }
        final byte[] bytes;
        try {
            bytes = Base64.decode(base64, Base64.DEFAULT);
        } catch (IllegalArgumentException e) {
            throw new CodecException("Invalid base64 in layer " + layerName, e);
        }
        if (bytes == null || bytes.length == 0) {
            return null;
        }
        if (bytes.length > MAX_LAYER_BYTES) {
            throw new CodecException("Layer " + layerName + " exceeds decoded size limit");
        }
        int[] wh = new int[2];
        if (!readImageDimensions(bytes, wh)) {
            throw new CodecException("Layer " + layerName + " is not a valid PNG/WebP image");
        }
        if (wh[0] <= 0 || wh[1] <= 0 || wh[0] > MAX_LAYER_DIMENSION_PX || wh[1] > MAX_LAYER_DIMENSION_PX) {
            throw new CodecException("Layer " + layerName + " dimensions " + wh[0] + "x" + wh[1] + " exceed 512x512");
        }
        return bytes;
    }

    private static void validateColorFields(@NonNull JSONObject styleObj) throws CodecException {
        String[] colorKeys = new String[]{
                "fillColor1", "fillColor2", "strokeColor", "glowColor", "accentStripeColor"
        };
        for (String key : colorKeys) {
            if (styleObj.has(key) && !styleObj.isNull(key)) {
                Object val = styleObj.opt(key);
                if (!(val instanceof Number)) {
                    throw new CodecException("Invalid color value for " + key);
                }
            }
        }
    }

    /**
     * Reads width and height of PNG or WebP image bytes without allocating full pixel buffers.
     */
    public static boolean readImageDimensions(@Nullable byte[] data, @NonNull int[] outWH) {
        if (data == null || data.length < 24) {
            return false;
        }
        // Check PNG header + IHDR chunk
        if (isPng(data)) {
            if (data[12] == 'I' && data[13] == 'H' && data[14] == 'D' && data[15] == 'R') {
                int w = readIntBE(data, 16);
                int h = readIntBE(data, 20);
                if (w > 0 && h > 0) {
                    outWH[0] = w;
                    outWH[1] = h;
                    return true;
                }
            }
            return false;
        }
        // Fallback for WebP only (reject arbitrary non-image payloads before BitmapFactory)
        if (!isWebp(data)) {
            return false;
        }
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, opts);
            if (opts.outWidth > 0 && opts.outHeight > 0) {
                outWH[0] = opts.outWidth;
                outWH[1] = opts.outHeight;
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    public static boolean isWebp(@Nullable byte[] data) {
        return data != null
                && data.length >= 12
                && data[0] == 'R' && data[1] == 'I' && data[2] == 'F' && data[3] == 'F'
                && data[8] == 'W' && data[9] == 'E' && data[10] == 'B' && data[11] == 'P';
    }

    public static boolean isPng(@Nullable byte[] data) {
        if (data == null || data.length < PNG_SIGNATURE.length) {
            return false;
        }
        for (int i = 0; i < PNG_SIGNATURE.length; i++) {
            if (data[i] != PNG_SIGNATURE[i]) {
                return false;
            }
        }
        return true;
    }

    private static int readIntBE(byte[] b, int offset) {
        return ((b[offset] & 0xFF) << 24)
                | ((b[offset + 1] & 0xFF) << 16)
                | ((b[offset + 2] & 0xFF) << 8)
                | (b[offset + 3] & 0xFF);
    }

    @NonNull
    private static String writeSafeLayerFile(@NonNull File dir, @NonNull String prefix, @NonNull byte[] data) throws CodecException {
        String fileName = prefix + "_" + System.currentTimeMillis() + "_" + UUID.randomUUID().toString().substring(0, 8) + ".png";
        File outFile = new File(dir, fileName);
        try (FileOutputStream fos = new FileOutputStream(outFile)) {
            fos.write(data);
            fos.flush();
            return fileName;
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            outFile.delete();
            throw new CodecException("Failed to write layer " + prefix, e);
        }
    }

    @NonNull
    private static byte[] readFileBytes(@NonNull File file, int maxBytes) throws CodecException {
        try (FileInputStream fis = new FileInputStream(file);
             ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int total = 0;
            int read;
            while ((read = fis.read(buf)) != -1) {
                total += read;
                if (total > maxBytes) {
                    throw new CodecException("File exceeds maximum allowed size");
                }
                bos.write(buf, 0, read);
            }
            return bos.toByteArray();
        } catch (CodecException e) {
            throw e;
        } catch (IOException e) {
            throw new CodecException("Failed to read file", e);
        }
    }

    @NonNull
    public static byte[] encodeBitmapToPngBytes(@NonNull Bitmap bitmap) throws CodecException {
        Bitmap scaled = NexusBubbleConfig.scaleDownIfNeeded(bitmap, MAX_LAYER_DIMENSION_PX);
        try (ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            if (!scaled.compress(Bitmap.CompressFormat.PNG, 100, bos)) {
                throw new CodecException("Failed to compress bitmap");
            }
            return bos.toByteArray();
        } catch (IOException e) {
            throw new CodecException("Failed to encode bitmap", e);
        } finally {
            if (scaled != bitmap && !scaled.isRecycled()) {
                scaled.recycle();
            }
        }
    }

    @NonNull
    private static String sanitizeName(@Nullable String name) {
        if (name == null) {
            return "Custom";
        }
        String trimmed = name.trim();
        if (trimmed.isEmpty()) {
            return "Custom";
        }
        if (trimmed.length() > MAX_NAME_LENGTH) {
            return trimmed.substring(0, MAX_NAME_LENGTH);
        }
        return trimmed;
    }
}
