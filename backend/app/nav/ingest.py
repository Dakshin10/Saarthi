"""Crawl trace ingestion with screen dedupe, edge merge, and server-side PII guard (Phase 2)."""
from __future__ import annotations

import json
import re
from dataclasses import dataclass
from pathlib import Path
from typing import Any

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.agent.schemas import (
    NavApp,
    NavEdge,
    NavEdgeStatus,
    NavElement,
    NavScreen,
    NavSource,
)
from app.db.models import NavEdgeRow
from app.nav.importer import (
    selector_key,
    upsert_nav_app,
    upsert_nav_edge,
    upsert_nav_element,
    upsert_nav_screen,
)

# Common Android Settings / WhatsApp / UI vocabulary excluded from person-name rejection
_UI_VOCABULARY: frozenset[str] = frozenset({
    "about", "accessibility", "account", "accounts", "adaptive", "add", "advanced",
    "ai", "airplane", "alerts", "all", "allow", "always", "and", "android", "app",
    "appearance", "apps", "audio", "auto", "automatic", "avatar", "back", "background",
    "backup", "battery", "bold", "brightness", "bubbles", "calls", "camera", "cancel",
    "caption", "captions", "cellular", "center", "change", "chat", "chats", "choose",
    "clear", "color", "community", "communities", "connected", "connections", "contacts",
    "contrast", "control", "controls", "conversation", "conversations", "dark", "data",
    "date", "default", "defaults", "delete", "device", "devices", "display", "do",
    "download", "downloads", "edit", "emergency", "enable", "enabled", "end", "english",
    "enter", "feedback", "font", "fonts", "for", "general", "gestures", "google",
    "group", "groups", "help", "high", "history", "home", "hotspot", "id", "in",
    "info", "internet", "issues", "keyboard", "language", "languages", "large",
    "largest", "light", "linked", "lists", "location", "lock", "manage", "media",
    "medium", "menu", "menus", "message", "messages", "mobile", "mode", "modes",
    "more", "network", "networks", "new", "night", "no", "none", "notification",
    "notifications", "of", "off", "ok", "on", "open", "options", "other", "page",
    "passwords", "payment", "payments", "permission", "permissions", "personal",
    "phone", "photos", "pin", "play", "popups", "popup", "power", "preferences",
    "priority", "privacy", "profile", "quick", "reaction", "reactions", "read",
    "receipts", "recent", "record", "red", "refresh", "reset", "ringtone", "roaming",
    "rotation", "safety", "save", "saved", "screen", "screens", "search", "security",
    "select", "services", "setting", "settings", "show", "sim", "size", "small",
    "smallest", "sms", "sound", "sounds", "standard", "starred", "status", "step",
    "stop", "storage", "style", "support", "sync", "system", "text", "theme",
    "three", "time", "timeout", "tone", "tones", "tools", "top", "touch", "two",
    "ui", "updates", "usage", "use", "users", "verification", "vibrate", "vibration",
    "video", "visibility", "voice", "volume", "wallpaper", "wallpapers", "wifi",
    "wi", "fi", "whatsapp", "wireless", "your",
})

_PHONE_RE = re.compile(
    r"(?:\+?\d{1,3}[\s.-]?)?(?:\d{10}|\d{3}[\s.-]\d{3}[\s.-]\d{4}|\d{5}[\s.-]\d{5})"
)
_EMAIL_RE = re.compile(r"[a-zA-Z0-9._%+\-]+@[a-zA-Z0-9.\-]+\.[a-zA-Z]{2,}")
_UPI_RE = re.compile(r"[a-zA-Z0-9.\-_]{2,256}@[a-zA-Z]{2,64}(?!\.)")
_CARD_RE = re.compile(r"\b\d{4}[- ]?\d{4}[- ]?\d{4}[- ]?\d{4}\b")
_IFSC_RE = re.compile(r"\b[A-Z]{4}0[A-Z0-9]{6}\b")
_AADHAAR_RE = re.compile(r"\b\d{4}[- ]?\d{4}[- ]?\d{4}\b")
_TITLE_HONORIFIC_RE = re.compile(r"\b(?:Mr|Mrs|Ms|Dr|Shri|Smt)\.?\s+[A-Z][a-z]{2,}\b")
_TWO_TITLE_WORDS_RE = re.compile(r"^\s*([A-Z][a-z]{2,18})(?:\s+([A-Z][a-z]{2,18})){1,2}\s*$")
_CHAT_MESSAGE_RE = re.compile(
    r"(?:\b(?:hey|hello|hi|bro|sis|mom|dad|dear|please call|call me|see you|running late|"
    r"sent the|where are you|good morning|good night|waiting for|text me|on my way)\b|"
    r"\b\d{1,2}:\d{2}\s?(?:am|pm)\b)",
    re.IGNORECASE,
)


class PiiViolationError(ValueError):
    """Raised when strict server-side PII guard rejects crawl trace text."""


@dataclass
class IngestSummary:
    apps: int = 0
    screens: int = 0
    elements: int = 0
    edges: int = 0
    verified_increments: int = 0
    rejected_pii: int = 0


def detect_pii_reason(text: str | None) -> str | None:
    """
    Server-side second PII guard rejecting:
    - phone numbers, emails, UPI IDs, cards, IFSC, Aadhaar
    - conversational message content
    - likely person names (honorifics or Title Case name pairs outside UI vocabulary)
    Returns a reason string if rejected, else None.
    """
    if not text or not text.strip():
        return None
    s = text.strip()

    if _PHONE_RE.search(s):
        return "phone"
    if _EMAIL_RE.search(s):
        return "email"
    if _UPI_RE.search(s):
        return "upi"
    if _CARD_RE.search(s):
        return "card"
    if _IFSC_RE.search(s):
        return "ifsc"
    if _AADHAAR_RE.search(s):
        return "aadhaar"
    if _CHAT_MESSAGE_RE.search(s) or len(s) > 72:
        return "message_content"
    if _TITLE_HONORIFIC_RE.search(s):
        return "person_name"

    m = _TWO_TITLE_WORDS_RE.match(s)
    if m:
        tokens = [t.lower() for t in s.split()]
        if all(t not in _UI_VOCABULARY for t in tokens):
            return "person_name"

    return None


def check_element_pii(el: NavElement) -> str | None:
    if el.structural_only:
        return None
    fields = [el.text.en, el.text.ta, el.text.hi, el.content_desc]
    for s in el.selectors:
        if s.kind.value in ("text", "content_desc") and s.value:
            fields.append(s.value)
    for raw in fields:
        reason = detect_pii_reason(raw)
        if reason is not None:
            return reason
    return None


async def ingest_crawl_records(
    db: AsyncSession,
    records: list[dict[str, Any]],
    *,
    strict_pii: bool = False,
) -> IngestSummary:
    """
    Ingest parsed JSONL trace records into nav_apps, nav_screens, nav_elements, nav_edges
    with source='crawl', signature deduplication, verified_count increments, and PII filtering.
    """
    summary = IngestSummary()
    app_model: NavApp | None = None
    app_row = None

    for rec in records:
        rtype = rec.get("type")
        data = rec.get("data", {})
        if rtype == "app":
            app_model = NavApp.model_validate(data)
            app_row = await upsert_nav_app(db, app_model)
            summary.apps += 1
        elif rtype == "screen":
            screen = NavScreen.model_validate(data)
            if app_row is None:
                app_row = await upsert_nav_app(db, screen.app)
                app_model = screen.app
            existing_screen = await upsert_nav_screen(db, app_row, screen)
            summary.screens += 1

            for el in screen.elements:
                reason = check_element_pii(el)
                if reason is not None:
                    summary.rejected_pii += 1
                    if strict_pii:
                        raise PiiViolationError(f"Rejected element due to {reason}")
                    continue
                await upsert_nav_element(db, app_row, existing_screen, el)
                summary.elements += 1

        elif rtype == "edge":
            edge = NavEdge.model_validate(data)
            if app_row is None:
                app_row = await upsert_nav_app(db, edge.app)
                app_model = edge.app

            reason = check_element_pii(edge.target)
            if reason is not None:
                summary.rejected_pii += 1
                if strict_pii:
                    raise PiiViolationError(f"Rejected edge target due to {reason}")
                continue

            # Ensure endpoint screen stubs exist if edge came before/after screen record
            from_scr = await upsert_nav_screen(
                db,
                app_row,
                NavScreen(
                    signature=edge.from_signature,
                    app=edge.app,
                    source=NavSource.crawl,
                ),
            )
            await upsert_nav_screen(
                db,
                app_row,
                NavScreen(
                    signature=edge.to_signature,
                    app=edge.app,
                    source=NavSource.crawl,
                ),
            )
            el_row = await upsert_nav_element(db, app_row, from_scr, edge.target)
            prior_count = 0
            key = selector_key(edge.target)
            existing = (
                await db.execute(
                    select(NavEdgeRow).where(
                        NavEdgeRow.app_id == app_row.id,
                        NavEdgeRow.from_signature == edge.from_signature,
                        NavEdgeRow.to_signature == edge.to_signature,
                        NavEdgeRow.selector_key == key,
                        NavEdgeRow.action == edge.action.value,
                    )
                )
            ).scalar_one_or_none()
            if existing is not None:
                prior_count = existing.verified_count

            crawled_edge = edge.model_copy(
                update={
                    "source": NavSource.crawl,
                    "status": NavEdgeStatus.active,
                }
            )
            # Only call increment_verified on subsequent ingestions (edge already exists).
            # First insert sets verified_count = 1 without counting as a "re-verification".
            is_re_ingestion = existing is not None
            row = await upsert_nav_edge(
                db, app_row, crawled_edge, el_row.id, increment_verified=is_re_ingestion
            )
            summary.edges += 1
            if is_re_ingestion and row.verified_count > prior_count:
                summary.verified_increments += 1

    await db.commit()
    return summary


async def ingest_jsonl_file(
    db: AsyncSession,
    path: Path,
    *,
    strict_pii: bool = False,
) -> IngestSummary:
    records = [
        json.loads(line)
        for line in path.read_text(encoding="utf-8").splitlines()
        if line.strip()
    ]
    return await ingest_crawl_records(db, records, strict_pii=strict_pii)
