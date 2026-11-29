"""Semantic destination search over multilingual NavDestination embeddings (Phase 1)."""
from __future__ import annotations

import json
import math
import re
from collections.abc import Sequence
from dataclasses import dataclass

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.agent.normalizer import get_transcript_normalizer
from app.agent.schemas import (
    NavApp,
    NavDescriptions,
    NavDestination,
    NavElement,
    NavSource,
)
from app.db.models import NavAppRow, NavDestinationRow
from app.integrations.embedder import get_embedder
from app.integrations.groq_client import GroqRateLimitedError, embed_text


@dataclass
class DestinationSearchResult:
    destination: NavDestination
    score: float
    matched_descriptions: list[str]
    used_embedding: bool
    rate_limited: bool = False


def normalize_search_lang(language: str | None, query: str = "") -> str:
    if language:
        low = language.lower()
        if low.startswith("ta"):
            return "ta"
        if low.startswith("hi"):
            return "hi"
        return "en"
    if re.search(r"[\u0B80-\u0BFF]", query):
        return "ta"
    if re.search(r"[\u0900-\u097F]", query):
        return "hi"
    return "en"


def cosine_similarity(a: Sequence[float], b: Sequence[float]) -> float:
    if not a or not b or len(a) != len(b):
        return 0.0
    dot = sum(x * y for x, y in zip(a, b, strict=True))
    norm_a = math.sqrt(sum(x * x for x in a))
    norm_b = math.sqrt(sum(y * y for y in b))
    if norm_a == 0.0 or norm_b == 0.0:
        return 0.0
    return dot / (norm_a * norm_b)


def destination_embedding_text(dest: NavDestination) -> str:
    """Build combined multilingual text embedded into nav_destinations.embedding."""
    parts = [dest.breadcrumb]
    parts.extend(dest.descriptions.en)
    parts.extend(dest.descriptions.ta)
    parts.extend(dest.descriptions.hi)
    return " | ".join(p.strip() for p in parts if p and p.strip())


def _lexical_score(query: str, lang_descs: list[str], breadcrumb: str) -> float:
    q = query.strip().lower()
    if not q:
        return 0.0
    q_tokens = {t for t in re.split(r"[^\w\u0900-\u097F\u0B80-\u0BFF]+", q) if t}
    best = 0.0
    for desc in [*lang_descs, breadcrumb]:
        d = desc.strip().lower()
        if not d:
            continue
        if q == d:
            best = max(best, 1.0)
            continue
        if q in d or d in q:
            ratio = min(len(q), len(d)) / max(len(q), len(d))
            best = max(best, 0.72 + 0.25 * ratio)
        d_tokens = {t for t in re.split(r"[^\w\u0900-\u097F\u0B80-\u0BFF]+", d) if t}
        if q_tokens and d_tokens:
            overlap = len(q_tokens & d_tokens)
            if overlap > 0:
                jaccard = overlap / len(q_tokens | d_tokens)
                recall = overlap / len(q_tokens)
                d_recall = overlap / len(d_tokens)
                token_score = 0.35 * jaccard + 0.35 * recall + 0.30 * d_recall
                if d_tokens <= q_tokens:
                    token_score = max(token_score, 0.70)
                best = max(best, token_score)
    return min(best, 1.0)


def _row_to_destination(dr: NavDestinationRow, app_row: NavAppRow) -> NavDestination:
    app = NavApp(
        package=app_row.package,
        display_name=app_row.display_name,
        version_range=app_row.version_range,
        oem=app_row.oem,
        system_lang=app_row.system_lang,
    )
    descs = NavDescriptions.model_validate(json.loads(dr.descriptions_json))
    ctrl = (
        NavElement.model_validate_json(dr.target_control_json)
        if dr.target_control_json
        else None
    )
    return NavDestination(
        id=dr.id,
        app=app,
        screen_signature=dr.screen_signature,
        target_control=ctrl,
        breadcrumb=dr.breadcrumb,
        descriptions=descs,
        sensitive=dr.sensitive,
        source=NavSource(dr.source),
        needs_review=dr.needs_review,
    )


def _descriptions_for_lang(descs: NavDescriptions, lang: str) -> list[str]:
    if lang == "ta":
        return list(descs.ta)
    if lang == "hi":
        return list(descs.hi)
    return list(descs.en)


async def search_destinations(
    db: AsyncSession,
    query: str,
    *,
    app_package: str | None = None,
    language: str | None = None,
    version_range: str | None = None,
    oem: str | None = None,
    system_lang: str | None = None,
    top_k: int = 5,
    fallback_on_rate_limit: bool = True,
) -> list[DestinationSearchResult]:
    """
    Semantic top-k search over nav_destinations with language filtering.
    Uses configured embeddings (handling 429 identically to structured LLM calls)
    with cosine distance on Postgres+pgvector or in-memory cosine/lexical scoring on SQLite.
    """
    lang = normalize_search_lang(language, query)

    stmt = select(NavDestinationRow, NavAppRow).join(
        NavAppRow, NavDestinationRow.app_id == NavAppRow.id
    )
    if app_package:
        stmt = stmt.where(NavDestinationRow.package == app_package)
    if version_range and version_range != "*":
        stmt = stmt.where(NavDestinationRow.version_range == version_range)
    if oem:
        stmt = stmt.where(NavDestinationRow.oem == oem)
    if system_lang:
        stmt = stmt.where(NavDestinationRow.system_lang == system_lang)

    rows = list((await db.execute(stmt)).all())
    if not rows:
        return []

    candidates: list[tuple[NavDestinationRow, NavDestination, list[str]]] = []
    for dr, app_row in rows:
        dest = _row_to_destination(dr, app_row)
        lang_descs = _descriptions_for_lang(dest.descriptions, lang)
        if lang_descs:
            candidates.append((dr, dest, lang_descs))

    if not candidates:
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

    active_model = get_embedder().model_name
    results: list[DestinationSearchResult] = []
    for dr, dest, lang_descs in candidates:
        best_score = 0.0
        used_emb = False
        for idx, form in enumerate(variants):
            q_vec = q_vecs[idx] if idx < len(q_vecs) else None
            can_compare_vec = (
                q_vec is not None
                and dr.embedding is not None
                and dr.embedding_model == active_model
                and len(dr.embedding) == len(q_vec)
            )
            if can_compare_vec and q_vec is not None and dr.embedding is not None:
                vec_score = cosine_similarity(q_vec, dr.embedding)
                lex = _lexical_score(form, lang_descs, dest.breadcrumb)
                form_score = max(0.0, vec_score * 0.85 + lex * 0.15)
                used_emb = True
            else:
                form_score = _lexical_score(form, lang_descs, dest.breadcrumb)
            if form_score > best_score:
                best_score = form_score
        score = best_score

        if score >= 0.1:
            results.append(
                DestinationSearchResult(
                    destination=dest,
                    score=score,
                    matched_descriptions=lang_descs,
                    used_embedding=used_emb,
                    rate_limited=rate_limited,
                )
            )

    results.sort(key=lambda r: r.score, reverse=True)
    return results[:top_k]
