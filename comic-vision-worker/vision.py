"""CPU layout and OCR. All public rectangles are normalized EXIF-adjusted xyxy."""
import os
import re
import time
import unicodedata

import cv2
import numpy as np
import onnxruntime as ort
from rapidocr import RapidOCR
from rapidocr.ch_ppocr_rec import TextRecInput

from fetch_model import PATH, verify

VERSION = "cpu-v2.1-ppocr6-small-506242d8"
LIMIT = 140
CJK = re.compile(r"[\u3400-\u9fff\u3040-\u30ff]")
KANA = re.compile(r"[\u3040-\u30ff]")


def sort_rows(items, rtl):
    """Cluster by overlapping rows before ordering each row in reading direction."""
    rows = []
    for item in sorted(items, key=lambda i: i["box"][1]):
        _, y, _, end = item["box"]
        for row in rows:
            if min(row[1], end) - max(row[0], y) > .45 * min(end-y, row[1]-row[0]):
                row[0], row[1] = max(y, row[0]), min(end, row[1])
                row[2].append(item)
                break
        else:
            rows.append([y, end, [item]])
    return [i for _, _, row in rows for i in sorted(row, key=lambda r: r["box"][0], reverse=rtl)]


def parent(box, items):
    x, y, r, b = box
    matches = [i for i in items if i["box"][0] <= (x+r)/2 <= i["box"][2]
               and i["box"][1] <= (y+b)/2 <= i["box"][3]]
    return min(matches, key=lambda i: (i["box"][2]-i["box"][0])*(i["box"][3]-i["box"][1]),
               default={}).get("id")


def reading_order(regions, blocks, direction):
    rtl = direction == "rtl"
    panels = sort_rows([r for r in regions if r["kind"] == "panel"], rtl)
    bubbles = [r for r in regions if r["kind"] != "panel"]
    for r in bubbles:
        r["panelId"] = parent(r["box"], panels)
    by_id = {r["id"]: r for r in bubbles}
    groups = {}
    for line in blocks:
        bid = parent(line["box"], bubbles)
        panel = by_id[bid]["panelId"] if bid else parent(line["box"], panels)
        line.update(panelId=panel, bubbleId=bid, kind="bubble" if bid else "unframed")
        # A line outside a bubble must not inherit a speaker or an arbitrary bubble.
        groups.setdefault((panel, bid or line["id"]), {"box": by_id.get(bid, line)["box"],
                                                       "lines": []})["lines"].append(line)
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
    w = max(2, round(max(np.linalg.norm(tr-tl), np.linalg.norm(br-bl))))
    h = max(2, round(max(np.linalg.norm(bl-tl), np.linalg.norm(br-tr))))
    matrix = cv2.getPerspectiveTransform(np.float32(points),
                                        np.float32([[0,0], [w-1,0], [w-1,h-1], [0,h-1]]))
    return cv2.warpPerspective(img, matrix, (w, h), borderMode=cv2.BORDER_REPLICATE)


def upright_strip(img):
    """Cut an upright vertical CJK column at projection minima and concatenate glyphs."""
    h, w = img.shape[:2]
    gray = cv2.cvtColor(img, cv2.COLOR_BGR2GRAY)
    _, mask = cv2.threshold(gray, 0, 255, cv2.THRESH_BINARY_INV | cv2.THRESH_OTSU)
    ink = (mask != 0).sum(axis=1)
    if ink.mean() > w/2:
        ink = w-ink
    n = max(1, min(48, round(h/w)))
    cuts = [0]
    for i in range(1, n):
        center = round(i*h/n)
        low, high = max(cuts[-1]+1, center-round(.32*w)), min(h, center+round(.32*w)+1)
        if low < high:
            cuts.append(min(range(low,high), key=lambda j: ink[j]+abs(j-center)*.1))
    cuts.append(h)
    return np.hstack([cv2.resize(img[a:b], (48,48)) for a,b in zip(cuts,cuts[1:])])


def rate(text, confidence, lang, agreement=False):
    if not text.strip():
        return 0.
    chars = [x for x in text if not x.isspace() and not unicodedata.category(x).startswith("P")]
    if not chars:
        return 0.
    letters = sum(c.isalnum() for c in chars)/len(chars)
    cjk = sum(bool(CJK.match(c)) for c in chars)/len(chars)
    latin = sum(c.isascii() and c.isalnum() for c in chars)/len(chars)
    fit = latin if lang == "en" else cjk if lang in ("zh","ja") else max(cjk, latin)
    continuity = min(len(chars)/3, 1.)
    if re.search(r"(.)\1{4}", text):
        continuity = 0
    score = .35*confidence + .20*fit + .15*continuity + .10*letters + .10*min(len(text)/2,1)
    if agreement:
        score += .10
    return round(min(score, 1., confidence+.12), 4)


class Engine:
    def __init__(self):
        verify()
        threads = min(4, max(1, int(os.getenv("COMIC_THREADS", "2"))))
        cv2.setNumThreads(1)
        opts = ort.SessionOptions()
        opts.intra_op_num_threads = threads
        opts.inter_op_num_threads = 1
        opts.enable_cpu_mem_arena = False
        ort.disable_telemetry_events()
        self.layout = ort.InferenceSession(str(PATH), opts, providers=["CPUExecutionProvider"])
        runner = RapidOCR(params={"Global.log_level":"error",
                           "EngineConfig.onnxruntime.intra_op_num_threads":threads,
                           "EngineConfig.onnxruntime.inter_op_num_threads":1,
                           "Det.limit_type":"max", "Det.limit_side_len":1280,
                           "Rec.rec_batch_num":4})
        self.detect = runner._load_det_model()
        self.recognize = runner._load_rec_model()

    def regions(self, img):
        h,w = img.shape[:2]
        scale = 640/max(w,h)
        nw,nh = max(1,round(w*scale)),max(1,round(h*scale))
        x,y = (640-nw)//2,(640-nh)//2
        canvas = np.full((640,640,3),114,np.uint8)
        canvas[y:y+nh,x:x+nw] = cv2.resize(img,(nw,nh))
        inp = canvas[:,:,::-1].transpose(2,0,1)[None].astype("float32")/255
        pred = self.layout.run(None, {self.layout.get_inputs()[0].name:inp})[0][0].T
        out = []
        for k,name in enumerate(("panel","bubble")):
            keep = pred[pred[:,4+k] >= .32]
            if not len(keep):
                continue
            boxes = keep[:,:4].copy()
            boxes[:,:2] -= boxes[:,2:]/2
            indices = cv2.dnn.NMSBoxes(boxes.tolist(), keep[:,4+k].tolist(), .32, .48)
            for i in np.asarray(indices).ravel()[:100]:
                a,b,r,d = boxes[i]
                box = np.clip([(a-x)/nw,(b-y)/nh,(a+r-x)/nw,(b+d-y)/nh],0,1)
                if box[2]-box[0]>.005 and box[3]-box[1]>.005:
                    out.append(dict(id="r"+str(len(out)+1),kind=name,box=box.tolist(),
                                    confidence=round(float(keep[i,4+k]),4)))
        return out

    def rec(self, crops):
        if not crops:
            return []
        inp = []
        for img in crops:
            h,w = img.shape[:2]
            inp.append(cv2.resize(img,(min(1344,max(16,round(w*48/h))),48)))
        output = self.recognize(TextRecInput(img=inp,return_word_box=False))
        return [(t.strip(),float(c)) for t,c in zip(output.txts,output.scores)]

    def analyze(self, img, page, lang, orientation, direction, mode, region=False, rect=None):
        t = time.monotonic()
        h,w = img.shape[:2]
        regions = [] if region else self.regions(img)
        if region:
            x,y,r,b = rect or [0,0,1,1]
            boxes = [np.array([[x*w,y*h],[r*w,y*h],[r*w,b*h],[x*w,b*h]],np.float32)]
        else:
            boxes = self.detect(img).boxes
            boxes = [] if boxes is None else list(boxes)
        crops, blocks = [], []
        for points in boxes[:LIMIT]:
            crop = rectify(img,points)
            ch,cw = crop.shape[:2]
            if min(ch,cw)<4:
                continue
            box = np.clip(np.concatenate((points.min(axis=0),points.max(axis=0)))/[w,h,w,h],0,1)
            threshold = 1.15 if orientation=="mixed" else 1.35
            vert = orientation=="vertical" or orientation in ("auto","mixed") and ch>cw*threshold
            # Keep only scaled recognition inputs, not 140 copies of the full page.
            crop = cv2.resize(crop, (max(2,round(cw*min(1,1600/max(ch,cw),160/min(ch,cw)))),
                                     max(2,round(ch*min(1,1600/max(ch,cw),160/min(ch,cw))))))
            crops.append(crop)
            blocks.append(dict(id=f"t{len(blocks)+1}",box=box.tolist(),
                               orientation="vertical" if vert else "horizontal"))
        dt = time.monotonic()-t
        first = self.rec([cv2.rotate(c,cv2.ROTATE_90_COUNTERCLOCKWISE)
                          if b["orientation"]=="vertical" else c for c,b in zip(crops,blocks)])
        extra, indices = [], []
        for i,((txt,conf),b) in enumerate(zip(first,blocks)):
            vertical = b["orientation"]=="vertical"
            if vertical or mode=="DEEP" or rate(txt,conf,lang)<.65:
                crop = crops[i]
                indices.append(i)
                if vertical:
                    extra.append(upright_strip(crop))
                else:
                    gray = cv2.cvtColor(crop,cv2.COLOR_BGR2GRAY)
                    bw = cv2.threshold(gray,0,255,cv2.THRESH_OTSU|cv2.THRESH_BINARY)[1]
                    extra.append(cv2.cvtColor(bw,cv2.COLOR_GRAY2BGR))
        alternatives = dict(zip(indices,self.rec(extra)))
        for i,(txt,conf) in enumerate(first):
            candidates = [(txt,conf)]
            if i in alternatives:
                candidates.append(alternatives[i])
            agrees = len(candidates)>1 and candidates[0][0]==candidates[1][0]
            best,certainty = max(candidates, key=lambda x:rate(*x,lang,agrees))
            score = rate(best,certainty,lang,agrees)
            blocks[i].update(text=best,raw=txt,confidence=round(certainty,4),score=score,
                             language="ja" if KANA.search(best) else "zh" if CJK.search(best) else "en",
                             alternatives=[c[0] for c in candidates if c[0]!=best],
                             accepted=score>=.45,review=score<.65)
        if direction=="auto":
            direction="rtl" if lang=="ja" or any(b["orientation"]=="vertical" or
                        b["language"]=="ja" for b in blocks) else "ltr"
        ordered = reading_order(regions,blocks,direction)
        return dict(pageNumber=page,modelVersion=VERSION,regions=regions,blocks=ordered,
                    direction=direction,truncated=len(boxes)>LIMIT,
                    detectionMs=round(dt*1000),elapsedMs=round((time.monotonic()-t)*1000))
