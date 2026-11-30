"""KB Phase 7 tests: version staleness, consented decay (<0.70 over last-20), weekly digest."""
from __future__ import annotations

import asyncio
import json

from sqlalchemy import select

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
from app.db.models import NavDestinationRow
from app.nav.freshness import (
    check_version_staleness,
    generate_weekly_freshness_digest,
    record_consented_field_outcome,
)
from app.nav.importer import (
    upsert_nav_app,
    upsert_nav_destination,
    upsert_nav_edge,
    upsert_nav_screen,
)
from app.nav.planner import plan_from_nav_kb
from app.nav.search import search_destinations


def test_freshness_staleness_consented_decay_and_digest(tmp_path) -> None:
    old_url = get_settings().database_url
    get_settings().database_url = f"sqlite+aiosqlite:///{tmp_path / 'kb_p7.db'}"
    db_mod._engine = None
    db_mod._session_factory = None
    try:
        asyncio.run(init_db(drop_first=True))
        factory = db_mod.get_session_factory()

        async def _run() -> None:
            async with factory() as db:
                app_spec = NavApp(
                    package="com.android.settings",
                    display_name="Settings",
                    oem="samsung",
                    system_lang="en",
                )
                app_row = await upsert_nav_app(db, app_spec)
                await upsert_nav_screen(
                    db,
                    app_row,
                    NavScreen(
                        signature="s_root",
                        app=app_spec,
                        breadcrumb="Settings",
                        source=NavSource.human,
                    ),
                )
                await upsert_nav_screen(
                    db,
                    app_row,
                    NavScreen(
                        signature="s_disp",
                        app=app_spec,
                        breadcrumb="Settings > Display",
                        source=NavSource.human,
                    ),
                )
                await upsert_nav_edge(
                    db,
                    app_row,
                    NavEdge(
                        app=app_spec,
                        from_signature="s_root",
                        to_signature="s_disp",
                        target=NavElement(
                            resource_id="com.android.settings:id/display",
                            text={"en": "Display"},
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
                    app_row,
                    NavDestination(
                        id="settings.samsung.font",
                        app=app_spec,
                        screen_signature="s_disp",
                        target_control=NavElement(
                            resource_id="com.android.settings:id/font",
                            text={"en": "Font size"},
                        ),
                        breadcrumb="Settings > Display > Font size",
                        descriptions=NavDescriptions(en=["Make font size larger"]),
                        source=NavSource.human,
                        needs_review=False,
                    ),
                )
                dest_row = (
                    await db.execute(
                        select(NavDestinationRow).where(
                            NavDestinationRow.id == "settings.samsung.font"
                        )
                    )
                ).scalar_one()
                dest_row.verified_app_version_code = 100
                dest_row.verified_os_build = "OneUI_6.1"
                await db.commit()

                # 1. Unseen app_version_code marks stale, yet still usable while selectors resolve
                marked = await check_version_staleness(
                    db,
                    package="com.android.settings",
                    oem="samsung",
                    observed_app_version_code=105,
                    observed_os_build="OneUI_6.1",
                )
                assert marked == ["settings.samsung.font"]
                assert dest_row.status == "stale"

                stale_hits = await search_destinations(
                    db,
                    "font size",
                    app_package="com.android.settings",
                    oem="samsung",
                    include_seed=False,
                )
                assert stale_hits and stale_hits[0].destination.id == "settings.samsung.font"
                plan_res = await plan_from_nav_kb(
                    db,
                    query="font size",
                    app_package="com.android.settings",
                    oem="samsung",
                )
                assert plan_res is not None

                # Reset to active for telemetry decay test
                dest_row.status = "active"
                dest_row.needs_review = False
                await db.commit()

                # 2. consent_trace=False writes ZERO outcomes (Invariant #6)
                for _ in range(10):
                    no_consent = await record_consented_field_outcome(
                        db,
                        destination_id="settings.samsung.font",
                        success=False,
                        consent_trace=False,
                    )
                    assert no_consent.recorded is False
                assert json.loads(dest_row.recent_outcomes_json) == []
                assert dest_row.needs_review is False

                # 3. 15/20 = 0.75 (>= 0.70) keeps active
                for _ in range(15):
                    await record_consented_field_outcome(
                        db,
                        destination_id="settings.samsung.font",
                        success=True,
                        consent_trace=True,
                    )
                for _ in range(5):
                    res_ok = await record_consented_field_outcome(
                        db,
                        destination_id="settings.samsung.font",
                        success=False,
                        consent_trace=True,
                    )
                assert res_ok.decayed is False
                assert dest_row.status == "active"

                # 4. Pushing below 0.70 over last-20 triggers needs_review=True + stale
                for _ in range(3):
                    res_decay = await record_consented_field_outcome(
                        db,
                        destination_id="settings.samsung.font",
                        success=False,
                        consent_trace=True,
                    )
                assert res_decay.sample_count == 20
                assert res_decay.decayed is True
                assert dest_row.needs_review is True
                assert dest_row.status == "stale"

                # 5. Rejected entries are never returned by search_destinations
                dest_row.status = "rejected"
                await db.flush()
                assert (
                    await search_destinations(
                        db, "font size", app_package="com.android.settings", oem="samsung"
                    )
                    == []
                )

                # 6. Weekly digest writes clean Markdown summary
                digest_path = tmp_path / "kb_coverage.md"
                digest = await generate_weekly_freshness_digest(db, output_path=digest_path)
                assert "## Weekly KB Freshness Digest" in digest
                assert "| `samsung` |" in digest
                assert digest_path.exists()

        asyncio.run(_run())
    finally:
        if db_mod._engine is not None:
            asyncio.run(db_mod._engine.dispose())
        db_mod._engine = None
        db_mod._session_factory = None
        get_settings().database_url = old_url
