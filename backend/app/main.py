"""FastAPI application entry point."""
from __future__ import annotations

from collections.abc import AsyncGenerator
from contextlib import asynccontextmanager

from fastapi import FastAPI, Request, status
from fastapi.exceptions import RequestValidationError
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import JSONResponse
from sqlalchemy import func, select

from app.agent.schemas import ErrorBody, ErrorDetail
from app.api.v1 import demo, devices, health, nav_admin, preferences, safety, sessions, voice
from app.core.config import get_settings
from app.core.errors import ApiError
from app.core.logging import configure_logging, get_logger
from app.core.tracing import configure_tracing
from app.db.database import get_session_factory, init_db
from app.db.models import NavDestinationRow
from app.integrations.embedder import warm_embedder
from app.llm.factory import get_llm_client
from app.nav.importer import import_all_recipes
from app.nav.seed_importer import import_kb_seed

log = get_logger(__name__)


@asynccontextmanager
async def lifespan(app: FastAPI) -> AsyncGenerator[None, None]:
    settings = get_settings()
    configure_logging(settings.log_level)
    configure_tracing()
    llm_state = None
    embedder_status = "fallback_hash"
    if settings.app_env != "test":
        llm_state = await get_llm_client().validate_models()
        embedder_status = warm_embedder()
    log.info(
        "saarthi_startup_config",
        app_env=settings.app_env,
        groq_key_set=bool((settings.groq_api_key or "").strip()),
        llm_fast_model=settings.llm_fast_model,
        llm_reasoning_model=settings.llm_reasoning_model,
        llm_vision_model=settings.llm_vision_model,
        llm_status=llm_state.status if llm_state else "skipped_test",
        vision_enabled=llm_state.vision_enabled if llm_state else False,
        embedding_model=settings.embedding_model,
        embedder_status=embedder_status,
        redis_enabled=settings.redis_enabled,
    )
    await init_db()
    if settings.app_env != "test":
        try:
            async with get_session_factory()() as db:
                dest_count = (
                    await db.execute(
                        select(func.count()).select_from(NavDestinationRow)
                    )
                ).scalar_one()
                if dest_count == 0:
                    rec_summary = await import_all_recipes(db, compute_embeddings=True)
                    seed_summary = await import_kb_seed(db, compute_embeddings=True)
                    await db.commit()
                    log.info(
                        "saarthi_kb_autoseeded",
                        recipes_destinations=rec_summary.destinations,
                        seed_variants=seed_summary.variants_imported,
                        seed_edges=seed_summary.edges_created,
                    )
        except Exception as exc:
            log.warning("saarthi_kb_autoseed_failed", error=type(exc).__name__)
    yield


def create_app() -> FastAPI:
    app = FastAPI(
        title="Saarthi AI Backend",
        version="0.1.0",
        lifespan=lifespan,
        docs_url="/docs" if get_settings().app_env == "development" else None,
    )

    app.add_middleware(
        CORSMiddleware,
        allow_origins=["*"],
        allow_credentials=True,
        allow_methods=["*"],
        allow_headers=["*"],
    )

    @app.exception_handler(ApiError)
    async def api_error_handler(_req: Request, exc: ApiError) -> JSONResponse:
        return exc.to_response()

    @app.exception_handler(RequestValidationError)
    async def validation_error_handler(
        _req: Request, exc: RequestValidationError
    ) -> JSONResponse:
        body = ErrorBody(
            error=ErrorDetail(
                code="INVALID_EVENT",
                message=str(exc.errors()[:1]),
                retryable=False,
            )
        )
        return JSONResponse(
            status_code=status.HTTP_400_BAD_REQUEST, content=body.model_dump()
        )

    app.include_router(health.router, prefix="/v1")
    app.include_router(devices.router, prefix="/v1")
    app.include_router(voice.router, prefix="/v1")
    app.include_router(sessions.router, prefix="/v1")
    app.include_router(preferences.router, prefix="/v1")
    app.include_router(safety.router, prefix="/v1")
    app.include_router(nav_admin.router, prefix="/v1")
    app.include_router(demo.router, prefix="/v1")
    app.include_router(demo.page_router)

    return app


app = create_app()
