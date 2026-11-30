package com.checker.config;

import com.checker.common.temporal.pixiv.PixivCrawlActivity;
import com.google.protobuf.ByteString;
import io.temporal.api.common.v1.Payload;
import io.temporal.common.converter.DefaultDataConverter;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

class PixivPayloadCodecTest {
    private static final String KEY = "a-test-master-key-which-is-long-enough";

    @Test
    void encryptsCredentialsAndBodiesButKeepsNotificationStringsCompatible() {
        var converter = DefaultDataConverter.newDefaultInstance();
        var codec = new PixivPayloadCodec(KEY);
        var request = converter.toPayload(new PixivCrawlActivity.VerifyRequest("private-refresh-token")).orElseThrow();
        var encrypted = codec.encode(List.of(request)).get(0);
        assertEquals("binary/encrypted-pixiv-v1", encrypted.getMetadataOrThrow("encoding").toStringUtf8());
        assertFalse(encrypted.getData().toStringUtf8().contains("private-refresh-token"));
        assertEquals(request, codec.decode(List.of(encrypted)).get(0));
        assertThrows(RuntimeException.class, () -> new PixivPayloadCodec("another-master-key-long-enough")
                .decode(List.of(encrypted)));

        var alert = converter.toPayload("Pixiv IP blocked").orElseThrow();
        assertEquals(alert, codec.encode(List.of(alert)).get(0));
    }

    @Test
    void readsPythonWorkerCiphertext() {
        // Produced by Python temporalio Payload.SerializeToString() and cryptography AESGCM.
        byte[] data = Base64.getDecoder().decode(
                "AAECAwQFBgcICQoLMUi7JBd+7uumvEpEtrnJ2FEiVpkXZWBRr0HxZY35r5V3t0mOzHtWwwGVGwMU/qvvkMjUphEBCGDj1jsSQe6T7I9MAAzvp+8=");
        Payload encrypted = Payload.newBuilder().putMetadata("encoding", ByteString.copyFromUtf8("binary/encrypted-pixiv-v1"))
                .setData(ByteString.copyFrom(data)).build();
        Payload plain = new PixivPayloadCodec(KEY).decode(List.of(encrypted)).get(0);
        assertEquals("{\"refresh_token\":\"synthetic\"}", plain.getData().toStringUtf8());
    }
}
