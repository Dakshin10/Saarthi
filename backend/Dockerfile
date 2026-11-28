FROM python:3.12-slim

WORKDIR /app

RUN pip install --no-cache-dir --retries 5 --timeout 60 \
    fastapi "uvicorn[standard]" pydantic pydantic-settings \
    "sqlalchemy[asyncio]" asyncpg pgvector alembic httpx "python-jose[cryptography]" \
    passlib structlog python-dotenv websockets \
    langgraph google-generativeai

COPY . .

EXPOSE 8000
CMD ["uvicorn", "app.main:app", "--host", "0.0.0.0", "--port", "8000"]
