package app.replydraft.ime;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.Map;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

final class LocalSettings {
    private static final String ALIAS = "replydraft-api-key";
    private final SharedPreferences preferences;

    LocalSettings(Context context) {
        preferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    Configuration configuration() {
        Map<String, ?> values = preferences.getAll();
        String base = (String) values.get("api_base");
        String model = (String) values.get("model");
        return new Configuration(base == null ? OpenAiTutor.OFFICIAL_BASE : base,
            model == null ? "" : model, (String) values.get("api_key"), (String) values.get("api_key_iv"));
    }

    void save(String apiBase, String model, String apiKey) throws GeneralSecurityException {
        SharedPreferences.Editor change = preferences.edit().putString("api_base", apiBase).putString("model", model);
        if (!apiKey.isEmpty()) {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, secretKey(true));
            change.putString("api_key", encode(cipher.doFinal(apiKey.getBytes(StandardCharsets.UTF_8))));
            change.putString("api_key_iv", encode(cipher.getIV()));
        } else if (!configuration().apiBase.equals(apiBase)) {
            change.remove("api_key").remove("api_key_iv");
        }
        commit(change);
    }

    void clearKey() throws GeneralSecurityException {
        commit(preferences.edit().remove("api_key").remove("api_key_iv"));
    }

    private static void commit(SharedPreferences.Editor change) throws GeneralSecurityException {
        if (!change.commit()) {
            throw new GeneralSecurityException("Could not save settings");
        }
    }

    static final class Configuration {
        final String apiBase;
        final String model;
        private final String encryptedKey;
        private final String keyIv;

        Configuration(String apiBase, String model, String encryptedKey, String keyIv) {
            this.apiBase = apiBase;
            this.model = model;
            this.encryptedKey = encryptedKey;
            this.keyIv = keyIv;
        }

        boolean hasKey() {
            return encryptedKey != null && keyIv != null;
        }

        String apiKey() throws GeneralSecurityException {
            if (!hasKey()) {
                return "";
            }
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, secretKey(false), new GCMParameterSpec(128,
                Base64.decode(keyIv, Base64.DEFAULT)));
            return new String(cipher.doFinal(Base64.decode(encryptedKey, Base64.DEFAULT)), StandardCharsets.UTF_8);
        }
    }

    private static String encode(byte[] data) {
        return Base64.encodeToString(data, Base64.NO_WRAP);
    }

    private static SecretKey secretKey(boolean create) throws GeneralSecurityException {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        try {
            store.load(null);
        } catch (java.io.IOException error) {
            throw new GeneralSecurityException(error);
        }
        SecretKey key = (SecretKey) store.getKey(ALIAS, null);
        if (key != null) {
            return key;
        }
        if (!create) {
            throw new GeneralSecurityException("Android Keystore key unavailable");
        }
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,
            KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build());
        return generator.generateKey();
    }
}
