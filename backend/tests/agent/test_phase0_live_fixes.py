"""Phase 0 live-device hotfix regression tests."""
from __future__ import annotations

from unittest.mock import AsyncMock, MagicMock, patch

import pytest

from app.agent.nodes.intent import intent_node
from app.agent.nodes.plan import plan_node
from app.agent.schemas import Event, Preferences, ScreenSnapshot, UtterancePayload
from app.agent.session_store import InMemorySessionStore, set_session_store
from app.agent.state import SessionState
from app.api.v1.sessions import _run_agent
from app.core import config as app_config
from app.integrations.groq_client import call_groq_structured


@pytest.mark.asyncio
async def test_intent_includes_full_installed_apps_beyond_25_and_guards_false_refusal() -> None:
    """Instagram at #64 and WhatsApp at #84 must reach prompt and never trigger false refusal."""
    device_apps = [
        {"label": f"App {i}", "package_name": f"com.example.app{i}"}
        for i in range(95)
    ]
    device_apps[64] = {"label": "Instagram", "package_name": "com.instagram.android"}
    device_apps[84] = {"label": "WhatsApp", "package_name": "com.whatsapp"}

    captured_prompts: list[str] = []

    async def fake_structured(prompt: str, *args: object, **kwargs: object) -> dict[str, object]:
        captured_prompts.append(prompt)
        # Simulate LLM wrongly classifying messaging on Instagram as unsupported_sensitive
        return {
            "intent_class": "unsupported_sensitive",
            "app": None,
            "goal": "send a message to a friend",
            "ambiguous_app": False,
            "chips": [],
            "answer_speech": "I'm sorry, I can't help with that.",
            "answer_caption": None,
        }

    state = SessionState(
        transcript="how to send a message to my friend on Instagram",
        device_apps=device_apps,
        prefs=Preferences(language="en"),
    )
    with patch("app.agent.nodes.intent.call_groq_structured", side_effect=fake_structured):
        out = await intent_node(state)

    assert len(captured_prompts) == 1
    assert "Instagram" in captured_prompts[0]
    assert "WhatsApp" in captured_prompts[0]
    assert out["intent_class"] == "task"
    assert out["app"] == "Instagram"


@pytest.mark.asyncio
async def test_intent_guards_false_out_of_scope_when_whatsapp_installed() -> None:
    """WhatsApp at index 84 must not be rejected as out_of_scope."""
    device_apps = [
        {"label": f"App {i}", "package_name": f"com.example.app{i}"}
        for i in range(95)
    ]
    device_apps[84] = {"label": "WhatsApp", "package_name": "com.whatsapp"}

    mock_resp = {
        "intent_class": "out_of_scope",
        "app": None,
        "goal": None,
        "ambiguous_app": False,
        "chips": [],
        "answer_speech": "WhatsApp isn't installed on this phone.",
        "answer_caption": None,
    }
    state = SessionState(
        transcript="how to send a message in whatsapp",
        device_apps=device_apps,
        prefs=Preferences(language="en"),
    )
    with patch(
        "app.agent.nodes.intent.call_groq_structured",
        new=AsyncMock(return_value=mock_resp),
    ):
        out = await intent_node(state)

    assert out["intent_class"] == "task"
    assert out["app"] == "WhatsApp"


@pytest.mark.asyncio
async def test_groq_400_strict_schema_fallback_injects_schema_in_system(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    """When strict json_schema returns HTTP 400, json_object retry includes the JSON schema."""
    import httpx

    monkeypatch.setenv("GROQ_API_KEY", "test-groq-key")
    old_settings = app_config._settings
    app_config._settings = None

    req = httpx.Request("POST", "https://api.groq.com/openai/v1/chat/completions")
    resp_400 = httpx.Response(400, request=req, json={"error": {"message": "invalid schema"}})
    resp_200 = MagicMock(status_code=200)
    resp_200.raise_for_status = MagicMock()
    resp_200.json = MagicMock(
        return_value={"choices": [{"message": {"content": '{"ok": true}'}}]}
    )

    post_mock = AsyncMock(side_effect=[resp_400, resp_200])
    mock_client = MagicMock()
    mock_client.__aenter__ = AsyncMock(return_value=mock_client)
    mock_client.__aexit__ = AsyncMock(return_value=False)
    mock_client.post = post_mock

    try:
        with patch("app.llm.groq.httpx.AsyncClient", return_value=mock_client):
            res = await call_groq_structured(
                "test prompt",
                {"type": "object", "properties": {"ok": {"type": "boolean"}}},
            )
    finally:
        app_config._settings = old_settings

    assert res == {"ok": True}
    assert post_mock.call_count == 2
    retry_payload = post_mock.call_args_list[1].kwargs["json"]
    assert retry_payload["response_format"] == {"type": "json_object"}
    assert '"ok"' in retry_payload["messages"][0]["content"]


@pytest.mark.asyncio
async def test_plan_node_falls_back_to_local_recipe_on_structured_failure() -> None:
    """When DB KB misses and LLM structured call fails, matched WhatsApp recipe builds Plan."""
    state = SessionState(
        transcript="how to increase the font size in whatsapp",
        app="WhatsApp",
        goal="increase font size",
        prefs=Preferences(language="en"),
    )
    with (
        patch("app.agent.nodes.plan.search_task_memory", new=AsyncMock(return_value=[])),
        patch("app.agent.nodes.plan.plan_from_nav_kb", new=AsyncMock(return_value=None)),
        patch(
            "app.agent.nodes.plan.call_groq_structured",
            new=AsyncMock(return_value=None),
        ),
    ):
        out = await plan_node(state)

    assert out["plan"] is not None
    assert out["plan"]["app_package"] == "com.whatsapp"
    assert len(out["plan"]["steps"]) >= 5
    assert out["plan_layer"] == "recipe_fallback"


@pytest.mark.asyncio
async def test_run_agent_resets_sticky_is_sensitive_on_new_utterance_and_clean_screen() -> None:
    """A previous sensitive_keyword flag must clear on new UTTERANCE and clean SCREEN_CHANGED."""
    store = InMemorySessionStore()
    set_session_store(store)
    try:
        await store.save(
            "sess_stick",
            SessionState(
                session_id="sess_stick",
                install_id="inst_1",
                is_sensitive=True,
                sensitive_reason="sensitive_keyword",
                phase="hold",
            ),
        )
        fake_db = MagicMock()
        empty_res = MagicMock()
        empty_res.scalar_one_or_none.return_value = None
        fake_db.execute = AsyncMock(return_value=empty_res)

        async def fake_graph_ainvoke(st: SessionState) -> dict[str, object]:
            assert st.is_sensitive is False
            return st.model_copy(
                update={
                    "intent_class": "how_to_question",
                    "directive": {
                        "type": "SPEAK",
                        "speech_text": "Here is how to do that.",
                        "caption_text": "Here is how to do that.",
                    },
                }
            ).model_dump()

        fake_graph = MagicMock()
        fake_graph.ainvoke = AsyncMock(side_effect=fake_graph_ainvoke)

        with patch("app.api.v1.sessions._GRAPH", fake_graph):
            resp = await _run_agent(
                "sess_stick",
                "inst_1",
                Event(
                    event_seq=2,
                    type="UTTERANCE",
                    utterance=UtterancePayload(text="how to message a friend on Instagram"),
                ),
                None,
                fake_db,
            )
            assert resp.directive.type == "SPEAK"
            assert resp.app_package is None

            saved = await store.get("sess_stick")
            assert saved is not None
            saved.is_sensitive = True
            await store.save("sess_stick", saved)

            resp2 = await _run_agent(
                "sess_stick",
                "inst_1",
                Event(
                    event_seq=3,
                    type="SCREEN_CHANGED",
                    screen=ScreenSnapshot(
                        snapshot_id="s1",
                        package="com.instagram.android",
                        elements=[],
                        sensitive=False,
                    ),
                ),
                None,
                fake_db,
            )
            assert resp2.directive.type == "SPEAK"
    finally:
        set_session_store(None)


def test_parse_grounded_steps_rejects_json_fragments() -> None:
    """Grounded step parser strips JSON keys/braces while preserving clean steps."""
    from app.agent.nodes.grounded_plan import parse_grounded_steps

    mixed = "\n".join([
        "{",
        '"target_id": null,',
        '"action": "ask",',
        '"speech_text": "Could you show me the Instagram screen?",',
        "1. Open Instagram",
        "2. Tap the Messenger icon at the top right",
        "3. Tap a friend's chat",
        "4. Tap Send",
        "}",
    ])
    steps = parse_grounded_steps(mixed)
    assert steps == [
        "Open Instagram",
        "Tap the Messenger icon at the top right",
        "Tap a friend's chat",
        "Tap Send",
    ]


@pytest.mark.asyncio
async def test_intent_node_clears_prior_high_level_plan_across_turns() -> None:
    """A new utterance must clear stale plan/high_level_plan/live_agent_active from prior app."""
    state = SessionState(
        transcript="how to send a message in whatsapp",
        app="Instagram",
        goal="send a message to friend",
        high_level_plan=["Open Instagram", "Tap Messenger icon"],
        live_agent_active=True,
        plan={"plan_id": "old", "goal": "old", "app_package": "com.instagram.android"},
        prefs=Preferences(language="en"),
    )
    mock_resp = {
        "intent_class": "task",
        "app": "WhatsApp",
        "goal": "send a message",
        "ambiguous_app": False,
        "chips": [],
    }
    with patch(
        "app.agent.nodes.intent.call_groq_structured",
        new=AsyncMock(return_value=mock_resp),
    ):
        out = await intent_node(state)

    assert out["app"] == "WhatsApp"
    assert out["high_level_plan"] == []
    assert out["live_agent_active"] is False
    assert out["plan"] is None
    assert out["plan_ahead"] is False


@pytest.mark.asyncio
async def test_intent_overrides_false_unsupported_sensitive_even_with_unknown_goal() -> None:
    """Even if LLM emits unsupported_sensitive with sensitive-sounding goal, benign query runs."""
    device_apps = [{"label": "Instagram", "package_name": "com.instagram.android"}]
    mock_resp = {
        "intent_class": "unsupported_sensitive",
        "app": None,
        "goal": "send payment to friend",
        "ambiguous_app": False,
        "chips": [],
    }
    state = SessionState(
        transcript="how to send a message to my friend on Instagram",
        device_apps=device_apps,
        prefs=Preferences(language="en"),
    )
    with patch(
        "app.agent.nodes.intent.call_groq_structured",
        new=AsyncMock(return_value=mock_resp),
    ):
        out = await intent_node(state)

    assert out["intent_class"] == "task"
    assert out["app"] == "Instagram"


@pytest.mark.asyncio
async def test_verify_plan_ahead_async_skips_saarthi_self_package() -> None:
    """Viewing Saarthi Chat (ai.saarthi) must not emit deviation directives for another app."""
    from app.api.v1.sessions import _verify_plan_ahead_async

    store = InMemorySessionStore()
    set_session_store(store)
    state = SessionState(
        session_id="sess_self",
        install_id="inst_self",
        plan={
            "plan_id": "p1",
            "goal": "Increase font size",
            "app_package": "com.whatsapp",
            "steps": [],
        },
        plan_ahead=True,
    )
    await store.save("sess_self", state)

    ws = MagicMock()
    ws.send_json = AsyncMock()
    ev = Event(
        event_seq=2,
        type="SCREEN_CHANGED",
        screen=ScreenSnapshot(
            snapshot_id="snap_self",
            package="ai.saarthi",
            screen_signature="saarthi_chat",
            elements=[],
        ),
    )

    with patch("app.api.v1.sessions.verify_node", new=AsyncMock()) as verify_mock:
        await _verify_plan_ahead_async(
            session_id="sess_self",
            install_id="inst_self",
            event=ev,
            websocket=ws,
            seq=2,
        )

    verify_mock.assert_not_awaited()
    ws.send_json.assert_not_awaited()


@pytest.mark.asyncio
async def test_recover_node_targets_back_button_and_localizes_wrong_subscreen() -> None:
    """When wrong sub-screen has a Back control, recover_node emits localized GUIDE_STEP."""
    from app.agent.nodes.recover import recover_node

    plan = {
        "plan_id": "p_rec",
        "goal": "Increase WhatsApp font size",
        "app_package": "com.whatsapp",
        "steps": [
            {
                "step_id": "s1",
                "instruction_key": "tap_chats",
                "speech_text": "Tap Chats.",
                "caption_text": "Chats",
                "target_spec": {"labels": ["Chats"]},
                "expected_after": {"package": "com.whatsapp"},
                "risk": "none",
            }
        ],
        "completion_check": {"package": "com.whatsapp"},
    }
    snap = {
        "snapshot_id": "snap_wrong",
        "package": "com.whatsapp",
        "elements": [
            {
                "id": "e0",
                "role": "image_button",
                "text": None,
                "desc": "Navigate up",
                "clickable": True,
                "visible": True,
                "region": "top_left",
                "bounds_norm": [0.02, 0.04, 0.14, 0.10],
            },
            {
                "id": "e1",
                "role": "text",
                "text": "Linked devices",
                "desc": None,
                "clickable": False,
                "visible": True,
                "region": "top_center",
                "bounds_norm": [0.18, 0.05, 0.70, 0.09],
            },
        ],
    }

    for lang, expected_substr in [("en", "Linked devices"), ("ta", "Back"), ("hi", "Back")]:
        state = SessionState(
            plan=plan,
            snapshot=snap,
            prefs=Preferences(language=lang),
        )
        out = await recover_node(state)
        assert out["directive"]["type"] == "GUIDE_STEP"
        assert out["directive"]["target_id"] == "e0"
        assert expected_substr in out["directive"]["caption_text"]


@pytest.mark.asyncio
async def test_multi_turn_clarification_category_chips_and_implicit_apps() -> None:
    """Clarification reply merges prior goal, categories emit chips, implicit aliases resolve."""
    from app.agent.nodes.plan import _resolve_installed_package

    # 1. Multi-turn clarification reply merges prior goal
    s_clarified = SessionState(
        transcript="WhatsApp",
        app=None,
        goal="increase_font_size",
        device_apps=[{"label": "WhatsApp", "package_name": "com.whatsapp"}],
        prefs=Preferences(language="en"),
    )
    out_clarified = await intent_node(s_clarified)
    assert out_clarified["intent_class"] == "task"
    assert out_clarified["app"] == "WhatsApp"
    assert out_clarified["goal"] == "increase_font_size"

    # 2. Category disambiguation with 2 installed apps emits ASK + chips
    s_cat = SessionState(
        transcript="order food for dinner",
        device_apps=[
            {"label": "Swiggy", "package_name": "in.swiggy.android"},
            {"label": "Zomato", "package_name": "com.application.zomato"},
        ],
        prefs=Preferences(language="en"),
    )
    out_cat = await intent_node(s_cat)
    assert out_cat["directive"]["type"] == "ASK"
    assert out_cat["directive"]["chips"] == ["Swiggy", "Zomato"]

    # 3. Implicit app mapping resolves Camera & Clock
    assert _resolve_installed_package(None, "take a selfie") == "com.android.camera2"
    assert _resolve_installed_package(
        None,
        "set an alarm for 6 am",
        [{"label": "Clock", "package_name": "com.sec.android.app.clockpackage"}],
    ) == "com.sec.android.app.clockpackage"


def test_lexical_score_ignores_stopwords_across_different_whatsapp_tasks() -> None:
    """Stopwords in 'how to send...' must not match 'how to increase font size...' above 0.5."""
    from app.nav.search import _lexical_score

    score = _lexical_score(
        "how to send a message to my friend in whatsapp",
        ["how to increase font size in whatsapp", "how to change text size in whatsapp"],
        "WhatsApp > Settings > Chats > Font size",
    )
    assert score < 0.45
