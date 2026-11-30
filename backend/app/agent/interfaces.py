"""Swappable agent interfaces so on-device Planner / StepVerifier can plug in later."""
from __future__ import annotations

from typing import Any, Protocol

from sqlalchemy.ext.asyncio import AsyncSession

from app.agent.schemas import NavDestination, Plan
from app.agent.state import SessionState


class Planner(Protocol):
    """Produces a step-by-step Plan from a user query and screen context."""

    async def plan(
        self,
        db: AsyncSession,
        *,
        query: str,
        app_package: str | None = None,
        from_signature: str | None = None,
        current_package: str | None = None,
        language: str = "en",
        oem: str | None = None,
    ) -> tuple[Plan, NavDestination] | None: ...


class StepVerifier(Protocol):
    """Verifies whether a screen snapshot satisfies the current step's postcondition."""

    async def verify(self, state: SessionState) -> dict[str, Any]: ...
