"""CTD line maps, MangaLens instances and PP-OCRv6 Medium CTC on CPU."""

import math
import os

import cv2
import numpy as np
import onnxruntime as ort
import yaml

from geometry import components, corners, shape, square
from models import ROOT, verified


def panels(img):
    # Find white gutters bounded by ink. Leave borderless panels unassigned.
    h, w = img.shape[:2]
    gray = cv2.cvtColor(img, cv2.COLOR_BGR2GRAY)
    ink = cv2.threshold(gray, 205, 255, cv2.THRESH_BINARY_INV)[1]
    k = max(2, min(h, w) // 350)
    ink = cv2.morphologyEx(ink, cv2.MORPH_CLOSE, np.ones((k, k), np.uint8))
    out = []
    for c in components(ink, 0.045 * w * h)[:40]:
        x, y, bw, bh = cv2.boundingRect(c)
        approx = cv2.approxPolyDP(c, 0.018 * cv2.arcLength(c, True), True)
        if (
            bw > 0.14 * w
            and bh > 0.12 * h
            and 3 <= len(approx) <= 8
            and cv2.isContourConvex(approx)
            and 0.65 * bw * bh < cv2.contourArea(c) < 0.96 * w * h
        ):
            out.append(shape("panel", approx, cv2.contourArea(c) / (bw * bh), w, h, "contour"))
    return out


class CPU:
    def __init__(self):
        ort.disable_telemetry_events()
        opts = ort.SessionOptions()
        opts.intra_op_num_threads = max(1, min(4, int(os.getenv("COMIC_THREADS", "2"))))
        opts.inter_op_num_threads = 1
        opts.enable_cpu_mem_arena = False
        opts.enable_mem_pattern = False

        def session(path):
            return ort.InferenceSession(str(path), opts, providers=["CPUExecutionProvider"])

        cv2.setNumThreads(opts.intra_op_num_threads)
        self.det = cv2.dnn.readNetFromONNX(str(verified("ctd.onnx")))
        self.lens = session(ROOT / "mangalens.onnx")
        self.rec = session(verified("medium.onnx"))
        data = yaml.safe_load(verified("medium.yml").read_text("utf8"))
        self.alphabet = [""] + [str(c) for c in data["PostProcess"]["character_dict"]]
        if " " not in self.alphabet:
            self.alphabet.append(" ")
        if self.rec.get_outputs()[0].shape[-1] != len(self.alphabet):
            raise ValueError("Mismatched PP-OCRv6 alphabet")

    def lines(self, img):
        h, w = img.shape[:2]
        padded, (_, _, nw, nh) = square(img, 1024, False, 0)
        tensor = padded.transpose(2, 0, 1)[None].astype(np.float32) / 255
        self.det.setInput(tensor)
        field = self.det.forward("det")[0, 0, :nh, :nw]
        boxes = []
        for contour in components(field > 0.3, 7)[:500]:
            rect = cv2.minAreaRect(contour)
            rw, rh = rect[1]
            if min(rw, rh) < 2:
                continue
            x, y, bw, bh = cv2.boundingRect(contour)
            m = np.zeros((bh, bw), np.uint8)
            cv2.drawContours(m, [contour - (x, y)], -1, 1, -1)
            if cv2.mean(field[y : y + bh, x : x + bw], mask=m)[0] < 0.52:
                continue
            pad = 1.5 * rw * rh / (2 * (rw + rh))
            expanded = cv2.boxPoints((rect[0], (rw + 2 * pad, rh + 2 * pad), rect[2]))
            boxes.append(np.float32(np.clip(corners(expanded) * [w / nw, h / nh], 0, [w - 1, h - 1])))
        return boxes

    def regions(self, img):
        h, w = img.shape[:2]
        padded, (x, y, nw, nh) = square(img, 960)
        tensor = padded[:, :, ::-1].transpose(2, 0, 1)[None].astype(np.float32) / 255
        preds, proto = self.lens.run(None, {self.lens.get_inputs()[0].name: tensor})
        proto = proto[0]
        a = preds[0]
        if a.shape[0] < a.shape[1] and a.shape[0] < 256:
            a = a.T
            scores = a[:, 4 : -len(proto)].max(axis=1)
            boxes = a[:, :4].copy()
            boxes[:, :2] -= boxes[:, 2:] / 2
            ids = cv2.dnn.NMSBoxes(boxes.tolist(), scores.tolist(), 0.25, 0.65)
            targets = [(boxes[i], scores[i], a[i, -len(proto) :]) for i in np.asarray(ids).ravel()[:100]]
        else:
            targets = [
                ((l, t, r - l, b - t), s, coeff) for l, t, r, b, s, _, *coeff in a[:100] if s >= 0.25
            ]
        out = panels(img)
        for (l, t, bw, bh), score, coeff in targets:
            logits = np.einsum("i,ijk->jk", np.float32(coeff), proto)
            left, top = max(x, int(l)), max(y, int(t))
            right, bottom = min(x + nw, math.ceil(l + bw)), min(y + nh, math.ceil(t + bh))
            if right - left < 3 or bottom - top < 3:
                continue
            mask = cv2.resize(logits, (960, 960))[top:bottom, left:right] > 0
            polys = components(mask, 12)
            if polys:
                poly = (polys[0].reshape(-1, 2) + [left - x, top - y]) * [w / nw, h / nh]
                out.append(shape("bubble", poly, score, w, h, "mangalens"))
        return out

    def recognize(self, crops):
        results = []
        for crop in crops:
            h, w = crop.shape[:2]
            width = min(1344, max(8, math.ceil(48 * w / h)))
            data = np.zeros((1, 3, 48, max(320, width)), np.float32)
            data[0, :, :, :width] = cv2.resize(crop, (width, 48)).transpose(2, 0, 1) / 127.5 - 1
            probs = self.rec.run(None, {"x": data})[0][0]
            ids = probs.argmax(axis=1)
            keep = (ids != 0) & np.r_[True, ids[1:] != ids[:-1]]
            text = "".join(self.alphabet[i] for i in ids[keep]).strip()
            results.append((text, float(probs[keep, ids[keep]].mean()) if keep.any() else 0.0))
        return results
