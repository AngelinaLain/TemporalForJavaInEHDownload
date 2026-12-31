FROM python:3.12-slim
WORKDIR /app
COPY requirements.txt .
RUN pip install --no-cache-dir --upgrade -r requirements.txt
COPY worker.py pixiv_client.py novel_images.py chapter_stage.py ./
COPY payload_codec.py .
COPY traffic_control.py .
COPY proxy_settings.py .
RUN useradd --system --uid 10001 pixiv
USER pixiv
ENTRYPOINT ["python", "-u", "worker.py"]
