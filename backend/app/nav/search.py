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
from app.core.config import get_settings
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
    rrf_score: float = 0.0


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


def normalize_ui_locale(locale: str | None) -> str:
    """Map BCP-47 locale tags (e.g. ta-IN, hi-IN, en-US) to KB system_lang keys."""
    if not locale:
        return "en"
    low = locale.strip().lower().replace("_", "-")
    if low.startswith("ta"):
        return "ta"
    if low.startswith("hi"):
        return "hi"
    return "en"


def canonical_oem_candidates(oem: str | None) -> list[str]:
    """Ordered KB OEM keys to check for a detected OEM family."""
    if not oem:
        return []
    low = oem.strip().lower()
    mapping: dict[str, list[str]] = {
        "pixel": ["pixel", "aosp", "generic"],
        "aosp": ["aosp", "pixel", "generic"],
        "samsung": ["samsung", "generic"],
        "xiaomi": ["xiaomi", "generic"],
        "redmi": ["xiaomi", "generic"],
        "poco": ["xiaomi", "generic"],
        "oppo": ["oppo_realme", "generic"],
        "realme": ["oppo_realme", "generic"],
        "oneplus": ["oppo_realme", "generic"],
        "oppo_realme": ["oppo_realme", "generic"],
        "vivo": ["vivo", "generic"],
        "iqoo": ["vivo", "generic"],
        "generic": ["generic"],
    }
    return list(mapping.get(low, [low, "generic"]))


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
    parts.extend(dest.descriptions.ta_roman)
    parts.extend(dest.descriptions.hi_roman)
    return " | ".join(p.strip() for p in parts if p and p.strip())


_QUERY_STOPWORDS: frozenset[str] = frozenset(
    {
        "how",
        "to",
        "in",
        "on",
        "the",
        "a",
        "an",
        "my",
        "for",
        "of",
        "and",
        "is",
        "do",
        "i",
        "can",
        "you",
        "please",
        "help",
        "me",
        "with",
        "from",
        "app",
    }
)


def _tokenize(text: str) -> list[str]:
    return [
        t
        for t in re.split(r"[^\w\u0900-\u097F\u0B80-\u0BFF]+", text.strip().lower())
        if t
    ]


def _char_trigrams(text: str) -> set[str]:
    cleaned = re.sub(r"\s+", " ", text.strip().lower())
    if len(cleaned) < 3:
        return {cleaned} if cleaned else set()
    padded = f" {cleaned} "
    return {padded[i : i + 3] for i in range(len(padded) - 2)}


def _trigram_similarity(query: str, target: str) -> float:
    qt = _char_trigrams(query)
    dt = _char_trigrams(target)
    if not qt or not dt:
        return 0.0
    return len(qt & dt) / len(qt | dt)


def _bm25_corpus_scores(
    query_tokens_list: list[list[str]],
    docs_tokens: list[list[str]],
    *,
    k1: float = 1.5,
    b: float = 0.75,
) -> list[float]:
    """Compute Okapi BM25 scores per document (max across query variants), normalized to [0, 1]."""
    n_docs = len(docs_tokens)
    if n_docs == 0 or not query_tokens_list:
        return [0.0] * n_docs
    avgdl = sum(len(d) for d in docs_tokens) / max(1, n_docs)
    if avgdl <= 0.0:
        return [0.0] * n_docs

    df: dict[str, int] = {}
    for d in docs_tokens:
        for tok in set(d):
            df[tok] = df.get(tok, 0) + 1

    scores = [0.0] * n_docs
    for q_tokens in query_tokens_list:
        if not q_tokens:
            continue
        unique_q = list(dict.fromkeys(q_tokens))
        for idx, doc_toks in enumerate(docs_tokens):
            dl = len(doc_toks)
            if dl == 0:
                continue
            tf_map: dict[str, int] = {}
            for tok in doc_toks:
                tf_map[tok] = tf_map.get(tok, 0) + 1
            raw = 0.0
            for qt in unique_q:
                tf = tf_map.get(qt, 0)
                if tf == 0:
                    continue
                n_qi = df.get(qt, 0)
                idf = math.log(1.0 + (n_docs - n_qi + 0.5) / (n_qi + 0.5))
                denom = tf + k1 * (1.0 - b + b * (dl / avgdl))
                raw += idf * ((tf * (k1 + 1.0)) / max(1e-9, denom))
            # Normalize saturating to (0, 1) relative to query length
            norm = 1.0 - math.exp(-raw / max(1.5, len(unique_q) * 0.9))
            if norm > scores[idx]:
                scores[idx] = norm
    return scores


def _lexical_score(query: str, lang_descs: list[str], breadcrumb: str) -> float:
    q = query.strip().lower()
    if not q:
        return 0.0
    q_tokens_all = set(_tokenize(q))
    q_tokens = q_tokens_all - _QUERY_STOPWORDS or q_tokens_all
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
        d_tokens_all = set(_tokenize(d))
        d_tokens = d_tokens_all - _QUERY_STOPWORDS or d_tokens_all
        if q_tokens and d_tokens:
            overlap = len(q_tokens & d_tokens)
            if overlap > 0:
                jaccard = overlap / len(q_tokens | d_tokens)
                recall = overlap / len(q_tokens)
                d_recall = overlap / len(d_tokens)
                token_score = 0.35 * jaccard + 0.35 * recall + 0.30 * d_recall
                if len(d_tokens) >= 2 and d_tokens <= q_tokens:
                    token_score = max(token_score, 0.70)
                best = max(best, token_score)
        tri = _trigram_similarity(q, d)
        if tri >= 0.22:
            best = max(best, tri * 0.85)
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
        status=dr.status,
        evidence=dr.evidence,
    )


def _descriptions_for_lang(descs: NavDescriptions, lang: str) -> list[str]:
    if lang == "ta":
        return [*descs.ta, *descs.ta_roman]
    if lang == "hi":
        return [*descs.hi, *descs.hi_roman]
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
    include_seed: bool = False,
) -> list[DestinationSearchResult]:
    """
    Semantic top-k search over nav_destinations with language filtering.
    By default (`include_seed=False`), `web_seed` / `status='seed'` entries are excluded
    so unverified seed paths are never served as Layer-1 Plan-Ahead guides.
    """
    lang = normalize_search_lang(language, query)

    stmt = select(NavDestinationRow, NavAppRow).join(
        NavAppRow, NavDestinationRow.app_id == NavAppRow.id
    )
    stmt = stmt.where(NavDestinationRow.status != "rejected")
    if not include_seed:
        stmt = stmt.where(
            NavDestinationRow.status != "seed",
            NavDestinationRow.source != "web_seed",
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

    settings = get_settings()
    active_model = get_embedder().model_name
    variants_tokens = [_tokenize(form) for form in variants]
    docs_tokens = [
        _tokenize(
            " ".join(
                [
                    dest.breadcrumb,
                    *lang_descs,
                    *dest.descriptions.ta_roman,
                    *dest.descriptions.hi_roman,
                ]
            )
        )
        for _dr, dest, lang_descs in candidates
    ]
    bm25_scores = _bm25_corpus_scores(variants_tokens, docs_tokens)

    scored_rows: list[tuple[int, NavDestination, list[str], float, float, bool]] = []
    for cand_idx, (dr, dest, lang_descs) in enumerate(candidates):
        searchable_descs = (
            [
                *lang_descs,
                *dest.descriptions.ta_roman,
                *dest.descriptions.hi_roman,
            ]
            if lang == "en"
            else lang_descs
        )
        bm25 = bm25_scores[cand_idx]
        best_vec = 0.0
        best_lex = 0.0
        best_score = 0.0
        used_emb = False
        for idx, form in enumerate(variants):
            q_vec = q_vecs[idx] if idx < len(q_vecs) else None
            lex_direct = _lexical_score(form, searchable_descs, dest.breadcrumb)
            lex = max(lex_direct, 0.70 * lex_direct + 0.30 * bm25) if bm25 > 0.0 else lex_direct
            allowed_models = {active_model}
            if q_vec is not None and len(q_vec) != settings.embedding_dim:
                # Synthetic/test embeddings with non-default dimension match configured model name
                allowed_models.add(settings.embedding_model)
            can_compare_vec = (
                q_vec is not None
                and dr.embedding is not None
                and dr.embedding_model in allowed_models
                and len(dr.embedding) == len(q_vec)
            )
            if can_compare_vec and q_vec is not None and dr.embedding is not None:
                vec_score = max(0.0, cosine_similarity(q_vec, dr.embedding))
                is_hash_fallback = (
                    active_model == "local-hash-v1"
                    and len(q_vec) == settings.embedding_dim
                )
                if is_hash_fallback:
                    form_score = max(lex * 0.95, vec_score * 0.35 + lex * 0.65)
                else:
                    form_score = max(lex * 0.90, vec_score * 0.82 + lex * 0.18)
                if vec_score > best_vec:
                    best_vec = vec_score
                used_emb = True
            else:
                form_score = lex
            if lex > best_lex:
                best_lex = lex
            if form_score > best_score:
                best_score = form_score
        scored_rows.append(
            (
                cand_idx,
                dest,
                lang_descs,
                best_score,
                max(best_vec, 0.0) if used_emb else -1.0,
                used_emb,
            )
        )

    # Reciprocal Rank Fusion (k=60) over vector rank and lexical rank
    vec_order = sorted(
        [row[0] for row in scored_rows if row[5]],
        key=lambda cid: scored_rows[cid][4],
        reverse=True,
    )

    def _lex_descs(cid: int) -> list[str]:
        row_dest = scored_rows[cid][1]
        base = scored_rows[cid][2]
        if lang == "en":
            return [*base, *row_dest.descriptions.ta_roman, *row_dest.descriptions.hi_roman]
        return base

    lex_order = sorted(
        [
            row[0]
            for row in scored_rows
            if (row[3] >= 0.05 and bm25_scores[row[0]] > 0.0)
            or _lexical_score(query, _lex_descs(row[0]), row[1].breadcrumb) >= 0.12
        ],
        key=lambda cid: max(
            bm25_scores[cid],
            _lexical_score(
                variants[0],
                _lex_descs(cid),
                scored_rows[cid][1].breadcrumb,
            ),
        ),
        reverse=True,
    )
    vec_rank_map = {cid: r + 1 for r, cid in enumerate(vec_order)}
    lex_rank_map = {cid: r + 1 for r, cid in enumerate(lex_order)}
    k_rrf = 60.0

    results: list[DestinationSearchResult] = []
    for cid, dest, lang_descs, score, _vec, used_emb in scored_rows:
        rrf = 0.0
        if cid in vec_rank_map:
            rrf += 1.0 / (k_rrf + vec_rank_map[cid])
        if cid in lex_rank_map:
            rrf += 1.0 / (k_rrf + lex_rank_map[cid])
        if score >= 0.1:
            results.append(
                DestinationSearchResult(
                    destination=dest,
                    score=score,
                    matched_descriptions=lang_descs,
                    used_embedding=used_emb,
                    rate_limited=rate_limited,
                    rrf_score=rrf,
                )
            )

    results.sort(key=lambda r: (round(r.rrf_score, 6), round(r.score, 6)), reverse=True)
    return results[:top_k]
