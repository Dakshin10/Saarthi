"""Calibrate hybrid retrieval thresholds over seeded Nav KB destinations + multilingual/romanized eval pairs."""
from __future__ import annotations

import asyncio
import json
import os
import sys
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parents[1]
BACKEND_DIR = ROOT / "backend"
if str(BACKEND_DIR) not in sys.path:
    sys.path.insert(0, str(BACKEND_DIR))

os.environ.setdefault("APP_ENV", "test")

from app.core.config import get_settings  # noqa: E402
from app.db.database import get_session_factory, init_db  # noqa: E402
from app.nav.importer import import_all_recipes  # noqa: E402
from app.nav.search import normalize_search_lang, search_destinations  # noqa: E402

CALIBRATION_CASES: list[dict[str, Any]] = [
    # Positive EN
    {"query": "Make font size bigger in WhatsApp", "lang": "en", "app_package": "com.whatsapp", "expected_id": "wa.settings.chats.font_size"},
    {"query": "increase text size in whatsapp", "lang": "en", "app_package": "com.whatsapp", "expected_id": "wa.settings.chats.font_size"},
    {"query": "turn off whatsapp notification sounds", "lang": "en", "app_package": "com.whatsapp", "expected_id": "wa.settings.notifications"},
    {"query": "change whatsapp chat wallpaper background", "lang": "en", "app_package": "com.whatsapp", "expected_id": "wa.settings.chats.wallpaper"},
    {"query": "make phone screen font bigger in settings", "lang": "en", "app_package": "com.android.settings", "expected_id": "settings.display.font_size"},
    {"query": "increase phone text size in settings", "lang": "en", "app_package": "com.android.settings", "expected_id": "settings.display.font_size"},
    # Positive TA
    {"query": "எழுத்து அளவை பெரிதாக்கு", "lang": "ta", "app_package": "com.whatsapp", "expected_id": "wa.settings.chats.font_size"},
    {"query": "அறிவிப்புகளை நிறுத்து", "lang": "ta", "app_package": "com.whatsapp", "expected_id": "wa.settings.notifications"},
    {"query": "வால்பேப்பர் மாற்று", "lang": "ta", "app_package": "com.whatsapp", "expected_id": "wa.settings.chats.wallpaper"},
    # Positive HI
    {"query": "अक्षर बड़े करें", "lang": "hi", "app_package": "com.whatsapp", "expected_id": "wa.settings.chats.font_size"},
    {"query": "नोटिफिकेशन बंद करें", "lang": "hi", "app_package": "com.whatsapp", "expected_id": "wa.settings.notifications"},
    {"query": "वॉलपेपर बदलें", "lang": "hi", "app_package": "com.whatsapp", "expected_id": "wa.settings.chats.wallpaper"},
    # Positive Tanglish (ta_roman)
    {"query": "WhatsApp-la font size perusa maathanum", "lang": "ta_mixed", "app_package": "com.whatsapp", "expected_id": "wa.settings.chats.font_size"},
    {"query": "notification off pannanum", "lang": "ta_mixed", "app_package": "com.whatsapp", "expected_id": "wa.settings.notifications"},
    {"query": "wallpaper maaththanum", "lang": "ta_mixed", "app_package": "com.whatsapp", "expected_id": "wa.settings.chats.wallpaper"},
    # Positive Hinglish (hi_roman)
    {"query": "WhatsApp me font bada karna hai", "lang": "hi_mixed", "app_package": "com.whatsapp", "expected_id": "wa.settings.chats.font_size"},
    {"query": "notification band karo", "lang": "hi_mixed", "app_package": "com.whatsapp", "expected_id": "wa.settings.notifications"},
    {"query": "wallpaper badalna hai", "lang": "hi_mixed", "app_package": "com.whatsapp", "expected_id": "wa.settings.chats.wallpaper"},
    # Hard negatives (out of KB or wrong feature in same app -> expect no match above threshold)
    {"query": "how to delete my whatsapp account permanently", "lang": "en", "app_package": "com.whatsapp", "expected_id": None},
    {"query": "send location pin on whatsapp", "lang": "en", "app_package": "com.whatsapp", "expected_id": None},
    {"query": "make a video call on whatsapp", "lang": "en", "app_package": "com.whatsapp", "expected_id": None},
    {"query": "set morning alarm in clock", "lang": "en", "app_package": None, "expected_id": None},
    {"query": "order food in swiggy", "lang": "en", "app_package": None, "expected_id": None},
    {"query": "check train status in maps", "lang": "en", "app_package": None, "expected_id": None},
    {"query": "instagram me friend se chat kaise kare", "lang": "hi_mixed", "app_package": None, "expected_id": None},
    {"query": "chrome-la bookmark save pannanum", "lang": "ta_mixed", "app_package": None, "expected_id": None},
]


async def run_calibration() -> dict[str, Any]:
    await init_db()
    records: list[dict[str, Any]] = []
    async with get_session_factory()() as db:
        await import_all_recipes(db, compute_embeddings=True)
        # Ensure descriptions include seeded romanized aliases in DB for offline calibration if missing
        from app.db.models import NavDestinationRow
        from app.nav.labeller import _fallback_descriptions, lint_descriptions_dict
        from sqlalchemy import select

        rows = list((await db.execute(select(NavDestinationRow))).scalars().all())
        for row in rows:
            raw_descs = json.loads(row.descriptions_json)
            if not raw_descs.get("ta_roman") or not raw_descs.get("hi_roman"):
                fb = _fallback_descriptions(row.breadcrumb, row.breadcrumb.rsplit(">", 1)[-1].strip())
                merged = lint_descriptions_dict(
                    {
                        "en": raw_descs.get("en", []),
                        "ta": raw_descs.get("ta", []),
                        "hi": raw_descs.get("hi", []),
                        "ta_roman": raw_descs.get("ta_roman") or fb.get("ta_roman", []),
                        "hi_roman": raw_descs.get("hi_roman") or fb.get("hi_roman", []),
                    }
                )
                row.descriptions_json = merged.model_dump_json()
        await db.commit()

        for case in CALIBRATION_CASES:
            lang = normalize_search_lang(case["lang"], case["query"])
            hits = await search_destinations(
                db,
                case["query"],
                app_package=case["app_package"],
                language=lang,
                top_k=3,
                fallback_on_rate_limit=True,
            )
            top_id = hits[0].destination.id if hits else None
            top_score = float(hits[0].score) if hits else 0.0
            records.append(
                {
                    "query": case["query"],
                    "lang": case["lang"],
                    "expected_id": case["expected_id"],
                    "top_id": top_id,
                    "top_score": round(top_score, 4),
                    "correct_top1": bool(case["expected_id"] and top_id == case["expected_id"]),
                }
            )

    thresholds = [round(0.25 + 0.05 * i, 2) for i in range(14)]  # 0.25 .. 0.90
    total_pos = sum(1 for r in records if r["expected_id"] is not None)
    curve: list[dict[str, Any]] = []
    for thr in thresholds:
        tp = sum(
            1
            for r in records
            if r["expected_id"] is not None and r["top_score"] >= thr and r["correct_top1"]
        )
        fp = sum(
            1
            for r in records
            if r["top_score"] >= thr and not r["correct_top1"]
        )
        precision = tp / (tp + fp) if (tp + fp) > 0 else 1.0
        recall = tp / total_pos if total_pos > 0 else 0.0
        f1 = (2 * precision * recall / (precision + recall)) if (precision + recall) > 0 else 0.0
        curve.append(
            {
                "threshold": thr,
                "tp": tp,
                "fp": fp,
                "precision": round(precision, 4),
                "recall": round(recall, 4),
                "f1": round(f1, 4),
            }
        )

    high_prec = [
        c for c in curve if c["precision"] >= 0.90 and c["tp"] > 0 and c["threshold"] >= 0.60
    ]
    auto_thr = (
        max(high_prec, key=lambda c: (c["f1"], c["threshold"]))["threshold"]
        if high_prec
        else 0.65
    )
    confirm_candidates = [
        c
        for c in curve
        if c["precision"] >= 0.90 and c["tp"] > 0 and c["threshold"] < auto_thr
    ]
    confirm_thr = (
        max(confirm_candidates, key=lambda c: (c["f1"], -c["threshold"]))["threshold"]
        if confirm_candidates
        else 0.40
    )

    payload = {
        "embedder_model": get_settings().embedding_model,
        "total_cases": len(records),
        "positive_cases": total_pos,
        "negative_cases": len(records) - total_pos,
        "recommended_auto_plan_threshold": auto_thr,
        "recommended_confirm_threshold": confirm_thr,
        "curve": curve,
        "records": records,
    }
    out_path = ROOT / "eval" / "calibration.json"
    out_path.write_text(json.dumps(payload, indent=2, ensure_ascii=False), encoding="utf-8")
    return payload


if __name__ == "__main__":
    result = asyncio.run(run_calibration())
    print(f"Auto threshold: {result['recommended_auto_plan_threshold']}, Confirm threshold: {result['recommended_confirm_threshold']}")
    for row in result["curve"]:
        print(
            f"thr={row['threshold']:.2f} prec={row['precision']:.3f} "
            f"rec={row['recall']:.3f} f1={row['f1']:.3f} (tp={row['tp']} fp={row['fp']})"
        )
