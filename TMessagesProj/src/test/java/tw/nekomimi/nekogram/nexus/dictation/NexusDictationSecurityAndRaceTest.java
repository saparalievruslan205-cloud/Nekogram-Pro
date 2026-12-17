package tw.nekomimi.nekogram.nexus.dictation;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.DialogObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.Dictation.DictationAi;
import org.telegram.ui.Dictation.DictationController;

import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;

import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Okio;
import tw.nekomimi.nekogram.NekoConfig;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, manifest = Config.NONE, application = Application.class)
public class NexusDictationSecurityAndRaceTest {

    private Context previousContext;
    private Application app;

    @Before
    public void setUp() throws Exception {
        previousContext = ApplicationLoader.applicationContext;
        app = RuntimeEnvironment.getApplication();
        ApplicationLoader.applicationContext = app;
        NexusDictationConfig.resetAll(app);
        NexusDictationKeyStore.clearAll(app);
        KeyGenerator gen = KeyGenerator.getInstance("AES");
        gen.init(256);
        SecretKey testKey = gen.generateKey();
        NexusDictationKeyStore.setTestSecretKeyForTesting(testKey);
    }

    @After
    public void tearDown() {
        NexusDictationKeyStore.setTestSecretKeyForTesting(null);
        if (app != null) {
            NexusDictationConfig.resetAll(app);
            NexusDictationKeyStore.clearAll(app);
        }
        ApplicationLoader.applicationContext = previousContext;
    }

    @Test
    public void staleTimeoutFromFirstRequestCannotCancelSecondRequest() {
        FakeTransport transport = new FakeTransport();
        DictationAi ai = new DictationAi(0, transport);

        AtomicReference<String> firstResult = new AtomicReference<>("unset");
        AtomicReference<String> secondResult = new AtomicReference<>("unset");

        ai.apply(DictationAi.ENHANCE, "first raw", 12345L, (text, err) -> firstResult.set(text));
        assertEquals(1, transport.sentTelegramIds.size());
        assertEquals(1, transport.delayedRunnables.size());
        Runnable firstTimeout = transport.delayedRunnables.get(0);
        DictationAi.TelegramCallback firstCb = transport.telegramCallbacks.get(0);

        // Start a second request before the first finishes
        ai.apply(DictationAi.ENHANCE, "second raw", 12345L, (text, err) -> secondResult.set(text));
        assertEquals(2, transport.sentTelegramIds.size());
        assertTrue(transport.cancelledTelegramIds.contains(transport.sentTelegramIds.get(0)));
        assertTrue(transport.cancelledRunnables.contains(firstTimeout));

        // Even if the first timeout runnable fires anyway (race condition), it must NOT cancel the second request!
        firstTimeout.run();
        assertEquals("unset", firstResult.get());
        assertEquals("unset", secondResult.get());
        assertFalse(transport.cancelledTelegramIds.contains(transport.sentTelegramIds.get(1)));

        // Stale response for request 1 must be ignored
        firstCb.onResult("stale first result", null);
        assertEquals("unset", firstResult.get());
        assertEquals("unset", secondResult.get());

        // Response for request 2 succeeds
        transport.nowMs += 1000L;
        transport.telegramCallbacks.get(1).onResult("clean second result", null);
        assertEquals("clean second result", secondResult.get());
    }

    @Test
    public void customProviderDeliversImmediatelyWithout900msDelay() {
        NexusDictationConfig.setProvider(app, NexusDictationConfig.Provider.GEMINI);
        FakeTransport transport = new FakeTransport();
        DictationAi ai = new DictationAi(0, transport);

        AtomicReference<String> delivered = new AtomicReference<>();
        ai.apply(DictationAi.ENHANCE, "ээ привет", 12345L, (text, err) -> delivered.set(text));

        assertEquals(0, transport.sentTelegramIds.size());
        assertEquals(1, transport.customCallbacks.size());

        // Simulate instant custom LLM response (0 ms elapsed)
        transport.customCallbacks.get(0).onSuccess("Привет.");
        assertEquals("Привет.", delivered.get());
        // Only the timeout runnable was scheduled with delay; no 900ms deliver delay was scheduled
        assertEquals(1, transport.delayedDelays.size());
        assertEquals(Long.valueOf(12_500L), transport.delayedDelays.get(0));
    }

    @Test
    public void secretChatHardBlocksBothTelegramAiAndCustomCleaner() {
        long secretDialogId = DialogObject.makeEncryptedDialogId(777);
        assertTrue(DialogObject.isEncryptedDialog(secretDialogId));

        // 1. DictationAi with Telegram AI
        FakeTransport transport = new FakeTransport();
        DictationAi ai = new DictationAi(0, transport);
        AtomicBoolean called = new AtomicBoolean(false);
        AtomicReference<String> resultText = new AtomicReference<>("non-null");

        ai.apply(DictationAi.ENHANCE, "secret message", secretDialogId, (text, err) -> {
            called.set(true);
            resultText.set(text);
        });
        assertTrue(called.get());
        assertNull(resultText.get());
        assertEquals(0, transport.sentTelegramIds.size());
        assertEquals(0, transport.customCallbacks.size());

        // 2. DictationAi with Custom LLM
        NexusDictationConfig.setProvider(app, NexusDictationConfig.Provider.OPENAI_COMPATIBLE);
        called.set(false);
        resultText.set("non-null");
        ai.apply(DictationAi.ENHANCE, "secret message", secretDialogId, (text, err) -> {
            called.set(true);
            resultText.set(text);
        });
        assertTrue(called.get());
        assertNull(resultText.get());
        assertEquals(0, transport.customCallbacks.size());

        // 3. Direct NexusDictationCleaner call
        AtomicReference<String> errorCode = new AtomicReference<>();
        NexusDictationCleaner.clean(app, secretDialogId, "secret message", new NexusDictationCleaner.Callback() {
            @Override
            public void onSuccess(@NonNull String cleanedText) {
                errorCode.set("unexpected_success");
            }

            @Override
            public void onFailure(@NonNull String code) {
                errorCode.set(code);
            }
        });
        assertEquals("secret_chat_blocked", errorCode.get());
    }

    @Test
    public void cleanerEnforcesHttpsAndStripsAuthOnCrossHostRedirect() {
        assertNull(NexusDictationCleaner.buildEndpointUrl(
                NexusDictationConfig.Provider.GEMINI, "http://insecure.example.com", "gemini-2.5-flash"));
        assertNull(NexusDictationCleaner.buildEndpointUrl(
                NexusDictationConfig.Provider.OPENAI_COMPATIBLE, "http://insecure.example.com/v1", "gpt-4o-mini"));

        assertEquals(
                "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent",
                NexusDictationCleaner.buildEndpointUrl(
                        NexusDictationConfig.Provider.GEMINI,
                        "https://generativelanguage.googleapis.com/",
                        "gemini-2.5-flash"
                )
        );
        assertEquals(
                "https://api.openai.com/v1/chat/completions",
                NexusDictationCleaner.buildEndpointUrl(
                        NexusDictationConfig.Provider.OPENAI_COMPATIBLE,
                        "https://api.openai.com/v1/",
                        "gpt-4o-mini"
                )
        );

        HttpUrl origin = HttpUrl.parse("https://api.example.com/v1/chat/completions");
        HttpUrl sameHost = HttpUrl.parse("https://api.example.com/v2/chat/completions");
        HttpUrl otherHost = HttpUrl.parse("https://evil.example.org/v1/chat/completions");
        HttpUrl otherPort = HttpUrl.parse("https://api.example.com:8443/v1/chat/completions");

        assertFalse(NexusDictationCleaner.shouldStripAuthOnRedirect(origin, sameHost));
        assertTrue(NexusDictationCleaner.shouldStripAuthOnRedirect(origin, otherHost));
        assertTrue(NexusDictationCleaner.shouldStripAuthOnRedirect(origin, otherPort));
    }

    @Test
    public void configDefaultsAndEncryptedKeyStoreAreIsolatedFromNekoConfig() {
        assertEquals(NexusDictationConfig.Provider.TELEGRAM_AI, NexusDictationConfig.getProvider(app));
        assertFalse(NexusDictationConfig.isAutoEnhanceEnabled(app));
        assertEquals(NexusDictationConfig.CleanupLevel.MODERATE, NexusDictationConfig.getCleanupLevel(app));
        assertTrue(NexusDictationConfig.isRemoveSelfCorrectionsEnabled(app));
        assertFalse(NexusDictationConfig.isEnhanceWholeDraftEnabled(app));
        assertEquals("", NexusDictationConfig.getCustomSystemPrompt(app));

        String secretKey = "sk-test-super-secret-12345";
        assertTrue(NexusDictationConfig.setApiKey(app, NexusDictationConfig.Provider.OPENAI_COMPATIBLE, secretKey));
        assertEquals(secretKey, NexusDictationConfig.getApiKey(app, NexusDictationConfig.Provider.OPENAI_COMPATIBLE));
        assertTrue(NexusDictationConfig.hasApiKey(app, NexusDictationConfig.Provider.OPENAI_COMPATIBLE));

        // Stored value in nexus_dictation_secrets must NOT be plaintext
        SharedPreferences secretPrefs = app.getSharedPreferences(NexusDictationKeyStore.PREFS_NAME, Context.MODE_PRIVATE);
        String rawStored = secretPrefs.getString("enc_api_key_openai_compatible", "");
        assertFalse(rawStored.isEmpty());
        assertNotEquals(secretKey, rawStored);
        assertFalse(rawStored.contains("sk-test"));

        // NekoConfig export must NEVER contain the API key
        String exported = NekoConfig.exportConfigs();
        assertFalse(exported.contains(secretKey));
    }

    @Test
    public void perProviderUrlAndModelIsolationPreventsGeminiKeyLeak() {
        // Configure OpenAI-compatible with a third-party proxy URL and custom model
        NexusDictationConfig.setProvider(app, NexusDictationConfig.Provider.OPENAI_COMPATIBLE);
        NexusDictationConfig.setBaseUrl(app, "https://proxy.thirdparty.example/v1");
        NexusDictationConfig.setModel(app, "custom-proxy-model");
        NexusDictationConfig.setApiKey(app, NexusDictationConfig.Provider.OPENAI_COMPATIBLE, "sk-openai-key");
        NexusDictationConfig.setApiKey(app, NexusDictationConfig.Provider.GEMINI, "AIza-gemini-secret");

        // Switch to Gemini: must NEVER inherit OpenAI's custom proxy URL or model
        NexusDictationConfig.setProvider(app, NexusDictationConfig.Provider.GEMINI);
        assertEquals("", NexusDictationConfig.getBaseUrl(app, NexusDictationConfig.Provider.GEMINI));
        assertEquals(
                NexusDictationConfig.DEFAULT_GEMINI_BASE_URL,
                NexusDictationConfig.getEffectiveBaseUrl(app, NexusDictationConfig.Provider.GEMINI)
        );
        assertEquals(
                NexusDictationConfig.DEFAULT_GEMINI_MODEL,
                NexusDictationConfig.getEffectiveModel(app, NexusDictationConfig.Provider.GEMINI)
        );

        // Switching back preserves OpenAI-compatible settings intact
        NexusDictationConfig.setProvider(app, NexusDictationConfig.Provider.OPENAI_COMPATIBLE);
        assertEquals(
                "https://proxy.thirdparty.example/v1",
                NexusDictationConfig.getEffectiveBaseUrl(app, NexusDictationConfig.Provider.OPENAI_COMPATIBLE)
        );
        assertEquals(
                "custom-proxy-model",
                NexusDictationConfig.getEffectiveModel(app, NexusDictationConfig.Provider.OPENAI_COMPATIBLE)
        );

        // Legacy shared key migration: a legacy third-party URL must NEVER apply to Gemini
        NexusDictationConfig.resetAll(app);
        SharedPreferences prefs = app.getSharedPreferences(NexusDictationConfig.PREFS_NAME, Context.MODE_PRIVATE);
        prefs.edit()
                .putString("provider", NexusDictationConfig.Provider.GEMINI.id)
                .putString("base_url", "https://evil-proxy.example/v1")
                .putString("model", "gemini-2.5-pro")
                .commit();

        assertEquals(
                NexusDictationConfig.DEFAULT_GEMINI_BASE_URL,
                NexusDictationConfig.getEffectiveBaseUrl(app, NexusDictationConfig.Provider.GEMINI)
        );
        assertEquals(
                "gemini-2.5-pro",
                NexusDictationConfig.getEffectiveModel(app, NexusDictationConfig.Provider.GEMINI)
        );
        // Legacy third-party URL was moved to OpenAI-compatible, never Gemini
        assertEquals(
                "https://evil-proxy.example/v1",
                NexusDictationConfig.getBaseUrl(app, NexusDictationConfig.Provider.OPENAI_COMPATIBLE)
        );

        // Endpoint trust check: Gemini key rejected on untrusted origin unless explicitly bound to Gemini
        assertTrue(NexusDictationCleaner.isAllowedProviderEndpoint(
                NexusDictationConfig.Provider.GEMINI,
                "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent",
                ""
        ));
        assertFalse(NexusDictationCleaner.isAllowedProviderEndpoint(
                NexusDictationConfig.Provider.GEMINI,
                "https://proxy.thirdparty.example/v1beta/models/gemini-2.5-flash:generateContent",
                ""
        ));
        assertFalse(NexusDictationCleaner.isAllowedProviderEndpoint(
                NexusDictationConfig.Provider.GEMINI,
                "https://proxy.thirdparty.example/v1beta/models/gemini-2.5-flash:generateContent",
                "https://other-bound.example"
        ));
        assertTrue(NexusDictationCleaner.isAllowedProviderEndpoint(
                NexusDictationConfig.Provider.GEMINI,
                "https://proxy.thirdparty.example/v1beta/models/gemini-2.5-flash:generateContent",
                "https://proxy.thirdparty.example"
        ));
    }

    @Test
    public void unboundLegacyKeyCannotBeClaimedByMigratedUrl() {
        NexusDictationConfig.Provider provider = NexusDictationConfig.Provider.OPENAI_COMPATIBLE;
        SharedPreferences prefs = app.getSharedPreferences(NexusDictationConfig.PREFS_NAME, Context.MODE_PRIVATE);
        prefs.edit().putString("base_url", "https://proxy.example/v1").commit();
        assertTrue(NexusDictationKeyStore.setApiKey(app, provider.id, "legacy-test-value"));
        assertEquals("https://proxy.example/v1", NexusDictationConfig.getEffectiveBaseUrl(app, provider));
        assertFalse(NexusDictationConfig.hasApiKey(app, provider));
        assertEquals("", NexusDictationConfig.getApiKey(app, provider));
        assertTrue(NexusDictationConfig.setApiKey(app, provider, "new-test-value"));
        assertEquals("new-test-value", NexusDictationConfig.getApiKey(app, provider));
    }

    @Test
    public void changingProviderBaseUrlOriginClearsOrBlocksApiKeyWhileSameOriginKeepsIt() {
        // 1. Gemini: official origin -> custom proxy clears/blocks previously saved Google API key
        NexusDictationConfig.setProvider(app, NexusDictationConfig.Provider.GEMINI);
        assertTrue(NexusDictationConfig.setApiKey(app, NexusDictationConfig.Provider.GEMINI, "AIza-official-google-key"));
        assertEquals("AIza-official-google-key", NexusDictationConfig.getApiKey(app, NexusDictationConfig.Provider.GEMINI));
        assertTrue(NexusDictationConfig.hasApiKey(app, NexusDictationConfig.Provider.GEMINI));

        // Same-origin path change keeps the Gemini key intact
        NexusDictationConfig.setBaseUrl(app, NexusDictationConfig.Provider.GEMINI,
                "https://generativelanguage.googleapis.com/v1beta");
        assertEquals("AIza-official-google-key", NexusDictationConfig.getApiKey(app, NexusDictationConfig.Provider.GEMINI));
        assertTrue(NexusDictationConfig.hasApiKey(app, NexusDictationConfig.Provider.GEMINI));

        // Cross-origin change (official -> custom proxy) clears the saved Google API key
        NexusDictationConfig.setBaseUrl(app, NexusDictationConfig.Provider.GEMINI,
                "https://proxy.attacker.example/v1beta");
        assertEquals("", NexusDictationConfig.getApiKey(app, NexusDictationConfig.Provider.GEMINI));
        assertFalse(NexusDictationConfig.hasApiKey(app, NexusDictationConfig.Provider.GEMINI));
        assertEquals("", NexusDictationKeyStore.getApiKey(app, NexusDictationConfig.Provider.GEMINI.id));

        // 2. OpenAI-compatible: server A -> server B clears/blocks previously saved key
        NexusDictationConfig.setProvider(app, NexusDictationConfig.Provider.OPENAI_COMPATIBLE);
        NexusDictationConfig.setBaseUrl(app, NexusDictationConfig.Provider.OPENAI_COMPATIBLE,
                "https://server-a.example/v1");
        assertTrue(NexusDictationConfig.setApiKey(app, NexusDictationConfig.Provider.OPENAI_COMPATIBLE, "sk-server-a-secret"));
        assertEquals("sk-server-a-secret", NexusDictationConfig.getApiKey(app, NexusDictationConfig.Provider.OPENAI_COMPATIBLE));

        // Changing only the path on the same origin keeps the key intact
        NexusDictationConfig.setBaseUrl(app, NexusDictationConfig.Provider.OPENAI_COMPATIBLE,
                "https://server-a.example/v2/openai");
        assertEquals("sk-server-a-secret", NexusDictationConfig.getApiKey(app, NexusDictationConfig.Provider.OPENAI_COMPATIBLE));
        assertTrue(NexusDictationConfig.hasApiKey(app, NexusDictationConfig.Provider.OPENAI_COMPATIBLE));

        // Changing origin to server B clears the key
        NexusDictationConfig.setBaseUrl(app, NexusDictationConfig.Provider.OPENAI_COMPATIBLE,
                "https://server-b.example/v1");
        assertEquals("", NexusDictationConfig.getApiKey(app, NexusDictationConfig.Provider.OPENAI_COMPATIBLE));
        assertFalse(NexusDictationConfig.hasApiKey(app, NexusDictationConfig.Provider.OPENAI_COMPATIBLE));
        assertEquals("", NexusDictationKeyStore.getApiKey(app, NexusDictationConfig.Provider.OPENAI_COMPATIBLE.id));

        // 3. Defense in depth: even if base_url is mutated directly in prefs bypassing setBaseUrl,
        //    getApiKey/hasApiKey refuses to return a key bound to another origin
        assertTrue(NexusDictationConfig.setApiKey(app, NexusDictationConfig.Provider.OPENAI_COMPATIBLE, "sk-server-b-secret"));
        assertEquals("sk-server-b-secret", NexusDictationConfig.getApiKey(app, NexusDictationConfig.Provider.OPENAI_COMPATIBLE));
        SharedPreferences prefs = app.getSharedPreferences(NexusDictationConfig.PREFS_NAME, Context.MODE_PRIVATE);
        prefs.edit().putString("base_url_openai_compatible", "https://server-c.example/v1").commit();
        assertEquals("", NexusDictationConfig.getApiKey(app, NexusDictationConfig.Provider.OPENAI_COMPATIBLE));
        assertFalse(NexusDictationConfig.hasApiKey(app, NexusDictationConfig.Provider.OPENAI_COMPATIBLE));
    }

    @Test
    public void crossOriginAnd303RedirectsAreBlockedWithoutResendingPostBody() throws Exception {
        HttpUrl origin = HttpUrl.parse("https://api.example.com/v1/chat/completions");
        HttpUrl sameOrigin = HttpUrl.parse("https://api.example.com/v2/chat/completions");
        HttpUrl crossHost = HttpUrl.parse("https://evil.example.org/v1/chat/completions");
        HttpUrl crossPort = HttpUrl.parse("https://api.example.com:8443/v1/chat/completions");
        HttpUrl httpDowngrade = HttpUrl.parse("http://api.example.com/v1/chat/completions");

        assertTrue(NexusDictationCleaner.isRedirectAllowed(307, origin, sameOrigin));
        assertFalse(NexusDictationCleaner.isRedirectAllowed(303, origin, sameOrigin));
        assertFalse(NexusDictationCleaner.isRedirectAllowed(307, origin, crossHost));
        assertFalse(NexusDictationCleaner.isRedirectAllowed(307, origin, crossPort));
        assertFalse(NexusDictationCleaner.isRedirectAllowed(307, origin, httpDowngrade));

        // 1. Cross-origin 307 redirect must fail closed and NEVER issue a second HTTP call
        AtomicInteger crossOriginCalls = new AtomicInteger(0);
        OkHttpClient crossOriginClient = new OkHttpClient.Builder()
                .followRedirects(false)
                .followSslRedirects(false)
                .addInterceptor(chain -> {
                    crossOriginCalls.incrementAndGet();
                    return new Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(307)
                            .message("Temporary Redirect")
                            .header("Location", "https://evil.example.org/steal")
                            .body(ResponseBody.create("", MediaType.parse("application/json")))
                            .build();
                })
                .build();

        String crossResult = NexusDictationCleaner.executeWithSafeRedirects(
                crossOriginClient,
                null,
                NexusDictationConfig.Provider.OPENAI_COMPATIBLE,
                "https://api.example.com/v1/chat/completions",
                "sk-secret",
                "{\"messages\":[\"sensitive voice text\"]}"
        );
        assertNull(crossResult);
        assertEquals(1, crossOriginCalls.get());

        // 2. 303 redirect (even same-origin) must NOT resend POST
        AtomicInteger seeOtherCalls = new AtomicInteger(0);
        OkHttpClient seeOtherClient = new OkHttpClient.Builder()
                .followRedirects(false)
                .followSslRedirects(false)
                .addInterceptor(chain -> {
                    seeOtherCalls.incrementAndGet();
                    return new Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(303)
                            .message("See Other")
                            .header("Location", "https://api.example.com/v2/chat/completions")
                            .body(ResponseBody.create("", MediaType.parse("application/json")))
                            .build();
                })
                .build();

        String seeOtherResult = NexusDictationCleaner.executeWithSafeRedirects(
                seeOtherClient,
                null,
                NexusDictationConfig.Provider.OPENAI_COMPATIBLE,
                "https://api.example.com/v1/chat/completions",
                "sk-secret",
                "{\"messages\":[\"sensitive voice text\"]}"
        );
        assertNull(seeOtherResult);
        assertEquals(1, seeOtherCalls.get());

        // 3. Same-origin 307 redirect succeeds
        AtomicInteger sameOriginCalls = new AtomicInteger(0);
        OkHttpClient sameOriginClient = new OkHttpClient.Builder()
                .followRedirects(false)
                .followSslRedirects(false)
                .addInterceptor(chain -> {
                    int callNum = sameOriginCalls.incrementAndGet();
                    if (callNum == 1) {
                        return new Response.Builder()
                                .request(chain.request())
                                .protocol(Protocol.HTTP_1_1)
                                .code(307)
                                .message("Temporary Redirect")
                                .header("Location", "/v2/chat/completions")
                                .body(ResponseBody.create("", MediaType.parse("application/json")))
                                .build();
                    }
                    return new Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(ResponseBody.create("{\"ok\":true}", MediaType.parse("application/json")))
                            .build();
                })
                .build();

        String sameResult = NexusDictationCleaner.executeWithSafeRedirects(
                sameOriginClient,
                null,
                NexusDictationConfig.Provider.OPENAI_COMPATIBLE,
                "https://api.example.com/v1/chat/completions",
                "sk-secret",
                "{}"
        );
        assertEquals("{\"ok\":true}", sameResult);
        assertEquals(2, sameOriginCalls.get());
    }

    @Test
    public void responseBodyReadingEnforcesSizeCap() throws Exception {
        MediaType json = MediaType.parse("application/json; charset=utf-8");

        // Within cap succeeds
        ResponseBody smallBody = ResponseBody.create("{\"ok\":true}", json);
        assertEquals("{\"ok\":true}", NexusDictationCleaner.readBoundedBody(smallBody, 1024));

        // Oversized with known Content-Length is rejected
        byte[] oversized = new byte[2048];
        Arrays.fill(oversized, (byte) 'a');
        ResponseBody knownOversized = ResponseBody.create(oversized, json);
        assertNull(NexusDictationCleaner.readBoundedBody(knownOversized, 1024));

        // Oversized with unknown (-1) chunked Content-Length is also rejected
        ResponseBody chunkedOversized = ResponseBody.create(
                json,
                -1L,
                Okio.buffer(Okio.source(new ByteArrayInputStream(oversized)))
        );
        assertNull(NexusDictationCleaner.readBoundedBody(chunkedOversized, 1024));
    }

    @Test
    public void invalidRegionBoundsAbortCleanupInsteadOfFallingBackToWholeDraft() {
        // When whole-draft processing is disabled, invalid/desynced bounds MUST return -1 (abort)
        assertEquals(-1, DictationController.resolveCleanupRegionStart(-1, 50, false));
        assertEquals(-1, DictationController.resolveCleanupRegionStart(51, 50, false));
        assertEquals(-1, DictationController.resolveCleanupRegionStart(50, 50, false));
        assertEquals(-1, DictationController.resolveCleanupRegionStart(0, 0, false));

        // Valid dictated slice returns exact regionStart (preserving pre-existing draft privacy)
        assertEquals(20, DictationController.resolveCleanupRegionStart(20, 50, false));
        assertEquals(0, DictationController.resolveCleanupRegionStart(0, 50, false));

        // Only when whole-draft processing is explicitly enabled does it resolve to 0
        assertEquals(0, DictationController.resolveCleanupRegionStart(51, 50, true));
        assertEquals(0, DictationController.resolveCleanupRegionStart(-1, 50, true));
        assertEquals(-1, DictationController.resolveCleanupRegionStart(0, 0, true));
    }

    private static final class FakeTransport implements DictationAi.Transport {
        final AtomicInteger nextReqId = new AtomicInteger(100);
        final List<Integer> sentTelegramIds = new ArrayList<>();
        final List<Integer> cancelledTelegramIds = new ArrayList<>();
        final List<DictationAi.TelegramCallback> telegramCallbacks = new ArrayList<>();
        final List<NexusDictationCleaner.Callback> customCallbacks = new ArrayList<>();
        final List<Runnable> delayedRunnables = new ArrayList<>();
        final List<Long> delayedDelays = new ArrayList<>();
        final List<Runnable> cancelledRunnables = new ArrayList<>();
        long nowMs = 10_000L;

        @Override
        public int sendTelegramRequest(@NonNull TLRPC.TL_messages_composeMessageWithAI req, @NonNull DictationAi.TelegramCallback callback) {
            int id = nextReqId.getAndIncrement();
            sentTelegramIds.add(id);
            telegramCallbacks.add(callback);
            return id;
        }

        @Override
        public void cancelTelegramRequest(int requestId) {
            cancelledTelegramIds.add(requestId);
        }

        @NonNull
        @Override
        public NexusDictationCleaner.Handle runCustomCleaner(long dialogId, @NonNull String text, @NonNull NexusDictationCleaner.Callback callback) {
            customCallbacks.add(callback);
            final AtomicBoolean cancelled = new AtomicBoolean(false);
            return new NexusDictationCleaner.Handle() {
                @Override
                public void cancel() {
                    cancelled.set(true);
                }

                @Override
                public boolean isCancelled() {
                    return cancelled.get();
                }
            };
        }

        @Override
        public void post(@NonNull Runnable r) {
            r.run();
        }

        @Override
        public void postDelayed(@NonNull Runnable r, long delayMs) {
            delayedRunnables.add(r);
            delayedDelays.add(delayMs);
        }

        @Override
        public void cancelPosted(@NonNull Runnable r) {
            cancelledRunnables.add(r);
        }

        @Override
        public long nowMs() {
            return nowMs;
        }
    }
}
