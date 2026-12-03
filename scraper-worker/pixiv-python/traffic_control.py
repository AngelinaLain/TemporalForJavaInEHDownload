"""Live Pixiv request limits shared with the admin settings page through Redis."""

from contextlib import contextmanager
import threading
import time


SETTINGS_KEY = "pixiv:traffic:settings:v1"


class TrafficController:
    def __init__(self, redis_client, refresh_seconds: float = 2.0):
        self.redis = redis_client
        self.refresh_seconds = refresh_seconds
        self.condition = threading.Condition()
        self.requests_per_minute = 12
        self.max_concurrent = 1
        self.active = 0
        self.next_request_at = 0.0
        self.refresh_at = 0.0

    def _refresh(self, now: float) -> None:
        values = self.redis.hgetall(SETTINGS_KEY)

        def setting(name: str, fallback: int, maximum: int) -> int:
            raw = values.get(name.encode(), values.get(name))
            try:
                value = int(raw)
                return value if 1 <= value <= maximum else fallback
            except (TypeError, ValueError):
                return fallback

        self.requests_per_minute = setting("requests_per_minute", 12, 600)
        self.max_concurrent = setting("max_concurrent", 1, 8)
        self.refresh_at = now + self.refresh_seconds

    @contextmanager
    def request(self):
        with self.condition:
            while True:
                now = time.monotonic()
                if now >= self.refresh_at:
                    # Redis failure stops new Pixiv requests instead of bypassing the limit.
                    self._refresh(now)
                if self.active < self.max_concurrent and now >= self.next_request_at:
                    self.active += 1
                    self.next_request_at = now + 60 / self.requests_per_minute
                    break
                deadline = min(self.refresh_at, self.next_request_at) if now < self.next_request_at else self.refresh_at
                self.condition.wait(timeout=max(0.01, deadline - now))
        try:
            yield
        finally:
            with self.condition:
                self.active -= 1
                self.condition.notify_all()
