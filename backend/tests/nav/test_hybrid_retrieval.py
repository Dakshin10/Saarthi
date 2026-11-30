"""Phase 2 tests: EmbeddingGemma fallback, multi-script BM25+RRF search, romanized labels."""
from __future__ import annotations

from unittest.mock import AsyncMock, MagicMock, patch

import pytest

from app.agent.nodes.intent import intent_node
from app.agent.nodes.plan import plan_node
from app.agent.schemas import Preferences
from app.agent.state import SessionState
from app.core.config import get_settings
from app.db.database import get_session_factory
from app.integrations.embedder import (
    EmbeddingGemmaEmbedder,
    FallbackEmbedder,
    LocalHashEmbedder,
)
from app.integrations.groq_client import GroqRateLimitedError
from app.nav.importer import import_all_recipes
from app.nav.labeller import _fallback_descriptions, lint_descriptions_dict
from app.nav.search import destination_embedding_text, search_destinations


@pytest.mark.asyncio
async def test_embedding_gemma_task_prefixes_and_fallback_status() -> None:
    fake_model = MagicMock()
    fake_model.encode.return_value = [[1.0, 0.0, 0.0, 0.0]]

    gemma = EmbeddingGemmaEmbedder(model_id="google/embeddinggemma-300m", dimension=4)
    gemma._model = fake_model

    q_vec = await gemma.embed("font size", task_type="RETRIEVAL_QUERY")
    d_vec = await gemma.embed("WhatsApp > Settings", task_type="RETRIEVAL_DOCUMENT")
    assert len(q_vec) == 4
    assert len(d_vec) == 4
    assert fake_model.encode.call_args_list[0].args[0][0].startswith(
        "task: search result | query: "
    )
    assert fake_model.encode.call_args_list[1].args[0][0].startswith(
        "title: none | text: "
    )

    fb = FallbackEmbedder(primary=gemma, fallback=LocalHashEmbedder(dimension=8))
    # Force primary failure -> transparent fallback to local-hash-v1
    with patch.object(gemma, "embed_batch", return_value=[None]):
        vec = await fb.embed("hello")
    assert vec is not None
    assert len(vec) == 8
    assert fb.status == "fallback_hash"
    assert fb.model_name == "local-hash-v1"


@pytest.mark.asyncio
async def test_hybrid_bm25_trigram_rrf_tanglish_and_hinglish_retrieval() -> None:
    async with get_session_factory()() as db:
        await import_all_recipes(db, compute_embeddings=True)

        ta_roman_hits = await search_destinations(
            db,
            "WhatsApp-la font size perusa maathanum",
            app_package="com.whatsapp",
            language="ta_mixed",
            top_k=3,
        )
        assert ta_roman_hits
        assert ta_roman_hits[0].destination.id == "wa.settings.chats.font_size"
        assert ta_roman_hits[0].score >= get_settings().confirm_threshold
        assert ta_roman_hits[0].rrf_score > 0.0
        assert "WhatsApp-la font size perusa maathanum" in destination_embedding_text(
            ta_roman_hits[0].destination
        )

        hi_roman_hits = await search_destinations(
            db,
            "notification band karo",
            app_package="com.whatsapp",
            language="hi_mixed",
            top_k=3,
        )
        assert hi_roman_hits
        assert hi_roman_hits[0].destination.id == "wa.settings.notifications"
        assert hi_roman_hits[0].score >= get_settings().confirm_threshold

        # Rate-limit graceful lexical BM25 fallback
        with patch(
            "app.nav.search.embed_text",
            new=AsyncMock(side_effect=GroqRateLimitedError("429")),
        ):
            rl_hits = await search_destinations(
                db,
                "wallpaper badalna hai",
                app_package="com.whatsapp",
                language="hi_mixed",
                top_k=3,
                fallback_on_rate_limit=True,
            )
            assert rl_hits
            assert rl_hits[0].destination.id == "wa.settings.chats.wallpaper"
            assert rl_hits[0].rate_limited is True


def test_labeller_populates_ta_roman_and_hi_roman_within_word_limit() -> None:
    raw = _fallback_descriptions("WhatsApp > Settings > Chats > Font size", "Font size")
    descs = lint_descriptions_dict(raw)
    assert descs.en
    assert descs.ta
    assert descs.hi
    assert descs.ta_roman
    assert descs.hi_roman
    for lang_list in (descs.en, descs.ta, descs.hi, descs.ta_roman, descs.hi_roman):
        for phrase in lang_list:
            assert len(phrase.split()) <= 15


@pytest.mark.asyncio
async def test_plan_node_records_calibrated_layer_without_breaking_echo() -> None:
    async with get_session_factory()() as db:
        await import_all_recipes(db, compute_embeddings=True)

    state = SessionState(
        session_id="s_phase2_plan",
        install_id="inst_p2",
        prefs=Preferences(language="ta_mixed", echo_enabled=True),
        event_type="UTTERANCE",
        transcript="WhatsApp-la font size perusa maathanum",
        intent_class="task",
        app="WhatsApp",
        goal="increase font size",
    )
    res = await plan_node(state)
    assert res["nav_destination_id"] == "wa.settings.chats.font_size"
    assert res["plan_layer"] in {"nav_kb_auto", "nav_kb_confirm"}
    assert res["plan_confidence"] >= get_settings().confirm_threshold


@pytest.mark.asyncio
async def test_intent_node_passes_user_language_and_how_to_app_rule() -> None:
    captured: dict[str, str] = {}

    async def _fake_groq(
        prompt: str, schema: dict[str, object], **kwargs: object
    ) -> dict[str, object]:
        captured["prompt"] = prompt
        captured["system_prefix"] = str(kwargs.get("system_prefix", ""))
        return {
            "intent_class": "task",
            "app": "Instagram",
            "goal": "chat with a friend",
            "ambiguous_app": False,
            "chips": [],
            "answer_speech": None,
            "answer_caption": None,
        }

    with patch("app.agent.nodes.intent.call_groq_structured", side_effect=_fake_groq):
        state = SessionState(
            session_id="s_phase2_intent",
            install_id="inst_p2",
            prefs=Preferences(language="en"),
            event_type="UTTERANCE",
            transcript="how to chat to my friend in instagram",
        )
        out = await intent_node(state)

    assert "User language: en" in captured["prompt"]
    assert "how to <do X> in <app>" in captured["system_prefix"]
    assert out["intent_class"] == "task"
    assert out["app"] == "Instagram"
