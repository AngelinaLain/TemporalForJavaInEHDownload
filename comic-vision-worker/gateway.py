"""Private LAN accelerator with bounded retries and local fallback."""

import os
import time
from ipaddress import ip_address, ip_network
from urllib.parse import urlsplit

import httpx

from vision import GPU_VERSION, HYBRID_VERSION, box_crop, finish


def endpoint(url):
    parts = urlsplit(url)
    local = ip_address(parts.hostname or "")
    if (
        not any(
            local in ip_network(cidr)
            for cidr in ("10.0.0.0/8", "192.168.0.0/16", "172.16.0.0/12", "fc00::/7")
        )
        or parts.scheme not in ("http", "https")
        or parts.username is not None
        or parts.path not in ("", "/")
        or parts.query
        or parts.fragment
        or not parts.port
    ):
        raise ValueError("Use a private IP and explicit accelerator port")
    return url.rstrip("/") + "/v1/page/analyze"


class Gateway:
    def __init__(self, url):
        self.url = endpoint(url)
        self.secret = os.environ["COMIC_ACCELERATOR_TOKEN"].strip()
        if not self.secret:
            raise ValueError("Missing accelerator token")
        self.retry_after = 0

    def analyze(self, engine, data, img, page, lang, orientation, direction, mode):
        start = time.monotonic()
        reason = None
        result = None
        if start < self.retry_after:
            reason = "cooldown"
        else:
            try:
                with httpx.Client(
                    trust_env=False, follow_redirects=False, timeout=httpx.Timeout(55, connect=2)
                ) as client:
                    reply = client.post(
                        self.url,
                        headers={"X-AI-Internal-Token": self.secret},
                        files={"image": ("page.jpg", data)},
                        data=dict(
                            pageNumber=page,
                            language=lang,
                            orientation=orientation,
                            direction=direction,
                            mode=mode,
                        ),
                    )
                    reply.raise_for_status()
                    obj = reply.json()
                    if (
                        obj["modelVersion"] != GPU_VERSION
                        or obj["backend"] not in ("cuda", "rocm")
                        or obj["pageNumber"] != page
                        or not isinstance(obj["regions"], list)
                        or not isinstance(obj["blocks"], list)
                    ):
                        raise ValueError("Unexpected accelerator response")
                    for block in obj["blocks"]:
                        l, t, r, b = block["box"]
                        if not (
                            0 <= l < r <= 1
                            and 0 <= t < b <= 1
                            and isinstance(block["text"], str)
                            and isinstance(block["review"], bool)
                            and isinstance(block["accepted"], bool)
                            and block["orientation"] in ("horizontal", "vertical")
                            and block["kind"] in ("bubble", "unframed", "sfx")
                        ):
                            raise ValueError("Invalid block")
                    if any(b["accepted"] or b["kind"] == "sfx" for b in obj["blocks"]):
                        result = obj
                    else:
                        reason = "no_usable_text"
            except (httpx.HTTPError, ValueError, TypeError, KeyError):
                self.retry_after = time.monotonic() + 30
                reason = "accelerator_unavailable"
        if result is None:
            result = engine.analyze(img, page, lang, orientation, direction, mode)
            result["fallbackReason"] = reason
        else:
            # Compare uncertain single-line crops. Retain the initial text for proofreading.
            low = [b for b in result["blocks"] if b["review"] and b["kind"] != "sfx"][:12]
            if low:
                crops = [box_crop(img, b["box"]) for b in low]
                candidates = [dict(orientation=b["orientation"]) for b in low]
                engine.transcribe(crops, candidates, lang, mode)
                for b, c in zip(low, candidates):
                    if c["score"] >= 0.65 and c["score"] > b["score"] + 0.1:
                        old = b["text"]
                        b.update(c, raw=old, alternatives=[old] if old != c["text"] else [])
                result["blocks"], result["direction"] = finish(
                    result["regions"], result["blocks"], direction, lang
                )
        result["workerVersion"] = result["modelVersion"]
        result["modelVersion"] = HYBRID_VERSION
        result["elapsedMs"] = round((time.monotonic() - start) * 1000)
        return result
