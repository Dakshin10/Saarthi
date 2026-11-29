"""Phase 5 tests: offline Memory Packs with 256-dim int8 Matryoshka embeddings & ETag 304."""
from __future__ import annotations

import json

import pytest
from fastapi.testclient import TestClient

from app.db.database import get_session_factory
from app.main import app
from app.nav.importer import import_all_recipes
from app.nav.memory import record_completed_task
from app.nav.packs import (
    MATRYOSHKA_DIMS,
    MAX_PACK_BYTES,
    build_app_memory_pack,
    matryoshka_quantize_int8,
)


def test_matryoshka_quantize_int8_dims_and_range() -> None:
    vec = [float(i + 1) / 500.0 for i in range(768)]
    q8 = matryoshka_quantize_int8(vec, dims=MATRYOSHKA_DIMS)
    assert len(q8) == 256
    assert all(isinstance(v, int) and -127 <= v <= 127 for v in q8)
    assert any(v != 0 for v in q8)


@pytest.mark.asyncio
async def test_memory_pack_endpoint_size_cap_and_etag_304() -> None:
    async with get_session_factory()() as db:
        await import_all_recipes(db, compute_embeddings=True)
        for _idx, inst in enumerate(("inst_p5_a", "inst_p5_b")):
            await record_completed_task(
                db,
                install_id=inst,
                consent_trace=True,
                package="com.whatsapp",
                goal="Mute group chat alerts",
                steps=[
                    {
                        "from_signature": "wa_home",
                        "to_signature": "wa_mute",
                        "selector_key": "mute_btn",
                        "target_label": "Mute notifications",
                        "action": "click",
                        "caption_text": "Tap Mute notifications",
                    }
                ],
            )
        await db.commit()

        pack, etag = await build_app_memory_pack(db, package="com.whatsapp")
        assert pack["embedding_dim"] == 256
        assert pack["quantization"] == "int8"
        assert len(pack["tasks"]) >= 2
        assert len(pack["tasks"][0]["emb_q8"]) == 256
        assert len(json.dumps(pack).encode("utf-8")) < MAX_PACK_BYTES

    with TestClient(app) as client:
        manifests = client.get("/v1/nav/packs")
        assert manifests.status_code == 200
        assert any(p["package"] == "com.whatsapp" for p in manifests.json()["packs"])

        r1 = client.get("/v1/nav/packs?package=com.whatsapp")
        assert r1.status_code == 200
        server_etag = r1.headers.get("etag")
        assert server_etag == etag
        assert len(r1.content) < MAX_PACK_BYTES

        r2 = client.get(
            "/v1/nav/packs?package=com.whatsapp",
            headers={"If-None-Match": server_etag},
        )
        assert r2.status_code == 304
