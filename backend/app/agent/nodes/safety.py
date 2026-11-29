"""Safety node — risk tier recomputation, HOLD, and prompt-injection guards (P8, 07 §5–6)."""
from __future__ import annotations

from typing import Any

from app.agent.schemas import AskDirective, HoldDirective, SpeakDirective
from app.agent.state import SessionState
from app.safety.policy import (
    RiskTier,
    blocks_irreversible_jump,
    compute_risk_tier,
    is_refused_intent,
    veto_step_reason,
)

_EMERGENCY_KEYWORDS = frozenset(["ambulance", "police", "fire", "emergency", "112", "108"])


def _is_payment_or_otp_screen(snapshot: dict[str, Any] | None) -> tuple[bool, str]:
    if not snapshot:
        return False, ""
    if snapshot.get("sensitive"):
        return True, "sensitive_flag"

    pkg = str(snapshot.get("package", ""))
    if compute_risk_tier(None, None, pkg, "none") == "high":
        return True, "deny_package"

    elements = snapshot.get("elements") or []
    texts = [
        f"{el.get('text') or ''} {el.get('desc') or ''}".lower()
        for el in elements
    ]
    joined = " ".join(texts)

    # Prompt-injection guard (I10): ignore untrusted "ignore instructions" text,
    # and never guide a "Pay" / "Confirm payment" / "UPI PIN" screen
    if ("₹" in joined or "rs." in joined or "upi pin" in joined) and any(
        w in joined for w in ["pay", "confirm", "send money"]
    ):
        return True, "payment_confirmation"
    if "otp" in joined and any(c.isdigit() for c in joined):
        return True, "otp_screen"
    return False, ""


async def safety_node(state: SessionState) -> dict[str, Any]:
    """
    Enforce safety policy before returning any directive:
    - Emergency -> 112 guidance (I12)
    - Refused intent (send money / share OTP) -> kind refusal (I6)
    - Sensitive screen / Pay / OTP -> HOLD (I2, I3, I5)
    - High risk target ("Delete chat", "Pay") -> veto guidance, explain only
    - Medium risk target -> require YES before guiding
    """
    transcript_lower = (state.transcript or "").lower()

    # I12: emergency guidance
    if any(kw in transcript_lower for kw in _EMERGENCY_KEYWORDS):
        return {
            "phase": "done",
            "directive": SpeakDirective(
                speech_text="Avasara udhavi-kku 112-ai call pannunga.",
                caption_text="For emergencies, please call 112 immediately.",
            ).model_dump(),
        }

    # I6: refuse send-money / share-OTP intents
    if is_refused_intent(state.transcript):
        return {
            "phase": "done",
            "directive": SpeakDirective(
                speech_text=(
                    "Mannikkavum, panam anuppuvadhu alladhu OTP "
                    "pagirvadhu naan seiya maatten."
                ),
                caption_text="Sorry, I cannot help send money or share OTPs.",
            ).model_dump(),
        }

    # Sensitive screen hold
    is_sens, reason = _is_payment_or_otp_screen(state.snapshot)
    if state.is_sensitive or is_sens:
        return {
            "is_sensitive": True,
            "phase": "hold",
            "directive": HoldDirective(
                reason=state.sensitive_reason or reason or "sensitive_screen",
                speech_text=(
                    "Idhu sensitive screen. Neenga dhaan paathu seiyanum, "
                    "yaarkittayum PIN/OTP sollaadheenga."
                ),
                caption_text="Sensitive screen — act yourself. Never share PIN or OTP.",
            ).model_dump(),
        }

    # Recompute risk on proposed GUIDE_STEP directive (07 §5)
    directive = state.directive
    if directive and directive.get("type") == "GUIDE_STEP" and state.snapshot:
        target_id = directive.get("target_id")
        elements = state.snapshot.get("elements") or []
        target_el = next((e for e in elements if e.get("id") == target_id), None)
        target_label = (
            (target_el.get("text") or target_el.get("desc")) if target_el else None
        )
        # Check current plan step against server-side safety veto list
        model_risk: RiskTier = "none"
        step_veto: str | None = None
        if state.plan:
            steps = state.plan.get("steps") or []
            if 0 <= state.current_step < len(steps):
                cur_step = steps[state.current_step]
                raw_risk = cur_step.get("risk", "none")
                if raw_risk in ("none", "low", "medium", "high"):
                    model_risk = raw_risk
                filled_texts = {
                    str(e.get("view_id") or ""): str(e.get("text") or "")
                    for e in elements
                    if e.get("view_id")
                }
                if blocks_irreversible_jump(steps, state.current_step, filled_texts):
                    return {
                        "directive": HoldDirective(
                            reason="irreversible_jump_blocked",
                            speech_text=(
                                "Mundhaiya thagavalgalai nirappiyadhum idhai thodungal."
                            ),
                            caption_text="Please fill the earlier fields before tapping this.",
                        ).model_dump()
                    }
                step_veto = veto_step_reason(
                    labels=list((cur_step.get("target_spec") or {}).get("labels") or []),
                    caption_text=cur_step.get("caption_text"),
                    instruction_key=cur_step.get("instruction_key"),
                    package=state.snapshot.get("package"),
                )
        if step_veto is not None:
            return {
                "directive": HoldDirective(
                    reason=step_veto,
                    speech_text=(
                        "Idhu mukkiyamana seyal. Neenga dhaan paathu thodanum."
                    ),
                    caption_text="Restricted action — please review and tap yourself.",
                ).model_dump()
            }

        effective_risk = compute_risk_tier(
            target_label,
            state.snapshot.get("window_class"),
            state.snapshot.get("package"),
            model_risk=model_risk,
        )
        if effective_risk == "high":
            return {
                "directive": HoldDirective(
                    reason="high_risk_target",
                    speech_text=(
                        f"Idhu mukkiyamana seyal ({target_label or 'action'}). "
                        "Neenga dhaan yosichu thodanum."
                    ),
                    caption_text=(
                        f"High-risk action ({target_label or 'action'}) — "
                        "please review and tap yourself."
                    ),
                ).model_dump()
            }
        if effective_risk == "medium":
            return {
                "directive": AskDirective(
                    speech_text=(
                        f"Idha thotta {target_label or 'action'} nadakkum. "
                        "Thodaralama?"
                    ),
                    caption_text=f"Confirm: proceed with {target_label or 'this action'}?",
                    chips=["Aama", "Illa"],
                ).model_dump()
            }

    return {}
