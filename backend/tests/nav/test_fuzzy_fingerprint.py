"""Phase 9 tests: fuzzy screen fingerprints, OEM/version fallback, and verify matching."""
from __future__ import annotations

import pytest

from app.agent.nodes.verify import matches_expected_screen
from app.agent.schemas import Element, NavApp, NavScreen, NavSource, ScreenSnapshot
from app.db.database import init_db
from app.db.models import NavAppRow
from app.nav.fingerprint import compute_fuzzy_fingerprint, jaccard_similarity
from app.nav.graph import AppNavGraph, resolve_nav_app


def _el(eid: str, role: str, text: str, view_id: str) -> dict:
    return {
        "id": eid,
        "role": role,
        "text": text,
        "desc": text,
        "view_id": view_id,
        "region": "middle_center",
        "clickable": True,
        "scrollable": False,
        "visible": True,
        "bounds_norm": [0.1, 0.2, 0.9, 0.3],
    }


def test_fuzzy_fingerprint_matches_renamed_text_and_extra_banner_but_rejects_unrelated() -> None:
    base_elements = [
        _el(f"e{i}", "button", f"Item {i}", f"com.whatsapp:id/row_{i}")
        for i in range(8)
    ]
    base_fp = compute_fuzzy_fingerprint(base_elements)

    # 1. Renamed view text -> identical structural fingerprint (Jaccard == 1.0)
    renamed_elements = [
        _el(f"e{i}", "button", f"Renamed Label {i}", f"com.whatsapp:id/row_{i}")
        for i in range(8)
    ]
    renamed_fp = compute_fuzzy_fingerprint(renamed_elements)
    assert jaccard_similarity(base_fp, renamed_fp) == 1.0

    # 2. Extra banner added -> 8/9 = 0.888... >= 0.8
    banner_elements = [*base_elements, _el("eb", "text", "Promo banner", "com.whatsapp:id/promo")]
    banner_fp = compute_fuzzy_fingerprint(banner_elements)
    sim = jaccard_similarity(base_fp, banner_fp)
    assert sim >= 0.8

    # 3. Unrelated screen -> < 0.8
    unrelated_elements = [
        _el(f"u{i}", "switch", f"Toggle {i}", f"com.android.settings:id/switch_{i}")
        for i in range(6)
    ]
    unrelated_fp = compute_fuzzy_fingerprint(unrelated_elements)
    assert jaccard_similarity(base_fp, unrelated_fp) < 0.8


def test_app_nav_graph_match_screen_and_verify_matches_expected_screen() -> None:
    app = NavApp(package="com.whatsapp", display_name="WhatsApp", version_range="*", oem="generic")
    base_elements = [
        _el(f"e{i}", "button", f"Row {i}", f"com.whatsapp:id/row_{i}")
        for i in range(8)
    ]
    stored_fp = compute_fuzzy_fingerprint(base_elements)
    graph = AppNavGraph(
        app=app,
        app_id=1,
        screens={
            "sig_home": NavScreen(
                signature="sig_home",
                app=app,
                source=NavSource("crawl"),
                elements=[],
            )
        },
        edges_by_from={},
        destinations={},
        screen_fuzzy_fps={"sig_home": stored_fp},
    )

    # Extra banner with different exact signature matches sig_home via fuzzy fingerprint
    banner_elements = [*base_elements, _el("e9", "text", "Banner", "com.whatsapp:id/banner")]
    assert graph.match_screen("sig_changed", banner_elements, threshold=0.8) == "sig_home"

    # Unrelated screen does not match
    unrelated = [_el("u1", "text", "Other", "com.other:id/x")]
    assert graph.match_screen("sig_other", unrelated, threshold=0.8) is None

    # verify.matches_expected_screen
    snap = ScreenSnapshot(
        snapshot_id="s1",
        package="com.whatsapp",
        screen_signature="sig_changed",
        elements=[Element.model_validate(e) for e in banner_elements],
    )
    assert matches_expected_screen(snap, "sig_home", stored_fp, threshold=0.8) is True
    assert matches_expected_screen(snap, "sig_home", None, threshold=0.8) is False


@pytest.mark.asyncio
async def test_resolve_nav_app_falls_back_to_generic_oem_and_wildcard_version(tmp_path) -> None:
    import app.db.database as db_mod
    from app.core.config import get_settings

    old_url = get_settings().database_url
    db_url = f"sqlite+aiosqlite:///{tmp_path / 'p9.db'}"
    get_settings().database_url = db_url
    db_mod._engine = None
    db_mod._session_factory = None
    try:
        await init_db(drop_first=True)
        factory = db_mod.get_session_factory()
        async with factory() as session:
            session.add(
                NavAppRow(
                    package="com.whatsapp",
                    display_name="WhatsApp",
                    version_range="*",
                    oem="generic",
                    system_lang="en",
                )
            )
            await session.commit()

            # Specific OEM "xiaomi" not present -> falls back to generic/*
            resolved = await resolve_nav_app(
                session, "com.whatsapp", version_range="2.25.1", oem="xiaomi", system_lang="en"
            )
            assert resolved is not None
            assert resolved.oem == "generic"
            assert resolved.version_range == "*"
    finally:
        if db_mod._engine is not None:
            await db_mod._engine.dispose()
        db_mod._engine = None
        db_mod._session_factory = None
        get_settings().database_url = old_url
