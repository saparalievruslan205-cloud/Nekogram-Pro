package tw.nekomimi.nekogram.nexus.bubbles;

import android.app.Application;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.util.LruCache;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.util.ReflectionHelpers;
import org.telegram.messenger.AndroidUtilities;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE, application = Application.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class NexusBubbleRendererTest {
    private static final int TOP = 26;
    private static final int BODY_TOP = TOP + 2; // Renderer body inset at 1x density.
    private static final int BOTTOM = 96;
    private float previousDensity;

    @Before
    public void useOnePixelPerDp() {
        previousDensity = AndroidUtilities.density;
        AndroidUtilities.density = 1f;
    }

    @After
    public void restoreDensity() {
        AndroidUtilities.density = previousDensity;
    }

    @Test
    public void capybaraAppearsOnFirstAndStandaloneBubblesOnly() {
        for (boolean isOut : new boolean[]{false, true}) {
            for (boolean joinsBelow : new boolean[]{false, true}) {
                Bitmap first = render(NexusBubbleStyle.ORNAMENT_CAPYBARA, isOut, false, joinsBelow);
                Bitmap firstPlain = render(NexusBubbleStyle.ORNAMENT_NONE, isOut, false, joinsBelow);
                assertTrue(differentPixels(first, firstPlain, 0, BODY_TOP) > 0);

                Bitmap continuation = render(NexusBubbleStyle.ORNAMENT_CAPYBARA, isOut, true, joinsBelow);
                Bitmap continuationPlain = render(NexusBubbleStyle.ORNAMENT_NONE, isOut, true, joinsBelow);
                assertEquals(0, differentPixels(continuation, continuationPlain, 0, continuation.getHeight()));
            }
        }
    }

    @Test
    public void catEarsStayAtTheStartButPawPrintSurvivesOnFollowingBubbles() {
        for (boolean isOut : new boolean[]{false, true}) {
            Bitmap first = render(NexusBubbleStyle.ORNAMENT_CAT_EARS, isOut, false, true);
            Bitmap firstPlain = render(NexusBubbleStyle.ORNAMENT_NONE, isOut, false, true);
            assertTrue(differentPixels(first, firstPlain, 0, BODY_TOP) > 0);

            Bitmap next = render(NexusBubbleStyle.ORNAMENT_CAT_EARS, isOut, true, true);
            Bitmap nextPlain = render(NexusBubbleStyle.ORNAMENT_NONE, isOut, true, true);
            assertEquals(0, differentPixels(next, nextPlain, 0, BODY_TOP));
            assertTrue(differentPixels(next, nextPlain, BOTTOM - 20, BOTTOM) > 0);
        }
    }

    @Test
    public void otherPresetDetailsDoNotProtrudeAboveJoinedBubbles() {
        for (int ornament : new int[]{NexusBubbleStyle.ORNAMENT_WINTER_ICICLES,
                NexusBubbleStyle.ORNAMENT_SAKURA, NexusBubbleStyle.ORNAMENT_PIXEL_RPG,
                NexusBubbleStyle.ORNAMENT_CYBER_HUD}) {
            for (boolean isOut : new boolean[]{false, true}) {
                Bitmap next = render(ornament, isOut, true, false);
                Bitmap plain = render(NexusBubbleStyle.ORNAMENT_NONE, isOut, true, false);
                assertEquals("ornament " + ornament, 0, differentPixels(next, plain, 0, BODY_TOP));
                assertTrue("ornament " + ornament, differentPixels(next, plain, BODY_TOP, BOTTOM) > 0);
            }
        }
    }

    @Test
    public void customStickerIsOnlyHiddenWhenItProtrudes() {
        String asset = "bubble-regression-test.png";
        Bitmap sticker = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888);
        sticker.eraseColor(Color.MAGENTA);
        LruCache<String, Bitmap> cache = ReflectionHelpers.getStaticField(NexusBubbleRenderer.class, "BITMAP_CACHE");
        cache.put(asset, sticker);
        try {
            NexusBubbleStyle style = testStyle(NexusBubbleStyle.ORNAMENT_NONE);
            style.customStickerPath = asset;
            style.stickerAnchor = NexusBubbleStyle.ANCHOR_TOP_CENTER;
            style.stickerSizeDp = 20;

            Bitmap first = render(style, true, false, true);
            Bitmap firstPlain = render(NexusBubbleStyle.ORNAMENT_NONE, true, false, true);
            assertTrue(differentPixels(first, firstPlain, 0, BODY_TOP) > 0);

            Bitmap nextPlain = render(NexusBubbleStyle.ORNAMENT_NONE, true, true, false);
            Bitmap next = render(style, true, true, false);
            assertEquals(0, differentPixels(next, nextPlain, 0, next.getHeight()));

            style.stickerOffsetYDp = 16;
            Bitmap inset = render(style, true, true, false);
            assertEquals(0, differentPixels(inset, nextPlain, 0, BODY_TOP));
            assertTrue(differentPixels(inset, nextPlain, BODY_TOP, BOTTOM) > 0);
        } finally {
            cache.remove(asset);
        }
    }

    private static NexusBubbleStyle testStyle(int ornament) {
        NexusBubbleStyle style = new NexusBubbleStyle();
        style.shadowEnabled = false;
        style.opacityPercent = 100;
        style.ornamentType = ornament;
        return style;
    }

    private static Bitmap render(int ornament, boolean isOut, boolean joinsAbove, boolean joinsBelow) {
        return render(testStyle(ornament), isOut, joinsAbove, joinsBelow);
    }

    private static Bitmap render(NexusBubbleStyle style, boolean isOut, boolean joinsAbove, boolean joinsBelow) {
        Bitmap bitmap = Bitmap.createBitmap(220, 114, Bitmap.Config.ARGB_8888);
        NexusBubbleRenderer.drawBubble(new Canvas(bitmap), new Rect(24, TOP, 196, BOTTOM),
                isOut, false, joinsAbove, joinsBelow, false, false, 255, 0xFF4488AA,
                null, null, null, 0, style);
        return bitmap;
    }

    private static int differentPixels(Bitmap a, Bitmap b, int yStart, int yEnd) {
        int differences = 0;
        for (int y = yStart; y < yEnd; y++) {
            for (int x = 0; x < a.getWidth(); x++) {
                if (a.getPixel(x, y) != b.getPixel(x, y)) {
                    differences++;
                }
            }
        }
        return differences;
    }
}
