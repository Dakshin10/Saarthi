"""Add fuzzy_fingerprint columns to nav_screens and nav_destinations."""
from __future__ import annotations

import sqlalchemy as sa
from alembic import op

revision = "0003_fuzzy_fingerprint"
down_revision = "0002_embedding_versioning"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.add_column("nav_screens", sa.Column("fuzzy_fingerprint", sa.Text(), nullable=True))
    op.add_column("nav_destinations", sa.Column("fuzzy_fingerprint", sa.Text(), nullable=True))


def downgrade() -> None:
    op.drop_column("nav_destinations", "fuzzy_fingerprint")
    op.drop_column("nav_screens", "fuzzy_fingerprint")
