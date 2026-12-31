"""管理 Pixiv 登录客户端与源站错误分类。"""
from __future__ import annotations

import hashlib
import re
import threading
import time
from contextlib import nullcontext
from typing import Any
from urllib.parse import quote, urlparse, urlunparse

from pixivpy3 import AppPixivAPI
from temporalio.exceptions import ApplicationError
from proxy_settings import ProxySettings

TOKEN_LIFETIME_SECONDS = 55 * 60


def field(value: Any, name: str, default: Any = None) -> Any:
    if isinstance(value, dict):
        return value.get(name, default)
    return getattr(value, name, default)


def integer(value: Any, default: int | None = None) -> int | None:
    try:
        return int(value)
    except (TypeError, ValueError):
        return default


def classify(error: Exception) -> ApplicationError:
    """异常可能包含凭据，不能回传源站错误原文。"""
    description = str(error).lower()
    body = str(field(error, "body", "")).lower()
    status = field(field(error, "response"), "status_code", "")
    text = f"{status} {description} {body}"
    if re.search(r"\b429\b|rate.?limit", text):
        return ApplicationError("Pixiv rate limit", type="RateLimitException", non_retryable=False)
    if re.search(r"\b403\b|cloudflare|ip.?block", text):
        return ApplicationError("Pixiv IP blocked", type="IpBlockedException", non_retryable=True)
    if "invalid_grant" in text or "refresh_token" in text or re.search(r"\b401\b", text):
        return ApplicationError("Pixiv token expired", type="TokenExpiredException", non_retryable=True)
    return ApplicationError("Pixiv request failed", type="PixivScrapeException", non_retryable=False)


class PixivClientManager:
    """按刷新令牌摘要缓存客户端，访问令牌保留 55 分钟。"""

    def __init__(self, proxy: str | None = None, api_factory: Any = AppPixivAPI,
                 proxy_user: str | None = None, proxy_password: str | None = None,
                 settings: ProxySettings | None = None, *, request_slot=nullcontext) -> None:
        self.proxy = self._authenticated_proxy(proxy, proxy_user, proxy_password)
        self.settings = settings
        self.request_slot = request_slot
        self.active_settings: tuple[str, str, str] | None = None
        self.api_factory = api_factory
        self.cache: dict[str, tuple[Any, float, str, str]] = {}
        self.lock = threading.RLock()

    @staticmethod
    def _authenticated_proxy(proxy: str | None, user: str | None, password: str | None) -> str | None:
        if proxy and user:
            parsed = urlparse(proxy)
            auth = f"{quote(user, safe='')}:{quote(password or '', safe='')}@"
            return urlunparse(parsed._replace(netloc=auth + parsed.netloc.rsplit("@", 1)[-1]))
        return proxy

    def get(self, refresh_token: str) -> tuple[Any, str, str]:
        if not refresh_token:
            raise ApplicationError("Missing refresh token", type="TokenExpiredException", non_retryable=True)
        with self.lock:
            return self._get_locked(refresh_token)

    def _get_locked(self, refresh_token: str) -> tuple[Any, str, str]:
        if self.settings is not None:
            current = self.settings.current()
            if current != self.active_settings:
                self.proxy = self._authenticated_proxy(*current)
                self.cache.clear()
                self.active_settings = current
        key = hashlib.sha256(refresh_token.encode("utf-8")).hexdigest()
        now = time.monotonic()
        cached = self.cache.get(key)
        if cached and cached[1] > now:
            return cached[0], cached[2], cached[3]
        kwargs = {"proxies": {"http": self.proxy, "https": self.proxy}} if self.proxy else {}
        api = self.api_factory(timeout=(10, 45), **kwargs)
        try:
            with self.request_slot():
                result = api.auth(refresh_token=refresh_token)
            user = field(field(result, "response"), "user")
            user_id = str(field(user, "id", field(api, "user_id", "")))
            user_name = str(field(user, "name", ""))
            if not field(api, "access_token"):
                raise RuntimeError("OAuth response did not contain access token")
        except ApplicationError:
            raise
        except Exception as error:
            raise classify(error) from None
        self.cache[key] = (api, now + TOKEN_LIFETIME_SECONDS, user_id, user_name)
        return api, user_id, user_name

    def invalidate(self, refresh_token: str) -> None:
        with self.lock:
            self.cache.pop(hashlib.sha256(refresh_token.encode("utf-8")).hexdigest(), None)
