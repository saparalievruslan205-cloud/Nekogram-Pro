package tw.nekomimi.nekogram.nexus.bubbles;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * Complete style configuration for a Nexus Bubble Studio message bubble.
 */
public final class NexusBubbleStyle {

    public static final String PRESET_DEFAULT = "default";
    public static final String PRESET_CAPYBARA = "capybara";
    public static final String PRESET_CAT_EARS = "cat_ears";
    public static final String PRESET_WINTER = "winter";
    public static final String PRESET_SAKURA = "sakura";
    public static final String PRESET_PIXEL_RPG = "pixel_rpg";
    public static final String PRESET_CYBER_HUD = "cyber_hud";
    public static final String PRESET_GLASS = "glass";
    public static final String PRESET_CUSTOM = "custom";

    public static final String[] BUILT_IN_PRESETS = new String[]{
            PRESET_DEFAULT,
            PRESET_CAPYBARA,
            PRESET_CAT_EARS,
            PRESET_WINTER,
            PRESET_SAKURA,
            PRESET_PIXEL_RPG,
            PRESET_CYBER_HUD,
            PRESET_GLASS
    };

    // Tail / shape modes
    public static final int TAIL_CLASSIC = 0;
    public static final int TAIL_NONE = 1;
    public static final int TAIL_CAPSULE = 2;
    public static final int TAIL_CUT_CORNERS = 3;

    // Fill modes
    public static final int FILL_THEME_DEFAULT = 0;
    public static final int FILL_SOLID = 1;
    public static final int FILL_GRADIENT = 2;
    public static final int FILL_TRANSPARENT_GLASS = 3;

    // Built-in vector ornaments
    public static final int ORNAMENT_NONE = 0;
    public static final int ORNAMENT_CAPYBARA = 1;
    public static final int ORNAMENT_CAT_EARS = 2;
    public static final int ORNAMENT_WINTER_ICICLES = 3;
    public static final int ORNAMENT_SAKURA = 4;
    public static final int ORNAMENT_PIXEL_RPG = 5;
    public static final int ORNAMENT_CYBER_HUD = 6;

    // Sticker anchor positions
    public static final int ANCHOR_TOP_LEFT = 0;
    public static final int ANCHOR_TOP_RIGHT = 1;
    public static final int ANCHOR_TOP_CENTER = 2;
    public static final int ANCHOR_BOTTOM_LEFT = 3;
    public static final int ANCHOR_BOTTOM_RIGHT = 4;

    // Numeric limits
    public static final int MIN_CORNER_RADIUS_DP = 0;
    public static final int MAX_CORNER_RADIUS_DP = 24;
    public static final int DEFAULT_CORNER_RADIUS_DP = 16;

    public static final int MIN_OPACITY_PERCENT = 20;
    public static final int MAX_OPACITY_PERCENT = 100;
    public static final int DEFAULT_OPACITY_PERCENT = 100;

    public static final float MIN_STROKE_WIDTH_DP = 0f;
    public static final float MAX_STROKE_WIDTH_DP = 3f;

    public static final int MIN_STICKER_SIZE_DP = 18;
    public static final int MAX_STICKER_SIZE_DP = 56;
    public static final int DEFAULT_STICKER_SIZE_DP = 34;

    public static final int MIN_STICKER_OFFSET_DP = -24;
    public static final int MAX_STICKER_OFFSET_DP = 24;

    public static final int MIN_FRAME_INSET_PERCENT = 5;
    public static final int MAX_FRAME_INSET_PERCENT = 45;
    public static final int DEFAULT_FRAME_INSET_PERCENT = 25;

    @NonNull
    public String presetId = PRESET_DEFAULT;

    // Shape
    public int cornerRadiusDp = DEFAULT_CORNER_RADIUS_DP;
    public int tailMode = TAIL_CLASSIC;

    // Fill
    public int fillType = FILL_THEME_DEFAULT;
    public int fillColor1 = 0xFF4A78D0;
    public int fillColor2 = 0xFF8B5CF6;
    public int gradientAngle = 135;
    public int opacityPercent = DEFAULT_OPACITY_PERCENT;

    // Stroke & effects
    public float strokeWidthDp = 0f;
    public int strokeColor = 0x66FFFFFF;
    public boolean glowEnabled = false;
    public int glowColor = 0xFF60A5FA;
    public boolean accentStripeEnabled = false;
    public int accentStripeColor = 0xFFF59E0B;
    public boolean shadowEnabled = true;

    // Decor & custom media
    public int ornamentType = ORNAMENT_NONE;
    @Nullable
    public String customStickerPath = null;
    public int stickerAnchor = ANCHOR_TOP_RIGHT;
    public int stickerSizeDp = DEFAULT_STICKER_SIZE_DP;
    public int stickerOffsetXDp = 0;
    public int stickerOffsetYDp = 0;

    @Nullable
    public String customFramePath = null;
    public int frameInsetPercent = DEFAULT_FRAME_INSET_PERCENT;

    @Nullable
    public String customDoodlePath = null;

    public NexusBubbleStyle() {
    }

    @NonNull
    public NexusBubbleStyle copy() {
        NexusBubbleStyle c = new NexusBubbleStyle();
        c.presetId = presetId;
        c.cornerRadiusDp = cornerRadiusDp;
        c.tailMode = tailMode;
        c.fillType = fillType;
        c.fillColor1 = fillColor1;
        c.fillColor2 = fillColor2;
        c.gradientAngle = gradientAngle;
        c.opacityPercent = opacityPercent;
        c.strokeWidthDp = strokeWidthDp;
        c.strokeColor = strokeColor;
        c.glowEnabled = glowEnabled;
        c.glowColor = glowColor;
        c.accentStripeEnabled = accentStripeEnabled;
        c.accentStripeColor = accentStripeColor;
        c.shadowEnabled = shadowEnabled;
        c.ornamentType = ornamentType;
        c.customStickerPath = customStickerPath;
        c.stickerAnchor = stickerAnchor;
        c.stickerSizeDp = stickerSizeDp;
        c.stickerOffsetXDp = stickerOffsetXDp;
        c.stickerOffsetYDp = stickerOffsetYDp;
        c.customFramePath = customFramePath;
        c.frameInsetPercent = frameInsetPercent;
        c.customDoodlePath = customDoodlePath;
        return c;
    }

    @NonNull
    public NexusBubbleStyle clamp() {
        if (presetId == null || presetId.trim().isEmpty()) {
            presetId = PRESET_DEFAULT;
        }
        cornerRadiusDp = clampInt(cornerRadiusDp, MIN_CORNER_RADIUS_DP, MAX_CORNER_RADIUS_DP);
        tailMode = clampInt(tailMode, TAIL_CLASSIC, TAIL_CUT_CORNERS);
        fillType = clampInt(fillType, FILL_THEME_DEFAULT, FILL_TRANSPARENT_GLASS);
        gradientAngle = ((gradientAngle % 360) + 360) % 360;
        opacityPercent = clampInt(opacityPercent, MIN_OPACITY_PERCENT, MAX_OPACITY_PERCENT);
        if (Float.isNaN(strokeWidthDp) || Float.isInfinite(strokeWidthDp)) {
            strokeWidthDp = 0f;
        }
        strokeWidthDp = Math.max(MIN_STROKE_WIDTH_DP, Math.min(MAX_STROKE_WIDTH_DP, strokeWidthDp));
        ornamentType = clampInt(ornamentType, ORNAMENT_NONE, ORNAMENT_CYBER_HUD);
        stickerAnchor = clampInt(stickerAnchor, ANCHOR_TOP_LEFT, ANCHOR_BOTTOM_RIGHT);
        stickerSizeDp = clampInt(stickerSizeDp, MIN_STICKER_SIZE_DP, MAX_STICKER_SIZE_DP);
        stickerOffsetXDp = clampInt(stickerOffsetXDp, MIN_STICKER_OFFSET_DP, MAX_STICKER_OFFSET_DP);
        stickerOffsetYDp = clampInt(stickerOffsetYDp, MIN_STICKER_OFFSET_DP, MAX_STICKER_OFFSET_DP);
        frameInsetPercent = clampInt(frameInsetPercent, MIN_FRAME_INSET_PERCENT, MAX_FRAME_INSET_PERCENT);
        customStickerPath = normalizeEmpty(customStickerPath);
        customFramePath = normalizeEmpty(customFramePath);
        customDoodlePath = normalizeEmpty(customDoodlePath);
        return this;
    }

    /**
     * Returns true when this style actively changes the visual appearance from default Telegram bubbles.
     */
    public boolean isCustomized() {
        if (!PRESET_DEFAULT.equals(presetId)) {
            return true;
        }
        return tailMode != TAIL_CLASSIC
                || fillType != FILL_THEME_DEFAULT
                || opacityPercent != DEFAULT_OPACITY_PERCENT
                || strokeWidthDp > 0.01f
                || glowEnabled
                || accentStripeEnabled
                || !shadowEnabled
                || ornamentType != ORNAMENT_NONE
                || customStickerPath != null
                || customFramePath != null
                || customDoodlePath != null
                || cornerRadiusDp != DEFAULT_CORNER_RADIUS_DP;
    }

    public boolean hasCustomMedia() {
        return customStickerPath != null || customFramePath != null || customDoodlePath != null;
    }

    @NonNull
    public JSONObject toJson(boolean includeLocalPaths) throws JSONException {
        clamp();
        JSONObject obj = new JSONObject();
        obj.put("presetId", presetId);
        obj.put("cornerRadiusDp", cornerRadiusDp);
        obj.put("tailMode", tailMode);
        obj.put("fillType", fillType);
        obj.put("fillColor1", fillColor1);
        obj.put("fillColor2", fillColor2);
        obj.put("gradientAngle", gradientAngle);
        obj.put("opacityPercent", opacityPercent);
        obj.put("strokeWidthDp", (double) strokeWidthDp);
        obj.put("strokeColor", strokeColor);
        obj.put("glowEnabled", glowEnabled);
        obj.put("glowColor", glowColor);
        obj.put("accentStripeEnabled", accentStripeEnabled);
        obj.put("accentStripeColor", accentStripeColor);
        obj.put("shadowEnabled", shadowEnabled);
        obj.put("ornamentType", ornamentType);
        obj.put("stickerAnchor", stickerAnchor);
        obj.put("stickerSizeDp", stickerSizeDp);
        obj.put("stickerOffsetXDp", stickerOffsetXDp);
        obj.put("stickerOffsetYDp", stickerOffsetYDp);
        obj.put("frameInsetPercent", frameInsetPercent);
        if (includeLocalPaths) {
            if (customStickerPath != null) {
                obj.put("customStickerPath", customStickerPath);
            }
            if (customFramePath != null) {
                obj.put("customFramePath", customFramePath);
            }
            if (customDoodlePath != null) {
                obj.put("customDoodlePath", customDoodlePath);
            }
        }
        return obj;
    }

    @NonNull
    public static NexusBubbleStyle fromJson(@Nullable JSONObject obj, boolean allowLocalPaths) {
        NexusBubbleStyle s = new NexusBubbleStyle();
        if (obj == null) {
            return s;
        }
        s.presetId = obj.optString("presetId", PRESET_DEFAULT);
        s.cornerRadiusDp = obj.optInt("cornerRadiusDp", DEFAULT_CORNER_RADIUS_DP);
        s.tailMode = obj.optInt("tailMode", TAIL_CLASSIC);
        s.fillType = obj.optInt("fillType", FILL_THEME_DEFAULT);
        s.fillColor1 = obj.optInt("fillColor1", s.fillColor1);
        s.fillColor2 = obj.optInt("fillColor2", s.fillColor2);
        s.gradientAngle = obj.optInt("gradientAngle", 135);
        s.opacityPercent = obj.optInt("opacityPercent", DEFAULT_OPACITY_PERCENT);
        s.strokeWidthDp = (float) obj.optDouble("strokeWidthDp", 0.0);
        s.strokeColor = obj.optInt("strokeColor", s.strokeColor);
        s.glowEnabled = obj.optBoolean("glowEnabled", false);
        s.glowColor = obj.optInt("glowColor", s.glowColor);
        s.accentStripeEnabled = obj.optBoolean("accentStripeEnabled", false);
        s.accentStripeColor = obj.optInt("accentStripeColor", s.accentStripeColor);
        s.shadowEnabled = obj.optBoolean("shadowEnabled", true);
        s.ornamentType = obj.optInt("ornamentType", ORNAMENT_NONE);
        s.stickerAnchor = obj.optInt("stickerAnchor", ANCHOR_TOP_RIGHT);
        s.stickerSizeDp = obj.optInt("stickerSizeDp", DEFAULT_STICKER_SIZE_DP);
        s.stickerOffsetXDp = obj.optInt("stickerOffsetXDp", 0);
        s.stickerOffsetYDp = obj.optInt("stickerOffsetYDp", 0);
        s.frameInsetPercent = obj.optInt("frameInsetPercent", DEFAULT_FRAME_INSET_PERCENT);
        if (allowLocalPaths) {
            s.customStickerPath = normalizeEmpty(obj.optString("customStickerPath", null));
            s.customFramePath = normalizeEmpty(obj.optString("customFramePath", null));
            s.customDoodlePath = normalizeEmpty(obj.optString("customDoodlePath", null));
        }
        return s.clamp();
    }

    /**
     * Builds one of the built-in artistic presets tailored for outgoing or incoming bubbles.
     */
    @NonNull
    public static NexusBubbleStyle createPreset(@Nullable String presetId, boolean isOut) {
        NexusBubbleStyle s = new NexusBubbleStyle();
        if (presetId == null) {
            presetId = PRESET_DEFAULT;
        }
        s.presetId = presetId;
        switch (presetId) {
            case PRESET_CAPYBARA:
                s.cornerRadiusDp = 18;
                s.tailMode = TAIL_CLASSIC;
                s.fillType = FILL_GRADIENT;
                s.fillColor1 = isOut ? 0xFFF5D7B2 : 0xFFFFF4E6;
                s.fillColor2 = isOut ? 0xFFE3B17E : 0xFFF7E2C6;
                s.gradientAngle = 135;
                s.opacityPercent = 96;
                s.strokeWidthDp = 1.25f;
                s.strokeColor = 0xCC9C6644;
                s.glowEnabled = false;
                s.shadowEnabled = true;
                s.ornamentType = ORNAMENT_CAPYBARA;
                break;

            case PRESET_CAT_EARS:
                s.cornerRadiusDp = 20;
                s.tailMode = TAIL_NONE;
                s.fillType = FILL_GRADIENT;
                s.fillColor1 = isOut ? 0xFFF8BBD0 : 0xFFFCE4EC;
                s.fillColor2 = isOut ? 0xFFD1C4E9 : 0xFFF3E5F5;
                s.gradientAngle = 120;
                s.opacityPercent = 95;
                s.strokeWidthDp = 1.25f;
                s.strokeColor = 0xCCF06292;
                s.glowEnabled = true;
                s.glowColor = 0xFFF48FB1;
                s.shadowEnabled = true;
                s.ornamentType = ORNAMENT_CAT_EARS;
                break;

            case PRESET_WINTER:
                s.cornerRadiusDp = 16;
                s.tailMode = TAIL_CLASSIC;
                s.fillType = FILL_GRADIENT;
                s.fillColor1 = isOut ? 0xFF1D4E89 : 0xFF2B5876;
                s.fillColor2 = isOut ? 0xFF00B2CA : 0xFF4E4376;
                s.gradientAngle = 160;
                s.opacityPercent = 94;
                s.strokeWidthDp = 1.2f;
                s.strokeColor = 0xCCE0F7FA;
                s.glowEnabled = true;
                s.glowColor = 0xFF80DEEA;
                s.shadowEnabled = true;
                s.ornamentType = ORNAMENT_WINTER_ICICLES;
                break;

            case PRESET_SAKURA:
                s.cornerRadiusDp = 19;
                s.tailMode = TAIL_CLASSIC;
                s.fillType = FILL_GRADIENT;
                s.fillColor1 = isOut ? 0xFFFFB7C5 : 0xFFFFE4EC;
                s.fillColor2 = isOut ? 0xFFFF8FAB : 0xFFFFD6E0;
                s.gradientAngle = 145;
                s.opacityPercent = 95;
                s.strokeWidthDp = 1.1f;
                s.strokeColor = 0xDDFB6F92;
                s.glowEnabled = true;
                s.glowColor = 0xFFFFB3C6;
                s.shadowEnabled = true;
                s.ornamentType = ORNAMENT_SAKURA;
                break;

            case PRESET_PIXEL_RPG:
                s.cornerRadiusDp = 2;
                s.tailMode = TAIL_NONE;
                s.fillType = FILL_SOLID;
                s.fillColor1 = isOut ? 0xFF1E293B : 0xFF0F172A;
                s.fillColor2 = s.fillColor1;
                s.opacityPercent = 96;
                s.strokeWidthDp = 2.0f;
                s.strokeColor = 0xFFE2E8F0;
                s.glowEnabled = false;
                s.accentStripeEnabled = true;
                s.accentStripeColor = isOut ? 0xFFF59E0B : 0xFF38BDF8;
                s.shadowEnabled = true;
                s.ornamentType = ORNAMENT_PIXEL_RPG;
                break;

            case PRESET_CYBER_HUD:
                s.cornerRadiusDp = 10;
                s.tailMode = TAIL_CUT_CORNERS;
                s.fillType = FILL_GRADIENT;
                s.fillColor1 = isOut ? 0xFF0B1026 : 0xFF131129;
                s.fillColor2 = isOut ? 0xFF1E1B4B : 0xFF1F1638;
                s.gradientAngle = 135;
                s.opacityPercent = 92;
                s.strokeWidthDp = 1.5f;
                s.strokeColor = isOut ? 0xFF00F5D4 : 0xFFFF2A85;
                s.glowEnabled = true;
                s.glowColor = isOut ? 0xFF00F5D4 : 0xFFFF2A85;
                s.accentStripeEnabled = true;
                s.accentStripeColor = isOut ? 0xFF00F5D4 : 0xFFFF2A85;
                s.shadowEnabled = true;
                s.ornamentType = ORNAMENT_CYBER_HUD;
                break;

            case PRESET_GLASS:
                s.cornerRadiusDp = 20;
                s.tailMode = TAIL_CAPSULE;
                s.fillType = FILL_TRANSPARENT_GLASS;
                s.fillColor1 = isOut ? 0xFF60A5FA : 0xFFE2E8F0;
                s.fillColor2 = isOut ? 0xFFA78BFA : 0xFFFFFFFF;
                s.gradientAngle = 135;
                s.opacityPercent = 52;
                s.strokeWidthDp = 1.1f;
                s.strokeColor = 0x99FFFFFF;
                s.glowEnabled = false;
                s.shadowEnabled = true;
                s.ornamentType = ORNAMENT_NONE;
                break;

            case PRESET_DEFAULT:
            default:
                s.presetId = PRESET_DEFAULT;
                s.cornerRadiusDp = DEFAULT_CORNER_RADIUS_DP;
                s.tailMode = TAIL_CLASSIC;
                s.fillType = FILL_THEME_DEFAULT;
                s.opacityPercent = DEFAULT_OPACITY_PERCENT;
                s.strokeWidthDp = 0f;
                s.glowEnabled = false;
                s.accentStripeEnabled = false;
                s.shadowEnabled = true;
                s.ornamentType = ORNAMENT_NONE;
                break;
        }
        return s.clamp();
    }

    private static int clampInt(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    @Nullable
    private static String normalizeEmpty(@Nullable String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
