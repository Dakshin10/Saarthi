"""Pydantic schema & placeholder helpers for saarthi_kb_seed_v1.json (KB Fill Phase 1)."""
from __future__ import annotations

import re
from typing import Any, Literal

from pydantic import BaseModel, ConfigDict, Field, model_validator

StepType = Literal[
    "tap",
    "toggle",
    "adjust",
    "hold",
    "swipe",
    "user_types",
    "scroll_until",
]

EvidenceLevel = Literal["official_support", "third_party_guide", "model_prior"]
RiskLevel = Literal["low", "medium", "high", "none"]

_PLACEHOLDER_RE = re.compile(r"<[^>]+>")


def is_runtime_placeholder(value: str | None) -> bool:
    """Return True if value is an abstract runtime placeholder like '<photo>' or '<contact row>'."""
    if not value:
        return False
    return bool(_PLACEHOLDER_RE.search(value.strip()))


def runtime_param_spec(placeholder: str) -> dict[str, Any]:
    """Convert a runtime <placeholder> into a role/region parameter (never literal text)."""
    low = placeholder.lower()
    if "contact" in low or "chat" in low:
        return {
            "kind": "runtime_param",
            "param": "contact_row",
            "role": "list_item",
            "region": "middle_center",
        }
    if "network" in low or "wi-fi" in low or "wifi" in low:
        return {
            "kind": "runtime_param",
            "param": "network_row",
            "role": "list_item",
            "region": "middle_center",
        }
    if "photo" in low or "image" in low or "video" in low:
        return {
            "kind": "runtime_param",
            "param": "media_item",
            "role": "image",
            "region": "middle_center",
        }
    if "avatar" in low or "profile" in low:
        return {
            "kind": "runtime_param",
            "param": "profile_entry",
            "role": "image_button",
            "region": "top_right",
        }
    if "ringtone" in low or "language" in low or "result" in low:
        return {
            "kind": "runtime_param",
            "param": "list_selection",
            "role": "list_item",
            "region": "middle_center",
        }
    return {
        "kind": "runtime_param",
        "param": "dynamic_target",
        "role": "button",
        "region": "middle_center",
    }


_RUNTIME_PARAM_CAPTIONS: dict[str, str] = {
    "contact_row": "Tap the chat or name of the person",
    "network_row": "Tap the network name",
    "media_item": "Tap the photo or video you want",
    "profile_entry": "Tap the profile picture",
    "list_selection": "Tap the option you want",
    "dynamic_target": "Tap the item you want",
}


def runtime_param_caption(params: list[dict[str, Any]] | None) -> str | None:
    """Plain-language instruction for a step whose target is chosen by the user at runtime."""
    for rp in params or []:
        cap = _RUNTIME_PARAM_CAPTIONS.get(str(rp.get("param") or ""))
        if cap:
            return cap
    return None


class SeedOemProfile(BaseModel):
    model_config = ConfigDict(extra="allow")

    os: str
    settings_pkg: str = "com.android.settings"
    quick_settings: str
    sources: list[str] = Field(default_factory=list)


class SeedStep(BaseModel):
    """Normalized step inside a SeedVariant supporting all 7 step types."""

    model_config = ConfigDict(extra="allow")

    step_type: StepType
    labels: list[str] = Field(default_factory=list)
    instruction_hint: str | None = None
    optional: bool = False
    runtime_params: list[dict[str, Any]] = Field(default_factory=list)

    @model_validator(mode="before")
    @classmethod
    def _from_seed_dict(cls, data: Any) -> Any:
        if not isinstance(data, dict):
            return data
        if "step_type" in data:
            return data

        step_keys: tuple[StepType, ...] = (
            "tap",
            "toggle",
            "adjust",
            "hold",
            "swipe",
            "user_types",
            "scroll_until",
        )
        found_type: StepType | None = None
        raw_val: Any = None
        for sk in step_keys:
            if sk in data:
                found_type = sk
                raw_val = data[sk]
                break
        if found_type is None:
            raise ValueError(f"Seed step missing valid step_type key: {data}")

        labels: list[str] = []
        runtime_params: list[dict[str, Any]] = []
        instr_hint: str | None = None

        if isinstance(raw_val, str):
            if found_type in ("swipe", "user_types"):
                instr_hint = raw_val
            elif is_runtime_placeholder(raw_val):
                runtime_params.append(runtime_param_spec(raw_val))
            else:
                labels.append(raw_val.strip())
        elif isinstance(raw_val, list):
            for item in raw_val:
                s = str(item).strip()
                if not s:
                    continue
                if is_runtime_placeholder(s):
                    runtime_params.append(runtime_param_spec(s))
                else:
                    labels.append(s)

        return {
            "step_type": found_type,
            "labels": labels,
            "instruction_hint": instr_hint,
            "optional": bool(data.get("optional", False)),
            "runtime_params": runtime_params,
        }


class SeedFastPath(BaseModel):
    model_config = ConfigDict(extra="allow")

    type: Literal["settings_intent", "settings_panel", "quick_settings"]
    action: str | None = None
    fallback_action: str | None = None
    control: str | None = None
    extras: dict[str, str] = Field(default_factory=dict)


class SeedVariant(BaseModel):
    model_config = ConfigDict(extra="allow")

    oem: str
    steps: list[SeedStep] = Field(min_length=1)
    done_when: list[str] = Field(default_factory=list)
    evidence: EvidenceLevel
    sources: list[str] = Field(default_factory=list)
    note: str | None = None
    alt: list[SeedStep] = Field(default_factory=list)

    @property
    def non_placeholder_done_when(self) -> list[str]:
        return [d.strip() for d in self.done_when if d.strip() and not is_runtime_placeholder(d)]


class SeedUtterances(BaseModel):
    model_config = ConfigDict(extra="allow")

    en: list[str] = Field(default_factory=list)
    ta: list[str] = Field(default_factory=list)
    hi: list[str] = Field(default_factory=list)
    tanglish: list[str] = Field(default_factory=list)
    hinglish: list[str] = Field(default_factory=list)


class SeedTask(BaseModel):
    model_config = ConfigDict(extra="allow")

    id: str = Field(min_length=1)
    app: str = Field(min_length=1)
    packages: list[str] = Field(default_factory=list)
    goal_en: str = Field(min_length=1)
    utterances: SeedUtterances
    fast_path: SeedFastPath | None = None
    variants: list[SeedVariant] = Field(min_length=1)
    quick_tile: list[str] = Field(default_factory=list)
    params: list[str] = Field(default_factory=list)
    risk: RiskLevel = "low"
    note: str | None = None


class UniversalFallback(BaseModel):
    model_config = ConfigDict(extra="allow")

    id: str
    applies_to: str
    steps: list[SeedStep] = Field(default_factory=list)
    evidence: EvidenceLevel = "official_support"
    sources: list[str] = Field(default_factory=list)
    note: str | None = None


class KbSeed(BaseModel):
    model_config = ConfigDict(extra="allow")

    schema_name: str = Field(alias="schema")
    schema_version: int
    compiled_on: str
    status_note: str
    oem_profiles: dict[str, SeedOemProfile]
    sources: dict[str, str] = Field(default_factory=dict)
    universal_fallbacks: list[UniversalFallback] = Field(default_factory=list)
    tasks: list[SeedTask] = Field(min_length=1)
