"""SQLAlchemy ORM models for Saarthi backend (06 §4)."""
from __future__ import annotations

import json
import os
from datetime import datetime
from typing import Any

from sqlalchemy import (
    Boolean,
    DateTime,
    Float,
    ForeignKey,
    Index,
    Integer,
    String,
    Text,
    UniqueConstraint,
    func,
)
from sqlalchemy.engine import Dialect
from sqlalchemy.orm import Mapped, mapped_column, relationship
from sqlalchemy.types import TypeDecorator, UserDefinedType

from app.core import config as app_config
from app.db.database import Base


class _PgVectorType(UserDefinedType[Any]):
    cache_ok = True

    def __init__(self, dim: int = 768) -> None:
        self.dim = dim

    def get_col_spec(self, **_kw: Any) -> str:
        return f"VECTOR({self.dim})"


class EmbeddingVector(TypeDecorator[list[float]]):
    """Stores pgvector VECTOR(dim) in Postgres and JSON float arrays in SQLite."""

    impl = Text
    cache_ok = True

    def __init__(self, dim: int | None = None) -> None:
        super().__init__()
        self._configured_dim = dim

    @property
    def dim(self) -> int:
        if self._configured_dim is not None:
            return self._configured_dim
        if app_config._settings is not None:
            return app_config._settings.embedding_dim
        try:
            return int(os.environ.get("EMBEDDING_DIM", "768"))
        except ValueError:
            return 768

    def __repr__(self) -> str:
        return f"EmbeddingVector(dim={self.dim})"

    def load_dialect_impl(self, dialect: Dialect) -> Any:
        if dialect.name == "postgresql":
            return dialect.type_descriptor(_PgVectorType(self.dim))
        return dialect.type_descriptor(Text())

    def process_bind_param(
        self, value: list[float] | None, dialect: Dialect
    ) -> str | None:
        if value is None:
            return None
        floats = [float(x) for x in value]
        if dialect.name == "postgresql":
            return "[" + ",".join(f"{x:.7g}" for x in floats) + "]"
        return json.dumps(floats)

    def process_result_value(
        self, value: Any, _dialect: Dialect
    ) -> list[float] | None:
        if value is None:
            return None
        if isinstance(value, (list, tuple)):
            return [float(x) for x in value]
        raw = str(value).strip()
        if not raw:
            return None
        parsed = json.loads(raw)
        if not isinstance(parsed, list):
            return None
        return [float(x) for x in parsed]


class Install(Base):
    __tablename__ = "installs"

    install_id: Mapped[str] = mapped_column(String(64), primary_key=True)
    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now()
    )
    last_seen_at: Mapped[datetime | None] = mapped_column(
        DateTime(timezone=True), nullable=True
    )
    app_version: Mapped[str | None] = mapped_column(String(32), nullable=True)
    android_sdk: Mapped[int | None] = mapped_column(Integer, nullable=True)
    device_model: Mapped[str | None] = mapped_column(String(128), nullable=True)
    status: Mapped[str] = mapped_column(String(16), default="active")

    preferences: Mapped[Preference | None] = relationship(
        back_populates="install", cascade="all, delete-orphan", uselist=False
    )
    consents: Mapped[list[Consent]] = relationship(
        back_populates="install", cascade="all, delete-orphan"
    )
    sessions: Mapped[list[Session]] = relationship(
        back_populates="install", cascade="all, delete-orphan"
    )
    usage: Mapped[list[UsageVoice]] = relationship(
        back_populates="install", cascade="all, delete-orphan"
    )


class Preference(Base):
    __tablename__ = "preferences"

    install_id: Mapped[str] = mapped_column(
        ForeignKey("installs.install_id", ondelete="CASCADE"), primary_key=True
    )
    language: Mapped[str] = mapped_column(String(16), default="ta_mixed")
    caption_script: Mapped[str] = mapped_column(String(16), default="tamil")
    speech_rate: Mapped[float] = mapped_column(Float, default=0.85)
    guidance_mode: Mapped[str] = mapped_column(String(32), default="step_by_step")
    echo_enabled: Mapped[bool] = mapped_column(Boolean, default=True)
    visual_fallback: Mapped[bool] = mapped_column(Boolean, default=False)
    share_contact_names: Mapped[bool] = mapped_column(Boolean, default=False)
    consent_trace: Mapped[bool] = mapped_column(Boolean, default=False)
    updated_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), onupdate=func.now()
    )

    install: Mapped[Install] = relationship(back_populates="preferences")


class Consent(Base):
    __tablename__ = "consents"

    install_id: Mapped[str] = mapped_column(
        ForeignKey("installs.install_id", ondelete="CASCADE"), primary_key=True
    )
    consent_type: Mapped[str] = mapped_column(String(32), primary_key=True)
    version: Mapped[str] = mapped_column(String(16), primary_key=True)
    granted: Mapped[bool] = mapped_column(Boolean, nullable=False)
    at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())

    install: Mapped[Install] = relationship(back_populates="consents")


class Session(Base):
    __tablename__ = "sessions"

    session_id: Mapped[str] = mapped_column(String(64), primary_key=True)
    install_id: Mapped[str] = mapped_column(
        ForeignKey("installs.install_id", ondelete="CASCADE")
    )
    started_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now()
    )
    ended_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)
    entry_point: Mapped[str | None] = mapped_column(String(64), nullable=True)
    outcome: Mapped[str | None] = mapped_column(String(32), nullable=True)
    last_event_seq: Mapped[int] = mapped_column(Integer, default=0)
    last_response_json: Mapped[str | None] = mapped_column(Text, nullable=True)

    install: Mapped[Install] = relationship(back_populates="sessions")
    task_runs: Mapped[list[TaskRun]] = relationship(
        back_populates="session", cascade="all, delete-orphan"
    )
    checkpoints: Mapped[list[LangGraphCheckpoint]] = relationship(
        back_populates="session", cascade="all, delete-orphan"
    )


class TaskRun(Base):
    __tablename__ = "task_runs"

    task_id: Mapped[str] = mapped_column(String(64), primary_key=True)
    session_id: Mapped[str] = mapped_column(
        ForeignKey("sessions.session_id", ondelete="CASCADE")
    )
    intent: Mapped[str | None] = mapped_column(String(64), nullable=True)
    app_package: Mapped[str | None] = mapped_column(String(128), nullable=True)
    recipe_id: Mapped[str | None] = mapped_column(String(128), nullable=True)
    steps_total: Mapped[int | None] = mapped_column(Integer, nullable=True)
    steps_completed: Mapped[int | None] = mapped_column(Integer, nullable=True)
    recoveries: Mapped[int] = mapped_column(Integer, default=0)
    replans: Mapped[int] = mapped_column(Integer, default=0)
    gemini_calls: Mapped[int] = mapped_column(Integer, default=0)
    duration_ms: Mapped[int | None] = mapped_column(Integer, nullable=True)
    outcome: Mapped[str | None] = mapped_column(String(32), nullable=True)

    session: Mapped[Session] = relationship(back_populates="task_runs")
    step_events: Mapped[list[StepEvent]] = relationship(
        back_populates="task_run", cascade="all, delete-orphan"
    )


class StepEvent(Base):
    __tablename__ = "step_events"

    id: Mapped[int] = mapped_column(Integer, primary_key=True, autoincrement=True)
    task_id: Mapped[str] = mapped_column(
        ForeignKey("task_runs.task_id", ondelete="CASCADE")
    )
    step_id: Mapped[str | None] = mapped_column(String(64), nullable=True)
    kind: Mapped[str | None] = mapped_column(String(32), nullable=True)
    path: Mapped[str | None] = mapped_column(String(16), nullable=True)
    latency_ms: Mapped[int | None] = mapped_column(Integer, nullable=True)
    at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())

    task_run: Mapped[TaskRun] = relationship(back_populates="step_events")


class UsageVoice(Base):
    __tablename__ = "usage_voice"

    install_id: Mapped[str] = mapped_column(
        ForeignKey("installs.install_id", ondelete="CASCADE"), primary_key=True
    )
    day: Mapped[str] = mapped_column(String(10), primary_key=True)  # YYYY-MM-DD
    seconds: Mapped[int] = mapped_column(Integer, default=0)
    utterances: Mapped[int] = mapped_column(Integer, default=0)
    token_mints: Mapped[int] = mapped_column(Integer, default=0)
    fallbacks: Mapped[int] = mapped_column(Integer, default=0)

    install: Mapped[Install] = relationship(back_populates="usage")


class LangGraphCheckpoint(Base):
    __tablename__ = "langgraph_checkpoints"

    session_id: Mapped[str] = mapped_column(
        ForeignKey("sessions.session_id", ondelete="CASCADE"), primary_key=True
    )
    checkpoint_json: Mapped[str] = mapped_column(Text, default="{}")
    updated_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), onupdate=func.now()
    )

    session: Mapped[Session] = relationship(back_populates="checkpoints")


class NavAppRow(Base):
    __tablename__ = "nav_apps"
    __table_args__ = (
        UniqueConstraint("package", "version_range", "oem", "system_lang", name="uq_nav_app_key"),
    )

    id: Mapped[int] = mapped_column(Integer, primary_key=True, autoincrement=True)
    package: Mapped[str] = mapped_column(String(128), nullable=False)
    display_name: Mapped[str] = mapped_column(String(128), nullable=False)
    version_range: Mapped[str] = mapped_column(String(64), default="*")
    oem: Mapped[str] = mapped_column(String(64), default="generic")
    system_lang: Mapped[str] = mapped_column(String(16), default="en")
    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now()
    )

    screens: Mapped[list[NavScreenRow]] = relationship(
        back_populates="app", cascade="all, delete-orphan"
    )
    elements: Mapped[list[NavElementRow]] = relationship(
        back_populates="app", cascade="all, delete-orphan"
    )
    edges: Mapped[list[NavEdgeRow]] = relationship(
        back_populates="app", cascade="all, delete-orphan"
    )
    destinations: Mapped[list[NavDestinationRow]] = relationship(
        back_populates="app", cascade="all, delete-orphan"
    )


class NavScreenRow(Base):
    __tablename__ = "nav_screens"
    __table_args__ = (
        UniqueConstraint("app_id", "signature", name="uq_nav_screen_app_sig"),
        UniqueConstraint(
            "package", "version_range", "oem", "system_lang", "signature", name="uq_nav_screen_key"
        ),
        Index("idx_nav_screens_app_signature", "app_id", "signature"),
        Index(
            "idx_nav_screens_key_signature",
            "package",
            "version_range",
            "oem",
            "system_lang",
            "signature",
        ),
    )

    id: Mapped[int] = mapped_column(Integer, primary_key=True, autoincrement=True)
    app_id: Mapped[int] = mapped_column(ForeignKey("nav_apps.id", ondelete="CASCADE"))
    package: Mapped[str] = mapped_column(String(128), nullable=False)
    version_range: Mapped[str] = mapped_column(String(64), nullable=False)
    oem: Mapped[str] = mapped_column(String(64), nullable=False)
    system_lang: Mapped[str] = mapped_column(String(16), nullable=False)
    signature: Mapped[str] = mapped_column(String(128), nullable=False)
    fuzzy_fingerprint: Mapped[str | None] = mapped_column(Text, nullable=True)
    breadcrumb: Mapped[str | None] = mapped_column(Text, nullable=True)
    window_class: Mapped[str | None] = mapped_column(String(256), nullable=True)
    is_sensitive: Mapped[bool] = mapped_column(Boolean, default=False)
    source: Mapped[str] = mapped_column(String(16), default="crawl")
    page_key: Mapped[str | None] = mapped_column(String(128), nullable=True)
    page_description: Mapped[str | None] = mapped_column(Text, nullable=True)
    page_summary_json: Mapped[str | None] = mapped_column(Text, nullable=True)
    app_version: Mapped[str | None] = mapped_column(String(64), nullable=True)
    explored_at: Mapped[datetime | None] = mapped_column(
        DateTime(timezone=True), nullable=True
    )
    first_seen: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now()
    )
    last_verified: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now()
    )

    app: Mapped[NavAppRow] = relationship(back_populates="screens")
    elements: Mapped[list[NavElementRow]] = relationship(
        back_populates="screen", cascade="all, delete-orphan"
    )


class NavElementRow(Base):
    __tablename__ = "nav_elements"
    __table_args__ = (
        UniqueConstraint("app_id", "signature", "selector_key", name="uq_nav_elem_app_sig_key"),
        Index("idx_nav_elements_app_signature", "app_id", "signature"),
    )

    id: Mapped[int] = mapped_column(Integer, primary_key=True, autoincrement=True)
    app_id: Mapped[int] = mapped_column(ForeignKey("nav_apps.id", ondelete="CASCADE"))
    screen_id: Mapped[int] = mapped_column(ForeignKey("nav_screens.id", ondelete="CASCADE"))
    package: Mapped[str] = mapped_column(String(128), nullable=False)
    version_range: Mapped[str] = mapped_column(String(64), nullable=False)
    oem: Mapped[str] = mapped_column(String(64), nullable=False)
    system_lang: Mapped[str] = mapped_column(String(16), nullable=False)
    signature: Mapped[str] = mapped_column(String(128), nullable=False)
    fuzzy_fingerprint: Mapped[str | None] = mapped_column(Text, nullable=True)
    selector_key: Mapped[str] = mapped_column(String(256), nullable=False)
    resource_id: Mapped[str | None] = mapped_column(String(256), nullable=True)
    text_en: Mapped[str | None] = mapped_column(Text, nullable=True)
    text_ta: Mapped[str | None] = mapped_column(Text, nullable=True)
    text_hi: Mapped[str | None] = mapped_column(Text, nullable=True)
    content_desc: Mapped[str | None] = mapped_column(Text, nullable=True)
    class_name: Mapped[str | None] = mapped_column(String(256), nullable=True)
    region_hint: Mapped[str | None] = mapped_column(String(32), nullable=True)
    index_among_siblings: Mapped[int | None] = mapped_column(Integer, nullable=True)
    selectors_json: Mapped[str] = mapped_column(Text, default="[]")
    control_kind: Mapped[str | None] = mapped_column(String(64), nullable=True)
    is_terminal: Mapped[bool] = mapped_column(Boolean, default=False)
    structural_only: Mapped[bool] = mapped_column(Boolean, default=False)

    app: Mapped[NavAppRow] = relationship(back_populates="elements")
    screen: Mapped[NavScreenRow] = relationship(back_populates="elements")


class NavEdgeRow(Base):
    __tablename__ = "nav_edges"
    __table_args__ = (
        UniqueConstraint(
            "app_id",
            "from_signature",
            "to_signature",
            "selector_key",
            "action",
            name="uq_nav_edge_unique",
        ),
        Index("idx_nav_edges_from_signature", "from_signature"),
        Index("idx_nav_edges_app_from_sig", "app_id", "from_signature"),
    )

    id: Mapped[int] = mapped_column(Integer, primary_key=True, autoincrement=True)
    app_id: Mapped[int] = mapped_column(ForeignKey("nav_apps.id", ondelete="CASCADE"))
    package: Mapped[str] = mapped_column(String(128), nullable=False)
    version_range: Mapped[str] = mapped_column(String(64), nullable=False)
    oem: Mapped[str] = mapped_column(String(64), nullable=False)
    system_lang: Mapped[str] = mapped_column(String(16), nullable=False)
    from_signature: Mapped[str] = mapped_column(String(128), nullable=False)
    to_signature: Mapped[str] = mapped_column(String(128), nullable=False)
    target_element_id: Mapped[int | None] = mapped_column(
        ForeignKey("nav_elements.id", ondelete="SET NULL"), nullable=True
    )
    target_json: Mapped[str] = mapped_column(Text, nullable=False)
    selector_key: Mapped[str] = mapped_column(String(256), nullable=False)
    action: Mapped[str] = mapped_column(String(16), default="click")
    source: Mapped[str] = mapped_column(String(16), nullable=False)
    verified_count: Mapped[int] = mapped_column(Integer, default=1)
    fail_count: Mapped[int] = mapped_column(Integer, default=0)
    last_verified: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now()
    )
    status: Mapped[str] = mapped_column(String(16), default="active")
    step_caption: Mapped[str | None] = mapped_column(Text, nullable=True)
    speech_text: Mapped[str | None] = mapped_column(Text, nullable=True)
    step_type: Mapped[str] = mapped_column(String(32), default="tap")
    expected_after_json: Mapped[str | None] = mapped_column(Text, nullable=True)
    locale_independent: Mapped[bool] = mapped_column(Boolean, default=False)
    label_variants_json: Mapped[str | None] = mapped_column(Text, nullable=True)

    app: Mapped[NavAppRow] = relationship(back_populates="edges")


class NavDestinationRow(Base):
    __tablename__ = "nav_destinations"
    __table_args__ = (
        UniqueConstraint("app_id", "id", name="uq_nav_dest_app_id"),
        UniqueConstraint(
            "package", "version_range", "oem", "system_lang", "id", name="uq_nav_dest_key"
        ),
        Index("idx_nav_destinations_app_sig", "app_id", "screen_signature"),
        Index("idx_nav_destinations_emb_model", "embedding_model", "embedding_version"),
    )

    pk: Mapped[int] = mapped_column(Integer, primary_key=True, autoincrement=True)
    id: Mapped[str] = mapped_column(String(128), nullable=False)
    app_id: Mapped[int] = mapped_column(ForeignKey("nav_apps.id", ondelete="CASCADE"))
    package: Mapped[str] = mapped_column(String(128), nullable=False)
    version_range: Mapped[str] = mapped_column(String(64), nullable=False)
    oem: Mapped[str] = mapped_column(String(64), nullable=False)
    system_lang: Mapped[str] = mapped_column(String(16), nullable=False)
    screen_signature: Mapped[str] = mapped_column(String(128), nullable=False)
    fuzzy_fingerprint: Mapped[str | None] = mapped_column(Text, nullable=True)
    target_control_json: Mapped[str | None] = mapped_column(Text, nullable=True)
    breadcrumb: Mapped[str] = mapped_column(Text, nullable=False)
    descriptions_json: Mapped[str] = mapped_column(Text, nullable=False)
    embedding: Mapped[list[float] | None] = mapped_column(EmbeddingVector(), nullable=True)
    embedding_model: Mapped[str | None] = mapped_column(String(128), nullable=True)
    embedding_version: Mapped[str | None] = mapped_column(String(64), nullable=True)
    sensitive: Mapped[bool] = mapped_column(Boolean, default=False)
    source: Mapped[str] = mapped_column(String(16), default="recipe")
    needs_review: Mapped[bool] = mapped_column(Boolean, default=False)
    status: Mapped[str] = mapped_column(String(16), default="active")
    evidence: Mapped[str] = mapped_column(String(32), default="recipe")
    seed_task_id: Mapped[str | None] = mapped_column(String(128), nullable=True)
    sources_json: Mapped[str | None] = mapped_column(Text, nullable=True)
    done_when_json: Mapped[str | None] = mapped_column(Text, nullable=True)
    teach_recordings_count: Mapped[int] = mapped_column(Integer, default=0)
    replay_pass_count: Mapped[int] = mapped_column(Integer, default=0)
    replay_fail_count: Mapped[int] = mapped_column(Integer, default=0)
    last_replay_at: Mapped[datetime | None] = mapped_column(
        DateTime(timezone=True), nullable=True
    )
    verified_app_version_code: Mapped[int | None] = mapped_column(Integer, nullable=True)
    verified_os_build: Mapped[str | None] = mapped_column(String(128), nullable=True)
    recent_outcomes_json: Mapped[str] = mapped_column(Text, default="[]")
    synthetic_utterances_json: Mapped[str | None] = mapped_column(Text, nullable=True)
    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now()
    )
    updated_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), onupdate=func.now()
    )

    app: Mapped[NavAppRow] = relationship(back_populates="destinations")


class TraceLogRow(Base):
    __tablename__ = "trace_logs"
    __table_args__ = (
        Index("idx_trace_logs_path_hash", "package", "version_range", "oem", "path_hash"),
    )

    id: Mapped[int] = mapped_column(Integer, primary_key=True, autoincrement=True)
    install_id: Mapped[str] = mapped_column(String(64), nullable=False)
    package: Mapped[str] = mapped_column(String(128), nullable=False)
    version_range: Mapped[str] = mapped_column(String(64), default="*")
    oem: Mapped[str] = mapped_column(String(64), default="generic")
    goal: Mapped[str] = mapped_column(Text, nullable=False)
    path_hash: Mapped[str] = mapped_column(String(64), nullable=False)
    steps_json: Mapped[str] = mapped_column(Text, nullable=False)
    status: Mapped[str] = mapped_column(String(32), default="success")
    promoted: Mapped[bool] = mapped_column(Boolean, default=False)
    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now()
    )


class NavSubtaskRow(Base):
    __tablename__ = "nav_subtasks"
    __table_args__ = (
        UniqueConstraint("app_id", "page_key", "title", name="uq_nav_subtask_app_page_title"),
        Index("idx_nav_subtasks_pkg_page", "package", "page_key"),
    )

    id: Mapped[int] = mapped_column(Integer, primary_key=True, autoincrement=True)
    app_id: Mapped[int] = mapped_column(ForeignKey("nav_apps.id", ondelete="CASCADE"))
    package: Mapped[str] = mapped_column(String(128), nullable=False)
    page_key: Mapped[str] = mapped_column(String(128), nullable=False)
    title: Mapped[str] = mapped_column(String(256), nullable=False)
    goal: Mapped[str] = mapped_column(Text, nullable=False)
    steps_json: Mapped[str] = mapped_column(Text, nullable=False)
    verified_count: Mapped[int] = mapped_column(Integer, default=1)
    fail_count: Mapped[int] = mapped_column(Integer, default=0)
    status: Mapped[str] = mapped_column(String(16), default="active")
    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now()
    )
    updated_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), onupdate=func.now()
    )


class NavElementKnowledgeRow(Base):
    __tablename__ = "nav_element_knowledge"
    __table_args__ = (
        UniqueConstraint("app_id", "page_key", "selector_key", name="uq_nav_elem_know_unique"),
        Index("idx_nav_elem_know_pkg_page", "package", "page_key"),
    )

    id: Mapped[int] = mapped_column(Integer, primary_key=True, autoincrement=True)
    app_id: Mapped[int] = mapped_column(ForeignKey("nav_apps.id", ondelete="CASCADE"))
    package: Mapped[str] = mapped_column(String(128), nullable=False)
    page_key: Mapped[str] = mapped_column(String(128), nullable=False)
    selector_key: Mapped[str] = mapped_column(String(256), nullable=False)
    label: Mapped[str] = mapped_column(Text, nullable=False)
    role_hint: Mapped[str | None] = mapped_column(String(64), nullable=True)
    description: Mapped[str | None] = mapped_column(Text, nullable=True)
    lead_to_page_key: Mapped[str | None] = mapped_column(String(128), nullable=True)
    lead_to_description: Mapped[str | None] = mapped_column(Text, nullable=True)
    verified_count: Mapped[int] = mapped_column(Integer, default=1)
    fail_count: Mapped[int] = mapped_column(Integer, default=0)
    updated_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), onupdate=func.now()
    )


class NavTaskMemoryRow(Base):
    __tablename__ = "nav_task_memory"
    __table_args__ = (
        UniqueConstraint(
            "package", "version_range", "oem", "task_id", name="uq_nav_task_memory_key"
        ),
        Index("idx_nav_task_memory_pkg_status", "package", "status"),
    )

    id: Mapped[int] = mapped_column(Integer, primary_key=True, autoincrement=True)
    package: Mapped[str] = mapped_column(String(128), nullable=False)
    version_range: Mapped[str] = mapped_column(String(64), default="*")
    app_version: Mapped[str] = mapped_column(String(64), default="*")
    oem: Mapped[str] = mapped_column(String(64), default="generic")
    task_id: Mapped[str] = mapped_column(String(128), nullable=False)
    goal: Mapped[str] = mapped_column(Text, nullable=False)
    descriptions_json: Mapped[str] = mapped_column(Text, nullable=False)
    steps_json: Mapped[str] = mapped_column(Text, nullable=False)
    path_hash: Mapped[str] = mapped_column(String(64), nullable=False)
    embedding: Mapped[list[float] | None] = mapped_column(EmbeddingVector(), nullable=True)
    embedding_model: Mapped[str | None] = mapped_column(String(128), nullable=True)
    embedding_version: Mapped[str | None] = mapped_column(String(64), nullable=True)
    source: Mapped[str] = mapped_column(String(16), default="learned")
    status: Mapped[str] = mapped_column(String(16), default="candidate")
    success_count: Mapped[int] = mapped_column(Integer, default=1)
    fail_count: Mapped[int] = mapped_column(Integer, default=0)
    distinct_installs: Mapped[int] = mapped_column(Integer, default=1)
    install_ids_json: Mapped[str] = mapped_column(Text, default="[]")
    needs_reverify: Mapped[bool] = mapped_column(Boolean, default=False)
    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now()
    )
    updated_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), onupdate=func.now()
    )
    last_verified: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now()
    )


class NavTeachRecordingRow(Base):
    __tablename__ = "nav_teach_recordings"
    __table_args__ = (
        Index("idx_nav_teach_task_oem", "seed_task_id", "oem_family"),
    )

    id: Mapped[int] = mapped_column(Integer, primary_key=True, autoincrement=True)
    seed_task_id: Mapped[str | None] = mapped_column(String(128), nullable=True)
    destination_id: Mapped[str | None] = mapped_column(String(128), nullable=True)
    package: Mapped[str] = mapped_column(String(128), nullable=False)
    oem_family: Mapped[str] = mapped_column(String(64), nullable=False)
    os_skin: Mapped[str | None] = mapped_column(String(64), nullable=True)
    os_version: Mapped[str | None] = mapped_column(String(64), nullable=True)
    ui_locale: Mapped[str] = mapped_column(String(32), default="en")
    app_version_code: Mapped[int | None] = mapped_column(Integer, nullable=True)
    os_build: Mapped[str | None] = mapped_column(String(128), nullable=True)
    path_hash: Mapped[str] = mapped_column(String(64), nullable=False)
    steps_json: Mapped[str] = mapped_column(Text, nullable=False)
    done_when_json: Mapped[str] = mapped_column(Text, default="[]")
    teacher_id: Mapped[str] = mapped_column(String(64), default="admin")
    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now()
    )


class NavVerifyRunRow(Base):
    __tablename__ = "nav_verify_runs"
    __table_args__ = (
        Index("idx_nav_verify_dest_oem", "destination_id", "oem_family"),
    )

    id: Mapped[int] = mapped_column(Integer, primary_key=True, autoincrement=True)
    destination_id: Mapped[str] = mapped_column(String(128), nullable=False)
    package: Mapped[str] = mapped_column(String(128), nullable=False)
    oem_family: Mapped[str] = mapped_column(String(64), nullable=False)
    ui_locale: Mapped[str] = mapped_column(String(32), default="en")
    app_version_code: Mapped[int | None] = mapped_column(Integer, nullable=True)
    os_build: Mapped[str | None] = mapped_column(String(128), nullable=True)
    passed: Mapped[bool] = mapped_column(Boolean, nullable=False)
    total_duration_ms: Mapped[int] = mapped_column(Integer, default=0)
    step_results_json: Mapped[str] = mapped_column(Text, default="[]")
    error_reason: Mapped[str | None] = mapped_column(Text, nullable=True)
    ran_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now()
    )
