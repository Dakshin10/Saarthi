from __future__ import annotations

import pytest
from httpx import ASGITransport, AsyncClient

from app.db.database import init_db
from app.main import app


@pytest.fixture
async def client():  # type: ignore[no-untyped-def]
    await init_db()
    async with AsyncClient(transport=ASGITransport(app=app), base_url="http://test") as ac:
        yield ac


@pytest.mark.asyncio
async def test_circle_ask_endpoint_explains_accessibility_selection(client: AsyncClient) -> None:
    reg = await client.post(
        "/v1/devices/register",
        json={
            "app_version": "0.1.0",
            "android_sdk": 34,
            "device_model": "Pixel 7",
            "locale": "en-IN",
        },
    )
    assert reg.status_code == 201
    headers = {"Authorization": f"Bearer {reg.json()['device_token']}"}

    sess = await client.post(
        "/v1/sessions",
        headers=headers,
        json={"entry_point": "overlay_bubble"},
    )
    assert sess.status_code == 201
    session_id = sess.json()["session_id"]

    resp = await client.post(
        f"/v1/sessions/{session_id}/circle-ask",
        headers=headers,
        json={
            "screen": {
                "snapshot_id": "circle_1",
                "package": "com.whatsapp",
                "elements": [
                    {
                        "id": "e0",
                        "role": "button",
                        "text": "Font size",
                        "clickable": True,
                        "visible": True,
                        "region": "middle_center",
                        "bounds_norm": [0.1, 0.3, 0.9, 0.4],
                    }
                ],
            },
            "selected_text": "Font size",
            "surrounding_context": "Chats · Display",
            "perception_mode": "ACCESSIBILITY_ONLY",
            "target_element_id": "e0",
            "language": "en",
        },
    )
    assert resp.status_code == 200
    data = resp.json()
    assert "Font size" in data["explanation"]
    assert data["perception_mode"] == "ACCESSIBILITY_ONLY"
    assert data["target_element_id"] == "e0"
