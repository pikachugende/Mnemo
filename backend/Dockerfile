FROM python:3.12-slim AS runtime

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    PIP_NO_CACHE_DIR=1

RUN groupadd --system --gid 10001 mnemo \
    && useradd --system --uid 10001 --gid mnemo --home-dir /app mnemo

WORKDIR /app
COPY pyproject.toml ./
COPY app ./app
RUN python -m pip install --upgrade pip \
    && python -m pip install '.[local-transcription,local-embeddings]'

RUN mkdir -p /app/.cache /data/objects && chown -R mnemo:mnemo /app /data
USER mnemo

EXPOSE 8080
CMD ["uvicorn", "app.main:app", "--host", "0.0.0.0", "--port", "8080", "--proxy-headers"]
