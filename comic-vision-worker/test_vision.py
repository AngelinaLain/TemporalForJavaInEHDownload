import cv2
import numpy as np
from fastapi.testclient import TestClient

from app import app
from vision import rate, reading_order, upright_strip


def test_mixed_order():
    bubble = dict(id="b", kind="bubble", box=[0, 0, 1, 1])
    lines = [dict(id=str(x), box=[x, 0.1, x + 0.1, 0.9], orientation="vertical") for x in [0.1, 0.6]]
    assert reading_order([bubble], lines, "rtl")[0]["id"] == "0.6"
    assert reading_order([bubble], lines, "ltr")[0]["id"] == "0.1"
    assert lines[0]["bubbleId"] == "b"
    assert rate("...", 0.99, "auto") == 0
    assert rate("aaaaa", 0.99, "en") == 0
    assert rate("hello", 0.1, "en") < 0.45
    assert upright_strip(np.zeros((360, 60, 3), np.uint8)).shape == (48, 288, 3)


def test_inference(monkeypatch):
    monkeypatch.setenv("AI_INTERNAL_TOKEN", "test")
    with TestClient(app) as client:
        assert client.get("/v1/info").status_code == 401
        client.headers["X-AI-Internal-Token"] = "test"
        img = np.full((720, 900, 3), 255, np.uint8)
        cv2.putText(img, "HELLO WORLD", (120, 180), cv2.FONT_HERSHEY_SIMPLEX, 2, (0, 0, 0), 4)
        img[240:700, 500:600] = cv2.rotate(img[107:207, 100:560], cv2.ROTATE_90_CLOCKWISE)
        data = {"image": ("p.png", cv2.imencode(".png", img)[1].tobytes())}
        result = client.post("/v1/page/analyze", files=data, data={"pageNumber": 7}).json()
        assert result["pageNumber"] == 7
        assert {b["orientation"] for b in result["blocks"]} == {"horizontal", "vertical"}
        assert any("HELLO" in b["text"].upper() for b in result["blocks"])
        assert client.post("/v1/ocr/region", files=data, data={"box": "1,0,0,1"}).status_code == 422
        assert client.post("/v1/page/analyze", files={"image": ("x", b"invalid")}).status_code == 422


def test_polygon_ownership_and_line_join():
    from geometry import choose_parent, merge_fragments

    bubble = dict(kind="bubble", id="b", box=[0, 0, 1, 1], polygon=[[0, 0], [1, 0], [0, 1]])
    assert choose_parent([0.65, 0.65, 0.8, 0.9], [bubble]) is None
    assert choose_parent([0.1, 0.1, 0.35, 0.25], [bubble]) == "b"
    a = np.float32([[5, 5], [45, 5], [45, 15], [5, 15]])
    b = a + [39, 0]
    pair = [a, b.astype(np.float32)]
    assert len(list(merge_fragments(pair, [], 100, 100))) == 1
    assert (
        len(list(merge_fragments(pair, [dict(id="b", kind="bubble", box=[0, 0, 0.45, 0.2])], 100, 100)))
        == 2
    )


def test_accelerator_output_and_sfx():
    from vision import Engine

    class MockGPU:
        backend = "rocm"

        def detect(self, img):
            return [
                dict(kind="bubble", box=[0.1, 0.1, 0.9, 0.6]),
                dict(kind="text", box=[0.2, 0.2, 0.8, 0.5]),
                dict(kind="sfx", box=[0.2, 0.7, 0.9, 0.8]),
            ]

        def recognize(self, crops):
            return ["明天见", "轰隆隆"]

        def release(self):
            pass

    result = Engine(MockGPU()).analyze(
        np.zeros((100, 100, 3), np.uint8), 1, "zh", "auto", "auto", "STANDARD"
    )
    line, sfx = result["blocks"]
    assert line["confidence"] is None and line["accepted"] and line["bubbleId"] == "r1"
    assert sfx["kind"] == "sfx" and not sfx["accepted"] and not sfx["bubbleId"]


def test_gateway(monkeypatch):
    from unittest.mock import Mock

    import httpx
    import pytest

    from gateway import Gateway, endpoint
    from vision import CPU_VERSION, GPU_VERSION, HYBRID_VERSION

    for url in (
        "https://example.org:443",
        "http://8.8.8.8:8091",
        "http://10.0.0.2:8091/foo",
        "http://user:pass@192.168.1.1:8091",
        "http://169.254.169.254:80",
    ):
        with pytest.raises(ValueError):
            endpoint(url)
    monkeypatch.setenv("COMIC_ACCELERATOR_TOKEN", "separate")
    remote = Gateway("http://10.0.0.2:8091")
    local = Mock()
    local.analyze.side_effect = lambda *args: dict(modelVersion=CPU_VERSION, backend="cpu", blocks=[])

    def analyze():
        return remote.analyze(
            local, b"img", np.zeros((80, 80, 3), np.uint8), 1, "ja", "auto", "auto", "STANDARD"
        )

    def successful(client, url, **kwargs):
        assert kwargs["headers"] == {"X-AI-Internal-Token": "separate"}
        return httpx.Response(
            200,
            request=httpx.Request("POST", url),
            json=dict(
                pageNumber=1,
                backend="cuda",
                modelVersion=GPU_VERSION,
                regions=[],
                blocks=[
                    dict(
                        kind="unframed",
                        orientation="vertical",
                        text="ありがとう",
                        box=[0, 0, 1, 1],
                        accepted=True,
                        review=False,
                    )
                ],
            ),
        )

    monkeypatch.setattr(httpx.Client, "post", successful)
    result = analyze()
    assert result["backend"] == "cuda" and result["modelVersion"] == HYBRID_VERSION
    local.analyze.assert_not_called()
    down = Mock(side_effect=httpx.ReadTimeout("timeout"))
    monkeypatch.setattr(httpx.Client, "post", down)
    result = analyze()
    assert result["workerVersion"] == CPU_VERSION and result["modelVersion"] == HYBRID_VERSION
    assert result["fallbackReason"] == "accelerator_unavailable"
    assert analyze()["fallbackReason"] == "cooldown"
    assert down.call_count == 1

def test_qr_positions_only(monkeypatch):
    import app
    import numpy as np

    class Detector:
        def detectMulti(self, img):
            assert img.shape[:2] == (1200, 600)
            return True, np.array([[[60,120],[120,120],[120,240],[60,240]]])

    monkeypatch.setattr(app.cv2, "QRCodeDetector", Detector)
    assert app.qr_boxes(np.zeros((2400,1200,3), dtype=np.uint8)) == [[0.1, 0.1, 0.2, 0.2]]
