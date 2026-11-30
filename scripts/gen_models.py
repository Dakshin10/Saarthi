"""
Generate Pydantic v2 models (backend/app/agent/schemas.py) and
Kotlin data classes (mobile/android/app/src/main/kotlin/ai/saarthi/net/model/Models.kt)
from docs/schemas/*.json.

Generated files must never be hand-edited.
"""
from __future__ import annotations

from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
PY_OUT = ROOT / "backend" / "app" / "agent" / "schemas.py"
KT_OUT = (
    ROOT
    / "mobile"
    / "android"
    / "app"
    / "src"
    / "main"
    / "kotlin"
    / "ai"
    / "saarthi"
    / "net"
    / "model"
    / "Models.kt"
)

PY_CONTENT = '''"""
Pydantic v2 schemas generated from docs/schemas/*.json by scripts/gen_models.py.
DO NOT HAND-EDIT.
"""
from __future__ import annotations

from enum import StrEnum
from typing import Literal

from pydantic import AliasChoices, BaseModel, ConfigDict, Field, field_validator, model_validator


class ElementRole(StrEnum):
    button = "button"
    text = "text"
    edit_text = "edit_text"
    image = "image"
    image_button = "image_button"
    checkbox = "checkbox"
    switch = "switch"
    radio = "radio"
    link_or_row = "link_or_row"
    list_item = "list_item"
    scroll_view = "scroll_view"
    other = "other"
    unlabeled = "unlabeled"


class ScreenRegion(StrEnum):
    top_left = "top_left"
    top_center = "top_center"
    top_right = "top_right"
    middle_left = "middle_left"
    middle_center = "middle_center"
    middle_right = "middle_right"
    bottom_left = "bottom_left"
    bottom_center = "bottom_center"
    bottom_right = "bottom_right"


class Element(BaseModel):
    model_config = ConfigDict(extra="forbid")

    id: str = Field(pattern=r"^e([0-9]|[1-5][0-9])$")
    role: ElementRole
    text: str | None = Field(default=None, max_length=80)
    desc: str | None = Field(default=None, max_length=80)
    view_id: str | None = None
    clickable: bool
    scrollable: bool = False
    clickable_ancestor_id: str | None = None
    checked: bool | None = None
    visible: bool
    region: ScreenRegion
    bounds_norm: list[float] = Field(min_length=4, max_length=4)


class LiveAgentDecision(BaseModel):
    model_config = ConfigDict(extra="forbid")

    action: Literal["tap", "scroll_down", "scroll_up", "user_types", "done", "ask_user"]
    element_id: str | None = None
    second_candidate_id: str | None = None
    instruction: str
    expected_change: str = ""
    step_estimate: str = ""
    confidence: float = Field(ge=0.0, le=1.0)
    options: list[str] = Field(default_factory=list, max_length=3)


class ScreenSnapshot(BaseModel):
    model_config = ConfigDict(extra="forbid")

    snapshot_id: str
    package: str
    window_class: str | None = None
    activity_hint: str | None = None
    screen_signature: str | None = None
    ui_locale_guess: str | None = None
    keyboard_visible: bool = False
    sensitive: bool = False
    truncated: bool = False
    can_scroll_down: bool = False
    elements: list[Element] = Field(default_factory=list, max_length=60)


class WindowKind(StrEnum):
    APPLICATION = "APPLICATION"
    DIALOG = "DIALOG"
    POPUP_MENU = "POPUP_MENU"
    BOTTOM_SHEET = "BOTTOM_SHEET"
    SYSTEM = "SYSTEM"
    ANY = "ANY"


class StepAction(StrEnum):
    TAP = "TAP"
    LONG_PRESS = "LONG_PRESS"
    SCROLL_TO_FIND = "SCROLL_TO_FIND"
    TYPE_TEXT = "TYPE_TEXT"
    TOGGLE = "TOGGLE"
    SWIPE = "SWIPE"


class ScrollHint(StrEnum):
    UP = "UP"
    DOWN = "DOWN"
    NONE = "NONE"


class NodeMatcher(BaseModel):
    model_config = ConfigDict(extra="forbid")

    resource_id: str | None = None
    text_any: list[str] = Field(default_factory=list)
    desc_any: list[str] = Field(default_factory=list)
    class_any: list[str] = Field(default_factory=list)
    role: str | None = None
    checked: bool | None = None
    enabled: bool | None = None


class ScreenSpec(BaseModel):
    model_config = ConfigDict(extra="forbid")

    package: str | None = None
    window_kind: WindowKind = WindowKind.ANY
    activity_hint: str | None = None
    title_any: list[str] = Field(default_factory=list)
    must_have: list[NodeMatcher] = Field(default_factory=list)
    must_not_have: list[NodeMatcher] = Field(default_factory=list)
    fingerprint: list[str] = Field(default_factory=list)
    min_score: float | None = None


class TargetContext(BaseModel):
    model_config = ConfigDict(extra="forbid")

    ancestor_resource_id: str | None = None
    ancestor_class: str | None = None
    sibling_text_any: list[str] = Field(default_factory=list)


class StepTimeouts(BaseModel):
    model_config = ConfigDict(extra="forbid")

    settle_ms: int | None = None
    slow_ms: int | None = None


class TargetSpec(BaseModel):
    model_config = ConfigDict(extra="forbid")

    labels: list[str] = Field(default_factory=list)
    oem_labels: dict[str, list[str]] = Field(default_factory=dict)
    view_id_hints: list[str] = Field(default_factory=list)
    roles: list[str] = Field(default_factory=list)
    region_hint: str | None = None
    package: str | None = None
    resource_id: str | None = None
    text_any: list[str] = Field(default_factory=list)
    desc_any: list[str] = Field(default_factory=list)
    class_any: list[str] = Field(default_factory=list)
    role: str | None = None
    checked: bool | None = None
    enabled: bool | None = None
    position_prior: str | None = None
    context: TargetContext | None = None
    scroll_hint: ScrollHint = ScrollHint.NONE


class PostconditionAnyOfLabels(BaseModel):
    model_config = ConfigDict(extra="forbid")

    any_of_labels: list[str] = Field(min_length=1)
    package: str | None = None


class ElementStateSpec(BaseModel):
    model_config = ConfigDict(extra="forbid")

    label_any: list[str] = Field(min_length=1)
    role: str | None = None
    checked: bool | None = None


class PostconditionElementState(BaseModel):
    model_config = ConfigDict(extra="forbid")

    element_state: ElementStateSpec
    package: str | None = None


class RowSubtitleSpec(BaseModel):
    model_config = ConfigDict(extra="forbid")

    row_label_any: list[str] = Field(min_length=1)
    subtitle_any: list[str] = Field(min_length=1)


class PostconditionRowSubtitle(BaseModel):
    model_config = ConfigDict(extra="forbid")

    row_subtitle: RowSubtitleSpec
    package: str | None = None


class PostconditionPackage(BaseModel):
    model_config = ConfigDict(extra="forbid")

    package: str


class PostconditionScreen(BaseModel):
    model_config = ConfigDict(extra="forbid")

    type: Literal["SCREEN"] = "SCREEN"
    screen: ScreenSpec


class PostconditionInPlace(BaseModel):
    model_config = ConfigDict(extra="forbid")

    type: Literal["IN_PLACE"] = "IN_PLACE"
    node_state: NodeMatcher | None = None


class PostconditionDialog(BaseModel):
    model_config = ConfigDict(extra="forbid")

    type: Literal["DIALOG"] = "DIALOG"
    screen: ScreenSpec


class PostconditionTextEntered(BaseModel):
    model_config = ConfigDict(extra="forbid")

    type: Literal["TEXT_ENTERED"] = "TEXT_ENTERED"
    target: NodeMatcher | None = None


class PostconditionAnyOf(BaseModel):
    model_config = ConfigDict(extra="forbid")

    type: Literal["ANY_OF"] = "ANY_OF"
    any_of: list[Postcondition] = Field(min_length=1)


Postcondition = (
    PostconditionAnyOfLabels
    | PostconditionElementState
    | PostconditionRowSubtitle
    | PostconditionPackage
    | PostconditionScreen
    | PostconditionInPlace
    | PostconditionDialog
    | PostconditionTextEntered
    | PostconditionAnyOf
)


class AssistSpec(BaseModel):
    model_config = ConfigDict(extra="forbid")

    type: Literal["OPEN_APP"] = "OPEN_APP"
    package: str


class StepSpec(BaseModel):
    model_config = ConfigDict(extra="forbid")

    step_id: str
    instruction_key: str
    speech_text: str
    caption_text: str
    instructions: dict[str, str] = Field(default_factory=dict)
    pre: ScreenSpec | None = None
    target_spec: TargetSpec
    action: StepAction = StepAction.TAP
    expected_after: Postcondition
    expected_dialogs: list[ScreenSpec] = Field(default_factory=list)
    timeouts: StepTimeouts | None = None
    optional: bool = False
    risk: Literal["none", "low", "medium", "high"] = "none"
    target_selector: NavElement | None = None
    instructions_by_lang: dict[str, str] = Field(default_factory=dict)
    tts_audio_url: str | None = None
    expected_after_signature: str | None = None
    assist: AssistSpec | None = None
    disabled_hint: dict[str, str] = Field(default_factory=dict)
    loading_markers: list[NodeMatcher] = Field(default_factory=list)


class AppVersionRange(BaseModel):
    model_config = ConfigDict(extra="forbid")

    min: str | None = None
    max: str | None = None

    @classmethod
    def from_legacy(cls, value: object) -> AppVersionRange | None:
        """Legacy string form: "*" or "" means any version; any other string is a minimum."""
        if value is None or isinstance(value, AppVersionRange):
            return value
        if isinstance(value, dict):
            return cls.model_validate(value)
        cleaned = str(value).strip()
        if cleaned in ("", "*"):
            return None
        return cls(min=cleaned, max=None)


class Plan(BaseModel):
    model_config = ConfigDict(extra="forbid")

    plan_id: str | None = None
    recipe_id: str | None = None
    plan_version: int = Field(default=1, ge=1)
    goal: str
    app_package: str
    app_version_range: AppVersionRange | None = None
    steps: list[StepSpec] = Field(min_length=1)
    completion_check: Postcondition
    goal_post: Postcondition | None = None
    nav_graph_ref: str | None = None
    interstitials: list[ScreenSpec] = Field(default_factory=list)

    @field_validator("app_version_range", mode="before")
    @classmethod
    def _coerce_legacy_version_range(cls, value: object) -> object:
        return AppVersionRange.from_legacy(value) if isinstance(value, str) else value


GuidancePlan = Plan


class DeviceAppItem(BaseModel):
    model_config = ConfigDict(extra="ignore")

    label: str
    package_name: str = Field(
        validation_alias=AliasChoices("package_name", "packageName")
    )


class UtterancePayload(BaseModel):
    model_config = ConfigDict(extra="forbid")

    text: str
    detected_language: str | None = None
    stt_provider: str | None = None
    stt_latency_ms: int | None = None
    audio_seconds: float = 0.0
    device_apps: list[DeviceAppItem] = Field(default_factory=list)
    target_app_version_code: int | None = None


class ScreenChangedPayload(BaseModel):
    model_config = ConfigDict(extra="forbid")

    reason: str | None = None


class ControlPayload(BaseModel):
    model_config = ConfigDict(extra="forbid")

    command: Literal[
        "REPEAT", "SLOWER", "LOUDER", "STOP", "BACK", "YES", "NO", "DONE", "HELP"
    ]


class IdlePayload(BaseModel):
    model_config = ConfigDict(extra="forbid")

    seconds: int = Field(ge=0)


class SensitivePayload(BaseModel):
    model_config = ConfigDict(extra="forbid")

    entered: bool
    reason: str | None = None
    package: str | None = None


class EventErrorPayload(BaseModel):
    model_config = ConfigDict(extra="forbid")

    code: str
    detail: str | None = None


class TaskContext(BaseModel):
    model_config = ConfigDict(extra="forbid")

    current_step_id: str | None = None
    last_clicked_id: str | None = None


class Event(BaseModel):
    model_config = ConfigDict(extra="forbid")

    event_seq: int = Field(ge=1)
    type: Literal[
        "UTTERANCE", "SCREEN_CHANGED", "CONTROL", "USER_IDLE", "SENSITIVE", "ERROR"
    ]
    utterance: UtterancePayload | None = None
    screen: ScreenSnapshot | None = None
    screen_changed: ScreenChangedPayload | None = None
    control: ControlPayload | None = None
    idle: IdlePayload | None = None
    sensitive: SensitivePayload | None = None
    error: EventErrorPayload | None = None
    task_context: TaskContext | None = None


class HighlightSpec(BaseModel):
    model_config = ConfigDict(extra="forbid")

    style: str = "ring"
    arrow_from: str = "card"


class SpeakDirective(BaseModel):
    model_config = ConfigDict(extra="forbid")

    type: Literal["SPEAK"] = "SPEAK"
    speech_text: str
    caption_text: str


class ConfirmIntentDirective(BaseModel):
    model_config = ConfigDict(extra="forbid")

    type: Literal["CONFIRM_INTENT"] = "CONFIRM_INTENT"
    speech_text: str
    caption_text: str
    chips: list[str]


class AskDirective(BaseModel):
    model_config = ConfigDict(extra="forbid")

    type: Literal["ASK"] = "ASK"
    speech_text: str
    caption_text: str
    chips: list[str] = Field(default_factory=list)


class GuideStepDirective(BaseModel):
    model_config = ConfigDict(extra="forbid")

    type: Literal["GUIDE_STEP"] = "GUIDE_STEP"
    snapshot_id: str
    step_id: str
    step_index: int = Field(ge=1)
    step_total: int = Field(ge=1)
    target_id: str | None = None
    speech_text: str
    caption_text: str
    plan_version: int = Field(default=1, ge=1)
    highlight: HighlightSpec | None = None


class ScrollHintDirective(BaseModel):
    model_config = ConfigDict(extra="forbid")

    type: Literal["SCROLL_HINT"] = "SCROLL_HINT"
    direction: Literal["up", "down"]
    speech_text: str
    caption_text: str


class ProposeActionDirective(BaseModel):
    model_config = ConfigDict(extra="forbid")

    type: Literal["PROPOSE_ACTION"] = "PROPOSE_ACTION"
    action_type: Literal["OPEN_APP"] = "OPEN_APP"
    package: str
    speech_text: str
    caption_text: str


class HoldDirective(BaseModel):
    model_config = ConfigDict(extra="forbid")

    type: Literal["HOLD"] = "HOLD"
    reason: str
    speech_text: str
    caption_text: str


class CompleteDirective(BaseModel):
    model_config = ConfigDict(extra="forbid")

    type: Literal["COMPLETE"] = "COMPLETE"
    speech_text: str
    caption_text: str
    follow_up: str | None = None


class EndDirective(BaseModel):
    model_config = ConfigDict(extra="forbid")

    type: Literal["END"] = "END"
    speech_text: str
    caption_text: str
    summary: str = ""


Directive = (
    SpeakDirective
    | ConfirmIntentDirective
    | AskDirective
    | GuideStepDirective
    | ScrollHintDirective
    | ProposeActionDirective
    | HoldDirective
    | CompleteDirective
    | EndDirective
)


class EventResponse(BaseModel):
    model_config = ConfigDict(extra="forbid")

    event_seq: int = Field(ge=1)
    directive: Directive
    plan: Plan | None = None
    app_package: str | None = None
    high_level_plan: list[str] = Field(default_factory=list)
    live_agent_active: bool = False
    settings_action: str | None = None


class ErrorDetail(BaseModel):
    model_config = ConfigDict(extra="forbid")

    code: Literal[
        "INVALID_EVENT",
        "TOKEN_EXPIRED",
        "SESSION_NOT_FOUND",
        "STALE_EVENT",
        "RATE_LIMITED",
        "UPSTREAM_UNAVAILABLE",
    ]
    message: str
    retryable: bool


class ErrorBody(BaseModel):
    model_config = ConfigDict(extra="forbid")

    error: ErrorDetail


class Preferences(BaseModel):
    model_config = ConfigDict(extra="forbid")

    language: Literal["ta", "en", "hi", "ta_mixed"] = "ta_mixed"
    caption_script: Literal["tamil", "latin", "english"] = "tamil"
    speech_rate: float = Field(default=0.85, ge=0.5, le=1.5)
    guidance_mode: Literal["step_by_step"] = "step_by_step"
    echo_enabled: bool = True
    visual_fallback: bool = False
    share_contact_names: bool = False
    consent_trace: bool = False


class VoiceLimits(BaseModel):
    model_config = ConfigDict(extra="forbid")

    max_utterance_s: int = Field(ge=1)
    remaining_daily_s: int = Field(ge=0)


class VoiceToken(BaseModel):
    model_config = ConfigDict(extra="forbid")

    provider: str = "wispr"
    ws_url: str
    token: str
    expires_at: str
    languages: list[str]
    limits: VoiceLimits


class NavRegionHint(StrEnum):
    upper_half = "upper_half"
    lower_half = "lower_half"
    top_bar = "top_bar"
    bottom_bar = "bottom_bar"
    overflow_menu = "overflow_menu"


class SelectorKind(StrEnum):
    resource_id = "resource_id"
    text = "text"
    content_desc = "content_desc"
    class_name = "class_name"
    region_hint = "region_hint"
    index_among_siblings = "index_among_siblings"


class NavSource(StrEnum):
    recipe = "recipe"
    crawl = "crawl"
    live_trace = "live_trace"
    web_seed = "web_seed"
    human = "human"


class NavAction(StrEnum):
    click = "click"
    long_click = "long_click"


class NavEdgeStatus(StrEnum):
    active = "active"
    stale = "stale"
    candidate = "candidate"
    seed = "seed"


class NavApp(BaseModel):
    model_config = ConfigDict(extra="forbid")

    package: str = Field(min_length=1)
    display_name: str = Field(min_length=1)
    version_range: str = "*"
    oem: str = "generic"
    system_lang: str = "en"


class LocalizedText(BaseModel):
    model_config = ConfigDict(extra="forbid")

    en: str | None = None
    ta: str | None = None
    hi: str | None = None


class SelectorFallback(BaseModel):
    model_config = ConfigDict(extra="forbid")

    kind: SelectorKind
    value: str | None = None
    text: LocalizedText | None = None
    index: int | None = Field(default=None, ge=0)


class NavElement(BaseModel):
    model_config = ConfigDict(extra="forbid")

    resource_id: str | None = None
    text: LocalizedText = Field(default_factory=LocalizedText)
    content_desc: str | None = None
    class_name: str | None = None
    region_hint: NavRegionHint | None = None
    index_among_siblings: int | None = Field(default=None, ge=0)
    control_kind: str | None = None
    is_terminal: bool = False
    structural_only: bool = False
    selectors: list[SelectorFallback] = Field(default_factory=list)

    @model_validator(mode="after")
    def _populate_default_selectors(self) -> NavElement:
        if not self.selectors:
            chain: list[SelectorFallback] = []
            if self.resource_id:
                chain.append(
                    SelectorFallback(kind=SelectorKind.resource_id, value=self.resource_id)
                )
            if self.text.en or self.text.ta or self.text.hi:
                chain.append(
                    SelectorFallback(
                        kind=SelectorKind.text,
                        value=self.text.en or self.text.ta or self.text.hi,
                        text=self.text,
                    )
                )
            if self.content_desc:
                chain.append(
                    SelectorFallback(kind=SelectorKind.content_desc, value=self.content_desc)
                )
            if self.class_name:
                chain.append(
                    SelectorFallback(kind=SelectorKind.class_name, value=self.class_name)
                )
            if self.region_hint is not None:
                chain.append(
                    SelectorFallback(kind=SelectorKind.region_hint, value=self.region_hint.value)
                )
            if self.index_among_siblings is not None:
                chain.append(
                    SelectorFallback(
                        kind=SelectorKind.index_among_siblings,
                        index=self.index_among_siblings,
                    )
                )
            self.selectors = chain
        return self


TargetSelector = NavElement


class NavScreen(BaseModel):
    model_config = ConfigDict(extra="forbid")

    signature: str = Field(min_length=1)
    app: NavApp
    breadcrumb: str | None = None
    window_class: str | None = None
    is_sensitive: bool = False
    first_seen: str | None = None
    last_verified: str | None = None
    source: NavSource = NavSource.crawl
    elements: list[NavElement] = Field(default_factory=list)


class NavEdge(BaseModel):
    model_config = ConfigDict(extra="forbid")

    app: NavApp
    from_signature: str = Field(min_length=1)
    to_signature: str = Field(min_length=1)
    target: NavElement
    action: NavAction = NavAction.click
    source: NavSource
    verified_count: int = Field(default=1, ge=0)
    fail_count: int = Field(default=0, ge=0)
    last_verified: str | None = None
    status: NavEdgeStatus = NavEdgeStatus.active
    step_caption: str | None = None
    speech_text: str | None = None
    locale_independent: bool = False


class NavDescriptions(BaseModel):
    model_config = ConfigDict(extra="forbid")

    en: list[str] = Field(default_factory=list)
    ta: list[str] = Field(default_factory=list)
    hi: list[str] = Field(default_factory=list)
    ta_roman: list[str] = Field(default_factory=list)
    hi_roman: list[str] = Field(default_factory=list)


class NavDestination(BaseModel):
    model_config = ConfigDict(extra="forbid")

    id: str = Field(min_length=1)
    app: NavApp
    screen_signature: str = Field(min_length=1)
    target_control: NavElement | None = None
    breadcrumb: str = Field(min_length=1)
    descriptions: NavDescriptions
    sensitive: bool = False
    source: NavSource = NavSource.recipe
    needs_review: bool = False
    status: str = "active"
    evidence: str = "recipe"


class NavGraphNode(BaseModel):
    model_config = ConfigDict(extra="forbid")

    signature: str
    screen_spec: ScreenSpec
    breadcrumb: str | None = None
    is_terminal: bool = False


class NavGraphEdge(BaseModel):
    model_config = ConfigDict(extra="forbid")

    from_signature: str
    to_signature: str
    target: TargetSpec
    action: StepAction = StepAction.TAP
    instructions: dict[str, str] = Field(default_factory=dict)
    cost: float = 1.0


class NavGraphSubset(BaseModel):
    model_config = ConfigDict(extra="forbid")

    package: str
    version_range: str = "*"
    nodes: list[NavGraphNode] = Field(default_factory=list)
    edges: list[NavGraphEdge] = Field(default_factory=list)


class ScreenDiff(BaseModel):
    model_config = ConfigDict(extra="forbid")

    base_snapshot_id: str = Field(min_length=1)
    snapshot_id: str = Field(min_length=1)
    package: str = Field(min_length=1)
    screen_signature: str | None = None
    keyboard_visible: bool = False
    sensitive: bool = False
    truncated: bool = False
    added: list[Element] = Field(default_factory=list)
    updated: list[Element] = Field(default_factory=list)
    removed_ids: list[str] = Field(default_factory=list)


class StreamUtteranceMsg(BaseModel):
    model_config = ConfigDict(extra="forbid")

    type: Literal["utterance"] = "utterance"
    seq: int = Field(ge=1)
    text: str
    detected_language: str | None = None
    stt_provider: str | None = None
    stt_latency_ms: int | None = None
    audio_seconds: float = 0.0
    screen: ScreenSnapshot | None = None


class StreamScreenSnapshotMsg(BaseModel):
    model_config = ConfigDict(extra="forbid")

    type: Literal["screen_snapshot"] = "screen_snapshot"
    seq: int = Field(ge=1)
    screen: ScreenSnapshot
    step_id: str | None = None
    plan_ahead: bool = False


class StreamScreenDiffMsg(BaseModel):
    model_config = ConfigDict(extra="forbid")

    type: Literal["screen_diff"] = "screen_diff"
    seq: int = Field(ge=1)
    diff: ScreenDiff
    step_id: str | None = None
    plan_ahead: bool = False


class StreamTapObservedMsg(BaseModel):
    model_config = ConfigDict(extra="forbid")

    type: Literal["tap_observed"] = "tap_observed"
    seq: int = Field(ge=1)
    step_id: str | None = None
    element_id: str | None = None
    screen_signature: str | None = None
    snapshot_id: str | None = None


class StreamStepDirectiveMsg(BaseModel):
    model_config = ConfigDict(extra="forbid")

    type: Literal["step_directive"] = "step_directive"
    seq: int = Field(ge=0)
    directive: Directive


class StreamPlanMsg(BaseModel):
    model_config = ConfigDict(extra="forbid")

    type: Literal["plan"] = "plan"
    seq: int = Field(ge=0)
    plan: Plan
    directive: Directive | None = None


class StreamSpeakMsg(BaseModel):
    model_config = ConfigDict(extra="forbid")

    type: Literal["speak"] = "speak"
    seq: int = Field(ge=0)
    speech_text: str
    caption_text: str
    chips: list[str] = Field(default_factory=list)


class StreamHaltMsg(BaseModel):
    model_config = ConfigDict(extra="forbid")

    type: Literal["halt"] = "halt"
    seq: int = Field(ge=0)
    reason: str
    speech_text: str
    caption_text: str


class StreamAckMsg(BaseModel):
    model_config = ConfigDict(extra="forbid")

    type: Literal["ack"] = "ack"
    seq: int = Field(ge=0)
    ack_seq: int = Field(ge=0)
    resumed: bool = False
    session_id: str | None = None


class StreamErrorMsg(BaseModel):
    model_config = ConfigDict(extra="forbid")

    type: Literal["error"] = "error"
    seq: int = Field(ge=0)
    code: str
    message: str
    retryable: bool = False


StreamClientMessage = (
    StreamUtteranceMsg
    | StreamScreenSnapshotMsg
    | StreamScreenDiffMsg
    | StreamTapObservedMsg
)

StreamServerMessage = (
    StreamStepDirectiveMsg
    | StreamPlanMsg
    | StreamSpeakMsg
    | StreamHaltMsg
    | StreamAckMsg
    | StreamErrorMsg
)


PostconditionAnyOf.model_rebuild()
StepSpec.model_rebuild()
Plan.model_rebuild()
StreamPlanMsg.model_rebuild()
'''

KT_CONTENT = '''// Generated from docs/schemas/*.json by scripts/gen_models.py.
// DO NOT HAND-EDIT.
package ai.saarthi.net.model

import org.json.JSONArray
import org.json.JSONObject

/**
 * Returns the string at [key], or null when the key is absent, JSON null, or blank.
 * Android's org.json returns the literal "null" from optString() for JSON null,
 * unlike the reference org.json used in JVM unit tests, so never use optString() for nullable fields.
 */
fun JSONObject.optStringOrNull(key: String): String? {
    if (!has(key) || isNull(key)) return null
    val value = optString(key, "")
    return value.takeIf { it.isNotEmpty() && it != "null" }
}

data class ElementDto(
    val id: String,
    val role: String,
    val text: String? = null,
    val desc: String? = null,
    val viewId: String? = null,
    val clickable: Boolean,
    val scrollable: Boolean = false,
    val clickableAncestorId: String? = null,
    val checked: Boolean? = null,
    val visible: Boolean,
    val region: String,
    val boundsNorm: List<Double>,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("role", role)
        put("text", text ?: JSONObject.NULL)
        put("desc", desc ?: JSONObject.NULL)
        put("view_id", viewId ?: JSONObject.NULL)
        put("clickable", clickable)
        put("scrollable", scrollable)
        put("clickable_ancestor_id", clickableAncestorId ?: JSONObject.NULL)
        put("checked", checked ?: JSONObject.NULL)
        put("visible", visible)
        put("region", region)
        put("bounds_norm", JSONArray(boundsNorm))
    }
}

data class ScreenSnapshotDto(
    val snapshotId: String,
    val packageName: String,
    val windowClass: String? = null,
    val activityHint: String? = null,
    val screenSignature: String? = null,
    val uiLocaleGuess: String? = null,
    val keyboardVisible: Boolean = false,
    val sensitive: Boolean = false,
    val truncated: Boolean = false,
    val canScrollDown: Boolean = false,
    val elements: List<ElementDto> = emptyList(),
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("snapshot_id", snapshotId)
        put("package", packageName)
        put("window_class", windowClass ?: JSONObject.NULL)
        put("activity_hint", activityHint ?: JSONObject.NULL)
        put("screen_signature", screenSignature ?: JSONObject.NULL)
        put("ui_locale_guess", uiLocaleGuess ?: JSONObject.NULL)
        put("keyboard_visible", keyboardVisible)
        put("sensitive", sensitive)
        put("truncated", truncated)
        put("can_scroll_down", canScrollDown)
        put("elements", JSONArray(elements.map { it.toJson() }))
    }
}

enum class WindowKind {
    APPLICATION, DIALOG, POPUP_MENU, BOTTOM_SHEET, SYSTEM, ANY;

    companion object {
        fun fromString(raw: String?): WindowKind =
            values().firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: ANY
    }
}

enum class StepAction {
    TAP, LONG_PRESS, SCROLL_TO_FIND, TYPE_TEXT, TOGGLE, SWIPE;

    companion object {
        fun fromString(raw: String?): StepAction =
            values().firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: TAP
    }
}

enum class ScrollHint {
    UP, DOWN, NONE;

    companion object {
        fun fromString(raw: String?): ScrollHint =
            values().firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: NONE
    }
}

data class NodeMatcherDto(
    val resourceId: String? = null,
    val textAny: List<String> = emptyList(),
    val descAny: List<String> = emptyList(),
    val classAny: List<String> = emptyList(),
    val role: String? = null,
    val checked: Boolean? = null,
    val enabled: Boolean? = null,
) {
    companion object {
        fun fromJson(obj: JSONObject?): NodeMatcherDto? {
            if (obj == null) return null
            return NodeMatcherDto(
                resourceId = obj.optStringOrNull("resource_id"),
                textAny = jsonStrList(obj.optJSONArray("text_any")),
                descAny = jsonStrList(obj.optJSONArray("desc_any")),
                classAny = jsonStrList(obj.optJSONArray("class_any")),
                role = obj.optStringOrNull("role"),
                checked = if (obj.has("checked") && !obj.isNull("checked")) obj.optBoolean("checked") else null,
                enabled = if (obj.has("enabled") && !obj.isNull("enabled")) obj.optBoolean("enabled") else null,
            )
        }

        private fun jsonStrList(arr: JSONArray?): List<String> =
            if (arr == null) emptyList() else (0 until arr.length()).mapNotNull { arr.optString(it, "").takeIf { s -> s.isNotEmpty() } }
    }
}

data class ScreenSpecDto(
    val packageName: String? = null,
    val windowKind: WindowKind = WindowKind.ANY,
    val activityHint: String? = null,
    val titleAny: List<String> = emptyList(),
    val mustHave: List<NodeMatcherDto> = emptyList(),
    val mustNotHave: List<NodeMatcherDto> = emptyList(),
    val fingerprint: List<String> = emptyList(),
    val minScore: Float? = null,
) {
    companion object {
        fun fromJson(obj: JSONObject?): ScreenSpecDto? {
            if (obj == null) return null
            val mustHaveArr = obj.optJSONArray("must_have")
            val mustNotHaveArr = obj.optJSONArray("must_not_have")
            return ScreenSpecDto(
                packageName = obj.optStringOrNull("package"),
                windowKind = WindowKind.fromString(obj.optString("window_kind", "ANY")),
                activityHint = obj.optStringOrNull("activity_hint"),
                titleAny = jsonStrList(obj.optJSONArray("title_any")),
                mustHave = if (mustHaveArr == null) emptyList() else (0 until mustHaveArr.length()).mapNotNull { NodeMatcherDto.fromJson(mustHaveArr.optJSONObject(it)) },
                mustNotHave = if (mustNotHaveArr == null) emptyList() else (0 until mustNotHaveArr.length()).mapNotNull { NodeMatcherDto.fromJson(mustNotHaveArr.optJSONObject(it)) },
                fingerprint = jsonStrList(obj.optJSONArray("fingerprint")),
                minScore = if (obj.has("min_score") && !obj.isNull("min_score")) obj.optDouble("min_score").toFloat() else null,
            )
        }

        private fun jsonStrList(arr: JSONArray?): List<String> =
            if (arr == null) emptyList() else (0 until arr.length()).mapNotNull { arr.optString(it, "").takeIf { s -> s.isNotEmpty() } }
    }
}

data class TargetContextDto(
    val ancestorResourceId: String? = null,
    val ancestorClass: String? = null,
    val siblingTextAny: List<String> = emptyList(),
) {
    companion object {
        fun fromJson(obj: JSONObject?): TargetContextDto? {
            if (obj == null) return null
            val sibArr = obj.optJSONArray("sibling_text_any")
            return TargetContextDto(
                ancestorResourceId = obj.optStringOrNull("ancestor_resource_id"),
                ancestorClass = obj.optStringOrNull("ancestor_class"),
                siblingTextAny = if (sibArr == null) emptyList() else (0 until sibArr.length()).mapNotNull { sibArr.optString(it, "").takeIf { s -> s.isNotEmpty() } },
            )
        }
    }
}

data class StepTimeoutsDto(
    val settleMs: Long? = null,
    val slowMs: Long? = null,
) {
    companion object {
        fun fromJson(obj: JSONObject?): StepTimeoutsDto? {
            if (obj == null) return null
            return StepTimeoutsDto(
                settleMs = if (obj.has("settle_ms") && !obj.isNull("settle_ms")) obj.optLong("settle_ms") else null,
                slowMs = if (obj.has("slow_ms") && !obj.isNull("slow_ms")) obj.optLong("slow_ms") else null,
            )
        }
    }
}

data class TargetSpecDto(
    val labels: List<String> = emptyList(),
    val oemLabels: Map<String, List<String>> = emptyMap(),
    val viewIdHints: List<String> = emptyList(),
    val roles: List<String> = emptyList(),
    val regionHint: String? = null,
    val packageName: String? = null,
    val resourceId: String? = null,
    val textAny: List<String> = emptyList(),
    val descAny: List<String> = emptyList(),
    val classAny: List<String> = emptyList(),
    val role: String? = null,
    val checked: Boolean? = null,
    val enabled: Boolean? = null,
    val positionPrior: String? = null,
    val context: TargetContextDto? = null,
    val scrollHint: ScrollHint = ScrollHint.NONE,
) {
    companion object {
        fun fromJson(obj: JSONObject?): TargetSpecDto {
            if (obj == null) return TargetSpecDto()
            val labels = jsonStrList(obj.optJSONArray("labels"))
            val oemLabels = jsonStrListMap(obj.optJSONObject("oem_labels"))
            val textAny = jsonStrList(obj.optJSONArray("text_any"))
            val descAny = jsonStrList(obj.optJSONArray("desc_any"))
            val resourceId = obj.optStringOrNull("resource_id")
            val viewIdHints = jsonStrList(obj.optJSONArray("view_id_hints"))
            val mergedLabels = (labels + textAny + descAny).distinct()
            val mergedHints = (if (resourceId != null) listOf(resourceId) else emptyList()) + viewIdHints
            val roleSingle = obj.optStringOrNull("role")
            val roles = jsonStrList(obj.optJSONArray("roles"))
            val mergedRoles = (roles + listOfNotNull(roleSingle)).distinct()
            val regionHint = obj.optStringOrNull("region_hint")
                ?: obj.optStringOrNull("position_prior")
            return TargetSpecDto(
                labels = mergedLabels,
                oemLabels = oemLabels,
                viewIdHints = mergedHints.distinct(),
                roles = mergedRoles,
                regionHint = regionHint,
                packageName = obj.optStringOrNull("package"),
                resourceId = resourceId,
                textAny = textAny,
                descAny = descAny,
                classAny = jsonStrList(obj.optJSONArray("class_any")),
                role = roleSingle,
                checked = if (obj.has("checked") && !obj.isNull("checked")) obj.optBoolean("checked") else null,
                enabled = if (obj.has("enabled") && !obj.isNull("enabled")) obj.optBoolean("enabled") else null,
                positionPrior = obj.optStringOrNull("position_prior"),
                context = TargetContextDto.fromJson(obj.optJSONObject("context")),
                scrollHint = ScrollHint.fromString(obj.optString("scroll_hint", "NONE")),
            )
        }

        private fun jsonStrList(arr: JSONArray?): List<String> =
            if (arr == null) emptyList() else (0 until arr.length()).mapNotNull { arr.optString(it, "").takeIf { s -> s.isNotEmpty() } }

        private fun jsonStrListMap(obj: JSONObject?): Map<String, List<String>> {
            if (obj == null) return emptyMap()
            val out = LinkedHashMap<String, List<String>>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val vals = jsonStrList(obj.optJSONArray(k))
                if (k.isNotBlank() && vals.isNotEmpty()) {
                    out[k.lowercase()] = vals
                }
            }
            return out
        }
    }
}

data class NavGraphNodeDto(
    val signature: String,
    val screenSpec: ScreenSpecDto,
    val breadcrumb: String? = null,
    val isTerminal: Boolean = false,
)

data class NavGraphEdgeDto(
    val fromSignature: String,
    val toSignature: String,
    val target: TargetSpecDto,
    val action: StepAction = StepAction.TAP,
    val instructions: Map<String, String> = emptyMap(),
    val cost: Double = 1.0,
)

data class NavGraphSubsetDto(
    val packageName: String,
    val versionRange: String = "*",
    val nodes: List<NavGraphNodeDto> = emptyList(),
    val edges: List<NavGraphEdgeDto> = emptyList(),
) {
    companion object {
        fun fromJson(obj: JSONObject): NavGraphSubsetDto {
            val nodesArr = obj.optJSONArray("nodes")
            val edgesArr = obj.optJSONArray("edges")
            val nodes = if (nodesArr == null) emptyList() else (0 until nodesArr.length()).mapNotNull { i ->
                val n = nodesArr.optJSONObject(i) ?: return@mapNotNull null
                val spec = ScreenSpecDto.fromJson(n.optJSONObject("screen_spec")) ?: ScreenSpecDto()
                NavGraphNodeDto(
                    signature = n.optString("signature", ""),
                    screenSpec = spec,
                    breadcrumb = n.optStringOrNull("breadcrumb"),
                    isTerminal = n.optBoolean("is_terminal", false),
                )
            }
            val edges = if (edgesArr == null) emptyList() else (0 until edgesArr.length()).mapNotNull { i ->
                val e = edgesArr.optJSONObject(i) ?: return@mapNotNull null
                val instrObj = e.optJSONObject("instructions")
                val instrMap = mutableMapOf<String, String>()
                instrObj?.keys()?.forEach { k -> instrMap[k] = instrObj.optString(k, "") }
                NavGraphEdgeDto(
                    fromSignature = e.optString("from_signature", ""),
                    toSignature = e.optString("to_signature", ""),
                    target = TargetSpecDto.fromJson(e.optJSONObject("target")),
                    action = StepAction.fromString(e.optString("action", "TAP")),
                    instructions = instrMap,
                    cost = e.optDouble("cost", 1.0),
                )
            }
            return NavGraphSubsetDto(
                packageName = obj.optString("package", ""),
                versionRange = obj.optString("version_range", "*"),
                nodes = nodes,
                edges = edges,
            )
        }
    }
}

data class AssistSpecDto(
    val type: String = "OPEN_APP",
    val packageName: String,
)

sealed class DirectiveDto {
    abstract val type: String
    abstract val speechText: String
    abstract val captionText: String

    data class Speak(
        override val speechText: String,
        override val captionText: String,
    ) : DirectiveDto() {
        override val type: String = "SPEAK"
    }

    data class ConfirmIntent(
        override val speechText: String,
        override val captionText: String,
        val chips: List<String>,
    ) : DirectiveDto() {
        override val type: String = "CONFIRM_INTENT"
    }

    data class Ask(
        override val speechText: String,
        override val captionText: String,
        val chips: List<String> = emptyList(),
    ) : DirectiveDto() {
        override val type: String = "ASK"
    }

    data class GuideStep(
        val snapshotId: String,
        val stepId: String,
        val stepIndex: Int,
        val stepTotal: Int,
        val targetId: String? = null,
        override val speechText: String,
        override val captionText: String,
        val planVersion: Int = 1,
    ) : DirectiveDto() {
        override val type: String = "GUIDE_STEP"
    }

    data class ScrollHint(
        val direction: String,
        override val speechText: String,
        override val captionText: String,
    ) : DirectiveDto() {
        override val type: String = "SCROLL_HINT"
    }

    data class ProposeAction(
        val actionType: String,
        val packageName: String,
        override val speechText: String,
        override val captionText: String,
    ) : DirectiveDto() {
        override val type: String = "PROPOSE_ACTION"
    }

    data class Hold(
        val reason: String,
        override val speechText: String,
        override val captionText: String,
    ) : DirectiveDto() {
        override val type: String = "HOLD"
    }

    data class Complete(
        override val speechText: String,
        override val captionText: String,
        val followUp: String? = null,
    ) : DirectiveDto() {
        override val type: String = "COMPLETE"
    }

    data class End(
        override val speechText: String,
        override val captionText: String,
        val summary: String = "",
    ) : DirectiveDto() {
        override val type: String = "END"
    }

    companion object {
        fun fromJson(obj: JSONObject): DirectiveDto {
            val type = obj.getString("type")
            val speech = obj.getString("speech_text")
            val caption = obj.getString("caption_text")
            return when (type) {
                "SPEAK" -> Speak(speech, caption)
                "CONFIRM_INTENT" -> ConfirmIntent(
                    speech, caption, jsonList(obj.getJSONArray("chips"))
                )
                "ASK" -> Ask(
                    speech, caption,
                    if (obj.has("chips") && !obj.isNull("chips")) jsonList(obj.getJSONArray("chips")) else emptyList()
                )
                "GUIDE_STEP" -> GuideStep(
                    snapshotId = obj.getString("snapshot_id"),
                    stepId = obj.getString("step_id"),
                    stepIndex = obj.getInt("step_index"),
                    stepTotal = obj.getInt("step_total"),
                    targetId = if (obj.isNull("target_id")) null else obj.optString("target_id", ""),
                    speechText = speech,
                    captionText = caption,
                    planVersion = obj.optInt("plan_version", 1),
                )
                "SCROLL_HINT" -> ScrollHint(obj.getString("direction"), speech, caption)
                "PROPOSE_ACTION" -> ProposeAction(
                    obj.getString("action_type"), obj.getString("package"), speech, caption
                )
                "HOLD" -> Hold(obj.getString("reason"), speech, caption)
                "COMPLETE" -> Complete(
                    speech, caption,
                    if (obj.isNull("follow_up")) null else obj.optString("follow_up", "")
                )
                "END" -> End(speech, caption, obj.optString("summary", ""))
                else -> throw IllegalArgumentException("Unknown directive type: $type")
            }
        }

        private fun jsonList(arr: JSONArray): List<String> =
            (0 until arr.length()).map { arr.getString(it) }
    }
}

data class PreferencesDto(
    val language: String = "ta_mixed",
    val captionScript: String = "tamil",
    val speechRate: Double = 0.85,
    val guidanceMode: String = "step_by_step",
    val echoEnabled: Boolean = true,
    val visualFallback: Boolean = false,
    val shareContactNames: Boolean = false,
    val consentTrace: Boolean = false,
)

data class VoiceLimitsDto(
    val maxUtteranceS: Int,
    val remainingDailyS: Int,
)

data class VoiceTokenDto(
    val provider: String = "wispr",
    val wsUrl: String,
    val token: String,
    val expiresAt: String,
    val languages: List<String>,
    val limits: VoiceLimitsDto,
)

data class ErrorDetailDto(
    val code: String,
    val message: String,
    val retryable: Boolean,
)

data class NavAppDto(
    val packageName: String,
    val displayName: String,
    val versionRange: String = "*",
    val oem: String = "generic",
    val systemLang: String = "en",
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("package", packageName)
        put("display_name", displayName)
        put("version_range", versionRange)
        put("oem", oem)
        put("system_lang", systemLang)
    }
}

data class LocalizedTextDto(
    val en: String? = null,
    val ta: String? = null,
    val hi: String? = null,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("en", en ?: JSONObject.NULL)
        put("ta", ta ?: JSONObject.NULL)
        put("hi", hi ?: JSONObject.NULL)
    }
}

data class SelectorFallbackDto(
    val kind: String,
    val value: String? = null,
    val text: LocalizedTextDto? = null,
    val index: Int? = null,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("kind", kind)
        put("value", value ?: JSONObject.NULL)
        put("text", text?.toJson() ?: JSONObject.NULL)
        put("index", index ?: JSONObject.NULL)
    }
}

data class NavElementDto(
    val resourceId: String? = null,
    val text: LocalizedTextDto = LocalizedTextDto(),
    val contentDesc: String? = null,
    val className: String? = null,
    val regionHint: String? = null,
    val indexAmongSiblings: Int? = null,
    val controlKind: String? = null,
    val isTerminal: Boolean = false,
    val structuralOnly: Boolean = false,
    val selectors: List<SelectorFallbackDto> = emptyList(),
) {
    fun orderedSelectors(): List<SelectorFallbackDto> {
        if (selectors.isNotEmpty()) return selectors
        return buildList {
            if (!resourceId.isNullOrBlank()) {
                add(SelectorFallbackDto(kind = "resource_id", value = resourceId))
            }
            if (!text.en.isNullOrBlank() || !text.ta.isNullOrBlank() || !text.hi.isNullOrBlank()) {
                add(SelectorFallbackDto(kind = "text", value = text.en ?: text.ta ?: text.hi, text = text))
            }
            if (!contentDesc.isNullOrBlank()) {
                add(SelectorFallbackDto(kind = "content_desc", value = contentDesc))
            }
            if (!className.isNullOrBlank()) {
                add(SelectorFallbackDto(kind = "class_name", value = className))
            }
            if (!regionHint.isNullOrBlank()) {
                add(SelectorFallbackDto(kind = "region_hint", value = regionHint))
            }
            if (indexAmongSiblings != null) {
                add(SelectorFallbackDto(kind = "index_among_siblings", index = indexAmongSiblings))
            }
        }
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("resource_id", resourceId ?: JSONObject.NULL)
        put("text", text.toJson())
        put("content_desc", contentDesc ?: JSONObject.NULL)
        put("class_name", className ?: JSONObject.NULL)
        put("region_hint", regionHint ?: JSONObject.NULL)
        put("index_among_siblings", indexAmongSiblings ?: JSONObject.NULL)
        put("control_kind", controlKind ?: JSONObject.NULL)
        put("is_terminal", isTerminal)
        put("structural_only", structuralOnly)
        put("selectors", JSONArray(orderedSelectors().map { it.toJson() }))
    }
}

typealias TargetSelectorDto = NavElementDto

data class NavScreenDto(
    val signature: String,
    val app: NavAppDto,
    val breadcrumb: String? = null,
    val windowClass: String? = null,
    val isSensitive: Boolean = false,
    val firstSeen: String? = null,
    val lastVerified: String? = null,
    val source: String = "crawl",
    val elements: List<NavElementDto> = emptyList(),
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("signature", signature)
        put("app", app.toJson())
        put("breadcrumb", breadcrumb ?: JSONObject.NULL)
        put("window_class", windowClass ?: JSONObject.NULL)
        put("is_sensitive", isSensitive)
        put("first_seen", firstSeen ?: JSONObject.NULL)
        put("last_verified", lastVerified ?: JSONObject.NULL)
        put("source", source)
        put("elements", JSONArray(elements.map { it.toJson() }))
    }
}

data class NavEdgeDto(
    val app: NavAppDto,
    val fromSignature: String,
    val toSignature: String,
    val target: NavElementDto,
    val action: String = "click",
    val source: String = "crawl",
    val verifiedCount: Int = 1,
    val failCount: Int = 0,
    val lastVerified: String? = null,
    val status: String = "active",
    val stepCaption: String? = null,
    val speechText: String? = null,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("app", app.toJson())
        put("from_signature", fromSignature)
        put("to_signature", toSignature)
        put("target", target.toJson())
        put("action", action)
        put("source", source)
        put("verified_count", verifiedCount)
        put("fail_count", failCount)
        put("last_verified", lastVerified ?: JSONObject.NULL)
        put("status", status)
        put("step_caption", stepCaption ?: JSONObject.NULL)
        put("speech_text", speechText ?: JSONObject.NULL)
    }
}

data class NavDescriptionsDto(
    val en: List<String> = emptyList(),
    val ta: List<String> = emptyList(),
    val hi: List<String> = emptyList(),
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("en", JSONArray(en))
        put("ta", JSONArray(ta))
        put("hi", JSONArray(hi))
    }
}

data class NavDestinationDto(
    val id: String,
    val app: NavAppDto,
    val screenSignature: String,
    val targetControl: NavElementDto? = null,
    val breadcrumb: String,
    val descriptions: NavDescriptionsDto,
    val sensitive: Boolean = false,
    val source: String = "crawl",
    val needsReview: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("app", app.toJson())
        put("screen_signature", screenSignature)
        put("target_control", targetControl?.toJson() ?: JSONObject.NULL)
        put("breadcrumb", breadcrumb)
        put("descriptions", descriptions.toJson())
        put("sensitive", sensitive)
        put("source", source)
        put("needs_review", needsReview)
    }
}

data class ScreenDiffDto(
    val baseSnapshotId: String,
    val snapshotId: String,
    val packageName: String,
    val screenSignature: String? = null,
    val keyboardVisible: Boolean = false,
    val sensitive: Boolean = false,
    val truncated: Boolean = false,
    val added: List<ElementDto> = emptyList(),
    val updated: List<ElementDto> = emptyList(),
    val removedIds: List<String> = emptyList(),
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("base_snapshot_id", baseSnapshotId)
        put("snapshot_id", snapshotId)
        put("package", packageName)
        put("screen_signature", screenSignature ?: JSONObject.NULL)
        put("keyboard_visible", keyboardVisible)
        put("sensitive", sensitive)
        put("truncated", truncated)
        put("added", JSONArray(added.map { it.toJson() }))
        put("updated", JSONArray(updated.map { it.toJson() }))
        put("removed_ids", JSONArray(removedIds))
    }
}

sealed class StreamMessageDto {
    abstract val type: String
    abstract val seq: Int

    data class Utterance(
        override val seq: Int,
        val text: String,
        val detectedLanguage: String? = null,
        val sttProvider: String? = null,
        val sttLatencyMs: Int? = null,
        val audioSeconds: Double = 0.0,
        val screen: ScreenSnapshotDto? = null,
    ) : StreamMessageDto() {
        override val type: String = "utterance"
        fun toJson(): JSONObject = JSONObject().apply {
            put("type", type)
            put("seq", seq)
            put("text", text)
            put("detected_language", detectedLanguage ?: JSONObject.NULL)
            put("stt_provider", sttProvider ?: JSONObject.NULL)
            put("stt_latency_ms", sttLatencyMs ?: JSONObject.NULL)
            put("audio_seconds", audioSeconds)
            put("screen", screen?.toJson() ?: JSONObject.NULL)
        }
    }

    data class ScreenSnapshotMsg(
        override val seq: Int,
        val screen: ScreenSnapshotDto,
        val stepId: String? = null,
        val planAhead: Boolean = false,
    ) : StreamMessageDto() {
        override val type: String = "screen_snapshot"
        fun toJson(): JSONObject = JSONObject().apply {
            put("type", type)
            put("seq", seq)
            put("screen", screen.toJson())
            put("step_id", stepId ?: JSONObject.NULL)
            put("plan_ahead", planAhead)
        }
    }

    data class ScreenDiffMsg(
        override val seq: Int,
        val diff: ScreenDiffDto,
        val stepId: String? = null,
        val planAhead: Boolean = false,
    ) : StreamMessageDto() {
        override val type: String = "screen_diff"
        fun toJson(): JSONObject = JSONObject().apply {
            put("type", type)
            put("seq", seq)
            put("diff", diff.toJson())
            put("step_id", stepId ?: JSONObject.NULL)
            put("plan_ahead", planAhead)
        }
    }

    data class TapObserved(
        override val seq: Int,
        val stepId: String? = null,
        val elementId: String? = null,
        val screenSignature: String? = null,
        val snapshotId: String? = null,
    ) : StreamMessageDto() {
        override val type: String = "tap_observed"
        fun toJson(): JSONObject = JSONObject().apply {
            put("type", type)
            put("seq", seq)
            put("step_id", stepId ?: JSONObject.NULL)
            put("element_id", elementId ?: JSONObject.NULL)
            put("screen_signature", screenSignature ?: JSONObject.NULL)
            put("snapshot_id", snapshotId ?: JSONObject.NULL)
        }
    }

    data class StepDirective(
        override val seq: Int,
        val directive: DirectiveDto,
    ) : StreamMessageDto() {
        override val type: String = "step_directive"
    }

    data class PlanMsg(
        override val seq: Int,
        val planJson: JSONObject,
        val directive: DirectiveDto? = null,
    ) : StreamMessageDto() {
        override val type: String = "plan"
    }

    data class Speak(
        override val seq: Int,
        val speechText: String,
        val captionText: String,
        val chips: List<String> = emptyList(),
    ) : StreamMessageDto() {
        override val type: String = "speak"
    }

    data class Halt(
        override val seq: Int,
        val reason: String,
        val speechText: String,
        val captionText: String,
    ) : StreamMessageDto() {
        override val type: String = "halt"
    }

    data class Ack(
        override val seq: Int,
        val ackSeq: Int,
        val resumed: Boolean = false,
        val sessionId: String? = null,
    ) : StreamMessageDto() {
        override val type: String = "ack"
    }

    data class Error(
        override val seq: Int,
        val code: String,
        val message: String,
        val retryable: Boolean = false,
    ) : StreamMessageDto() {
        override val type: String = "error"
    }

    companion object {
        fun fromJson(obj: JSONObject): StreamMessageDto {
            val seq = obj.optInt("seq", 0)
            return when (obj.getString("type")) {
                "step_directive" -> StepDirective(
                    seq = seq,
                    directive = DirectiveDto.fromJson(obj.getJSONObject("directive")),
                )
                "plan" -> PlanMsg(
                    seq = seq,
                    planJson = obj.getJSONObject("plan"),
                    directive = obj.optJSONObject("directive")?.let { DirectiveDto.fromJson(it) },
                )
                "speak" -> {
                    val chipsArr = obj.optJSONArray("chips")
                    val chips = if (chipsArr != null) {
                        (0 until chipsArr.length()).map { chipsArr.getString(it) }
                    } else emptyList()
                    Speak(
                        seq = seq,
                        speechText = obj.getString("speech_text"),
                        captionText = obj.getString("caption_text"),
                        chips = chips,
                    )
                }
                "halt" -> Halt(
                    seq = seq,
                    reason = obj.getString("reason"),
                    speechText = obj.getString("speech_text"),
                    captionText = obj.getString("caption_text"),
                )
                "ack" -> Ack(
                    seq = seq,
                    ackSeq = obj.optInt("ack_seq", 0),
                    resumed = obj.optBoolean("resumed", false),
                    sessionId = obj.optString("session_id").ifBlank { null },
                )
                "error" -> Error(
                    seq = seq,
                    code = obj.optString("code", "UNKNOWN"),
                    message = obj.optString("message", ""),
                    retryable = obj.optBoolean("retryable", false),
                )
                else -> Error(
                    seq = seq,
                    code = "UNSUPPORTED_MESSAGE",
                    message = "Unknown stream message type",
                    retryable = false,
                )
            }
        }
    }
}
'''


def main() -> None:
    PY_OUT.parent.mkdir(parents=True, exist_ok=True)
    PY_OUT.write_text(PY_CONTENT.strip() + "\n", encoding="utf-8")
    KT_OUT.parent.mkdir(parents=True, exist_ok=True)
    KT_OUT.write_text(KT_CONTENT.strip() + "\n", encoding="utf-8")
    print(f"Generated {PY_OUT}")
    print(f"Generated {KT_OUT}")


if __name__ == "__main__":
    main()
