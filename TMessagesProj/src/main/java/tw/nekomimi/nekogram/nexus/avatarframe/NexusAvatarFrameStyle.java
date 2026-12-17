package tw.nekomimi.nekogram.nexus.avatarframe;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Immutable style configuration for Nexus Avatar Frame Studio.
 * Covers built-in vector presets, color/ring/glow parameters, custom PNG/WebP overlays,
 * and finger-drawn doodle layers.
 */
public final class NexusAvatarFrameStyle {

    public static final String PRESET_NONE = "NONE";
    public static final String PRESET_NEON_RING = "NEON_RING";
    public static final String PRESET_WINTER_FROST = "WINTER_FROST";
    public static final String PRESET_CAT_EARS = "CAT_EARS";
    public static final String PRESET_CAPYBARA_CROWN = "CAPYBARA_CROWN";
    public static final String PRESET_SAKURA_WREATH = "SAKURA_WREATH";
    public static final String PRESET_CYBER_ORBIT = "CYBER_ORBIT";
    public static final String PRESET_LIQUID_GLASS = "LIQUID_GLASS";
    public static final String PRESET_CUSTOM = "CUSTOM";

    public static final List<String> ALL_PRESETS = Collections.unmodifiableList(Arrays.asList(
            PRESET_NONE,
            PRESET_NEON_RING,
            PRESET_WINTER_FROST,
            PRESET_CAT_EARS,
            PRESET_CAPYBARA_CROWN,
            PRESET_SAKURA_WREATH,
            PRESET_CYBER_ORBIT,
            PRESET_LIQUID_GLASS,
            PRESET_CUSTOM
    ));

    public static final float MIN_STROKE_DP = 1.0f;
    public static final float MAX_STROKE_DP = 5.0f;
    public static final float DEFAULT_STROKE_DP = 2.6f;

    public static final float MIN_GLOW = 0.0f;
    public static final float MAX_GLOW = 1.0f;
    public static final float DEFAULT_GLOW = 0.65f;

    public static final float MIN_ANGLE = 0.0f;
    public static final float MAX_ANGLE = 360.0f;
    public static final float DEFAULT_ANGLE = 45.0f;

    public static final float MIN_ALPHA = 0.1f;
    public static final float MAX_ALPHA = 1.0f;
    public static final float DEFAULT_ALPHA = 1.0f;

    public static final float MIN_IMAGE_SCALE = 0.85f;
    public static final float MAX_IMAGE_SCALE = 1.35f;
    public static final float DEFAULT_IMAGE_SCALE = 1.08f;

    public static final float MIN_IMAGE_ROTATION = -180.0f;
    public static final float MAX_IMAGE_ROTATION = 180.0f;
    public static final float DEFAULT_IMAGE_ROTATION = 0.0f;

    public static final float MIN_IMAGE_ALPHA = 0.0f;
    public static final float MAX_IMAGE_ALPHA = 1.0f;
    public static final float DEFAULT_IMAGE_ALPHA = 1.0f;

    public static final int DEFAULT_PRIMARY_COLOR = 0xFF00E5FF;
    public static final int DEFAULT_SECONDARY_COLOR = 0xFF7C4DFF;

    public static final int MAX_NAME_LENGTH = 48;

    @NonNull
    public final String id;
    @NonNull
    public final String name;
    @NonNull
    public final String presetId;
    public final int primaryColor;
    public final int secondaryColor;
    public final float strokeWidthDp;
    public final float glowIntensity;
    public final float gradientAngle;
    public final float alpha;
    @Nullable
    public final String customFrameImagePath;
    public final float imageScale;
    public final float imageRotation;
    public final float imageAlpha;
    @Nullable
    public final String customDoodlePath;

    private NexusAvatarFrameStyle(Builder b) {
        this.id = sanitizeString(b.id, 64);
        this.name = sanitizeString(b.name, MAX_NAME_LENGTH);
        this.presetId = normalizePresetId(b.presetId);
        this.primaryColor = b.primaryColor;
        this.secondaryColor = b.secondaryColor;
        this.strokeWidthDp = clamp(b.strokeWidthDp, MIN_STROKE_DP, MAX_STROKE_DP, DEFAULT_STROKE_DP);
        this.glowIntensity = clamp(b.glowIntensity, MIN_GLOW, MAX_GLOW, DEFAULT_GLOW);
        this.gradientAngle = normalizeAngle(b.gradientAngle);
        this.alpha = clamp(b.alpha, MIN_ALPHA, MAX_ALPHA, DEFAULT_ALPHA);
        this.customFrameImagePath = normalizePath(b.customFrameImagePath);
        this.imageScale = clamp(b.imageScale, MIN_IMAGE_SCALE, MAX_IMAGE_SCALE, DEFAULT_IMAGE_SCALE);
        this.imageRotation = clamp(b.imageRotation, MIN_IMAGE_ROTATION, MAX_IMAGE_ROTATION, DEFAULT_IMAGE_ROTATION);
        this.imageAlpha = clamp(b.imageAlpha, MIN_IMAGE_ALPHA, MAX_IMAGE_ALPHA, DEFAULT_IMAGE_ALPHA);
        this.customDoodlePath = normalizePath(b.customDoodlePath);
    }

    @NonNull
    public static NexusAvatarFrameStyle createDefault() {
        return forPreset(PRESET_NONE);
    }

    @NonNull
    public static NexusAvatarFrameStyle forPreset(@Nullable String presetId) {
        String normalized = normalizePresetId(presetId);
        Builder b = new Builder().setPresetId(normalized);
        switch (normalized) {
            case PRESET_NEON_RING:
                return b.setPrimaryColor(0xFF00E5FF)
                        .setSecondaryColor(0xFF9C27FF)
                        .setStrokeWidthDp(2.8f)
                        .setGlowIntensity(0.8f)
                        .setGradientAngle(45f)
                        .build();
            case PRESET_WINTER_FROST:
                return b.setPrimaryColor(0xFF7BE8FF)
                        .setSecondaryColor(0xFFE8FAFF)
                        .setStrokeWidthDp(2.6f)
                        .setGlowIntensity(0.75f)
                        .setGradientAngle(120f)
                        .build();
            case PRESET_CAT_EARS:
                return b.setPrimaryColor(0xFFFF80AB)
                        .setSecondaryColor(0xFFFFD1DC)
                        .setStrokeWidthDp(2.5f)
                        .setGlowIntensity(0.5f)
                        .setGradientAngle(90f)
                        .build();
            case PRESET_CAPYBARA_CROWN:
                return b.setPrimaryColor(0xFFFFA726)
                        .setSecondaryColor(0xFFFFE082)
                        .setStrokeWidthDp(2.7f)
                        .setGlowIntensity(0.55f)
                        .setGradientAngle(60f)
                        .build();
            case PRESET_SAKURA_WREATH:
                return b.setPrimaryColor(0xFFFF9EBB)
                        .setSecondaryColor(0xFFFFE4EC)
                        .setStrokeWidthDp(2.4f)
                        .setGlowIntensity(0.55f)
                        .setGradientAngle(30f)
                        .build();
            case PRESET_CYBER_ORBIT:
                return b.setPrimaryColor(0xFF00F5D4)
                        .setSecondaryColor(0xFF5B6CFF)
                        .setStrokeWidthDp(2.4f)
                        .setGlowIntensity(0.75f)
                        .setGradientAngle(25f)
                        .build();
            case PRESET_LIQUID_GLASS:
                return b.setPrimaryColor(0xFFFFFFFF)
                        .setSecondaryColor(0xFFB3E5FC)
                        .setStrokeWidthDp(2.8f)
                        .setGlowIntensity(0.45f)
                        .setGradientAngle(135f)
                        .build();
            case PRESET_CUSTOM:
                return b.setPrimaryColor(0xFF00E5FF)
                        .setSecondaryColor(0xFF7C4DFF)
                        .setStrokeWidthDp(2.0f)
                        .setGlowIntensity(0.0f)
                        .setGradientAngle(45f)
                        .build();
            case PRESET_NONE:
            default:
                return b.setPresetId(PRESET_NONE)
                        .setPrimaryColor(DEFAULT_PRIMARY_COLOR)
                        .setSecondaryColor(DEFAULT_SECONDARY_COLOR)
                        .setStrokeWidthDp(DEFAULT_STROKE_DP)
                        .setGlowIntensity(DEFAULT_GLOW)
                        .setGradientAngle(DEFAULT_ANGLE)
                        .build();
        }
    }

    public boolean hasCustomImage() {
        return customFrameImagePath != null && !customFrameImagePath.isEmpty();
    }

    public boolean hasCustomDoodle() {
        return customDoodlePath != null && !customDoodlePath.isEmpty();
    }

    public boolean hasVisibleContent() {
        if (!PRESET_NONE.equals(presetId) && !PRESET_CUSTOM.equals(presetId)) {
            return true;
        }
        if (hasCustomImage() && imageAlpha > 0.01f) {
            return true;
        }
        if (hasCustomDoodle()) {
            return true;
        }
        return PRESET_CUSTOM.equals(presetId) && glowIntensity > 0.01f;
    }

    @NonNull
    public Builder toBuilder() {
        return new Builder(this);
    }

    @NonNull
    public JSONObject toJson(boolean includeLocalPaths) {
        JSONObject obj = new JSONObject();
        try {
            obj.put("id", id);
            obj.put("name", name);
            obj.put("presetId", presetId);
            obj.put("primaryColor", primaryColor);
            obj.put("secondaryColor", secondaryColor);
            obj.put("strokeWidthDp", (double) strokeWidthDp);
            obj.put("glowIntensity", (double) glowIntensity);
            obj.put("gradientAngle", (double) gradientAngle);
            obj.put("alpha", (double) alpha);
            obj.put("imageScale", (double) imageScale);
            obj.put("imageRotation", (double) imageRotation);
            obj.put("imageAlpha", (double) imageAlpha);
            if (includeLocalPaths) {
                if (customFrameImagePath != null) {
                    obj.put("customFrameImagePath", customFrameImagePath);
                }
                if (customDoodlePath != null) {
                    obj.put("customDoodlePath", customDoodlePath);
                }
            }
        } catch (JSONException ignored) {
        }
        return obj;
    }

    @NonNull
    public static NexusAvatarFrameStyle fromJson(@Nullable JSONObject obj, boolean allowLocalPaths) {
        if (obj == null) {
            return createDefault();
        }
        Builder b = new Builder();
        b.setId(obj.optString("id", ""));
        b.setName(obj.optString("name", ""));
        b.setPresetId(obj.optString("presetId", PRESET_NONE));
        b.setPrimaryColor(obj.optInt("primaryColor", DEFAULT_PRIMARY_COLOR));
        b.setSecondaryColor(obj.optInt("secondaryColor", DEFAULT_SECONDARY_COLOR));
        b.setStrokeWidthDp((float) obj.optDouble("strokeWidthDp", DEFAULT_STROKE_DP));
        b.setGlowIntensity((float) obj.optDouble("glowIntensity", DEFAULT_GLOW));
        b.setGradientAngle((float) obj.optDouble("gradientAngle", DEFAULT_ANGLE));
        b.setAlpha((float) obj.optDouble("alpha", DEFAULT_ALPHA));
        b.setImageScale((float) obj.optDouble("imageScale", DEFAULT_IMAGE_SCALE));
        b.setImageRotation((float) obj.optDouble("imageRotation", DEFAULT_IMAGE_ROTATION));
        b.setImageAlpha((float) obj.optDouble("imageAlpha", DEFAULT_IMAGE_ALPHA));
        if (allowLocalPaths) {
            b.setCustomFrameImagePath(obj.optString("customFrameImagePath", null));
            b.setCustomDoodlePath(obj.optString("customDoodlePath", null));
        }
        return b.build();
    }

    public static boolean isValidPresetId(@Nullable String presetId) {
        return presetId != null && ALL_PRESETS.contains(presetId);
    }

    @NonNull
    public static String normalizePresetId(@Nullable String presetId) {
        if (presetId != null && ALL_PRESETS.contains(presetId)) {
            return presetId;
        }
        return PRESET_NONE;
    }

    public static float clamp(float value, float min, float max, float fallback) {
        if (Float.isNaN(value) || Float.isInfinite(value)) {
            return fallback;
        }
        return Math.max(min, Math.min(max, value));
    }

    private static float normalizeAngle(float angle) {
        if (Float.isNaN(angle) || Float.isInfinite(angle)) {
            return DEFAULT_ANGLE;
        }
        float mod = angle % 360f;
        if (mod < 0f) {
            mod += 360f;
        }
        return mod;
    }

    @NonNull
    private static String sanitizeString(@Nullable String s, int maxLen) {
        if (s == null) {
            return "";
        }
        String trimmed = s.trim();
        if (trimmed.length() > maxLen) {
            return trimmed.substring(0, maxLen);
        }
        return trimmed;
    }

    @Nullable
    private static String normalizePath(@Nullable String path) {
        if (path == null) {
            return null;
        }
        String trimmed = path.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof NexusAvatarFrameStyle)) return false;
        NexusAvatarFrameStyle that = (NexusAvatarFrameStyle) o;
        return primaryColor == that.primaryColor
                && secondaryColor == that.secondaryColor
                && Float.compare(that.strokeWidthDp, strokeWidthDp) == 0
                && Float.compare(that.glowIntensity, glowIntensity) == 0
                && Float.compare(that.gradientAngle, gradientAngle) == 0
                && Float.compare(that.alpha, alpha) == 0
                && Float.compare(that.imageScale, imageScale) == 0
                && Float.compare(that.imageRotation, imageRotation) == 0
                && Float.compare(that.imageAlpha, imageAlpha) == 0
                && id.equals(that.id)
                && name.equals(that.name)
                && presetId.equals(that.presetId)
                && Objects.equals(customFrameImagePath, that.customFrameImagePath)
                && Objects.equals(customDoodlePath, that.customDoodlePath);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, name, presetId, primaryColor, secondaryColor, strokeWidthDp,
                glowIntensity, gradientAngle, alpha, customFrameImagePath, imageScale,
                imageRotation, imageAlpha, customDoodlePath);
    }

    public static final class Builder {
        private String id = "";
        private String name = "";
        private String presetId = PRESET_NONE;
        private int primaryColor = DEFAULT_PRIMARY_COLOR;
        private int secondaryColor = DEFAULT_SECONDARY_COLOR;
        private float strokeWidthDp = DEFAULT_STROKE_DP;
        private float glowIntensity = DEFAULT_GLOW;
        private float gradientAngle = DEFAULT_ANGLE;
        private float alpha = DEFAULT_ALPHA;
        @Nullable
        private String customFrameImagePath;
        private float imageScale = DEFAULT_IMAGE_SCALE;
        private float imageRotation = DEFAULT_IMAGE_ROTATION;
        private float imageAlpha = DEFAULT_IMAGE_ALPHA;
        @Nullable
        private String customDoodlePath;

        public Builder() {
        }

        public Builder(@NonNull NexusAvatarFrameStyle src) {
            this.id = src.id;
            this.name = src.name;
            this.presetId = src.presetId;
            this.primaryColor = src.primaryColor;
            this.secondaryColor = src.secondaryColor;
            this.strokeWidthDp = src.strokeWidthDp;
            this.glowIntensity = src.glowIntensity;
            this.gradientAngle = src.gradientAngle;
            this.alpha = src.alpha;
            this.customFrameImagePath = src.customFrameImagePath;
            this.imageScale = src.imageScale;
            this.imageRotation = src.imageRotation;
            this.imageAlpha = src.imageAlpha;
            this.customDoodlePath = src.customDoodlePath;
        }

        public Builder setId(@Nullable String id) {
            this.id = id != null ? id : "";
            return this;
        }

        public Builder setName(@Nullable String name) {
            this.name = name != null ? name : "";
            return this;
        }

        public Builder setPresetId(@Nullable String presetId) {
            this.presetId = presetId != null ? presetId : PRESET_NONE;
            return this;
        }

        public Builder setPrimaryColor(int primaryColor) {
            this.primaryColor = primaryColor;
            return this;
        }

        public Builder setSecondaryColor(int secondaryColor) {
            this.secondaryColor = secondaryColor;
            return this;
        }

        public Builder setStrokeWidthDp(float strokeWidthDp) {
            this.strokeWidthDp = strokeWidthDp;
            return this;
        }

        public Builder setGlowIntensity(float glowIntensity) {
            this.glowIntensity = glowIntensity;
            return this;
        }

        public Builder setGradientAngle(float gradientAngle) {
            this.gradientAngle = gradientAngle;
            return this;
        }

        public Builder setAlpha(float alpha) {
            this.alpha = alpha;
            return this;
        }

        public Builder setCustomFrameImagePath(@Nullable String customFrameImagePath) {
            this.customFrameImagePath = customFrameImagePath;
            return this;
        }

        public Builder setImageScale(float imageScale) {
            this.imageScale = imageScale;
            return this;
        }

        public Builder setImageRotation(float imageRotation) {
            this.imageRotation = imageRotation;
            return this;
        }

        public Builder setImageAlpha(float imageAlpha) {
            this.imageAlpha = imageAlpha;
            return this;
        }

        public Builder setCustomDoodlePath(@Nullable String customDoodlePath) {
            this.customDoodlePath = customDoodlePath;
            return this;
        }

        @NonNull
        public NexusAvatarFrameStyle build() {
            return new NexusAvatarFrameStyle(this);
        }
    }
}
