"""P10 tests — speech style lint, message catalogue, and usage anomaly revocation."""
from __future__ import annotations

from datetime import UTC, datetime, timedelta
from unittest.mock import AsyncMock, patch

import pytest
from httpx import ASGITransport, AsyncClient
from sqlalchemy import select

from app.agent.nodes.respond import MAX_SPEECH_WORDS, has_jargon, lint_speech_text
from app.agent.prompts.messages import get_message
from app.core.ratelimit import check_and_enforce_usage_anomaly, record_voice_usage
from app.db.database import get_session_factory, init_db
from app.db.models import Install, UsageVoice
from app.main import app
from app.recipes.loader import load_all_recipes


def test_recipe_steps_pass_style_lint() -> None:
    """All recipe steps have speech_text <= 15 words and no technical jargon."""
    recipes = load_all_recipes()
    assert recipes
    for recipe in recipes.values():
        for step in recipe["steps"]:
            speech = step["speech_text"]
            assert len(speech.split()) <= MAX_SPEECH_WORDS, step["step_id"]
            assert not has_jargon(speech), step["step_id"]


def test_lint_speech_text_truncates_and_removes_jargon() -> None:
    jargon_text = (
        "Navigate to the overflow menu in the toolbar and toggle the setting. "
        "Then wait for the dialog to close completely."
    )
    cleaned = lint_speech_text(jargon_text)
    assert len(cleaned.split()) <= MAX_SPEECH_WORDS
    assert not has_jargon(cleaned)


def test_message_catalogue_has_tamil_and_english() -> None:
    for key in [
        "filler_slow_path",
        "network_error",
        "quota_exceeded",
        "cant_find",
        "graceful_exit",
        "fast_path_only",
        "scroll_down",
        "scroll_up",
        "wrong_tap",
        "target_missing",
    ]:
        for lang in ("ta_mixed", "ta", "en", "hi"):
            entry = get_message(key, lang)
            assert entry["speech"]
            assert entry["caption"]
            assert len(entry["speech"].split()) <= MAX_SPEECH_WORDS, (key, lang)
            assert len(entry["caption"].split()) <= MAX_SPEECH_WORDS, (key, lang)


@pytest.mark.asyncio
async def test_usage_anomaly_revokes_tokens_and_forces_reregistration() -> None:
    """Usage > 3x daily median revokes tokens and rejects subsequent JWT calls."""
    await init_db()
    async with AsyncClient(transport=ASGITransport(app=app), base_url="http://test") as client:
        reg = await client.post(
            "/v1/devices/register",
            json={"app_version": "0.1.0"},
        )
        assert reg.status_code == 201
        install_id = reg.json()["install_id"]
        headers = {"Authorization": f"Bearer {reg.json()['device_token']}"}

        # Seed 3 prior days with median = 100 s
        now = datetime.now(tz=UTC)
        async with get_session_factory()() as db:
            for d in (1, 2, 3):
                day_str = (now - timedelta(days=d)).strftime("%Y-%m-%d")
                db.add(UsageVoice(install_id=install_id, day=day_str, seconds=100))
            await db.commit()

            # Record 500 s today (> 3 * 100 s)
            await record_voice_usage(db, install_id, 500.0)
            with patch(
                "app.core.ratelimit.revoke_client_token", new=AsyncMock()
            ) as mock_revoke:
                revoked = await check_and_enforce_usage_anomaly(db, install_id)
                assert revoked is True
                mock_revoke.assert_awaited_once_with(install_id)

            inst = (
                await db.execute(
                    select(Install).where(Install.install_id == install_id)
                )
            ).scalar_one()
            assert inst.status == "revoked"

        # Subsequent request with old JWT is rejected -> forces re-registration
        pref_resp = await client.get("/v1/preferences", headers=headers)
        assert pref_resp.status_code == 401
        assert pref_resp.json()["error"]["code"] == "TOKEN_EXPIRED"


@pytest.mark.asyncio
async def test_gemini_429_returns_fast_path_only_message_h5() -> None:
    """Gemini 429 raises GeminiRateLimitedError -> fast_path_only SpeakDirective."""
    from app.core.config import get_settings
    from app.integrations.gemini import GeminiRateLimitedError

    await init_db()
    settings = get_settings()
    orig_key = settings.gemini_api_key
    settings.gemini_api_key = "live-test-mocked"
    try:
        async with AsyncClient(
            transport=ASGITransport(app=app), base_url="http://test"
        ) as client:
            reg = await client.post("/v1/devices/register", json={"app_version": "0.1.0"})
            headers = {"Authorization": f"Bearer {reg.json()['device_token']}"}
            sess = await client.post("/v1/sessions", headers=headers)
            session_id = sess.json()["session_id"]

            with patch(
                "app.agent.nodes.intent.call_gemini_structured",
                new=AsyncMock(side_effect=GeminiRateLimitedError("429")),
            ):
                resp = await client.post(
                    f"/v1/sessions/{session_id}/events",
                    headers=headers,
                    json={
                        "event_seq": 1,
                        "type": "UTTERANCE",
                        "utterance": {"text": "WhatsApp font size"},
                    },
                )
            assert resp.status_code == 200
            assert resp.json()["directive"]["type"] == "SPEAK"
            assert "quick guide mode" in resp.json()["directive"]["caption_text"].lower()
    finally:
        settings.gemini_api_key = orig_key

