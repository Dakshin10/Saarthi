"""Postcondition evaluator and verify_node (P8, 04 §5)."""
from __future__ import annotations

from typing import Any

from app.agent.schemas import (
    CompleteDirective,
    Plan,
    Postcondition,
    PostconditionAnyOfLabels,
    PostconditionElementState,
    PostconditionPackage,
    PostconditionRowSubtitle,
    ScreenSnapshot,
)
from app.agent.state import SessionState
from app.core.config import get_settings
from app.nav.fingerprint import compute_fuzzy_fingerprint, jaccard_similarity


def matches_expected_screen(
    snapshot: ScreenSnapshot,
    expected_signature: str | None,
    expected_fuzzy_fp: str | None = None,
    threshold: float | None = None,
) -> bool:
    """Return True if snapshot matches expected signature or fuzzy Jaccard >= threshold."""
    if expected_signature and snapshot.screen_signature == expected_signature:
        return True
    if not expected_fuzzy_fp:
        return False
    thresh = threshold if threshold is not None else get_settings().fuzzy_fingerprint_threshold
    snap_fp = compute_fuzzy_fingerprint(snapshot.elements)
    return jaccard_similarity(snap_fp, expected_fuzzy_fp) >= thresh


def evaluate_postcondition(
    postcondition: Postcondition, snapshot: ScreenSnapshot
) -> bool:
    """
    Evaluate any of the 4 Postcondition variants against a ScreenSnapshot.
    Shared semantics with on-device StepResolver.
    """
    pkg = getattr(postcondition, "package", None)
    if pkg and snapshot.package != pkg:
        return False

    if isinstance(postcondition, PostconditionPackage):
        return snapshot.package == postcondition.package

    if isinstance(postcondition, PostconditionAnyOfLabels):
        wanted = {lbl.strip().lower() for lbl in postcondition.any_of_labels}
        for el in snapshot.elements:
            if el.text and el.text.strip().lower() in wanted:
                return True
            if el.desc and el.desc.strip().lower() in wanted:
                return True
        return False

    if isinstance(postcondition, PostconditionElementState):
        spec = postcondition.element_state
        wanted = {lbl.strip().lower() for lbl in spec.label_any}
        for el in snapshot.elements:
            lbl = (el.text or el.desc or "").strip().lower()
            if lbl not in wanted:
                continue
            if spec.role and el.role.value != spec.role:
                continue
            if spec.checked is not None and el.checked != spec.checked:
                continue
            return True
        return False

    if isinstance(postcondition, PostconditionRowSubtitle):
        spec_row = postcondition.row_subtitle
        row_labels = {lbl.strip().lower() for lbl in spec_row.row_label_any}
        sub_labels = {lbl.strip().lower() for lbl in spec_row.subtitle_any}
        # Match either a single element whose text/desc contains both, or adjacent row elements
        has_row = False
        has_sub = False
        for el in snapshot.elements:
            txt = (el.text or el.desc or "").strip().lower()
            if any(r in txt for r in row_labels):
                has_row = True
            if any(s in txt for s in sub_labels):
                has_sub = True
        return has_row and has_sub

    return False


async def verify_node(state: SessionState) -> dict[str, Any]:
    """Check current step's expected_after (or plan.completion_check) against snapshot."""
    if state.directive is not None or state.plan is None or state.snapshot is None:
        return {}

    plan = Plan.model_validate(state.plan)
    snap = ScreenSnapshot.model_validate(state.snapshot)

    # Check overall completion first
    if state.current_step >= len(plan.steps) - 1 and evaluate_postcondition(
        plan.completion_check, snap
    ):
        return {
            "phase": "done",
            "directive": CompleteDirective(
                speech_text="Mudinjidhu! Ippo padikka sulabama irukka?",
                caption_text=f"{plan.goal} — done!",
                follow_up="Should I also make text bigger across your whole phone?",
            ).model_dump(),
        }

    step = plan.steps[state.current_step]
    expected_fuzzy_fp = getattr(step, "expected_after_fuzzy_fp", None)
    if evaluate_postcondition(step.expected_after, snap) or matches_expected_screen(
        snap,
        step.expected_after_signature,
        expected_fuzzy_fp,
    ):
        next_step = state.current_step + 1
        return {
            "current_step": next_step,
            "failures_this_step": 0,
            "phase": "guiding",
        }

    return {
        "failures_this_step": state.failures_this_step + 1,
        "phase": "recovering",
    }
