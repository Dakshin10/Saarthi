"""Add embedding_model and embedding_version columns to nav_destinations."""
from __future__ import annotations

from collections.abc import Sequence

import sqlalchemy as sa
from alembic import op

revision: str = "0002_embedding_versioning"
down_revision: str | Sequence[str] | None = "0001_baseline"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None


def _dest_columns() -> set[str]:
    insp = sa.inspect(op.get_bind())
    return {col["name"] for col in insp.get_columns("nav_destinations")}


def _dest_indexes() -> set[str]:
    insp = sa.inspect(op.get_bind())
    return {str(idx["name"]) for idx in insp.get_indexes("nav_destinations") if idx.get("name")}


def upgrade() -> None:
    existing_cols = _dest_columns()
    with op.batch_alter_table("nav_destinations") as batch_op:
        if "embedding_model" not in existing_cols:
            batch_op.add_column(
                sa.Column("embedding_model", sa.String(length=128), nullable=True)
            )
        if "embedding_version" not in existing_cols:
            batch_op.add_column(
                sa.Column("embedding_version", sa.String(length=64), nullable=True)
            )

    if "idx_nav_destinations_emb_model" not in _dest_indexes():
        op.create_index(
            "idx_nav_destinations_emb_model",
            "nav_destinations",
            ["embedding_model", "embedding_version"],
        )


def downgrade() -> None:
    if "idx_nav_destinations_emb_model" in _dest_indexes():
        op.drop_index("idx_nav_destinations_emb_model", table_name="nav_destinations")

    existing_cols = _dest_columns()
    with op.batch_alter_table("nav_destinations") as batch_op:
        if "embedding_version" in existing_cols:
            batch_op.drop_column("embedding_version")
        if "embedding_model" in existing_cols:
            batch_op.drop_column("embedding_model")
