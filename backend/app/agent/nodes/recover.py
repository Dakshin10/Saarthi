"""Recovery strategies and loop guards (P8, 04 §6, J3)."""
from __future__ import annotations

from typing import Any

from app.agent.schemas import (
    AskDirective,
    EndDirective,
    Plan,
    ProposeActionDirective,
    ScreenSnapshot,
    SpeakDirective,
)
from app.agent.state import SessionState

MAX_REPLANS_PER_TASK = 1
MAX_FAILURES_PER_STEP = 3
MAX_DIRECTIVES_PER_TASK = 25


def _diagnose_deviation(
    snap: ScreenSnapshot, expected_package: str
) -> tuple[str, str]:
    """Deterministic diagnosis of common deviations from 04 §6."""
    labels_lower = {
        (el.text or el.desc or "").strip().lower() for el in snap.elements
    }
    labels_text = " ".join(labels_lower)

    # Left app -> launcher / recents / different package
    if snap.package != expected_package:
        return "left_app", expected_package

    # Unexpected dialog (app update, rating, permission)
    if any(
        kw in labels_text
        for kw in ["update", "not now", "later", "rate", "allow", "permission"]
    ):
        return "unexpected_dialog", "Not now"

    # Neighbouring item (e.g. Starred messages)
    if "starred messages" in labels_text or "linked devices" in labels_text:
        return "neighbour_item", "Starred messages"

    return "menu_closed_or_differs", ""


async def recover_node(state: SessionState) -> dict[str, Any]:
    """
    Apply loop guards (J3) and diagnose deviation (04 §6).
    """
    if state.directive is not None:
        return {}

    # Loop guard 1: max 25 directives per task
    if state.directive_count >= MAX_DIRECTIVES_PER_TASK:
        return {
            "phase": "done",
            "directive": EndDirective(
                speech_text="Naama neraya neram muyarchi pannittom. Ippo niruthalaam.",
                caption_text="Too many steps — stopping safely.",
                summary="Directive limit reached",
            ).model_dump(),
        }

    # Loop guard 2: max 3 failures per step (4th failure -> graceful exit)
    if state.failures_this_step > MAX_FAILURES_PER_STEP:
        return {
            "phase": "done",
            "directive": EndDirective(
                speech_text=(
                    "Idhu konjam kashtama irukku. Ippo niruthalaama, "
                    "illai appuram paakkalaama?"
                ),
                caption_text="This step is tricky. Let's pause here for now.",
                summary="Stopped after repeated step failures",
            ).model_dump(),
        }

    if state.snapshot is None or state.plan is None:
        return {}

    snap = ScreenSnapshot.model_validate(state.snapshot)
    plan = Plan.model_validate(state.plan)
    diagnosis, detail = _diagnose_deviation(snap, plan.app_package)

    if diagnosis == "left_app":
        return {
            "phase": "recovering",
            "directive": ProposeActionDirective(
                action_type="OPEN_APP",
                package=plan.app_package,
                speech_text="Naama app-la irundhu veliya vandhuttom. Thirumba thirakkatta?",
                caption_text="We left the app. Shall I open it again?",
            ).model_dump(),
        }

    if diagnosis == "unexpected_dialog":
        return {
            "phase": "recovering",
            "directive": SpeakDirective(
                speech_text="Oru popup vandhirukku. 'Not now' alladhu 'Later' thodunga.",
                caption_text="A popup appeared. Tap 'Not now' to dismiss it.",
            ).model_dump(),
        }

    if diagnosis == "neighbour_item":
        return {
            "phase": "recovering",
            "directive": SpeakDirective(
                speech_text=(
                    f"Adhu {detail} thirandhuduchu. "
                    "Mela idadhu pakkam back arrow thodunga."
                ),
                caption_text=f"That opened {detail}. Tap the back arrow at top left.",
            ).model_dump(),
        }

    # Layout differs -> one re-plan with recipe marked stale
    if state.replans < MAX_REPLANS_PER_TASK:
        return {
            "replans": state.replans + 1,
            "recipe_stale": True,
            "phase": "recovering",
            "directive": AskDirective(
                speech_text="Screen konjam vera maadhiri irukku. Thirumba try pannalama?",
                caption_text="The menu looks different. Tap the control again or go back.",
                chips=["Back", "Stop"],
            ).model_dump(),
        }

    return {
        "phase": "done",
        "directive": EndDirective(
            speech_text="Screen maari irukku. Ippo niruthalaam.",
            caption_text="Screen layout changed. Stopping safely.",
            summary="Stopped after layout mismatch",
        ).model_dump(),
    }
