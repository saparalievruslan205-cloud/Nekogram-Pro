package tw.nekomimi.nekogram.nexus.bubbles;

import android.app.Application;
import android.util.Base64;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.telegram.messenger.ApplicationLoader;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, application = Application.class)
public class NexusBubbleCodecTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Before
    public void setUp() {
        ApplicationLoader.applicationContext = RuntimeEnvironment.getApplication();
        NexusBubbleConfig.resetCacheForTesting();
        RuntimeEnvironment.getApplication()
                .getSharedPreferences(NexusBubbleConfig.PREFS_NAME, Application.MODE_PRIVATE)
                .edit()
                .clear()
                .commit();
    }

    @After
    public void tearDown() {
        NexusBubbleConfig.resetCacheForTesting();
    }

    @Test
    public void configDefaultsAreDisabledAndZeroOverhead() {
        assertFalse(NexusBubbleConfig.isEnabled());
        assertFalse(NexusBubbleConfig.isSameForBoth());
        assertNull(NexusBubbleConfig.getActiveStyle(true));
        assertNull(NexusBubbleConfig.getActiveStyle(false));

        NexusBubbleStyle out = NexusBubbleConfig.getStyleCopy(true);
        assertEquals(NexusBubbleStyle.PRESET_DEFAULT, out.presetId);
        assertFalse(out.isCustomized());
    }

    @Test
    public void configSupportsSeparateAndSharedOutInStylesAndSavedPresets() {
        NexusBubbleStyle capy = NexusBubbleStyle.createPreset(NexusBubbleStyle.PRESET_CAPYBARA, true);
        NexusBubbleStyle cyber = NexusBubbleStyle.createPreset(NexusBubbleStyle.PRESET_CYBER_HUD, false);

        NexusBubbleConfig.setStyle(true, capy);
        NexusBubbleConfig.setStyle(false, cyber);

        // Still null while master switch is off
        assertNull(NexusBubbleConfig.getActiveStyle(true));
        assertNull(NexusBubbleConfig.getActiveStyle(false));

        NexusBubbleConfig.setEnabled(true);
        assertNotNull(NexusBubbleConfig.getActiveStyle(true));
        assertNotNull(NexusBubbleConfig.getActiveStyle(false));
        assertEquals(NexusBubbleStyle.ORNAMENT_CAPYBARA, NexusBubbleConfig.getActiveStyle(true).ornamentType);
        assertEquals(NexusBubbleStyle.ORNAMENT_CYBER_HUD, NexusBubbleConfig.getActiveStyle(false).ornamentType);

        // Same for both uses outgoing style for both directions
        NexusBubbleConfig.setSameForBoth(true);
        assertEquals(NexusBubbleStyle.ORNAMENT_CAPYBARA, NexusBubbleConfig.getActiveStyle(false).ornamentType);

        // User saved presets CRUD
        NexusBubbleConfig.SavedPreset saved = NexusBubbleConfig.saveUserPreset("My Capy", capy);
        List<NexusBubbleConfig.SavedPreset> presets = NexusBubbleConfig.getSavedPresets();
        assertEquals(1, presets.size());
        assertEquals("My Capy", presets.get(0).name);
        assertTrue(NexusBubbleConfig.deleteUserPreset(saved.id));
        assertTrue(NexusBubbleConfig.getSavedPresets().isEmpty());
    }

    @Test
    public void styleClampsOutOfRangeValues() {
        NexusBubbleStyle s = new NexusBubbleStyle();
        s.cornerRadiusDp = 999;
        s.opacityPercent = 3;
        s.strokeWidthDp = 25f;
        s.stickerSizeDp = 200;
        s.stickerOffsetXDp = -100;
        s.stickerOffsetYDp = 100;
        s.frameInsetPercent = 90;
        s.gradientAngle = -45;
        s.clamp();

        assertEquals(NexusBubbleStyle.MAX_CORNER_RADIUS_DP, s.cornerRadiusDp);
        assertEquals(NexusBubbleStyle.MIN_OPACITY_PERCENT, s.opacityPercent);
        assertEquals(NexusBubbleStyle.MAX_STROKE_WIDTH_DP, s.strokeWidthDp, 0.001f);
        assertEquals(NexusBubbleStyle.MAX_STICKER_SIZE_DP, s.stickerSizeDp);
        assertEquals(NexusBubbleStyle.MIN_STICKER_OFFSET_DP, s.stickerOffsetXDp);
        assertEquals(NexusBubbleStyle.MAX_STICKER_OFFSET_DP, s.stickerOffsetYDp);
        assertEquals(NexusBubbleStyle.MAX_FRAME_INSET_PERCENT, s.frameInsetPercent);
        assertEquals(315, s.gradientAngle);
    }

    @Test
    public void resolveAssetFileBlocksPathTraversal() throws Exception {
        File dir = temporaryFolder.newFolder("bubbles");
        assertNull(NexusBubbleConfig.resolveAssetFile("../secret.png", dir));
        assertNull(NexusBubbleConfig.resolveAssetFile("/etc/passwd", dir));
        assertNull(NexusBubbleConfig.resolveAssetFile("sub/file.png", dir));
        assertNull(NexusBubbleConfig.resolveAssetFile("sub\\file.png", dir));
        assertNotNull(NexusBubbleConfig.resolveAssetFile("sticker_123.png", dir));
    }

    @Test
    public void codecRoundTripWithPngLayers() throws Exception {
        File exportDir = temporaryFolder.newFolder("export_assets");
        File importDir = temporaryFolder.newFolder("import_assets");

        byte[] stickerPng = buildMinimalPngHeaderBytes(128, 128);
        byte[] framePng = buildMinimalPngHeaderBytes(256, 256);
        byte[] doodlePng = buildMinimalPngHeaderBytes(320, 160);

        writeBytes(new File(exportDir, "sticker_orig.png"), stickerPng);
        writeBytes(new File(exportDir, "frame_orig.png"), framePng);
        writeBytes(new File(exportDir, "doodle_orig.png"), doodlePng);

        NexusBubbleStyle style = NexusBubbleStyle.createPreset(NexusBubbleStyle.PRESET_SAKURA, true);
        style.customStickerPath = "sticker_orig.png";
        style.customFramePath = "frame_orig.png";
        style.customDoodlePath = "doodle_orig.png";
        style.stickerAnchor = NexusBubbleStyle.ANCHOR_TOP_LEFT;
        style.stickerSizeDp = 42;
        style.frameInsetPercent = 30;

        String exported = NexusBubbleCodec.exportPreset("Sakura Pro", style, exportDir, true);
        assertTrue(exported.startsWith(NexusBubbleCodec.CLIPBOARD_PREFIX));
        // Local filenames must NOT leak into exported JSON
        assertFalse(exported.contains("sticker_orig.png"));

        NexusBubbleCodec.ImportedPreset imported = NexusBubbleCodec.importPreset(exported, importDir);
        assertEquals("Sakura Pro", imported.name);
        assertEquals(NexusBubbleStyle.ORNAMENT_SAKURA, imported.style.ornamentType);
        assertEquals(NexusBubbleStyle.ANCHOR_TOP_LEFT, imported.style.stickerAnchor);
        assertEquals(42, imported.style.stickerSizeDp);
        assertEquals(30, imported.style.frameInsetPercent);

        assertNotNull(imported.style.customStickerPath);
        assertNotNull(imported.style.customFramePath);
        assertNotNull(imported.style.customDoodlePath);
        assertNotEquals("sticker_orig.png", imported.style.customStickerPath);
        assertTrue(new File(importDir, imported.style.customStickerPath).isFile());
        assertTrue(new File(importDir, imported.style.customFramePath).isFile());
        assertTrue(new File(importDir, imported.style.customDoodlePath).isFile());
    }

    @Test
    public void codecRejectsPayloadOverMaxSize() {
        byte[] oversized = new byte[NexusBubbleCodec.MAX_PAYLOAD_BYTES + 1];
        try {
            NexusBubbleCodec.decodePreset(oversized);
            fail("Expected CodecException for payload > 1.5 MB");
        } catch (NexusBubbleCodec.CodecException expected) {
            assertTrue(expected.getMessage().contains("size"));
        }
    }

    @Test
    public void codecRejectsLayerExceeding512Px() throws Exception {
        byte[] tooBigPng = buildMinimalPngHeaderBytes(513, 512);
        JSONObject root = new JSONObject();
        root.put("format", NexusBubbleCodec.FORMAT_ID);
        root.put("version", NexusBubbleCodec.FORMAT_VERSION);
        root.put("name", "Huge");
        root.put("style", new NexusBubbleStyle().toJson(false));
        JSONObject layers = new JSONObject();
        layers.put("sticker", Base64.encodeToString(tooBigPng, Base64.NO_WRAP));
        root.put("layers", layers);

        try {
            NexusBubbleCodec.decodePreset(root.toString());
            fail("Expected CodecException for 513x512 image");
        } catch (NexusBubbleCodec.CodecException expected) {
            assertTrue(expected.getMessage().contains("512"));
        }
    }

    @Test
    public void codecStripsInjectedPathsAndRejectsMalformedJson() throws Exception {
        // Injected local path inside style JSON must be ignored
        JSONObject styleJson = new NexusBubbleStyle().toJson(false);
        styleJson.put("customStickerPath", "../../etc/passwd");
        styleJson.put("customFramePath", "/sdcard/evil.png");

        JSONObject root = new JSONObject();
        root.put("format", NexusBubbleCodec.FORMAT_ID);
        root.put("version", NexusBubbleCodec.FORMAT_VERSION);
        root.put("name", "Untrusted");
        root.put("style", styleJson);

        NexusBubbleCodec.DecodedPreset decoded = NexusBubbleCodec.decodePreset(root.toString());
        assertNull(decoded.style.customStickerPath);
        assertNull(decoded.style.customFramePath);
        assertNull(decoded.style.customDoodlePath);

        // Invalid color type
        JSONObject badStyle = new NexusBubbleStyle().toJson(false);
        badStyle.put("fillColor1", "not-a-color");
        root.put("style", badStyle);
        try {
            NexusBubbleCodec.decodePreset(root.toString());
            fail("Expected CodecException for invalid color");
        } catch (NexusBubbleCodec.CodecException expected) {
            assertTrue(expected.getMessage().contains("color"));
        }

        // Wrong format
        root.put("style", new NexusBubbleStyle().toJson(false));
        root.put("format", "other");
        try {
            NexusBubbleCodec.decodePreset(root.toString());
            fail("Expected CodecException for wrong format");
        } catch (NexusBubbleCodec.CodecException expected) {
            assertTrue(expected.getMessage().contains("format"));
        }

        // Non-image garbage in layer
        root.put("format", NexusBubbleCodec.FORMAT_ID);
        JSONObject badLayers = new JSONObject();
        badLayers.put("doodle", Base64.encodeToString("not a png at all 1234567890".getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP));
        root.put("layers", badLayers);
        try {
            NexusBubbleCodec.decodePreset(root.toString());
            fail("Expected CodecException for non-image layer");
        } catch (NexusBubbleCodec.CodecException expected) {
            assertTrue(expected.getMessage().contains("valid"));
        }
    }

    private static byte[] buildMinimalPngHeaderBytes(int width, int height) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        DataOutputStream dos = new DataOutputStream(bos);
        // 8-byte PNG signature
        dos.write(new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A});
        // IHDR length (13) + chunk type "IHDR"
        dos.writeInt(13);
        dos.writeBytes("IHDR");
        dos.writeInt(width);
        dos.writeInt(height);
        // bit depth, color type, compression, filter, interlace
        dos.write(new byte[]{8, 6, 0, 0, 0});
        // dummy CRC
        dos.writeInt(0);
        dos.flush();
        return bos.toByteArray();
    }

    private static void writeBytes(File file, byte[] data) throws Exception {
        try (FileOutputStream fos = new FileOutputStream(file)) {
            fos.write(data);
        }
    }
}
