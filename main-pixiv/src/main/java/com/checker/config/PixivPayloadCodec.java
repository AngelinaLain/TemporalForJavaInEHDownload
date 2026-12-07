package com.checker.config;

import com.google.protobuf.ByteString;
import io.temporal.api.common.v1.Payload;
import io.temporal.payload.codec.PayloadCodec;
import io.temporal.payload.codec.PayloadCodecException;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;

/**
 * Pixiv Temporal 载荷编解码器，对写入 Temporal 历史的 Pixiv 对象/数组载荷做加密。
 *
 * <p>仅加密 JSON 编码的对象与数组载荷（含账号凭据、小说正文），字符串等其它载荷原样透传。</p>
 */
public final class PixivPayloadCodec implements PayloadCodec {
    /** 加密载荷的编码标识，写入 Payload 元数据。 */
    private static final ByteString ENCRYPTED = ByteString.copyFromUtf8("binary/encrypted-pixiv-v1");
    /** 原始 JSON 载荷的编码标识。 */
    private static final ByteString JSON = ByteString.copyFromUtf8("json/plain");
    /** AES-GCM 的 nonce 长度（字节）。 */
    private static final int NONCE_LENGTH = 12;
    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    /**
     * 使用主密钥构造编解码器，密钥经 SHA-256 派生为 AES 密钥。
     *
     * @param masterKey 主密钥，长度不得少于 16 个字符
     * @throws IllegalStateException 主密钥为空或长度不足，或 AES 初始化失败时抛出
     */
    public PixivPayloadCodec(String masterKey) {
        if (masterKey == null || masterKey.length() < 16)
            throw new IllegalStateException("AI_CONFIG_MASTER_KEY 至少需要 16 个字符");
        try {
            byte[] derived = MessageDigest.getInstance("SHA-256")
                    .digest(masterKey.getBytes(StandardCharsets.UTF_8));
            this.key = new SecretKeySpec(derived, "AES");
        } catch (Exception error) {
            throw new IllegalStateException("无法初始化 Pixiv Temporal 载荷编解码器", error);
        }
    }

    /**
     * 加密单次请求中的对象/数组载荷，其余载荷原样返回。
     *
     * @param payloads 待编码的载荷列表
     * @return 编码后的载荷列表，与原列表顺序一致
     * @throws PayloadCodecException 加密过程失败时抛出
     */
    @Override
    public List<Payload> encode(List<Payload> payloads) {
        List<Payload> result = new ArrayList<>(payloads.size());
        for (Payload payload : payloads) {
            if (!isObject(payload)) { result.add(payload); continue; }
            try {
                byte[] nonce = new byte[NONCE_LENGTH];
                random.nextBytes(nonce);
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, nonce));
                byte[] encrypted = cipher.doFinal(payload.toByteArray());
                result.add(Payload.newBuilder().putMetadata("encoding", ENCRYPTED)
                        .setData(ByteString.copyFrom(ByteBuffer.allocate(nonce.length + encrypted.length)
                                .put(nonce).put(encrypted).array())).build());
            } catch (Exception error) { throw new PayloadCodecException(error); }
        }
        return result;
    }

    /**
     * 解密已加密载荷，非本编解码器产生的载荷原样返回。
     *
     * @param payloads 待解码的载荷列表
     * @return 解码后的载荷列表，与原列表顺序一致
     * @throws PayloadCodecException 载荷长度不足或解密失败时抛出
     */
    @Override
    public List<Payload> decode(List<Payload> payloads) {
        List<Payload> result = new ArrayList<>(payloads.size());
        for (Payload payload : payloads) {
            if (!ENCRYPTED.equals(payload.getMetadataOrDefault("encoding", ByteString.EMPTY))) {
                result.add(payload); continue;
            }
            try {
                byte[] data = payload.getData().toByteArray();
                if (data.length < NONCE_LENGTH + 16) throw new IllegalArgumentException("加密载荷格式非法");
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, data, 0, NONCE_LENGTH));
                result.add(Payload.parseFrom(cipher.doFinal(data, NONCE_LENGTH, data.length - NONCE_LENGTH)));
            } catch (Exception error) { throw new PayloadCodecException(error); }
        }
        return result;
    }

    /**
     * 判断载荷是否为 JSON 编码的对象或数组。
     *
     * @param payload 待判断的载荷
     * @return 为 JSON 对象或数组时返回 {@code true}
     */
    private boolean isObject(Payload payload) {
        if (!JSON.equals(payload.getMetadataOrDefault("encoding", ByteString.EMPTY))) return false;
        byte[] data = payload.getData().toByteArray();
        for (byte character : data) {
            if (character == ' ' || character == '\n' || character == '\t' || character == '\r') continue;
            return character == '{' || character == '[';
        }
        return false;
    }
}
