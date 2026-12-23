"""Build-time conversion. Production CPU containers only use ONNX Runtime."""

import os
from pathlib import Path

from models import verified

if __name__ == "__main__":
    os.environ["YOLO_OFFLINE"] = "true"
    from ultralytics import YOLO

    model = YOLO(str(verified("mangalens.pt")), task="segment")
    print(model.names)
    export = model.export(
        format="onnx", imgsz=960, opset=17, simplify=False, dynamic=False, device="cpu", nms=False, batch=1
    )
    print(Path(export).name)
