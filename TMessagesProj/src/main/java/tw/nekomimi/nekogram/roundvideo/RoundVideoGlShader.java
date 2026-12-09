package tw.nekomimi.nekogram.roundvideo;

import androidx.annotation.NonNull;

/**
 * Generates single-pass OpenGL ES 2.0 (GLSL ES 1.00) fragment shaders for round-video capture
 * and preview. Strictly uses only {@code GL_OES_EGL_image_external} so it compiles on all
 * Android GPUs (Adreno, Mali, PowerVR, Xclipse, Immortalis, Tensor).
 *
 * <p>Processing stages in full mode (5 texture fetches):</p>
 * <ol>
 *   <li>Rec.709 color-difference split ({@code Y, Cr = R - Y, Cb = B - Y}) with exact inverse.</li>
 *   <li>Separate edge-preserving bilateral filtering: strong chroma smoothing (kills purple/green
 *       shadow blotches without bleeding across color/luma boundaries) and shadow-weighted luma
 *       smoothing (cleans dark grain while keeping lit eyes, skin texture and hair sharp).</li>
 *   <li>Noise-gated micro-contrast ({@code ~0.10}) restricted to well-lit midtones.</li>
 *   <li>Strictly monotonic filmic tone curve (subtle shadow de-haze without crushing blacks plus
 *       soft highlight roll-off above {@code 0.82}) and skin-tone-safe vibrance ({@code +0.12} on
 *       muted background hues, damped to 25% on human skin tones across all complexions).</li>
 * </ol>
 *
 * <p>In lightweight mode (for low-end devices), texture bandwidth drops to 3 fetches using a
 * fast rational bilateral chroma filter (no {@code exp()}) plus the same natural tone/color
 * curve so preview and output keep a consistent aesthetic without hurting FPS.</p>
 */
public final class RoundVideoGlShader {

    public static final String UNIFORM_TEXEL_SIZE = "uTexelSize";
    public static final String UNIFORM_ENHANCE_STRENGTH = "uEnhanceStrength";

    /** Default shader blend strength in {@code [0, 1]} (kept configurable for future UI slider). */
    public static final float DEFAULT_ENHANCE_STRENGTH = 1.0f;
    public static final float MIN_TEXEL_STEP_SCALE = 1.0f;
    public static final float MAX_TEXEL_STEP_SCALE = 2.5f;

    private static final String HEADER =
            "#extension GL_OES_EGL_image_external : require\n"
            + "#ifdef GL_FRAGMENT_PRECISION_HIGH\n"
            + "precision highp float;\n"
            + "#else\n"
            + "precision mediump float;\n"
            + "#endif\n";

    private static final String COMMON_COLOR_HELPERS =
            "const vec3 PRO_LUMA_709 = vec3(0.2126, 0.7152, 0.0722);\n"
            + "vec3 proYcbcrToRgb(float y, float cr, float cb) {\n"
            + "    return vec3(\n"
            + "        y + cr,\n"
            + "        y - 0.297260 * cr - 0.100951 * cb,\n"
            + "        y + cb\n"
            + "    );\n"
            + "}\n"
            + "float proFilmicTone(float y) {\n"
            + "    float shadowDehaze = -0.014 * smoothstep(0.0, 0.08, y) * (1.0 - smoothstep(0.08, 0.38, y));\n"
            + "    float midLift = 0.008 * smoothstep(0.35, 0.62, y) * (1.0 - smoothstep(0.62, 0.86, y));\n"
            + "    float hiT = smoothstep(0.82, 1.0, y);\n"
            + "    float hiRolloff = -0.022 * hiT * (1.0 - 0.65 * hiT);\n"
            + "    return clamp(y + shadowDehaze + midLift + hiRolloff, 0.0, 1.0);\n"
            + "}\n"
            + "vec3 proApplyColorGrade(float yClean, float cr, float cb) {\n"
            + "    float yToned = proFilmicTone(yClean);\n"
            + "    vec3 baseRgb = clamp(proYcbcrToRgb(yClean, cr, cb), vec3(0.0), vec3(1.0));\n"
            + "    float maxC = max(baseRgb.r, max(baseRgb.g, baseRgb.b));\n"
            + "    float minC = min(baseRgb.r, min(baseRgb.g, baseRgb.b));\n"
            + "    float sat = maxC > 0.001 ? ((maxC - minC) / maxC) : 0.0;\n"
            + "    float skinCr = smoothstep(0.02, 0.06, cr) * (1.0 - smoothstep(0.24, 0.36, cr));\n"
            + "    float skinCb = smoothstep(-0.26, -0.16, cb) * (1.0 - smoothstep(-0.02, 0.03, cb));\n"
            + "    float skinProtect = mix(1.0, 0.25, skinCr * skinCb);\n"
            + "    float shadowSatGuard = smoothstep(0.04, 0.22, yClean);\n"
            + "    float hiDesat = 1.0 - 0.18 * smoothstep(0.88, 1.0, yClean);\n"
            + "    float vibrance = 0.12 * (1.0 - sat * 0.85) * skinProtect * shadowSatGuard;\n"
            + "    float chromaScale = (1.0 + vibrance) * hiDesat;\n"
            + "    return clamp(proYcbcrToRgb(yToned, cr * chromaScale, cb * chromaScale), vec3(0.0), vec3(1.0));\n"
            + "}\n";

    private static final String FULL_ENHANCE_FUNCTION =
            "vec3 proEnhanceCamera(vec2 uv) {\n"
            + "    vec3 c0 = texture2D(sTexture, uv).rgb;\n"
            + "    if (uEnhanceStrength <= 0.001) {\n"
            + "        return c0;\n"
            + "    }\n"
            + "    vec2 dx = vec2(uTexelSize.x, 0.0);\n"
            + "    vec2 dy = vec2(0.0, uTexelSize.y);\n"
            + "    vec3 cL = texture2D(sTexture, clamp(uv - dx, vec2(0.0), vec2(1.0))).rgb;\n"
            + "    vec3 cR = texture2D(sTexture, clamp(uv + dx, vec2(0.0), vec2(1.0))).rgb;\n"
            + "    vec3 cU = texture2D(sTexture, clamp(uv - dy, vec2(0.0), vec2(1.0))).rgb;\n"
            + "    vec3 cD = texture2D(sTexture, clamp(uv + dy, vec2(0.0), vec2(1.0))).rgb;\n"
            + "    float y0 = dot(c0, PRO_LUMA_709);\n"
            + "    vec4 yN = vec4(\n"
            + "        dot(cL, PRO_LUMA_709),\n"
            + "        dot(cR, PRO_LUMA_709),\n"
            + "        dot(cU, PRO_LUMA_709),\n"
            + "        dot(cD, PRO_LUMA_709)\n"
            + "    );\n"
            + "    float cr0 = c0.r - y0;\n"
            + "    float cb0 = c0.b - y0;\n"
            + "    vec4 crN = vec4(cL.r, cR.r, cU.r, cD.r) - yN;\n"
            + "    vec4 cbN = vec4(cL.b, cR.b, cU.b, cD.b) - yN;\n"
            + "    float shadowWeight = 1.0 - smoothstep(0.08, 0.55, y0);\n"
            + "    vec4 dY = yN - vec4(y0);\n"
            + "    vec4 dY2 = dY * dY;\n"
            + "    vec4 dCr = crN - vec4(cr0);\n"
            + "    vec4 dCb = cbN - vec4(cb0);\n"
            + "    vec4 dC2 = dCr * dCr + dCb * dCb;\n"
            + "    float sigmaY = mix(0.022, 0.055, shadowWeight);\n"
            + "    float inv2SigmaY2 = 0.5 / (sigmaY * sigmaY);\n"
            + "    vec4 wY = exp(max(-dY2 * inv2SigmaY2, vec4(-20.0)));\n"
            + "    float yFilt = (y0 + dot(wY, yN)) / (1.0 + dot(wY, vec4(1.0)));\n"
            + "    float yDenoised = mix(y0, yFilt, 0.08 + 0.44 * shadowWeight);\n"
            + "    float sigmaCY = mix(0.055, 0.100, shadowWeight);\n"
            + "    float sigmaCC = mix(0.055, 0.110, shadowWeight);\n"
            + "    vec4 wCExp = -dY2 * (0.5 / (sigmaCY * sigmaCY)) - dC2 * (0.5 / (sigmaCC * sigmaCC));\n"
            + "    vec4 wC = exp(max(wCExp, vec4(-20.0)));\n"
            + "    float wCSum = 1.0 + dot(wC, vec4(1.0));\n"
            + "    float chromaBlend = 0.45 + 0.40 * shadowWeight;\n"
            + "    float crFilt = mix(cr0, (cr0 + dot(wC, crN)) / wCSum, chromaBlend);\n"
            + "    float cbFilt = mix(cb0, (cb0 + dot(wC, cbN)) / wCSum, chromaBlend);\n"
            + "    float yAvg = dot(yN, vec4(0.25));\n"
            + "    float rawDetail = y0 - yAvg;\n"
            + "    float detailGate = smoothstep(0.012, 0.045, abs(rawDetail));\n"
            + "    float brightMask = (1.0 - shadowWeight) * (1.0 - smoothstep(0.80, 0.96, y0));\n"
            + "    float yClean = clamp(yDenoised + clamp(rawDetail, -0.08, 0.08) * (0.10 * brightMask * detailGate), 0.0, 1.0);\n"
            + "    vec3 enhanced = proApplyColorGrade(yClean, crFilt, cbFilt);\n"
            + "    return mix(c0, enhanced, clamp(uEnhanceStrength, 0.0, 1.0));\n"
            + "}\n";

    private static final String LIGHTWEIGHT_ENHANCE_FUNCTION =
            "vec3 proEnhanceCamera(vec2 uv) {\n"
            + "    vec3 c0 = texture2D(sTexture, uv).rgb;\n"
            + "    if (uEnhanceStrength <= 0.001) {\n"
            + "        return c0;\n"
            + "    }\n"
            + "    vec3 cA = texture2D(sTexture, clamp(uv - uTexelSize, vec2(0.0), vec2(1.0))).rgb;\n"
            + "    vec3 cB = texture2D(sTexture, clamp(uv + uTexelSize, vec2(0.0), vec2(1.0))).rgb;\n"
            + "    float y0 = dot(c0, PRO_LUMA_709);\n"
            + "    float yA = dot(cA, PRO_LUMA_709);\n"
            + "    float yB = dot(cB, PRO_LUMA_709);\n"
            + "    float cr0 = c0.r - y0;\n"
            + "    float cb0 = c0.b - y0;\n"
            + "    float crA = cA.r - yA;\n"
            + "    float cbA = cA.b - yA;\n"
            + "    float crB = cB.r - yB;\n"
            + "    float cbB = cB.b - yB;\n"
            + "    float shadowWeight = 1.0 - smoothstep(0.08, 0.55, y0);\n"
            + "    float dYA = yA - y0;\n"
            + "    float dYB = yB - y0;\n"
            + "    float dCrA = crA - cr0;\n"
            + "    float dCbA = cbA - cb0;\n"
            + "    float dCrB = crB - cr0;\n"
            + "    float dCbB = cbB - cb0;\n"
            + "    float wA = 1.0 / (1.0 + (dYA * dYA + dCrA * dCrA + dCbA * dCbA) * 140.0);\n"
            + "    float wB = 1.0 / (1.0 + (dYB * dYB + dCrB * dCrB + dCbB * dCbB) * 140.0);\n"
            + "    float wSum = 1.0 + wA + wB;\n"
            + "    float chromaBlend = 0.35 + 0.35 * shadowWeight;\n"
            + "    float crFilt = mix(cr0, (cr0 + wA * crA + wB * crB) / wSum, chromaBlend);\n"
            + "    float cbFilt = mix(cb0, (cb0 + wA * cbA + wB * cbB) / wSum, chromaBlend);\n"
            + "    vec3 enhanced = proApplyColorGrade(y0, crFilt, cbFilt);\n"
            + "    return mix(c0, enhanced, clamp(uEnhanceStrength, 0.0, 1.0));\n"
            + "}\n";

    private RoundVideoGlShader() {
    }

    /**
     * Fragment shader for direct {@code samplerExternalOES} draws (V2 preview, V2 switch frame
     * capture, V2 non-composed output, and legacy {@code InstantCameraView} screen preview).
     */
    @NonNull
    public static String createExternalCameraFragmentShader(boolean lightweight) {
        return HEADER
                + "varying vec2 vTextureCoord;\n"
                + "uniform samplerExternalOES sTexture;\n"
                + "uniform vec2 " + UNIFORM_TEXEL_SIZE + ";\n"
                + "uniform float " + UNIFORM_ENHANCE_STRENGTH + ";\n"
                + COMMON_COLOR_HELPERS
                + (lightweight ? LIGHTWEIGHT_ENHANCE_FUNCTION : FULL_ENHANCE_FUNCTION)
                + "void main() {\n"
                + "    gl_FragColor = vec4(proEnhanceCamera(vTextureCoord), 1.0);\n"
                + "}\n";
    }

    /**
     * Fragment shader for V2 composed round-video recording ({@code RoundVideoOverlayRenderer}'s
     * {@code MixProgram}), matching the enhanced preview inside the circular mask while keeping
     * the blurred background and alpha mask intact.
     */
    @NonNull
    public static String createExternalMixFragmentShader(boolean lightweight) {
        return HEADER
                + "varying vec2 vTextureCoord;\n"
                + "varying vec2 vScreenTextureCoord;\n"
                + "uniform samplerExternalOES sTexture;\n"
                + "uniform sampler2D bTexture;\n"
                + "uniform sampler2D mTexture;\n"
                + "uniform vec2 " + UNIFORM_TEXEL_SIZE + ";\n"
                + "uniform float " + UNIFORM_ENHANCE_STRENGTH + ";\n"
                + COMMON_COLOR_HELPERS
                + (lightweight ? LIGHTWEIGHT_ENHANCE_FUNCTION : FULL_ENHANCE_FUNCTION)
                + "void main() {\n"
                + "    vec3 sharp = proEnhanceCamera(vTextureCoord);\n"
                + "    vec3 blurred = texture2D(bTexture, vScreenTextureCoord).rgb * 0.25;\n"
                + "    float mask = texture2D(mTexture, vScreenTextureCoord).a;\n"
                + "    gl_FragColor = vec4(mix(blurred, sharp, mask), 1.0);\n"
                + "}\n";
    }

    /**
     * Fragment shader for the legacy {@code InstantCameraView.VideoRecorder} path, preserving
     * premultiplied {@code alpha} crossfades on camera switch and optional circular white border.
     */
    @NonNull
    public static String createLegacyRecorderFragmentShader(
            boolean circularWhiteMask,
            boolean lightweight
    ) {
        StringBuilder shader = new StringBuilder(2048);
        shader.append(HEADER)
                .append("varying vec2 vTextureCoord;\n")
                .append("uniform float alpha;\n")
                .append("uniform vec2 preview;\n")
                .append("uniform vec2 resolution;\n")
                .append("uniform samplerExternalOES sTexture;\n")
                .append("uniform vec2 ").append(UNIFORM_TEXEL_SIZE).append(";\n")
                .append("uniform float ").append(UNIFORM_ENHANCE_STRENGTH).append(";\n")
                .append(COMMON_COLOR_HELPERS)
                .append(lightweight ? LIGHTWEIGHT_ENHANCE_FUNCTION : FULL_ENHANCE_FUNCTION)
                .append("void main() {\n");
        if (circularWhiteMask) {
            shader.append("    vec2 coord = resolution * 0.5;\n")
                    .append("    float radius = 0.51 * resolution.x;\n")
                    .append("    float d = length(coord - gl_FragCoord.xy) - radius;\n")
                    .append("    float t = clamp(d, 0.0, 1.0);\n")
                    .append("    vec3 color = mix(proEnhanceCamera(vTextureCoord), vec3(1.0, 1.0, 1.0), t);\n")
                    .append("    gl_FragColor = vec4(color * alpha, alpha);\n");
        } else {
            shader.append("    vec3 color = proEnhanceCamera(vTextureCoord);\n")
                    .append("    gl_FragColor = vec4(color * alpha, alpha);\n");
        }
        shader.append("}\n");
        return shader.toString();
    }

    /** Returns {@code 1.0f / dimension} when positive, or {@code 0.0f} to prevent NaN/Inf UVs. */
    public static float safeTexelStep(int dimension) {
        return dimension > 0 ? (1.0f / dimension) : 0.0f;
    }

    /**
     * Scales the neighbor sampling step proportionally to {@code inputDimension / outputDimension}
     * clamped to {@code [1.0, 2.5]} texels so denoise/micro-contrast remain effective when
     * downscaling 720p/1080p camera frames to 480p/640p round videos.
     */
    public static float scaledTexelStep(int inputDimension, int outputDimension) {
        if (inputDimension <= 0) {
            return 0.0f;
        }
        if (outputDimension <= 0) {
            return 1.0f / inputDimension;
        }
        float ratio = (float) inputDimension / (float) outputDimension;
        float scale = Math.max(MIN_TEXEL_STEP_SCALE, Math.min(MAX_TEXEL_STEP_SCALE, ratio));
        return scale / inputDimension;
    }

    /** Clamps shader enhancement strength to {@code [0.0, 1.0]}. */
    public static float clampStrength(float strength) {
        if (Float.isNaN(strength) || strength <= 0.0f) {
            return 0.0f;
        }
        return Math.min(1.0f, strength);
    }
}
