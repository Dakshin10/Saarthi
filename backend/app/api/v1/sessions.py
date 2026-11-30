"""Wire LangGraph agent into POST /sessions/{session_id}/events (P6/P8/P10)."""
from __future__ import annotations

import asyncio
import base64
import contextlib
import hashlib
import json
import uuid
from datetime import UTC, datetime
from typing import Annotated

from fastapi import APIRouter, Depends, HTTPException, WebSocket, WebSocketDisconnect, status
from pydantic import BaseModel, Field, TypeAdapter, ValidationError
from sqlalchemy import delete, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.agent.graph import create_graph
from app.agent.nodes.plan import _resolve_installed_package
from app.agent.nodes.recover import recover_node
from app.agent.nodes.verify import verify_node
from app.agent.prompts.messages import get_message
from app.agent.schemas import (
    AskDirective,
    ConfirmIntentDirective,
    Directive,
    Event,
    EventResponse,
    HoldDirective,
    NavGraphSubset,
    Plan,
    PostconditionPackage,
    Preferences,
    ScreenSnapshot,
    SpeakDirective,
    StepSpec,
    StreamAckMsg,
    StreamClientMessage,
    StreamErrorMsg,
    StreamHaltMsg,
    StreamPlanMsg,
    StreamScreenDiffMsg,
    StreamScreenSnapshotMsg,
    StreamSpeakMsg,
    StreamStepDirectiveMsg,
    StreamTapObservedMsg,
    StreamUtteranceMsg,
    TargetSpec,
    TaskContext,
    UtterancePayload,
)
from app.agent.session_store import apply_screen_diff, get_session_store
from app.agent.state import SessionState
from app.core.auth import get_current_install_id, verify_ws_install_id
from app.core.config import get_settings
from app.core.errors import session_not_found, stale_event
from app.core.logging import get_logger
from app.core.ratelimit import record_voice_usage
from app.core.tracing import session_span
from app.db.database import get_db
from app.db.models import (
    Install,
    LangGraphCheckpoint,
    Preference,
    StepEvent,
    TaskRun,
    TraceLogRow,
)
from app.db.models import Session as DbSession
from app.integrations.groq_client import GroqRateLimitedError, call_groq_structured
from app.nav.freshness import check_version_staleness, record_consented_field_outcome
from app.nav.graph import build_nav_graph_subset
from app.nav.ingest import detect_pii_reason
from app.nav.memory import (
    enqueue_explore_page,
    record_completed_task,
    record_task_outcome,
)
from app.nav.planner import infer_oem_from_device_model

router = APIRouter(prefix="/sessions", tags=["sessions"])
log = get_logger(__name__)

_GRAPH = create_graph()


class CreateSessionRequest(BaseModel):
    entry_point: str = "home_mic"
    ui_locale: str | None = None
    oem_family: str | None = None
    os_skin: str | None = None
    os_build: str | None = None


def _locale_to_language(locale: str | None) -> str | None:
    if not locale:
        return None
    low = locale.strip().lower()
    if low in ("ta_mixed", "tanglish"):
        return "ta_mixed"
    if low.startswith("ta"):
        return "ta"
    if low.startswith("hi"):
        return "hi"
    if low.startswith("en"):
        return "en"
    return None


def _prefs_from_row(pref_row: Preference | None) -> Preferences:
    if pref_row is None:
        return Preferences()
    return Preferences(
        language=pref_row.language,  # type: ignore[arg-type]
        caption_script=pref_row.caption_script,  # type: ignore[arg-type]
        speech_rate=pref_row.speech_rate,
        guidance_mode=pref_row.guidance_mode,  # type: ignore[arg-type]
        echo_enabled=pref_row.echo_enabled,
        visual_fallback=pref_row.visual_fallback,
        share_contact_names=pref_row.share_contact_names,
        consent_trace=pref_row.consent_trace,
    )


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


def _canned_response(event: Event) -> EventResponse:
    """Honest fallback directive when the dynamic planner graph is unavailable."""
    if event.type == "UTTERANCE":
        return EventResponse(
            event_seq=event.event_seq,
            directive=ConfirmIntentDirective(
                speech_text=(
                    "Ready when you are — please check the server AI setup to begin."
                ),
                caption_text=(
                    "Live AI planning is unavailable right now. "
                    "Please check server configuration."
                ),
                chips=["Retry", "Cancel"],
            ),
        )
    if event.type == "SCREEN_CHANGED":
        return EventResponse(
            event_seq=event.event_seq,
            directive=SpeakDirective(
                speech_text="Looking at your screen. Please check connection and try again.",
                caption_text="Live screen agent unavailable right now.",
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
    db: AsyncSession,
) -> EventResponse:
    """Invoke the LangGraph agent and update Redis SessionState (+ DB checkpoint)."""
    if _GRAPH is None:
        return _canned_response(event)

    store = get_session_store()
    state = await store.get(session_id)
    if state is None:
        raw_cp = cp_row.checkpoint_json if cp_row else "{}"
        state = (
            SessionState.model_validate_json(raw_cp)
            if raw_cp and raw_cp != "{}"
            else SessionState(session_id=session_id, install_id=install_id)
        )
    inst_res = await db.execute(
        select(Install).where(Install.install_id == install_id)
    )
    inst_row = inst_res.scalar_one_or_none()
    if inst_row is not None:
        state.device_model = inst_row.device_model
        inferred_oem = infer_oem_from_device_model(inst_row.device_model)
        if state.oem is None and inferred_oem is not None:
            state.oem = inferred_oem

    pref_res = await db.execute(
        select(Preference).where(Preference.install_id == install_id)
    )
    pref_row = pref_res.scalar_one_or_none()
    if pref_row is not None:
        state.prefs = _prefs_from_row(pref_row)

    state.event_type = event.type
    state.directive = None
    if event.type == "UTTERANCE":
        state.is_sensitive = False
        state.sensitive_reason = None
    if event.utterance:
        state.transcript = event.utterance.text
        if event.utterance.device_apps:
            state.device_apps = [
                {"label": app.label, "package_name": app.package_name}
                for app in event.utterance.device_apps
            ]
        if event.utterance.target_app_version_code is not None:
            state.target_app_version_code = event.utterance.target_app_version_code
    if event.screen:
        state.last_snapshot = state.snapshot
        state.snapshot = event.screen.model_dump()
        if not event.screen.sensitive:
            state.is_sensitive = False
            state.sensitive_reason = None
        if (
            not event.screen.sensitive
            and event.screen.elements
            and get_settings().app_env != "test"
        ):
            with contextlib.suppress(Exception):
                enqueue_explore_page(
                    package=event.screen.package,
                    elements=list(event.screen.elements),
                    screen_signature=event.screen.screen_signature,
                    app_version=state.app_version,
                )
    if event.sensitive:
        state.is_sensitive = event.sensitive.entered
        state.sensitive_reason = event.sensitive.reason
    if event.control:
        state.control_command = event.control.command

    try:
        out_dict = await _GRAPH.ainvoke(state)
    except GroqRateLimitedError:
        msg = get_message("fast_path_only", state.prefs.language)
        return EventResponse(
            event_seq=event.event_seq,
            directive=SpeakDirective(
                speech_text=msg["speech"],
                caption_text=msg["caption"],
            ),
        )
    new_state = SessionState.model_validate(out_dict)
    await store.save(session_id, new_state)
    if cp_row is not None:
        cp_row.checkpoint_json = new_state.model_dump_json()

    if (
        new_state.phase == "done"
        and new_state.live_agent_active
        and new_state.steps_done
        and new_state.prefs.consent_trace
    ):
        trace_steps = [
            {
                "from_signature": new_state.last_snapshot.get("screen_signature", "unknown")
                if new_state.last_snapshot
                else "unknown",
                "to_signature": new_state.snapshot.get("screen_signature", "unknown")
                if new_state.snapshot
                else "unknown",
                "selector_key": s.split(":")[1] if ":" in s else f"step_{i}",
                "action": s.split(":")[0] if ":" in s else "tap",
                "instruction": s.split(":", 2)[2] if s.count(":") >= 2 else s,
            }
            for i, s in enumerate(new_state.steps_done)
        ]
        with contextlib.suppress(ValueError):
            await record_completed_task(
                db,
                install_id=install_id,
                consent_trace=new_state.prefs.consent_trace,
                package=(new_state.snapshot or {}).get("package", new_state.app or "unknown"),
                app_version=new_state.app_version,
                version_range=new_state.app_version or "*",
                oem=new_state.oem or "generic",
                goal=new_state.goal or new_state.transcript or "task",
                steps=trace_steps,
            )

    if new_state.nav_destination_id and new_state.nav_destination_id.startswith("mem."):
        target_pkg = (new_state.snapshot or {}).get("package") or new_state.app or ""
        if target_pkg and (new_state.phase == "done" or new_state.failures_this_step >= 2):
            with contextlib.suppress(Exception):
                await record_task_outcome(
                    db,
                    package=target_pkg,
                    task_id=new_state.nav_destination_id,
                    succeeded=new_state.phase == "done",
                    observed_app_version=new_state.app_version,
                    oem=new_state.oem or "generic",
                )

    observed_pkg = (new_state.snapshot or {}).get("package") or new_state.app or ""
    if observed_pkg and (new_state.target_app_version_code or new_state.os_build):
        with contextlib.suppress(Exception):
            await check_version_staleness(
                db,
                package=observed_pkg,
                oem=new_state.oem,
                observed_app_version_code=new_state.target_app_version_code,
                observed_os_build=new_state.os_build,
            )

    if (
        new_state.nav_destination_id
        and not new_state.nav_destination_id.startswith("mem.")
        and new_state.prefs.consent_trace
        and (new_state.phase == "done" or new_state.failures_this_step >= 2)
    ):
        with contextlib.suppress(Exception):
            await record_consented_field_outcome(
                db,
                destination_id=new_state.nav_destination_id,
                success=(new_state.phase == "done"),
                consent_trace=new_state.prefs.consent_trace,
            )

    if new_state.directive is None:
        return _canned_response(event)

    from pydantic import TypeAdapter

    directive_adapter: TypeAdapter[Directive] = TypeAdapter(Directive)
    directive = directive_adapter.validate_python(new_state.directive)
    plan = Plan.model_validate(new_state.plan) if new_state.plan else None
    directive_type = getattr(directive, "type", "")
    resolved_pkg: str | None = None
    if event.type == "UTTERANCE":
        if plan is not None:
            resolved_pkg = plan.app_package
        elif (
            new_state.intent_class == "task"
            and directive_type not in ("ASK", "HOLD")
            and (new_state.live_agent_active or bool(new_state.high_level_plan))
        ):
            resolved_pkg = _resolve_installed_package(
                new_state.app,
                new_state.goal or new_state.transcript,
                new_state.device_apps,
            )
    return EventResponse(
        event_seq=event.event_seq,
        directive=directive,
        plan=plan if event.type == "UTTERANCE" else None,
        app_package=resolved_pkg if event.type == "UTTERANCE" else None,
        high_level_plan=new_state.high_level_plan if event.type == "UTTERANCE" else [],
        live_agent_active=new_state.live_agent_active if event.type == "UTTERANCE" else False,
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
    mapped_lang = _locale_to_language(body.ui_locale if body else None)
    if mapped_lang is not None:
        caption_script = (
            "english"
            if mapped_lang == "en"
            else ("tamil" if mapped_lang in ("ta", "ta_mixed") else "latin")
        )
        if pref_row is None:
            pref_row = Preference(
                install_id=install_id,
                language=mapped_lang,
                caption_script=caption_script,
            )
            db.add(pref_row)
        else:
            pref_row.language = mapped_lang
            pref_row.caption_script = caption_script
    prefs = _prefs_from_row(pref_row)

    await db.commit()
    init_oem = (
        body.oem_family.strip().lower()
        if (body and body.oem_family)
        else None
    )
    init_locale = body.ui_locale if (body and body.ui_locale) else None
    with session_span(
        "session.create",
        **{"session.id": session_id, "install.id": install_id, "transport": "http"},
    ):
        await get_session_store().save(
            session_id,
            SessionState(
                session_id=session_id,
                install_id=install_id,
                prefs=prefs,
                oem=init_oem,
                os_skin=body.os_skin if body else None,
                os_build=body.os_build if body else None,
                ui_locale=init_locale,
            ),
        )
    log.info("session_created", session_id=session_id, install_id=install_id)
    return CreateSessionResponse(session_id=session_id, prefs=prefs)


@router.post("/{session_id}/end", response_model=EndSessionResponse)
async def end_session(
    session_id: str,
    install_id: Annotated[str, Depends(get_current_install_id)],
    db: AsyncSession = Depends(get_db),  # noqa: B008
) -> EndSessionResponse:
    with session_span(
        "session.end",
        **{"session.id": session_id, "install.id": install_id, "transport": "http"},
    ):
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
        await get_session_store().delete(session_id)
        log.info("session_ended", session_id=session_id)
        return EndSessionResponse(ended=True, session_id=session_id)


@router.get("/{session_id}/nav-graph", response_model=NavGraphSubset)
async def get_session_nav_graph(
    session_id: str,
    package: str,
    install_id: Annotated[str, Depends(get_current_install_id)],
    version_range: str | None = None,
    oem: str | None = None,
    system_lang: str | None = None,
    db: AsyncSession = Depends(get_db),  # noqa: B008
) -> NavGraphSubset:
    """Ship the target app's nav graph subset (ScreenSpec per node) for on-device rerouting."""
    res = await db.execute(
        select(DbSession.session_id).where(
            DbSession.session_id == session_id,
            DbSession.install_id == install_id,
        )
    )
    if res.scalar_one_or_none() is None:
        raise session_not_found()
    subset = await build_nav_graph_subset(
        db,
        package=package,
        version_range=version_range,
        oem=oem,
        system_lang=system_lang,
    )
    return subset or NavGraphSubset(package=package, nodes=[], edges=[])


class DivergenceReportIn(BaseModel):
    app_package: str = Field(min_length=1, max_length=128)
    step_id: str = Field(min_length=1, max_length=64)
    diverged_at_step: int = Field(ge=0)
    next_step_id: str | None = Field(default=None, max_length=64)
    screen_signature: str | None = Field(default=None, max_length=128)
    oem: str = Field(default="generic", max_length=64)
    app_version: str = Field(default="*", max_length=64)


class DivergenceReportOut(BaseModel):
    recorded: bool = True
    trace_log_id: int | None = None


@router.post(
    "/{session_id}/divergence",
    response_model=DivergenceReportOut,
    status_code=status.HTTP_201_CREATED,
)
async def report_step_divergence(
    session_id: str,
    body: DivergenceReportIn,
    install_id: Annotated[str, Depends(get_current_install_id)],
    db: AsyncSession = Depends(get_db),  # noqa: B008
) -> DivergenceReportOut:
    """Record a zero-PII step divergence report for self-healing KB review."""
    res = await db.execute(
        select(DbSession.session_id).where(
            DbSession.session_id == session_id,
            DbSession.install_id == install_id,
        )
    )
    if res.scalar_one_or_none() is None:
        raise session_not_found()

    for field_val in (
        body.app_package,
        body.step_id,
        body.next_step_id,
        body.screen_signature,
        body.oem,
        body.app_version,
    ):
        if field_val and detect_pii_reason(field_val) is not None:
            raise HTTPException(
                status_code=status.HTTP_422_UNPROCESSABLE_CONTENT,
                detail="PII detected in redacted divergence payload",
            )

    task_res = await db.execute(
        select(TaskRun).where(TaskRun.session_id == session_id)
    )
    task_run = task_res.scalar_one_or_none()
    if task_run is not None:
        db.add(
            StepEvent(
                task_id=task_run.task_id,
                step_id=body.step_id,
                kind="step_diverged",
                path="fast",
                latency_ms=0,
            )
        )

    payload_obj = {
        "diverged_at_step": body.diverged_at_step,
        "step_id": body.step_id,
        "next_step_id": body.next_step_id,
        "screen_signature": body.screen_signature,
    }
    payload_json = json.dumps(payload_obj, sort_keys=True)
    path_hash = hashlib.sha256(
        f"{body.app_package}|{body.oem}|{body.step_id}|{body.next_step_id or ''}".encode()
    ).hexdigest()
    trace_row = TraceLogRow(
        install_id=install_id,
        package=body.app_package,
        version_range=body.app_version or "*",
        oem=body.oem.lower(),
        goal=f"divergence:{body.step_id}",
        path_hash=path_hash,
        steps_json=payload_json,
        status="divergence_review",
        promoted=False,
    )
    db.add(trace_row)
    await db.commit()
    return DivergenceReportOut(recorded=True, trace_log_id=trace_row.id)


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

    if body.event_seq == db_sess.last_event_seq and db_sess.last_response_json:
        return EventResponse.model_validate_json(db_sess.last_response_json)
    if body.event_seq < db_sess.last_event_seq:
        raise stale_event()

    if body.utterance and body.utterance.audio_seconds > 0:
        await record_voice_usage(db, install_id, body.utterance.audio_seconds)

    settings = get_settings()
    with session_span(
        "session.event",
        **{
            "session.id": session_id,
            "install.id": install_id,
            "event.type": body.type,
            "event.seq": body.event_seq,
            "transport": "http",
        },
    ):
        if settings.groq_api_key == "ci-placeholder":
            response = _canned_response(body)
        else:
            cp_res = await db.execute(
                select(LangGraphCheckpoint).where(
                    LangGraphCheckpoint.session_id == session_id
                )
            )
            cp_row = cp_res.scalar_one_or_none()
            response = await _run_agent(session_id, install_id, body, cp_row, db)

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
    log.info("event_processed", session_id=session_id, event_seq=body.event_seq)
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
    store = get_session_store()
    state = await store.get(session_id)
    if state is None:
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
    await store.save(session_id, new_state)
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


def _directive_to_stream_payload(
    seq: int, resp: EventResponse
) -> dict[str, object]:
    if resp.plan is not None:
        return StreamPlanMsg(
            seq=seq, plan=resp.plan, directive=resp.directive
        ).model_dump()
    d = resp.directive
    if isinstance(d, HoldDirective):
        return StreamHaltMsg(
            seq=seq,
            reason=d.reason,
            speech_text=d.speech_text,
            caption_text=d.caption_text,
        ).model_dump()
    if isinstance(d, SpeakDirective):
        return StreamSpeakMsg(
            seq=seq,
            speech_text=d.speech_text,
            caption_text=d.caption_text,
        ).model_dump()
    return StreamStepDirectiveMsg(seq=seq, directive=d).model_dump()


async def _ensure_task_run(db: AsyncSession, session_id: str) -> TaskRun:
    task_res = await db.execute(select(TaskRun).where(TaskRun.session_id == session_id))
    task_run = task_res.scalar_one_or_none()
    if task_run is None:
        task_run = TaskRun(
            task_id=f"task_{uuid.uuid4().hex[:12]}",
            session_id=session_id,
            outcome="in_progress",
        )
        db.add(task_run)
        await db.flush()
    return task_run


async def _verify_plan_ahead_async(
    *,
    session_id: str,
    install_id: str,
    event: Event,
    websocket: WebSocket,
    seq: int,
) -> None:
    """Async verify_node check for plan-ahead sessions; emits directive only on deviation."""
    store = get_session_store()
    state = await store.get(session_id)
    if state is None or state.plan is None or event.screen is None:
        return
    if (
        event.screen.package == "ai.saarthi"
        and (state.plan or {}).get("app_package") != "ai.saarthi"
    ):
        return

    state.last_snapshot = state.snapshot
    state.snapshot = event.screen.model_dump()
    state.directive = None

    verify_updates = await verify_node(state)
    new_state = state.model_copy(update=verify_updates)

    if new_state.phase == "recovering":
        new_state.failures_this_step += 1
        rec_updates = await recover_node(new_state)
        new_state = new_state.model_copy(update=rec_updates)
        if new_state.directive is not None:
            new_state.directive_count += 1
            await store.save(session_id, new_state)
            adapter: TypeAdapter[Directive] = TypeAdapter(Directive)
            directive = adapter.validate_python(new_state.directive)
            await websocket.send_json(
                StreamStepDirectiveMsg(seq=seq, directive=directive).model_dump()
            )
            log.info("plan_ahead_deviation_directive", session_id=session_id, event_seq=seq)
            return

    if new_state.phase == "done" and new_state.directive is not None:
        await store.save(session_id, new_state)
        adapter_done: TypeAdapter[Directive] = TypeAdapter(Directive)
        directive_done = adapter_done.validate_python(new_state.directive)
        await websocket.send_json(
            StreamStepDirectiveMsg(seq=seq, directive=directive_done).model_dump()
        )
        return

    # On-script step advancement: persist updated state without interrupting the phone
    await store.save(session_id, new_state)


@router.websocket("/{session_id}/stream")
async def session_stream(
    websocket: WebSocket,
    session_id: str,
    db: AsyncSession = Depends(get_db),  # noqa: B008
) -> None:
    """Persistent bidirectional WebSocket stream for guided sessions."""
    install_id = await verify_ws_install_id(
        websocket.headers.get("authorization"),
        websocket.query_params.get("token"),
        db,
    )
    if install_id is None:
        await websocket.close(code=4401)
        return

    res = await db.execute(
        select(DbSession).where(
            DbSession.session_id == session_id,
            DbSession.install_id == install_id,
        )
    )
    db_sess = res.scalar_one_or_none()
    if db_sess is None:
        await websocket.close(code=4404)
        return

    await websocket.accept()
    store = get_session_store()
    existing_state = await store.get(session_id)
    resumed = existing_state is not None

    with session_span(
        "ws.session",
        **{
            "session.id": session_id,
            "install.id": install_id,
            "transport": "websocket",
            "resumed": resumed,
        },
    ):
        await websocket.send_json(
            StreamAckMsg(
                seq=0,
                ack_seq=db_sess.last_event_seq,
                resumed=resumed,
                session_id=session_id,
            ).model_dump()
        )

        adapter: TypeAdapter[StreamClientMessage] = TypeAdapter(StreamClientMessage)
        settings = get_settings()
        bg_tasks: set[asyncio.Task[None]] = set()

        try:
            while True:
                raw = await websocket.receive_json()
                try:
                    msg = adapter.validate_python(raw)
                except ValidationError:
                    await websocket.send_json(
                        StreamErrorMsg(
                            seq=0,
                            code="INVALID_EVENT",
                            message="Invalid stream message payload",
                            retryable=False,
                        ).model_dump()
                    )
                    continue

                if msg.seq <= db_sess.last_event_seq:
                    await websocket.send_json(
                        StreamAckMsg(
                            seq=msg.seq,
                            ack_seq=db_sess.last_event_seq,
                            resumed=True,
                            session_id=session_id,
                        ).model_dump()
                    )
                    continue

                with session_span(
                    "ws.message",
                    **{
                        "session.id": session_id,
                        "install.id": install_id,
                        "event.type": msg.type,
                        "event.seq": msg.seq,
                        "transport": "websocket",
                    },
                ):
                    if isinstance(msg, StreamTapObservedMsg):
                        cur_state = await store.get(session_id)
                        if cur_state is not None:
                            cur_state.last_clicked_id = msg.element_id
                            await store.save(session_id, cur_state)
                        task_run = await _ensure_task_run(db, session_id)
                        db.add(
                            StepEvent(
                                task_id=task_run.task_id,
                                step_id=msg.step_id,
                                kind="tap_observed",
                                path="fast",
                                latency_ms=0,
                            )
                        )
                        db_sess.last_event_seq = msg.seq
                        await db.commit()
                        await websocket.send_json(
                            StreamAckMsg(
                                seq=msg.seq,
                                ack_seq=msg.seq,
                                session_id=session_id,
                            ).model_dump()
                        )
                        continue

                    event: Event
                    if isinstance(msg, StreamUtteranceMsg):
                        if msg.audio_seconds > 0:
                            await record_voice_usage(db, install_id, msg.audio_seconds)
                        event = Event(
                            event_seq=msg.seq,
                            type="UTTERANCE",
                            utterance=UtterancePayload(
                                text=msg.text,
                                detected_language=msg.detected_language,
                                stt_provider=msg.stt_provider,
                                stt_latency_ms=msg.stt_latency_ms,
                                audio_seconds=msg.audio_seconds,
                            ),
                            screen=msg.screen,
                        )
                    elif isinstance(msg, StreamScreenSnapshotMsg):
                        event = Event(
                            event_seq=msg.seq,
                            type="SCREEN_CHANGED",
                            screen=msg.screen,
                            task_context=(
                                TaskContext(current_step_id=msg.step_id)
                                if msg.step_id
                                else None
                            ),
                        )
                    else:
                        assert isinstance(msg, StreamScreenDiffMsg)
                        cur_state = await store.get(session_id)
                        rebuilt = apply_screen_diff(
                            cur_state.snapshot if cur_state else None,
                            msg.diff,
                        )
                        if rebuilt is None:
                            await websocket.send_json(
                                StreamErrorMsg(
                                    seq=msg.seq,
                                    code="SNAPSHOT_RESYNC_REQUIRED",
                                    message="Full screen_snapshot required before diff",
                                    retryable=True,
                                ).model_dump()
                            )
                            continue
                        event = Event(
                            event_seq=msg.seq,
                            type="SCREEN_CHANGED",
                            screen=rebuilt,
                            task_context=(
                                TaskContext(current_step_id=msg.step_id)
                                if msg.step_id
                                else None
                            ),
                        )

                    use_plan_ahead = False
                    if isinstance(msg, (StreamScreenSnapshotMsg, StreamScreenDiffMsg)):
                        latest_state = await store.get(session_id)
                        use_plan_ahead = bool(
                            latest_state is not None
                            and latest_state.plan is not None
                            and (msg.plan_ahead or latest_state.plan_ahead)
                        )

                    if use_plan_ahead:
                        db_sess.last_event_seq = msg.seq
                        task_run = await _ensure_task_run(db, session_id)
                        db.add(
                            StepEvent(
                                task_id=task_run.task_id,
                                step_id=event.task_context.current_step_id
                                if event.task_context
                                else None,
                                kind=msg.type,
                                path="fast",
                                latency_ms=0,
                            )
                        )
                        await db.commit()
                        await websocket.send_json(
                            StreamAckMsg(
                                seq=msg.seq,
                                ack_seq=msg.seq,
                                session_id=session_id,
                            ).model_dump()
                        )
                        task = asyncio.create_task(
                            _verify_plan_ahead_async(
                                session_id=session_id,
                                install_id=install_id,
                                event=event,
                                websocket=websocket,
                                seq=msg.seq,
                            )
                        )
                        bg_tasks.add(task)
                        task.add_done_callback(bg_tasks.discard)
                        continue

                    if settings.groq_api_key == "ci-placeholder":
                        resp = _canned_response(event)
                    else:
                        cp_res = await db.execute(
                            select(LangGraphCheckpoint).where(
                                LangGraphCheckpoint.session_id == session_id
                            )
                        )
                        cp_row = cp_res.scalar_one_or_none()
                        resp = await _run_agent(session_id, install_id, event, cp_row, db)

                    db_sess.last_event_seq = msg.seq
                    db_sess.last_response_json = resp.model_dump_json()
                    task_run = await _ensure_task_run(db, session_id)
                    db.add(
                        StepEvent(
                            task_id=task_run.task_id,
                            step_id=event.task_context.current_step_id
                            if event.task_context
                            else None,
                            kind=msg.type,
                            path="slow",
                            latency_ms=0,
                        )
                    )
                    await db.commit()

                    await websocket.send_json(
                        StreamAckMsg(
                            seq=msg.seq,
                            ack_seq=msg.seq,
                            session_id=session_id,
                        ).model_dump()
                    )
                    await websocket.send_json(_directive_to_stream_payload(msg.seq, resp))
                    log.info(
                        "ws_event_processed",
                        session_id=session_id,
                        event_seq=msg.seq,
                    )
        except WebSocketDisconnect:
            log.info("ws_session_disconnected", session_id=session_id)
        finally:
            for t in list(bg_tasks):
                t.cancel()


class CircleAskRequest(BaseModel):
    screen: ScreenSnapshot
    selected_text: str = ""
    surrounding_context: str = ""
    perception_mode: str = "ACCESSIBILITY_ONLY"
    target_element_id: str | None = None
    question: str = "What is this and how do I use it?"
    language: str = "en"
    image_base64: str | None = None


class CircleAskResponse(BaseModel):
    explanation: str
    caption_text: str
    perception_mode: str
    target_element_id: str | None = None


@router.post("/{session_id}/circle-ask", response_model=CircleAskResponse)
async def circle_ask(
    session_id: str,
    body: CircleAskRequest,
    install_id: Annotated[str, Depends(get_current_install_id)],
    db: AsyncSession = Depends(get_db),  # noqa: B008
) -> CircleAskResponse:
    """Explain an on-screen circled/tapped element using accessibility context first."""
    sess_res = await db.execute(
        select(DbSession).where(
            DbSession.session_id == session_id,
            DbSession.install_id == install_id,
        )
    )
    if sess_res.scalar_one_or_none() is None:
        raise session_not_found()

    settings = get_settings()
    selected = body.selected_text.strip()
    context = body.surrounding_context.strip()

    if settings.groq_api_key and settings.groq_api_key != "ci-placeholder":
        prompt = (
            "You are Saarthi, a calm mobile companion for elderly users.\n"
            f"Language: {body.language}\n"
            f"App package: {body.screen.package}\n"
            f"Selected text: {selected or '(none)'}\n"
            f"Surrounding context: {context or '(none)'}\n"
            f"Question: {body.question}\n"
            'Return JSON: {"explanation": "<=20 words", "caption_text": "<=16 words"}'
        )
        llm_res: dict[str, object] | None = None
        if body.image_base64 and body.perception_mode in ("HYBRID", "VISION_ONLY"):
            from app.agent.nodes.vision_fallback import call_vision_groq

            img_bytes = b""
            with contextlib.suppress(Exception):
                img_bytes = base64.b64decode(body.image_base64)
            if img_bytes:
                llm_res = await call_vision_groq(prompt, img_bytes, {})
        if llm_res is None:
            llm_res = await call_groq_structured(
                prompt,
                {
                    "type": "object",
                    "properties": {
                        "explanation": {"type": "string"},
                        "caption_text": {"type": "string"},
                    },
                    "required": ["explanation", "caption_text"],
                },
                tier="fast",
                reasoning_effort="low",
                schema_name="circle_ask_response",
            )
        if llm_res and str(llm_res.get("explanation", "")).strip():
            return CircleAskResponse(
                explanation=str(llm_res["explanation"]).strip(),
                caption_text=str(
                    llm_res.get("caption_text") or llm_res["explanation"]
                ).strip(),
                perception_mode=body.perception_mode,
                target_element_id=body.target_element_id,
            )

    if selected:
        msg = f"'{selected}' on this screen. {context}".strip()
    else:
        msg = "No readable control text found in the circled area."
    return CircleAskResponse(
        explanation=msg,
        caption_text=msg,
        perception_mode=body.perception_mode,
        target_element_id=body.target_element_id,
    )
