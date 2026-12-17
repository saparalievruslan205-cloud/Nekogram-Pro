package tw.nekomimi.nekogram.nexus.avatarframe;

import android.app.Application;
import android.content.Context;
import android.util.Base64;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.telegram.messenger.ApplicationLoader;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.zip.CRC32;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE, application = Application.class)
public class NexusAvatarFrameCodecTest {

    private File tempDir;

    @Before
    public void setUp() {
        Application app = RuntimeEnvironment.getApplication();
        ApplicationLoader.applicationContext = app;
        app.getSharedPreferences(NexusAvatarFrameConfig.PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .clear()
                .commit();
        NexusAvatarFrameConfig.resetCacheForTesting();
        NexusAvatarFrameRenderer.clearCache();

        tempDir = new File(app.getCacheDir(), "nexus_frame_codec_test_" + System.nanoTime());
        //noinspection ResultOfMethodCallIgnored
        tempDir.mkdirs();
    }

    @After
    public void tearDown() {
        NexusAvatarFrameConfig.resetCacheForTesting();
        NexusAvatarFrameRenderer.clearCache();
        deleteRecursively(tempDir);
    }

    @Test
    public void configDefaultsAreDisabledAndNonePreset() {
        assertFalse(NexusAvatarFrameConfig.isEnabled());
        NexusAvatarFrameStyle active = NexusAvatarFrameConfig.getActiveStyle();
        assertEquals(NexusAvatarFrameStyle.PRESET_NONE, active.presetId);
        assertFalse(active.hasVisibleContent());
        assertTrue(NexusAvatarFrameConfig.getSavedPresets().isEmpty());
    }

    @Test
    public void configPersistsActiveStyleAndSavedPresetsCrud() {
        NexusAvatarFrameConfig.setEnabled(true);
        NexusAvatarFrameStyle style = NexusAvatarFrameStyle.forPreset(NexusAvatarFrameStyle.PRESET_CYBER_ORBIT)
                .toBuilder()
                .setName("My Cyber")
                .setPrimaryColor(0xFF00F5D4)
                .setSecondaryColor(0xFF5B6CFF)
                .setStrokeWidthDp(3.4f)
                .setGlowIntensity(0.85f)
                .setGradientAngle(120f)
                .build();
        NexusAvatarFrameConfig.setActiveStyle(style);
        NexusAvatarFrameStyle saved = NexusAvatarFrameConfig.savePreset(style);

        // Reload from SharedPreferences to verify persistence
        NexusAvatarFrameConfig.resetCacheForTesting();

        assertTrue(NexusAvatarFrameConfig.isEnabled());
        NexusAvatarFrameStyle reloaded = NexusAvatarFrameConfig.getActiveStyle();
        assertEquals(NexusAvatarFrameStyle.PRESET_CYBER_ORBIT, reloaded.presetId);
        assertEquals(0xFF00F5D4, reloaded.primaryColor);
        assertEquals(3.4f, reloaded.strokeWidthDp, 0.001f);
        assertEquals(0.85f, reloaded.glowIntensity, 0.001f);

        List<NexusAvatarFrameStyle> presets = NexusAvatarFrameConfig.getSavedPresets();
        assertEquals(1, presets.size());
        assertEquals("My Cyber", presets.get(0).name);
        assertEquals(saved.id, presets.get(0).id);

        assertTrue(NexusAvatarFrameConfig.deletePreset(saved.id));
        assertTrue(NexusAvatarFrameConfig.getSavedPresets().isEmpty());
    }

    @Test
    public void styleClampsOutOfRangeFieldsAndUnknownPreset() {
        NexusAvatarFrameStyle clamped = new NexusAvatarFrameStyle.Builder()
                .setPresetId("NON_EXISTENT_PRESET")
                .setStrokeWidthDp(99f)
                .setGlowIntensity(-5f)
                .setGradientAngle(-45f)
                .setAlpha(Float.NaN)
                .setImageScale(5.0f)
                .setImageRotation(-999f)
                .setImageAlpha(2.0f)
                .build();

        assertEquals(NexusAvatarFrameStyle.PRESET_NONE, clamped.presetId);
        assertEquals(NexusAvatarFrameStyle.MAX_STROKE_DP, clamped.strokeWidthDp, 0.001f);
        assertEquals(NexusAvatarFrameStyle.MIN_GLOW, clamped.glowIntensity, 0.001f);
        assertEquals(315f, clamped.gradientAngle, 0.001f);
        assertEquals(NexusAvatarFrameStyle.DEFAULT_ALPHA, clamped.alpha, 0.001f);
        assertEquals(NexusAvatarFrameStyle.MAX_IMAGE_SCALE, clamped.imageScale, 0.001f);
        assertEquals(NexusAvatarFrameStyle.MIN_IMAGE_ROTATION, clamped.imageRotation, 0.001f);
        assertEquals(NexusAvatarFrameStyle.MAX_IMAGE_ALPHA, clamped.imageAlpha, 0.001f);
    }

    @Test
    public void codecRoundTripPreservesStyleAndEmbeddedPngLayers() throws Exception {
        File frameFile = new File(tempDir, "src_frame.png");
        File doodleFile = new File(tempDir, "src_doodle.png");
        writeBytes(frameFile, buildMinimalValidPng(64, 64));
        writeBytes(doodleFile, buildMinimalValidPng(128, 128));

        NexusAvatarFrameStyle original = NexusAvatarFrameStyle.forPreset(NexusAvatarFrameStyle.PRESET_SAKURA_WREATH)
                .toBuilder()
                .setName("Sakura Custom")
                .setPrimaryColor(0xFFFF80AB)
                .setSecondaryColor(0xFFFFF0F5)
                .setStrokeWidthDp(3.2f)
                .setGlowIntensity(0.7f)
                .setGradientAngle(75f)
                .setAlpha(0.92f)
                .setCustomFrameImagePath(frameFile.getAbsolutePath())
                .setImageScale(1.15f)
                .setImageRotation(15f)
                .setImageAlpha(0.88f)
                .setCustomDoodlePath(doodleFile.getAbsolutePath())
                .build();

        byte[] exported = NexusAvatarFrameCodec.exportToBytes(original);
        assertTrue(exported.length > 0 && exported.length <= NexusAvatarFrameCodec.MAX_FILE_BYTES);

        File importOutDir = new File(tempDir, "imported");
        NexusAvatarFrameStyle imported = NexusAvatarFrameCodec.importFromBytes(exported, importOutDir);

        assertEquals(original.presetId, imported.presetId);
        assertEquals(original.name, imported.name);
        assertEquals(original.primaryColor, imported.primaryColor);
        assertEquals(original.secondaryColor, imported.secondaryColor);
        assertEquals(original.strokeWidthDp, imported.strokeWidthDp, 0.001f);
        assertEquals(original.glowIntensity, imported.glowIntensity, 0.001f);
        assertEquals(original.gradientAngle, imported.gradientAngle, 0.001f);
        assertEquals(original.alpha, imported.alpha, 0.001f);
        assertEquals(original.imageScale, imported.imageScale, 0.001f);
        assertEquals(original.imageRotation, imported.imageRotation, 0.001f);
        assertEquals(original.imageAlpha, imported.imageAlpha, 0.001f);

        assertNotNull(imported.customFrameImagePath);
        assertNotNull(imported.customDoodlePath);
        assertNotEquals(original.customFrameImagePath, imported.customFrameImagePath);
        assertNotEquals(original.customDoodlePath, imported.customDoodlePath);
        assertTrue(new File(imported.customFrameImagePath).isFile());
        assertTrue(new File(imported.customDoodlePath).isFile());
    }

    @Test
    public void codecRejectsPayloadExceedingOnePointFiveMegabytes() {
        byte[] oversized = new byte[NexusAvatarFrameCodec.MAX_FILE_BYTES + 1];
        try {
            NexusAvatarFrameCodec.importFromBytes(oversized, tempDir);
            fail("Expected CodecException for oversized payload");
        } catch (NexusAvatarFrameCodec.CodecException expected) {
            assertTrue(expected.getMessage().contains("1.5 MB"));
        }
    }

    @Test
    public void codecRejectsImageDimensionsExceeding512Px() throws Exception {
        byte[] hugePng = buildMinimalValidPng(1024, 512);
        JSONObject root = new JSONObject();
        root.put("format", NexusAvatarFrameCodec.FORMAT_ID);
        root.put("version", NexusAvatarFrameCodec.FORMAT_VERSION);
        root.put("style", NexusAvatarFrameStyle.forPreset(NexusAvatarFrameStyle.PRESET_CUSTOM).toJson(false));
        root.put("frameImagePng", Base64.encodeToString(hugePng, Base64.NO_WRAP));

        try {
            NexusAvatarFrameCodec.importFromJson(root.toString(), tempDir);
            fail("Expected CodecException for > 512x512 image");
        } catch (NexusAvatarFrameCodec.CodecException expected) {
            assertTrue(expected.getMessage().contains("512"));
        }
    }

    @Test
    public void codecRejectsInvalidFormatVersionAndIgnoresInjectedLocalPaths() throws Exception {
        JSONObject badFormat = new JSONObject();
        badFormat.put("format", "wrong_format");
        badFormat.put("version", 1);
        badFormat.put("style", new JSONObject());
        try {
            NexusAvatarFrameCodec.importFromJson(badFormat.toString(), tempDir);
            fail("Expected CodecException for invalid format");
        } catch (NexusAvatarFrameCodec.CodecException expected) {
            // ok
        }

        JSONObject badVersion = new JSONObject();
        badVersion.put("format", NexusAvatarFrameCodec.FORMAT_ID);
        badVersion.put("version", 99);
        badVersion.put("style", new JSONObject());
        try {
            NexusAvatarFrameCodec.importFromJson(badVersion.toString(), tempDir);
            fail("Expected CodecException for unsupported version");
        } catch (NexusAvatarFrameCodec.CodecException expected) {
            // ok
        }

        // Security: raw local paths injected into style JSON must be ignored
        JSONObject styleWithTraversal = NexusAvatarFrameStyle.forPreset(NexusAvatarFrameStyle.PRESET_CAT_EARS).toJson(false);
        styleWithTraversal.put("customFrameImagePath", "../../etc/passwd");
        styleWithTraversal.put("customDoodlePath", "/data/data/secret.png");

        JSONObject safeRoot = new JSONObject();
        safeRoot.put("format", NexusAvatarFrameCodec.FORMAT_ID);
        safeRoot.put("version", NexusAvatarFrameCodec.FORMAT_VERSION);
        safeRoot.put("style", styleWithTraversal);

        NexusAvatarFrameStyle imported = NexusAvatarFrameCodec.importFromJson(safeRoot.toString(), tempDir);
        assertEquals(NexusAvatarFrameStyle.PRESET_CAT_EARS, imported.presetId);
        assertNull(imported.customFrameImagePath);
        assertNull(imported.customDoodlePath);
    }

    /**
     * Builds a syntactically valid PNG byte sequence with the requested IHDR width/height.
     */
    private static byte[] buildMinimalValidPng(int width, int height) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        // PNG signature
        out.write(new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A});
        // IHDR chunk (13 bytes)
        ByteBuffer ihdr = ByteBuffer.allocate(13);
        ihdr.putInt(width);
        ihdr.putInt(height);
        ihdr.put((byte) 8); // bit depth
        ihdr.put((byte) 6); // RGBA
        ihdr.put((byte) 0); // compression
        ihdr.put((byte) 0); // filter
        ihdr.put((byte) 0); // interlace
        writePngChunk(out, "IHDR", ihdr.array());
        // IEND chunk
        writePngChunk(out, "IEND", new byte[0]);
        return out.toByteArray();
    }

    private static void writePngChunk(ByteArrayOutputStream out, String type, byte[] data) throws Exception {
        ByteBuffer lenBuf = ByteBuffer.allocate(4);
        lenBuf.putInt(data.length);
        out.write(lenBuf.array());
        byte[] typeBytes = type.getBytes("US-ASCII");
        out.write(typeBytes);
        out.write(data);
        CRC32 crc = new CRC32();
        crc.update(typeBytes);
        crc.update(data);
        ByteBuffer crcBuf = ByteBuffer.allocate(4);
        crcBuf.putInt((int) crc.getValue());
        out.write(crcBuf.array());
    }

    private static void writeBytes(File file, byte[] data) throws Exception {
        try (FileOutputStream fos = new FileOutputStream(file)) {
            fos.write(data);
        }
    }

    private static void deleteRecursively(File file) {
        if (file == null || !file.exists()) {
            return;
        }
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File c : children) {
                    deleteRecursively(c);
                }
            }
        }
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }
}
