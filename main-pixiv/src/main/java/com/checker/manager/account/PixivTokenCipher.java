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

/**
 * Pixiv token 的 AES-GCM 加解密器。
 *
 * <p>密钥派生与 nonce 布局沿用现有 AI 配置密文方案：主密钥经 SHA-256 派生 256 位密钥，
 * 密文前 12 字节为随机 nonce。</p>
 */
@Component
public class PixivTokenCipher {
    /** AES-256 加密密钥。 */
    private final SecretKeySpec key;
    /** 生成 nonce 的安全随机源。 */
    private final SecureRandom random = new SecureRandom();

    /**
     * 构造加解密器并校验主密钥长度。
     *
     * @param masterKey 主密钥，长度至少 16 个字符
     * @throws IllegalStateException 主密钥缺失、过短或算法初始化失败时抛出
     */
    public PixivTokenCipher(@Value("${ai.config.master-key:}") String masterKey) {
        if (masterKey == null || masterKey.length() < 16) {
            throw new IllegalStateException("AI_CONFIG_MASTER_KEY 长度不能少于 16 个字符");
        }
        try {
            key = new SecretKeySpec(MessageDigest.getInstance("SHA-256")
                    .digest(masterKey.getBytes(StandardCharsets.UTF_8)), "AES");
        } catch (Exception e) {
            throw new IllegalStateException("无法初始化 Pixiv token 加密器", e);
        }
    }

    /** Bind the Python worker's encrypted JSON to this run and chapter. */
    public byte[] decryptChapter(byte[] data, String redisKey) {
        if (data == null || data.length < 28) throw new IllegalStateException("系列暂存章节缺失或已过期");
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, data, 0, 12));
            cipher.updateAAD(redisKey.getBytes(StandardCharsets.UTF_8));
            return cipher.doFinal(data, 12, data.length - 12);
        } catch (Exception e) {
            throw new IllegalStateException("系列暂存章节校验失败", e);
        }
    }

    /**
     * 加密 refresh token，输出 nonce 与密文拼接后的 Base64 字符串。
     *
     * @param token refresh token 明文
     * @return Base64 编码的密文
     * @throws IllegalArgumentException token 为空时抛出
     * @throws IllegalStateException    加密失败时抛出
     */
    public String encrypt(String token) {
        if (token == null || token.isBlank()) throw new IllegalArgumentException("refresh token 不能为空");
        try {
            byte[] nonce = new byte[12];
            random.nextBytes(nonce);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, nonce));
            byte[] data = cipher.doFinal(token.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(ByteBuffer.allocate(nonce.length + data.length).put(nonce).put(data).array());
        } catch (Exception e) {
            throw new IllegalStateException("无法加密 Pixiv token", e);
        }
    }

    /**
     * 解密 Base64 密文，还原 refresh token 明文。
     *
     * @param value Base64 编码的密文
     * @return refresh token 明文
     * @throws IllegalStateException 密文非法、主密钥不匹配或解密失败时抛出
     */
    public String decrypt(String value) {
        try {
            byte[] data = Base64.getDecoder().decode(value);
            if (data.length < 29) throw new IllegalArgumentException("加密后的 token 无效");
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, data, 0, 12));
            return new String(cipher.doFinal(data, 12, data.length - 12), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("无法解密 Pixiv token，请检查 AI_CONFIG_MASTER_KEY", e);
        }
    }
}
