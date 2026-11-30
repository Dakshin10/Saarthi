from __future__ import annotations

from app.integrations.tts import reconcile_tts_language


def test_reconcile_tts_language_prevents_script_mismatch() -> None:
    assert reconcile_tts_language("amount यहाँ भरिए", "hi") == "hi"
    assert reconcile_tts_language("WhatsApp திறக்கவும்", "ta_mixed") == "ta"
    assert reconcile_tts_language("settings open pannunga", "ta_mixed") == "en"
    assert reconcile_tts_language("வணக்கம்", "en") == "ta"
