"""Backend merge logic for debug-only human Teach Mode recordings."""
from __future__ import annotations

import hashlib
import json
from dataclasses import dataclass
from typing import Any

from pydantic import BaseModel, ConfigDict, Field
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.agent.schemas import LocalizedText, NavDescriptions, NavElement, NavRegionHint, NavSource
from app.db.models import (
    NavAppRow,
    NavDestinationRow,
    NavEdgeRow,
    NavScreenRow,
    NavTeachRecordingRow,
)
from app.nav.ingest import detect_pii_reason
from app.nav.search import normalize_ui_locale


class TeachStepIn(BaseModel):
    model_config = ConfigDict(extra="ignore")

    index: int = Field(ge=1)
    step_type: str = "tap"
    before_signature: str = Field(min_length=1)
    after_signature: str = Field(min_length=1)
    view_id: str | None = None
    content_desc: str | None = None
    text: str | None = None
    typed_text: str | None = None
    class_name: str | None = None
    region: str | None = None
    bounds_norm: list[float] = Field(default_factory=list)
    postcondition_labels: list[str] = Field(default_factory=list)
    postcondition_package: str | None = None
    locale_independent: bool = False


class TeachRecordingIn(BaseModel):
    model_config = ConfigDict(extra="ignore")

    seed_task_id: str | None = None
    package: str = Field(min_length=1)
    app_version_code: int | None = None
    oem_family: str = "aosp"
    os_skin: str | None = None
    os_version: str | None = None
    os_build: str | None = None
    ui_locale: str = "en"
    breadcrumb: str | None = None
    steps: list[TeachStepIn] = Field(min_length=1)
    done_when_labels: list[str] = Field(default_factory=list)


@dataclass
class TeachMergeResult:
    recording_id: int
    destination_id: str
    steps_merged: int
    teach_recordings_count: int


def _validate_step_safety(step: TeachStepIn) -> None:
    if step.step_type == "user_types" and (
        (step.text is not None and step.text.strip())
        or (step.typed_text is not None and step.typed_text.strip())
    ):
        raise ValueError("user_types steps must never store typed user content")
    for field_val in (step.view_id, step.content_desc, step.text, *step.postcondition_labels):
        if field_val and detect_pii_reason(field_val) is not None:
            raise ValueError("PII gate rejected teach step content")


def _map_region_hint(region: str | None) -> NavRegionHint | None:
    if region == "top_right":
        return NavRegionHint.overflow_menu
    if region in ("top_left", "top_center"):
        return NavRegionHint.top_bar
    if region in ("bottom_left", "bottom_center", "bottom_right"):
        return NavRegionHint.bottom_bar
    return None


def _build_nav_element(step: TeachStepIn, sys_lang: str) -> NavElement:
    txt = LocalizedText()
    if step.text:
        if sys_lang == "ta":
            txt = LocalizedText(ta=step.text)
        elif sys_lang == "hi":
            txt = LocalizedText(hi=step.text)
        else:
            txt = LocalizedText(en=step.text)
    return NavElement(
        resource_id=step.view_id,
        text=txt,
        content_desc=step.content_desc,
        class_name=step.class_name,
        region_hint=_map_region_hint(step.region),
    )


async def merge_teach_recording(
    db: AsyncSession,
    payload: TeachRecordingIn,
    *,
    teacher_id: str = "admin",
) -> TeachMergeResult:
    for step in payload.steps:
        _validate_step_safety(step)
    for lbl in payload.done_when_labels:
        if lbl and detect_pii_reason(lbl) is not None:
            raise ValueError("PII gate rejected done_when label")

    sys_lang = normalize_ui_locale(payload.ui_locale)
    oem = payload.oem_family.strip().lower()
    raw_steps = [s.model_dump() for s in payload.steps]
    path_hash = hashlib.sha256(
        json.dumps(
            {
                "pkg": payload.package,
                "oem": oem,
                "lang": sys_lang,
                "steps": [
                    (s.before_signature, s.after_signature, s.view_id, s.step_type)
                    for s in payload.steps
                ],
            },
            sort_keys=True,
        ).encode("utf-8")
    ).hexdigest()

    # Locate matching seed or human destination
    dest_row: NavDestinationRow | None = None
    if payload.seed_task_id:
        res = await db.execute(
            select(NavDestinationRow)
            .where(
                NavDestinationRow.seed_task_id == payload.seed_task_id,
                NavDestinationRow.oem == oem,
                NavDestinationRow.system_lang == sys_lang,
            )
            .limit(1)
        )
        dest_row = res.scalar_one_or_none()
        if dest_row is None:
            res = await db.execute(
                select(NavDestinationRow)
                .where(
                    NavDestinationRow.seed_task_id == payload.seed_task_id,
                    NavDestinationRow.oem == oem,
                )
                .limit(1)
            )
            dest_row = res.scalar_one_or_none()

    app_row: NavAppRow | None = None
    if dest_row is not None:
        app_row = (
            await db.execute(select(NavAppRow).where(NavAppRow.id == dest_row.app_id))
        ).scalar_one_or_none()
    if app_row is None:
        app_res = await db.execute(
            select(NavAppRow).where(
                NavAppRow.package == payload.package,
                NavAppRow.version_range == "*",
                NavAppRow.oem == oem,
                NavAppRow.system_lang == sys_lang,
            )
        )
        app_row = app_res.scalar_one_or_none()
    if app_row is None:
        app_row = NavAppRow(
            package=payload.package,
            display_name=payload.package.rsplit(".", 1)[-1].title(),
            version_range="*",
            oem=oem,
            system_lang=sys_lang,
        )
        db.add(app_row)
        await db.flush()

    final_sig = payload.steps[-1].after_signature
    if dest_row is None:
        dest_id = (
            f"teach.{payload.seed_task_id or payload.package}.{oem}.{sys_lang}"
        )
        existing = (
            await db.execute(
                select(NavDestinationRow).where(
                    NavDestinationRow.app_id == app_row.id,
                    NavDestinationRow.id == dest_id,
                )
            )
        ).scalar_one_or_none()
        if existing is not None:
            dest_row = existing
        else:
            descs = NavDescriptions(
                en=[payload.breadcrumb or payload.seed_task_id or payload.package]
            )
            default_crumb = f"{app_row.display_name} > {payload.seed_task_id or 'Task'}"
            dest_row = NavDestinationRow(
                id=dest_id,
                app_id=app_row.id,
                package=payload.package,
                version_range="*",
                oem=oem,
                system_lang=sys_lang,
                screen_signature=final_sig,
                target_control_json=None,
                breadcrumb=payload.breadcrumb or default_crumb,
                descriptions_json=descs.model_dump_json(),
                sensitive=False,
                source=NavSource.human.value,
                needs_review=True,
                status="seed",
                evidence="third_party_guide",
                seed_task_id=payload.seed_task_id,
                done_when_json=json.dumps(payload.done_when_labels),
            )
            db.add(dest_row)
            await db.flush()

    # Ensure screens exist
    seen_sigs: set[str] = set()
    for step in payload.steps:
        seen_sigs.add(step.before_signature)
        seen_sigs.add(step.after_signature)
    for sig in sorted(seen_sigs):
        existing_scr = (
            await db.execute(
                select(NavScreenRow).where(
                    NavScreenRow.app_id == app_row.id,
                    NavScreenRow.signature == sig,
                )
            )
        ).scalar_one_or_none()
        if existing_scr is None:
            db.add(
                NavScreenRow(
                    app_id=app_row.id,
                    package=payload.package,
                    version_range=app_row.version_range,
                    oem=app_row.oem,
                    system_lang=app_row.system_lang,
                    signature=sig,
                    source=NavSource.human.value,
                )
            )

    # Merge edges with selectors, localized variants & postconditions
    for step in payload.steps:
        nav_el = _build_nav_element(step, sys_lang)
        sel_key = step.view_id or step.content_desc or step.text or f"step_{step.index}"
        expected_after: dict[str, Any] = {
            "package": step.postcondition_package or payload.package,
            "any_of_labels": list(step.postcondition_labels[:6]),
            "signature": step.after_signature,
        }
        existing_edge = (
            await db.execute(
                select(NavEdgeRow).where(
                    NavEdgeRow.app_id == app_row.id,
                    NavEdgeRow.from_signature == step.before_signature,
                    NavEdgeRow.to_signature == step.after_signature,
                    NavEdgeRow.selector_key == sel_key,
                )
            )
        ).scalar_one_or_none()

        label_variants: dict[str, list[str]] = {}
        obs_label = step.text or step.content_desc
        if obs_label:
            label_variants[sys_lang] = [obs_label]

        if existing_edge is None:
            db.add(
                NavEdgeRow(
                    app_id=app_row.id,
                    package=app_row.package,
                    version_range=app_row.version_range,
                    oem=app_row.oem,
                    system_lang=app_row.system_lang,
                    from_signature=step.before_signature,
                    to_signature=step.after_signature,
                    target_element_id=None,
                    target_json=nav_el.model_dump_json(),
                    selector_key=sel_key,
                    action="click",
                    source=NavSource.human.value,
                    verified_count=1,
                    status="candidate",
                    step_caption=obs_label or step.step_type,
                    step_type=step.step_type,
                    expected_after_json=json.dumps(expected_after),
                    locale_independent=bool(step.locale_independent or step.view_id),
                    label_variants_json=json.dumps(label_variants, ensure_ascii=False),
                )
            )
        else:
            existing_edge.target_json = nav_el.model_dump_json()
            existing_edge.expected_after_json = json.dumps(expected_after)
            existing_edge.locale_independent = bool(
                existing_edge.locale_independent or step.locale_independent or step.view_id
            )
            existing_variants: dict[str, list[str]] = (
                json.loads(existing_edge.label_variants_json)
                if existing_edge.label_variants_json
                else {}
            )
            if obs_label:
                bucket = existing_variants.setdefault(sys_lang, [])
                if obs_label not in bucket:
                    bucket.append(obs_label)
            existing_edge.label_variants_json = json.dumps(existing_variants, ensure_ascii=False)
            existing_edge.verified_count += 1

    dest_row.screen_signature = final_sig
    dest_row.teach_recordings_count = (dest_row.teach_recordings_count or 0) + 1
    dest_row.needs_review = True
    if payload.done_when_labels:
        dest_row.done_when_json = json.dumps(payload.done_when_labels, ensure_ascii=False)
    if payload.app_version_code is not None:
        dest_row.verified_app_version_code = payload.app_version_code
    if payload.os_build:
        dest_row.verified_os_build = payload.os_build

    rec_row = NavTeachRecordingRow(
        seed_task_id=payload.seed_task_id,
        destination_id=dest_row.id,
        package=payload.package,
        oem_family=oem,
        os_skin=payload.os_skin,
        os_version=payload.os_version,
        ui_locale=payload.ui_locale,
        app_version_code=payload.app_version_code,
        os_build=payload.os_build,
        path_hash=path_hash,
        steps_json=json.dumps(raw_steps, ensure_ascii=False),
        done_when_json=json.dumps(payload.done_when_labels, ensure_ascii=False),
        teacher_id=teacher_id,
    )
    db.add(rec_row)
    await db.flush()

    return TeachMergeResult(
        recording_id=rec_row.id,
        destination_id=dest_row.id,
        steps_merged=len(payload.steps),
        teach_recordings_count=dest_row.teach_recordings_count,
    )
