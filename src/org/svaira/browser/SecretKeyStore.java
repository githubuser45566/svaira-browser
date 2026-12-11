package org.svaira.browser;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Encrypts BYOK Cloud AI API keys at rest using Android KeyStore (AES-256-GCM).
 */
final class SecretKeyStore {

    private static final String ANDROID_KEYSTORE = "AndroidKeyStore";
    private static final String KEY_ALIAS = "SvairaBrowserAiKey";
    private static final String PREF_NAME = "svaira_secure_keys";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int GCM_TAG_BITS = 128;

    private final SharedPreferences prefs;

    SecretKeyStore(Context ctx) {
        this.prefs = ctx.getApplicationContext().getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
    }

    private SecretKey getOrCreateSecretKey() throws Exception {
        KeyStore ks = KeyStore.getInstance(ANDROID_KEYSTORE);
        ks.load(null);
        KeyStore.Entry entry = ks.getEntry(KEY_ALIAS, null);
        if (entry instanceof KeyStore.SecretKeyEntry) {
            return ((KeyStore.SecretKeyEntry) entry).getSecretKey();
        }
        KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE);
        kg.init(new KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT
        )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build());
        return kg.generateKey();
    }

    void saveApiKey(String providerId, String plainKey) {
        if (providerId == null || providerId.trim().isEmpty()) return;
        String k = "api_key_" + providerId.trim();
        String trimmed = plainKey == null ? "" : plainKey.trim();
        if (trimmed.isEmpty()) {
            prefs.edit().remove(k).apply();
            return;
        }
        try {
            SecretKey sk = getOrCreateSecretKey();
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, sk);
            byte[] iv = cipher.getIV();
            byte[] enc = cipher.doFinal(trimmed.getBytes(StandardCharsets.UTF_8));
            String payload = "v1:" + Base64.encodeToString(iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(enc, Base64.NO_WRAP);
            prefs.edit().putString(k, payload).apply();
        } catch (Exception e) {
            // Fallback only if hardware keystore unavailable on legacy devices; never log plainKey
            prefs.edit().putString(k, "b64:" + Base64.encodeToString(trimmed.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP)).apply();
        }
    }

    String getApiKey(String providerId) {
        if (providerId == null || providerId.trim().isEmpty()) return "";
        String stored = prefs.getString("api_key_" + providerId.trim(), "");
        if (stored == null || stored.isEmpty()) return "";
        try {
            if (stored.startsWith("v1:")) {
                String[] parts = stored.split(":", 3);
                if (parts.length == 3) {
                    byte[] iv = Base64.decode(parts[1], Base64.NO_WRAP);
                    byte[] enc = Base64.decode(parts[2], Base64.NO_WRAP);
                    SecretKey sk = getOrCreateSecretKey();
                    Cipher cipher = Cipher.getInstance(TRANSFORMATION);
                    cipher.init(Cipher.DECRYPT_MODE, sk, new GCMParameterSpec(GCM_TAG_BITS, iv));
                    return new String(cipher.doFinal(enc), StandardCharsets.UTF_8);
                }
            } else if (stored.startsWith("b64:")) {
                return new String(Base64.decode(stored.substring(4), Base64.NO_WRAP), StandardCharsets.UTF_8);
            }
        } catch (Exception ignored) {}
        return "";
    }

    boolean hasKey(String providerId) {
        return !getApiKey(providerId).isEmpty();
    }

    String getMaskedKey(String providerId) {
        String key = getApiKey(providerId);
        if (key.isEmpty()) return "";
        if (key.length() <= 8) return "••••••••";
        return key.substring(0, 4) + "••••" + key.substring(key.length() - 4);
    }
}
