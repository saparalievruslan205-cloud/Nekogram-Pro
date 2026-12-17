package tw.nekomimi.nekogram.nexus.dictation;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.text.TextUtils;
import android.util.Base64;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Stores API keys for custom dictation LLM providers encrypted with AES-GCM backed by
 * Android Keystore in a dedicated {@link SharedPreferences} file completely isolated from
 * {@code NekoConfig} (never exported in backups, never logged).
 */
public final class NexusDictationKeyStore {

    public static final String PREFS_NAME = "nexus_dictation_secrets";

    private static final String ANDROID_KEYSTORE = "AndroidKeyStore";
    private static final String KEY_ALIAS = "nexus_dictation_aes_gcm_key_v1";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int GCM_IV_LENGTH_BYTES = 12;
    private static final int GCM_TAG_LENGTH_BITS = 128;
    private static final String KEY_PREFIX = "enc_api_key_";

    private static volatile SecretKey testSecretKey;

    private NexusDictationKeyStore() {
    }

    @VisibleForTesting
    static void setTestSecretKeyForTesting(@Nullable SecretKey secretKey) {
        testSecretKey = secretKey;
    }

    public static boolean setApiKey(@Nullable Context context, @NonNull String providerId, @Nullable String apiKey) {
        if (context == null || TextUtils.isEmpty(providerId)) {
            return false;
        }
        String prefKey = prefKeyFor(providerId);
        SharedPreferences prefs = getPrefs(context);
        if (apiKey == null || apiKey.trim().isEmpty()) {
            prefs.edit().remove(prefKey).apply();
            return true;
        }
        String trimmed = apiKey.trim();
        try {
            SecretKey key = getOrCreateSecretKey();
            if (key == null) {
                return false;
            }
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key);
            byte[] iv = cipher.getIV();
            if (iv == null || iv.length != GCM_IV_LENGTH_BYTES) {
                return false;
            }
            byte[] encrypted = cipher.doFinal(trimmed.getBytes(StandardCharsets.UTF_8));
            byte[] combined = new byte[iv.length + encrypted.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(encrypted, 0, combined, iv.length, encrypted.length);
            String encoded = Base64.encodeToString(combined, Base64.NO_WRAP);
            prefs.edit().putString(prefKey, encoded).apply();
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    @NonNull
    public static String getApiKey(@Nullable Context context, @NonNull String providerId) {
        if (context == null || TextUtils.isEmpty(providerId)) {
            return "";
        }
        String encoded = getPrefs(context).getString(prefKeyFor(providerId), null);
        if (TextUtils.isEmpty(encoded)) {
            return "";
        }
        try {
            byte[] combined = Base64.decode(encoded, Base64.NO_WRAP);
            if (combined.length <= GCM_IV_LENGTH_BYTES) {
                return "";
            }
            SecretKey key = getExistingSecretKey();
            if (key == null) {
                return "";
            }
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            GCMParameterSpec spec = new GCMParameterSpec(GCM_TAG_LENGTH_BITS, combined, 0, GCM_IV_LENGTH_BYTES);
            cipher.init(Cipher.DECRYPT_MODE, key, spec);
            byte[] plain = cipher.doFinal(combined, GCM_IV_LENGTH_BYTES, combined.length - GCM_IV_LENGTH_BYTES);
            return new String(plain, StandardCharsets.UTF_8).trim();
        } catch (Throwable ignored) {
            return "";
        }
    }

    public static boolean hasApiKey(@Nullable Context context, @NonNull String providerId) {
        return !getApiKey(context, providerId).isEmpty();
    }

    public static void clearApiKey(@Nullable Context context, @NonNull String providerId) {
        if (context == null || TextUtils.isEmpty(providerId)) {
            return;
        }
        getPrefs(context).edit().remove(prefKeyFor(providerId)).apply();
    }

    public static void clearAll(@Nullable Context context) {
        if (context == null) {
            return;
        }
        getPrefs(context).edit().clear().apply();
    }

    private static SharedPreferences getPrefs(@NonNull Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    private static String prefKeyFor(@NonNull String providerId) {
        return KEY_PREFIX + providerId;
    }

    @Nullable
    private static SecretKey getExistingSecretKey() throws Exception {
        SecretKey override = testSecretKey;
        if (override != null) {
            return override;
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return null;
        }
        KeyStore keyStore = KeyStore.getInstance(ANDROID_KEYSTORE);
        keyStore.load(null);
        KeyStore.Entry entry = keyStore.getEntry(KEY_ALIAS, null);
        if (entry instanceof KeyStore.SecretKeyEntry) {
            return ((KeyStore.SecretKeyEntry) entry).getSecretKey();
        }
        return null;
    }

    @Nullable
    private static SecretKey getOrCreateSecretKey() throws Exception {
        SecretKey existing = getExistingSecretKey();
        if (existing != null) {
            return existing;
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return null;
        }
        KeyGenerator keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE);
        KeyGenParameterSpec spec = new KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT
        )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build();
        keyGenerator.init(spec);
        return keyGenerator.generateKey();
    }
}
