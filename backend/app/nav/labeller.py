"""Groq-assisted screen breadcrumb & natural description labeller + style lint (Phase 2)."""
from __future__ import annotations

import json
import re
from collections import deque
from dataclasses import dataclass
from typing import Any

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.agent.nodes.respond import MAX_SPEECH_WORDS, lint_speech_text
from app.agent.schemas import (
    NavApp,
    NavDescriptions,
    NavDestination,
    NavElement,
    NavSource,
)
from app.db.models import (
    NavAppRow,
    NavDestinationRow,
    NavEdgeRow,
    NavElementRow,
    NavScreenRow,
)
from app.integrations.groq_client import (
    GroqRateLimitedError,
    call_groq_structured,
    embed_text,
)
from app.nav.importer import upsert_nav_destination
from app.nav.search import destination_embedding_text

LABEL_SCHEMA: dict[str, Any] = {
    "type": "object",
    "properties": {
        "breadcrumb": {"type": "string"},
        "destinations": {
            "type": "array",
            "items": {
                "type": "object",
                "properties": {
                    "id": {"type": "string"},
                    "target_control_label": {"type": ["string", "null"]},
                    "descriptions": {
                        "type": "object",
                        "properties": {
                            "en": {"type": "array", "items": {"type": "string"}},
                            "ta": {"type": "array", "items": {"type": "string"}},
                            "hi": {"type": "array", "items": {"type": "string"}},
                            "ta_roman": {"type": "array", "items": {"type": "string"}},
                            "hi_roman": {"type": "array", "items": {"type": "string"}},
                        },
                    },
                },
            },
        },
    },
}


@dataclass
class LabelSummary:
    screens_labelled: int = 0
    destinations_saved: int = 0
    rate_limited: bool = False


def lint_descriptions_dict(raw: dict[str, list[str]]) -> NavDescriptions:
    """
    Clean descriptions for EN/TA/HI/ta_roman/hi_roman with Saarthi style lint
    (<= 15 words, no jargon), keeping 3..6 non-empty phrases per language when provided.
    """
    cleaned: dict[str, list[str]] = {
        "en": [],
        "ta": [],
        "hi": [],
        "ta_roman": [],
        "hi_roman": [],
    }
    for lang in ("en", "ta", "hi", "ta_roman", "hi_roman"):
        seen: set[str] = set()
        for item in raw.get(lang, []):
            linted = lint_speech_text(str(item)).strip()
            if not linted:
                continue
            assert len(linted.split()) <= MAX_SPEECH_WORDS
            key = linted.lower()
            if key not in seen:
                seen.add(key)
                cleaned[lang].append(linted)
            if len(cleaned[lang]) >= 6:
                break
    return NavDescriptions(
        en=cleaned["en"],
        ta=cleaned["ta"],
        hi=cleaned["hi"],
        ta_roman=cleaned["ta_roman"],
        hi_roman=cleaned["hi_roman"],
    )


def _compute_breadcrumbs(
    app_display_name: str,
    screens: list[NavScreenRow],
    edges: list[NavEdgeRow],
) -> dict[str, str]:
    forward_edges: list[NavEdgeRow] = []
    for e in edges:
        target = NavElement.model_validate_json(e.target_json)
        if (target.content_desc or "").strip().lower() in {"navigate up", "back", "collapse"}:
            continue
        forward_edges.append(e)

    targets = {e.to_signature for e in forward_edges}
    adj: dict[str, list[NavEdgeRow]] = {}
    for e in forward_edges:
        adj.setdefault(e.from_signature, []).append(e)

    root_sigs = [s.signature for s in screens if s.signature not in targets]
    if not root_sigs and screens:
        best_sig = max(
            (s.signature for s in screens),
            key=lambda sig: len(adj.get(sig, ())),
        )
        root_sigs = [best_sig]

    crumbs: dict[str, str] = {r: app_display_name for r in root_sigs}
    q: deque[str] = deque(root_sigs)
    while q:
        cur = q.popleft()
        cur_crumb = crumbs[cur]
        for edge in adj.get(cur, ()):
            if edge.to_signature in crumbs:
                continue
            target = NavElement.model_validate_json(edge.target_json)
            lbl = (
                edge.step_caption
                or target.text.en
                or target.text.ta
                or target.text.hi
                or target.content_desc
                or target.resource_id
                or "Step"
            )
            crumbs[edge.to_signature] = f"{cur_crumb} > {lbl}"
            q.append(edge.to_signature)
    return crumbs


def _fallback_descriptions(breadcrumb: str, focus_label: str) -> dict[str, list[str]]:
    topic = focus_label or breadcrumb.rsplit(">", 1)[-1].strip()
    t_low = topic.lower()
    if (
        "font" in t_low
        or "display size & text" in t_low
        or "display size and text" in t_low
        or "display size" in t_low
    ):
        return {
            "en": [
                "make text bigger",
                "increase font size",
                f"change {topic}",
            ],
            "ta": [
                "எழுத்து அளவை பெரிதாக்கு",
                "எழுத்து பெரிதாக்க வேண்டும்",
                "எழுத்து அளவு மாற்று",
            ],
            "hi": [
                "अक्षर बड़े करें",
                "फ़ॉन्ट का आकार बढ़ाएँ",
                "लिखावट बड़ी करनी है",
            ],
            "ta_roman": [
                "ezhuthu perusa maathanum",
                "font size perusa pannunga",
                "ezhuthu alavu maaththu",
            ],
            "hi_roman": [
                "font bada karna hai",
                "akshar bade karo",
                "likhawat badi karni hai",
            ],
        }
    if "notification" in t_low:
        return {
            "en": [
                "turn off notifications",
                "change notification settings",
                "stop alert sounds",
            ],
            "ta": [
                "அறிவிப்புகளை நிறுத்து",
                "நோட்டிபிகேஷன் சத்தம் மாற்று",
                "செய்தி ஒலி அமைப்பு",
            ],
            "hi": [
                "नोटिफिकेशन बंद करें",
                "संदेश की घंटी बंद करें",
                "अलर्ट आवाज़ बदलें",
            ],
            "ta_roman": [
                "notification off pannanum",
                "alert satham niruthu",
                "message sound maaththu",
            ],
            "hi_roman": [
                "notification band karo",
                "message ki ghanti band karo",
                "alert awaaz badlo",
            ],
        }
    if "wallpaper" in t_low:
        return {
            "en": [
                "change wallpaper",
                "change chat background",
                "set a new wallpaper picture",
            ],
            "ta": [
                "வால்பேப்பர் மாற்று",
                "பின்னணி படம் மாற்று",
                "புதிய வால்பேப்பர் வை",
            ],
            "hi": [
                "वॉलपेपर बदलें",
                "बैकग्राउंड तस्वीर बदलें",
                "नया वॉलपेपर लगाएँ",
            ],
            "ta_roman": [
                "wallpaper maaththanum",
                "chat background photo maaththu",
                "puthu wallpaper vai",
            ],
            "hi_roman": [
                "wallpaper badalna hai",
                "chat background photo badlo",
                "naya wallpaper lagao",
            ],
        }
    return {
        "en": [
            f"open {topic}",
            f"change {topic} setting",
            f"help me with {topic}",
        ],
        "ta": [
            f"{topic} திறக்க",
            f"{topic} அமைப்பை மாற்று",
            f"{topic} பார்க்க வேண்டும்",
        ],
        "hi": [
            f"{topic} खोलें",
            f"{topic} सेटिंग बदलें",
            f"{topic} देखना है",
        ],
        "ta_roman": [
            f"{topic} thirakkanum",
            f"{topic} setting maaththu",
        ],
        "hi_roman": [
            f"{topic} kholna hai",
            f"{topic} setting badlo",
        ],
    }


def _slug(s: str) -> str:
    return re.sub(r"[^a-z0-9]+", "_", s.lower()).strip("_")[:48] or "screen"


async def label_crawled_screens(
    db: AsyncSession,
    *,
    app_package: str | None = None,
    compute_embeddings: bool = True,
    use_llm: bool = True,
) -> LabelSummary:
    """
    Label crawled NavScreens with breadcrumbs and multilingual natural descriptions
    suitable for elderly smartphone users, saved with source='crawl' and needs_review=True.
    """
    summary = LabelSummary()
    app_stmt = select(NavAppRow)
    if app_package:
        app_stmt = app_stmt.where(NavAppRow.package == app_package)
    app_rows = list((await db.execute(app_stmt)).scalars().all())

    for app_row in app_rows:
        app = NavApp(
            package=app_row.package,
            display_name=app_row.display_name,
            version_range=app_row.version_range,
            oem=app_row.oem,
            system_lang=app_row.system_lang,
        )
        screens = list(
            (
                await db.execute(
                    select(NavScreenRow)
                    .where(NavScreenRow.app_id == app_row.id)
                    .order_by(NavScreenRow.id.asc())
                )
            )
            .scalars()
            .all()
        )
        edges = list(
            (
                await db.execute(
                    select(NavEdgeRow).where(NavEdgeRow.app_id == app_row.id)
                )
            )
            .scalars()
            .all()
        )
        elements = list(
            (
                await db.execute(
                    select(NavElementRow).where(NavElementRow.app_id == app_row.id)
                )
            )
            .scalars()
            .all()
        )
        elems_by_sig: dict[str, list[NavElementRow]] = {}
        for el in elements:
            elems_by_sig.setdefault(el.signature, []).append(el)

        crumbs = _compute_breadcrumbs(app_row.display_name, screens, edges)

        for scr in screens:
            if scr.source != "crawl" or scr.is_sensitive:
                continue
            crumb = crumbs.get(scr.signature) or scr.breadcrumb or app_row.display_name
            scr.breadcrumb = crumb
            scr_elems = elems_by_sig.get(scr.signature, [])
            elem_labels = [
                e.text_en or e.content_desc or e.text_ta or e.text_hi
                for e in scr_elems
                if not e.structural_only
                and (e.text_en or e.content_desc or e.text_ta or e.text_hi)
            ]
            terminal_controls = [
                e
                for e in scr_elems
                if e.is_terminal
                and not e.structural_only
                and (e.text_en or e.content_desc or e.text_ta or e.text_hi)
            ]

            llm_out: dict[str, Any] | None = None
            if use_llm:
                prompt = (
                    "You help elderly first-time smartphone users navigate Android.\n"
                    f"App: {app.display_name} ({app.package})\n"
                    f"Guessed path breadcrumb: {crumb}\n"
                    f"Screen UI labels: {elem_labels[:20]}\n"
                    "Return JSON with:\n"
                    "- breadcrumb: concise path like 'WhatsApp > Settings > Chats'\n"
                    "- descriptions: array of {id, target_control_label, descriptions: "
                    "{en: [3-6 short everyday requests], ta: [3-6 short Tamil phrases], "
                    "hi: [3-6 short Hindi phrases], ta_roman: [2-4 Tanglish phrases], "
                    "hi_roman: [2-4 Hinglish phrases]}}\n"
                    "Keep every description under 12 plain words — how an elderly person asks, "
                    "not the raw menu title."
                )
                try:
                    llm_out = await call_groq_structured(
                        prompt,
                        LABEL_SCHEMA,
                        tier="fast",
                        reasoning_effort="low",
                        schema_name="nav_labels",
                    )
                except GroqRateLimitedError:
                    summary.rate_limited = True
                    llm_out = None

            final_crumb = str(
                (llm_out or {}).get("breadcrumb") or crumb
            ).strip()
            scr.breadcrumb = final_crumb
            summary.screens_labelled += 1

            dest_specs: list[dict[str, Any]] = []
            if llm_out and isinstance(llm_out.get("destinations"), list):
                dest_specs = [d for d in llm_out["destinations"] if isinstance(d, dict)]

            if not dest_specs:
                leaf = final_crumb.rsplit(">", 1)[-1].strip()
                base_id = f"{app.package.rsplit('.', 1)[-1]}.{_slug(final_crumb)}"
                dest_specs.append(
                    {
                        "id": base_id,
                        "target_control_label": None,
                        "descriptions": _fallback_descriptions(final_crumb, leaf),
                    }
                )
                for tc in terminal_controls:
                    tc_lbl = tc.text_en or tc.content_desc or tc.text_ta or tc.text_hi or ""
                    if tc_lbl:
                        dest_specs.append(
                            {
                                "id": f"{base_id}.{_slug(tc_lbl)}",
                                "target_control_label": tc_lbl,
                                "descriptions": _fallback_descriptions(final_crumb, tc_lbl),
                            }
                        )

            for dspec in dest_specs:
                descs = lint_descriptions_dict(dspec.get("descriptions", {}))
                if not (
                    descs.en or descs.ta or descs.hi or descs.ta_roman or descs.hi_roman
                ):
                    continue
                tc_label = dspec.get("target_control_label")
                tc_row = next(
                    (
                        e
                        for e in scr_elems
                        if tc_label
                        and tc_label.lower()
                        in (
                            (e.text_en or "").lower(),
                            (e.content_desc or "").lower(),
                        )
                    ),
                    None,
                )
                target_ctrl = (
                    NavElement(
                        resource_id=tc_row.resource_id,
                        content_desc=tc_row.content_desc,
                        class_name=tc_row.class_name,
                        index_among_siblings=tc_row.index_among_siblings,
                        control_kind=tc_row.control_kind,
                        is_terminal=True,
                    )
                    if tc_row is not None
                    else None
                )
                dest_id = str(dspec.get("id") or f"{app.package}.{_slug(final_crumb)}")
                dest = NavDestination(
                    id=dest_id,
                    app=app,
                    screen_signature=scr.signature,
                    target_control=target_ctrl,
                    breadcrumb=final_crumb,
                    descriptions=descs,
                    sensitive=scr.is_sensitive,
                    source=NavSource.crawl,
                    needs_review=True,
                )
                vec: list[float] | None = None
                if compute_embeddings:
                    try:
                        vec = await embed_text(
                            destination_embedding_text(dest),
                            task_type="RETRIEVAL_DOCUMENT",
                        )
                    except GroqRateLimitedError:
                        summary.rate_limited = True
                        vec = None
                await upsert_nav_destination(db, app_row, dest, vec)
                summary.destinations_saved += 1

    await db.commit()
    return summary


async def review_destinations_cli(
    db: AsyncSession, *, app_package: str | None = None
) -> int:
    """Interactive CLI review step to approve or edit needs_review destinations."""
    stmt = select(NavDestinationRow).where(NavDestinationRow.needs_review.is_(True))
    if app_package:
        stmt = stmt.where(NavDestinationRow.package == app_package)
    rows = list((await db.execute(stmt)).scalars().all())
    if not rows:
        print("No destinations pending review.")
        return 0

    approved = 0
    for idx, row in enumerate(rows, start=1):
        descs = json.loads(row.descriptions_json)
        print(f"\n[{idx}/{len(rows)}] {row.id} ({row.package} / {row.oem})")
        print(f"  Breadcrumb: {row.breadcrumb}")
        print(f"  en: {descs.get('en', [])}")
        print(f"  ta: {descs.get('ta', [])}")
        print(f"  hi: {descs.get('hi', [])}")
        choice = input("  [a]pprove, [e]dit breadcrumb/en, [s]kip, [q]uit > ").strip().lower()
        if choice == "q":
            break
        if choice == "e":
            new_crumb = input(f"  Breadcrumb [{row.breadcrumb}]: ").strip()
            if new_crumb:
                row.breadcrumb = new_crumb
            new_en = input("  Add comma-separated EN phrases (blank to keep): ").strip()
            if new_en:
                extra = [lint_speech_text(p) for p in new_en.split(",") if p.strip()]
                descs["en"] = (descs.get("en", []) + extra)[:6]
                row.descriptions_json = json.dumps(descs)
            row.needs_review = False
            approved += 1
        elif choice == "a":
            row.needs_review = False
            approved += 1

    await db.commit()
    print(f"Approved/updated {approved} destination(s).")
    return approved
