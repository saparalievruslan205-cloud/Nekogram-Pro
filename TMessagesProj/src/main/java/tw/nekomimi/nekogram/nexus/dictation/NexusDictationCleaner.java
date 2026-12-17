package tw.nekomimi.nekogram.nexus.dictation;

import android.content.Context;
import android.text.TextUtils;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.FileLog;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import okhttp3.Call;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Single fast HTTPS client for cleaning dictated speech via Gemini or an OpenAI-compatible LLM.
 * <ul>
 *   <li>Hard-blocks encrypted (secret) chats before touching the network.</li>
 *   <li>Enforces HTTPS and 3s connect / 12s read+total timeouts.</li>
 *   <li>Disables automatic redirects, forbids all cross-origin redirects and {@code 303}
 *       redirects, and caps response bodies at {@value #MAX_RESPONSE_BYTES} bytes.</li>
 *   <li>Supports instant cancellation when the user edits text, sends early, or leaves the chat.</li>
 *   <li>Never logs API keys or user text.</li>
 * </ul>
 */
public final class NexusDictationCleaner {

    public static final int CONNECT_TIMEOUT_SEC = 3;
    public static final int READ_TIMEOUT_SEC = 12;
    public static final int CALL_TIMEOUT_SEC = 12;
    public static final int MAX_RESPONSE_BYTES = 512 * 1024;
    private static final int MAX_REDIRECTS = 3;
    private static final MediaType JSON_MEDIA_TYPE = MediaType.parse("application/json; charset=utf-8");

    public interface Callback {
        void onSuccess(@NonNull String cleanedText);
        void onFailure(@NonNull String errorCode);
    }

    public interface Handle {
        void cancel();
        boolean isCancelled();
    }

    private static final OkHttpClient CLIENT = new OkHttpClient.Builder()
            .connectTimeout(CONNECT_TIMEOUT_SEC, TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT_SEC, TimeUnit.SECONDS)
            .writeTimeout(READ_TIMEOUT_SEC, TimeUnit.SECONDS)
            .callTimeout(CALL_TIMEOUT_SEC, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build();

    private static final ExecutorService EXECUTOR = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "NexusDictationCleaner");
        t.setDaemon(true);
        return t;
    });

    private NexusDictationCleaner() {
    }

    @NonNull
    public static Handle clean(
            @Nullable Context context,
            long dialogId,
            @Nullable String rawText,
            @NonNull Callback callback
    ) {
        final CleanHandle handle = new CleanHandle();
        if (DialogObject.isEncryptedDialog(dialogId)) {
            callback.onFailure("secret_chat_blocked");
            return handle;
        }
        if (rawText == null || rawText.trim().isEmpty()) {
            callback.onFailure("empty_text");
            return handle;
        }
        final NexusDictationConfig.Provider provider = NexusDictationConfig.getProvider(context);
        if (provider == NexusDictationConfig.Provider.TELEGRAM_AI) {
            callback.onFailure("provider_not_custom");
            return handle;
        }
        final String explicitBaseUrl = NexusDictationConfig.getBaseUrl(context, provider);
        final String baseUrl = NexusDictationConfig.getEffectiveBaseUrl(context, provider);
        final String model = NexusDictationConfig.getEffectiveModel(context, provider);
        final String apiKey = NexusDictationConfig.getApiKey(context, provider);
        final NexusDictationConfig.CleanupLevel level = NexusDictationConfig.getCleanupLevel(context);
        final boolean removeSelfCorrections = NexusDictationConfig.isRemoveSelfCorrectionsEnabled(context);
        final String customPrompt = NexusDictationConfig.getCustomSystemPrompt(context);

        if (!NexusDictationConfig.isHttpsUrl(baseUrl) || TextUtils.isEmpty(model) || TextUtils.isEmpty(apiKey)) {
            callback.onFailure("not_configured");
            return handle;
        }

        final String endpointUrl = buildEndpointUrl(provider, baseUrl, model);
        if (endpointUrl == null) {
            callback.onFailure("invalid_url");
            return handle;
        }
        if (!isAllowedProviderEndpoint(provider, endpointUrl, explicitBaseUrl)) {
            callback.onFailure("untrusted_endpoint");
            return handle;
        }

        final String systemPrompt = NexusDictationPrompt.buildSystemPrompt(level, removeSelfCorrections, customPrompt);
        final String userMessage = NexusDictationPrompt.buildUserMessage(rawText);
        final String jsonBody;
        try {
            jsonBody = provider == NexusDictationConfig.Provider.GEMINI
                    ? buildGeminiRequestBody(systemPrompt, userMessage)
                    : buildOpenAiRequestBody(model, systemPrompt, userMessage);
        } catch (JSONException e) {
            callback.onFailure("encode_error");
            return handle;
        }

        EXECUTOR.execute(() -> {
            if (handle.isCancelled()) {
                return;
            }
            try {
                String responseText = executeWithSafeRedirects(CLIENT, handle, provider, endpointUrl, apiKey, jsonBody);
                if (handle.isCancelled()) {
                    return;
                }
                if (responseText == null) {
                    callback.onFailure("http_error");
                    return;
                }
                String extracted = provider == NexusDictationConfig.Provider.GEMINI
                        ? extractGeminiText(responseText)
                        : extractOpenAiText(responseText);
                if (handle.isCancelled()) {
                    return;
                }
                NexusDictationResultValidator.ValidationResult validation =
                        NexusDictationResultValidator.validate(rawText, extracted, level, removeSelfCorrections);
                if (validation.valid && validation.cleanedText != null) {
                    callback.onSuccess(validation.cleanedText);
                } else {
                    FileLog.d("NexusDictationCleaner: validation rejected (" + validation.rejectReason + ")");
                    callback.onFailure("validation_rejected");
                }
            } catch (IOException e) {
                if (!handle.isCancelled()) {
                    FileLog.d("NexusDictationCleaner: network error: " + e.getClass().getSimpleName());
                    callback.onFailure("network_error");
                }
            } catch (Throwable t) {
                if (!handle.isCancelled()) {
                    FileLog.d("NexusDictationCleaner: unexpected error: " + t.getClass().getSimpleName());
                    callback.onFailure("unexpected_error");
                }
            }
        });
        return handle;
    }

    @VisibleForTesting
    @Nullable
    static String executeWithSafeRedirects(
            @NonNull OkHttpClient client,
            @Nullable CleanHandle handle,
            @NonNull NexusDictationConfig.Provider provider,
            @NonNull String initialUrl,
            @NonNull String apiKey,
            @NonNull String jsonBody
    ) throws IOException {
        HttpUrl currentUrl = HttpUrl.parse(initialUrl);
        if (currentUrl == null || !currentUrl.isHttps()) {
            return null;
        }

        for (int redirectCount = 0; redirectCount <= MAX_REDIRECTS; redirectCount++) {
            if (handle != null && handle.isCancelled()) {
                return null;
            }
            Request.Builder builder = new Request.Builder()
                    .url(currentUrl)
                    .post(RequestBody.create(jsonBody, JSON_MEDIA_TYPE))
                    .header("Accept", "application/json");
            if (provider == NexusDictationConfig.Provider.GEMINI) {
                builder.header("x-goog-api-key", apiKey);
            } else {
                builder.header("Authorization", "Bearer " + apiKey);
            }

            Call call = client.newCall(builder.build());
            if (handle != null) {
                handle.attachCall(call);
                if (handle.isCancelled()) {
                    call.cancel();
                    return null;
                }
            }

            try (Response response = call.execute()) {
                int code = response.code();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    if (code == 303) {
                        FileLog.d("NexusDictationCleaner: blocked 303 redirect");
                        return null;
                    }
                    String location = response.header("Location");
                    if (TextUtils.isEmpty(location)) {
                        return null;
                    }
                    HttpUrl nextUrl = currentUrl.resolve(location);
                    if (!isRedirectAllowed(code, currentUrl, nextUrl)) {
                        FileLog.d("NexusDictationCleaner: blocked cross-origin or insecure redirect");
                        return null;
                    }
                    currentUrl = nextUrl;
                    continue;
                }
                if (!response.isSuccessful()) {
                    FileLog.d("NexusDictationCleaner: HTTP " + code);
                    return null;
                }
                return readBoundedBody(response.body(), MAX_RESPONSE_BYTES);
            }
        }
        return null;
    }

    @VisibleForTesting
    public static boolean isAllowedProviderEndpoint(
            @NonNull NexusDictationConfig.Provider provider,
            @Nullable String endpointUrl,
            @Nullable String explicitProviderBaseUrl
    ) {
        if (!NexusDictationConfig.isHttpsUrl(endpointUrl)) {
            return false;
        }
        if (provider == NexusDictationConfig.Provider.GEMINI) {
            if (NexusDictationConfig.isOfficialGeminiBaseUrl(endpointUrl)) {
                return true;
            }
            return NexusDictationConfig.isHttpsUrl(explicitProviderBaseUrl)
                    && NexusDictationConfig.isSameOrigin(endpointUrl, explicitProviderBaseUrl);
        }
        return provider == NexusDictationConfig.Provider.OPENAI_COMPATIBLE;
    }

    @VisibleForTesting
    public static boolean isRedirectAllowed(int statusCode, @NonNull HttpUrl from, @Nullable HttpUrl to) {
        if (statusCode != 301 && statusCode != 302 && statusCode != 307 && statusCode != 308) {
            return false;
        }
        if (to == null || !to.isHttps()) {
            return false;
        }
        return !shouldStripAuthOnRedirect(from, to);
    }

    @VisibleForTesting
    @Nullable
    public static String readBoundedBody(@Nullable ResponseBody body, int maxBytes) throws IOException {
        if (body == null || maxBytes <= 0) {
            return null;
        }
        long contentLength = body.contentLength();
        if (contentLength > maxBytes) {
            FileLog.d("NexusDictationCleaner: response Content-Length exceeds cap");
            return null;
        }
        Charset charset = StandardCharsets.UTF_8;
        MediaType mediaType = body.contentType();
        if (mediaType != null) {
            Charset mediaCharset = mediaType.charset(StandardCharsets.UTF_8);
            if (mediaCharset != null) {
                charset = mediaCharset;
            }
        }
        try (InputStream in = body.byteStream()) {
            int initialCap = (contentLength > 0 && contentLength <= maxBytes) ? (int) contentLength : 4096;
            ByteArrayOutputStream out = new ByteArrayOutputStream(initialCap);
            byte[] buffer = new byte[8192];
            int total = 0;
            int read;
            while ((read = in.read(buffer)) != -1) {
                total += read;
                if (total > maxBytes) {
                    FileLog.d("NexusDictationCleaner: response body exceeds cap");
                    return null;
                }
                out.write(buffer, 0, read);
            }
            return new String(out.toByteArray(), charset);
        }
    }

    @VisibleForTesting
    public static boolean shouldStripAuthOnRedirect(@NonNull HttpUrl from, @NonNull HttpUrl to) {
        return !from.host().equalsIgnoreCase(to.host())
                || from.port() != to.port()
                || !from.scheme().equalsIgnoreCase(to.scheme());
    }

    @VisibleForTesting
    @Nullable
    public static String buildEndpointUrl(
            @NonNull NexusDictationConfig.Provider provider,
            @NonNull String baseUrl,
            @NonNull String model
    ) {
        if (!NexusDictationConfig.isHttpsUrl(baseUrl)) {
            return null;
        }
        String trimmed = baseUrl.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        String cleanModel = model.trim();
        if (cleanModel.isEmpty()) {
            return null;
        }

        if (provider == NexusDictationConfig.Provider.GEMINI) {
            if (trimmed.contains(":generateContent")) {
                return trimmed;
            }
            try {
                String encodedModel = URLEncoder.encode(cleanModel, "UTF-8").replace("+", "%20");
                if (trimmed.endsWith("/v1beta") || trimmed.endsWith("/v1")) {
                    return trimmed + "/models/" + encodedModel + ":generateContent";
                }
                return trimmed + "/v1beta/models/" + encodedModel + ":generateContent";
            } catch (Exception e) {
                return null;
            }
        } else if (provider == NexusDictationConfig.Provider.OPENAI_COMPATIBLE) {
            if (trimmed.toLowerCase(Locale.ROOT).endsWith("/chat/completions")) {
                return trimmed;
            }
            return trimmed + "/chat/completions";
        }
        return null;
    }

    @VisibleForTesting
    @NonNull
    public static String buildGeminiRequestBody(@NonNull String systemPrompt, @NonNull String userMessage) throws JSONException {
        JSONObject root = new JSONObject();

        JSONObject sysPart = new JSONObject().put("text", systemPrompt);
        JSONObject sysInstruction = new JSONObject().put("parts", new JSONArray().put(sysPart));
        root.put("system_instruction", sysInstruction);

        JSONObject userPart = new JSONObject().put("text", userMessage);
        JSONObject userContent = new JSONObject()
                .put("role", "user")
                .put("parts", new JSONArray().put(userPart));
        root.put("contents", new JSONArray().put(userContent));

        JSONObject genConfig = new JSONObject().put("temperature", 0.1);
        root.put("generationConfig", genConfig);
        return root.toString();
    }

    @VisibleForTesting
    @NonNull
    public static String buildOpenAiRequestBody(
            @NonNull String model,
            @NonNull String systemPrompt,
            @NonNull String userMessage
    ) throws JSONException {
        JSONObject root = new JSONObject();
        root.put("model", model.trim());
        root.put("temperature", 0.1);
        JSONArray messages = new JSONArray();
        messages.put(new JSONObject().put("role", "system").put("content", systemPrompt));
        messages.put(new JSONObject().put("role", "user").put("content", userMessage));
        root.put("messages", messages);
        return root.toString();
    }

    @VisibleForTesting
    @Nullable
    public static String extractGeminiText(@Nullable String responseJson) {
        if (TextUtils.isEmpty(responseJson)) {
            return null;
        }
        try {
            JSONObject root = new JSONObject(responseJson);
            JSONArray candidates = root.optJSONArray("candidates");
            if (candidates == null || candidates.length() == 0) {
                return null;
            }
            JSONObject first = candidates.optJSONObject(0);
            if (first == null) {
                return null;
            }
            JSONObject content = first.optJSONObject("content");
            if (content == null) {
                return null;
            }
            JSONArray parts = content.optJSONArray("parts");
            if (parts == null || parts.length() == 0) {
                return null;
            }
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < parts.length(); i++) {
                JSONObject part = parts.optJSONObject(i);
                if (part != null && part.has("text")) {
                    sb.append(part.optString("text", ""));
                }
            }
            String result = sb.toString().trim();
            return result.isEmpty() ? null : result;
        } catch (JSONException e) {
            return null;
        }
    }

    @VisibleForTesting
    @Nullable
    public static String extractOpenAiText(@Nullable String responseJson) {
        if (TextUtils.isEmpty(responseJson)) {
            return null;
        }
        try {
            JSONObject root = new JSONObject(responseJson);
            JSONArray choices = root.optJSONArray("choices");
            if (choices == null || choices.length() == 0) {
                return null;
            }
            JSONObject first = choices.optJSONObject(0);
            if (first == null) {
                return null;
            }
            JSONObject message = first.optJSONObject("message");
            if (message == null) {
                return null;
            }
            String content = message.optString("content", "").trim();
            return content.isEmpty() ? null : content;
        } catch (JSONException e) {
            return null;
        }
    }

    private static final class CleanHandle implements Handle {
        private final AtomicBoolean cancelled = new AtomicBoolean(false);
        private volatile Call activeCall;

        void attachCall(@NonNull Call call) {
            this.activeCall = call;
            if (cancelled.get()) {
                call.cancel();
            }
        }

        @Override
        public void cancel() {
            if (cancelled.compareAndSet(false, true)) {
                Call call = activeCall;
                if (call != null) {
                    call.cancel();
                }
            }
        }

        @Override
        public boolean isCancelled() {
            return cancelled.get();
        }
    }
}
