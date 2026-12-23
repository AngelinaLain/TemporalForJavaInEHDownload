FROM python:3.12-slim AS base
ENV PYTHONUNBUFFERED=1 PYTHONDONTWRITEBYTECODE=1 OMP_NUM_THREADS=2 OPENBLAS_NUM_THREADS=1
WORKDIR /srv
RUN apt-get update && apt-get install -y --no-install-recommends libglib2.0-0 libgl1 && rm -rf /var/lib/apt/lists/*
FROM base AS export
COPY models.py models.json export_lens.py ./
RUN python models.py cpu
RUN --mount=type=cache,target=/root/.cache/pip pip install --timeout 90 --no-deps torch==2.10.0 torchvision==0.25.0 --index-url https://download.pytorch.org/whl/cpu \
 && pip install --timeout 90 ultralytics==8.4.14 onnx==1.24.0 onnxruntime==1.32.0 \
 && python export_lens.py

FROM base
COPY requirements.txt .
RUN --mount=type=cache,target=/root/.cache/pip pip install --timeout 90 -r requirements.txt
COPY --from=export /srv/models/*.onnx /srv/models/medium.yml /srv/models/
COPY app.py cpu.py geometry.py vision.py gateway.py models.py models.json ./
USER 65534
CMD ["uvicorn","app:app","--host","0.0.0.0","--port","8090","--no-access-log","--workers","1"]
