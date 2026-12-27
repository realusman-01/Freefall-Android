FROM python:3.11-slim

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    PIP_NO_CACHE_DIR=1

RUN apt-get update && apt-get install -y --no-install-recommends \
    git build-essential \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /app
COPY gateway/requirements.txt ./requirements.txt
RUN pip install --no-cache-dir -r requirements.txt

COPY gateway ./gateway
RUN useradd --create-home --uid 10001 gateway \
    && mkdir -p /data \
    && chown -R gateway:gateway /app /data

USER gateway
ENV PORT=8000 FREEFALL_GATEWAY_DATA=/data
EXPOSE 8000
CMD ["sh", "-c", "uvicorn gateway.main:app --host 0.0.0.0 --port ${PORT} --proxy-headers --forwarded-allow-ips=*"]
