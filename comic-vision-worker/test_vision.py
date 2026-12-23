import cv2
import numpy as np
from fastapi.testclient import TestClient
from app import app
from vision import reading_order, rate, upright_strip


def test_mixed_order():
    bubble = dict(id="b",kind="bubble",box=[0,0,1,1])
    lines = [dict(id=str(x),box=[x,.1,x+.1,.9],orientation="vertical") for x in [.1,.6]]
    assert reading_order([bubble],lines,"rtl")[0]["id"]=="0.6"
    assert reading_order([bubble],lines,"ltr")[0]["id"]=="0.1"
    assert lines[0]["bubbleId"]=="b"
    assert rate("...",.99,"auto")==0
    assert rate("hello",.1,"en")<.45
    assert upright_strip(np.zeros((360,60,3),np.uint8)).shape==(48,288,3)


def test_inference(monkeypatch):
    monkeypatch.setenv("AI_INTERNAL_TOKEN","test")
    with TestClient(app) as client:
        assert client.get("/v1/info").status_code==401
        client.headers["X-AI-Internal-Token"]="test"
        img = np.full((720,900,3),255,np.uint8)
        cv2.putText(img,"HELLO WORLD",(120,180),cv2.FONT_HERSHEY_SIMPLEX,2,(0,0,0),4)
        img[240:700,500:600]=cv2.rotate(img[107:207,100:560],cv2.ROTATE_90_CLOCKWISE)
        data={"image":("p.png",cv2.imencode(".png",img)[1].tobytes())}
        result=client.post("/v1/page/analyze",files=data,data={"pageNumber":7}).json()
        assert result["pageNumber"]==7
        assert {b["orientation"] for b in result["blocks"]}=={"horizontal","vertical"}
        assert any("HELLO" in b["text"].upper() for b in result["blocks"])
        assert client.post("/v1/ocr/region",files=data,data={"box":"1,0,0,1"}).status_code==422
        assert client.post("/v1/page/analyze",files={"image":("x",b"invalid")}).status_code==422
