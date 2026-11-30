"""Contract tests: schema validation and Pydantic round-trips for all P2 contracts."""
from __future__ import annotations

import json
import uuid
from pathlib import Path

import pytest
from pydantic import TypeAdapter

from app.agent.schemas import (
    Directive,
    Element,
    ElementRole,
    ElementStateSpec,
    ErrorBody,
    ErrorDetail,
    Event,
    GuideStepDirective,
    LocalizedText,
    NavAction,
    NavApp,
    NavDescriptions,
    NavDestination,
    NavEdge,
    NavEdgeStatus,
    NavElement,
    NavRegionHint,
    NavScreen,
    NavSource,
    Plan,
    PostconditionAnyOfLabels,
    PostconditionElementState,
    PostconditionPackage,
    PostconditionRowSubtitle,
    Preferences,
    RowSubtitleSpec,
    ScreenDiff,
    ScreenRegion,
    ScreenSnapshot,
    SelectorKind,
    SpeakDirective,
    StepSpec,
    StreamAckMsg,
    StreamClientMessage,
    StreamErrorMsg,
    StreamHaltMsg,
    StreamPlanMsg,
    StreamScreenDiffMsg,
    StreamScreenSnapshotMsg,
    StreamServerMessage,
    StreamSpeakMsg,
    StreamStepDirectiveMsg,
    StreamTapObservedMsg,
    StreamUtteranceMsg,
    TargetSelector,
    TargetSpec,
    VoiceLimits,
    VoiceToken,
)

FIXTURES_DIR = Path(__file__).resolve().parent.parent / "fixtures" / "directives"
DIRECTIVE_ADAPTER: TypeAdapter[Directive] = TypeAdapter(Directive)


@pytest.mark.parametrize(
    "fixture_name",
    [
        "speak.json",
        "confirm_intent.json",
        "ask.json",
        "guide_step.json",
        "scroll_hint.json",
        "propose_action.json",
        "hold.json",
        "complete.json",
        "end.json",
    ],
)
def test_directive_fixture_roundtrip(fixture_name: str) -> None:
    path = FIXTURES_DIR / fixture_name
    raw_dict = json.loads(path.read_text(encoding="utf-8"))
    model = DIRECTIVE_ADAPTER.validate_python(raw_dict)
    dumped = json.loads(DIRECTIVE_ADAPTER.dump_json(model))
    assert dumped == raw_dict


def test_screen_snapshot_roundtrip() -> None:
    snap = ScreenSnapshot(
        snapshot_id="snap_001",
        package="com.whatsapp",
        activity_hint="HomeActivity",
        elements=[
            Element(
                id="e0",
                text="More options",
                role=ElementRole.image_button,
                bounds_norm=[0.9, 0.0, 1.0, 0.07],
                region=ScreenRegion.top_right,
                clickable=True,
                visible=True,
            )
        ],
    )
    raw = snap.model_dump_json()
    assert ScreenSnapshot.model_validate_json(raw) == snap


def test_guide_step_directive_roundtrip() -> None:
    d = GuideStepDirective(
        snapshot_id="snap_001",
        step_id="s2",
        step_index=1,
        step_total=5,
        target_id="e0",
        speech_text="Tap the three dots at the top right.",
        caption_text="⋮ → More options",
        plan_version=1,
    )
    raw = d.model_dump_json()
    assert GuideStepDirective.model_validate_json(raw) == d


def test_postcondition_variants_roundtrip() -> None:
    variants = [
        PostconditionAnyOfLabels(any_of_labels=["Settings"], package="com.whatsapp"),
        PostconditionElementState(
            element_state=ElementStateSpec(label_any=["Large"], role="radio", checked=True)
        ),
        PostconditionRowSubtitle(
            row_subtitle=RowSubtitleSpec(
                row_label_any=["Font size"], subtitle_any=["Large"]
            )
        ),
        PostconditionPackage(package="com.whatsapp"),
    ]
    for v in variants:
        raw = v.model_dump_json()
        assert type(v).model_validate_json(raw) == v


def test_plan_roundtrip() -> None:
    plan = Plan(
        plan_id=str(uuid.uuid4()),
        recipe_id="whatsapp.font_size.v2",
        goal="Increase WhatsApp font size",
        app_package="com.whatsapp",
        steps=[
            StepSpec(
                step_id="s1",
                instruction_key="open_whatsapp",
                target_spec=TargetSpec(labels=["WhatsApp"], package="com.whatsapp"),
                expected_after=PostconditionPackage(package="com.whatsapp"),
                speech_text="WhatsApp-ai thiravum.",
                caption_text="Open WhatsApp",
                risk="none",
            )
        ],
        completion_check=PostconditionAnyOfLabels(
            any_of_labels=["Chats", "Conversations"], package="com.whatsapp"
        ),
    )
    raw = plan.model_dump_json()
    assert Plan.model_validate_json(raw) == plan


def test_event_variants_roundtrip() -> None:
    events = [
        {"event_seq": 1, "type": "UTTERANCE", "utterance": {"text": "Font size"}},
        {"event_seq": 2, "type": "SCREEN_CHANGED", "screen_changed": {"reason": "tap"}},
        {"event_seq": 3, "type": "CONTROL", "control": {"command": "YES"}},
        {"event_seq": 4, "type": "USER_IDLE", "idle": {"seconds": 25}},
        {"event_seq": 5, "type": "SENSITIVE", "sensitive": {"entered": True, "reason": "otp"}},
        {"event_seq": 6, "type": "ERROR", "error": {"code": "A11Y_LOST"}},
    ]
    for ev in events:
        model = Event.model_validate(ev)
        assert Event.model_validate_json(model.model_dump_json()) == model


def test_error_prefs_voicetoken_roundtrip() -> None:
    err = ErrorBody(
        error=ErrorDetail(code="STALE_EVENT", message="Old seq", retryable=False)
    )
    assert ErrorBody.model_validate_json(err.model_dump_json()) == err

    prefs = Preferences()
    assert Preferences.model_validate_json(prefs.model_dump_json()) == prefs

    vt = VoiceToken(
        ws_url="wss://platform-api.wisprflow.ai/api/v1/dash/client_ws",
        token="tok",
        expires_at="2026-11-28T10:15:00Z",
        languages=["ta", "en"],
        limits=VoiceLimits(max_utterance_s=20, remaining_daily_s=1080),
    )
    assert VoiceToken.model_validate_json(vt.model_dump_json()) == vt


def test_nav_kb_schemas_roundtrip_and_ordered_selectors() -> None:
    app = NavApp(
        package="com.whatsapp",
        display_name="WhatsApp",
        version_range="2.24.*",
        oem="aosp",
        system_lang="en",
    )
    selector = TargetSelector(
        resource_id="com.whatsapp:id/menuitem_overflow",
        text=LocalizedText(en="More options", ta="மேலும் விருப்பங்கள்", hi="अधिक विकल्प"),
        content_desc="More options",
        class_name="android.widget.ImageButton",
        region_hint=NavRegionHint.overflow_menu,
        index_among_siblings=2,
    )
    assert [s.kind for s in selector.selectors] == [
        SelectorKind.resource_id,
        SelectorKind.text,
        SelectorKind.content_desc,
        SelectorKind.class_name,
        SelectorKind.region_hint,
        SelectorKind.index_among_siblings,
    ]

    screen = NavScreen(
        signature="sig_home_1234",
        app=app,
        breadcrumb="WhatsApp > Home",
        elements=[selector],
    )
    assert NavScreen.model_validate_json(screen.model_dump_json()) == screen

    edge = NavEdge(
        app=app,
        from_signature="sig_home_1234",
        to_signature="sig_menu_5678",
        target=selector,
        action=NavAction.click,
        source=NavSource.crawl,
        verified_count=3,
        fail_count=0,
        status=NavEdgeStatus.active,
    )
    assert NavEdge.model_validate_json(edge.model_dump_json()) == edge

    dest = NavDestination(
        id="wa.settings.chats.font_size",
        app=app,
        screen_signature="sig_font_9999",
        target_control=NavElement(
            text=LocalizedText(en="Large", ta="பெரியது", hi="बड़ा"),
            class_name="android.widget.RadioButton",
            is_terminal=True,
        ),
        breadcrumb="WhatsApp > Settings > Chats > Font size",
        descriptions=NavDescriptions(
            en=["make WhatsApp font larger"],
            ta=["எழுத்து பெரிதாக்கு"],
            hi=["टेक्स्ट बड़ा करें"],
        ),
        sensitive=False,
    )
    assert NavDestination.model_validate_json(dest.model_dump_json()) == dest


def test_session_stream_message_contracts() -> None:
    snap = ScreenSnapshot(snapshot_id="s1", package="com.whatsapp", elements=[])
    diff = ScreenDiff(
        base_snapshot_id="s1",
        snapshot_id="s2",
        package="com.whatsapp",
        removed_ids=["e0"],
    )
    client_adapter: TypeAdapter[StreamClientMessage] = TypeAdapter(StreamClientMessage)
    for msg in (
        StreamUtteranceMsg(seq=1, text="hello", screen=snap),
        StreamScreenSnapshotMsg(seq=2, screen=snap, step_id="s1"),
        StreamScreenDiffMsg(seq=3, diff=diff, step_id="s1"),
        StreamTapObservedMsg(seq=4, step_id="s1", element_id="e1"),
    ):
        parsed = client_adapter.validate_json(msg.model_dump_json())
        assert parsed == msg

    server_adapter: TypeAdapter[StreamServerMessage] = TypeAdapter(StreamServerMessage)
    plan = Plan(
        plan_version=1,
        goal="Test",
        app_package="com.whatsapp",
        steps=[
            StepSpec(
                step_id="s1",
                instruction_key="open",
                speech_text="Tap it.",
                caption_text="Tap",
                target_spec=TargetSpec(labels=["OK"]),
                expected_after=PostconditionPackage(package="com.whatsapp"),
            )
        ],
        completion_check=PostconditionPackage(package="com.whatsapp"),
    )
    for smsg in (
        StreamStepDirectiveMsg(
            seq=1,
            directive=SpeakDirective(speech_text="Hi", caption_text="Hi"),
        ),
        StreamPlanMsg(seq=2, plan=plan),
        StreamSpeakMsg(seq=3, speech_text="Ok", caption_text="Ok", chips=["Yes"]),
        StreamHaltMsg(seq=4, reason="upi", speech_text="Stop", caption_text="Stop"),
        StreamAckMsg(seq=5, ack_seq=4, resumed=True, session_id="sess_1"),
        StreamErrorMsg(seq=6, code="ERR", message="Retry", retryable=True),
    ):
        parsed_s = server_adapter.validate_json(smsg.model_dump_json())
        assert parsed_s == smsg
