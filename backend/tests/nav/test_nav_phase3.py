"""Phase 3 tests: Navigation KB LangGraph wiring, OEM fallback, replanning, and e2e flow."""
from __future__ import annotations

import re
from collections.abc import AsyncGenerator
from typing import Any
from unittest.mock import AsyncMock, patch

import pytest
from httpx import ASGITransport, AsyncClient

import app.core.config as app_config
from app.agent.nodes.plan import plan_node
from app.agent.nodes.respond import MAX_SPEECH_WORDS, has_jargon
from app.agent.schemas import (
    NavApp,
    NavDescriptions,
    NavDestination,
    NavElement,
    NavRegionHint,
    NavSource,
    Preferences,
)
from app.agent.state import SessionState
from app.db.database import get_session_factory, init_db
from app.main import app
from app.nav.importer import import_all_recipes, upsert_nav_app, upsert_nav_destination
from app.nav.ingest import ingest_crawl_records
from app.nav.planner import infer_oem_from_device_model, plan_from_nav_kb


@pytest.fixture(autouse=True)
async def _reset_kb_after_test() -> AsyncGenerator[None, None]:
    yield
    await init_db(drop_first=True)


def _aosp_settings_trace() -> tuple[list[dict[str, Any]], NavDestination]:
    nav_app = NavApp(
        package="com.android.settings",
        display_name="Settings",
        version_range="*",
        oem="aosp",
        system_lang="en",
    )
    app_dict = nav_app.model_dump(mode="json")
    el_display_touch = {
        "resource_id": "android:id/title",
        "text": {"en": "Display & touch", "ta": "திரை மற்றும் தொடுதல்", "hi": "डिस्प्ले और टच"},
        "content_desc": None,
        "class_name": "android.widget.LinearLayout",
        "region_hint": "upper_half",
        "index_among_siblings": 5,
        "control_kind": "clickable",
        "is_terminal": False,
        "structural_only": False,
    }
    el_display_size_text = {
        "resource_id": "android:id/title",
        "text": {
            "en": "Display size & text",
            "ta": "திரை மற்றும் எழுத்து அளவு",
            "hi": "डिस्प्ले आकार और टेक्स्ट",
        },
        "content_desc": None,
        "class_name": "android.widget.LinearLayout",
        "region_hint": "upper_half",
        "index_among_siblings": 2,
        "control_kind": "clickable",
        "is_terminal": False,
        "structural_only": False,
    }
    el_font_size = NavElement(
        resource_id="com.android.settings:id/font_size_seekbar",
        text={"en": "Font size", "ta": "எழுத்து அளவு", "hi": "फ़ॉन्ट आकार"},
        class_name="android.widget.SeekBar",
        region_hint=NavRegionHint.upper_half,
        index_among_siblings=0,
        control_kind="seek_bar",
        is_terminal=True,
    )
    records: list[dict[str, Any]] = [
        {"type": "app", "data": app_dict},
        {
            "type": "screen",
            "data": {
                "signature": "sig_aosp_root",
                "app": app_dict,
                "window_class": "com.android.settings.Settings",
                "is_sensitive": False,
                "source": "crawl",
                "elements": [el_display_touch],
            },
        },
        {
            "type": "screen",
            "data": {
                "signature": "sig_aosp_display",
                "app": app_dict,
                "window_class": "com.android.settings.DisplaySettings",
                "is_sensitive": False,
                "source": "crawl",
                "elements": [el_display_size_text],
            },
        },
        {
            "type": "screen",
            "data": {
                "signature": "sig_settings_display_size",
                "app": app_dict,
                "window_class": "com.android.settings.TextReadingPreview",
                "is_sensitive": False,
                "source": "crawl",
                "elements": [el_font_size.model_dump(mode="json")],
            },
        },
        {
            "type": "edge",
            "data": {
                "app": app_dict,
                "from_signature": "sig_aosp_root",
                "to_signature": "sig_aosp_display",
                "target": el_display_touch,
                "action": "click",
                "source": "crawl",
                "verified_count": 4,
                "fail_count": 0,
                "status": "active",
                "step_caption": "Display & touch",
            },
        },
        {
            "type": "edge",
            "data": {
                "app": app_dict,
                "from_signature": "sig_aosp_display",
                "to_signature": "sig_settings_display_size",
                "target": el_display_size_text,
                "action": "click",
                "source": "crawl",
                "verified_count": 4,
                "fail_count": 0,
                "status": "active",
                "step_caption": "Display size & text",
            },
        },
    ]
    dest = NavDestination(
        id="settings.aosp.display.font_size",
        app=nav_app,
        screen_signature="sig_settings_display_size",
        target_control=el_font_size,
        breadcrumb="Settings > Display & touch > Display size & text > Font size",
        descriptions=NavDescriptions(
            en=["make text bigger", "increase phone text size", "display size and text"],
            ta=["திரை எழுத்து அளவை பெரிதாக்கு"],
            hi=["फ़ोन का टेक्स्ट बड़ा करें"],
        ),
        sensitive=False,
        source=NavSource.crawl,
        needs_review=False,
    )
    return records, dest


def _samsung_settings_trace() -> tuple[list[dict[str, Any]], NavDestination]:
    nav_app = NavApp(
        package="com.android.settings",
        display_name="Settings",
        version_range="*",
        oem="samsung",
        system_lang="en",
    )
    app_dict = nav_app.model_dump(mode="json")
    el_display = {
        "resource_id": "android:id/title",
        "text": {"en": "Display", "ta": None, "hi": None},
        "content_desc": None,
        "class_name": "android.widget.LinearLayout",
        "region_hint": "upper_half",
        "index_among_siblings": 4,
        "control_kind": "clickable",
        "is_terminal": False,
        "structural_only": False,
    }
    el_font_style = NavElement(
        resource_id="android:id/title",
        text={"en": "Font size and style", "ta": None, "hi": None},
        class_name="android.widget.TextView",
        region_hint=NavRegionHint.upper_half,
        index_among_siblings=3,
        control_kind="clickable",
        is_terminal=True,
    )
    records: list[dict[str, Any]] = [
        {"type": "app", "data": app_dict},
        {
            "type": "screen",
            "data": {
                "signature": "sig_samsung_root",
                "app": app_dict,
                "window_class": "com.android.settings.Settings",
                "is_sensitive": False,
                "source": "crawl",
                "elements": [el_display],
            },
        },
        {
            "type": "screen",
            "data": {
                "signature": "sig_samsung_display",
                "app": app_dict,
                "window_class": "com.android.settings.DisplaySettings",
                "is_sensitive": False,
                "source": "crawl",
                "elements": [el_font_style.model_dump(mode="json")],
            },
        },
        {
            "type": "edge",
            "data": {
                "app": app_dict,
                "from_signature": "sig_samsung_root",
                "to_signature": "sig_samsung_display",
                "target": el_display,
                "action": "click",
                "source": "crawl",
                "verified_count": 5,
                "fail_count": 0,
                "status": "active",
                "step_caption": "Display",
            },
        },
    ]
    dest = NavDestination(
        id="settings.samsung.display.font_style",
        app=nav_app,
        screen_signature="sig_samsung_display",
        target_control=el_font_style,
        breadcrumb="Settings > Display > Font size and style",
        descriptions=NavDescriptions(
            en=["make text bigger", "change font size and style"],
            ta=[],
            hi=[],
        ),
        sensitive=False,
        source=NavSource.crawl,
        needs_review=False,
    )
    return records, dest


@pytest.mark.asyncio
async def test_recipe_kb_font_notifications_wallpaper_multilingual() -> None:
    async with get_session_factory()() as db:
        summary = await import_all_recipes(db, compute_embeddings=False)
        assert summary.destinations >= 4

        with patch("app.nav.search.embed_text", new=AsyncMock(return_value=None)):
            # 1. WhatsApp font size in English
            en_res = await plan_from_nav_kb(
                db,
                query="increase font size in WhatsApp",
                app_package="com.whatsapp",
                language="en",
            )
            assert en_res is not None
            en_plan, en_dest = en_res
            assert en_dest.id == "wa.settings.chats.font_size"
            assert len(en_plan.steps) == 6
            assert en_plan.steps[0].assist is not None
            assert en_plan.steps[0].assist.package == "com.whatsapp"
            assert "Large" in en_plan.steps[-1].target_spec.labels
            for step in en_plan.steps:
                assert len(step.speech_text.split()) <= MAX_SPEECH_WORDS
                assert not has_jargon(step.speech_text)
                assert not re.search(r"[\u0B80-\u0BFF\u0900-\u097F]", step.speech_text)

            # 2. Tamil single-language output
            ta_res = await plan_from_nav_kb(
                db,
                query="எழுத்து பெரிதாக்கு",
                app_package="com.whatsapp",
                language="ta",
            )
            assert ta_res is not None
            ta_plan, ta_dest = ta_res
            assert ta_dest.id == "wa.settings.chats.font_size"
            for step in ta_plan.steps:
                assert len(step.speech_text.split()) <= MAX_SPEECH_WORDS
                assert not re.search(r"[\u0900-\u097F]", step.speech_text)
                assert re.search(r"[\u0B80-\u0BFF]", step.speech_text)

            # 3. Hindi single-language output
            hi_res = await plan_from_nav_kb(
                db,
                query="WhatsApp फ़ॉन्ट का आकार बढ़ाएँ",
                app_package="com.whatsapp",
                language="hi",
            )
            assert hi_res is not None
            hi_plan, hi_dest = hi_res
            assert hi_dest.id == "wa.settings.chats.font_size"
            for step in hi_plan.steps:
                assert len(step.speech_text.split()) <= MAX_SPEECH_WORDS
                assert not re.search(r"[\u0B80-\u0BFF]", step.speech_text)
                assert re.search(r"[\u0900-\u097F]", step.speech_text)

            # 4. WhatsApp notifications
            notif_res = await plan_from_nav_kb(
                db,
                query="turn off WhatsApp notifications",
                app_package="com.whatsapp",
                language="en",
            )
            assert notif_res is not None
            notif_plan, notif_dest = notif_res
            assert notif_dest.id == "wa.settings.notifications"
            assert len(notif_plan.steps) == 5
            assert "Conversation tones" in notif_plan.steps[-1].target_spec.labels

            # 5. WhatsApp wallpaper
            wall_res = await plan_from_nav_kb(
                db,
                query="change wallpaper in WhatsApp",
                app_package="com.whatsapp",
                language="en",
            )
            assert wall_res is not None
            wall_plan, wall_dest = wall_res
            assert wall_dest.id == "wa.settings.chats.wallpaper"
            assert len(wall_plan.steps) == 6
            assert "Wallpaper" in wall_plan.steps[4].target_spec.labels
            assert "Change" in wall_plan.steps[5].target_spec.labels


@pytest.mark.asyncio
async def test_crawled_aosp_settings_trace_and_open_app_prefix() -> None:
    records, dest = _aosp_settings_trace()
    async with get_session_factory()() as db:
        await ingest_crawl_records(db, records)
        app_row = await upsert_nav_app(db, dest.app)
        await upsert_nav_destination(db, app_row, dest)
        await db.commit()

        with patch("app.nav.search.embed_text", new=AsyncMock(return_value=None)):
            res = await plan_from_nav_kb(
                db,
                query="make text bigger",
                app_package="com.android.settings",
                current_package="com.google.android.apps.nexuslauncher",
                language="en",
                oem="aosp",
            )
        assert res is not None
        plan, matched_dest = res
        assert matched_dest.id == "settings.aosp.display.font_size"
        assert plan.steps[0].assist is not None
        assert plan.steps[0].assist.type == "OPEN_APP"
        assert plan.steps[0].assist.package == "com.android.settings"
        labels = [lbl for s in plan.steps[1:] for lbl in s.target_spec.labels]
        assert "Display & touch" in labels
        assert "Display size & text" in labels
        assert "Font size" in labels


@pytest.mark.asyncio
async def test_mid_screen_replanning_and_oem_fallback() -> None:
    aosp_records, aosp_dest = _aosp_settings_trace()
    samsung_records, samsung_dest = _samsung_settings_trace()

    async with get_session_factory()() as db:
        await import_all_recipes(db, compute_embeddings=False)
        await ingest_crawl_records(db, aosp_records)
        aosp_app = await upsert_nav_app(db, aosp_dest.app)
        await upsert_nav_destination(db, aosp_app, aosp_dest)

        await ingest_crawl_records(db, samsung_records)
        samsung_app = await upsert_nav_app(db, samsung_dest.app)
        await upsert_nav_destination(db, samsung_app, samsung_dest)
        await db.commit()

        with patch("app.nav.search.embed_text", new=AsyncMock(return_value=None)):
            # Mid-screen replanning inside AOSP Settings (already on Display size & text)
            mid_aosp = await plan_from_nav_kb(
                db,
                query="make text bigger",
                app_package="com.android.settings",
                from_signature="sig_settings_display_size",
                current_package="com.android.settings",
                language="en",
                oem=infer_oem_from_device_model("Pixel 8"),
            )
            assert mid_aosp is not None
            mid_aosp_plan, _ = mid_aosp
            assert len(mid_aosp_plan.steps) == 1
            assert mid_aosp_plan.steps[0].assist is None
            assert "Font size" in mid_aosp_plan.steps[0].target_spec.labels

            # Mid-screen replanning inside WhatsApp (already on Chats screen)
            mid_wa = await plan_from_nav_kb(
                db,
                query="WhatsApp font size",
                app_package="com.whatsapp",
                from_signature="recipe:com.whatsapp:chats",
                current_package="com.whatsapp",
                language="en",
            )
            assert mid_wa is not None
            mid_wa_plan, _ = mid_wa
            assert len(mid_wa_plan.steps) == 2
            assert "Font size" in mid_wa_plan.steps[0].target_spec.labels
            assert "Large" in mid_wa_plan.steps[1].target_spec.labels

            # OEM preference picks Samsung when device is Samsung
            samsung_res = await plan_from_nav_kb(
                db,
                query="make text bigger",
                app_package="com.android.settings",
                language="en",
                oem=infer_oem_from_device_model("SM-S918B"),
            )
            assert samsung_res is not None
            samsung_plan, s_dest = samsung_res
            assert s_dest.id == "settings.samsung.display.font_style"
            assert any(
                "Font size and style" in step.target_spec.labels
                for step in samsung_plan.steps
            )

            # OEM fallback from "samsung" to "generic" for WhatsApp
            wa_fallback = await plan_from_nav_kb(
                db,
                query="WhatsApp font size",
                app_package="com.whatsapp",
                language="en",
                oem="samsung",
            )
            assert wa_fallback is not None
            assert wa_fallback[1].id == "wa.settings.chats.font_size"


@pytest.mark.asyncio
async def test_plan_node_kb_fast_path_skips_gemini_and_preserves_h3_fallback() -> None:
    async with get_session_factory()() as db:
        await import_all_recipes(db, compute_embeddings=False)

    kb_state = SessionState(
        intent_class="task",
        app="WhatsApp",
        goal="turn off notifications",
        transcript="turn off WhatsApp notifications",
        prefs=Preferences(language="en", echo_enabled=False),
        oem="aosp",
    )
    with (
        patch("app.nav.search.embed_text", new=AsyncMock(return_value=None)),
        patch(
            "app.agent.nodes.plan.call_gemini_structured",
            new=AsyncMock(side_effect=AssertionError("Gemini must not be called on KB hit")),
        ),
    ):
        updates = await plan_node(kb_state)

    assert updates["gemini_calls"] == 0
    assert updates["nav_destination_id"] == "wa.settings.notifications"
    assert updates["plan"]["app_package"] == "com.whatsapp"
    assert len(updates["plan"]["steps"]) == 5

    # Unknown app/goal still falls back to Gemini & handles None timeout gracefully (H3)
    miss_state = SessionState(
        intent_class="task",
        app="MusicApp",
        goal="play classical radio",
        transcript="play music in Spotify",
        gemini_calls=1,
    )
    with (
        patch("app.nav.search.embed_text", new=AsyncMock(return_value=None)),
        patch("app.agent.nodes.plan.call_gemini_structured", new=AsyncMock(return_value=None)),
    ):
        fallback_updates = await plan_node(miss_state)

    assert fallback_updates["gemini_calls"] == 2
    assert fallback_updates["directive"]["type"] == "SPEAK"


@pytest.mark.asyncio
async def test_e2e_events_endpoint_wires_device_oem_and_ui_locale_into_nav_kb(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    monkeypatch.setenv("GEMINI_API_KEY", "test-nav-kb-key")
    monkeypatch.setattr(app_config, "_settings", None)

    aosp_records, aosp_dest = _aosp_settings_trace()
    async with get_session_factory()() as db:
        await import_all_recipes(db, compute_embeddings=False)
        await ingest_crawl_records(db, aosp_records)
        aosp_app = await upsert_nav_app(db, aosp_dest.app)
        await upsert_nav_destination(db, aosp_app, aosp_dest)
        await db.commit()

    intent_mock = AsyncMock(
        return_value={
            "intent_class": "task",
            "app": "Phone Settings",
            "goal": "make text bigger",
            "ambiguous_app": False,
            "chips": [],
        }
    )

    try:
        async with AsyncClient(
            transport=ASGITransport(app=app), base_url="http://testserver"
        ) as client:
            reg = await client.post(
                "/v1/devices/register",
                json={
                    "platform": "android",
                    "app_version": "0.1.0",
                    "device_model": "Pixel 8",
                },
            )
            assert reg.status_code == 201
            token = reg.json()["device_token"]

            sess = await client.post(
                "/v1/sessions",
                headers={"Authorization": f"Bearer {token}"},
                json={"entry_point": "chat_msg", "ui_locale": "en"},
            )
            assert sess.status_code == 201
            assert sess.json()["prefs"]["language"] == "en"
            session_id = sess.json()["session_id"]

            with (
                patch("app.nav.search.embed_text", new=AsyncMock(return_value=None)),
                patch("app.agent.nodes.intent.call_gemini_structured", new=intent_mock),
                patch(
                    "app.agent.nodes.plan.call_gemini_structured",
                    new=AsyncMock(side_effect=AssertionError("Plan Gemini must stay skipped")),
                ),
            ):
                ev = await client.post(
                    f"/v1/sessions/{session_id}/events",
                    headers={"Authorization": f"Bearer {token}"},
                    json={
                        "event_seq": 1,
                        "type": "UTTERANCE",
                        "utterance": {"text": "make phone text bigger"},
                    },
                )

            assert ev.status_code == 200
            payload = ev.json()
            assert payload["directive"]["type"] == "CONFIRM_INTENT"
            assert payload["directive"]["chips"] == ["Yes", "No"]
            assert payload["plan"]["app_package"] == "com.android.settings"
            step_labels = [
                lbl
                for step in payload["plan"]["steps"]
                for lbl in step["target_spec"]["labels"]
            ]
            assert "Display & touch" in step_labels
            assert "Display size & text" in step_labels
            assert "Font size" in step_labels
    finally:
        monkeypatch.setattr(app_config, "_settings", None)
