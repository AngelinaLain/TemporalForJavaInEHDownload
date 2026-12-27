"""Stateless Pixiv activities. Only Pixiv HTTP uses PIXIV_PROXY; Temporal uses direct gRPC."""

from __future__ import annotations

import asyncio
import dataclasses
import hashlib
import json
import logging
import os
import re
import threading
import time
import uuid
from concurrent.futures import ThreadPoolExecutor
from contextlib import nullcontext
from typing import Any
from urllib.parse import parse_qs, quote, urlparse, urlunparse

import redis
import requests
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from pixivpy3 import AppPixivAPI
from temporalio import activity
from temporalio.client import Client
from temporalio.converter import default
from temporalio.exceptions import ApplicationError
from temporalio.worker import Worker
from payload_codec import PixivPayloadCodec
from proxy_settings import ProxySettings
from traffic_control import TrafficController

TASK_QUEUE = "pixiv-crawl-queue"
TOKEN_LIFETIME_SECONDS = 55 * 60
WORKER_CAPACITY = 8
controls: TrafficController | None = None


def request_slot():
    return controls.request() if controls else nullcontext()


def field(value: Any, name: str, default: Any = None) -> Any:
    if isinstance(value, dict):
        return value.get(name, default)
    return getattr(value, name, default)


def integer(value: Any, default: int | None = None) -> int | None:
    try:
        return int(value)
    except (TypeError, ValueError):
        return default


def next_query(url: str | None) -> dict[str, str]:
    if not url:
        return {}
    return {key: values[0] for key, values in parse_qs(urlparse(url).query).items() if values}


def classify(error: Exception) -> ApplicationError:
    """Never return source exception text: OAuth responses may contain credentials."""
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
    """One API client per refresh-token hash, with a 55-minute access-token cache."""

    def __init__(self, proxy: str | None = None, api_factory: Any = AppPixivAPI,
                 proxy_user: str | None = None, proxy_password: str | None = None,
                 settings: ProxySettings | None = None) -> None:
        self.proxy = self._authenticated_proxy(proxy, proxy_user, proxy_password)
        self.settings = settings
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
            with request_slot():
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


clients = PixivClientManager(os.getenv("PIXIV_PROXY"), proxy_user=os.getenv("PIXIV_PROXY_USERNAME"),
                             proxy_password=os.getenv("PIXIV_PROXY_PASSWORD"))


def call(api: Any, operation: str, *args: Any, refresh_token: str, **kwargs: Any) -> Any:
    try:
        with request_slot():
            return getattr(api, operation)(*args, **kwargs)
    except Exception as error:
        failure = classify(error)
        if failure.type == "TokenExpiredException":
            clients.invalidate(refresh_token)
        raise failure from None


def metadata(novel: Any, content: str | None = None, order: int | None = None) -> dict[str, Any]:
    user = field(novel, "user")
    series = field(novel, "series")
    images = field(novel, "image_urls")
    tags = {}
    for entry in field(novel, "tags", []) or []:
        name = entry if isinstance(entry, str) else field(entry, "name")
        if isinstance(name, str) and name.strip():
            tags[name.strip()] = field(entry, "translated_name") or tags.get(name.strip())
    return {
        "novel_id": integer(field(novel, "id")),
        "title": field(novel, "title", ""),
        "author_id": str(field(user, "id") or ""),
        "author_name": field(user, "name", ""),
        "tags": list(tags),
        "details": {
            "translations": {key: val for key, val in tags.items() if isinstance(val, str) and val},
            "text_length": integer(field(novel, "text_length")),
            "bookmark_count": integer(field(novel, "total_bookmarks")),
            "view_count": integer(field(novel, "total_view")),
            "published_at": field(novel, "create_date"),
            "series_title": field(series, "title"),
            "original": field(novel, "is_original"),
            "language": field(novel, "language"),
        },
        "caption": field(novel, "caption", ""),
        "series_id": integer(field(series, "id")),
        "series_order": order if order is not None else integer(field(novel, "series_order")),
        "content": content,
        "cover_url": field(images, "large"),
        "embedded_images": {},
    }


IMAGE_MARKER = re.compile(r"\[(uploadedimage|pixivimage):(\d+)(?:-(\d+))?\]")


def first_image_url(*candidates: Any) -> str | None:
    return next((url for url in candidates if isinstance(url, str) and url.startswith("https://")), None)


def uploaded_image_url(images: Any, image_id: str) -> str | None:
    item = field(images, image_id)
    if item is None or str(field(item, "novelImageId", image_id)) != image_id:
        return None
    urls = field(item, "urls")
    return first_image_url(field(urls, "original"), field(urls, "1200x1200"),
                           field(urls, "large"), field(urls, "480mw"), field(urls, "medium"),
                           field(urls, "240mw"), field(item, "url"))


def novel_image_url(novel: Any, image_id: str) -> str | None:
    # App webview/v2 uses images. Older clients and the AJAX endpoint use different fields.
    for name in ("images", "text_embedded_images", "textEmbeddedImages"):
        url = uploaded_image_url(field(novel, name), image_id)
        if url:
            return url
    return None


def embedded_images(api: Any, token: str, novel_id: int, webview: Any, content: str) -> dict[str, str]:
    """Resolve only markers used by this chapter; binary image data stays out of Temporal payloads."""
    markers = list(dict.fromkeys(IMAGE_MARKER.findall(content)))
    if len(markers) > 100:
        raise ApplicationError("Too many embedded images", type="InvalidNovelMetadataException", non_retryable=True)
    result: dict[str, str] = {}
    ajax_uploaded = None
    ajax_fetched = False
    for kind, image_id, page in markers:
        marker = f"[{kind}:{image_id}{'-' + page if page else ''}]"
        if kind == "uploadedimage":
            url = novel_image_url(webview, image_id)
            if not url:
                if not ajax_fetched:
                    proxy = clients.proxy
                    try:
                        with request_slot():
                            response = requests.get(f"https://www.pixiv.net/ajax/novel/{novel_id}",
                                                    headers={"Referer": "https://www.pixiv.net/",
                                                             "User-Agent": "Mozilla/5.0"},
                                                    proxies={"https": proxy} if proxy else None, timeout=30)
                            response.raise_for_status()
                    except Exception as error:
                        raise classify(error) from None
                    ajax_uploaded = field(response.json(), "body")
                    ajax_fetched = True
                url = novel_image_url(ajax_uploaded, image_id)
        else:
            detail = call(api, "illust_detail", image_id, refresh_token=token)
            illustration = field(detail, "illust", detail)
            pages = field(illustration, "meta_pages", []) or []
            index = int(page or "1") - 1
            if index < 0 or (pages and index >= len(pages)):
                raise ApplicationError("Invalid illustration page", type="InvalidNovelMetadataException", non_retryable=True)
            if pages:
                page_urls = field(pages[index], "image_urls")
                url = first_image_url(field(page_urls, "original"), field(page_urls, "large"),
                                      field(page_urls, "medium"))
            else:
                image_urls = field(illustration, "image_urls")
                url = first_image_url(field(field(illustration, "meta_single_page"), "original_image_url"),
                                      field(image_urls, "original"), field(image_urls, "large"),
                                      field(image_urls, "medium"))
        if not url:
            logging.getLogger(__name__).warning("Pixiv novel %s has no URL for embedded image %s", novel_id, marker)
            continue
        result[marker] = url
    return result


# Match PixivEpubPackager's XML filter, chapter headings and page breaks. Offsets
# count Unicode code points, not UTF-16 units, bytes, or visual lines.
CHAPTER_HEADING = re.compile(r"\[chapter:([^\]\r\n]{1,200})\]")
IGNORED_TEXT = re.compile(r"[\s\x00-\x1f\ud800-\udfff\ufffe\uffff]")


def illustration_layout(text: str) -> dict[str, Any]:
    # Preserve page boundaries so markers on opposite sides of a page break
    # cannot be merged at the same text offset. XML prose cannot contain NUL.
    normalized = CHAPTER_HEADING.sub(r"\1", text.replace("\x00", ""))
    digest = hashlib.sha256()
    anchors = []
    pos = offset = 0
    def clean(chunk: str) -> str:
        return "\x00".join(IGNORED_TEXT.sub("", part) for part in chunk.split("[newpage]"))

    for match in IMAGE_MARKER.finditer(normalized):
        if len(anchors) >= 500:
            raise ApplicationError("Too many markers", type="InvalidNovelMetadataException", non_retryable=True)
        part = clean(normalized[pos:match.start()])
        digest.update(part.encode())
        offset += len(part)
        anchors.append({"marker": match.group(), "offset": offset, "url": ""})
        pos = match.end()
    digest.update(clean(normalized[pos:]).encode())
    return {"digest": digest.hexdigest(), "anchors": anchors}


def pace_comparison(token: str) -> None:
    # Deep checks share the live traffic controller with all crawls. This extra
    # account gate applies across worker processes and never stores the token.
    key = "pixiv:deep:pace:" + hashlib.sha256(token.encode()).hexdigest()
    while not stage_redis.set(key, "1", nx=True, ex=10):
        time.sleep(max(0.1, min(10, stage_redis.pttl(key) / 1000)))


@activity.defn(name="compare_pixiv_illustrations")
def compare_pixiv_illustrations(request: dict[str, Any]) -> dict[str, Any]:
    novel_id = int(request["novel_id"])
    token = request["refresh_token"]
    batch = str(uuid.UUID(request["batch_id"]))
    repair = bool(request.get("repair"))
    details = bool(request.get("details"))
    if stage_redis is None or stage_cipher is None:
        raise ApplicationError("Comparison cache unavailable", type="ChapterStoreException")
    # Keep a short-lived encrypted checkpoint for restarting a long merged book.
    # Independent submissions always fetch a fresh source.
    key = f"pixiv:layout:v1:{batch}:{novel_id}:{int(repair)}:{int(details)}".encode()
    cached = stage_redis.get(key)
    if cached:
        return json.loads(stage_cipher.decrypt(cached[:12], cached[12:], key))
    pace_comparison(token)
    api, _, _ = clients.get(token)
    view = call(api, "webview_novel", novel_id, refresh_token=token)
    text = field(view, "text")
    if integer(field(view, "id")) != novel_id or not isinstance(text, str) or not text.strip():
        raise ApplicationError("Cannot verify original", type="InvalidNovelMetadataException", non_retryable=True)
    layout = illustration_layout(text)
    if details:
        urls = embedded_images(api, token, novel_id, view, text)
        for anchor in layout["anchors"]:
            anchor["url"] = urls.get(anchor["marker"], "")
    elif repair:
        # Only WebView-provided URLs here. Resolve missing illustration details
        # lazily if repair actually needs them.
        for anchor in layout["anchors"]:
            match = IMAGE_MARKER.fullmatch(anchor["marker"])
            if match[1] == "uploadedimage":
                anchor["url"] = novel_image_url(view, match[2]) or ""
    raw = json.dumps(layout, separators=(",", ":")).encode()
    if len(raw) > 512 * 1024:
        raise ApplicationError("Illustration metadata too large", type="InvalidNovelMetadataException", non_retryable=True)
    nonce = os.urandom(12)
    stage_redis.set(key, nonce + stage_cipher.encrypt(nonce, raw, key), ex=7200)
    return layout


@activity.defn(name="resolve_pixiv_illustrations")
def resolve_pixiv_illustrations(request: dict[str, Any]) -> list[dict[str, str]]:
    """Return only ordered source references, including repeated markers."""
    novel_id = int(request["novel_id"])
    token = request["refresh_token"]
    api, _, _ = clients.get(token)
    view = call(api, "webview_novel", novel_id, refresh_token=token)
    text = field(view, "text")
    if not isinstance(text, str) or integer(field(view, "id"), novel_id) != novel_id:
        raise ApplicationError("Invalid novel", type="InvalidNovelMetadataException", non_retryable=True)
    markers = [match.group() for match in IMAGE_MARKER.finditer(text)]
    if len(markers) > 500:
        raise ApplicationError("Too many illustration references", type="InvalidNovelMetadataException", non_retryable=True)
    urls = embedded_images(api, token, novel_id, view, text)
    result = [{"marker": marker, "url": urls.get(marker, "")} for marker in markers]
    if len(json.dumps(result).encode()) > 512 * 1024:
        raise ApplicationError("Illustration metadata too large", type="InvalidNovelMetadataException", non_retryable=True)
    return result


@activity.defn(name="verify_pixiv_token")
def verify_pixiv_token(request: dict[str, Any]) -> dict[str, Any]:
    _, user_id, user_name = clients.get(request.get("refresh_token", ""))
    return {"valid": True, "user_id": user_id, "user_name": user_name}


@activity.defn(name="search_pixiv_novels")
def search_pixiv_novels(request: dict[str, Any]) -> dict[str, Any]:
    token = request.get("refresh_token", "")
    api, _, _ = clients.get(token)
    keyword = str(request.get("keyword") or "").strip()
    tags = [str(tag).strip() for tag in (request.get("tags") or []) if str(tag).strip()]
    author_id = str(request.get("author_id") or "").strip()
    author_name = str(request.get("author_name") or "").strip().casefold()
    offset = int(request.get("offset", 0))
    target = request.get("search_target") or "partial_match_for_tags"
    options = request.get("options") or {}
    any_tag = options.get("anyTag", False)
    excluded = {t.casefold() for t in options.get("excludeTags") or []}
    if target == "users" or (author_name and not author_id and not keyword and not tags):
        users = call(api, "search_user", request["author_name"].strip(), refresh_token=token,
                     offset=offset if target == "users" else 0)
        authors = [{"id": str(field(user, "id")), "name": field(user, "name") or "",
                    "account": field(user, "account") or ""}
                   for preview in field(users, "user_previews", []) or []
                   if (user := field(preview, "user")) and field(user, "id")]
        exact = [a for a in authors if a["name"].casefold() == author_name]
        if target == "users" or len(exact) != 1:
            cursor = integer(next_query(field(users, "next_url")).get("offset"), 0)
            return {"authors": authors, "novels": [], "scanned": len(authors),
                    "has_next": cursor > offset, "next_offset": cursor}
        author_id = exact[0]["id"]

    if author_id:
        result = call(api, "user_novels", author_id, refresh_token=token, offset=offset)
    else:
        # An OR query must never seed from just the first tag.
        term = keyword or (" OR ".join(tags) if any_tag else tags[0])
        result = call(api, "search_novel", term, refresh_token=token,
                      search_target=target if keyword else "exact_match_for_tags",
                      sort=request.get("sort", "date_desc"), offset=offset)
    cursor = integer(next_query(field(result, "next_url")).get("offset"), 0)
    novels = []
    raw_items = field(result, "novels", []) or []
    for raw in raw_items:
        item = metadata(raw)
        actual_tags = {tag.casefold() for tag in item["tags"]}
        if tags and not (any if any_tag else all)(tag.casefold() in actual_tags for tag in tags):
            continue
        if actual_tags & excluded or (author_id and item["author_id"] != author_id):
            continue
        if author_name and author_name not in item["author_name"].casefold():
            continue
        # Legacy authors' subscriptions search the title and caption. No body downloads here.
        if author_id and keyword and keyword.casefold() not in (
                item["title"] + " " + item["caption"]).casefold():
            continue
        if options.get("kind") and options["kind"] != ("series" if item["series_id"] else "single"):
            continue
        length = item["details"]["text_length"]
        bookmarks = item["details"]["bookmark_count"]
        if options.get("minLength") is not None and (length is None or length < options["minLength"]):
            continue
        if options.get("maxLength") is not None and (length is None or length > options["maxLength"]):
            continue
        if options.get("minBookmarks") is not None and (bookmarks is None or bookmarks < options["minBookmarks"]):
            continue
        novels.append(item)
    return {"has_next": cursor > offset, "next_offset": cursor, "novels": novels, "scanned": len(raw_items)}


@activity.defn(name="fetch_pixiv_series")
def fetch_pixiv_series(request: dict[str, Any]) -> dict[str, Any]:
    token = request.get("refresh_token", "")
    api, _, _ = clients.get(token)
    series_id = int(request["series_id"])
    cursor = request.get("last_order")
    result = call(api, "novel_series", series_id, refresh_token=token, last_order=cursor)
    detail = field(result, "novel_series_detail")
    novels = field(result, "novels", []) or []
    chapters = []
    for index, novel in enumerate(novels):
        # Import cursors need only the ID and position; discovery still gets full metadata.
        order = integer(field(novel, "series_order"), integer(field(novel, "content_order")))
        if order is None:
            order = (integer(cursor, 0) or 0) + index + 1
        if request.get("index_only"):
            chapters.append({"novel_id": int(field(novel, "id")), "series_order": order})
            continue
        chapter = metadata(novel, order=order)
        chapter["novel_id"] = int(field(novel, "id"))
        if field(novel, "tags") is None:
            chapter["tags"] = None  # Unavailable on this page; UI can request metadata on demand.
        chapters.append(chapter)
    next_page = next_query(field(result, "next_url"))
    next_order = integer(next_page.get("last_order"))
    return {"series_id": series_id, "series_title": field(detail, "title", ""),
            "total_novels": integer(field(detail, "content_count"), 0),
            "has_next": next_order is not None, "next_last_order": next_order, "chapters": chapters}


@activity.defn(name="fetch_pixiv_novel")
def fetch_pixiv_novel(request: dict[str, Any]) -> dict[str, Any]:
    token = request.get("refresh_token", "")
    api, _, _ = clients.get(token)
    novel_id = int(request["novel_id"])
    detail_response = call(api, "novel_detail", novel_id, refresh_token=token)
    # pixivpy3 3.x returns {"novel": ...}; newer releases may return the model itself.
    detail = field(detail_response, "novel", detail_response)
    if integer(field(detail, "id")) != novel_id or not field(detail, "title"):
        raise ApplicationError("Pixiv novel detail is incomplete", type="InvalidNovelMetadataException",
                               non_retryable=True)
    webview = call(api, "webview_novel", novel_id, refresh_token=token)
    content = field(webview, "text")
    if not isinstance(content, str) or not content:
        raise ApplicationError("Pixiv novel body is empty", type="EmptyNovelException", non_retryable=True)
    navigation = field(webview, "series_navigation")
    order = integer(field(navigation, "content_order"), integer(field(detail, "series_order")))
    result = metadata(detail, content=content, order=order)
    result["cover_url"] = field(webview, "cover_url") or result["cover_url"]
    result["embedded_images"] = embedded_images(api, token, novel_id, webview, content)
    return result


# Per-run staging is shared by Python and Java, never by two successive imports of a series.
# AES-GCM authenticates the key as well as the JSON. Expiry bounds failed/cancelled runs.
STAGE_TTL = 7 * 24 * 3600
stage_redis: redis.Redis | None = None
stage_cipher: AESGCM | None = None


@activity.defn(name="stage_pixiv_chapter")
def stage_pixiv_chapter(request: dict[str, Any]) -> int:
    if stage_redis is None or stage_cipher is None:
        raise ApplicationError("Chapter store unavailable", type="ChapterStoreException")
    run = str(uuid.UUID(request["parent_run_id"]))
    novel_id = int(request["novel_id"])
    key = f"pixiv:stage:v1:{run}:{novel_id}".encode()
    try:
        existing = stage_redis.get(key)
        if existing:
            saved = json.loads(stage_cipher.decrypt(existing[:12], existing[12:], key))
            if saved["novel_id"] != novel_id or not saved["content"]:
                raise ValueError("Invalid stage")
            return novel_id
    except Exception:
        raise ApplicationError("Cannot read Pixiv chapter", type="ChapterStoreException") from None
    novel = fetch_pixiv_novel(request)
    raw = json.dumps(novel, ensure_ascii=False, separators=(",", ":")).encode()
    nonce = os.urandom(12)
    try:
        data = nonce + stage_cipher.encrypt(nonce, raw, key)
        # A duplicate execution cannot replace a completed chapter with a later revision.
        if not stage_redis.set(key, data, ex=STAGE_TTL, nx=True):
            existing = stage_redis.get(key)
            if not existing or stage_cipher.decrypt(existing[:12], existing[12:], key) != raw:
                raise ValueError("Conflicting stage")
    except Exception:
        raise ApplicationError("Cannot stage Pixiv chapter", type="ChapterStoreException") from None
    return novel_id


@activity.defn(name="lookup_pixiv_novel")
def lookup_pixiv_novel(request: dict[str, Any]) -> dict[str, Any]:
    """Resolve an exact novel ID using metadata only; never fetch the body for a search screen."""
    token = request.get("refresh_token", "")
    api, _, _ = clients.get(token)
    novel_id = int(request["novel_id"])
    detail_response = call(api, "novel_detail", novel_id, refresh_token=token)
    detail = field(detail_response, "novel", detail_response)
    if integer(field(detail, "id")) != novel_id or not field(detail, "title"):
        raise ApplicationError("Pixiv novel detail is incomplete", type="InvalidNovelMetadataException",
                               non_retryable=True)
    return metadata(detail)


async def main() -> None:
    global controls, clients, stage_redis, stage_cipher
    address = f"{os.getenv('TEMPORAL_HOST', 'localhost')}:{os.getenv('TEMPORAL_PORT', '7233')}"
    master_key = os.getenv("AI_CONFIG_MASTER_KEY", "")
    client = await Client.connect(address, namespace=os.getenv("TEMPORAL_NAMESPACE", "default"),
                                  data_converter=dataclasses.replace(default(), payload_codec=PixivPayloadCodec(master_key)))
    redis_client = redis.Redis(host=os.getenv("REDIS_HOST", "redis"), port=int(os.getenv("REDIS_PORT", "6379")),
                               db=int(os.getenv("REDIS_DB", "0")), password=os.getenv("REDIS_PASSWORD") or None,
                               socket_connect_timeout=3, socket_timeout=3)
    controls = TrafficController(redis_client)
    stage_redis = redis_client
    stage_cipher = AESGCM(hashlib.sha256(master_key.encode()).digest())
    clients = PixivClientManager(settings=ProxySettings(redis_client, master_key,
            os.getenv("PIXIV_PROXY", ""), os.getenv("PIXIV_PROXY_USERNAME", ""),
            os.getenv("PIXIV_PROXY_PASSWORD", "")))
    # Pixiv calls remain synchronous; the live limiter governs outbound requests.
    with ThreadPoolExecutor(max_workers=WORKER_CAPACITY) as executor:
        worker = Worker(client, task_queue=TASK_QUEUE,
                        activities=[verify_pixiv_token, search_pixiv_novels,
                                    fetch_pixiv_series, fetch_pixiv_novel, stage_pixiv_chapter, lookup_pixiv_novel,
                                    resolve_pixiv_illustrations, compare_pixiv_illustrations],
                        activity_executor=executor,
                        max_concurrent_activities=WORKER_CAPACITY)
        await worker.run()


if __name__ == "__main__":
    asyncio.run(main())
