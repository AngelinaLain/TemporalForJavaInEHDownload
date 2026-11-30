"""AES-GCM codec shared with main-pixiv; hides token and novel JSON in Temporal history."""

from __future__ import annotations

import hashlib
import os
from collections.abc import Iterable

from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from temporalio.api.common.v1 import Payload
from temporalio.converter import PayloadCodec

ENCODING = b"binary/encrypted-pixiv-v1"


class PixivPayloadCodec(PayloadCodec):
    def __init__(self, master_key: str) -> None:
        if len(master_key) < 16:
            raise ValueError("AI_CONFIG_MASTER_KEY must contain at least 16 characters")
        self.cipher = AESGCM(hashlib.sha256(master_key.encode("utf-8")).digest())

    async def encode(self, payloads: Iterable[Payload]) -> list[Payload]:
        result = []
        for payload in payloads:
            if payload.metadata.get("encoding") != b"json/plain" or not payload.data.lstrip().startswith((b"{", b"[")):
                result.append(payload)
                continue
            nonce = os.urandom(12)
            result.append(Payload(metadata={"encoding": ENCODING},
                                  data=nonce + self.cipher.encrypt(nonce, payload.SerializeToString(), None)))
        return result

    async def decode(self, payloads: Iterable[Payload]) -> list[Payload]:
        result = []
        for payload in payloads:
            if payload.metadata.get("encoding") != ENCODING:
                result.append(payload)
                continue
            if len(payload.data) < 28:
                raise ValueError("Invalid Pixiv encrypted payload")
            plain = self.cipher.decrypt(payload.data[:12], payload.data[12:], None)
            result.append(Payload.FromString(plain))
        return result
