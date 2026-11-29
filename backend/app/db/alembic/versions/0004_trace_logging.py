"""Add preferences.consent_trace and trace_logs table for Phase 10."""
from __future__ import annotations

import sqlalchemy as sa
from alembic import op

revision = "0004_trace_logging"
down_revision = "0003_fuzzy_fingerprint"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.add_column(
        "preferences",
        sa.Column("consent_trace", sa.Boolean(), nullable=False, server_default=sa.false()),
    )
    op.create_table(
        "trace_logs",
        sa.Column("id", sa.Integer(), primary_key=True, autoincrement=True),
        sa.Column("install_id", sa.String(length=64), nullable=False),
        sa.Column("package", sa.String(length=128), nullable=False),
        sa.Column("version_range", sa.String(length=64), nullable=False, server_default="*"),
        sa.Column("oem", sa.String(length=64), nullable=False, server_default="generic"),
        sa.Column("goal", sa.Text(), nullable=False),
        sa.Column("path_hash", sa.String(length=64), nullable=False),
        sa.Column("steps_json", sa.Text(), nullable=False),
        sa.Column("status", sa.String(length=32), nullable=False, server_default="success"),
        sa.Column("promoted", sa.Boolean(), nullable=False, server_default=sa.false()),
        sa.Column(
            "created_at",
            sa.DateTime(timezone=True),
            server_default=sa.func.now(),
            nullable=False,
        ),
    )
    op.create_index(
        "idx_trace_logs_path_hash",
        "trace_logs",
        ["package", "version_range", "oem", "path_hash"],
    )


def downgrade() -> None:
    op.drop_index("idx_trace_logs_path_hash", table_name="trace_logs")
    op.drop_table("trace_logs")
    op.drop_column("preferences", "consent_trace")
