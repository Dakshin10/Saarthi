"""Seed importer: validates saarthi_kb_seed_v1.json and inserts web_seed rows."""
from __future__ import annotations

import hashlib
import json
from dataclasses import dataclass
from pathlib import Path
from typing import Any

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.agent.schemas import NavDescriptions
from app.db.models import (
    NavAppRow,
    NavDestinationRow,
    NavEdgeRow,
    NavScreenRow,
)
from app.integrations.embedder import get_embedder
from app.integrations.groq_client import embed_text
from app.nav.ingest import detect_pii_reason
from app.nav.seed_schema import (
    KbSeed,
    SeedTask,
    is_runtime_placeholder,
    runtime_param_caption,
)

DEFAULT_SEED_PATH = (
    Path(__file__).resolve().parents[1] / "recipes" / "seed" / "saarthi_kb_seed_v1.json"
)

_APP_ALIAS_PACKAGES: dict[str, tuple[str, str]] = {
    "settings": ("com.android.settings", "Settings"),
    "systemui": ("com.android.systemui", "Quick Settings"),
    "dialer": ("com.google.android.dialer", "Phone"),
    "camera": ("com.android.camera2", "Camera"),
    "gallery": ("com.google.android.apps.photos", "Photos"),
    "com.whatsapp": ("com.whatsapp", "WhatsApp"),
    "com.google.android.youtube": ("com.google.android.youtube", "YouTube"),
    "com.google.android.apps.maps": ("com.google.android.apps.maps", "Maps"),
    "com.android.vending": ("com.android.vending", "Play Store"),
}


@dataclass
class SeedImportSummary:
    tasks_seen: int = 0
    variants_imported: int = 0
    edges_created: int = 0
    embeddings_computed: int = 0


def load_kb_seed(seed_path: Path | None = None) -> KbSeed:
    path = seed_path or DEFAULT_SEED_PATH
    raw = json.loads(path.read_text(encoding="utf-8"))
    return KbSeed.model_validate(raw)


def _resolve_task_package(task: SeedTask) -> tuple[str, str]:
    if task.app in _APP_ALIAS_PACKAGES:
        return _APP_ALIAS_PACKAGES[task.app]
    if task.packages:
        pkg = task.packages[0]
        return pkg, pkg.rsplit(".", 1)[-1].title()
    return task.app, task.app.rsplit(".", 1)[-1].title()


def _normalize_oem(raw_oem: str) -> str:
    low = raw_oem.strip().lower()
    return "generic" if low == "any" else low


def _build_seed_descriptions(task: SeedTask) -> NavDescriptions:
    def _clean(items: list[str]) -> list[str]:
        out: list[str] = []
        seen: set[str] = set()
        for raw in items:
            s = raw.strip()
            if not s or is_runtime_placeholder(s) or detect_pii_reason(s) is not None:
                continue
            k = s.lower()
            if k not in seen:
                seen.add(k)
                out.append(s)
        return out

    return NavDescriptions(
        en=_clean([task.goal_en, *task.utterances.en]),
        ta=_clean(task.utterances.ta),
        hi=_clean(task.utterances.hi),
        ta_roman=_clean(task.utterances.tanglish),
        hi_roman=_clean(task.utterances.hinglish),
    )


async def _upsert_seed_app(
    db: AsyncSession,
    *,
    package: str,
    display_name: str,
    oem: str,
) -> NavAppRow:
    stmt = select(NavAppRow).where(
        NavAppRow.package == package,
        NavAppRow.version_range == "*",
        NavAppRow.oem == oem,
        NavAppRow.system_lang == "en",
    )
    row = (await db.execute(stmt)).scalar_one_or_none()
    if row is None:
        row = NavAppRow(
            package=package,
            display_name=display_name,
            version_range="*",
            oem=oem,
            system_lang="en",
        )
        db.add(row)
        await db.flush()
    return row


async def _ensure_seed_screen(
    db: AsyncSession,
    *,
    app_row: NavAppRow,
    signature: str,
    breadcrumb: str,
) -> NavScreenRow:
    stmt = select(NavScreenRow).where(
        NavScreenRow.app_id == app_row.id,
        NavScreenRow.signature == signature,
    )
    row = (await db.execute(stmt)).scalar_one_or_none()
    if row is None:
        row = NavScreenRow(
            app_id=app_row.id,
            package=app_row.package,
            version_range=app_row.version_range,
            oem=app_row.oem,
            system_lang=app_row.system_lang,
            signature=signature,
            breadcrumb=breadcrumb,
            source="web_seed",
        )
        db.add(row)
        await db.flush()
    return row


async def import_kb_seed(
    db: AsyncSession,
    *,
    seed_path: Path | None = None,
    compute_embeddings: bool = True,
) -> SeedImportSummary:
    """
    Validate and idempotently import `saarthi_kb_seed_v1.json` into nav_* tables
    with `source='web_seed'`, `status='seed'`, and `needs_review=True`.
    """
    seed = load_kb_seed(seed_path)
    summary = SeedImportSummary(tasks_seen=len(seed.tasks))
    embedder = get_embedder()

    for task in seed.tasks:
        pkg, display_name = _resolve_task_package(task)
        descs = _build_seed_descriptions(task)
        descs_json = descs.model_dump_json()

        emb: list[float] | None = None
        if compute_embeddings:
            emb_src = " | ".join(
                [
                    task.goal_en,
                    *descs.en,
                    *descs.ta,
                    *descs.hi,
                    *descs.ta_roman,
                    *descs.hi_roman,
                ]
            )
            emb = await embed_text(emb_src, task_type="RETRIEVAL_DOCUMENT")
            if emb is not None:
                summary.embeddings_computed += 1

        for v_idx, variant in enumerate(task.variants):
            oem = _normalize_oem(variant.oem)
            app_row = await _upsert_seed_app(
                db, package=pkg, display_name=display_name, oem=oem
            )
            dest_id = f"seed.{task.id}.{oem}"
            if len(task.variants) > 1 and any(
                _normalize_oem(other.oem) == oem
                for o_idx, other in enumerate(task.variants)
                if o_idx != v_idx
            ):
                dest_id = f"{dest_id}_{v_idx}"

            done_when = variant.non_placeholder_done_when
            prev_sig = f"seed:{task.id}:{oem}:entry"
            await _ensure_seed_screen(
                db, app_row=app_row, signature=prev_sig, breadcrumb=display_name
            )

            for s_idx, step in enumerate(variant.steps):
                is_last = s_idx == len(variant.steps) - 1
                next_sig = (
                    f"seed:{task.id}:{oem}:done"
                    if is_last
                    else f"seed:{task.id}:{oem}:s{s_idx + 1}"
                )
                step_caption = (
                    step.labels[0]
                    if step.labels
                    else (
                        step.instruction_hint
                        if step.instruction_hint
                        and not is_runtime_placeholder(step.instruction_hint)
                        else runtime_param_caption(step.runtime_params)
                        or f"{step.step_type.replace('_', ' ')} target"
                    )
                )
                await _ensure_seed_screen(
                    db,
                    app_row=app_row,
                    signature=next_sig,
                    breadcrumb=f"{display_name} > {step_caption}",
                )

                # TargetSpec-style JSON without brittle selectors (labels + runtime params only)
                target_payload: dict[str, Any] = {
                    "labels": step.labels,
                    "view_id_hints": [],
                    "roles": [rp["role"] for rp in step.runtime_params]
                    or (["switch"] if step.step_type == "toggle" else ["button"]),
                    "region_hint": (
                        step.runtime_params[0]["region"] if step.runtime_params else None
                    ),
                    "runtime_params": step.runtime_params,
                    "optional": step.optional,
                    "instruction_hint": (
                        None
                        if step.step_type == "user_types"
                        else step.instruction_hint
                    ),
                }
                selector_key = (
                    f"seed:{hashlib.sha256(f'{dest_id}:{s_idx}'.encode()).hexdigest()[:12]}"
                )
                expected_after: dict[str, Any] = (
                    {"any_of_labels": done_when, "package": pkg}
                    if is_last and done_when
                    else {"package": pkg}
                )
                label_variants = {"en": step.labels, "ta": [], "hi": []}

                edge_stmt = select(NavEdgeRow).where(
                    NavEdgeRow.app_id == app_row.id,
                    NavEdgeRow.from_signature == prev_sig,
                    NavEdgeRow.to_signature == next_sig,
                    NavEdgeRow.selector_key == selector_key,
                    NavEdgeRow.action == "click",
                )
                edge_row = (await db.execute(edge_stmt)).scalar_one_or_none()
                if edge_row is None:
                    db.add(
                        NavEdgeRow(
                            app_id=app_row.id,
                            package=pkg,
                            version_range="*",
                            oem=oem,
                            system_lang="en",
                            from_signature=prev_sig,
                            to_signature=next_sig,
                            target_json=json.dumps(target_payload, ensure_ascii=False),
                            selector_key=selector_key,
                            action="click",
                            source="web_seed",
                            verified_count=0,
                            fail_count=0,
                            status="seed",
                            step_caption=step_caption,
                            speech_text=step.instruction_hint or f"Tap {step_caption}.",
                            step_type=step.step_type,
                            expected_after_json=json.dumps(
                                expected_after, ensure_ascii=False
                            ),
                            locale_independent=False,
                            label_variants_json=json.dumps(
                                label_variants, ensure_ascii=False
                            ),
                        )
                    )
                    summary.edges_created += 1
                else:
                    edge_row.target_json = json.dumps(target_payload, ensure_ascii=False)
                    edge_row.step_type = step.step_type
                    edge_row.expected_after_json = json.dumps(
                        expected_after, ensure_ascii=False
                    )
                    edge_row.label_variants_json = json.dumps(
                        label_variants, ensure_ascii=False
                    )
                prev_sig = next_sig

            dest_row = (
                await db.execute(
                    select(NavDestinationRow).where(
                        NavDestinationRow.package == pkg,
                        NavDestinationRow.version_range == "*",
                        NavDestinationRow.oem == oem,
                        NavDestinationRow.system_lang == "en",
                        NavDestinationRow.id == dest_id,
                    )
                )
            ).scalar_one_or_none()
            sources_urls = [seed.sources[s] for s in variant.sources if s in seed.sources]
            done_sig = f"seed:{task.id}:{oem}:done"
            if dest_row is None:
                dest_row = NavDestinationRow(
                    id=dest_id,
                    app_id=app_row.id,
                    package=pkg,
                    version_range="*",
                    oem=oem,
                    system_lang="en",
                    screen_signature=done_sig,
                    target_control_json=None,
                    breadcrumb=f"{display_name} > {task.goal_en}",
                    descriptions_json=descs_json,
                    embedding=emb,
                    embedding_model=embedder.model_name if emb is not None else None,
                    embedding_version=embedder.version if emb is not None else None,
                    sensitive=(task.risk == "high"),
                    source="web_seed",
                    needs_review=True,
                    status="seed",
                    evidence=variant.evidence,
                    seed_task_id=task.id,
                    sources_json=json.dumps(sources_urls, ensure_ascii=False),
                    done_when_json=json.dumps(done_when, ensure_ascii=False),
                )
                db.add(dest_row)
            else:
                dest_row.descriptions_json = descs_json
                dest_row.evidence = variant.evidence
                dest_row.sources_json = json.dumps(sources_urls, ensure_ascii=False)
                dest_row.done_when_json = json.dumps(done_when, ensure_ascii=False)
                if emb is not None:
                    dest_row.embedding = emb
                    dest_row.embedding_model = embedder.model_name
                    dest_row.embedding_version = embedder.version
            summary.variants_imported += 1

    await db.flush()
    return summary
