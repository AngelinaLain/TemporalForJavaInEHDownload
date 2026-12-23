"""Single-flight, memory bounded CPU evidence service."""
from contextlib import asynccontextmanager
import io
import os
import secrets
from typing import Literal

import cv2
import numpy as np
from fastapi import FastAPI, Form, HTTPException, Request, UploadFile
from fastapi.responses import JSONResponse
from PIL import Image, ImageOps
from pydantic import BaseModel, Field

from vision import Engine, VERSION, reading_order

MAX_BYTES = 12 * 1024 * 1024


@asynccontextmanager
async def lifespan(app):
    app.state.token = os.environ["AI_INTERNAL_TOKEN"].strip().encode()
    if not app.state.token:
        raise RuntimeError("AI_INTERNAL_TOKEN is required")
    app.state.engine = Engine()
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
    if not size.isdigit() or len(size)>9 or int(size)>MAX_BYTES+65536:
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
    return dict(available=True, version=VERSION, device="cpu", languages=["zh","ja","en"],
                orientations=["auto","vertical","horizontal","mixed"])


def decode(data):
    try:
        with Image.open(io.BytesIO(data)) as im:
            if im.width*im.height>12_000_000 or max(im.size)>8192 or min(im.size)<8:
                raise HTTPException(413)
            rgb = np.asarray(ImageOps.exif_transpose(im).convert("RGB"))
            return cv2.cvtColor(rgb, cv2.COLOR_RGB2BGR)
    except (OSError, ValueError, Image.DecompressionBombError):
        raise HTTPException(422,"Invalid page") from None


@app.post("/v1/layout/detect")
@app.post("/v1/balloon/detect")
@app.post("/v1/text/detect")
@app.post("/v1/text/orientation")
@app.post("/v1/ocr/region")
@app.post("/v1/ocr/batch")
@app.post("/v1/page/analyze")
def analyze(request: Request, image: UploadFile, pageNumber: int = Form(1, ge=1),
            language: Literal["zh","ja","en","auto"] = Form("auto"),
            orientation: Literal["auto","horizontal","vertical","mixed"] = Form("auto"),
            direction: Literal["auto","rtl","ltr"] = Form("auto"),
            mode: Literal["FAST","STANDARD","DEEP"] = Form("STANDARD"),
            box: str = Form("0,0,1,1", max_length=100)):
    img = decode(image.file.read(MAX_BYTES))
    engine = app.state.engine
    path = request.url.path
    if path in ("/v1/layout/detect","/v1/balloon/detect"):
        regions = engine.regions(img)
        if "balloon" in path:
            regions = [r for r in regions if r["kind"]=="bubble"]
        return dict(pageNumber=pageNumber,modelVersion=VERSION,regions=regions)
    try:
        x,y,r,b = map(float,box.split(","))
        if not (0<=x<r<=1 and 0<=y<b<=1):
            raise ValueError()
    except ValueError:
        raise HTTPException(422,"Invalid box") from None
    # Batch means all text regions on ONE page. Books are streamed page by page.
    return engine.analyze(img,pageNumber,language,orientation,direction,mode,
                          path.endswith("/region"),[x,y,r,b])


class Item(BaseModel):
    id: str = Field(min_length=1,max_length=40)
    kind: Literal["panel","bubble","text"]
    box: tuple[float,float,float,float]
    orientation: Literal["vertical","horizontal"] = "horizontal"


class Order(BaseModel):
    items: list[Item] = Field(max_length=350)
    direction: Literal["rtl","ltr"]


@app.post("/v1/reading-order")
def order(body: Order):
    items = [i.model_dump() for i in body.items]
    if len({i.id for i in body.items}) != len(items):
        raise HTTPException(422)
    return reading_order([i for i in items if i["kind"]!="text"],
                         [i for i in items if i["kind"]=="text"],body.direction)
