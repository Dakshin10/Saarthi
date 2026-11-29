"""Phase 2 tests: WebSocket /v1/sessions/{id}/stream, Redis SessionState, diffs, and tracing."""
from __future__ import annotations

from unittest.mock import AsyncMock, patch

import pytest
from fastapi.testclient import TestClient
from opentelemetry.sdk.trace.export import SimpleSpanProcessor
from opentelemetry.sdk.trace.export.in_memory_span_exporter import InMemorySpanExporter
from starlette.websockets import WebSocketDisconnect

from app.agent.schemas import Element, ElementRole, ScreenDiff, ScreenRegion, ScreenSnapshot
from app.agent.session_store import RedisSessionStore, apply_screen_diff, set_session_store
from app.agent.state import SessionState
from app.core import config as app_config
from app.core.tracing import configure_tracing
from app.main import app


class _FakeAsyncRedis:
    """In-memory async Redis mock verifying keys, TTLs, and persistence across store instances."""

    def __init__(self) -> None:
        self.data: dict[str, str] = {}
        self.ttls: dict[str, int] = {}

    async def get(self, key: str) -> str | None:
        return self.data.get(key)

    async def set(self, key: str, value: str, *, ex: int | None = None) -> bool:
        self.data[key] = value
        if ex is not None:
            self.ttls[key] = ex
        return True

    async def expire(self, key: str, ttl: int) -> bool:
        if key in self.data:
            self.ttls[key] = ttl
            return True
        return False

    async def delete(self, key: str) -> int:
        self.ttls.pop(key, None)
        return 1 if self.data.pop(key, None) is not None else 0


def _el(
    el_id: str,
    text: str | None,
    *,
    role: ElementRole = ElementRole.button,
    view_id: str | None = None,
    region: ScreenRegion = ScreenRegion.middle_center,
) -> dict[str, object]:
    return Element(
        id=el_id,
        role=role,
        text=text,
        desc=text,
        view_id=view_id,
        clickable=True,
        visible=True,
        region=region,
        bounds_norm=[0.1, 0.2, 0.9, 0.3],
    ).model_dump()


@pytest.mark.asyncio
async def test_redis_session_store_persists_with_ttl_across_restart() -> None:
    fake_redis = _FakeAsyncRedis()
    store1 = RedisSessionStore(fake_redis, ttl_seconds=1800)
    state = SessionState(session_id="sess_redis_1", install_id="inst_1", phase="guiding")
    await store1.save("sess_redis_1", state)

    assert "saarthi:session:sess_redis_1" in fake_redis.data
    assert fake_redis.ttls["saarthi:session:sess_redis_1"] == 1800

    # Simulate server restart by creating a new RedisSessionStore over the same Redis backend
    store2 = RedisSessionStore(fake_redis, ttl_seconds=1800)
    loaded = await store2.get("sess_redis_1")
    assert loaded is not None
    assert loaded.session_id == "sess_redis_1"
    assert loaded.phase == "guiding"

    await store2.delete("sess_redis_1")
    assert await store1.get("sess_redis_1") is None


def test_apply_screen_diff_reconstructs_and_rejects_stale_base() -> None:
    base = ScreenSnapshot(
        snapshot_id="snap_1",
        package="com.whatsapp",
        screen_signature="sig_a",
        elements=[
            Element(**_el("e0", "Chats")),  # type: ignore[arg-type]
            Element(**_el("e1", "Font size")),  # type: ignore[arg-type]
        ],
    ).model_dump()

    diff = ScreenDiff(
        base_snapshot_id="snap_1",
        snapshot_id="snap_2",
        package="com.whatsapp",
        screen_signature="sig_a",
        updated=[Element(**_el("e1", "Font size (Large)"))],  # type: ignore[arg-type]
        added=[Element(**_el("e2", "Wallpaper"))],  # type: ignore[arg-type]
        removed_ids=["e0"],
    )
    rebuilt = apply_screen_diff(base, diff)
    assert rebuilt is not None
    assert [e.id for e in rebuilt.elements] == ["e1", "e2"]
    assert rebuilt.elements[0].text == "Font size (Large)"

    bad_diff = ScreenDiff(
        base_snapshot_id="wrong_snap",
        snapshot_id="snap_3",
        package="com.whatsapp",
    )
    assert apply_screen_diff(base, bad_diff) is None


def test_whatsapp_font_size_full_session_websocket_disconnect_resume_and_otel(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    fake_redis = _FakeAsyncRedis()
    store = RedisSessionStore(fake_redis, ttl_seconds=3600)
    set_session_store(store)

    exporter = InMemorySpanExporter()
    provider = configure_tracing(test_exporter=exporter)
    provider.add_span_processor(SimpleSpanProcessor(exporter))

    monkeypatch.setenv("GEMINI_API_KEY", "test-live-key")
    old_settings = app_config._settings
    app_config._settings = None

    intent_mock = AsyncMock(
        return_value={
            "intent_class": "task",
            "app": "WhatsApp",
            "goal": "Increase WhatsApp font size",
        }
    )

    plan_mock = AsyncMock(
        return_value={
            "plan_version": 1,
            "goal": "Increase WhatsApp font size",
            "app_package": "com.whatsapp",
            "steps": [
                {
                    "step_id": "s1",
                    "instruction_key": "ensure_whatsapp_open",
                    "speech_text": "Open WhatsApp.",
                    "caption_text": "Open WhatsApp",
                    "target_spec": {"labels": ["WhatsApp"]},
                    "expected_after": {"package": "com.whatsapp"},
                    "risk": "none",
                },
                {
                    "step_id": "s2",
                    "instruction_key": "tap_overflow_menu",
                    "speech_text": "Tap More options.",
                    "caption_text": "Tap More options",
                    "target_spec": {"labels": ["More options"], "region_hint": "top_right"},
                    "expected_after": {
                        "any_of_labels": ["Settings", "Linked devices"],
                        "package": "com.whatsapp",
                    },
                    "risk": "none",
                },
                {
                    "step_id": "s3",
                    "instruction_key": "tap_settings",
                    "speech_text": "Tap Settings.",
                    "caption_text": "Tap Settings",
                    "target_spec": {"labels": ["Settings"]},
                    "expected_after": {
                        "any_of_labels": ["Chats", "Font size"],
                        "package": "com.whatsapp",
                    },
                    "risk": "none",
                },
            ],
            "completion_check": {
                "row_subtitle": {
                    "row_label_any": ["Font size"],
                    "subtitle_any": ["Large"],
                },
                "package": "com.whatsapp",
            },
        }
    )

    resolve_mock = AsyncMock(
        side_effect=[
            {
                "target_id": "e0",
                "reason": "matched overflow menu",
                "speech_text": "Tap More options.",
                "caption_text": "Tap More options",
            },
            {
                "target_id": "e1",
                "reason": "matched settings",
                "speech_text": "Tap Settings.",
                "caption_text": "Tap Settings",
            },
        ]
    )

    try:
        with (
            patch("app.agent.nodes.intent.call_gemini_structured", new=intent_mock),
            patch("app.agent.nodes.plan.plan_from_nav_kb", new=AsyncMock(return_value=None)),
            patch("app.agent.nodes.plan.call_gemini_structured", new=plan_mock),
            patch("app.agent.nodes.resolve.call_gemini_structured", new=resolve_mock),
            patch("app.nav.search.embed_text", new=AsyncMock(return_value=None)),
            TestClient(app) as client,
        ):
            reg = client.post(
                "/v1/devices/register",
                json={
                    "app_version": "0.1.0",
                    "android_sdk": 34,
                    "device_model": "Pixel 7",
                    "locale": "en-IN",
                },
            )
            assert reg.status_code == 201
            token = reg.json()["device_token"]
            headers = {"Authorization": f"Bearer {token}"}

            sess_resp = client.post(
                "/v1/sessions",
                json={"entry_point": "home_mic", "ui_locale": "en-IN"},
                headers=headers,
            )
            assert sess_resp.status_code == 201
            session_id = sess_resp.json()["session_id"]
            assert f"saarthi:session:{session_id}" in fake_redis.data

            # Unauthenticated WebSocket is rejected
            with (
                pytest.raises(WebSocketDisconnect),
                client.websocket_connect(f"/v1/sessions/{session_id}/stream"),
            ):
                pass

            # 1. Connect WebSocket for guided session
            with client.websocket_connect(
                f"/v1/sessions/{session_id}/stream",
                headers=headers,
            ) as ws:
                hello = ws.receive_json()
                assert hello["type"] == "ack"
                assert hello["resumed"] is True
                assert hello["session_id"] == session_id

                # Step 0: User speaks WhatsApp font-size request
                ws.send_json(
                    {
                        "type": "utterance",
                        "seq": 1,
                        "text": "WhatsApp-la font size perusa maathanum",
                        "detected_language": "ta_mixed",
                        "stt_provider": "wispr",
                        "audio_seconds": 2.4,
                    }
                )
                ack1 = ws.receive_json()
                assert ack1["type"] == "ack"
                assert ack1["ack_seq"] == 1

                plan_msg = ws.receive_json()
                assert plan_msg["type"] == "plan"
                assert plan_msg["plan"]["app_package"] == "com.whatsapp"
                assert len(plan_msg["plan"]["steps"]) >= 3

                # Confirm intent via screen_snapshot inside WhatsApp
                ws.send_json(
                    {
                        "type": "screen_snapshot",
                        "seq": 2,
                        "step_id": "s1",
                        "screen": {
                            "snapshot_id": "snap_wa_home",
                            "package": "com.whatsapp",
                            "screen_signature": "sig_wa_home",
                            "elements": [
                                _el(
                                    "e0",
                                    "More options",
                                    role=ElementRole.image_button,
                                    view_id="com.whatsapp:id/menuitem_overflow",
                                    region=ScreenRegion.top_right,
                                )
                            ],
                        },
                    }
                )
                assert ws.receive_json()["ack_seq"] == 2
                d2 = ws.receive_json()
                assert d2["type"] == "step_directive"
                assert d2["directive"]["type"] == "GUIDE_STEP"

                # Report tap_observed (fast ack, no LLM round trip)
                ws.send_json(
                    {
                        "type": "tap_observed",
                        "seq": 3,
                        "step_id": "s2",
                        "element_id": "e0",
                        "screen_signature": "sig_wa_home",
                        "snapshot_id": "snap_wa_home",
                    }
                )
                ack3 = ws.receive_json()
                assert ack3["type"] == "ack"
                assert ack3["ack_seq"] == 3

            # 2. Forced disconnect & server restart: new RedisSessionStore over same fake Redis
            set_session_store(RedisSessionStore(fake_redis, ttl_seconds=3600))

            # Reconnect and resume by session_id
            with client.websocket_connect(
                f"/v1/sessions/{session_id}/stream?resume=true&last_ack_seq=3",
                headers=headers,
            ) as ws2:
                resume_ack = ws2.receive_json()
                assert resume_ack["type"] == "ack"
                assert resume_ack["resumed"] is True
                assert resume_ack["ack_seq"] == 3

                # Compact screen_diff on same screen signature after stale-base error check
                ws2.send_json(
                    {
                        "type": "screen_diff",
                        "seq": 4,
                        "diff": {
                            "base_snapshot_id": "wrong_id",
                            "snapshot_id": "snap_bad",
                            "package": "com.whatsapp",
                        },
                    }
                )
                err = ws2.receive_json()
                assert err["type"] == "error"
                assert err["code"] == "SNAPSHOT_RESYNC_REQUIRED"
                assert err["retryable"] is True

                # Valid screen_diff on snap_wa_home adding overflow menu item "Settings"
                ws2.send_json(
                    {
                        "type": "screen_diff",
                        "seq": 4,
                        "diff": {
                            "base_snapshot_id": "snap_wa_home",
                            "snapshot_id": "snap_wa_menu",
                            "package": "com.whatsapp",
                            "screen_signature": "sig_wa_menu",
                            "added": [
                                _el("e1", "Settings", role=ElementRole.list_item),
                            ],
                        },
                    }
                )
                assert ws2.receive_json()["ack_seq"] == 4
                d4 = ws2.receive_json()
                assert d4["type"] == "step_directive"

                # Final screen matching WhatsApp Font size = Large completion_check
                ws2.send_json(
                    {
                        "type": "screen_snapshot",
                        "seq": 5,
                        "screen": {
                            "snapshot_id": "snap_wa_done",
                            "package": "com.whatsapp",
                            "screen_signature": "sig_wa_chats",
                            "elements": [
                                _el("e0", "Font size", role=ElementRole.list_item),
                                _el("e1", "Large", role=ElementRole.text),
                            ],
                        },
                    }
                )
                assert ws2.receive_json()["ack_seq"] == 5
                d_done = ws2.receive_json()
                assert d_done["type"] == "step_directive"
                assert d_done["directive"]["type"] == "COMPLETE"

            # Verify REST compatibility still works for ending the session
            end_resp = client.post(f"/v1/sessions/{session_id}/end", headers=headers)
            assert end_resp.status_code == 200
            assert end_resp.json()["ended"] is True
            assert f"saarthi:session:{session_id}" not in fake_redis.data

        # Verify OpenTelemetry spans exist and contain ZERO transcript or screen text
        spans = exporter.get_finished_spans()
        span_names = {s.name for s in spans}
        assert "session.create" in span_names
        assert "ws.session" in span_names
        assert "ws.message" in span_names
        for s in spans:
            attrs = dict(s.attributes or {})
            for k, v in attrs.items():
                assert "transcript" not in k.lower()
                assert "screen_text" not in k.lower()
                assert "perusa maathanum" not in str(v).lower()
                assert "more options" not in str(v).lower()
    finally:
        set_session_store(None)
        app_config._settings = old_settings
