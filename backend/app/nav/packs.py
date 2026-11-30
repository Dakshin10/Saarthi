"""Phase 5: Per-app offline Memory Packs with 256-dim int8 Matryoshka embeddings & ETag."""
from __future__ import annotations

import hashlib
import json
import math
from datetime import UTC, datetime
from typing import Any

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.agent.schemas import NavDescriptions
from app.core.config import get_settings
from app.db.models import NavDestinationRow, NavTaskMemoryRow
from app.integrations.groq_client import embed_text
from app.nav.ingest import detect_pii_reason
from app.nav.memory import is_package_memory_allowed
from app.nav.planner import plan_from_nav_kb

MAX_PACK_BYTES = 300 * 1024
MATRYOSHKA_DIMS = 256


def matryoshka_quantize_int8(
    vector: list[float], dims: int = MATRYOSHKA_DIMS
) -> list[int]:
    """
    Truncate embedding to first `dims` (256-dim Matryoshka prefix), L2-normalize,
    and symmetric int8-quantize into [-127, 127].
    """
    if not vector:
        return [0] * dims
    prefix = [float(x) for x in vector[:dims]]
    if len(prefix) < dims:
        prefix.extend([0.0] * (dims - len(prefix)))
    norm = math.sqrt(sum(x * x for x in prefix))
    if norm <= 1e-12:
        return [0] * dims
    unit = [x / norm for x in prefix]
    max_abs = max(abs(x) for x in unit)
    if max_abs <= 1e-12:
        return [0] * dims
    scale = 127.0 / max_abs
    return [max(-127, min(127, int(round(x * scale)))) for x in unit]


def _entry_is_pii_clean(goal: str, descs: NavDescriptions, steps: list[dict[str, Any]]) -> bool:
    texts: list[str] = [goal]
    texts.extend(descs.en)
    texts.extend(descs.ta)
    texts.extend(descs.hi)
    texts.extend(descs.ta_roman)
    texts.extend(descs.hi_roman)
    for st in steps:
        for k in ("caption", "caption_text", "speech", "speech_text", "target_label"):
            v = st.get(k)
            if isinstance(v, str) and v.strip():
                texts.append(v)
    return all(detect_pii_reason(t) is None for t in texts)


def _compute_etag(stable_payload: dict[str, Any]) -> str:
    raw = json.dumps(stable_payload, sort_keys=True, separators=(",", ":"), ensure_ascii=False)
    digest = hashlib.sha256(raw.encode("utf-8")).hexdigest()[:24]
    return f'"{digest}"'


async def build_app_memory_pack(
    db: AsyncSession,
    *,
    package: str,
    max_bytes: int = MAX_PACK_BYTES,
) -> tuple[dict[str, Any], str]:
    """
    Build a compact (< 300 KB), PII-free offline Memory Pack JSON and deterministic ETag
    for a single Android package.
    """
    if not is_package_memory_allowed(package):
        empty_stable: dict[str, Any] = {
            "schema_version": 1,
            "package": package,
            "embedding_dim": MATRYOSHKA_DIMS,
            "quantization": "int8",
            "tasks": [],
        }
        etag = _compute_etag(empty_stable)
        return {**empty_stable, "etag": etag, "generated_at": datetime.now(UTC).isoformat()}, etag

    entries: list[tuple[int, dict[str, Any]]] = []
    seen_ids: set[str] = set()

    # 1. Learned / composite active task memory entries
    mem_rows = list(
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
    for m in mem_rows:
        descs = NavDescriptions.model_validate(json.loads(m.descriptions_json))
        raw_steps: list[dict[str, Any]] = json.loads(m.steps_json)
        compact_steps = [
            {
                "caption": str(s.get("caption_text") or s.get("instruction") or "Next step"),
                "speech": str(s.get("speech_text") or s.get("caption_text") or "Next step"),
                "target_label": str(s.get("target_label") or s.get("selector_key") or ""),
            }
            for s in raw_steps
        ]
        if not _entry_is_pii_clean(m.goal, descs, compact_steps):
            continue
        vec = m.embedding
        if vec is None:
            emb_src = " | ".join([m.goal, *descs.en, *descs.ta_roman, *descs.hi_roman])
            vec = await embed_text(emb_src, task_type="RETRIEVAL_DOCUMENT")
        emb_q8 = matryoshka_quantize_int8(vec or [], dims=MATRYOSHKA_DIMS)
        seen_ids.add(m.task_id)
        rank_score = m.success_count - m.fail_count
        entries.append(
            (
                rank_score,
                {
                    "task_id": m.task_id,
                    "goal": m.goal,
                    "descriptions": descs.model_dump(),
                    "steps": compact_steps,
                    "emb_q8": emb_q8,
                },
            )
        )

    # 2. Seeded / promoted Nav destinations
    dest_rows = list(
        (
            await db.execute(
                select(NavDestinationRow).where(
                    NavDestinationRow.package == package,
                    NavDestinationRow.needs_review.is_(False),
                    NavDestinationRow.sensitive.is_(False),
                )
            )
        )
        .scalars()
        .all()
    )
    for dr in dest_rows:
        if dr.id in seen_ids:
            continue
        descs = NavDescriptions.model_validate(json.loads(dr.descriptions_json))
        steps_list: list[dict[str, Any]] = []
        kb_plan = None
        settings = get_settings()
        query_seed = descs.en[0] if descs.en else dr.breadcrumb
        kb_res = await plan_from_nav_kb(
            db,
            query=query_seed,
            app_package=package,
            min_score=min(0.1, settings.confirm_threshold),
        )
        if kb_res is not None:
            kb_plan = kb_res[0]
            steps_list = [
                {
                    "caption": st.caption_text,
                    "speech": st.speech_text,
                    "target_label": (st.target_spec.labels[0] if st.target_spec.labels else ""),
                }
                for st in kb_plan.steps
            ]
        if not steps_list or not _entry_is_pii_clean(dr.breadcrumb, descs, steps_list):
            continue
        vec = dr.embedding
        if vec is None:
            emb_src = " | ".join(
                [dr.breadcrumb, *descs.en, *descs.ta, *descs.hi, *descs.ta_roman, *descs.hi_roman]
            )
            vec = await embed_text(emb_src, task_type="RETRIEVAL_DOCUMENT")
        emb_q8 = matryoshka_quantize_int8(vec or [], dims=MATRYOSHKA_DIMS)
        seen_ids.add(dr.id)
        entries.append(
            (
                100 if dr.source == "recipe" else 10,
                {
                    "task_id": dr.id,
                    "goal": dr.breadcrumb,
                    "descriptions": descs.model_dump(),
                    "steps": steps_list,
                    "emb_q8": emb_q8,
                },
            )
        )

    entries.sort(key=lambda pair: pair[0], reverse=True)
    tasks = [pair[1] for pair in entries]

    def _serialize(task_list: list[dict[str, Any]]) -> tuple[dict[str, Any], str, bytes]:
        stable = {
            "schema_version": 1,
            "package": package,
            "embedding_dim": MATRYOSHKA_DIMS,
            "quantization": "int8",
            "tasks": task_list,
        }
        tag = _compute_etag(stable)
        full = {
            **stable,
            "etag": tag,
            "generated_at": datetime.now(UTC).isoformat(),
        }
        encoded = json.dumps(full, separators=(",", ":"), ensure_ascii=False).encode("utf-8")
        return full, tag, encoded

    pack, etag, raw_bytes = _serialize(tasks)
    while len(raw_bytes) >= max_bytes and tasks:
        tasks = tasks[:-1]
        pack, etag, raw_bytes = _serialize(tasks)

    return pack, etag


async def list_pack_manifests(db: AsyncSession) -> list[dict[str, Any]]:
    """Return ETag & byte-size manifests for all packages having active packs."""
    pkgs_mem = set(
        (
            await db.execute(
                select(NavTaskMemoryRow.package).where(NavTaskMemoryRow.status == "active")
            )
        )
        .scalars()
        .all()
    )
    pkgs_dest = set(
        (
            await db.execute(
                select(NavDestinationRow.package).where(
                    NavDestinationRow.needs_review.is_(False),
                    NavDestinationRow.sensitive.is_(False),
                )
            )
        )
        .scalars()
        .all()
    )
    all_pkgs = sorted(p for p in (pkgs_mem | pkgs_dest) if is_package_memory_allowed(p))
    out: list[dict[str, Any]] = []
    for pkg in all_pkgs:
        pack, etag = await build_app_memory_pack(db, package=pkg)
        size = len(json.dumps(pack, separators=(",", ":"), ensure_ascii=False).encode("utf-8"))
        out.append(
            {
                "package": pkg,
                "etag": etag,
                "task_count": len(pack["tasks"]),
                "byte_size": size,
            }
        )
    return out
