"""Pixiv 活动入口。仅源站请求使用代理，Temporal 通过 gRPC 直连。"""

from __future__ import annotations

import asyncio
import dataclasses
import hashlib
import json
import logging
import os
import time
import uuid
from concurrent.futures import ThreadPoolExecutor
from contextlib import nullcontext
from typing import Any
from urllib.parse import parse_qs, urlparse

import redis
import requests
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from temporalio import activity
from temporalio.client import Client
from temporalio.converter import default
from temporalio.exceptions import ApplicationError
from temporalio.worker import Worker
from payload_codec import PixivPayloadCodec
from proxy_settings import ProxySettings
from traffic_control import TrafficController
from chapter_stage import stage_chapter
from novel_images import IMAGE_MARKER, illustration_layout, novel_image_url, resolve_images
from pixiv_client import PixivClientManager, classify, field, integer

TASK_QUEUE = "pixiv-crawl-queue"
WORKER_CAPACITY = 8
controls: TrafficController | None = None


def request_slot():
    return controls.request() if controls else nullcontext()


def next_query(url: str | None) -> dict[str, str]:
    if not url:
        return {}
    return {key: values[0] for key, values in parse_qs(urlparse(url).query).items() if values}


clients = PixivClientManager(os.getenv("PIXIV_PROXY"), proxy_user=os.getenv("PIXIV_PROXY_USERNAME"),
                             proxy_password=os.getenv("PIXIV_PROXY_PASSWORD"), request_slot=request_slot)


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


def embedded_images(api: Any, token: str, novel_id: int, webview: Any, content: str) -> dict[str, str]:
    return resolve_images(api, token, novel_id, webview, content,
                          clients=clients, request_slot=request_slot, call=call, logger=logging.getLogger(__name__))


def pace_comparison(token: str) -> None:
    # 除全局限流外，深度核对还按账号跨进程限速，键中不保存原始令牌。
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
    # 同一批次的合并本可从加密检查点继续，独立提交始终重新读取源站。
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
        # 此处只使用网页视图已有的地址，修复时再按需查询缺失详情。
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
    """按原顺序返回引用，保留重复的插图标记。"""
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
        # 多标签任一匹配时不能只用第一个标签检索。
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
        # 旧版作者订阅只检索标题与简介，不下载正文。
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
        # 导入游标只需编号和位置，发现阶段仍返回完整元数据。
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
    # 兼容不同版本返回的嵌套对象和小说模型。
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


stage_redis: redis.Redis | None = None
stage_cipher: AESGCM | None = None


@activity.defn(name="stage_pixiv_chapter")
def stage_pixiv_chapter(request: dict[str, Any]) -> int:
    return stage_chapter(request, stage_redis, stage_cipher, fetch_pixiv_novel)


@activity.defn(name="lookup_pixiv_novel")
def lookup_pixiv_novel(request: dict[str, Any]) -> dict[str, Any]:
    """按编号读取元数据，搜索页无需获取正文。"""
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
    clients = PixivClientManager(request_slot=request_slot, settings=ProxySettings(redis_client, master_key,
            os.getenv("PIXIV_PROXY", ""), os.getenv("PIXIV_PROXY_USERNAME", ""),
            os.getenv("PIXIV_PROXY_PASSWORD", "")))
    # 同步调用源站，实际并发由动态限流器控制。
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
