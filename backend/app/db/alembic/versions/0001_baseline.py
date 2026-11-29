"""Baseline schema tables before embedding metadata columns."""
from __future__ import annotations

from collections.abc import Sequence

import sqlalchemy as sa
from alembic import op

from app.db.models import EmbeddingVector

revision: str = "0001_baseline"
down_revision: str | Sequence[str] | None = None
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None


def _has_table(name: str) -> bool:
    return sa.inspect(op.get_bind()).has_table(name)


def upgrade() -> None:
    if not _has_table("installs"):
        op.create_table(
            "installs",
            sa.Column("install_id", sa.String(length=64), primary_key=True),
            sa.Column(
                "created_at",
                sa.DateTime(timezone=True),
                server_default=sa.func.now(),
            ),
            sa.Column("last_seen_at", sa.DateTime(timezone=True), nullable=True),
        )
    if not _has_table("devices"):
        op.create_table(
            "devices",
            sa.Column("device_id", sa.String(length=64), primary_key=True),
            sa.Column(
                "install_id",
                sa.String(length=64),
                sa.ForeignKey("installs.install_id", ondelete="CASCADE"),
            ),
            sa.Column("token_hash", sa.String(length=128), nullable=False),
            sa.Column("android_sdk", sa.Integer(), nullable=True),
            sa.Column("app_version", sa.String(length=32), nullable=True),
            sa.Column("oem", sa.String(length=64), nullable=True),
            sa.Column(
                "created_at",
                sa.DateTime(timezone=True),
                server_default=sa.func.now(),
            ),
            sa.Column("revoked_at", sa.DateTime(timezone=True), nullable=True),
        )
    if not _has_table("preferences"):
        op.create_table(
            "preferences",
            sa.Column(
                "install_id",
                sa.String(length=64),
                sa.ForeignKey("installs.install_id", ondelete="CASCADE"),
                primary_key=True,
            ),
            sa.Column("language", sa.String(length=8), nullable=False, server_default="en"),
            sa.Column("speech_rate", sa.Float(), nullable=False, server_default="0.9"),
            sa.Column(
                "confirm_before_tap",
                sa.Boolean(),
                nullable=False,
                server_default=sa.true(),
            ),
            sa.Column("allowed_apps_json", sa.Text(), nullable=False, server_default="[]"),
            sa.Column("consent_upload", sa.Boolean(), nullable=False, server_default=sa.false()),
            sa.Column(
                "updated_at",
                sa.DateTime(timezone=True),
                server_default=sa.func.now(),
            ),
        )
    if not _has_table("sessions"):
        op.create_table(
            "sessions",
            sa.Column("session_id", sa.String(length=64), primary_key=True),
            sa.Column(
                "install_id",
                sa.String(length=64),
                sa.ForeignKey("installs.install_id", ondelete="CASCADE"),
            ),
            sa.Column("language", sa.String(length=8), nullable=False, server_default="en"),
            sa.Column(
                "created_at",
                sa.DateTime(timezone=True),
                server_default=sa.func.now(),
            ),
            sa.Column("ended_at", sa.DateTime(timezone=True), nullable=True),
            sa.Column("status", sa.String(length=24), nullable=False, server_default="active"),
        )
    if not _has_table("guidance_runs"):
        op.create_table(
            "guidance_runs",
            sa.Column("run_id", sa.String(length=64), primary_key=True),
            sa.Column(
                "session_id",
                sa.String(length=64),
                sa.ForeignKey("sessions.session_id", ondelete="CASCADE"),
            ),
            sa.Column("intent", sa.String(length=128), nullable=False),
            sa.Column("recipe_id", sa.String(length=128), nullable=True),
            sa.Column("status", sa.String(length=24), nullable=False, server_default="planned"),
            sa.Column("total_steps", sa.Integer(), nullable=False, server_default="0"),
            sa.Column("completed_steps", sa.Integer(), nullable=False, server_default="0"),
            sa.Column("directives_used", sa.Integer(), nullable=False, server_default="0"),
            sa.Column("replans_used", sa.Integer(), nullable=False, server_default="0"),
            sa.Column(
                "started_at",
                sa.DateTime(timezone=True),
                server_default=sa.func.now(),
            ),
            sa.Column("finished_at", sa.DateTime(timezone=True), nullable=True),
        )
    if not _has_table("events"):
        op.create_table(
            "events",
            sa.Column("id", sa.Integer(), primary_key=True, autoincrement=True),
            sa.Column(
                "session_id",
                sa.String(length=64),
                sa.ForeignKey("sessions.session_id", ondelete="CASCADE"),
            ),
            sa.Column("event_type", sa.String(length=32), nullable=False),
            sa.Column("client_event_id", sa.String(length=64), nullable=False),
            sa.Column("ts", sa.DateTime(timezone=True), nullable=False),
            sa.Column("payload_json", sa.Text(), nullable=False, server_default="{}"),
            sa.UniqueConstraint("session_id", "client_event_id", name="uq_events_client_id"),
        )
    if not _has_table("voice_usage_daily"):
        op.create_table(
            "voice_usage_daily",
            sa.Column("id", sa.Integer(), primary_key=True, autoincrement=True),
            sa.Column(
                "install_id",
                sa.String(length=64),
                sa.ForeignKey("installs.install_id", ondelete="CASCADE"),
            ),
            sa.Column("day_utc", sa.String(length=10), nullable=False),
            sa.Column("mint_count", sa.Integer(), nullable=False, server_default="0"),
            sa.Column("audio_seconds", sa.Integer(), nullable=False, server_default="0"),
            sa.Column("suspicious_flag", sa.Boolean(), nullable=False, server_default=sa.false()),
            sa.UniqueConstraint("install_id", "day_utc", name="uq_voice_daily"),
        )
    if not _has_table("nav_apps"):
        op.create_table(
            "nav_apps",
            sa.Column("id", sa.Integer(), primary_key=True, autoincrement=True),
            sa.Column("package", sa.String(length=128), nullable=False),
            sa.Column("version_range", sa.String(length=64), nullable=False),
            sa.Column("oem", sa.String(length=64), nullable=False),
            sa.Column("system_lang", sa.String(length=16), nullable=False),
            sa.Column("display_name", sa.String(length=128), nullable=False),
            sa.Column(
                "created_at",
                sa.DateTime(timezone=True),
                server_default=sa.func.now(),
            ),
            sa.UniqueConstraint(
                "package", "version_range", "oem", "system_lang", name="uq_nav_apps_key"
            ),
        )
    if not _has_table("nav_screens"):
        op.create_table(
            "nav_screens",
            sa.Column("id", sa.Integer(), primary_key=True, autoincrement=True),
            sa.Column(
                "app_id",
                sa.Integer(),
                sa.ForeignKey("nav_apps.id", ondelete="CASCADE"),
            ),
            sa.Column("package", sa.String(length=128), nullable=False),
            sa.Column("version_range", sa.String(length=64), nullable=False),
            sa.Column("oem", sa.String(length=64), nullable=False),
            sa.Column("system_lang", sa.String(length=16), nullable=False),
            sa.Column("signature", sa.String(length=128), nullable=False),
            sa.Column("human_name", sa.String(length=128), nullable=True),
            sa.Column("activity", sa.String(length=256), nullable=True),
            sa.Column("screen_summary_json", sa.Text(), nullable=True),
            sa.Column("is_sensitive", sa.Boolean(), nullable=False, server_default=sa.false()),
            sa.Column("source", sa.String(length=16), nullable=False, server_default="crawl"),
            sa.Column(
                "created_at",
                sa.DateTime(timezone=True),
                server_default=sa.func.now(),
            ),
            sa.UniqueConstraint("app_id", "signature", name="uq_nav_screens_app_sig"),
            sa.UniqueConstraint(
                "package",
                "version_range",
                "oem",
                "system_lang",
                "signature",
                name="uq_nav_screens_key_sig",
            ),
        )
    if not _has_table("nav_elements"):
        op.create_table(
            "nav_elements",
            sa.Column("id", sa.Integer(), primary_key=True, autoincrement=True),
            sa.Column(
                "app_id",
                sa.Integer(),
                sa.ForeignKey("nav_apps.id", ondelete="CASCADE"),
            ),
            sa.Column("package", sa.String(length=128), nullable=False),
            sa.Column("version_range", sa.String(length=64), nullable=False),
            sa.Column("oem", sa.String(length=64), nullable=False),
            sa.Column("system_lang", sa.String(length=16), nullable=False),
            sa.Column("signature", sa.String(length=128), nullable=False),
            sa.Column("selector_key", sa.String(length=256), nullable=False),
            sa.Column("role", sa.String(length=32), nullable=False, server_default="unknown"),
            sa.Column("labels_json", sa.Text(), nullable=False, server_default="[]"),
            sa.Column("view_id", sa.String(length=128), nullable=True),
            sa.Column("region_hint", sa.String(length=32), nullable=False, server_default="any"),
            sa.Column("clickable", sa.Boolean(), nullable=False, server_default=sa.true()),
            sa.Column("scrollable", sa.Boolean(), nullable=False, server_default=sa.false()),
            sa.UniqueConstraint(
                "app_id", "signature", "selector_key", name="uq_nav_elem_app_sig_sel"
            ),
        )
    if not _has_table("nav_edges"):
        op.create_table(
            "nav_edges",
            sa.Column("id", sa.Integer(), primary_key=True, autoincrement=True),
            sa.Column(
                "app_id",
                sa.Integer(),
                sa.ForeignKey("nav_apps.id", ondelete="CASCADE"),
            ),
            sa.Column("package", sa.String(length=128), nullable=False),
            sa.Column("version_range", sa.String(length=64), nullable=False),
            sa.Column("oem", sa.String(length=64), nullable=False),
            sa.Column("system_lang", sa.String(length=16), nullable=False),
            sa.Column("from_signature", sa.String(length=128), nullable=False),
            sa.Column("to_signature", sa.String(length=128), nullable=False),
            sa.Column("selector_key", sa.String(length=256), nullable=False),
            sa.Column("action", sa.String(length=16), nullable=False, server_default="click"),
            sa.Column("source", sa.String(length=16), nullable=False),
            sa.Column("verified_count", sa.Integer(), nullable=False, server_default="1"),
            sa.Column("fail_count", sa.Integer(), nullable=False, server_default="0"),
            sa.Column(
                "last_verified",
                sa.DateTime(timezone=True),
                server_default=sa.func.now(),
            ),
            sa.Column("status", sa.String(length=16), nullable=False, server_default="active"),
            sa.Column("step_caption", sa.Text(), nullable=True),
            sa.Column("speech_text", sa.Text(), nullable=True),
            sa.UniqueConstraint(
                "app_id",
                "from_signature",
                "to_signature",
                "selector_key",
                "action",
                name="uq_nav_edge",
            ),
        )
    if not _has_table("nav_destinations"):
        op.create_table(
            "nav_destinations",
            sa.Column("pk", sa.Integer(), primary_key=True, autoincrement=True),
            sa.Column("id", sa.String(length=128), nullable=False),
            sa.Column(
                "app_id",
                sa.Integer(),
                sa.ForeignKey("nav_apps.id", ondelete="CASCADE"),
            ),
            sa.Column("package", sa.String(length=128), nullable=False),
            sa.Column("version_range", sa.String(length=64), nullable=False),
            sa.Column("oem", sa.String(length=64), nullable=False),
            sa.Column("system_lang", sa.String(length=16), nullable=False),
            sa.Column("screen_signature", sa.String(length=128), nullable=False),
            sa.Column("target_control_json", sa.Text(), nullable=True),
            sa.Column("breadcrumb", sa.Text(), nullable=False),
            sa.Column("descriptions_json", sa.Text(), nullable=False),
            sa.Column("embedding", EmbeddingVector(), nullable=True),
            sa.Column("sensitive", sa.Boolean(), nullable=False, server_default=sa.false()),
            sa.Column("source", sa.String(length=16), nullable=False, server_default="recipe"),
            sa.Column("needs_review", sa.Boolean(), nullable=False, server_default=sa.false()),
            sa.Column(
                "created_at",
                sa.DateTime(timezone=True),
                server_default=sa.func.now(),
            ),
            sa.Column(
                "updated_at",
                sa.DateTime(timezone=True),
                server_default=sa.func.now(),
            ),
            sa.UniqueConstraint("app_id", "id", name="uq_nav_dest_app_id"),
            sa.UniqueConstraint(
                "package", "version_range", "oem", "system_lang", "id", name="uq_nav_dest_key"
            ),
        )


def downgrade() -> None:
    for tbl in (
        "nav_destinations",
        "nav_edges",
        "nav_elements",
        "nav_screens",
        "nav_apps",
        "voice_usage_daily",
        "events",
        "guidance_runs",
        "sessions",
        "preferences",
        "devices",
        "installs",
    ):
        if _has_table(tbl):
            op.drop_table(tbl)
