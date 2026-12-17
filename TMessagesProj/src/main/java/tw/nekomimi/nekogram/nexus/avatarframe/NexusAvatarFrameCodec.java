package tw.nekomimi.nekogram.nexus.avatarframe;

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
 * Compact JSON + Base64 PNG codec for {@code .nexusframe} import/export
 * with strict security limits (<= 1.5 MB total payload, <= 512x512 px images, field validation).
 */
public final class NexusAvatarFrameCodec {

    public static final String FILE_EXTENSION = ".nexusframe";
    public static final String FORMAT_ID = "nexus_avatar_frame";
    public static final int FORMAT_VERSION = 1;

    public static final int MAX_FILE_BYTES = 1_572_864; // 1.5 MB
    public static final int MAX_IMAGE_DIMENSION = 512;
    public static final int MAX_SINGLE_IMAGE_BYTES = 1_048_576; // 1 MB decoded per layer

    private static final String KEY_FORMAT = "format";
    private static final String KEY_VERSION = "version";
    private static final String KEY_STYLE = "style";
    private static final String KEY_FRAME_IMAGE_PNG = "frameImagePng";
    private static final String KEY_DOODLE_PNG = "doodlePng";

    private NexusAvatarFrameCodec() {
    }

    public static final class CodecException extends Exception {
        public CodecException(@NonNull String message) {
            super(message);
        }

        public CodecException(@NonNull String message, @Nullable Throwable cause) {
            super(message, cause);
        }
    }

    @NonNull
    public static byte[] exportToBytes(@NonNull NexusAvatarFrameStyle style) throws CodecException {
        String json = exportToJson(style);
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_FILE_BYTES) {
            throw new CodecException("Exported frame exceeds 1.5 MB limit (" + bytes.length + " bytes)");
        }
        return bytes;
    }

    @NonNull
    public static String exportToJson(@NonNull NexusAvatarFrameStyle style) throws CodecException {
        JSONObject root = new JSONObject();
        try {
            root.put(KEY_FORMAT, FORMAT_ID);
            root.put(KEY_VERSION, FORMAT_VERSION);
            root.put(KEY_STYLE, style.toJson(false));

            if (style.hasCustomImage()) {
                byte[] imgBytes = loadNormalizedPngBytes(style.customFrameImagePath);
                if (imgBytes != null && imgBytes.length > 0) {
                    root.put(KEY_FRAME_IMAGE_PNG, Base64.encodeToString(imgBytes, Base64.NO_WRAP));
                }
            }
            if (style.hasCustomDoodle()) {
                byte[] doodleBytes = loadNormalizedPngBytes(style.customDoodlePath);
                if (doodleBytes != null && doodleBytes.length > 0) {
                    root.put(KEY_DOODLE_PNG, Base64.encodeToString(doodleBytes, Base64.NO_WRAP));
                }
            }
        } catch (JSONException e) {
            throw new CodecException("Failed to serialize frame JSON", e);
        }

        String json = root.toString();
        if (json.getBytes(StandardCharsets.UTF_8).length > MAX_FILE_BYTES) {
            throw new CodecException("Exported frame exceeds 1.5 MB limit");
        }
        return json;
    }

    @NonNull
    public static NexusAvatarFrameStyle importFromBytes(@Nullable byte[] data, @NonNull File outputDir)
            throws CodecException {
        if (data == null || data.length == 0) {
            throw new CodecException("Empty frame payload");
        }
        if (data.length > MAX_FILE_BYTES) {
            throw new CodecException("Frame file exceeds 1.5 MB limit");
        }
        return importFromJson(new String(data, StandardCharsets.UTF_8), outputDir);
    }

    @NonNull
    public static NexusAvatarFrameStyle importFromJson(@Nullable String json, @NonNull File outputDir)
            throws CodecException {
        if (json == null || json.trim().isEmpty()) {
            throw new CodecException("Empty frame JSON");
        }
        byte[] utf8 = json.getBytes(StandardCharsets.UTF_8);
        if (utf8.length > MAX_FILE_BYTES) {
            throw new CodecException("Frame payload exceeds 1.5 MB limit");
        }

        JSONObject root;
        try {
            root = new JSONObject(json);
        } catch (JSONException e) {
            throw new CodecException("Malformed frame JSON", e);
        }

        String format = root.optString(KEY_FORMAT, "");
        if (!FORMAT_ID.equals(format)) {
            throw new CodecException("Unsupported frame format: " + format);
        }
        int version = root.optInt(KEY_VERSION, -1);
        if (version != FORMAT_VERSION) {
            throw new CodecException("Unsupported frame version: " + version);
        }

        JSONObject styleObj = root.optJSONObject(KEY_STYLE);
        if (styleObj == null) {
            throw new CodecException("Missing style block");
        }

        // Security: never trust local file paths from imported JSON
        NexusAvatarFrameStyle baseStyle = NexusAvatarFrameStyle.fromJson(styleObj, false);

        String savedFramePath = null;
        String savedDoodlePath = null;

        String frameB64 = root.optString(KEY_FRAME_IMAGE_PNG, "");
        if (!frameB64.isEmpty()) {
            byte[] decoded = decodeAndValidateImageBase64(frameB64, "frameImagePng");
            savedFramePath = writeValidatedImageFile(decoded, outputDir, "imp_frame");
        }

        String doodleB64 = root.optString(KEY_DOODLE_PNG, "");
        if (!doodleB64.isEmpty()) {
            byte[] decoded = decodeAndValidateImageBase64(doodleB64, "doodlePng");
            savedDoodlePath = writeValidatedImageFile(decoded, outputDir, "imp_doodle");
        }

        return baseStyle.toBuilder()
                .setCustomFrameImagePath(savedFramePath)
                .setCustomDoodlePath(savedDoodlePath)
                .build();
    }

    @NonNull
    static byte[] decodeAndValidateImageBase64(@NonNull String base64, @NonNull String fieldName)
            throws CodecException {
        // Rough upper bound check before decoding
        if (base64.length() > (MAX_SINGLE_IMAGE_BYTES * 4) / 3 + 16) {
            throw new CodecException(fieldName + " exceeds maximum allowed image size");
        }
        byte[] bytes;
        try {
            bytes = Base64.decode(base64, Base64.DEFAULT);
        } catch (IllegalArgumentException e) {
            throw new CodecException(fieldName + " contains invalid base64", e);
        }
        if (bytes == null || bytes.length == 0) {
            throw new CodecException(fieldName + " is empty");
        }
        if (bytes.length > MAX_SINGLE_IMAGE_BYTES) {
            throw new CodecException(fieldName + " exceeds 1 MB decoded limit");
        }
        validateImageDimensions(bytes, fieldName);
        return bytes;
    }

    /**
     * Validates that image bytes represent a valid PNG or WebP image with dimensions
     * strictly within 1..{@value #MAX_IMAGE_DIMENSION} px.
     */
    static void validateImageDimensions(@NonNull byte[] bytes, @NonNull String fieldName)
            throws CodecException {
        int[] pngDims = tryReadPngIhdrDimensions(bytes);
        if (pngDims != null) {
            int w = pngDims[0];
            int h = pngDims[1];
            if (w <= 0 || h <= 0 || w > MAX_IMAGE_DIMENSION || h > MAX_IMAGE_DIMENSION) {
                throw new CodecException(fieldName + " dimensions exceed " + MAX_IMAGE_DIMENSION
                        + "x" + MAX_IMAGE_DIMENSION + " (" + w + "x" + h + ")");
            }
            return;
        }

        // Fallback to BitmapFactory bounds check (handles WebP and other valid raster images)
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
        if (opts.outWidth <= 0 || opts.outHeight <= 0) {
            throw new CodecException(fieldName + " is not a valid image");
        }
        if (opts.outWidth > MAX_IMAGE_DIMENSION || opts.outHeight > MAX_IMAGE_DIMENSION) {
            throw new CodecException(fieldName + " dimensions exceed " + MAX_IMAGE_DIMENSION
                    + "x" + MAX_IMAGE_DIMENSION + " (" + opts.outWidth + "x" + opts.outHeight + ")");
        }
    }

    @Nullable
    static int[] tryReadPngIhdrDimensions(@NonNull byte[] bytes) {
        // PNG signature (8 bytes) + IHDR length (4) + "IHDR" (4) + width (4) + height (4) = 24 bytes
        if (bytes.length < 24) {
            return null;
        }
        if ((bytes[0] & 0xFF) != 0x89 || bytes[1] != 'P' || bytes[2] != 'N' || bytes[3] != 'G'
                || bytes[4] != 0x0D || bytes[5] != 0x0A || bytes[6] != 0x1A || bytes[7] != 0x0A) {
            return null;
        }
        if (bytes[12] != 'I' || bytes[13] != 'H' || bytes[14] != 'D' || bytes[15] != 'R') {
            return null;
        }
        int width = ((bytes[16] & 0xFF) << 24)
                | ((bytes[17] & 0xFF) << 16)
                | ((bytes[18] & 0xFF) << 8)
                | (bytes[19] & 0xFF);
        int height = ((bytes[20] & 0xFF) << 24)
                | ((bytes[21] & 0xFF) << 16)
                | ((bytes[22] & 0xFF) << 8)
                | (bytes[23] & 0xFF);
        return new int[]{width, height};
    }

    @NonNull
    private static String writeValidatedImageFile(@NonNull byte[] bytes, @NonNull File outputDir,
                                                  @NonNull String prefix) throws CodecException {
        if (!outputDir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            outputDir.mkdirs();
        }
        File outFile = new File(outputDir, prefix + "_" + UUID.randomUUID().toString().replace("-", "") + ".png");
        try (FileOutputStream fos = new FileOutputStream(outFile)) {
            fos.write(bytes);
            fos.flush();
        } catch (IOException e) {
            throw new CodecException("Failed to write imported image file", e);
        }
        NexusAvatarFrameRenderer.invalidateCache(outFile.getAbsolutePath());
        return outFile.getAbsolutePath();
    }

    @Nullable
    private static byte[] loadNormalizedPngBytes(@Nullable String path) throws CodecException {
        if (path == null || path.isEmpty()) {
            return null;
        }
        File file = new File(path);
        if (!file.isFile() || file.length() <= 0) {
            return null;
        }
        if (file.length() <= MAX_SINGLE_IMAGE_BYTES) {
            try (FileInputStream fis = new FileInputStream(file)) {
                byte[] raw = NexusAvatarFrameConfig.readStreamBounded(fis, MAX_SINGLE_IMAGE_BYTES);
                if (raw != null && raw.length > 0) {
                    int[] dims = tryReadPngIhdrDimensions(raw);
                    if (dims != null && dims[0] > 0 && dims[1] > 0
                            && dims[0] <= MAX_IMAGE_DIMENSION && dims[1] <= MAX_IMAGE_DIMENSION) {
                        return raw;
                    }
                }
            } catch (IOException e) {
                throw new CodecException("Failed to read local frame image", e);
            }
        }
        // Re-encode & downscale to <= 512x512 PNG
        try (FileInputStream fis = new FileInputStream(file)) {
            Bitmap bmp = NexusAvatarFrameConfig.decodeAndNormalizeImage(fis);
            if (bmp == null) {
                return null;
            }
            try {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                bmp.compress(Bitmap.CompressFormat.PNG, 100, bos);
                byte[] encoded = bos.toByteArray();
                if (encoded.length > MAX_SINGLE_IMAGE_BYTES) {
                    throw new CodecException("Encoded image exceeds 1 MB limit");
                }
                return encoded;
            } finally {
                if (!bmp.isRecycled()) {
                    bmp.recycle();
                }
            }
        } catch (IOException e) {
            throw new CodecException("Failed to encode local frame image", e);
        }
    }
}
