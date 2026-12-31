"""解析小说插图和正文位置，源站请求复用当前账号及限流策略。"""
from __future__ import annotations

import hashlib
import re
from typing import Any

import requests
from temporalio.exceptions import ApplicationError
from pixiv_client import classify, field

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
    # 优先使用新版网页视图字段，兼容旧版与 AJAX 响应。
    for name in ("images", "text_embedded_images", "textEmbeddedImages"):
        url = uploaded_image_url(field(novel, name), image_id)
        if url:
            return url
    return None


def resolve_images(api: Any, token: str, novel_id: int, webview: Any, content: str,
                   *, clients, request_slot, call, logger) -> dict[str, str]:
    """只解析本章引用的图片，避免二进制内容进入活动载荷。"""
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
            logger.warning("Pixiv novel %s has no URL for embedded image %s", novel_id, marker)
            continue
        result[marker] = url
    return result


# 与 EPUB 生成器采用同样的标题和换页规则，位置按 Unicode 码点计算。
CHAPTER_HEADING = re.compile(r"\[chapter:([^\]\r\n]{1,200})\]")
IGNORED_TEXT = re.compile(r"[\s\x00-\x1f\ud800-\udfff\ufffe\uffff]")


def illustration_layout(text: str) -> dict[str, Any]:
    # 用正文中不允许出现的空字符标记换页，区分相邻页的插图。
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
