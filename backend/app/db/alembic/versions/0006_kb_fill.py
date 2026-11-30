"""KB Fill: seed/teach/verify columns on nav_destinations & nav_edges + teach/verify tables."""
from __future__ import annotations

import sqlalchemy as sa
from alembic import op

revision = "0006_kb_fill"
down_revision = "0005_app_memory"
branch_labels = None
depends_on = None


def upgrade() -> None:
    # Additive columns on nav_destinations
    op.add_column(
        "nav_destinations",
        sa.Column("status", sa.String(length=16), nullable=False, server_default="active"),
    )
    op.add_column(
        "nav_destinations",
        sa.Column("evidence", sa.String(length=32), nullable=False, server_default="recipe"),
    )
    op.add_column(
        "nav_destinations",
        sa.Column("seed_task_id", sa.String(length=128), nullable=True),
    )
    op.add_column("nav_destinations", sa.Column("sources_json", sa.Text(), nullable=True))
    op.add_column("nav_destinations", sa.Column("done_when_json", sa.Text(), nullable=True))
    op.add_column(
        "nav_destinations",
        sa.Column("teach_recordings_count", sa.Integer(), nullable=False, server_default="0"),
    )
    op.add_column(
        "nav_destinations",
        sa.Column("replay_pass_count", sa.Integer(), nullable=False, server_default="0"),
    )
    op.add_column(
        "nav_destinations",
        sa.Column("replay_fail_count", sa.Integer(), nullable=False, server_default="0"),
    )
    op.add_column(
        "nav_destinations",
        sa.Column("last_replay_at", sa.DateTime(timezone=True), nullable=True),
    )
    op.add_column(
        "nav_destinations",
        sa.Column("verified_app_version_code", sa.Integer(), nullable=True),
    )
    op.add_column(
        "nav_destinations",
        sa.Column("verified_os_build", sa.String(length=128), nullable=True),
    )
    op.add_column(
        "nav_destinations",
        sa.Column("recent_outcomes_json", sa.Text(), nullable=False, server_default="[]"),
    )
    op.add_column(
        "nav_destinations",
        sa.Column("synthetic_utterances_json", sa.Text(), nullable=True),
    )
    op.create_index("idx_nav_dest_status_source", "nav_destinations", ["status", "source"])

    # Additive columns on nav_edges
    op.add_column(
        "nav_edges",
        sa.Column("step_type", sa.String(length=32), nullable=False, server_default="tap"),
    )
    op.add_column("nav_edges", sa.Column("expected_after_json", sa.Text(), nullable=True))
    op.add_column(
        "nav_edges",
        sa.Column("locale_independent", sa.Boolean(), nullable=False, server_default=sa.false()),
    )
    op.add_column("nav_edges", sa.Column("label_variants_json", sa.Text(), nullable=True))

    # Teach Mode recordings table
    op.create_table(
        "nav_teach_recordings",
        sa.Column("id", sa.Integer(), primary_key=True, autoincrement=True),
        sa.Column("seed_task_id", sa.String(length=128), nullable=True),
        sa.Column("destination_id", sa.String(length=128), nullable=True),
        sa.Column("package", sa.String(length=128), nullable=False),
        sa.Column("oem_family", sa.String(length=64), nullable=False),
        sa.Column("os_skin", sa.String(length=64), nullable=True),
        sa.Column("os_version", sa.String(length=64), nullable=True),
        sa.Column("ui_locale", sa.String(length=32), nullable=False, server_default="en"),
        sa.Column("app_version_code", sa.Integer(), nullable=True),
        sa.Column("os_build", sa.String(length=128), nullable=True),
        sa.Column("path_hash", sa.String(length=64), nullable=False),
        sa.Column("steps_json", sa.Text(), nullable=False),
        sa.Column("done_when_json", sa.Text(), nullable=False, server_default="[]"),
        sa.Column("teacher_id", sa.String(length=64), nullable=False, server_default="admin"),
        sa.Column(
            "created_at",
            sa.DateTime(timezone=True),
            server_default=sa.text("now()"),
            nullable=False,
        ),
    )
    op.create_index(
        "idx_nav_teach_task_oem", "nav_teach_recordings", ["seed_task_id", "oem_family"]
    )

    # Host-side replay verification runs table
    op.create_table(
        "nav_verify_runs",
        sa.Column("id", sa.Integer(), primary_key=True, autoincrement=True),
        sa.Column("destination_id", sa.String(length=128), nullable=False),
        sa.Column("package", sa.String(length=128), nullable=False),
        sa.Column("oem_family", sa.String(length=64), nullable=False),
        sa.Column("ui_locale", sa.String(length=32), nullable=False, server_default="en"),
        sa.Column("app_version_code", sa.Integer(), nullable=True),
        sa.Column("os_build", sa.String(length=128), nullable=True),
        sa.Column("passed", sa.Boolean(), nullable=False),
        sa.Column("total_duration_ms", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("step_results_json", sa.Text(), nullable=False, server_default="[]"),
        sa.Column("error_reason", sa.Text(), nullable=True),
        sa.Column(
            "ran_at",
            sa.DateTime(timezone=True),
            server_default=sa.text("now()"),
            nullable=False,
        ),
    )
    op.create_index("idx_nav_verify_dest_oem", "nav_verify_runs", ["destination_id", "oem_family"])


def downgrade() -> None:
    op.drop_index("idx_nav_verify_dest_oem", table_name="nav_verify_runs")
    op.drop_table("nav_verify_runs")
    op.drop_index("idx_nav_teach_task_oem", table_name="nav_teach_recordings")
    op.drop_table("nav_teach_recordings")
    op.drop_column("nav_edges", "label_variants_json")
    op.drop_column("nav_edges", "locale_independent")
    op.drop_column("nav_edges", "expected_after_json")
    op.drop_column("nav_edges", "step_type")
    op.drop_index("idx_nav_dest_status_source", table_name="nav_destinations")
    op.drop_column("nav_destinations", "synthetic_utterances_json")
    op.drop_column("nav_destinations", "recent_outcomes_json")
    op.drop_column("nav_destinations", "verified_os_build")
    op.drop_column("nav_destinations", "verified_app_version_code")
    op.drop_column("nav_destinations", "last_replay_at")
    op.drop_column("nav_destinations", "replay_fail_count")
    op.drop_column("nav_destinations", "replay_pass_count")
    op.drop_column("nav_destinations", "teach_recordings_count")
    op.drop_column("nav_destinations", "done_when_json")
    op.drop_column("nav_destinations", "sources_json")
    op.drop_column("nav_destinations", "seed_task_id")
    op.drop_column("nav_destinations", "evidence")
    op.drop_column("nav_destinations", "status")
