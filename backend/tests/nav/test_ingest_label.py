"""Phase 2 tests: crawl ingestion dedupe, verified_count merge, PII rejection, and labelling."""
from __future__ import annotations

import json
from typing import cast
from unittest.mock import AsyncMock, patch

import pytest
from sqlalchemy import func, select

from app.agent.nodes.respond import MAX_SPEECH_WORDS, has_jargon
from app.db.database import get_session_factory, init_db
from app.db.models import NavDestinationRow, NavEdgeRow, NavElementRow, NavScreenRow
from app.nav.ingest import PiiViolationError, detect_pii_reason, ingest_crawl_records
from app.nav.labeller import label_crawled_screens


def _sample_trace() -> list[dict[str, object]]:
    app = {
        "package": "com.android.settings",
        "display_name": "Settings",
        "version_range": "*",
        "oem": "aosp",
        "system_lang": "en",
    }
    el_display = {
        "resource_id": "android:id/title",
        "text": {"en": "Display", "ta": None, "hi": None},
        "content_desc": None,
        "class_name": "android.widget.LinearLayout",
        "region_hint": "upper_half",
        "index_among_siblings": 7,
        "control_kind": "clickable",
        "is_terminal": False,
        "structural_only": False,
    }
    el_font = {
        "resource_id": "android:id/title",
        "text": {"en": "Font size", "ta": None, "hi": None},
        "content_desc": None,
        "class_name": "android.widget.SeekBar",
        "region_hint": "upper_half",
        "index_among_siblings": 0,
        "control_kind": "seek_bar",
        "is_terminal": True,
        "structural_only": False,
    }
    return [
        {"type": "app", "data": app},
        {
            "type": "screen",
            "data": {
                "signature": "sig_settings_root",
                "app": app,
                "window_class": "com.android.settings.Settings",
                "is_sensitive": False,
                "source": "crawl",
                "elements": [el_display],
            },
        },
        {
            "type": "screen",
            "data": {
                "signature": "sig_settings_display",
                "app": app,
                "window_class": "com.android.settings.DisplaySettings",
                "is_sensitive": False,
                "source": "crawl",
                "elements": [el_font],
            },
        },
        {
            "type": "edge",
            "data": {
                "app": app,
                "from_signature": "sig_settings_root",
                "to_signature": "sig_settings_display",
                "target": el_display,
                "action": "click",
                "source": "crawl",
                "verified_count": 1,
                "fail_count": 0,
                "status": "active",
            },
        },
    ]


@pytest.mark.asyncio
async def test_ingest_crawl_dedupes_screens_and_increments_verified_count() -> None:
    await init_db()
    records = _sample_trace()

    async with get_session_factory()() as db:
        s1 = await ingest_crawl_records(db, records)
        assert s1.screens >= 2
        assert s1.verified_increments == 0

        screen_count_1 = int(
            await db.scalar(
                select(func.count())
                .select_from(NavScreenRow)
                .where(NavScreenRow.signature.in_(["sig_settings_root", "sig_settings_display"]))
            )
            or 0
        )

        # Second ingestion of trace must dedupe screens and increment edge verified_count
        s2 = await ingest_crawl_records(db, records)
        assert s2.verified_increments == 1

        screen_count_2 = int(
            await db.scalar(
                select(func.count())
                .select_from(NavScreenRow)
                .where(NavScreenRow.signature.in_(["sig_settings_root", "sig_settings_display"]))
            )
            or 0
        )
        assert screen_count_2 == screen_count_1

        edge = (
            await db.execute(
                select(NavEdgeRow).where(
                    NavEdgeRow.from_signature == "sig_settings_root",
                    NavEdgeRow.to_signature == "sig_settings_display",
                )
            )
        ).scalar_one()
        assert edge.verified_count >= 2
        assert edge.source == "crawl"


@pytest.mark.asyncio
async def test_server_side_pii_guard_rejects_names_phones_and_messages() -> None:
    assert detect_pii_reason("+91 98765 43210") == "phone"
    assert detect_pii_reason("9876543210") == "phone"
    assert detect_pii_reason("Anitha Sharma") == "person_name"
    assert detect_pii_reason("Dr. Ramesh") == "person_name"
    assert detect_pii_reason("Hey call me back at 5:30 PM tonight") == "message_content"
    assert detect_pii_reason("user@example.com") == "email"

    # Real Android UI labels pass cleanly
    assert detect_pii_reason("Display size and text") is None
    assert detect_pii_reason("Connected devices") is None
    assert detect_pii_reason("Conversation tones") is None

    await init_db()
    app = {
        "package": "com.whatsapp",
        "display_name": "WhatsApp",
        "version_range": "*",
        "oem": "aosp",
        "system_lang": "en",
    }
    bad_records = [
        {"type": "app", "data": app},
        {
            "type": "screen",
            "data": {
                "signature": "sig_pii_screen",
                "app": app,
                "is_sensitive": False,
                "source": "crawl",
                "elements": [
                    {
                        "text": {"en": "Anitha Sharma", "ta": None, "hi": None},
                        "class_name": "android.widget.TextView",
                        "structural_only": False,
                    },
                    {
                        "text": {"en": "Call 9876543210 now", "ta": None, "hi": None},
                        "class_name": "android.widget.TextView",
                        "structural_only": False,
                    },
                ],
            },
        },
    ]

    async with get_session_factory()() as db:
        with pytest.raises(PiiViolationError):
            await ingest_crawl_records(db, bad_records, strict_pii=True)

        summary = await ingest_crawl_records(db, bad_records, strict_pii=False)
        assert summary.rejected_pii == 2
        stored = list(
            (
                await db.execute(
                    select(NavElementRow).where(NavElementRow.signature == "sig_pii_screen")
                )
            )
            .scalars()
            .all()
        )
        assert stored == []


@pytest.mark.asyncio
async def test_label_screens_generates_short_linted_descriptions_with_needs_review() -> None:
    await init_db()
    async with get_session_factory()() as db:
        await ingest_crawl_records(db, _sample_trace())

        mock_gemini = {
            "breadcrumb": "Settings > Display",
            "destinations": [
                {
                    "id": "settings.aosp.display.font_size",
                    "target_control_label": "Font size",
                    "descriptions": {
                        "en": [
                            "make text bigger on phone",
                            "increase reading size",
                            "navigate to the dialog box to toggle very large text size right now",
                        ],
                        "ta": [
                            "போன் எழுத்தை பெரிதாக்கு",
                            "எழுத்து அளவு பெரிதாக வேண்டும்",
                            "படிக்க எழுத்தை பெரிதாக்கு",
                        ],
                        "hi": [
                            "फ़ोन पर अक्षर बड़े करें",
                            "लिखावट बड़ी करनी है",
                            "अक्षर बड़े दिखाएँ",
                        ],
                    },
                }
            ],
        }
        with (
            patch(
                "app.nav.labeller.call_gemini_structured",
                new=AsyncMock(return_value=mock_gemini),
            ),
            patch(
                "app.nav.labeller.embed_text",
                new=AsyncMock(return_value=[0.5, 0.5, 0.0, 0.0]),
            ),
        ):
            res = await label_crawled_screens(
                db,
                app_package="com.android.settings",
                compute_embeddings=True,
                use_gemini=True,
            )
            assert res.destinations_saved >= 1

        dest = (
            await db.execute(
                select(NavDestinationRow).where(
                    NavDestinationRow.id == "settings.aosp.display.font_size"
                )
            )
        ).scalar_one()
        assert dest.needs_review is True
        assert dest.source == "crawl"
        assert dest.breadcrumb == "Settings > Display"
        assert dest.target_control_json is not None
        assert json.loads(dest.target_control_json)["text"]["en"] == "Font size"
        descs = cast(dict[str, list[str]], json.loads(dest.descriptions_json))
        for lang in ("en", "ta", "hi"):
            for phrase in descs[lang]:
                assert len(phrase.split()) <= MAX_SPEECH_WORDS
                assert not has_jargon(phrase)
