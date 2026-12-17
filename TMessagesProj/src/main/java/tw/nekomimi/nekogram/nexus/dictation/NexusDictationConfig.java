package tw.nekomimi.nekogram.nexus.dictation;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.telegram.messenger.ApplicationLoader;

import java.util.Locale;

import okhttp3.HttpUrl;

/**
 * Persistent configuration for Nexus Smart Dictation stored in its own {@link SharedPreferences}
 * file ({@value #PREFS_NAME}), isolated from {@code NekoConfig}.
 */
public final class NexusDictationConfig {

    public static final String PREFS_NAME = "nexus_dictation_config";

    public static final String DEFAULT_GEMINI_BASE_URL = "https://generativelanguage.googleapis.com";
    public static final String OFFICIAL_GEMINI_HOST = "generativelanguage.googleapis.com";
    public static final String DEFAULT_GEMINI_MODEL = "gemini-2.5-flash";

    public static final String DEFAULT_OPENAI_BASE_URL = "https://api.openai.com/v1";
    public static final String DEFAULT_OPENAI_MODEL = "gpt-4o-mini";

    private static final String KEY_PROVIDER = "provider";
    private static final String KEY_BASE_URL = "base_url";
    private static final String KEY_BASE_URL_PREFIX = "base_url_";
    private static final String KEY_MODEL = "model";
    private static final String KEY_MODEL_PREFIX = "model_";
    private static final String KEY_API_KEY_ORIGIN_PREFIX = "api_key_origin_";
    private static final String KEY_AUTO_ENHANCE = "auto_enhance";
    private static final String KEY_CLEANUP_LEVEL = "cleanup_level";
    private static final String KEY_REMOVE_SELF_CORRECTIONS = "remove_self_corrections";
    private static final String KEY_ENHANCE_WHOLE_DRAFT = "enhance_whole_draft";
    private static final String KEY_CUSTOM_SYSTEM_PROMPT = "custom_system_prompt";

    public enum Provider {
        TELEGRAM_AI("telegram_ai"),
        GEMINI("gemini"),
        OPENAI_COMPATIBLE("openai_compatible");

        public final String id;

        Provider(String id) {
            this.id = id;
        }

        @NonNull
        public static Provider fromId(@Nullable String id) {
            if (id != null) {
                for (Provider p : values()) {
                    if (p.id.equalsIgnoreCase(id.trim())) {
                        return p;
                    }
                }
            }
            return TELEGRAM_AI;
        }
    }

    public enum CleanupLevel {
        LIGHT("light"),
        MODERATE("moderate"),
        CONCISE("concise");

        public final String id;

        CleanupLevel(String id) {
            this.id = id;
        }

        @NonNull
        public static CleanupLevel fromId(@Nullable String id) {
            if (id != null) {
                for (CleanupLevel level : values()) {
                    if (level.id.equalsIgnoreCase(id.trim())) {
                        return level;
                    }
                }
            }
            return MODERATE;
        }
    }

    private NexusDictationConfig() {
    }

    @Nullable
    private static Context appContext() {
        return ApplicationLoader.applicationContext;
    }

    @Nullable
    private static SharedPreferences getPrefs(@Nullable Context context) {
        Context ctx = context != null ? context : appContext();
        if (ctx == null) {
            return null;
        }
        return ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    @NonNull
    public static Provider getProvider() {
        return getProvider(appContext());
    }

    @NonNull
    public static Provider getProvider(@Nullable Context context) {
        SharedPreferences prefs = getPrefs(context);
        if (prefs == null) {
            return Provider.TELEGRAM_AI;
        }
        return Provider.fromId(prefs.getString(KEY_PROVIDER, Provider.TELEGRAM_AI.id));
    }

    public static void setProvider(@NonNull Provider provider) {
        setProvider(appContext(), provider);
    }

    @NonNull
    private static String baseUrlKey(@NonNull Provider provider) {
        return KEY_BASE_URL_PREFIX + provider.id;
    }

    @NonNull
    private static String modelKey(@NonNull Provider provider) {
        return KEY_MODEL_PREFIX + provider.id;
    }

    @NonNull
    private static String apiKeyOriginKey(@NonNull Provider provider) {
        return KEY_API_KEY_ORIGIN_PREFIX + provider.id;
    }

    /**
     * Migrates legacy shared {@code base_url} / {@code model} keys into per-provider keys.
     * A third-party legacy URL is NEVER applied to {@link Provider#GEMINI}.
     */
    private static void migrateLegacySettingsIfNeeded(@NonNull SharedPreferences prefs) {
        boolean hasLegacyUrl = prefs.contains(KEY_BASE_URL);
        boolean hasLegacyModel = prefs.contains(KEY_MODEL);
        if (!hasLegacyUrl && !hasLegacyModel) {
            return;
        }
        Provider current = Provider.fromId(prefs.getString(KEY_PROVIDER, Provider.TELEGRAM_AI.id));
        SharedPreferences.Editor editor = prefs.edit();
        if (hasLegacyUrl) {
            String legacyUrl = prefs.getString(KEY_BASE_URL, "");
            String trimmedUrl = legacyUrl != null ? legacyUrl.trim() : "";
            if (!trimmedUrl.isEmpty()) {
                if (current == Provider.GEMINI && isOfficialGeminiBaseUrl(trimmedUrl)) {
                    String geminiKey = baseUrlKey(Provider.GEMINI);
                    if (!prefs.contains(geminiKey)) {
                        editor.putString(geminiKey, trimmedUrl);
                    }
                } else if (!isOfficialGeminiBaseUrl(trimmedUrl)) {
                    String openAiKey = baseUrlKey(Provider.OPENAI_COMPATIBLE);
                    if (!prefs.contains(openAiKey)) {
                        editor.putString(openAiKey, trimmedUrl);
                    }
                }
            }
            editor.remove(KEY_BASE_URL);
        }
        if (hasLegacyModel) {
            String legacyModel = prefs.getString(KEY_MODEL, "");
            String trimmedModel = legacyModel != null ? legacyModel.trim() : "";
            if (!trimmedModel.isEmpty()) {
                Provider target = (current == Provider.GEMINI || current == Provider.OPENAI_COMPATIBLE)
                        ? current
                        : Provider.OPENAI_COMPATIBLE;
                String targetKey = modelKey(target);
                if (!prefs.contains(targetKey)) {
                    editor.putString(targetKey, trimmedModel);
                }
            }
            editor.remove(KEY_MODEL);
        }
        editor.apply();
    }

    public static void setProvider(@Nullable Context context, @NonNull Provider provider) {
        SharedPreferences prefs = getPrefs(context);
        if (prefs != null) {
            migrateLegacySettingsIfNeeded(prefs);
            prefs.edit().putString(KEY_PROVIDER, provider.id).apply();
        }
    }

    public static boolean isUsingCustomProvider() {
        return isUsingCustomProvider(appContext());
    }

    public static boolean isUsingCustomProvider(@Nullable Context context) {
        return getProvider(context) != Provider.TELEGRAM_AI;
    }

    @NonNull
    public static String getBaseUrl() {
        return getBaseUrl(appContext());
    }

    @NonNull
    public static String getBaseUrl(@Nullable Context context) {
        return getBaseUrl(context, getProvider(context));
    }

    @NonNull
    public static String getBaseUrl(@Nullable Context context, @NonNull Provider provider) {
        if (provider == Provider.TELEGRAM_AI) {
            return "";
        }
        SharedPreferences prefs = getPrefs(context);
        if (prefs == null) {
            return "";
        }
        migrateLegacySettingsIfNeeded(prefs);
        String value = prefs.getString(baseUrlKey(provider), "");
        return value != null ? value.trim() : "";
    }

    public static void setBaseUrl(@Nullable String baseUrl) {
        setBaseUrl(appContext(), baseUrl);
    }

    public static void setBaseUrl(@Nullable Context context, @Nullable String baseUrl) {
        setBaseUrl(context, getProvider(context), baseUrl);
    }

    public static void setBaseUrl(@Nullable Context context, @NonNull Provider provider, @Nullable String baseUrl) {
        if (provider == Provider.TELEGRAM_AI) {
            return;
        }
        Context ctx = context != null ? context : appContext();
        SharedPreferences prefs = getPrefs(ctx);
        if (prefs != null) {
            migrateLegacySettingsIfNeeded(prefs);
            String oldEffectiveUrl = getEffectiveBaseUrl(ctx, provider);
            String sanitized = baseUrl == null ? "" : baseUrl.trim();
            String newEffectiveUrl = TextUtils.isEmpty(sanitized) ? getDefaultBaseUrl(provider) : sanitized;
            boolean originChanged = !isSameOrigin(oldEffectiveUrl, newEffectiveUrl);

            SharedPreferences.Editor editor = prefs.edit().putString(baseUrlKey(provider), sanitized);
            if (originChanged) {
                editor.remove(apiKeyOriginKey(provider));
                NexusDictationKeyStore.clearApiKey(ctx, provider.id);
            }
            editor.apply();
        }
    }

    @NonNull
    public static String getDefaultBaseUrl(@NonNull Provider provider) {
        switch (provider) {
            case GEMINI:
                return DEFAULT_GEMINI_BASE_URL;
            case OPENAI_COMPATIBLE:
                return DEFAULT_OPENAI_BASE_URL;
            case TELEGRAM_AI:
            default:
                return "";
        }
    }

    @NonNull
    public static String getEffectiveBaseUrl() {
        return getEffectiveBaseUrl(appContext(), getProvider());
    }

    @NonNull
    public static String getEffectiveBaseUrl(@Nullable Context context, @NonNull Provider provider) {
        String custom = getBaseUrl(context, provider);
        if (!TextUtils.isEmpty(custom)) {
            return custom;
        }
        return getDefaultBaseUrl(provider);
    }

    @NonNull
    public static String getModel() {
        return getModel(appContext());
    }

    @NonNull
    public static String getModel(@Nullable Context context) {
        return getModel(context, getProvider(context));
    }

    @NonNull
    public static String getModel(@Nullable Context context, @NonNull Provider provider) {
        if (provider == Provider.TELEGRAM_AI) {
            return "";
        }
        SharedPreferences prefs = getPrefs(context);
        if (prefs == null) {
            return "";
        }
        migrateLegacySettingsIfNeeded(prefs);
        String value = prefs.getString(modelKey(provider), "");
        return value != null ? value.trim() : "";
    }

    public static void setModel(@Nullable String model) {
        setModel(appContext(), model);
    }

    public static void setModel(@Nullable Context context, @Nullable String model) {
        setModel(context, getProvider(context), model);
    }

    public static void setModel(@Nullable Context context, @NonNull Provider provider, @Nullable String model) {
        if (provider == Provider.TELEGRAM_AI) {
            return;
        }
        SharedPreferences prefs = getPrefs(context);
        if (prefs != null) {
            migrateLegacySettingsIfNeeded(prefs);
            String sanitized = model == null ? "" : model.trim();
            prefs.edit().putString(modelKey(provider), sanitized).apply();
        }
    }

    @NonNull
    public static String getDefaultModel(@NonNull Provider provider) {
        switch (provider) {
            case GEMINI:
                return DEFAULT_GEMINI_MODEL;
            case OPENAI_COMPATIBLE:
                return DEFAULT_OPENAI_MODEL;
            case TELEGRAM_AI:
            default:
                return "";
        }
    }

    @NonNull
    public static String getEffectiveModel() {
        return getEffectiveModel(appContext(), getProvider());
    }

    @NonNull
    public static String getEffectiveModel(@Nullable Context context, @NonNull Provider provider) {
        String custom = getModel(context, provider);
        if (!TextUtils.isEmpty(custom)) {
            return custom;
        }
        return getDefaultModel(provider);
    }

    public static boolean isAutoEnhanceEnabled() {
        return isAutoEnhanceEnabled(appContext());
    }

    public static boolean isAutoEnhanceEnabled(@Nullable Context context) {
        SharedPreferences prefs = getPrefs(context);
        return prefs != null && prefs.getBoolean(KEY_AUTO_ENHANCE, false);
    }

    public static void setAutoEnhanceEnabled(boolean enabled) {
        setAutoEnhanceEnabled(appContext(), enabled);
    }

    public static void setAutoEnhanceEnabled(@Nullable Context context, boolean enabled) {
        SharedPreferences prefs = getPrefs(context);
        if (prefs != null) {
            prefs.edit().putBoolean(KEY_AUTO_ENHANCE, enabled).apply();
        }
    }

    @NonNull
    public static CleanupLevel getCleanupLevel() {
        return getCleanupLevel(appContext());
    }

    @NonNull
    public static CleanupLevel getCleanupLevel(@Nullable Context context) {
        SharedPreferences prefs = getPrefs(context);
        if (prefs == null) {
            return CleanupLevel.MODERATE;
        }
        return CleanupLevel.fromId(prefs.getString(KEY_CLEANUP_LEVEL, CleanupLevel.MODERATE.id));
    }

    public static void setCleanupLevel(@NonNull CleanupLevel level) {
        setCleanupLevel(appContext(), level);
    }

    public static void setCleanupLevel(@Nullable Context context, @NonNull CleanupLevel level) {
        SharedPreferences prefs = getPrefs(context);
        if (prefs != null) {
            prefs.edit().putString(KEY_CLEANUP_LEVEL, level.id).apply();
        }
    }

    public static boolean isRemoveSelfCorrectionsEnabled() {
        return isRemoveSelfCorrectionsEnabled(appContext());
    }

    public static boolean isRemoveSelfCorrectionsEnabled(@Nullable Context context) {
        SharedPreferences prefs = getPrefs(context);
        return prefs == null || prefs.getBoolean(KEY_REMOVE_SELF_CORRECTIONS, true);
    }

    public static void setRemoveSelfCorrectionsEnabled(boolean enabled) {
        setRemoveSelfCorrectionsEnabled(appContext(), enabled);
    }

    public static void setRemoveSelfCorrectionsEnabled(@Nullable Context context, boolean enabled) {
        SharedPreferences prefs = getPrefs(context);
        if (prefs != null) {
            prefs.edit().putBoolean(KEY_REMOVE_SELF_CORRECTIONS, enabled).apply();
        }
    }

    public static boolean isEnhanceWholeDraftEnabled() {
        return isEnhanceWholeDraftEnabled(appContext());
    }

    public static boolean isEnhanceWholeDraftEnabled(@Nullable Context context) {
        SharedPreferences prefs = getPrefs(context);
        return prefs != null && prefs.getBoolean(KEY_ENHANCE_WHOLE_DRAFT, false);
    }

    public static void setEnhanceWholeDraftEnabled(boolean enabled) {
        setEnhanceWholeDraftEnabled(appContext(), enabled);
    }

    public static void setEnhanceWholeDraftEnabled(@Nullable Context context, boolean enabled) {
        SharedPreferences prefs = getPrefs(context);
        if (prefs != null) {
            prefs.edit().putBoolean(KEY_ENHANCE_WHOLE_DRAFT, enabled).apply();
        }
    }

    @NonNull
    public static String getCustomSystemPrompt() {
        return getCustomSystemPrompt(appContext());
    }

    @NonNull
    public static String getCustomSystemPrompt(@Nullable Context context) {
        SharedPreferences prefs = getPrefs(context);
        if (prefs == null) {
            return "";
        }
        String value = prefs.getString(KEY_CUSTOM_SYSTEM_PROMPT, "");
        return value != null ? value.trim() : "";
    }

    public static void setCustomSystemPrompt(@Nullable String prompt) {
        setCustomSystemPrompt(appContext(), prompt);
    }

    public static void setCustomSystemPrompt(@Nullable Context context, @Nullable String prompt) {
        SharedPreferences prefs = getPrefs(context);
        if (prefs != null) {
            String sanitized = prompt == null ? "" : prompt.trim();
            prefs.edit().putString(KEY_CUSTOM_SYSTEM_PROMPT, sanitized).apply();
        }
    }

    public static void resetCustomSystemPrompt() {
        resetCustomSystemPrompt(appContext());
    }

    public static void resetCustomSystemPrompt(@Nullable Context context) {
        SharedPreferences prefs = getPrefs(context);
        if (prefs != null) {
            prefs.edit().remove(KEY_CUSTOM_SYSTEM_PROMPT).apply();
        }
    }

    public static boolean setApiKey(@NonNull Provider provider, @Nullable String apiKey) {
        return setApiKey(appContext(), provider, apiKey);
    }

    public static boolean setApiKey(@Nullable Context context, @NonNull Provider provider, @Nullable String apiKey) {
        if (provider == Provider.TELEGRAM_AI) {
            return false;
        }
        Context ctx = context != null ? context : appContext();
        SharedPreferences prefs = getPrefs(ctx);
        if (apiKey == null || apiKey.trim().isEmpty()) {
            boolean cleared = NexusDictationKeyStore.setApiKey(ctx, provider.id, apiKey);
            if (prefs != null) {
                prefs.edit().remove(apiKeyOriginKey(provider)).apply();
            }
            return cleared;
        }
        String url = getEffectiveBaseUrl(ctx, provider);
        if (prefs == null || !isHttpsUrl(url)) return false;
        String effectiveOrigin = extractOrigin(url);
        boolean stored = NexusDictationKeyStore.setApiKey(ctx, provider.id, apiKey);
        if (stored) {
            prefs.edit().putString(apiKeyOriginKey(provider), effectiveOrigin).apply();
        }
        return stored;
    }

    @NonNull
    public static String getApiKey(@NonNull Provider provider) {
        return getApiKey(appContext(), provider);
    }

    @NonNull
    public static String getApiKey(@Nullable Context context, @NonNull Provider provider) {
        if (provider == Provider.TELEGRAM_AI) {
            return "";
        }
        Context ctx = context != null ? context : appContext();
        String apiKey = NexusDictationKeyStore.getApiKey(ctx, provider.id);
        if (TextUtils.isEmpty(apiKey)) {
            return "";
        }
        SharedPreferences prefs = getPrefs(ctx);
        if (prefs == null) {
            return "";
        }
        String currentEffectiveUrl = getEffectiveBaseUrl(ctx, provider);
        String currentOrigin = extractOrigin(currentEffectiveUrl);
        if (currentOrigin.isEmpty()) {
            return "";
        }
        String boundOrigin = prefs.getString(apiKeyOriginKey(provider), null);
        // A legacy key without a recorded origin cannot be attributed to the current
        // endpoint. Require explicit re-entry even if a URL was migrated successfully.
        return currentOrigin.equals(boundOrigin) ? apiKey : "";
    }

    public static boolean hasApiKey(@NonNull Provider provider) {
        return hasApiKey(appContext(), provider);
    }

    public static boolean hasApiKey(@Nullable Context context, @NonNull Provider provider) {
        if (provider == Provider.TELEGRAM_AI) {
            return false;
        }
        return !getApiKey(context, provider).isEmpty();
    }

    @NonNull
    private static String extractOrigin(@Nullable String url) {
        if (TextUtils.isEmpty(url)) {
            return "";
        }
        HttpUrl parsed = HttpUrl.parse(url.trim());
        if (parsed == null || TextUtils.isEmpty(parsed.host())) {
            return "";
        }
        return parsed.scheme().toLowerCase(Locale.US)
                + "://"
                + parsed.host().toLowerCase(Locale.US)
                + ":"
                + parsed.port();
    }

    public static boolean isHttpsUrl(@Nullable String url) {
        if (TextUtils.isEmpty(url)) {
            return false;
        }
        HttpUrl parsed = HttpUrl.parse(url.trim());
        return parsed != null && parsed.isHttps() && !TextUtils.isEmpty(parsed.host());
    }

    public static boolean isOfficialGeminiBaseUrl(@Nullable String url) {
        if (TextUtils.isEmpty(url)) {
            return false;
        }
        HttpUrl parsed = HttpUrl.parse(url.trim());
        return parsed != null
                && parsed.isHttps()
                && OFFICIAL_GEMINI_HOST.equalsIgnoreCase(parsed.host())
                && parsed.port() == 443;
    }

    public static boolean isSameOrigin(@Nullable String urlA, @Nullable String urlB) {
        if (TextUtils.isEmpty(urlA) || TextUtils.isEmpty(urlB)) {
            return false;
        }
        HttpUrl a = HttpUrl.parse(urlA.trim());
        HttpUrl b = HttpUrl.parse(urlB.trim());
        if (a == null || b == null) {
            return false;
        }
        return a.scheme().equalsIgnoreCase(b.scheme())
                && a.host().equalsIgnoreCase(b.host())
                && a.port() == b.port();
    }

    public static boolean isCustomProviderConfigured() {
        return isCustomProviderConfigured(appContext());
    }

    public static boolean isCustomProviderConfigured(@Nullable Context context) {
        Provider provider = getProvider(context);
        if (provider == Provider.TELEGRAM_AI) {
            return false;
        }
        String baseUrl = getEffectiveBaseUrl(context, provider);
        String model = getEffectiveModel(context, provider);
        return isHttpsUrl(baseUrl) && !TextUtils.isEmpty(model) && hasApiKey(context, provider);
    }

    public static void resetAll() {
        resetAll(appContext());
    }

    public static void resetAll(@Nullable Context context) {
        SharedPreferences prefs = getPrefs(context);
        if (prefs != null) {
            prefs.edit().clear().apply();
        }
    }
}
