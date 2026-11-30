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

/** Encrypts Pixiv object/array payloads, including credentials and novel bodies, in Temporal history. */
public final class PixivPayloadCodec implements PayloadCodec {
    private static final ByteString ENCRYPTED = ByteString.copyFromUtf8("binary/encrypted-pixiv-v1");
    private static final ByteString JSON = ByteString.copyFromUtf8("json/plain");
    private static final int NONCE_LENGTH = 12;
    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    public PixivPayloadCodec(String masterKey) {
        if (masterKey == null || masterKey.length() < 16)
            throw new IllegalStateException("AI_CONFIG_MASTER_KEY must contain at least 16 characters");
        try {
            byte[] derived = MessageDigest.getInstance("SHA-256")
                    .digest(masterKey.getBytes(StandardCharsets.UTF_8));
            this.key = new SecretKeySpec(derived, "AES");
        } catch (Exception error) {
            throw new IllegalStateException("Cannot initialize Pixiv Temporal payload codec", error);
        }
    }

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

    @Override
    public List<Payload> decode(List<Payload> payloads) {
        List<Payload> result = new ArrayList<>(payloads.size());
        for (Payload payload : payloads) {
            if (!ENCRYPTED.equals(payload.getMetadataOrDefault("encoding", ByteString.EMPTY))) {
                result.add(payload); continue;
            }
            try {
                byte[] data = payload.getData().toByteArray();
                if (data.length < NONCE_LENGTH + 16) throw new IllegalArgumentException("Invalid encrypted payload");
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, data, 0, NONCE_LENGTH));
                result.add(Payload.parseFrom(cipher.doFinal(data, NONCE_LENGTH, data.length - NONCE_LENGTH)));
            } catch (Exception error) { throw new PayloadCodecException(error); }
        }
        return result;
    }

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
