"""Koharu layout and Hayai region OCR. No remote model calls at runtime."""

import gc
import json
import os

os.environ["HF_HUB_OFFLINE"] = "1"
os.environ["HF_HUB_DISABLE_TELEMETRY"] = "1"
os.environ["RFDETR_DISABLE_TELEMETRY"] = "1"

import cv2
import numpy as np
import torch
from PIL import Image
from safetensors.torch import load_file

from geometry import components, shape, square
from models import MANIFEST, ROOT, verified


def load_layout(device):
    from rfdetr import RFDETRSeg2XLarge

    cfg = json.loads(verified("koharu/config.json").read_text("utf8"))
    model = RFDETRSeg2XLarge(
        pretrain_weights=None,
        resolution=cfg["resolution"],
        num_select=cfg["num_select"],
        num_classes=len(cfg["classes"]),
        device=device,
    ).model.model
    model.load_state_dict(load_file(str(verified("koharu/model.safetensors"))), strict=True)
    return model.eval().to(device)


def load_reader(device, dtype):
    from transformers import AutoConfig, AutoModel, AutoProcessor, Siglip2VisionConfig

    # Hayai includes custom Python. Verify every pinned file before importing any of it.
    for name in MANIFEST:
        if name.startswith("hayai/"):
            verified(name)
    path = str((ROOT / "hayai").resolve())
    args = dict(trust_remote_code=True, local_files_only=True)
    cfg = AutoConfig.from_pretrained(path, **args)
    cfg.vision_config = Siglip2VisionConfig(
        hidden_size=cfg.d_vision,
        intermediate_size=3072,
        num_hidden_layers=cfg.n_vision_layers,
        num_attention_heads=12,
        patch_size=16,
        num_patches=256,
        layer_norm_eps=1e-6,
        hidden_act="gelu_pytorch_tanh",
    )
    processor = AutoProcessor.from_pretrained(path, **args)
    net = AutoModel.from_pretrained(path, config=cfg, dtype=dtype, **args)
    net.drop_ids_head()
    return net.eval().to(device), processor


class Accelerator:
    def __init__(self, device="cuda"):
        if device == "cuda" and not torch.cuda.is_available():
            raise RuntimeError("GPU requested but no CUDA/ROCm device was found")
        cv2.setNumThreads(1)
        self.device = device
        self.dtype = (
            torch.float32
            if device == "cpu"
            else (torch.bfloat16 if torch.cuda.is_bf16_supported() else torch.float16)
        )
        torch.set_num_threads(int(os.getenv("COMIC_THREADS", "2")))
        self.layout = self.reader = None
        self.evict = os.getenv("COMIC_UNLOAD", "1") == "1"
        self.backend = "cpu-test" if device == "cpu" else ("rocm" if torch.version.hip else "cuda")
        for name in MANIFEST:
            if "/" in name:
                verified(name)

    def release(self):
        if self.evict:
            self.layout = self.reader = None
            gc.collect()
            if self.device == "cuda":
                torch.cuda.empty_cache()

    @torch.inference_mode()
    def detect(self, img):
        if self.layout is None:
            self.layout = load_layout(self.device)
        h, w = img.shape[:2]
        buf, (_, _, nw, nh) = square(img, 1920, False, 255)
        x = torch.from_numpy(cv2.cvtColor(buf, cv2.COLOR_BGR2RGB)).to(self.device)
        x = x.permute(2, 0, 1).unsqueeze(0).float() / 255
        x = (x - x.new_tensor([0.485, 0.456, 0.406])[None, :, None, None]) / x.new_tensor(
            [0.229, 0.224, 0.225]
        )[None, :, None, None]
        # Autocast keeps numerically sensitive layers at FP32 on both HIP and CUDA.
        with torch.autocast("cuda", dtype=self.dtype, enabled=self.device == "cuda"):
            raw = self.layout(x)
        if not all(torch.isfinite(raw[k]).all() for k in ("pred_logits", "pred_masks", "pred_boxes")):
            raw = self.layout(x.float())
        logits = raw["pred_logits"][0, :, :4].float().sigmoid()
        scores, labels = logits.max(dim=-1)
        regions = []
        for idx in scores.argsort(descending=True)[:160].tolist():
            label = int(labels[idx])
            score = float(scores[idx])
            if not np.isfinite(score) or score < (0.25, 0.3, 0.5, 0.4)[label]:
                continue
            kind = ("text", "sfx", "bubble", "panel")[label]
            plane = raw["pred_masks"][0, idx].float().cpu().numpy().squeeze()
            mask = cv2.resize(plane, (1920, 1920))[:nh, :nw] > 0
            polygons = components(mask, 10)
            if not polygons:
                continue
            contour = polygons[0]
            if kind in ("text", "sfx") and len(polygons) > 1:
                contour = cv2.convexHull(np.concatenate(polygons))
            pts = contour.reshape(-1, 2) * [w / nw, h / nh]
            item = shape(kind, pts, score, w, h, "koharu")
            l, t, r, b = item["box"]
            if min((r - l) * w, (b - t) * h) < 4:
                continue

            def duplicate(other):
                if kind != other["kind"] and not {kind, other["kind"]} <= {"text", "sfx"}:
                    return False
                a, c, d, e = other["box"]
                common = max(0, min(d, r) - max(a, l)) * max(0, min(b, e) - max(t, c))
                return common > 0.8 * min((r - l) * (b - t), (d - a) * (e - c))

            if not any(duplicate(old) for old in regions):
                regions.append(item)
        return regions

    @torch.inference_mode()
    def recognize(self, crops):
        if not crops:
            return []
        if self.reader is None:
            self.reader = load_reader(self.device, self.dtype)
        model, proc = self.reader
        result = []
        for i in range(0, len(crops), 4):
            inputs = [Image.fromarray(cv2.cvtColor(c, cv2.COLOR_BGR2RGB)) for c in crops[i : i + 4]]
            answers = model.ocr(
                inputs,
                proc,
                max_patches="auto",
                max_new_tokens=128,
                use_cuda_graph=False,
                dtype=self.dtype,
                batch_size=4,
            )
            if isinstance(answers, str):
                answers = [answers]
            if len(answers) != len(inputs):
                raise ValueError("Missing Hayai transcription")
            result.extend(s.strip() for s in answers)
        return result
