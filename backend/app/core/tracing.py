"""OpenTelemetry tracing helpers — strictly redact/omit transcripts and screen text."""
from __future__ import annotations

from collections.abc import Iterator
from contextlib import contextmanager
from typing import Any

from opentelemetry import trace
from opentelemetry.sdk.resources import Resource
from opentelemetry.sdk.trace import TracerProvider
from opentelemetry.sdk.trace.export import SimpleSpanProcessor, SpanExporter

from app.core.config import get_settings

SAFE_SPAN_ATTRS: frozenset[str] = frozenset(
    {
        "session.id",
        "install.id",
        "event.type",
        "event.seq",
        "transport",
        "resumed",
        "phase",
        "step.index",
        "step.total",
        "directive.type",
        "outcome",
        "snapshot.id",
        "snapshot.package",
        "diff.added",
        "diff.updated",
        "diff.removed",
        "error.code",
    }
)

_FORBIDDEN_KEY_FRAGMENTS: tuple[str, ...] = (
    "transcript",
    "screen_text",
    "text",
    "elements",
    "label",
    "contact",
    "password",
    "otp",
)

_configured_provider: TracerProvider | None = None


def configure_tracing(
    *,
    service_name: str | None = None,
    otlp_endpoint: str | None = None,
    enabled: bool | None = None,
    test_exporter: SpanExporter | None = None,
) -> TracerProvider:
    """Initialize OpenTelemetry TracerProvider safely without duplicating global providers."""
    global _configured_provider
    settings = get_settings()
    is_enabled = settings.otel_enabled if enabled is None else enabled
    svc_name = service_name or settings.otel_service_name
    endpoint = otlp_endpoint if otlp_endpoint is not None else settings.otel_exporter_otlp_endpoint

    if _configured_provider is None:
        provider = TracerProvider(resource=Resource.create({"service.name": svc_name}))
        trace.set_tracer_provider(provider)
        _configured_provider = provider

    if is_enabled and test_exporter is not None:
        _configured_provider.add_span_processor(SimpleSpanProcessor(test_exporter))
    elif is_enabled and endpoint:
        try:
            from opentelemetry.exporter.otlp.proto.http.trace_exporter import (
                OTLPSpanExporter,
            )
            from opentelemetry.sdk.trace.export import BatchSpanProcessor

            _configured_provider.add_span_processor(
                BatchSpanProcessor(OTLPSpanExporter(endpoint=endpoint))
            )
        except Exception:
            pass

    return _configured_provider


def sanitize_span_attributes(attrs: dict[str, Any]) -> dict[str, str | int | float | bool]:
    """Allow only safe metadata attributes; never attach transcripts or screen text."""
    cleaned: dict[str, str | int | float | bool] = {}
    for key, val in attrs.items():
        if val is None or key not in SAFE_SPAN_ATTRS:
            continue
        low = key.lower()
        if any(frag in low for frag in _FORBIDDEN_KEY_FRAGMENTS):
            continue
        if isinstance(val, (str, int, float, bool)):
            cleaned[key] = val
    return cleaned


@contextmanager
def session_span(name: str, **attrs: Any) -> Iterator[trace.Span]:
    """Start an OpenTelemetry span on the session path with PII-safe attributes only."""
    settings = get_settings()
    if not settings.otel_enabled:
        yield trace.INVALID_SPAN
        return
    if _configured_provider is None:
        configure_tracing()
    tracer = trace.get_tracer("saarthi.sessions")
    safe = sanitize_span_attributes(attrs)
    with tracer.start_as_current_span(name, attributes=safe) as span:
        yield span
