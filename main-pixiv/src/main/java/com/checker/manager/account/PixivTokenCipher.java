package com.checker.manager.account;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/** Uses the same key derivation and nonce layout as the existing AI configuration cipher. */
@Component
public class PixivTokenCipher {
    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    public PixivTokenCipher(@Value("${ai.config.master-key:}") String masterKey) {
        if (masterKey == null || masterKey.length() < 16) {
            throw new IllegalStateException("AI_CONFIG_MASTER_KEY must contain at least 16 characters");
        }
        try {
            key = new SecretKeySpec(MessageDigest.getInstance("SHA-256")
                    .digest(masterKey.getBytes(StandardCharsets.UTF_8)), "AES");
        } catch (Exception e) {
            throw new IllegalStateException("Cannot initialize Pixiv token encryption", e);
        }
    }

    public String encrypt(String token) {
        if (token == null || token.isBlank()) throw new IllegalArgumentException("refresh token is required");
        try {
            byte[] nonce = new byte[12];
            random.nextBytes(nonce);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, nonce));
            byte[] data = cipher.doFinal(token.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(ByteBuffer.allocate(nonce.length + data.length).put(nonce).put(data).array());
        } catch (Exception e) {
            throw new IllegalStateException("Cannot encrypt Pixiv token", e);
        }
    }

    public String decrypt(String value) {
        try {
            byte[] data = Base64.getDecoder().decode(value);
            if (data.length < 29) throw new IllegalArgumentException("Invalid encrypted token");
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, data, 0, 12));
            return new String(cipher.doFinal(data, 12, data.length - 12), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("Cannot decrypt Pixiv token; check AI_CONFIG_MASTER_KEY", e);
        }
    }
}
