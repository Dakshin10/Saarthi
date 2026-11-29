"""Wire LangGraph agent into POST /sessions/{session_id}/events (P6/P8/P10)."""
from __future__ import annotations

import uuid
from datetime import UTC, datetime
from typing import Annotated

from fastapi import APIRouter, Depends, HTTPException, status
from pydantic import BaseModel
from sqlalchemy import delete, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.agent.graph import create_graph
from app.agent.nodes.recover import recover_node
from app.agent.prompts.messages import get_message
from app.agent.schemas import (
    AskDirective,
    ConfirmIntentDirective,
    Directive,
    Event,
    EventResponse,
    GuideStepDirective,
    HoldDirective,
    Plan,
    PostconditionPackage,
    Preferences,
    ScreenSnapshot,
    SpeakDirective,
    StepSpec,
    TargetSpec,
)
from app.agent.state import SessionState
from app.core.auth import get_current_install_id
from app.core.config import get_settings
from app.core.errors import session_not_found, stale_event
from app.core.logging import get_logger
from app.core.ratelimit import record_voice_usage
from app.db.database import get_db
from app.db.models import LangGraphCheckpoint, Preference, StepEvent, TaskRun
from app.db.models import Session as DbSession
from app.integrations.gemini import GeminiRateLimitedError

router = APIRouter(prefix="/sessions", tags=["sessions"])
log = get_logger(__name__)

_GRAPH = create_graph()


class CreateSessionRequest(BaseModel):
    entry_point: str = "home_mic"
    ui_locale: str = "en-IN"


class CreateSessionResponse(BaseModel):
    session_id: str
    prefs: Preferences


class EndSessionResponse(BaseModel):
    ended: bool
    session_id: str


class RecoverRequest(BaseModel):
    event_seq: int = 1
    screen: ScreenSnapshot
    step_id: str | None = None
    expected_package: str | None = None
    language: str = "en"


_canned_fallback_count: int = 0


def get_canned_fallback_count() -> int:
    return _canned_fallback_count


def _canned_or_fail(event: Event, app_env: str, reason: str) -> EventResponse:
    global _canned_fallback_count
    if app_env == "production":
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail={"code": "AGENT_UNAVAILABLE", "message": f"Agent unavailable: {reason}"},
        )
    _canned_fallback_count += 1
    return _canned_response(event)


def _canned_response(event: Event) -> EventResponse:
    """Fallback canned directive when running without live Gemini key."""
    if event.type == "UTTERANCE":
        plan = Plan(
            plan_version=1,
            goal="Increase WhatsApp font size to Large",
            app_package="com.whatsapp",
            steps=[
                StepSpec(
                    step_id="s1",
                    instruction_key="open_app",
                    speech_text="WhatsApp icon-a thodunga.",
                    caption_text="Tap WhatsApp",
                    target_spec=TargetSpec(labels=["WhatsApp"]),
                    expected_after=PostconditionPackage(package="com.whatsapp"),
                    risk="none",
                )
            ],
            completion_check=PostconditionPackage(package="com.whatsapp"),
        )
        return EventResponse(
            event_seq=event.event_seq,
            directive=ConfirmIntentDirective(
                speech_text="WhatsApp-la ezhuthu perusa pannanum, sariya?",
                caption_text="Make WhatsApp text bigger — right?",
                chips=["Aama", "Illa"],
            ),
            plan=plan,
        )
    if event.type == "SCREEN_CHANGED":
        snap_id = event.screen.snapshot_id if event.screen else "snap_0"
        return EventResponse(
            event_seq=event.event_seq,
            directive=GuideStepDirective(
                snapshot_id=snap_id,
                step_id="s1",
                step_index=1,
                step_total=1,
                target_id=None,
                speech_text="Mela valadhu pakkam moonu pulliya thodunga.",
                caption_text="Tap ⋮ (More options) — top right",
                plan_version=1,
            ),
        )
    if event.type == "SENSITIVE" and event.sensitive and event.sensitive.entered:
        return EventResponse(
            event_seq=event.event_seq,
            directive=HoldDirective(
                reason=event.sensitive.reason or "sensitive_screen",
                speech_text="Idhu sensitive screen. Neenga dhaan type pannunga.",
                caption_text="Sensitive screen — type it yourself.",
            ),
        )
    if event.type == "USER_IDLE":
        return EventResponse(
            event_seq=event.event_seq,
            directive=AskDirective(
                speech_text="Innum irukkeengala? Thodaralama?",
                caption_text="Still there? Shall we continue?",
                chips=["Aama", "Stop"],
            ),
        )
    return EventResponse(
        event_seq=event.event_seq,
        directive=SpeakDirective(
            speech_text="Sari, purinjidhu.",
            caption_text="Okay, got it.",
        ),
    )


async def _run_agent(
    session_id: str,
    install_id: str,
    event: Event,
    cp_row: LangGraphCheckpoint | None,
) -> EventResponse:
    """Invoke the LangGraph agent and update the session checkpoint."""
    settings = get_settings()
    if _GRAPH is None:
        return _canned_or_fail(event, settings.app_env, "graph_not_initialized")

    raw_cp = cp_row.checkpoint_json if cp_row else "{}"
    state = (
        SessionState.model_validate_json(raw_cp)
        if raw_cp and raw_cp != "{}"
        else SessionState(session_id=session_id, install_id=install_id)
    )
    state.event_type = event.type
    state.directive = None
    state.control_command = event.control.command if event.control else None
    if event.utterance:
        state.transcript = event.utterance.text
    if event.screen:
        state.last_snapshot = state.snapshot
        state.snapshot = event.screen.model_dump()
    if event.sensitive:
        state.is_sensitive = event.sensitive.entered
        state.sensitive_reason = (
            event.sensitive.reason if event.sensitive.entered else None
        )

    try:
        out_dict = await _GRAPH.ainvoke(state)
    except GeminiRateLimitedError:
        msg = get_message("fast_path_only", state.prefs.language)
        return EventResponse(
            event_seq=event.event_seq,
            directive=SpeakDirective(
                speech_text=msg["speech"],
                caption_text=msg["caption"],
            ),
        )
    new_state = SessionState.model_validate(out_dict)
    if cp_row is not None:
        cp_row.checkpoint_json = new_state.model_dump_json()

    if new_state.directive is None:
        return _canned_or_fail(event, settings.app_env, "no_directive")

    from pydantic import TypeAdapter

    directive_adapter: TypeAdapter[Directive] = TypeAdapter(Directive)
    directive = directive_adapter.validate_python(new_state.directive)
    plan = Plan.model_validate(new_state.plan) if new_state.plan else None
    return EventResponse(
        event_seq=event.event_seq,
        directive=directive,
        plan=plan if event.type == "UTTERANCE" else None,
    )


@router.post("", response_model=CreateSessionResponse, status_code=status.HTTP_201_CREATED)
async def create_session(
    install_id: Annotated[str, Depends(get_current_install_id)],
    body: CreateSessionRequest | None = None,
    db: AsyncSession = Depends(get_db),  # noqa: B008
) -> CreateSessionResponse:
    session_id = f"sess_{uuid.uuid4().hex[:16]}"
    entry_point = body.entry_point if body else "home_mic"
    db_sess = DbSession(
        session_id=session_id,
        install_id=install_id,
        entry_point=entry_point,
    )
    db.add(db_sess)
    db.add(LangGraphCheckpoint(session_id=session_id, checkpoint_json="{}"))

    pref_res = await db.execute(
        select(Preference).where(Preference.install_id == install_id)
    )
    pref_row = pref_res.scalar_one_or_none()
    prefs = (
        Preferences(
            language=pref_row.language,  # type: ignore[arg-type]
            caption_script=pref_row.caption_script,  # type: ignore[arg-type]
            speech_rate=pref_row.speech_rate,
            guidance_mode=pref_row.guidance_mode,  # type: ignore[arg-type]
            echo_enabled=pref_row.echo_enabled,
            visual_fallback=pref_row.visual_fallback,
            share_contact_names=pref_row.share_contact_names,
        )
        if pref_row
        else Preferences()
    )

    await db.commit()
    log.info("session_created", session_id=session_id, install_id=install_id)
    return CreateSessionResponse(session_id=session_id, prefs=prefs)


@router.post("/{session_id}/end", response_model=EndSessionResponse)
async def end_session(
    session_id: str,
    install_id: Annotated[str, Depends(get_current_install_id)],
    db: AsyncSession = Depends(get_db),  # noqa: B008
) -> EndSessionResponse:
    res = await db.execute(
        select(DbSession).where(
            DbSession.session_id == session_id,
            DbSession.install_id == install_id,
        )
    )
    db_sess = res.scalar_one_or_none()
    if db_sess is None:
        raise session_not_found()

    db_sess.ended_at = datetime.now(tz=UTC)
    db_sess.outcome = db_sess.outcome or "completed"
    await db.execute(
        delete(LangGraphCheckpoint).where(LangGraphCheckpoint.session_id == session_id)
    )
    await db.commit()
    log.info("session_ended", session_id=session_id)
    return EndSessionResponse(ended=True, session_id=session_id)


@router.post("/{session_id}/events", response_model=EventResponse)
async def handle_event(
    session_id: str,
    body: Event,
    install_id: Annotated[str, Depends(get_current_install_id)],
    db: AsyncSession = Depends(get_db),  # noqa: B008
) -> EventResponse:
    res = await db.execute(
        select(DbSession).where(
            DbSession.session_id == session_id,
            DbSession.install_id == install_id,
        )
    )
    db_sess = res.scalar_one_or_none()
    if db_sess is None:
        raise session_not_found()

    last_response_json = db_sess.last_response_json
    if body.event_seq == db_sess.last_event_seq and last_response_json:
        return EventResponse.model_validate_json(last_response_json)
    if body.event_seq < db_sess.last_event_seq:
        raise stale_event()

    if body.utterance and body.utterance.audio_seconds > 0:
        await record_voice_usage(db, install_id, body.utterance.audio_seconds)

    settings = get_settings()
    if settings.gemini_api_key == "ci-placeholder":
        response = _canned_or_fail(body, settings.app_env, "placeholder_gemini_key")
    else:
        cp_res = await db.execute(
            select(LangGraphCheckpoint).where(
                LangGraphCheckpoint.session_id == session_id
            )
        )
        cp_row = cp_res.scalar_one_or_none()
        response = await _run_agent(session_id, install_id, body, cp_row)

    db_sess.last_event_seq = body.event_seq
    db_sess.last_response_json = response.model_dump_json()

    task_res = await db.execute(
        select(TaskRun).where(TaskRun.session_id == session_id)
    )
    task_run = task_res.scalar_one_or_none()
    if task_run is None:
        task_run = TaskRun(
            task_id=f"task_{uuid.uuid4().hex[:12]}",
            session_id=session_id,
            outcome="in_progress",
        )
        db.add(task_run)
        await db.flush()

    db.add(
        StepEvent(
            task_id=task_run.task_id,
            step_id=body.task_context.current_step_id if body.task_context else None,
            kind=body.type.lower(),
            path="slow",
            latency_ms=0,
        )
    )
    await db.commit()
    log.info(
        "event_processed",
        session_id=session_id,
        event_seq=body.event_seq,
        stt_provider=body.utterance.stt_provider if body.utterance else None,
    )
    return response


@router.post("/{session_id}/recover", response_model=EventResponse)
async def recover_missing_target(
    session_id: str,
    body: RecoverRequest,
    install_id: Annotated[str, Depends(get_current_install_id)],
    db: AsyncSession = Depends(get_db),  # noqa: B008
) -> EventResponse:
    """Deterministic Guided Mode recovery endpoint (backed by recover_node)."""
    res = await db.execute(
        select(DbSession).where(
            DbSession.session_id == session_id,
            DbSession.install_id == install_id,
        )
    )
    db_sess = res.scalar_one_or_none()
    if db_sess is None:
        raise session_not_found()

    cp_res = await db.execute(
        select(LangGraphCheckpoint).where(
            LangGraphCheckpoint.session_id == session_id
        )
    )
    cp_row = cp_res.scalar_one_or_none()
    raw_cp = cp_row.checkpoint_json if cp_row else "{}"
    state = (
        SessionState.model_validate_json(raw_cp)
        if raw_cp and raw_cp != "{}"
        else SessionState(session_id=session_id, install_id=install_id)
    )
    state.snapshot = body.screen.model_dump()
    state.directive = None
    state.failures_this_step += 1

    if state.plan is None and body.expected_package:
        state.plan = Plan(
            plan_version=1,
            goal="Guided recovery",
            app_package=body.expected_package,
            steps=[
                StepSpec(
                    step_id=body.step_id or "s1",
                    instruction_key="recover",
                    speech_text=get_message("target_missing", body.language)["speech"],
                    caption_text=get_message("target_missing", body.language)["caption"],
                    target_spec=TargetSpec(labels=[]),
                    expected_after=PostconditionPackage(package=body.expected_package),
                )
            ],
            completion_check=PostconditionPackage(package=body.expected_package),
        ).model_dump()

    updates = await recover_node(state)
    new_state = state.model_copy(update=updates)
    if cp_row is not None:
        cp_row.checkpoint_json = new_state.model_dump_json()

    from pydantic import TypeAdapter

    directive_adapter: TypeAdapter[Directive] = TypeAdapter(Directive)
    if new_state.directive is not None:
        directive = directive_adapter.validate_python(new_state.directive)
    else:
        msg = get_message("target_missing", body.language)
        directive = SpeakDirective(
            speech_text=msg["speech"],
            caption_text=msg["caption"],
        )

    await db.commit()
    return EventResponse(event_seq=body.event_seq, directive=directive)
