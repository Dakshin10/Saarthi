"""Drift test ensuring generated Android/Dart offline recipes match backend recipes."""
from __future__ import annotations

import importlib.util
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]
SCRIPT_PATH = REPO_ROOT / "scripts" / "generate_offline_recipes.py"


def _load_generator():
    spec = importlib.util.spec_from_file_location("generate_offline_recipes", SCRIPT_PATH)
    assert spec is not None and spec.loader is not None
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


def test_generated_offline_recipes_have_no_drift() -> None:
    gen = _load_generator()
    expected = gen.build_outputs()
    assert expected, "Expected at least one generated recipe output"

    for path, expected_content in expected.items():
        assert path.exists(), (
            f"Missing generated file: {path}. Run scripts/generate_offline_recipes.py"
        )
        actual_content = path.read_text(encoding="utf-8")
        assert actual_content == expected_content, (
            f"Generated file {path} drifted from backend/app/recipes/. "
            "Re-run python scripts/generate_offline_recipes.py"
        )
