"""Phase 3: App Memory schema (nav_screens cols + subtasks/elements/task_memory)."""
from __future__ import annotations

import sqlalchemy as sa
from alembic import op

from app.db.models import EmbeddingVector

revision = "0005_app_memory"
down_revision = "0004_trace_logging"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.add_column("nav_screens", sa.Column("page_key", sa.String(length=128), nullable=True))
    op.add_column("nav_screens", sa.Column("page_description", sa.Text(), nullable=True))
    op.add_column("nav_screens", sa.Column("page_summary_json", sa.Text(), nullable=True))
    op.add_column("nav_screens", sa.Column("app_version", sa.String(length=64), nullable=True))
    op.add_column(
        "nav_screens",
        sa.Column("explored_at", sa.DateTime(timezone=True), nullable=True),
    )
    op.create_index("idx_nav_screens_page_key", "nav_screens", ["package", "page_key"])

    op.create_table(
        "nav_subtasks",
        sa.Column("id", sa.Integer(), primary_key=True, autoincrement=True),
        sa.Column(
            "app_id",
            sa.Integer(),
            sa.ForeignKey("nav_apps.id", ondelete="CASCADE"),
            nullable=False,
        ),
        sa.Column("package", sa.String(length=128), nullable=False),
        sa.Column("page_key", sa.String(length=128), nullable=False),
        sa.Column("title", sa.String(length=256), nullable=False),
        sa.Column("goal", sa.Text(), nullable=False),
        sa.Column("steps_json", sa.Text(), nullable=False),
        sa.Column("verified_count", sa.Integer(), nullable=False, server_default="1"),
        sa.Column("fail_count", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("status", sa.String(length=16), nullable=False, server_default="active"),
        sa.Column(
            "created_at",
            sa.DateTime(timezone=True),
            server_default=sa.text("now()"),
            nullable=False,
        ),
        sa.Column(
            "updated_at",
            sa.DateTime(timezone=True),
            server_default=sa.text("now()"),
            nullable=False,
        ),
        sa.UniqueConstraint("app_id", "page_key", "title", name="uq_nav_subtask_app_page_title"),
    )
    op.create_index("idx_nav_subtasks_pkg_page", "nav_subtasks", ["package", "page_key"])

    op.create_table(
        "nav_element_knowledge",
        sa.Column("id", sa.Integer(), primary_key=True, autoincrement=True),
        sa.Column(
            "app_id",
            sa.Integer(),
            sa.ForeignKey("nav_apps.id", ondelete="CASCADE"),
            nullable=False,
        ),
        sa.Column("package", sa.String(length=128), nullable=False),
        sa.Column("page_key", sa.String(length=128), nullable=False),
        sa.Column("selector_key", sa.String(length=256), nullable=False),
        sa.Column("label", sa.Text(), nullable=False),
        sa.Column("role_hint", sa.String(length=64), nullable=True),
        sa.Column("description", sa.Text(), nullable=True),
        sa.Column("lead_to_page_key", sa.String(length=128), nullable=True),
        sa.Column("lead_to_description", sa.Text(), nullable=True),
        sa.Column("verified_count", sa.Integer(), nullable=False, server_default="1"),
        sa.Column("fail_count", sa.Integer(), nullable=False, server_default="0"),
        sa.Column(
            "updated_at",
            sa.DateTime(timezone=True),
            server_default=sa.text("now()"),
            nullable=False,
        ),
        sa.UniqueConstraint(
            "app_id", "page_key", "selector_key", name="uq_nav_elem_know_unique"
        ),
    )
    op.create_index(
        "idx_nav_elem_know_pkg_page", "nav_element_knowledge", ["package", "page_key"]
    )

    op.create_table(
        "nav_task_memory",
        sa.Column("id", sa.Integer(), primary_key=True, autoincrement=True),
        sa.Column("package", sa.String(length=128), nullable=False),
        sa.Column("version_range", sa.String(length=64), nullable=False, server_default="*"),
        sa.Column("app_version", sa.String(length=64), nullable=False, server_default="*"),
        sa.Column("oem", sa.String(length=64), nullable=False, server_default="generic"),
        sa.Column("task_id", sa.String(length=128), nullable=False),
        sa.Column("goal", sa.Text(), nullable=False),
        sa.Column("descriptions_json", sa.Text(), nullable=False),
        sa.Column("steps_json", sa.Text(), nullable=False),
        sa.Column("path_hash", sa.String(length=64), nullable=False),
        sa.Column("embedding", EmbeddingVector(), nullable=True),
        sa.Column("embedding_model", sa.String(length=128), nullable=True),
        sa.Column("embedding_version", sa.String(length=64), nullable=True),
        sa.Column("source", sa.String(length=16), nullable=False, server_default="learned"),
        sa.Column("status", sa.String(length=16), nullable=False, server_default="candidate"),
        sa.Column("success_count", sa.Integer(), nullable=False, server_default="1"),
        sa.Column("fail_count", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("distinct_installs", sa.Integer(), nullable=False, server_default="1"),
        sa.Column("install_ids_json", sa.Text(), nullable=False, server_default="[]"),
        sa.Column("needs_reverify", sa.Boolean(), nullable=False, server_default=sa.false()),
        sa.Column(
            "created_at",
            sa.DateTime(timezone=True),
            server_default=sa.text("now()"),
            nullable=False,
        ),
        sa.Column(
            "updated_at",
            sa.DateTime(timezone=True),
            server_default=sa.text("now()"),
            nullable=False,
        ),
        sa.Column(
            "last_verified",
            sa.DateTime(timezone=True),
            server_default=sa.text("now()"),
            nullable=False,
        ),
        sa.UniqueConstraint(
            "package", "version_range", "oem", "task_id", name="uq_nav_task_memory_key"
        ),
    )
    op.create_index("idx_nav_task_memory_pkg_status", "nav_task_memory", ["package", "status"])


def downgrade() -> None:
    op.drop_index("idx_nav_task_memory_pkg_status", table_name="nav_task_memory")
    op.drop_table("nav_task_memory")
    op.drop_index("idx_nav_elem_know_pkg_page", table_name="nav_element_knowledge")
    op.drop_table("nav_element_knowledge")
    op.drop_index("idx_nav_subtasks_pkg_page", table_name="nav_subtasks")
    op.drop_table("nav_subtasks")
    op.drop_index("idx_nav_screens_page_key", table_name="nav_screens")
    op.drop_column("nav_screens", "explored_at")
    op.drop_column("nav_screens", "app_version")
    op.drop_column("nav_screens", "page_summary_json")
    op.drop_column("nav_screens", "page_description")
    op.drop_column("nav_screens", "page_key")
