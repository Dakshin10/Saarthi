FROM python:3.12-slim

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    PORT=8000 \
    SAARTHI_REGION=asia-south1

WORKDIR /app

RUN groupadd --system saarthi && useradd --system --gid saarthi saarthi

RUN pip install --no-cache-dir --retries 5 --timeout 60 \
    fastapi "uvicorn[standard]" pydantic pydantic-settings \
    "sqlalchemy[asyncio]" asyncpg aiosqlite pgvector alembic httpx \
    "python-jose[cryptography]" passlib structlog python-dotenv websockets \
    langgraph google-genai google-generativeai "redis>=5.0" \
    opentelemetry-api opentelemetry-sdk opentelemetry-exporter-otlp

COPY --chown=saarthi:saarthi . .

USER saarthi

EXPOSE 8000

HEALTHCHECK --interval=30s --timeout=5s --start-period=15s --retries=3 \
    CMD python -c "import os,urllib.request; urllib.request.urlopen(f'http://127.0.0.1:{os.environ.get(\"PORT\",\"8000\")}/v1/health')" || exit 1

CMD ["sh", "-c", "uvicorn app.main:app --host 0.0.0.0 --port ${PORT:-8000} --proxy-headers"]
