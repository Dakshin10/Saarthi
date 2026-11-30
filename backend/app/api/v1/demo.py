"""Public web front door: landing page at "/" plus a keyless-safe demo planner.

The Android app is the real product; this page lets anyone who opens the server port see what
Saarthi does, whether it is configured, and preview the guided steps for a request.
"""
from __future__ import annotations

from pathlib import Path

from fastapi import APIRouter
from fastapi.responses import HTMLResponse
from pydantic import BaseModel, Field

from app.core.config import get_settings
from app.core.logging import get_logger
from app.nav.app_map import has_app_map, load_app_map, plan_from_app_map

log = get_logger(__name__)

page_router = APIRouter(tags=["web"])
router = APIRouter(prefix="/demo", tags=["demo"])

_INDEX_HTML = Path(__file__).resolve().parents[2] / "web" / "index.html"
_MAX_REQUEST_CHARS = 200
_KNOWN_APPS = {"whatsapp": "com.whatsapp"}


@page_router.get("/", response_class=HTMLResponse, include_in_schema=False)
async def landing_page() -> HTMLResponse:
    return HTMLResponse(_INDEX_HTML.read_text(encoding="utf-8"))


class DemoStatus(BaseModel):
    llm_key_set: bool
    speech_to_text: str
    app_maps: list[str]


@router.get("/status", response_model=DemoStatus)
async def demo_status() -> DemoStatus:
    settings = get_settings()
    key_set = bool((settings.groq_api_key or "").strip())
    maps = [pkg for pkg in _KNOWN_APPS.values() if has_app_map(pkg)]
    return DemoStatus(
        llm_key_set=key_set,
        speech_to_text=settings.groq_stt_model if key_set else "key not set",
        app_maps=maps,
    )


class DemoPlanRequest(BaseModel):
    text: str = Field(min_length=3, max_length=_MAX_REQUEST_CHARS)


class DemoPlanResponse(BaseModel):
    status: str  # ok | key_not_set | unsupported_app | no_match
    message: str
    steps: list[str] = Field(default_factory=list)


def _app_for(text: str) -> str | None:
    low = text.lower()
    return next((pkg for word, pkg in _KNOWN_APPS.items() if word in low), None)


@router.post("/plan", response_model=DemoPlanResponse)
async def demo_plan(req: DemoPlanRequest) -> DemoPlanResponse:
    """Preview the steps Saarthi would guide for a request (WhatsApp in this demo)."""
    if not (get_settings().groq_api_key or "").strip():
        return DemoPlanResponse(
            status="key_not_set",
            message="GROQ_API_KEY is not set. Add it to .env to enable planning and voice.",
        )
    package = _app_for(req.text)
    if package is None or load_app_map(package) is None:
        return DemoPlanResponse(
            status="unsupported_app",
            message="This web preview covers WhatsApp. Try: 'How do I hide my last seen on WhatsApp?'",
        )
    result = await plan_from_app_map(package=package, goal=req.text.strip(), current_package=None)
    if result is None:
        return DemoPlanResponse(
            status="no_match",
            message="I could not find that in the WhatsApp map yet. The phone app will guide it live.",
        )
    plan, _conf = result
    log.info("demo_plan", package=package, steps=len(plan.steps))
    return DemoPlanResponse(
        status="ok",
        message=f"Here is how Saarthi will guide you, one tap at a time ({len(plan.steps)} steps).",
        steps=[s.caption_text for s in plan.steps],
    )
