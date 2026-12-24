"""Single-flight, memory bounded page evidence service."""

import io
import os
import secrets
from contextlib import asynccontextmanager
from typing import Literal

import cv2
import numpy as np
from fastapi import FastAPI, Form, HTTPException, Request, UploadFile
from fastapi.responses import JSONResponse
from PIL import Image, ImageOps
from pydantic import BaseModel, Field

from gateway import Gateway
from vision import HYBRID_VERSION, Engine, reading_order

MAX_BYTES = 12 * 1024 * 1024


@asynccontextmanager
async def lifespan(app):
    app.state.token = os.environ["AI_INTERNAL_TOKEN"].strip().encode()
    if not app.state.token:
        raise RuntimeError("AI_INTERNAL_TOKEN is required")
    profile = os.getenv("COMIC_ENGINE", "cpu")
    remote = os.getenv("COMIC_ACCELERATOR_URL", "").strip()
    app.state.gateway = None
    if profile == "accelerator":
        from accelerated import Accelerator

        app.state.engine = Engine(Accelerator())
    elif profile == "cpu":
        app.state.engine = Engine()
        if remote:
            app.state.gateway = Gateway(remote)
    else:
        raise ValueError("Unknown COMIC_ENGINE")
    app.state.busy = False
    yield


app = FastAPI(lifespan=lifespan, docs_url=None, redoc_url=None, openapi_url=None)


@app.middleware("http")
async def limit(request: Request, call_next):
    if not secrets.compare_digest(request.headers.get("X-AI-Internal-Token", "").encode(), app.state.token):
        return JSONResponse({}, 401)
    if request.method != "POST":
        return await call_next(request)
    size = request.headers.get("content-length", "")
    if not size.isdigit() or len(size) > 9 or int(size) > MAX_BYTES + 65536:
        return JSONResponse({}, 413)
    if app.state.busy:
        return JSONResponse({}, 429, headers={"Retry-After": "3"})
    app.state.busy = True
    try:
        return await call_next(request)
    finally:
        app.state.busy = False


@app.get("/v1/info")
def info():
    gateway = app.state.gateway
    engine = app.state.engine
    return dict(
        available=True,
        stack=2,
        version=HYBRID_VERSION if gateway else engine.version,
        device=engine.backend,
        acceleratorConfigured=bool(gateway),
        languages=["zh", "ja", "en"],
        orientations=["auto", "vertical", "horizontal", "mixed"],
    )


def decode(data):
    try:
        with Image.open(io.BytesIO(data)) as im:
            if im.width * im.height > 12_000_000 or max(im.size) > 8192 or min(im.size) < 8:
                raise HTTPException(413)
            rgb = np.asarray(ImageOps.exif_transpose(im).convert("RGB"))
            return cv2.cvtColor(rgb, cv2.COLOR_RGB2BGR)
    except (OSError, ValueError, Image.DecompressionBombError):
        raise HTTPException(422, "Invalid page") from None


def qr_boxes(img):
    """Detect positions only. QR content must never be followed or passed to OCR prompts."""
    h, w = img.shape[:2]
    small = cv2.resize(img, (max(1, round(w*1200/max(w,h))), max(1, round(h*1200/max(w,h)))),
                       interpolation=cv2.INTER_AREA) if max(w,h)>1200 else img
    try:
        ok, points = cv2.QRCodeDetector().detectMulti(small)
    except cv2.error:
        return []
    if not ok or points is None:
        return []
    h, w = small.shape[:2]
    boxes = []
    for poly in points[:12]:
        left, top = poly.min(axis=0)
        right, bottom = poly.max(axis=0)
        box = [float(np.clip(v, 0, 1)) for v in (left/w, top/h, right/w, bottom/h)]
        if box[0] < box[2] and box[1] < box[3]:
            boxes.append(box)
    return boxes


@app.post("/v1/layout/detect")
@app.post("/v1/balloon/detect")
@app.post("/v1/text/detect")
@app.post("/v1/text/orientation")
@app.post("/v1/ocr/region")
@app.post("/v1/ocr/batch")
@app.post("/v1/page/analyze")
def analyze(
    request: Request,
    image: UploadFile,
    pageNumber: int = Form(1, ge=1),
    language: Literal["zh", "ja", "en", "auto"] = Form("auto"),
    orientation: Literal["auto", "horizontal", "vertical", "mixed"] = Form("auto"),
    direction: Literal["auto", "rtl", "ltr"] = Form("auto"),
    mode: Literal["FAST", "STANDARD", "DEEP"] = Form("STANDARD"),
    qrOnly: bool = Form(False),
    box: str = Form("0,0,1,1", max_length=100),
):
    data = image.file.read(MAX_BYTES + 1)
    if len(data) > MAX_BYTES:
        raise HTTPException(413)
    img = decode(data)
    engine = app.state.engine
    path = request.url.path
    if path == "/v1/page/analyze" and qrOnly:
        return dict(pageNumber=pageNumber, modelVersion=HYBRID_VERSION if app.state.gateway else engine.version,
                    qrBoxes=qr_boxes(img))
    if path in ("/v1/layout/detect", "/v1/balloon/detect"):
        regions = engine.regions(img)
        if "balloon" in path:
            regions = [r for r in regions if r["kind"] == "bubble"]
        return dict(pageNumber=pageNumber, modelVersion=engine.version, regions=regions)
    try:
        x, y, r, b = map(float, box.split(","))
        if not (0 <= x < r <= 1 and 0 <= y < b <= 1):
            raise ValueError()
    except ValueError:
        raise HTTPException(422, "Invalid box") from None
    # Batch means all text regions on ONE page. Books are streamed page by page.
    if app.state.gateway and path in ("/v1/page/analyze", "/v1/ocr/batch"):
        result = app.state.gateway.analyze(
            engine, data, img, pageNumber, language, orientation, direction, mode
        )
    else:
        result = engine.analyze(
            img, pageNumber, language, orientation, direction, mode, path.endswith("/region"), [x, y, r, b]
        )
    if path == "/v1/page/analyze":
        result["qrBoxes"] = qr_boxes(img)
    return result


class Item(BaseModel):
    id: str = Field(min_length=1, max_length=40)
    kind: Literal["panel", "bubble", "text"]
    box: tuple[float, float, float, float]
    orientation: Literal["vertical", "horizontal"] = "horizontal"


class Order(BaseModel):
    items: list[Item] = Field(max_length=350)
    direction: Literal["rtl", "ltr"]


@app.post("/v1/reading-order")
def order(body: Order):
    items = [i.model_dump() for i in body.items]
    if len({i.id for i in body.items}) != len(items):
        raise HTTPException(422)
    return reading_order(
        [i for i in items if i["kind"] != "text"], [i for i in items if i["kind"] == "text"], body.direction
    )
