package tw.nekomimi.nekogram.nexus.profile;

import android.app.Application;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;

import androidx.core.graphics.ColorUtils;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.telegram.messenger.ApplicationLoader;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, application = Application.class)
public class NexusPaletteExtractorTest {

    @Before
    public void setUp() {
        ApplicationLoader.applicationContext = RuntimeEnvironment.getApplication();
        NexusProfileConfig.resetCacheForTesting();
        NexusProfileConfig.resetToDefaults();
    }

    @After
    public void tearDown() {
        NexusProfileConfig.resetToDefaults();
        NexusProfileConfig.resetCacheForTesting();
    }

    @Test
    public void extractNullBitmap_returnsSafeDefault() {
        NexusPaletteExtractor.PaletteResult result = NexusPaletteExtractor.extract(null);
        assertEquals(NexusPaletteExtractor.DEFAULT_PRIMARY, result.primaryColor);
        assertEquals(NexusPaletteExtractor.DEFAULT_SECONDARY, result.secondaryColor);
        assertEquals(NexusPaletteExtractor.DEFAULT_ACCENT, result.accentColor);
        assertFalse(result.isLightBackdrop);
        assertEquals(NexusPaletteExtractor.TEXT_LIGHT, result.onGlassTextColor);
    }

    @Test
    public void extractDarkBitmap_detectsDarkAndHighContrastWhiteText() {
        Bitmap bmp = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888);
        bmp.eraseColor(0xFF101B33);
        try {
            NexusPaletteExtractor.PaletteResult result = NexusPaletteExtractor.extract(bmp);
            assertFalse(result.isLightBackdrop);
            assertEquals(NexusPaletteExtractor.TEXT_LIGHT, result.onGlassTextColor);
            double contrast = ColorUtils.calculateContrast(result.onGlassTextColor, result.primaryColor);
            assertTrue("Expected WCAG contrast >= 4.5, got " + contrast, contrast >= 4.5);
        } finally {
            bmp.recycle();
        }
    }

    @Test
    public void extractLightBitmap_detectsLightAndHighContrastDarkText() {
        Bitmap bmp = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888);
        bmp.eraseColor(0xFFEAF2FC);
        try {
            NexusPaletteExtractor.PaletteResult result = NexusPaletteExtractor.extract(bmp);
            assertTrue(result.isLightBackdrop);
            assertEquals(NexusPaletteExtractor.TEXT_DARK, result.onGlassTextColor);
            double contrast = ColorUtils.calculateContrast(result.onGlassTextColor, result.primaryColor);
            assertTrue("Expected WCAG contrast >= 4.5, got " + contrast, contrast >= 4.5);
        } finally {
            bmp.recycle();
        }
    }

    @Test
    public void extractColorfulBitmap_findsDominantAndVibrantAccent() {
        Bitmap bmp = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        Paint p = new Paint();
        // 70% deep indigo
        p.setColor(0xFF16224A);
        canvas.drawRect(0, 0, 120, 120, p);
        // 30% vibrant coral-orange accent stripe
        p.setColor(0xFFFF6A3D);
        canvas.drawRect(0, 84, 120, 120, p);

        try {
            NexusPaletteExtractor.PaletteResult result = NexusPaletteExtractor.extract(bmp);
            assertFalse(result.isLightBackdrop);
            assertNotEquals(result.primaryColor, result.secondaryColor);

            float[] accentHsl = new float[3];
            ColorUtils.colorToHSL(result.accentColor, accentHsl);
            assertTrue("Accent should be vibrant (sat >= 0.4), got " + accentHsl[1], accentHsl[1] >= 0.4f);
            assertTrue("Accent lightness should be readable, got " + accentHsl[2],
                    accentHsl[2] >= 0.30f && accentHsl[2] <= 0.75f);
        } finally {
            bmp.recycle();
        }
    }

    @Test
    public void extractMuddyGrayBitmap_avoidsMuddyGrayAccent() {
        Bitmap bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888);
        bmp.eraseColor(0xFF6E6D6A);
        try {
            NexusPaletteExtractor.PaletteResult result = NexusPaletteExtractor.extract(bmp);
            float[] accentHsl = new float[3];
            ColorUtils.colorToHSL(result.accentColor, accentHsl);
            assertTrue("Fallback accent should not be muddy gray (sat >= 0.4), got " + accentHsl[1],
                    accentHsl[1] >= 0.4f);
        } finally {
            bmp.recycle();
        }
    }

    @Test
    public void effectiveLightBackdrop_respectsDimAlpha() {
        assertTrue(NexusPaletteExtractor.isEffectiveLightBackdrop(0xFFE8F1FA, 0xFFD0E3F5, true, 0));
        assertFalse(NexusPaletteExtractor.isEffectiveLightBackdrop(0xFFE8F1FA, 0xFFD0E3F5, true, 65));
    }

    @Test
    public void configDefaultsClampingPresetsAndReset() {
        assertFalse(NexusProfileConfig.isCustomBackdropEnabled());
        assertEquals(NexusProfileConfig.BackdropMode.NONE, NexusProfileConfig.getBackdropMode());
        assertEquals(NexusProfileConfig.DEFAULT_BLUR_RADIUS, NexusProfileConfig.getBlurRadius());
        assertEquals(NexusProfileConfig.DEFAULT_DIM_ALPHA, NexusProfileConfig.getDimAlpha());
        assertEquals(NexusProfileConfig.DEFAULT_LIQUID_GLASS_STRENGTH, NexusProfileConfig.getLiquidGlassStrength());
        assertTrue(NexusProfileConfig.isAdaptiveButtonsEnabled());

        NexusProfileConfig.setBlurRadius(99);
        assertEquals(NexusProfileConfig.MAX_BLUR_RADIUS, NexusProfileConfig.getBlurRadius());
        NexusProfileConfig.setBlurRadius(-5);
        assertEquals(NexusProfileConfig.MIN_BLUR_RADIUS, NexusProfileConfig.getBlurRadius());

        NexusProfileConfig.setDimAlpha(95);
        assertEquals(NexusProfileConfig.MAX_DIM_ALPHA, NexusProfileConfig.getDimAlpha());
        NexusProfileConfig.setDimAlpha(-10);
        assertEquals(NexusProfileConfig.MIN_DIM_ALPHA, NexusProfileConfig.getDimAlpha());

        NexusProfileConfig.setLiquidGlassStrength(140);
        assertEquals(NexusProfileConfig.MAX_LIQUID_GLASS_STRENGTH, NexusProfileConfig.getLiquidGlassStrength());

        long vBefore = NexusProfileConfig.getConfigVersion();
        NexusProfileConfig.setBackdropMode(NexusProfileConfig.BackdropMode.PRESET_WINTER_FROST);
        assertTrue(NexusProfileConfig.isCustomBackdropEnabled());
        assertEquals(NexusProfileConfig.BackdropMode.PRESET_WINTER_FROST, NexusProfileConfig.getBackdropMode());
        assertEquals(NexusProfileConfig.BackdropMode.PRESET_WINTER_FROST.defaultPrimary, NexusProfileConfig.getPrimaryColor());
        assertEquals(NexusProfileConfig.BackdropMode.PRESET_WINTER_FROST.defaultAccent, NexusProfileConfig.getAccentColor());
        assertTrue(NexusProfileConfig.isLightBackdrop());
        assertTrue(NexusProfileConfig.getConfigVersion() > vBefore);

        NexusProfileConfig.resetToDefaults();
        assertFalse(NexusProfileConfig.isCustomBackdropEnabled());
        assertEquals(NexusProfileConfig.BackdropMode.NONE, NexusProfileConfig.getBackdropMode());
        assertEquals(NexusProfileConfig.DEFAULT_BLUR_RADIUS, NexusProfileConfig.getBlurRadius());
        assertEquals(NexusProfileConfig.DEFAULT_DIM_ALPHA, NexusProfileConfig.getDimAlpha());
        assertEquals(NexusProfileConfig.DEFAULT_LIQUID_GLASS_STRENGTH, NexusProfileConfig.getLiquidGlassStrength());
        assertTrue(NexusProfileConfig.isAdaptiveButtonsEnabled());
    }
}
