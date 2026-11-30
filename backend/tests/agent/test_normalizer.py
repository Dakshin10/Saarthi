"""Phase 12 tests: code-mixed normalizer, multi-form KB search, and 150-utterance eval."""
from __future__ import annotations

import json
import sys
from pathlib import Path
from unittest.mock import patch

import pytest

import app.db.database as db_mod
from app.agent.normalizer import (
    NormalizedTranscript,
    RuleBasedTranscriptNormalizer,
    get_transcript_normalizer,
    set_transcript_normalizer,
)
from app.core.config import get_settings
from app.db.database import init_db
from app.db.models import NavAppRow, NavDestinationRow
from app.nav.search import search_destinations


def test_rule_based_normalizer_and_swappable_interface() -> None:
    norm = RuleBasedTranscriptNormalizer()
    ta = norm.normalize("WhatsApp-la font size perusa maathanum", language="ta_mixed")
    assert "font" in ta.english_gloss.lower()
    assert "bigger" in ta.english_gloss.lower()
    assert "change" in ta.english_gloss.lower()
    assert len(ta.variants) >= 2

    hi = norm.normalize("YouTube mein caption chalu karna hai", language="hi_mixed")
    assert "turn on" in hi.english_gloss.lower()
    assert "caption" in hi.english_gloss.lower()

    class _CustomNorm:
        def normalize(self, text: str, language: str = "ta_mixed") -> NormalizedTranscript:
            return NormalizedTranscript(
                original=text, english_gloss="custom gloss", native_script=text
            )

    prev = get_transcript_normalizer()
    try:
        set_transcript_normalizer(_CustomNorm())
        assert get_transcript_normalizer().normalize("x").english_gloss == "custom gloss"
    finally:
        set_transcript_normalizer(prev)


@pytest.mark.asyncio
async def test_multiform_search_takes_max_score_for_codemixed_query(tmp_path) -> None:
    old_url = get_settings().database_url
    get_settings().database_url = f"sqlite+aiosqlite:///{tmp_path / 'p12.db'}"
    db_mod._engine = None
    db_mod._session_factory = None
    try:
        await init_db(drop_first=True)
        factory = db_mod.get_session_factory()
        async with factory() as db:
            app_row = NavAppRow(
                package="com.whatsapp",
                display_name="WhatsApp",
                version_range="*",
                oem="generic",
                system_lang="en",
            )
            db.add(app_row)
            await db.flush()
            db.add(
                NavDestinationRow(
                    id="wa_font",
                    app_id=app_row.id,
                    package="com.whatsapp",
                    version_range="*",
                    oem="generic",
                    system_lang="en",
                    screen_signature="sig_font",
                    breadcrumb="Settings > Chats > Font size",
                    descriptions_json=json.dumps(
                        {"en": ["Change font size bigger in WhatsApp"]}
                    ),
                )
            )
            await db.commit()

            async def _fake_embed(text: str, task_type: str = "RETRIEVAL_QUERY") -> list[float]:
                # Simulate rate limit / lexical-only fallback or simple embedding
                return [1.0, 0.0]

            with patch("app.nav.search.embed_text", side_effect=_fake_embed):
                results = await search_destinations(
                    db,
                    "WhatsApp-la font size perusa maathanum",
                    app_package="com.whatsapp",
                    system_lang="en",
                )
            assert len(results) >= 1
            assert results[0].destination.id == "wa_font"
    finally:
        if db_mod._engine is not None:
            await db_mod._engine.dispose()
        db_mod._engine = None
        db_mod._session_factory = None
        get_settings().database_url = old_url


def test_eval_150_utterances_runner() -> None:
    repo_root = str(Path(__file__).resolve().parents[3])
    if repo_root not in sys.path:
        sys.path.insert(0, repo_root)

    from eval.utterances.runner import FIXTURES_PATH, evaluate_utterances

    data = json.loads(Path(FIXTURES_PATH).read_text(encoding="utf-8"))
    assert len(data["utterances"]) == 150
    report = evaluate_utterances(data["utterances"])
    assert report["total"] == 150
    assert report["accuracy"] == 1.0
