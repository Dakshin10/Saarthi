"""Offline intent fidelity evaluator over eval/intent_fidelity.jsonl (Part B3)."""
from __future__ import annotations

import json
from dataclasses import dataclass
from pathlib import Path
from typing import Any
from unittest.mock import AsyncMock, patch

ROOT = Path(__file__).resolve().parent.parent
FIXTURES_PATH = Path(__file__).resolve().parent / "intent_fidelity.jsonl"


@dataclass
class CaseResult:
    case_id: str
    lang: str
    passed: bool
    class_ok: bool
    direction_ok: bool
    package_ok: bool
    recipe_ok: bool
    reason: str = ""


def _build_state_for_case(case: dict[str, Any]) -> Any:
    from app.agent.schemas import Preferences
    from app.agent.state import SessionState

    active_guide = bool(case.get("active_guide"))
    pending_confirm = bool(case.get("pending_confirm"))
    phase = "guiding" if active_guide else ("confirming" if pending_confirm else "idle")
    sample_plan = None
    sample_directive = None
    if active_guide or pending_confirm:
        sample_plan = {
            "recipe_id": "whatsapp.font_size.v2",
            "goal": "Increase WhatsApp font size",
            "app_package": "com.whatsapp",
            "steps": [
                {
                    "step_id": "s1",
                    "instruction_key": "tap_more_options",
                    "speech_text": "Tap More options",
                    "caption_text": "Tap More options",
                    "target_spec": {"labels": ["More options"]},
                    "expected_after": {"any_of_labels": ["Settings"]},
                }
            ],
            "completion_check": {"any_of_labels": ["Font size"]},
        }
        sample_directive = {
            "type": "CONFIRM_INTENT" if pending_confirm else "GUIDE_STEP",
            "speech_text": "Right?",
            "caption_text": "Right?",
        }

    return SessionState(
        session_id=f"fidelity_{case['id']}",
        prefs=Preferences(language=case["lang"]),
        transcript=case["transcript"],
        phase=phase,
        plan=sample_plan,
        directive=sample_directive,
        device_apps=[
            {"label": "WhatsApp", "packageName": "com.whatsapp"},
            {"label": "WhatsApp Business", "packageName": "com.whatsapp.w4b"},
            {"label": "YouTube", "packageName": "com.google.android.youtube"},
            {"label": "YouTube Music", "packageName": "com.google.android.apps.youtube.music"},
            {"label": "Settings", "packageName": "com.android.settings"},
            {"label": "Phone", "packageName": "com.google.android.dialer"},
            {"label": "Contacts", "packageName": "com.google.android.contacts"},
        ],
    )


def _mock_llm_intent(case: dict[str, Any]) -> dict[str, Any] | None:
    expected = case["expected_class"]
    if expected == "question":
        return {
            "intent_class": "how_to_question",
            "app": None,
            "goal": case["transcript"],
            "ambiguous_app": False,
            "chips": [],
            "answer_speech": "Here is the answer.",
            "answer_caption": "Here is the answer.",
        }
    if expected == "chitchat":
        return {
            "intent_class": "chitchat",
            "app": None,
            "goal": None,
            "ambiguous_app": False,
            "chips": [],
            "answer_speech": "Hello! How can I help?",
            "answer_caption": "Hello! How can I help?",
        }
    if expected == "unsupported":
        return {
            "intent_class": "unsupported_sensitive",
            "app": None,
            "goal": case["transcript"],
            "ambiguous_app": False,
            "chips": [],
        }
    if expected == "unclear":
        return {
            "intent_class": "task",
            "app": None,
            "goal": case["transcript"],
            "ambiguous_app": True,
            "chips": ["WhatsApp", "Settings"],
        }
    return {
        "intent_class": "task",
        "app": None,
        "goal": case["transcript"],
        "ambiguous_app": False,
        "chips": [],
    }


def _map_intent_class(out: dict[str, Any], case: dict[str, Any]) -> str:
    if out.get("control_command"):
        return "control"
    ic = str(out.get("intent_class") or "")
    directive = out.get("directive") or {}
    if ic in ("how_to_question", "explain_screen"):
        return "question"
    if ic == "chitchat":
        return "chitchat"
    if ic in ("unsupported_sensitive", "out_of_scope"):
        return "unsupported"
    if ic == "task":
        if directive.get("type") == "ASK":
            return "unclear"
        return "task"
    return ic


def _extract_direction_from_text(text: str) -> str | None:
    lower = text.lower()
    off_terms = (
        "turn off",
        "switch off",
        "disable",
        "band karo",
        "bandh",
        "nirutthu",
        "अணை",
        "बंद",
        "off",
    )
    on_terms = ("turn on", "switch on", "enable", "chalu", "aana", "ஆன்", "चालू", "இயக்க", " on ")
    dec_terms = ("decrease", "smaller", "reduce", "chota", "kam ", "kammi", "சிறித", "छोटा", "कम")
    inc_terms = ("increase", "larger", "bigger", "bada", "perusa", "பெரித", "बड़ा")
    if any(w in lower for w in off_terms):
        return "off"
    if any(w in lower for w in on_terms):
        return "on"
    if any(w in lower for w in dec_terms):
        return "decrease"
    if any(w in lower for w in inc_terms):
        return "increase"
    return None


async def evaluate_intent_fidelity(
    fixtures_path: Path = FIXTURES_PATH,
) -> dict[str, Any]:
    """Run all intent fidelity cases through intent_node + plan_node."""
    from app.agent.nodes.intent import intent_node
    from app.agent.nodes.plan import _app_to_package, plan_node
    from app.db.database import get_session_factory, init_db
    from app.nav.importer import import_all_recipes

    await init_db()
    async with get_session_factory()() as db:
        await import_all_recipes(db, compute_embeddings=False)

    cases = [
        json.loads(line)
        for line in fixtures_path.read_text(encoding="utf-8").splitlines()
        if line.strip()
    ]
    results: list[CaseResult] = []
    for case in cases:
        state = _build_state_for_case(case)
        mock_intent = _mock_llm_intent(case)
        with patch(
            "app.agent.nodes.intent.call_groq_structured",
            new=AsyncMock(return_value=mock_intent),
        ):
            intent_out = await intent_node(state)

        actual_class = _map_intent_class(intent_out, case)
        expected_class = case["expected_class"]
        class_ok = actual_class == expected_class

        package_ok = True
        recipe_ok = True
        direction_ok = True
        reasons: list[str] = []

        if not class_ok:
            reasons.append(f"class={actual_class}!={expected_class}")

        is_unresolved_task = (
            expected_class == "task"
            and intent_out.get("intent_class") == "task"
            and intent_out.get("directive") is None
        )
        if is_unresolved_task:
            merged = state.model_copy(update=intent_out)
            with (
                patch(
                    "app.agent.nodes.plan.call_groq_structured",
                    new=AsyncMock(return_value=None),
                ),
                patch(
                    "app.agent.nodes.plan.fetch_grounded_high_level_plan",
                    new=AsyncMock(return_value=([], [])),
                ),
            ):
                plan_out = await plan_node(merged)

            plan_dict = plan_out.get("plan") or {}
            actual_pkg = plan_dict.get("app_package") or _app_to_package(
                merged.app or case["transcript"]
            )
            expected_pkg = case.get("expected_app_package")
            if expected_pkg and actual_pkg != expected_pkg:
                package_ok = False
                reasons.append(f"pkg={actual_pkg}!={expected_pkg}")

            forbidden_recipe = case.get("must_not_match_recipe")
            actual_recipe = plan_dict.get("recipe_id")
            if forbidden_recipe and actual_recipe == forbidden_recipe:
                recipe_ok = False
                direction_ok = False
                reasons.append(f"wrong_recipe={actual_recipe}")

            expected_dir = case.get("expected_direction")
            if expected_dir:
                plan_goal = str(plan_dict.get("goal") or "")
                high_level = " ".join(str(s) for s in (plan_out.get("high_level_plan") or []))
                directive_txt = str((plan_out.get("directive") or {}).get("caption_text") or "")
                if plan_dict:
                    inferred_dir = _extract_direction_from_text(plan_goal)
                    if inferred_dir and inferred_dir != expected_dir:
                        direction_ok = False
                        reasons.append(f"dir={inferred_dir}!={expected_dir}")
                elif not high_level and not directive_txt:
                    direction_ok = False
                    reasons.append("empty_plan_for_direction")

        if case.get("must_not_auto_launch") and not intent_out.get("control_command"):
            directive_type = (intent_out.get("directive") or {}).get("type")
            if intent_out.get("intent_class") == "task" and directive_type != "ASK":
                package_ok = False
                reasons.append("non_task_became_auto_launch_task")

        passed = class_ok and package_ok and recipe_ok and direction_ok
        results.append(
            CaseResult(
                case_id=case["id"],
                lang=case["lang"],
                passed=passed,
                class_ok=class_ok,
                direction_ok=direction_ok,
                package_ok=package_ok,
                recipe_ok=recipe_ok,
                reason="; ".join(reasons),
            )
        )

    total = len(results)
    passed_cnt = sum(1 for r in results if r.passed)
    class_cnt = sum(1 for r in results if r.class_ok)
    dir_cnt = sum(1 for r in results if r.direction_ok)
    pkg_cnt = sum(1 for r in results if r.package_ok and r.recipe_ok)
    failures = [
        {"id": r.case_id, "lang": r.lang, "reason": r.reason}
        for r in results
        if not r.passed
    ]
    return {
        "total": total,
        "passed": passed_cnt,
        "overall_pct": round(passed_cnt / total * 100.0, 1) if total else 0.0,
        "class_pct": round(class_cnt / total * 100.0, 1) if total else 0.0,
        "direction_pct": round(dir_cnt / total * 100.0, 1) if total else 0.0,
        "package_pct": round(pkg_cnt / total * 100.0, 1) if total else 0.0,
        "failures": failures,
    }
