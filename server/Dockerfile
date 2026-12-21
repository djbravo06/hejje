FROM python:3.12-slim

WORKDIR /app
COPY server.py /app/server.py
COPY dashboard.html /app/dashboard.html

ENV HEJJE_HOST=0.0.0.0 \
    HEJJE_PORT=8420 \
    HEJJE_DATA_DIR=/data \
    PYTHONUNBUFFERED=1

VOLUME ["/data"]
EXPOSE 8420

HEALTHCHECK --interval=30s --timeout=5s --retries=3 \
  CMD python3 -c "import urllib.request; urllib.request.urlopen('http://127.0.0.1:8420/api/health', timeout=3)" || exit 1

CMD ["python3", "/app/server.py"]
