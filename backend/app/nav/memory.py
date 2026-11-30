"""Phase 3: Dynamic App Memory — clustering, page explorer, sub-task planner, learning loop."""
from __future__ import annotations

import asyncio
import contextlib
import hashlib
import json
import re
import uuid
from dataclasses import dataclass, field
from datetime import UTC, datetime
from typing import Any

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.agent.normalizer import get_transcript_normalizer
from app.agent.schemas import (
    AssistSpec,
    NavDescriptions,
    Plan,
    PostconditionAnyOfLabels,
    PostconditionPackage,
    StepSpec,
    TargetSpec,
)
from app.core.config import get_settings
from app.core.logging import get_logger
from app.db.database import get_session_factory
from app.db.models import (
    NavAppRow,
    NavElementKnowledgeRow,
    NavScreenRow,
    NavSubtaskRow,
    NavTaskMemoryRow,
)
from app.integrations.embedder import get_embedder
from app.integrations.groq_client import GroqRateLimitedError, embed_text
from app.llm import get_llm_client
from app.nav.fingerprint import compute_fuzzy_fingerprint, jaccard_similarity
from app.nav.ingest import detect_pii_reason
from app.nav.labeller import _fallback_descriptions, lint_descriptions_dict
from app.nav.promote import (
    assert_trace_pii_free,
    compute_path_hash,
    record_successful_trace,
)
from app.nav.search import (
    _bm25_corpus_scores,
    _lexical_score,
    _tokenize,
    cosine_similarity,
    normalize_search_lang,
)
from app.safety.policy import _DENY_PACKAGES, REMOTE_ACCESS_PACKAGES

log = get_logger(__name__)

_FINANCIAL_OR_SENSITIVE_FRAGMENTS: tuple[str, ...] = (
    "upi",
    "paytm",
    "phonepe",
    "nbpaisa",
    "tez",
    "bhim",
    "icici",
    "hdfc",
    "sbi.",
    "axisbank",
    "kotak",
    "cred.club",
    "bank",
    "netbanking",
    "password",
    "bitwarden",
    "1password",
    "keepass",
    "lastpass",
    "authenticator",
)

_EXPLORE_INFLIGHT: set[tuple[str, str]] = set()
_EXPLORE_RECENT: set[tuple[str, str]] = set()
_EXPLORE_TASKS: set[asyncio.Task[None]] = set()

_PAGE_EXPLORE_SCHEMA: dict[str, Any] = {
    "type": "object",
    "properties": {
        "page_description": {"type": "string"},
        "subtasks": {
            "type": "array",
            "items": {
                "type": "object",
                "properties": {
                    "title": {"type": "string"},
                    "goal": {"type": "string"},
                    "target_label": {"type": "string"},
                },
                "required": ["title", "goal", "target_label"],
                "additionalProperties": False,
            },
        },
        "element_knowledge": {
            "type": "array",
            "items": {
                "type": "object",
                "properties": {
                    "selector_key": {"type": "string"},
                    "label": {"type": "string"},
                    "role_hint": {"type": "string"},
                    "description": {"type": "string"},
                },
                "required": ["selector_key", "label", "role_hint", "description"],
                "additionalProperties": False,
            },
        },
    },
    "required": ["page_description", "subtasks", "element_knowledge"],
    "additionalProperties": False,
}

_SUBTASK_PLAN_SCHEMA: dict[str, Any] = {
    "type": "object",
    "properties": {
        "has_unknown_gap": {"type": "boolean"},
        "confidence": {"type": "number"},
        "steps": {
            "type": "array",
            "items": {
                "type": "object",
                "properties": {
                    "caption": {"type": "string"},
                    "speech": {"type": "string"},
                    "target_label": {"type": ["string", "null"]},
                    "action": {
                        "type": "string",
                        "enum": ["click", "type", "scroll", "back", "open_app", "UNKNOWN"],
                    },
                    "status": {"type": "string", "enum": ["KNOWN", "UNKNOWN"]},
                },
                "required": ["caption", "speech", "target_label", "action", "status"],
                "additionalProperties": False,
            },
        },
    },
    "required": ["has_unknown_gap", "confidence", "steps"],
    "additionalProperties": False,
}


@dataclass
class TaskMemoryHit:
    task: NavTaskMemoryRow
    score: float
    rrf_score: float = 0.0
    used_embedding: bool = False
    rate_limited: bool = False
    stale_version: bool = False


@dataclass
class SubtaskPlanOutcome:
    plan: Plan | None
    high_level_hints: list[str] = field(default_factory=list)
    has_unknown_gap: bool = False
    confidence: float = 0.0


def is_package_memory_allowed(package: str | None) -> bool:
    """Refuse deny-list, remote-access, banking/UPI, and password manager packages."""
    if not package or not package.strip():
        return False
    low = package.strip().lower()
    if low in _DENY_PACKAGES or low in REMOTE_ACCESS_PACKAGES:
        return False
    return not any(frag in low for frag in _FINANCIAL_OR_SENSITIVE_FRAGMENTS)


def assert_memory_pii_free(*texts: str | None) -> None:
    """Enforce zero PII / user text / contact names before writing any App Memory table."""
    clean_blobs: list[dict[str, str]] = []
    for raw in texts:
        if not raw or not str(raw).strip():
            continue
        s = str(raw).strip()
        reason = detect_pii_reason(s)
        if reason is not None:
            raise ValueError(f"Memory write rejected by PII gate ({reason})")
        clean_blobs.append({"text": s})
    assert_trace_pii_free("clean", clean_blobs)


def _slug_id(text: str) -> str:
    slug = re.sub(r"[^a-z0-9]+", "_", text.lower()).strip("_")[:48]
    return slug or f"t_{uuid.uuid4().hex[:8]}"


def _element_label(el: Any) -> str:
    if isinstance(el, dict):
        return str(el.get("text") or el.get("desc") or "").strip()
    return str(getattr(el, "text", None) or getattr(el, "desc", None) or "").strip()


def _element_selector_key(el: Any, fallback_idx: int) -> str:
    if isinstance(el, dict):
        rid = str(el.get("resource_id") or "").strip()
        lbl = _element_label(el)
        eid = str(el.get("id") or f"el_{fallback_idx}").strip()
    else:
        rid = str(getattr(el, "resource_id", None) or "").strip()
        lbl = _element_label(el)
        eid = str(getattr(el, "id", None) or f"el_{fallback_idx}").strip()
    raw = rid or lbl or eid
    return raw[:120]


async def _get_or_create_app_row(
    db: AsyncSession,
    *,
    package: str,
    display_name: str | None = None,
    version_range: str = "*",
    oem: str = "generic",
    system_lang: str = "en",
) -> NavAppRow:
    stmt = select(NavAppRow).where(
        NavAppRow.package == package,
        NavAppRow.version_range == version_range,
        NavAppRow.oem == oem,
        NavAppRow.system_lang == system_lang,
    )
    row = (await db.execute(stmt)).scalar_one_or_none()
    if row is None:
        short_name = display_name or package.rsplit(".", 1)[-1].replace("_", " ").title()
        row = NavAppRow(
            package=package,
            display_name=short_name,
            version_range=version_range,
            oem=oem,
            system_lang=system_lang,
        )
        db.add(row)
        await db.flush()
    return row


async def cluster_page_key(
    db: AsyncSession,
    *,
    package: str,
    elements: list[Any],
    screen_signature: str | None = None,
    window_class: str | None = None,
    app_version: str = "*",
    version_range: str = "*",
    oem: str = "generic",
    system_lang: str = "en",
) -> tuple[str, NavScreenRow, bool]:
    """
    Cluster a live screen into an existing or new canonical `page_key` using
    `FuzzyScreenFingerprint` Jaccard similarity >= configured threshold.
    """
    settings = get_settings()
    fp = compute_fuzzy_fingerprint(elements)
    app_row = await _get_or_create_app_row(
        db,
        package=package,
        version_range=version_range,
        oem=oem,
        system_lang=system_lang,
    )

    existing_rows = list(
        (
            await db.execute(
                select(NavScreenRow).where(NavScreenRow.app_id == app_row.id)
            )
        )
        .scalars()
        .all()
    )

    best_row: NavScreenRow | None = None
    best_sim = -1.0
    sig = screen_signature or hashlib.sha256(f"{package}:{fp}".encode()).hexdigest()[:16]

    for row in existing_rows:
        if row.signature == sig:
            best_row = row
            best_sim = 1.0
            break
        sim = jaccard_similarity(fp, row.fuzzy_fingerprint)
        if sim > best_sim:
            best_sim = sim
            best_row = row

    if best_row is not None and best_sim >= settings.fuzzy_fingerprint_threshold:
        if not best_row.page_key:
            best_row.page_key = (
                f"pg_{hashlib.sha256(best_row.signature.encode()).hexdigest()[:12]}"
            )
        best_row.fuzzy_fingerprint = best_row.fuzzy_fingerprint or fp
        if app_version and app_version != "*":
            best_row.app_version = app_version
        best_row.last_verified = datetime.now(UTC)
        await db.flush()
        needs_explore = best_row.explored_at is None or (
            app_version not in ("", "*")
            and best_row.app_version is not None
            and best_row.app_version != app_version
        )
        return best_row.page_key, best_row, needs_explore

    page_key = f"pg_{hashlib.sha256(f'{package}|{sig}'.encode()).hexdigest()[:12]}"
    new_row = NavScreenRow(
        app_id=app_row.id,
        package=package,
        version_range=version_range,
        oem=oem,
        system_lang=system_lang,
        signature=sig,
        fuzzy_fingerprint=fp,
        window_class=window_class,
        source="crawl",
        page_key=page_key,
        app_version=app_version or "*",
    )
    db.add(new_row)
    await db.flush()
    return page_key, new_row, True


async def store_element_knowledge(
    db: AsyncSession,
    *,
    app_id: int,
    package: str,
    page_key: str,
    selector_key: str,
    label: str,
    role_hint: str | None = None,
    description: str | None = None,
    lead_to_page_key: str | None = None,
    lead_to_description: str | None = None,
) -> NavElementKnowledgeRow:
    """Persist PII-checked element knowledge on a canonical page."""
    assert_memory_pii_free(label, description, lead_to_description)
    stmt = select(NavElementKnowledgeRow).where(
        NavElementKnowledgeRow.app_id == app_id,
        NavElementKnowledgeRow.page_key == page_key,
        NavElementKnowledgeRow.selector_key == selector_key,
    )
    row = (await db.execute(stmt)).scalar_one_or_none()
    if row is None:
        row = NavElementKnowledgeRow(
            app_id=app_id,
            package=package,
            page_key=page_key,
            selector_key=selector_key,
            label=label.strip()[:120],
            role_hint=role_hint,
            description=description.strip()[:120] if description else None,
            lead_to_page_key=lead_to_page_key,
            lead_to_description=lead_to_description.strip()[:120]
            if lead_to_description
            else None,
            verified_count=1,
            fail_count=0,
        )
        db.add(row)
    else:
        row.label = label.strip()[:120] or row.label
        if role_hint:
            row.role_hint = role_hint
        if description:
            row.description = description.strip()[:120]
        if lead_to_page_key:
            row.lead_to_page_key = lead_to_page_key
        if lead_to_description:
            row.lead_to_description = lead_to_description.strip()[:120]
        row.verified_count += 1
        row.updated_at = datetime.now(UTC)
    await db.flush()
    return row


async def get_page_knowledge(
    db: AsyncSession,
    *,
    package: str,
    page_key: str,
) -> dict[str, Any]:
    """Retrieve stored page description, sub-tasks, and element labels for a page."""
    scr = (
        await db.execute(
            select(NavScreenRow).where(
                NavScreenRow.package == package,
                (NavScreenRow.page_key == page_key) | (NavScreenRow.signature == page_key),
            )
        )
    ).scalar_one_or_none()
    resolved_pk = scr.page_key if (scr and scr.page_key) else page_key

    subtasks = list(
        (
            await db.execute(
                select(NavSubtaskRow).where(
                    NavSubtaskRow.package == package,
                    NavSubtaskRow.page_key == resolved_pk,
                    NavSubtaskRow.status == "active",
                )
            )
        )
        .scalars()
        .all()
    )
    elements = list(
        (
            await db.execute(
                select(NavElementKnowledgeRow).where(
                    NavElementKnowledgeRow.package == package,
                    NavElementKnowledgeRow.page_key == resolved_pk,
                )
            )
        )
        .scalars()
        .all()
    )
    return {
        "page_key": resolved_pk,
        "page_description": scr.page_description if scr else None,
        "subtasks": [
            {"title": s.title, "goal": s.goal, "steps": json.loads(s.steps_json)}
            for s in subtasks
        ],
        "elements": [
            {
                "selector_key": e.selector_key,
                "label": e.label,
                "role_hint": e.role_hint,
                "description": e.description,
                "lead_to_page_key": e.lead_to_page_key,
            }
            for e in elements
        ],
    }


def _safe_ui_candidates(elements: list[Any], limit: int = 16) -> list[dict[str, str]]:
    out: list[dict[str, str]] = []
    for idx, el in enumerate(elements):
        lbl = _element_label(el)
        if not lbl or detect_pii_reason(lbl) is not None:
            continue
        sel = _element_selector_key(el, idx)
        if detect_pii_reason(sel) is not None:
            continue
        role = (
            str(el.get("role") or "button")
            if isinstance(el, dict)
            else str(getattr(el, "role", "button") or "button")
        )
        out.append({"selector_key": sel, "label": lbl[:60], "role_hint": role})
        if len(out) >= limit:
            break
    return out


async def explore_page_now(
    db: AsyncSession,
    *,
    package: str,
    elements: list[Any],
    screen_signature: str | None = None,
    window_class: str | None = None,
    app_version: str = "*",
    use_llm: bool = True,
) -> str | None:
    """
    Explore & index a newly seen non-sensitive screen into `nav_screens`,
    `nav_subtasks`, and `nav_element_knowledge` with strict PII validation.
    """
    if not is_package_memory_allowed(package) or not elements:
        return None

    page_key, scr_row, needs_explore = await cluster_page_key(
        db,
        package=package,
        elements=elements,
        screen_signature=screen_signature,
        window_class=window_class,
        app_version=app_version,
    )
    if not needs_explore and scr_row.page_description:
        return page_key

    safe_elems = _safe_ui_candidates(elements)
    if not safe_elems:
        scr_row.explored_at = datetime.now(UTC)
        await db.flush()
        return page_key

    llm_data: dict[str, Any] | None = None
    if use_llm:
        prompt = (
            f"App package: {package}\n"
            f"Page key: {page_key}\n"
            f"Visible safe controls: {json.dumps(safe_elems, ensure_ascii=False)}\n"
            "Summarize what this screen does (<= 15 plain words, zero PII/names/numbers), "
            "list 1-4 common elderly user sub-tasks possible here, and annotate controls."
        )
        with contextlib.suppress(GroqRateLimitedError, Exception):
            llm_data = await get_llm_client().structured(
                prompt,
                _PAGE_EXPLORE_SCHEMA,
                tier="fast",
                reasoning_effort="low",
                timeout_seconds=get_settings().llm_intent_timeout_seconds,
                schema_name="page_explore",
            )

    page_desc = str(
        (llm_data or {}).get("page_description")
        or scr_row.breadcrumb
        or f"{package.rsplit('.', 1)[-1]} options screen"
    ).strip()[:120]
    try:
        assert_memory_pii_free(page_desc)
    except ValueError:
        page_desc = f"{package.rsplit('.', 1)[-1]} options screen"

    scr_row.page_description = page_desc
    scr_row.explored_at = datetime.now(UTC)

    elem_specs = (llm_data or {}).get("element_knowledge") or safe_elems
    for idx, espec in enumerate(elem_specs[:12]):
        lbl = str(espec.get("label") or "").strip()
        sel = str(espec.get("selector_key") or f"el_{idx}").strip()
        role_hint = str(espec.get("role_hint") or "button").strip()
        desc = str(espec.get("description") or f"Tap {lbl}").strip()
        if not lbl:
            continue
        with contextlib.suppress(ValueError):
            await store_element_knowledge(
                db,
                app_id=scr_row.app_id,
                package=package,
                page_key=page_key,
                selector_key=sel,
                label=lbl,
                role_hint=role_hint,
                description=desc,
            )

    subtask_specs = (llm_data or {}).get("subtasks") or [
        {
            "title": e["label"][:60],
            "goal": f"Open {e['label']}",
            "target_label": e["label"],
        }
        for e in safe_elems[:3]
    ]
    saved_subtasks: list[dict[str, str]] = []
    for st in subtask_specs[:5]:
        title = str(st.get("title") or "").strip()[:80]
        goal = str(st.get("goal") or "").strip()[:120]
        target = str(st.get("target_label") or title).strip()[:60]
        if not title or not goal:
            continue
        try:
            assert_memory_pii_free(title, goal, target)
        except ValueError:
            continue

        steps_payload = [
            {
                "action": "click",
                "target_label": target,
                "caption_text": f"Tap on {target}",
                "speech_text": f"Tap {target}.",
            }
        ]
        existing_st = (
            await db.execute(
                select(NavSubtaskRow).where(
                    NavSubtaskRow.app_id == scr_row.app_id,
                    NavSubtaskRow.page_key == page_key,
                    NavSubtaskRow.title == title,
                )
            )
        ).scalar_one_or_none()
        if existing_st is None:
            db.add(
                NavSubtaskRow(
                    app_id=scr_row.app_id,
                    package=package,
                    page_key=page_key,
                    title=title,
                    goal=goal,
                    steps_json=json.dumps(steps_payload, ensure_ascii=False),
                    status="active",
                )
            )
        else:
            existing_st.verified_count += 1
            existing_st.steps_json = json.dumps(steps_payload, ensure_ascii=False)
        saved_subtasks.append({"title": title, "goal": goal})

    scr_row.page_summary_json = json.dumps(
        {"description": page_desc, "subtasks": saved_subtasks}, ensure_ascii=False
    )
    await db.flush()
    return page_key


def enqueue_explore_page(
    *,
    package: str,
    elements: list[Any],
    screen_signature: str | None = None,
    window_class: str | None = None,
    app_version: str = "*",
) -> bool:
    """
    Deduped fire-and-forget background page explorer. Returns True if scheduled,
    False if skipped (deny-listed package, duplicate in-flight/recent, no loop).
    """
    if not is_package_memory_allowed(package) or not elements:
        return False

    sig = screen_signature or compute_fuzzy_fingerprint(elements)
    dedup_key = (package, sig[:96])
    if dedup_key in _EXPLORE_INFLIGHT or dedup_key in _EXPLORE_RECENT:
        return False

    try:
        loop = asyncio.get_running_loop()
    except RuntimeError:
        return False

    if len(_EXPLORE_RECENT) >= 512:
        _EXPLORE_RECENT.clear()
    _EXPLORE_INFLIGHT.add(dedup_key)

    async def _runner() -> None:
        try:
            async with get_session_factory()() as db:
                await explore_page_now(
                    db,
                    package=package,
                    elements=elements,
                    screen_signature=screen_signature,
                    window_class=window_class,
                    app_version=app_version,
                )
                await db.commit()
            _EXPLORE_RECENT.add(dedup_key)
        except Exception as exc:
            log.debug("explore_page_bg_failed", package=package, error=type(exc).__name__)
        finally:
            _EXPLORE_INFLIGHT.discard(dedup_key)

    task = loop.create_task(_runner())
    _EXPLORE_TASKS.add(task)
    task.add_done_callback(_EXPLORE_TASKS.discard)
    return True


async def drain_explore_tasks() -> None:
    """Await any in-flight background page-exploration tasks cleanly."""
    if not _EXPLORE_TASKS:
        return
    await asyncio.gather(*list(_EXPLORE_TASKS), return_exceptions=True)


async def build_compact_graph_summary(
    db: AsyncSession,
    *,
    package: str,
    max_chars: int = 6000,
) -> str:
    """
    Serialize an app's clustered screens, sub-tasks, and element links into a compact
    summary guaranteed <= max_chars (~1500 tokens).
    """
    screens = list(
        (
            await db.execute(
                select(NavScreenRow)
                .where(NavScreenRow.package == package)
                .order_by(NavScreenRow.last_verified.desc())
            )
        )
        .scalars()
        .all()
    )
    subtasks = list(
        (
            await db.execute(
                select(NavSubtaskRow)
                .where(NavSubtaskRow.package == package, NavSubtaskRow.status == "active")
                .order_by(NavSubtaskRow.verified_count.desc())
            )
        )
        .scalars()
        .all()
    )
    elems = list(
        (
            await db.execute(
                select(NavElementKnowledgeRow)
                .where(NavElementKnowledgeRow.package == package)
                .order_by(NavElementKnowledgeRow.verified_count.desc())
            )
        )
        .scalars()
        .all()
    )
    if not (screens or subtasks or elems):
        return ""

    lines: list[str] = [f"APP: {package}"]
    for scr in screens:
        pk = scr.page_key or scr.signature[:12]
        desc = (scr.page_description or scr.breadcrumb or pk).strip()
        lines.append(f"PAGE {pk}: {desc}")
    for st in subtasks:
        lines.append(f"SUBTASK [{st.page_key}] {st.title}: {st.goal}")
    for el in elems:
        link = f" -> {el.lead_to_page_key}" if el.lead_to_page_key else ""
        desc = f" ({el.description})" if el.description else ""
        lines.append(f"ELEM [{el.page_key}] {el.label}{link}{desc}")

    out: list[str] = []
    used = 0
    for ln in lines:
        add_len = len(ln) + (1 if out else 0)
        if used + add_len > max_chars:
            break
        out.append(ln)
        used += add_len
    return "\n".join(out)


_PLACEHOLDER_RE = re.compile(r"[\[\]<>{}]")
_CHAIN_RE = re.compile(r"(->|→|>>)")
_OPEN_APP_RE = re.compile(r"^\s*(tap on |tap |open |launch |start )", re.IGNORECASE)


def _known_labels_from_summary(summary: str) -> set[str]:
    """Collect element labels and sub-task titles the app graph has actually observed."""
    labels: set[str] = set()
    for line in summary.splitlines():
        m = re.match(r"^(ELEM|SUBTASK) \[[^\]]*\] (.+)$", line)
        if not m:
            continue
        body = m.group(2)
        body = body.split(" -> ", 1)[0].split(" (", 1)[0].split(":", 1)[0]
        norm = body.strip().lower()
        if norm:
            labels.add(norm)
    return labels


def _is_open_app_step(caption: str, label: str, package: str) -> bool:
    app_word = package.rsplit(".", 1)[-1].lower()
    text = f"{caption} {label}".lower()
    return app_word in text and bool(_OPEN_APP_RE.match(caption or label))


def _is_grounded_step(label: str, caption: str, known: set[str]) -> bool:
    """A step is grounded only if it targets one real, observed control (no hops/placeholders)."""
    target = (label or caption).strip()
    if not target or _PLACEHOLDER_RE.search(target) or _CHAIN_RE.search(caption or ""):
        return False
    t = target.lower()
    return any(t == k or (len(k) >= 3 and (k in t or t in k)) for k in known)


async def plan_from_subtask_graph(
    db: AsyncSession,
    *,
    package: str,
    goal: str,
    language: str = "en",
    current_page_key: str | None = None,
    current_package: str | None = None,
) -> SubtaskPlanOutcome:
    """
    Layer 3 Sub-Task Graph Planner using FAST model over compact app graph summary.
    Explicitly permits 'UNKNOWN' gaps so Layer 4 Live Agent takes over smoothly.
    """
    summary = await build_compact_graph_summary(db, package=package)
    if not summary:
        return SubtaskPlanOutcome(plan=None)

    prompt = (
        f"User goal: {goal}\n"
        f"Language: {language}\n"
        f"Current page_key: {current_page_key or 'entry'}\n"
        f"Known app memory:\n{summary}\n\n"
        "Build the SHORTEST step sequence that does exactly what the user asked, using ONLY "
        "controls and transitions present in Known app memory. One tap per step; target_label "
        "must be the exact label of one known control. Do NOT add an 'open app' step. "
        "Do NOT route through the overflow menu or Settings unless the goal is itself a setting; "
        "prefer visible tabs (e.g. bottom navigation) and direct controls. Never use placeholders "
        "like [Contact Name]. If any transition is missing, set action='UNKNOWN', "
        "status='UNKNOWN', and has_unknown_gap=true rather than guessing."
    )
    raw: dict[str, Any] | None = None
    with contextlib.suppress(GroqRateLimitedError, Exception):
        raw = await get_llm_client().structured(
            prompt,
            _SUBTASK_PLAN_SCHEMA,
            tier="fast",
            reasoning_effort="low",
            timeout_seconds=get_settings().llm_intent_timeout_seconds,
            schema_name="subtask_plan",
        )
    if not raw:
        return SubtaskPlanOutcome(plan=None)

    known_labels = _known_labels_from_summary(summary)
    steps_raw = [
        s
        for s in (raw.get("steps") or [])
        if isinstance(s, dict)
        and not _is_open_app_step(
            str(s.get("caption") or ""), str(s.get("target_label") or ""), package
        )
    ]
    ungrounded = [
        s
        for s in steps_raw
        if not _is_grounded_step(
            str(s.get("target_label") or ""), str(s.get("caption") or ""), known_labels
        )
    ]
    if ungrounded:
        log.info(
            "subtask_plan_ungrounded",
            package=package,
            dropped=[str(s.get("caption") or s.get("target_label")) for s in ungrounded][:6],
        )
    has_gap = (
        bool(raw.get("has_unknown_gap"))
        or bool(ungrounded)
        or any(
            str(s.get("status")) == "UNKNOWN" or str(s.get("action")) == "UNKNOWN"
            for s in steps_raw
        )
    )
    conf = float(raw.get("confidence") or 0.0)
    # Only grounded, leading steps become hints; anything after the first gap is a guess.
    known_hints: list[str] = []
    for s in steps_raw:
        if s in ungrounded or s.get("status") == "UNKNOWN":
            break
        cap = str(s.get("caption") or "").strip()
        if cap:
            known_hints.append(cap)
    if has_gap or not steps_raw:
        return SubtaskPlanOutcome(
            plan=None,
            high_level_hints=known_hints,
            has_unknown_gap=True,
            confidence=conf,
        )

    plan_steps: list[StepSpec] = []
    if current_package != package:
        app_label = package.rsplit(".", 1)[-1].title()
        plan_steps.append(
            StepSpec(
                step_id="sg_open",
                instruction_key="open_app",
                target_spec=TargetSpec(labels=[app_label], package=package),
                speech_text=f"Let's open {app_label}.",
                caption_text=f"Tap on {app_label} to open it",
                expected_after=PostconditionPackage(package=package),
                assist=AssistSpec(type="OPEN_APP", package=package),
            )
        )

    for idx, s in enumerate(steps_raw):
        if not isinstance(s, dict):
            continue
        cap = str(s.get("caption") or "Next step").strip()
        sp = str(s.get("speech") or cap).strip()
        lbl = s.get("target_label")
        lbl_str = str(lbl).strip() if lbl else ""
        plan_steps.append(
            StepSpec(
                step_id=f"sg_{idx + 1}",
                instruction_key=f"sg_{idx + 1}",
                target_spec=TargetSpec(
                    labels=[lbl_str or cap], package=package
                ),
                speech_text=sp,
                caption_text=cap,
                expected_after=PostconditionAnyOfLabels(
                    any_of_labels=[lbl_str], package=package
                )
                if lbl_str
                else PostconditionPackage(package=package),
            )
        )

    if not plan_steps:
        return SubtaskPlanOutcome(plan=None, has_unknown_gap=True, confidence=conf)

    return SubtaskPlanOutcome(
        plan=Plan(
            plan_id=f"plan_{uuid.uuid4().hex[:12]}",
            recipe_id=f"subtask.{_slug_id(package)}",
            plan_version=1,
            goal=goal,
            app_package=package,
            steps=plan_steps,
            completion_check=PostconditionPackage(package=package),
        ),
        high_level_hints=known_hints,
        has_unknown_gap=False,
        confidence=conf,
    )


async def record_completed_task(
    db: AsyncSession,
    *,
    install_id: str,
    consent_trace: bool,
    package: str,
    goal: str,
    steps: list[dict[str, Any]],
    app_version: str = "*",
    version_range: str = "*",
    oem: str = "generic",
    source: str = "learned",
) -> NavTaskMemoryRow | None:
    """
    Write back a completed task strictly under consent_trace=True and the PII gate.
    Candidate tasks auto-promote to 'active' at N=2 distinct installs.
    """
    if not consent_trace or not steps or not is_package_memory_allowed(package):
        return None

    check_strings: list[str | None] = [goal]
    for st in steps:
        for k in ("caption_text", "speech_text", "instruction", "target_label", "selector_key"):
            val = st.get(k)
            if isinstance(val, str):
                check_strings.append(val)
    assert_memory_pii_free(*check_strings)

    await record_successful_trace(
        db,
        install_id=install_id,
        consent_trace=consent_trace,
        package=package,
        version_range=version_range,
        oem=oem,
        goal=goal,
        steps=steps,
    )

    path_hash = compute_path_hash(steps)
    task_id = f"mem.{_slug_id(package)}.{path_hash[:12]}"
    stmt = select(NavTaskMemoryRow).where(
        NavTaskMemoryRow.package == package,
        NavTaskMemoryRow.version_range == (version_range or "*"),
        NavTaskMemoryRow.oem == (oem or "generic"),
        NavTaskMemoryRow.task_id == task_id,
    )
    row = (await db.execute(stmt)).scalar_one_or_none()
    now = datetime.now(UTC)

    if row is None:
        raw_descs = _fallback_descriptions(goal, goal)
        raw_descs["en"] = list(dict.fromkeys([goal, *raw_descs.get("en", [])]))[:6]
        descs = lint_descriptions_dict(raw_descs)
        row = NavTaskMemoryRow(
            package=package,
            version_range=version_range or "*",
            app_version=app_version or "*",
            oem=oem or "generic",
            task_id=task_id,
            goal=goal,
            descriptions_json=descs.model_dump_json(),
            steps_json=json.dumps(steps, ensure_ascii=False),
            path_hash=path_hash,
            source=source,
            status="active" if source == "composite" else "candidate",
            success_count=1,
            fail_count=0,
            distinct_installs=1,
            install_ids_json=json.dumps([install_id]),
            needs_reverify=False,
            created_at=now,
            updated_at=now,
            last_verified=now,
        )
        db.add(row)
        await db.flush()
    else:
        seen_ids: list[str] = json.loads(row.install_ids_json or "[]")
        if install_id not in seen_ids:
            seen_ids.append(install_id)
        row.install_ids_json = json.dumps(seen_ids)
        row.distinct_installs = len(seen_ids)
        row.success_count += 1
        row.last_verified = now
        row.updated_at = now
        if app_version and app_version != "*":
            row.app_version = app_version
            row.needs_reverify = False
        if row.distinct_installs >= 2 and row.status == "candidate":
            row.status = "active"

    if row.status == "active" and row.embedding is None:
        descs_obj = NavDescriptions.model_validate(json.loads(row.descriptions_json))
        emb_text = " | ".join(
            [
                row.goal,
                *descs_obj.en,
                *descs_obj.ta,
                *descs_obj.hi,
                *descs_obj.ta_roman,
                *descs_obj.hi_roman,
            ]
        )
        with contextlib.suppress(GroqRateLimitedError, Exception):
            vec = await embed_text(emb_text, task_type="RETRIEVAL_DOCUMENT")
            if vec is not None:
                embedder = get_embedder()
                row.embedding = vec
                row.embedding_model = embedder.model_name
                row.embedding_version = embedder.version

    await db.flush()
    return row


async def record_task_outcome(
    db: AsyncSession,
    *,
    package: str,
    task_id: str,
    succeeded: bool,
    observed_app_version: str = "*",
    version_range: str = "*",
    oem: str = "generic",
) -> NavTaskMemoryRow | None:
    """Update task reliability counters; mark stale when success_rate < 0.6."""
    stmt = select(NavTaskMemoryRow).where(
        NavTaskMemoryRow.package == package,
        NavTaskMemoryRow.version_range == version_range,
        NavTaskMemoryRow.oem == oem,
        NavTaskMemoryRow.task_id == task_id,
    )
    row = (await db.execute(stmt)).scalar_one_or_none()
    if row is None:
        return None
    now = datetime.now(UTC)
    if succeeded:
        row.success_count += 1
        row.last_verified = now
        if observed_app_version not in ("", "*"):
            row.app_version = observed_app_version
            row.needs_reverify = False
    else:
        row.fail_count += 1
    row.updated_at = now

    total = row.success_count + row.fail_count
    rate = row.success_count / max(1, total)
    if total >= 2 and rate < 0.6:
        row.status = "stale"
    elif succeeded and row.distinct_installs >= 2 and rate >= 0.6:
        row.status = "active"
    await db.flush()
    return row


async def check_version_staleness(
    db: AsyncSession,
    *,
    package: str,
    observed_app_version: str,
) -> int:
    """Flag active task memory entries for re-verification when app version changes."""
    if not observed_app_version or observed_app_version == "*":
        return 0
    rows = list(
        (
            await db.execute(
                select(NavTaskMemoryRow).where(
                    NavTaskMemoryRow.package == package,
                    NavTaskMemoryRow.status == "active",
                )
            )
        )
        .scalars()
        .all()
    )
    flagged = 0
    for row in rows:
        if row.app_version not in ("*", observed_app_version) and not row.needs_reverify:
            row.needs_reverify = True
            flagged += 1
    await db.flush()
    return flagged


async def search_task_memory(
    db: AsyncSession,
    *,
    query: str,
    app_package: str | None = None,
    language: str = "en",
    oem: str | None = None,
    app_version: str = "*",
    top_k: int = 5,
    fallback_on_rate_limit: bool = True,
) -> list[TaskMemoryHit]:
    """Search active learned/composite tasks with hybrid dense cosine + multi-script BM25 + RRF."""
    lang = normalize_search_lang(language, query)
    stmt = select(NavTaskMemoryRow).where(NavTaskMemoryRow.status == "active")
    if app_package:
        stmt = stmt.where(NavTaskMemoryRow.package == app_package)
    if oem:
        stmt = stmt.where(NavTaskMemoryRow.oem.in_([oem, "generic"]))
    rows = list((await db.execute(stmt)).scalars().all())
    if not rows:
        return []

    variants = get_transcript_normalizer().normalize(query, lang).variants or [query]
    q_vecs: list[list[float] | None] = []
    rate_limited = False
    try:
        for form in variants:
            q_vecs.append(await embed_text(form, task_type="RETRIEVAL_QUERY"))
    except GroqRateLimitedError:
        if not fallback_on_rate_limit:
            raise
        rate_limited = True
        q_vecs = []

    docs_tokens: list[list[str]] = []
    row_descs: list[list[str]] = []
    for row in rows:
        descs = NavDescriptions.model_validate(json.loads(row.descriptions_json))
        lang_list = (
            [*descs.ta, *descs.ta_roman]
            if lang == "ta"
            else ([*descs.hi, *descs.hi_roman] if lang == "hi" else list(descs.en))
        )
        searchable = list(
            dict.fromkeys([row.goal, *lang_list, *descs.ta_roman, *descs.hi_roman])
        )
        row_descs.append(searchable)
        docs_tokens.append(_tokenize(" ".join(searchable)))

    bm25_scores = _bm25_corpus_scores([_tokenize(v) for v in variants], docs_tokens)
    settings = get_settings()
    active_model = get_embedder().model_name

    scored: list[tuple[int, NavTaskMemoryRow, float, float, bool, bool]] = []
    for idx, row in enumerate(rows):
        best_vec = 0.0
        best_score = 0.0
        used_emb = False
        stale_ver = bool(
            row.needs_reverify
            or (
                app_version not in ("", "*")
                and row.app_version not in ("", "*", app_version)
            )
        )
        bm25 = bm25_scores[idx]
        for v_idx, form in enumerate(variants):
            lex_d = _lexical_score(form, row_descs[idx], row.goal)
            lex = max(lex_d, 0.70 * lex_d + 0.30 * bm25) if bm25 > 0.0 else lex_d
            q_vec = q_vecs[v_idx] if v_idx < len(q_vecs) else None
            can_vec = (
                q_vec is not None
                and row.embedding is not None
                and row.embedding_model == active_model
                and len(row.embedding) == len(q_vec)
            )
            if can_vec and q_vec is not None and row.embedding is not None:
                vec_s = max(0.0, cosine_similarity(q_vec, row.embedding))
                is_hash = (
                    active_model == "local-hash-v1"
                    and len(q_vec) == settings.embedding_dim
                )
                form_s = (
                    max(lex * 0.95, vec_s * 0.35 + lex * 0.65)
                    if is_hash
                    else max(lex * 0.90, vec_s * 0.82 + lex * 0.18)
                )
                best_vec = max(best_vec, vec_s)
                used_emb = True
            else:
                form_s = lex
            if stale_ver:
                form_s *= 0.90
            best_score = max(best_score, form_s)
        scored.append((idx, row, best_score, best_vec if used_emb else -1.0, used_emb, stale_ver))

    vec_order = sorted(
        [s[0] for s in scored if s[4]], key=lambda i: scored[i][3], reverse=True
    )
    lex_order = sorted(
        [s[0] for s in scored if bm25_scores[s[0]] > 0.0 or scored[s[0]][2] >= 0.12],
        key=lambda i: bm25_scores[i],
        reverse=True,
    )
    v_rank = {cid: r + 1 for r, cid in enumerate(vec_order)}
    l_rank = {cid: r + 1 for r, cid in enumerate(lex_order)}

    hits: list[TaskMemoryHit] = []
    for cid, row, score, _vec, used_emb, stale_ver in scored:
        if score < 0.1:
            continue
        rrf = (1.0 / (60.0 + v_rank[cid]) if cid in v_rank else 0.0) + (
            1.0 / (60.0 + l_rank[cid]) if cid in l_rank else 0.0
        )
        hits.append(
            TaskMemoryHit(
                task=row,
                score=score,
                rrf_score=rrf,
                used_embedding=used_emb,
                rate_limited=rate_limited,
                stale_version=stale_ver,
            )
        )
    hits.sort(key=lambda h: (round(h.rrf_score, 6), round(h.score, 6)), reverse=True)
    return hits[:top_k]


def task_memory_to_plan(
    hit: TaskMemoryHit,
    *,
    current_package: str | None = None,
) -> Plan:
    """Build an executable `Plan` from a `NavTaskMemoryRow`."""
    row = hit.task
    raw_steps: list[dict[str, Any]] = json.loads(row.steps_json)
    steps: list[StepSpec] = []
    if current_package != row.package:
        app_label = row.package.rsplit(".", 1)[-1].title()
        steps.append(
            StepSpec(
                step_id="mem_open",
                instruction_key="open_app",
                target_spec=TargetSpec(labels=[app_label], package=row.package),
                speech_text=f"Let's open {app_label}.",
                caption_text=f"Tap on {app_label} to open it",
                expected_after=PostconditionPackage(package=row.package),
                assist=AssistSpec(type="OPEN_APP", package=row.package),
            )
        )

    for idx, st in enumerate(raw_steps):
        lbl = str(st.get("target_label") or st.get("selector_key") or "").strip()
        cap = str(st.get("caption_text") or st.get("instruction") or f"Tap {lbl}").strip()
        sp = str(st.get("speech_text") or cap).strip()
        steps.append(
            StepSpec(
                step_id=f"mem_{idx + 1}",
                instruction_key=f"mem_{idx + 1}",
                target_spec=TargetSpec(labels=[lbl or cap], package=row.package),
                speech_text=sp,
                caption_text=cap,
                expected_after=PostconditionAnyOfLabels(
                    any_of_labels=[lbl], package=row.package
                )
                if lbl
                else PostconditionPackage(package=row.package),
            )
        )
    return Plan(
        plan_id=f"plan_{uuid.uuid4().hex[:12]}",
        recipe_id=row.task_id,
        plan_version=1,
        goal=row.goal,
        app_package=row.package,
        steps=steps,
        completion_check=PostconditionPackage(package=row.package),
    )


async def mine_composite_shortcuts(db: AsyncSession, *, package: str) -> int:
    """
    Combine connected sub-tasks across transitions (A -> B and B -> C) into
    multi-hop composite shortcuts in `nav_task_memory` under PII validation.
    """
    if not is_package_memory_allowed(package):
        return 0
    elems = list(
        (
            await db.execute(
                select(NavElementKnowledgeRow).where(
                    NavElementKnowledgeRow.package == package,
                    NavElementKnowledgeRow.lead_to_page_key.is_not(None),
                )
            )
        )
        .scalars()
        .all()
    )
    subtasks = list(
        (
            await db.execute(
                select(NavSubtaskRow).where(
                    NavSubtaskRow.package == package,
                    NavSubtaskRow.status == "active",
                )
            )
        )
        .scalars()
        .all()
    )
    if not elems or not subtasks:
        return 0

    by_page: dict[str, list[NavSubtaskRow]] = {}
    for st in subtasks:
        by_page.setdefault(st.page_key, []).append(st)

    created = 0
    for edge_el in elems:
        dest_page = edge_el.lead_to_page_key
        if not dest_page or dest_page == edge_el.page_key:
            continue
        for leaf in by_page.get(dest_page, []):
            leaf_steps = json.loads(leaf.steps_json)
            combined_steps = [
                {
                    "from_signature": edge_el.page_key,
                    "to_signature": dest_page,
                    "selector_key": edge_el.selector_key,
                    "target_label": edge_el.label,
                    "action": "click",
                    "caption_text": f"Tap on {edge_el.label}",
                    "speech_text": f"Tap {edge_el.label}.",
                },
                *leaf_steps,
            ]
            goal = leaf.goal
            try:
                assert_memory_pii_free(goal, edge_el.label)
            except ValueError:
                continue
            saved = await record_completed_task(
                db,
                install_id="composite_miner",
                consent_trace=True,
                package=package,
                goal=goal,
                steps=combined_steps,
                source="composite",
            )
            if saved is not None:
                created += 1
    return created
