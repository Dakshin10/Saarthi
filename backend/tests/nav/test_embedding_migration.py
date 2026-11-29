"""Phase 1 tests: gemini-embedding-2 migration, model versioning, Alembic, and re-embedding."""
from __future__ import annotations

import math
import sys
from collections.abc import Sequence
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import AsyncMock, MagicMock, patch

import pytest
from alembic import command
from alembic.config import Config
from sqlalchemy import create_engine, inspect, select
from sqlalchemy.dialects import postgresql, sqlite

from app.core import config as app_config
from app.db.database import get_session_factory
from app.db.models import EmbeddingVector, NavDestinationRow
from app.integrations.embedder import (
    GeminiEmbedder,
    GeminiRateLimitedError,
    get_embedder,
    set_embedder,
)
from app.nav.importer import import_all_recipes
from app.nav.reembed import reembed_destinations
from app.nav.search import search_destinations

ROOT = Path(__file__).resolve().parents[3]
BACKEND_ROOT = ROOT / "backend"


class _FakeEmbedder:
    def __init__(
        self,
        *,
        model_name: str = "gemini-embedding-2",
        dimension: int = 768,
        version: str = "1",
        rate_limit_failures_before_ok: int = 0,
        fail_always_after_calls: int | None = None,
    ) -> None:
        self.model_name = model_name
        self.dimension = dimension
        self.version = version
        self._remaining_429 = rate_limit_failures_before_ok
        self._fail_always_after_calls = fail_always_after_calls
        self.calls: list[list[str]] = []

    async def embed(
        self,
        text: str,
        *,
        task_type: str = "RETRIEVAL_QUERY",
        timeout_seconds: float | None = None,
    ) -> list[float] | None:
        _ = (task_type, timeout_seconds)
        batch = await self.embed_batch([text], task_type=task_type)
        return batch[0]

    async def embed_batch(
        self,
        texts: Sequence[str],
        *,
        task_type: str = "RETRIEVAL_DOCUMENT",
        timeout_seconds: float | None = None,
    ) -> list[list[float] | None]:
        _ = (task_type, timeout_seconds)
        self.calls.append(list(texts))
        if (
            self._fail_always_after_calls is not None
            and len(self.calls) > self._fail_always_after_calls
        ):
            raise GeminiRateLimitedError("Gemini 429 persistent")
        if self._remaining_429 > 0:
            self._remaining_429 -= 1
            raise GeminiRateLimitedError("Gemini 429 transient")
        out: list[list[float] | None] = []
        for idx, txt in enumerate(texts):
            vec = [0.0] * self.dimension
            vec[idx % self.dimension] = 1.0
            vec[(len(txt) + 1) % self.dimension] = 0.5
            norm = math.sqrt(sum(v * v for v in vec))
            out.append([v / norm for v in vec])
        return out


@pytest.mark.asyncio
async def test_gemini_embedder_uses_google_genai_768_and_normalizes() -> None:
    captured: list[dict[str, object]] = []

    def _fake_embed_content(**kwargs: object) -> object:
        captured.append(dict(kwargs))
        contents = kwargs["contents"]
        count = len(contents) if isinstance(contents, list) else 1
        embs = [SimpleNamespace(values=[3.0, 4.0] + [0.0] * 766) for _ in range(count)]
        return SimpleNamespace(embeddings=embs)

    fake_client = SimpleNamespace(models=SimpleNamespace(embed_content=_fake_embed_content))
    with patch("google.genai.Client", return_value=fake_client):
        embedder = GeminiEmbedder(
            api_key="ci-test",
            model_name="gemini-embedding-2",
            dimension=768,
            version="1",
        )
        single = await embedder.embed("change font size", task_type="RETRIEVAL_QUERY")
        batch = await embedder.embed_batch(
            ["first screen", "   ", "second screen"],
            task_type="RETRIEVAL_DOCUMENT",
        )

    assert single is not None
    assert len(single) == 768
    norm = math.sqrt(sum(v * v for v in single))
    assert norm == pytest.approx(1.0, abs=1e-6)
    assert single[0] == pytest.approx(0.6, abs=1e-6)
    assert single[1] == pytest.approx(0.8, abs=1e-6)

    assert captured[0]["model"] == "gemini-embedding-2"
    cfg0: object = captured[0]["config"]
    assert cfg0.output_dimensionality == 768  # type: ignore[attr-defined]
    assert cfg0.task_type == "RETRIEVAL_QUERY"  # type: ignore[attr-defined]

    # Batch preserves None slot for blank text and wraps multi-text items cleanly.
    assert len(batch) == 3
    assert batch[0] is not None and len(batch[0]) == 768
    assert batch[1] is None
    assert batch[2] is not None and len(batch[2]) == 768
    assert isinstance(captured[1]["contents"], list)
    assert len(captured[1]["contents"]) == 2


@pytest.mark.asyncio
async def test_gemini_embedder_raises_on_429_rate_limit() -> None:
    def _boom(**_kwargs: object) -> object:
        raise RuntimeError("429 RESOURCE_EXHAUSTED quota exceeded")

    fake_client = SimpleNamespace(models=SimpleNamespace(embed_content=_boom))
    with patch("google.genai.Client", return_value=fake_client):
        embedder = GeminiEmbedder(api_key="ci-test")
        with pytest.raises(GeminiRateLimitedError):
            await embedder.embed("hello")


def test_embedding_vector_sqlite_and_postgres_dialects(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setenv("EMBEDDING_DIM", "768")
    old_settings = app_config._settings
    app_config._settings = None
    try:
        vec_type = EmbeddingVector()
        pg_compiled = vec_type.load_dialect_impl(postgresql.dialect())
        sq_compiled = vec_type.load_dialect_impl(sqlite.dialect())
        assert pg_compiled.get_col_spec() == "VECTOR(768)"
        assert sq_compiled.__class__.__name__ == "Text"

        bound_sq = vec_type.process_bind_param([0.1, 0.2], sqlite.dialect())
        assert bound_sq == "[0.1, 0.2]"
        assert vec_type.process_result_value(bound_sq, sqlite.dialect()) == [0.1, 0.2]
        assert vec_type.process_result_value("   ", sqlite.dialect()) is None
        bound_pg = vec_type.process_bind_param([0.1, 0.2], postgresql.dialect())
        assert bound_pg == "[0.1,0.2]"
    finally:
        app_config._settings = old_settings


@pytest.mark.asyncio
async def test_search_ignores_vectors_from_other_embedding_models() -> None:
    async with get_session_factory()() as db:
        await import_all_recipes(db, compute_embeddings=False)
        rows = list((await db.execute(select(NavDestinationRow))).scalars().all())
        for r in rows:
            if r.id == "wa.settings.chats.font_size":
                # Stale/other-model vectors must never be compared via cosine similarity.
                r.embedding = [1.0, 0.0, 0.0, 0.0]
                r.embedding_model = "legacy-retired-model"
                r.embedding_version = "0"
            elif r.id == "wa.settings.chats.wallpaper":
                r.embedding = [1.0, 0.0, 0.0, 0.0]
                r.embedding_model = get_embedder().model_name
                r.embedding_version = get_embedder().version
            else:
                r.embedding = [0.0, 1.0, 0.0, 0.0]
                r.embedding_model = get_embedder().model_name
                r.embedding_version = get_embedder().version
        await db.commit()

        # Vector [1,0,0,0] matches wallpaper (active model), ignoring font_size (legacy model).
        with patch("app.nav.search.embed_text", new=AsyncMock(return_value=[1.0, 0.0, 0.0, 0.0])):
            hits = await search_destinations(
                db,
                "completely unrelated vector query",
                app_package="com.whatsapp",
                language="en",
                top_k=5,
            )

        by_id = {h.destination.id: h for h in hits}
        assert "wa.settings.chats.wallpaper" in by_id
        assert by_id["wa.settings.chats.wallpaper"].used_embedding is True
        # Legacy-model row was excluded from vector comparison and had zero lexical overlap.
        assert "wa.settings.chats.font_size" not in by_id

        # Lexical query for font size falls back cleanly on the stale-model row.
        with patch("app.nav.search.embed_text", new=AsyncMock(return_value=[0.0, 0.0, 1.0, 0.0])):
            lex_hits = await search_destinations(
                db,
                "font size",
                app_package="com.whatsapp",
                language="en",
                top_k=5,
            )
        font_hit = next(h for h in lex_hits if h.destination.id == "wa.settings.chats.font_size")
        assert font_hit.used_embedding is False


@pytest.mark.asyncio
async def test_reembed_idempotent_batches_backoff_and_resume() -> None:
    fake_embedder = _FakeEmbedder(model_name="gemini-embedding-2", dimension=768, version="1")
    try:
        set_embedder(fake_embedder)
        async with get_session_factory()() as db:
            await import_all_recipes(db, compute_embeddings=False)
            rows = list(
                (await db.execute(select(NavDestinationRow).order_by(NavDestinationRow.pk.asc())))
                .scalars()
                .all()
            )
            assert len(rows) >= 4
            # Mark first row as already up-to-date, second row with stale model, others NULL
            rows[0].embedding = [1.0] + [0.0] * 767
            rows[0].embedding_model = "gemini-embedding-2"
            rows[0].embedding_version = "1"
            rows[1].embedding = [1.0, 0.0, 0.0, 0.0]
            rows[1].embedding_model = "old-model"
            rows[1].embedding_version = "0"
            await db.commit()

            # First run updates only missing/stale rows in batches of 2
            s1 = await reembed_destinations(db, batch_size=2)
            assert s1.skipped == 1
            assert s1.updated == len(rows) - 1
            assert s1.failed == 0
            assert s1.rate_limited_stopped is False

            # Second run is 100% idempotent (0 updates)
            s2 = await reembed_destinations(db, batch_size=2)
            assert s2.updated == 0
            assert s2.skipped == len(rows)

        # Verify 429 exponential backoff recovers transiently
        async with get_session_factory()() as db:
            backoff_embedder = _FakeEmbedder(rate_limit_failures_before_ok=2)
            sleeps: list[float] = []

            async def _fake_sleep(delay: float) -> None:
                sleeps.append(delay)

            s_retry = await reembed_destinations(
                db,
                embedder=backoff_embedder,
                batch_size=2,
                force=True,
                base_backoff_seconds=0.5,
                sleep_fn=_fake_sleep,
            )
            assert s_retry.retries == 2
            assert sleeps == [0.5, 1.0]
            assert s_retry.updated == len(rows)
            assert s_retry.rate_limited_stopped is False

        # Verify persistent 429 on batch 2 preserves committed batch 1 and resumes cleanly
        async with get_session_factory()() as db:
            rows = list(
                (await db.execute(select(NavDestinationRow).order_by(NavDestinationRow.pk.asc())))
                .scalars()
                .all()
            )
            for r in rows:
                r.embedding = None
                r.embedding_model = None
                r.embedding_version = None
            await db.commit()

            partial_embedder = _FakeEmbedder(fail_always_after_calls=1)
            partial_sleeps: list[float] = []

            async def _fake_sleep_partial(delay: float) -> None:
                partial_sleeps.append(delay)

            s_part = await reembed_destinations(
                db,
                embedder=partial_embedder,
                batch_size=2,
                max_retries=2,
                base_backoff_seconds=0.25,
                sleep_fn=_fake_sleep_partial,
            )
            assert s_part.rate_limited_stopped is True
            assert s_part.updated == 2
            assert partial_sleeps == [0.25, 0.5]

            resumed_embedder = _FakeEmbedder()
            s_resume = await reembed_destinations(db, embedder=resumed_embedder, batch_size=2)
            assert s_resume.skipped == 2
            assert s_resume.updated == len(rows) - 2
            assert s_resume.rate_limited_stopped is False
    finally:
        set_embedder(None)


def test_cli_reembed_dry_run(monkeypatch: pytest.MonkeyPatch) -> None:
    if str(ROOT) not in sys.path:
        sys.path.insert(0, str(ROOT))
    from scripts import reembed as reembed_cli

    from app.db import database as db_mod
    from app.nav import reembed as reembed_mod

    monkeypatch.setattr(
        reembed_mod,
        "reembed_destinations",
        AsyncMock(return_value=MagicMock(
            total_scanned=4,
            updated=4,
            skipped=0,
            failed=0,
            batches=2,
            retries=0,
            last_pk=4,
            rate_limited_stopped=False,
        )),
    )
    monkeypatch.setattr(db_mod, "init_db", AsyncMock())
    monkeypatch.setattr(
        db_mod,
        "get_session_factory",
        MagicMock(
            return_value=MagicMock(
                return_value=MagicMock(
                    __aenter__=AsyncMock(return_value=MagicMock()),
                    __aexit__=AsyncMock(return_value=False),
                )
            )
        ),
    )
    rc = reembed_cli.main(["--batch-size", "2", "--dry-run"])
    assert rc == 0


def test_alembic_migrations_sqlite_upgrade_and_downgrade(tmp_path: Path) -> None:
    db_file = tmp_path / "alembic_ci.db"
    sync_url = f"sqlite:///{db_file.as_posix()}"
    cfg = Config(str(BACKEND_ROOT / "alembic.ini"))
    cfg.set_main_option("script_location", str(BACKEND_ROOT / "app" / "db" / "alembic"))

    sync_engine = create_engine(sync_url)
    try:
        with sync_engine.connect() as conn:
            cfg.attributes["connection"] = conn
            command.upgrade(cfg, "head")
            cols = {c["name"] for c in inspect(conn).get_columns("nav_destinations")}
            idxs = {i["name"] for i in inspect(conn).get_indexes("nav_destinations")}
            assert {"embedding", "embedding_model", "embedding_version"} <= cols
            assert "idx_nav_destinations_emb_model" in idxs

            command.downgrade(cfg, "0001_baseline")
            cols_down = {c["name"] for c in inspect(conn).get_columns("nav_destinations")}
            assert "embedding_model" not in cols_down
            assert "embedding_version" not in cols_down

            command.upgrade(cfg, "head")
            cols_reup = {c["name"] for c in inspect(conn).get_columns("nav_destinations")}
            assert {"embedding_model", "embedding_version"} <= cols_reup
    finally:
        sync_engine.dispose()
