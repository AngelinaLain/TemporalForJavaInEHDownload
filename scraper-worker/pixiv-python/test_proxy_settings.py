import base64
import hashlib
import unittest

from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from temporalio.exceptions import ApplicationError

from proxy_settings import ProxySettings
from worker import PixivClientManager


class FakeRedis:
    def __init__(self):
        self.values = {}

    def hgetall(self, key):
        return self.values


class FakeApi:
    def __init__(self, **kwargs):
        self.kwargs = kwargs
        self.access_token = None

    def auth(self, refresh_token):
        self.access_token = "access"
        return {"response": {"user": {"id": 1, "name": "author"}}}


class ProxySettingsTest(unittest.TestCase):
    def test_encrypted_update_replaces_cached_pixiv_client(self):
        redis = FakeRedis()
        key = "test-master-key-long-enough"
        settings = ProxySettings(redis, key, refresh_seconds=0)
        manager = PixivClientManager(api_factory=FakeApi, settings=settings)
        with self.assertRaises(ApplicationError):
            manager.get("refresh-token")

        nonce = b"0123456789ab"
        cipher = AESGCM(hashlib.sha256(key.encode()).digest())
        redis.values = {
            b"url": b"http://10.10.10.32:7893",
            b"username": b"reader",
            b"password_ciphertext": base64.b64encode(nonce + cipher.encrypt(nonce, b"first-secret", None)),
        }
        first = manager.get("refresh-token")[0]
        self.assertEqual("http://reader:first-secret@10.10.10.32:7893", first.kwargs["proxies"]["https"])
        self.assertIs(first, manager.get("refresh-token")[0])

        redis.values[b"url"] = b"http://10.10.10.33:7893"
        second = manager.get("refresh-token")[0]
        self.assertIsNot(first, second)
        self.assertEqual("http://reader:first-secret@10.10.10.33:7893", second.kwargs["proxies"]["https"])


if __name__ == "__main__":
    unittest.main()
