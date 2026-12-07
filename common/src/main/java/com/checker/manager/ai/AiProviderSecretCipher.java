package com.checker.manager.ai;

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

/** 使用应用主密钥加解密供应商密钥，让数据库无需保存明文 API Key。 */
@Component
public class AiProviderSecretCipher {
    private static final int NONCE_LENGTH = 12;
    private final String masterKey;
    private final SecureRandom secureRandom = new SecureRandom();

    /**
     * 保存应用主密钥，实际使用的加密密钥在加解密时派生。
     *
     * @param masterKey 应用主密钥，缺失时按空串处理，加解密前会再校验长度
     */
    public AiProviderSecretCipher(@Value("${ai.config.master-key:}") String masterKey) {
        this.masterKey = masterKey == null ? "" : masterKey;
    }

    /**
     * 使用随机加密参数保护供应商密钥，返回可存入数据库的密文。
     *
     * @param plaintext 明文密钥，为空时直接返回 {@code null}
     * @return Base64 编码的随机数与密文拼接结果，明文为空时返回 {@code null}
     * @throws IllegalStateException 主密钥未配置或长度不足 16 个字符，以及加密过程失败时抛出
     */
    public String encrypt(String plaintext) {
        if (plaintext == null || plaintext.isBlank()) return null;
        requireMasterKey();
        try {
            byte[] nonce = new byte[NONCE_LENGTH];
            secureRandom.nextBytes(nonce);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key(), new GCMParameterSpec(128, nonce));
            byte[] ciphertext = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(ByteBuffer.allocate(nonce.length + ciphertext.length)
                    .put(nonce).put(ciphertext).array());
        } catch (Exception exception) {
            throw new IllegalStateException("AI API Key 加密失败", exception);
        }
    }

    /**
     * 校验并解开已保存的密文，供服务端发起模型请求时使用。
     *
     * @param encrypted Base64 编码的密文，为空时直接返回 {@code null}
     * @return 解出的明文密钥，密文为空时返回 {@code null}
     * @throws IllegalStateException 主密钥未配置、密文格式错误或解密失败时抛出
     */
    public String decrypt(String encrypted) {
        if (encrypted == null || encrypted.isBlank()) return null;
        requireMasterKey();
        try {
            byte[] payload = Base64.getDecoder().decode(encrypted);
            if (payload.length <= NONCE_LENGTH) throw new IllegalArgumentException("密文格式不正确");
            byte[] nonce = new byte[NONCE_LENGTH];
            byte[] ciphertext = new byte[payload.length - NONCE_LENGTH];
            System.arraycopy(payload, 0, nonce, 0, nonce.length);
            System.arraycopy(payload, nonce.length, ciphertext, 0, ciphertext.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, nonce));
            return new String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8);
        } catch (Exception exception) {
            throw new IllegalStateException("AI API Key 解密失败，请检查 AI_CONFIG_MASTER_KEY", exception);
        }
    }

    /** 从主密钥派生固定长度的加密密钥。 */
    private SecretKeySpec key() throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(masterKey.getBytes(StandardCharsets.UTF_8));
        return new SecretKeySpec(digest, "AES");
    }

    /** 检查主密钥是否满足要求，缺失时拒绝把密钥以不安全方式保存。 */
    private void requireMasterKey() {
        if (masterKey.length() < 16) {
            throw new IllegalStateException("保存 API Key 前必须配置至少 16 个字符的 AI_CONFIG_MASTER_KEY");
        }
    }
}
