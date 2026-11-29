"""Session state for LangGraph checkpointing (04 §3)."""
from __future__ import annotations

from typing import Any, Literal

from pydantic import BaseModel, Field

from app.agent.schemas import Preferences


class SessionState(BaseModel):
    """Per-session state carried through the LangGraph graph."""

    session_id: str = ""
    install_id: str = ""
    prefs: Preferences = Field(default_factory=Preferences)
    phase: Literal[
        "idle", "confirming", "guiding", "recovering", "hold", "done"
    ] = "idle"
    event_type: str = "UTTERANCE"
    transcript: str | None = None
    snapshot: dict[str, Any] | None = None  # RedactedSnapshot dict
    last_snapshot: dict[str, Any] | None = None
    intent_class: str | None = None
    app: str | None = None
    goal: str | None = None
    plan: dict[str, Any] | None = None
    plan_version: int = 1
    plan_ahead: bool = False
    plan_confidence: float = 0.0
    plan_layer: str = ""
    current_step: int = 0
    failures_this_step: int = 0
    replans: int = 0
    directive_count: int = 0
    gemini_calls: int = 0
    is_sensitive: bool = False
    sensitive_reason: str | None = None
    control_command: str | None = None
    last_clicked_id: str | None = None
    directive: dict[str, Any] | None = None
    turns: list[dict[str, str]] = Field(default_factory=list)
    recipe_stale: bool = False
    oem: str | None = None
    device_model: str | None = None
    os_skin: str | None = None
    os_build: str | None = None
    ui_locale: str | None = None
    android_sdk: int = 0
    app_version: str = "*"
    target_app_version_code: int | None = None
    nav_destination_id: str | None = None
    live_agent_active: bool = False
    steps_done: list[str] = Field(default_factory=list)
    last_step_history: list[str] = Field(default_factory=list)
    last_guided_page_key: str | None = None
    last_second_candidate_id: str | None = None
    high_level_plan: list[str] = Field(default_factory=list)
    grounding_source_urls: list[str] = Field(default_factory=list)
    device_apps: list[dict[str, str]] = Field(default_factory=list)
    answer_speech: str | None = None
    answer_caption: str | None = None
    visual_image_bytes: bytes | None = Field(default=None, exclude=True)
