"""KB Phase 2 tests: OEM & locale awareness, locale_independent fallback, session metadata."""
from __future__ import annotations

import json

import pytest
from fastapi.testclient import TestClient

import app.db.database as db_mod
from app.agent.schemas import (
    NavAction,
    NavApp,
    NavDescriptions,
    NavDestination,
    NavEdge,
    NavEdgeStatus,
    NavElement,
    NavScreen,
    NavSource,
)
from app.core.config import get_settings
from app.db.database import init_db
from app.main import create_app
from app.nav.importer import (
    upsert_nav_app,
    upsert_nav_destination,
    upsert_nav_edge,
    upsert_nav_screen,
)
from app.nav.planner import infer_oem_from_device_model, plan_from_nav_kb
from app.nav.search import canonical_oem_candidates, normalize_ui_locale


def test_oem_and_locale_normalization() -> None:
    assert infer_oem_from_device_model("OPPO CPH2585") == "oppo_realme"
    assert infer_oem_from_device_model("realme RMX3890") == "oppo_realme"
    assert infer_oem_from_device_model("vivo V2310") == "vivo"
    assert infer_oem_from_device_model("Pixel 8") == "aosp"
    assert infer_oem_from_device_model("SM-S918B") == "samsung"

    assert normalize_ui_locale("ta-IN") == "ta"
    assert normalize_ui_locale("hi_IN") == "hi"
    assert normalize_ui_locale("en-US") == "en"

    assert canonical_oem_candidates("pixel") == ["pixel", "aosp", "generic"]
    assert canonical_oem_candidates("oppo") == ["oppo_realme", "generic"]


@pytest.mark.asyncio
async def test_kb_oem_locale_and_locale_independent_fallback(tmp_path) -> None:
    old_url = get_settings().database_url
    get_settings().database_url = f"sqlite+aiosqlite:///{tmp_path / 'kb_p2.db'}"
    db_mod._engine = None
    db_mod._session_factory = None
    try:
        await init_db(drop_first=True)
        factory = db_mod.get_session_factory()
        async with factory() as db:
            # Samsung English Settings path where edge has resource_id & is locale_independent=False
            sam_app = NavApp(
                package="com.android.settings",
                display_name="Settings",
                oem="samsung",
                system_lang="en",
            )
            sam_row = await upsert_nav_app(db, sam_app)
            await upsert_nav_screen(
                db,
                sam_row,
                NavScreen(
                    signature="sam_root",
                    app=sam_app,
                    breadcrumb="Settings",
                    source=NavSource.human,
                ),
            )
            await upsert_nav_screen(
                db,
                sam_row,
                NavScreen(
                    signature="sam_disp",
                    app=sam_app,
                    breadcrumb="Settings > Display",
                    source=NavSource.human,
                ),
            )
            await upsert_nav_edge(
                db,
                sam_row,
                NavEdge(
                    app=sam_app,
                    from_signature="sam_root",
                    to_signature="sam_disp",
                    target=NavElement(
                        resource_id="com.android.settings:id/display_row",
                        text={"en": "Display"},
                    ),
                    action=NavAction.click,
                    source=NavSource.human,
                    status=NavEdgeStatus.active,
                    locale_independent=False,
                ),
                None,
            )
            await upsert_nav_destination(
                db,
                sam_row,
                NavDestination(
                    id="settings.samsung.en.display",
                    app=sam_app,
                    screen_signature="sam_disp",
                    target_control=NavElement(
                        resource_id="com.android.settings:id/font_size",
                        text={"en": "Font size and style"},
                    ),
                    breadcrumb="Settings > Display > Font size",
                    descriptions=NavDescriptions(
                        en=["Samsung display font size", "font size"],
                        ta=["எழுத்து அளவு"],
                    ),
                    source=NavSource.human,
                    needs_review=False,
                ),
            )

            # Vivo English path whose edges ARE locale_independent=True
            vivo_app = NavApp(
                package="com.whatsapp",
                display_name="WhatsApp",
                oem="vivo",
                system_lang="en",
            )
            vivo_row = await upsert_nav_app(db, vivo_app)
            await upsert_nav_screen(
                db,
                vivo_row,
                NavScreen(
                    signature="wa_home",
                    app=vivo_app,
                    breadcrumb="WhatsApp",
                    source=NavSource.human,
                ),
            )
            await upsert_nav_screen(
                db,
                vivo_row,
                NavScreen(
                    signature="wa_settings",
                    app=vivo_app,
                    breadcrumb="WhatsApp > Settings",
                    source=NavSource.human,
                ),
            )
            await upsert_nav_edge(
                db,
                vivo_row,
                NavEdge(
                    app=vivo_app,
                    from_signature="wa_home",
                    to_signature="wa_settings",
                    target=NavElement(
                        resource_id="com.whatsapp:id/menuitem_overflow",
                        text={"en": "More options"},
                    ),
                    action=NavAction.click,
                    source=NavSource.human,
                    status=NavEdgeStatus.active,
                    locale_independent=True,
                ),
                None,
            )
            await upsert_nav_destination(
                db,
                vivo_row,
                NavDestination(
                    id="wa.vivo.en.settings",
                    app=vivo_app,
                    screen_signature="wa_settings",
                    target_control=NavElement(
                        resource_id="com.whatsapp:id/chats_row",
                        text={"en": "Chats"},
                    ),
                    breadcrumb="WhatsApp > Settings > Chats",
                    descriptions=NavDescriptions(
                        en=["Open WhatsApp Chats"],
                        ta=["WhatsApp அரட்டை"],
                    ),
                    source=NavSource.human,
                    needs_review=False,
                ),
            )
            await db.commit()

            # 1. Exact OEM + locale matches
            hit = await plan_from_nav_kb(
                db,
                query="font size",
                app_package="com.android.settings",
                oem="samsung",
                system_lang="en-IN",
                language="en",
            )
            assert hit is not None
            assert hit[1].id == "settings.samsung.en.display"

            # 2. Tamil UI phone must NOT reuse English Samsung route if locale_independent=False
            blocked = await plan_from_nav_kb(
                db,
                query="எழுத்து அளவு",
                app_package="com.android.settings",
                oem="samsung",
                system_lang="ta-IN",
                language="ta",
            )
            assert blocked is None

            # 3. Tamil UI phone CAN reuse Vivo route because its edges are locale_independent=True
            allowed = await plan_from_nav_kb(
                db,
                query="WhatsApp அரட்டை",
                app_package="com.whatsapp",
                oem="vivo",
                system_lang="ta-IN",
                language="ta",
            )
            assert allowed is not None
            assert allowed[1].id == "wa.vivo.en.settings"

        # 4. End-to-end session creation carries oem_family / ui_locale / version_code
        with TestClient(create_app()) as client:
            reg = client.post(
                "/v1/devices/register",
                json={
                    "app_version": "0.1.0",
                    "android_sdk": 34,
                    "device_model": "vivo V2310",
                    "oem_family": "vivo",
                    "os_skin": "originos",
                    "os_build": "OriginOS 6.0",
                    "locale": "ta",
                },
            )
            assert reg.status_code == 201
            token = reg.json()["device_token"]
            sess = client.post(
                "/v1/sessions",
                headers={"Authorization": f"Bearer {token}"},
                json={
                    "entry_point": "chat_msg",
                    "ui_locale": "ta-IN",
                    "oem_family": "vivo",
                    "os_skin": "originos",
                    "os_build": "OriginOS 6.0",
                },
            )
            assert sess.status_code == 201
            sid = sess.json()["session_id"]

            from app.agent.session_store import get_session_store

            saved_state = await get_session_store().get(sid)
            assert saved_state is not None
            assert saved_state.oem == "vivo"
            assert saved_state.ui_locale == "ta-IN"
            assert saved_state.os_skin == "originos"
            assert saved_state.os_build == "OriginOS 6.0"
            assert json.loads(saved_state.model_dump_json())["ui_locale"] == "ta-IN"
    finally:
        if db_mod._engine is not None:
            await db_mod._engine.dispose()
        db_mod._engine = None
        db_mod._session_factory = None
        get_settings().database_url = old_url
