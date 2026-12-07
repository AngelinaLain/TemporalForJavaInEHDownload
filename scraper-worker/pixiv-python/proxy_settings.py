"""Read encrypted Pixiv proxy settings from Redis without restarting the worker."""

import base64
import hashlib
import threading
import time
from urllib.parse import urlparse

from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from temporalio.exceptions import ApplicationError

SETTINGS_KEY = "pixiv:proxy:settings:v1"


class ProxySettings:
    def __init__(self, redis_client, master_key: str, fallback_url: str = "",
                 fallback_username: str = "", fallback_password: str = "", refresh_seconds: float = 2.0):
        self.redis = redis_client
        self.cipher = AESGCM(hashlib.sha256(master_key.encode("utf-8")).digest())
        self.fallback = (fallback_url, fallback_username, fallback_password)
        self.refresh_seconds = refresh_seconds
        self.lock = threading.RLock()
        self.refresh_at = 0.0
        self.cached = self.fallback

    def current(self) -> tuple[str, str, str]:
        with self.lock:
            now = time.monotonic()
            if now >= self.refresh_at:
                values = self.redis.hgetall(SETTINGS_KEY)
                if values:
                    def value(name: str) -> str:
                        raw = values.get(name.encode(), values.get(name, b""))
                        return raw.decode("utf-8") if isinstance(raw, bytes) else str(raw or "")

                    encrypted = value("password_ciphertext")
                    password = ""
                    if encrypted:
                        data = base64.b64decode(encrypted, validate=True)
                        password = self.cipher.decrypt(data[:12], data[12:], None).decode("utf-8")
                    self.cached = (value("url"), value("username"), password)
                else:
                    self.cached = self.fallback
                self.refresh_at = now + self.refresh_seconds
            url, username, password = self.cached
            if not url:
                raise ApplicationError("Configure the Pixiv HTTP proxy in admin settings",
                                       type="ProxyNotConfigured", non_retryable=True)
            parsed = urlparse(url)
            if parsed.scheme != "http" or not parsed.hostname or not parsed.port:
                raise ApplicationError("Invalid Pixiv HTTP proxy settings", type="ProxyInvalid",
                                       non_retryable=True)
            return url, username, password
