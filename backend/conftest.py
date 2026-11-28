"""Pytest configuration — sets env vars for tests that don't need a real DB."""
from __future__ import annotations

import os

# Provide dummy env vars so Settings doesn't fail in unit tests
os.environ.setdefault("DATABASE_URL", "postgresql+asyncpg://saarthi:saarthi_dev@localhost:5432/saarthi")
os.environ.setdefault("WISPR_ORG_KEY", "ci-placeholder")
os.environ.setdefault("GEMINI_API_KEY", "ci-placeholder")
os.environ.setdefault("JWT_SECRET", "ci-test-secret-32chars-padded!!")
os.environ.setdefault("APP_ENV", "test")
