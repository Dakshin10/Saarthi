"""
LangGraph agent graph (04 §2).
Wires safety, intent, plan, confirm, resolve, verify, recover, and respond nodes.
"""
from __future__ import annotations

from typing import Any

from app.agent.nodes.intent import answer_node, clarify_node, intent_node
from app.agent.nodes.live_agent import live_agent_node
from app.agent.nodes.plan import confirm_node, plan_node
from app.agent.nodes.recover import recover_node
from app.agent.nodes.resolve import resolve_node
from app.agent.nodes.respond import respond_node
from app.agent.nodes.safety import safety_node
from app.agent.nodes.verify import verify_node
from app.agent.state import SessionState


def _route_event(state: SessionState) -> str:
    if state.event_type == "SENSITIVE" or state.is_sensitive:
        return "safety"
    if state.event_type == "UTTERANCE":
        return "intent"
    if state.event_type == "SCREEN_CHANGED":
        if state.live_agent_active or state.plan is None:
            return "live_agent"
        return "verify"
    if state.event_type in ("CONTROL", "USER_IDLE"):
        return "resolve"
    return "safety"


def _route_after_intent(state: SessionState) -> str:
    if state.directive is not None:
        return "safety"
    if state.intent_class == "task":
        return "plan"
    return "answer"


def _route_after_verify(state: SessionState) -> str:
    if state.directive is not None or state.phase == "done":
        return "safety"
    if state.phase == "recovering":
        return "live_agent" if state.live_agent_active else "recover"
    return "resolve"


def _route_after_plan(state: SessionState) -> str:
    if state.live_agent_active and state.snapshot is not None:
        return "live_agent"
    return "confirm"


def create_graph() -> Any:
    """Returns a compiled LangGraph graph."""
    try:
        from langgraph.graph import END, StateGraph

        builder = StateGraph(SessionState)

        builder.add_node("intent", intent_node)
        builder.add_node("clarify", clarify_node)
        builder.add_node("answer", answer_node)
        builder.add_node("plan", plan_node)
        builder.add_node("confirm", confirm_node)
        builder.add_node("live_agent", live_agent_node)
        builder.add_node("verify", verify_node)
        builder.add_node("recover", recover_node)
        builder.add_node("resolve", resolve_node)
        builder.add_node("safety", safety_node)
        builder.add_node("respond", respond_node)

        builder.set_conditional_entry_point(
            _route_event,
            {
                "intent": "intent",
                "verify": "verify",
                "live_agent": "live_agent",
                "resolve": "resolve",
                "safety": "safety",
            },
        )
        builder.add_conditional_edges(
            "intent",
            _route_after_intent,
            {"plan": "plan", "answer": "answer", "safety": "safety"},
        )
        builder.add_conditional_edges(
            "plan",
            _route_after_plan,
            {"confirm": "confirm", "live_agent": "live_agent"},
        )
        builder.add_edge("live_agent", "safety")
        builder.add_edge("confirm", "safety")
        builder.add_edge("answer", "safety")
        builder.add_edge("clarify", "safety")
        builder.add_conditional_edges(
            "verify",
            _route_after_verify,
            {
                "resolve": "resolve",
                "recover": "recover",
                "live_agent": "live_agent",
                "safety": "safety",
            },
        )
        builder.add_edge("recover", "safety")
        builder.add_edge("resolve", "safety")
        builder.add_edge("safety", "respond")
        builder.add_edge("respond", END)

        return builder.compile()
    except ImportError:
        return None
