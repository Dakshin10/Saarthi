"""Log-lint tests — invariant G4: no transcripts, screen text or contact names in log output."""
from __future__ import annotations

import ast
from pathlib import Path

FORBIDDEN_FIELDS = [
    "transcript",
    "screen_text",
    "contact_name",
    "contact",
    "message_text",
    "otp",
    "password",
]

BACKEND_DIR = Path(__file__).parent.parent.parent / "app"


def collect_log_calls(source: str) -> list[str]:
    """Extract string literals and keyword arg names passed to log calls."""
    results: list[str] = []
    try:
        tree = ast.parse(source)
    except SyntaxError:
        return results
    log_methods = {"info", "warning", "error", "debug", "bind"}
    for node in ast.walk(tree):
        if isinstance(node, ast.Call):
            func = node.func
            if isinstance(func, ast.Attribute) and func.attr in log_methods:
                for kw in node.keywords:
                    val = kw.value
                    if isinstance(val, ast.Constant) and isinstance(val.value, str):
                        results.append(f"{kw.arg}={val.value}")
                    elif kw.arg:
                        results.append(kw.arg)
    return results


def test_no_forbidden_fields_in_log_statements() -> None:
    violations: list[str] = []
    for py_file in BACKEND_DIR.rglob("*.py"):
        source = py_file.read_text(encoding="utf-8")
        for log_call in collect_log_calls(source):
            for field in FORBIDDEN_FIELDS:
                if field in log_call.lower():
                    violations.append(f"{py_file}:{log_call}")
    assert not violations, "Forbidden fields in log calls:\n" + "\n".join(violations)
