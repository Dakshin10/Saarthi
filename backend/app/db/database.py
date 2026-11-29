"""Database engine and session factory."""
from __future__ import annotations

import asyncio
from collections.abc import AsyncGenerator

from sqlalchemy import event, text
from sqlalchemy.ext.asyncio import (
    AsyncEngine,
    AsyncSession,
    async_sessionmaker,
    create_async_engine,
)
from sqlalchemy.orm import DeclarativeBase

from app.core.config import get_settings
from app.core.logging import get_logger

log = get_logger(__name__)

_engine: AsyncEngine | None = None
_session_factory: async_sessionmaker[AsyncSession] | None = None


def get_engine() -> AsyncEngine:
    global _engine
    if _engine is None:
        settings = get_settings()
        db_url = settings.database_url
        if settings.app_env == "test" and "postgresql" in db_url:
            db_url = "sqlite+aiosqlite:///./test.db"
        _engine = create_async_engine(
            db_url,
            echo=False,
            connect_args={"check_same_thread": False} if "sqlite" in db_url else {},
        )
        if "sqlite" in db_url:

            @event.listens_for(_engine.sync_engine, "connect")
            def _set_sqlite_pragma(dbapi_conn: object, _conn_record: object) -> None:
                cursor = dbapi_conn.cursor()  # type: ignore[attr-defined]
                cursor.execute("PRAGMA foreign_keys=ON")
                cursor.close()

    return _engine


def get_session_factory() -> async_sessionmaker[AsyncSession]:
    global _session_factory
    if _session_factory is None:
        _session_factory = async_sessionmaker(
            get_engine(), expire_on_commit=False, class_=AsyncSession
        )
    return _session_factory


async def init_db(*, drop_first: bool = False) -> None:
    """Create all tables with exponential backoff on transient DB connection errors."""
    settings = get_settings()
    engine = get_engine()
    delays = (0.5, 1.0, 2.0, 4.0, 8.0, 10.0)
    attempts = (
        1
        if settings.app_env == "test" or engine.dialect.name == "sqlite"
        else len(delays) + 1
    )

    last_exc: Exception | None = None
    for attempt in range(1, attempts + 1):
        try:
            async with engine.begin() as conn:
                if engine.dialect.name == "postgresql":
                    await conn.execute(text("CREATE EXTENSION IF NOT EXISTS vector"))
                if drop_first:
                    await conn.run_sync(Base.metadata.drop_all)
                await conn.run_sync(Base.metadata.create_all)
                if engine.dialect.name == "postgresql":
                    for ddl in (
                        "ALTER TABLE preferences ADD COLUMN IF NOT EXISTS "
                        "consent_trace BOOLEAN NOT NULL DEFAULT FALSE",
                        "ALTER TABLE nav_screens ADD COLUMN IF NOT EXISTS page_key VARCHAR(128)",
                        "ALTER TABLE nav_screens ADD COLUMN IF NOT EXISTS page_description TEXT",
                        "ALTER TABLE nav_screens ADD COLUMN IF NOT EXISTS page_summary_json TEXT",
                        "ALTER TABLE nav_screens ADD COLUMN IF NOT EXISTS app_version VARCHAR(64)",
                        "ALTER TABLE nav_screens ADD COLUMN IF NOT EXISTS "
                        "explored_at TIMESTAMPTZ",
                    ):
                        await conn.execute(text(ddl))
                elif engine.dialect.name == "sqlite":
                    cols_res = await conn.execute(text("PRAGMA table_info(nav_screens)"))
                    existing_cols = {row[1] for row in cols_res.fetchall()}
                    for col_name, col_type in (
                        ("page_key", "VARCHAR(128)"),
                        ("page_description", "TEXT"),
                        ("page_summary_json", "TEXT"),
                        ("app_version", "VARCHAR(64)"),
                        ("explored_at", "DATETIME"),
                    ):
                        if col_name not in existing_cols:
                            await conn.execute(
                                text(f"ALTER TABLE nav_screens ADD COLUMN {col_name} {col_type}")
                            )
            return
        except Exception as exc:
            last_exc = exc
            if attempt >= attempts:
                break
            delay = delays[attempt - 1]
            log.warning(
                "init_db_retry",
                attempt=attempt,
                delay_seconds=delay,
                error=type(exc).__name__,
            )
            await asyncio.sleep(delay)

    if last_exc is not None:
        raise last_exc


async def get_db() -> AsyncGenerator[AsyncSession, None]:
    async with get_session_factory()() as session:
        yield session


class Base(DeclarativeBase):
    pass
