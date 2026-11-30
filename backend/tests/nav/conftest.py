"""Nav test conftest: wipes the SQLite test DB before every async test so each test
starts with a clean slate. Prevents cross-test contamination from shared test.db state."""
from __future__ import annotations

from collections.abc import AsyncGenerator

import pytest

from app.db.database import init_db


@pytest.fixture(autouse=True)
async def clean_db() -> AsyncGenerator[None, None]:
    """Drop and recreate all tables before and after each test in the nav suite."""
    await init_db(drop_first=True)
    yield
    await init_db(drop_first=True)
