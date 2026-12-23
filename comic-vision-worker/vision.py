"""Comic layout and OCR. All public rectangles are normalized EXIF-adjusted xyxy."""

import hashlib
import json
import re
import time
import unicodedata

import cv2
import numpy as np

from geometry import choose_parent as parent
from geometry import direction_of, ink_mask, merge_fragments
from models import MANIFEST

REVISION = hashlib.sha256(json.dumps(MANIFEST, sort_keys=True).encode()).hexdigest()[:10]
CPU_VERSION = "ctd-mangalens-pp6m-v2.2-" + REVISION
GPU_VERSION = "koharu-hayai27-v2.2-" + REVISION
HYBRID_VERSION = "dual-v2.2-" + REVISION
LIMIT = 140
CJK = re.compile(r"[\u3400-\u9fff\u3040-\u30ff]")
KANA = re.compile(r"[\u3040-\u30ff]")


def sort_rows(items, rtl):
    """Cluster by overlapping rows before ordering each row in reading direction."""
    rows = []
    for item in sorted(items, key=lambda i: i["box"][1]):
        _, y, _, end = item["box"]
        for row in rows:
            if min(row[1], end) - max(row[0], y) > 0.45 * min(end - y, row[1] - row[0]):
                row[0], row[1] = max(y, row[0]), min(end, row[1])
                row[2].append(item)
                break
        else:
            rows.append([y, end, [item]])
    return [i for _, _, row in rows for i in sorted(row, key=lambda r: r["box"][0], reverse=rtl)]


def reading_order(regions, blocks, direction):
    rtl = direction == "rtl"
    panels = sort_rows([r for r in regions if r["kind"] == "panel"], rtl)
    bubbles = [r for r in regions if r["kind"] == "bubble"]
    for r in bubbles:
        r["panelId"] = parent(r["box"], panels)
    by_id = {r["id"]: r for r in bubbles}
    groups = {}
    for line in blocks:
        sfx = line.get("kind") == "sfx"
        bid = None if sfx else parent(line["box"], bubbles)
        panel = by_id[bid]["panelId"] if bid else parent(line["box"], panels)
        line.update(
            panelId=panel,
            bubbleId=bid,
            groupId=bid or line["id"],
            kind="sfx" if sfx else "bubble" if bid else "unframed",
        )
        # A line outside a bubble must not inherit a speaker or an arbitrary bubble.
        groups.setdefault((panel, bid or line["id"]), {"box": by_id.get(bid, line)["box"], "lines": []})[
            "lines"
        ].append(line)
    result = []
    for pid in [p["id"] for p in panels] + [None]:
        for group in sort_rows([g for (key, _), g in groups.items() if key == pid], rtl):
            lines = group["lines"]
            if all(line["orientation"] == "vertical" for line in lines):
                lines = sorted(lines, key=lambda i: i["box"][0], reverse=rtl)
            else:
                lines = sort_rows(lines, rtl)
            result.extend(lines)
    for index, item in enumerate(result, 1):
        item["order"] = index
    return result


def rectify(img, points):
    tl, tr, br, bl = np.float32(points)
    w = max(2, round(max(np.linalg.norm(tr - tl), np.linalg.norm(br - bl))))
    h = max(2, round(max(np.linalg.norm(bl - tl), np.linalg.norm(br - tr))))
    matrix = cv2.getPerspectiveTransform(
        np.float32(points), np.float32([[0, 0], [w - 1, 0], [w - 1, h - 1], [0, h - 1]])
    )
    return cv2.warpPerspective(img, matrix, (w, h), borderMode=cv2.BORDER_REPLICATE)


def upright_strip(img):
    """Cut an upright vertical CJK column at projection minima and concatenate glyphs."""
    h, w = img.shape[:2]
    gray = cv2.cvtColor(img, cv2.COLOR_BGR2GRAY)
    _, mask = cv2.threshold(gray, 0, 255, cv2.THRESH_BINARY_INV | cv2.THRESH_OTSU)
    ink = (mask != 0).sum(axis=1)
    if ink.mean() > w / 2:
        ink = w - ink
    n = max(1, min(48, round(h / w)))
    cuts = [0]
    for i in range(1, n):
        center = round(i * h / n)
        low, high = max(cuts[-1] + 1, center - round(0.32 * w)), min(h, center + round(0.32 * w) + 1)
        if low < high:
            cuts.append(min(range(low, high), key=lambda j: ink[j] + abs(j - center) * 0.1))
    cuts.append(h)
    return np.hstack([cv2.resize(img[a:b], (48, 48)) for a, b in zip(cuts, cuts[1:])])


def rate(text, confidence, lang, agreement=False):
    if not text.strip():
        return 0.0
    chars = [x for x in text if not x.isspace() and not unicodedata.category(x).startswith("P")]
    if not chars:
        return 0.0
    letters = sum(c.isalnum() for c in chars) / len(chars)
    cjk = sum(bool(CJK.match(c)) for c in chars) / len(chars)
    latin = sum(c.isascii() and c.isalnum() for c in chars) / len(chars)
    fit = latin if lang == "en" else cjk if lang in ("zh", "ja") else max(cjk, latin)
    continuity = min(len(chars) / 3, 1.0)
    if re.search(r"(.)\1{4}", text):
        return 0.0
    score = (
        0.35 * confidence + 0.20 * fit + 0.15 * continuity + 0.10 * letters + 0.10 * min(len(text) / 2, 1)
    )
    if agreement:
        score += 0.10
    return round(min(score, 1.0, confidence + 0.12), 4)


def box_crop(img, box):
    h, w = img.shape[:2]
    x, y, r, b = box
    return img[int(y * h) : int(np.ceil(b * h)), int(x * w) : int(np.ceil(r * w))]


def script(text):
    return "ja" if KANA.search(text) else "zh" if CJK.search(text) else "en"


def finish(regions, blocks, direction, lang):
    if direction == "auto":
        rtl = sum(b["orientation"] == "vertical" or b["language"] == "ja" for b in blocks)
        direction = "rtl" if lang == "ja" or rtl > len(blocks) / 2 else "ltr"
    return reading_order(regions, blocks, direction), direction


class Engine:
    def __init__(self, accelerator=None):
        self.accel = accelerator
        if accelerator is not None:
            self.version = GPU_VERSION
            self.backend = accelerator.backend
        else:
            from cpu import CPU

            self.cpu = CPU()
            self.version = CPU_VERSION
            self.backend = "cpu"

    def regions(self, img, include_text=False):
        if self.accel:
            try:
                items = self.accel.detect(img)
            finally:
                self.accel.release()
            if not include_text:
                items = [r for r in items if r["kind"] in ("panel", "bubble")]
        else:
            items = self.cpu.regions(img)
        for i, item in enumerate(items, 1):
            item["id"] = f"r{i}"
        return items

    def analyze(self, img, page, lang, orientation, direction, mode, region=False, rect=None):
        t = time.monotonic()
        h, w = img.shape[:2]
        regions = [] if region else self.regions(img, True)
        if region:
            boxes = [dict(kind="text", box=rect or [0, 0, 1, 1])]
        elif self.accel:
            boxes = [r for r in regions if r["kind"] in ("text", "sfx")]
            regions = [r for r in regions if r["kind"] in ("panel", "bubble")]
        else:
            boxes = []
            for pts in merge_fragments(self.cpu.lines(img), regions, w, h):
                norm = pts / [w, h]
                box = np.r_[norm.min(axis=0), norm.max(axis=0)].round(6).tolist()
                boxes.append(dict(kind="text", box=box, points=pts, polygon=norm.round(6).tolist()))
        crops, blocks = [], []
        for item in boxes[:LIMIT]:
            points = item.get("points")
            crop = rectify(img, points) if points is not None else box_crop(img, item["box"])
            if min(crop.shape[:2]) < 4:
                continue
            crops.append(crop)
            blocks.append(
                dict(
                    id=f"t{len(crops)}",
                    box=item["box"],
                    polygon=item.get("polygon"),
                    kind=item["kind"],
                    detectionConfidence=item.get("confidence"),
                    orientation=direction_of(ink_mask(crop), orientation),
                )
            )
        dt = time.monotonic() - t
        if self.accel:
            try:
                answers = self.accel.recognize(crops)
            finally:
                self.accel.release()
            for b, text in zip(blocks, answers, strict=True):
                # Hayai exposes a transcription only. Keep quality separate from confidence.
                score = round(max(0.0, rate(text, 1.0, lang) - 0.2), 4)
                b.update(
                    text=text,
                    raw=text,
                    confidence=None,
                    score=score,
                    scoreKind="heuristic",
                    language=script(text),
                    alternatives=[],
                    engine="hayai-2.7",
                    accepted=score >= 0.45 and b["kind"] != "sfx",
                    review=score < 0.65,
                )
        else:
            self.transcribe(crops, blocks, lang, mode)
        ordered, direction = finish(regions, blocks, direction, lang)
        return dict(
            pageNumber=page,
            modelVersion=self.version,
            backend=self.backend,
            pipeline="Koharu + Hayai 2.7" if self.accel else "CTD + MangaLens + PP-OCRv6 Medium",
            regions=regions,
            blocks=ordered,
            direction=direction,
            truncated=len(boxes) > LIMIT,
            detectionMs=round(dt * 1000),
            elapsedMs=round((time.monotonic() - t) * 1000),
        )

    def transcribe(self, crops, blocks, lang, mode):
        first = self.cpu.recognize(
            [
                cv2.rotate(c, cv2.ROTATE_90_COUNTERCLOCKWISE) if b["orientation"] == "vertical" else c
                for c, b in zip(crops, blocks)
            ]
        )
        extra, indices = [], []
        for i, ((txt, conf), b) in enumerate(zip(first, blocks)):
            vertical = b["orientation"] == "vertical"
            if vertical or mode == "DEEP" or rate(txt, conf, lang) < 0.65:
                crop = crops[i]
                indices.append(i)
                if vertical:
                    extra.append(upright_strip(crop))
                else:
                    gray = cv2.cvtColor(crop, cv2.COLOR_BGR2GRAY)
                    bw = cv2.threshold(gray, 0, 255, cv2.THRESH_OTSU | cv2.THRESH_BINARY)[1]
                    extra.append(cv2.cvtColor(bw, cv2.COLOR_GRAY2BGR))
        alternatives = dict(zip(indices, self.cpu.recognize(extra)))
        for i, (txt, conf) in enumerate(first):
            candidates = [(txt, conf)]
            if i in alternatives:
                candidates.append(alternatives[i])
            agrees = len(candidates) > 1 and candidates[0][0] == candidates[1][0]
            best, certainty = max(candidates, key=lambda x: rate(*x, lang, agrees))
            score = rate(best, certainty, lang, agrees)
            blocks[i].update(
                text=best,
                raw=txt,
                confidence=round(certainty, 4),
                score=score,
                language=script(best),
                scoreKind="ctc+heuristic",
                engine="ppocr6-medium",
                alternatives=[c[0] for c in candidates if c[0] != best],
                accepted=score >= 0.45,
                review=score < 0.65,
            )
