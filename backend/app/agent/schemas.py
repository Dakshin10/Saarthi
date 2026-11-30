"""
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
