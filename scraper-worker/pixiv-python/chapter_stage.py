"""管理跨活动的章节暂存和幂等重试。"""
from __future__ import annotations

import json
import os
import uuid
from typing import Any

from temporalio.exceptions import ApplicationError

# 暂存键按运行隔离，供 Java 与 Python 共享本次导入的章节。
# 键与正文一起认证，过期时间限制失败或取消后的保留时长。
STAGE_TTL = 7 * 24 * 3600


def stage_chapter(request: dict[str, Any], stage_redis, stage_cipher, fetch_pixiv_novel) -> int:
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
        # 重复执行时不能用后续版本覆盖已完成的章节。
        if not stage_redis.set(key, data, ex=STAGE_TTL, nx=True):
            existing = stage_redis.get(key)
            if not existing or stage_cipher.decrypt(existing[:12], existing[12:], key) != raw:
                raise ValueError("Conflicting stage")
    except Exception:
        raise ApplicationError("Cannot stage Pixiv chapter", type="ChapterStoreException") from None
    return novel_id
