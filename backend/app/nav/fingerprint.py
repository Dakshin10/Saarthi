"""Phase 9: Structural fuzzy screen fingerprints over (role, resource_id, class_name)."""
from __future__ import annotations

import hashlib
import json
from typing import Any


def element_structural_token(
    role: str | None,
    resource_id: str | None,
    class_name: str | None = None,
) -> str:
    """Hash structural attributes (role, resource_id, class_name), ignoring visible text."""
    r = (role or "").strip().lower()
    rid = (resource_id or "").strip().lower()
    cls = (class_name or "").strip().lower()
    raw = f"{r}|{rid}|{cls}"
    return hashlib.sha256(raw.encode("utf-8")).hexdigest()[:12]


def compute_fuzzy_fingerprint(elements: list[Any]) -> str:
    """Return a deterministic JSON-serialized sorted list of structural tokens (no text/PII)."""
    tokens: list[str] = []
    seen: dict[str, int] = {}
    for el in elements:
        if isinstance(el, dict):
            role = el.get("role")
            rid = el.get("view_id") or el.get("resource_id")
            cls = el.get("class_name")
        else:
            role = getattr(el, "role", None)
            if role is not None and hasattr(role, "value"):
                role = role.value
            rid = getattr(el, "view_id", None) or getattr(el, "resource_id", None)
            cls = getattr(el, "class_name", None)
        base = element_structural_token(
            str(role) if role is not None else None,
            str(rid) if rid is not None else None,
            str(cls) if cls is not None else None,
        )
        occ = seen.get(base, 0)
        seen[base] = occ + 1
        tokens.append(f"{base}#{occ}")
    return json.dumps(sorted(tokens), separators=(",", ":"))


def parse_fuzzy_fingerprint(raw: str | None) -> set[str]:
    if not raw:
        return set()
    try:
        loaded = json.loads(raw)
        if isinstance(loaded, list):
            return {str(x) for x in loaded}
    except Exception:
        pass
    return {tok for tok in raw.split(",") if tok}


def jaccard_similarity(fp_a: str | None, fp_b: str | None) -> float:
    """Compute Jaccard similarity |A ∩ B| / |A ∪ B| between two fuzzy fingerprints."""
    set_a = parse_fuzzy_fingerprint(fp_a)
    set_b = parse_fuzzy_fingerprint(fp_b)
    if not set_a and not set_b:
        return 1.0
    if not set_a or not set_b:
        return 0.0
    inter = len(set_a & set_b)
    union = len(set_a | set_b)
    return inter / union if union else 0.0
