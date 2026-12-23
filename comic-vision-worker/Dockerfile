FROM python:3.12-slim
ENV PYTHONUNBUFFERED=1 PYTHONDONTWRITEBYTECODE=1 OMP_NUM_THREADS=2 OPENBLAS_NUM_THREADS=1
WORKDIR /srv
RUN apt-get update && apt-get install -y --no-install-recommends libglib2.0-0 libgl1 && rm -rf /var/lib/apt/lists/*
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt
COPY fetch_model.py .
RUN python fetch_model.py
COPY app.py vision.py .
USER 65534
CMD ["uvicorn","app:app","--host","0.0.0.0","--port","8090","--no-access-log","--workers","1"]
