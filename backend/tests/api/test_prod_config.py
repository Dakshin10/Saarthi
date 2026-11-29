"""Tests for PROD-CONFIG: canned response guard & health fallback counter."""
from __future__ import annotations

import pytest
from fastapi import HTTPException

from app.agent.schemas import Event, UtterancePayload
from app.api.v1 import sessions


def test_canned_or_fail_blocks_production() -> None:
    ev = Event(event_seq=1, type="UTTERANCE", utterance=UtterancePayload(text="help"))
    with pytest.raises(HTTPException) as exc_info:
        sessions._canned_or_fail(ev, "production", "placeholder_gemini_key")
    assert exc_info.value.status_code == 503


def test_canned_or_fail_increments_counter_in_non_prod() -> None:
    ev = Event(event_seq=1, type="UTTERANCE", utterance=UtterancePayload(text="help"))
    before = sessions.get_canned_fallback_count()
    resp = sessions._canned_or_fail(ev, "development", "placeholder_gemini_key")
    assert resp.event_seq == 1
    assert sessions.get_canned_fallback_count() == before + 1
