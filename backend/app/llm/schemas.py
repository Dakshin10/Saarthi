"""JSON schema normalization for OpenAI/Groq strict json_schema mode."""
from __future__ import annotations

from copy import deepcopy
from typing import Any


def _normalize_node(node: Any) -> Any:
    if isinstance(node, list):
        return [_normalize_node(item) for item in node]
    if not isinstance(node, dict):
        return node

    out: dict[str, Any] = {k: _normalize_node(v) for k, v in node.items()}

    # Simplify anyOf nullable patterns [T, null] -> type list or nullable union
    any_of = out.get("anyOf")
    if isinstance(any_of, list) and len(any_of) == 2:
        non_null = [s for s in any_of if isinstance(s, dict) and s.get("type") != "null"]
        has_null = any(isinstance(s, dict) and s.get("type") == "null" for s in any_of)
        if has_null and len(non_null) == 1:
            base = dict(non_null[0])
            base_type = base.get("type")
            if isinstance(base_type, str):
                base["type"] = [base_type, "null"]
                for keep_key in ("description", "default"):
                    if keep_key in out and keep_key not in base:
                        base[keep_key] = out[keep_key]
                return base

    props = out.get("properties")
    if out.get("type") == "object" or isinstance(props, dict):
        out["type"] = "object"
        out["additionalProperties"] = False
        if isinstance(props, dict):
            out["required"] = list(props.keys())
        else:
            out["properties"] = {}
            out["required"] = []

    if "$defs" in out and isinstance(out["$defs"], dict):
        out["$defs"] = {k: _normalize_node(v) for k, v in out["$defs"].items()}

    return out


def to_strict_json_schema(schema: dict[str, Any]) -> dict[str, Any]:
    """Return a strict JSON Schema copy compatible with Groq gpt-oss json_schema mode."""
    copied = deepcopy(schema)
    normalized = _normalize_node(copied)
    if not isinstance(normalized, dict):
        return {"type": "object", "properties": {}, "required": [], "additionalProperties": False}
    if "type" not in normalized:
        normalized["type"] = "object"
        normalized.setdefault("properties", {})
        normalized.setdefault("required", [])
        normalized["additionalProperties"] = False
    return normalized
