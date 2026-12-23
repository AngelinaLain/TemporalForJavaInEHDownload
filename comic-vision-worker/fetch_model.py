"""Install the pinned, CPU-sized panel and balloon detector. No remote code."""
import hashlib
import os
from pathlib import Path
import urllib.request

URL = ("https://huggingface.co/Gunnm92/comic-panel-bubble-detection-yolo13n/"
       "resolve/891e15bc042279aab8718861e514805ec2dd23bd/onnx/yolo13n_panel-bubble_det_640_op18.onnx")
DIGEST = "506242d8ce2239cf572f3951dafb433ddf630b3df5ab6389b7dd0d1de474a465"
PATH = Path(os.getenv("PANEL_MODEL", "layout.onnx"))


def verify(path=PATH):
    with path.open("rb") as src:
        if hashlib.file_digest(src, "sha256").hexdigest() != DIGEST:
            raise ValueError("Unexpected panel detector checksum")


if __name__ == "__main__":
    import time
    tmp = PATH.with_suffix(".partial")
    for attempt in range(5):
        try:
            with urllib.request.urlopen(URL, timeout=90) as response:
                tmp.write_bytes(response.read(12_000_000))
            verify(tmp)
            tmp.replace(PATH)
            break
        except (OSError, ValueError):
            if attempt == 4:
                raise RuntimeError("Could not install panel model") from None
            time.sleep(2 ** attempt)
