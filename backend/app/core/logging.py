"""Structured logging — no transcripts, screen text, or contact names in output."""
from __future__ import annotations

import logging
import sys
from typing import Any


class _StubLogger:
    def __init__(self, name: str) -> None:
        self._logger = logging.getLogger(name)

    def info(self, msg: str, **kw: Any) -> None:
        self._logger.info("%s %s", msg, kw)

    def warning(self, msg: str, **kw: Any) -> None:
        self._logger.warning("%s %s", msg, kw)

    def error(self, msg: str, **kw: Any) -> None:
        self._logger.error("%s %s", msg, kw)

    def debug(self, msg: str, **kw: Any) -> None:
        self._logger.debug("%s %s", msg, kw)


def configure_logging(log_level: str = "INFO") -> None:
    logging.basicConfig(
        format="%(message)s",
        stream=sys.stdout,
        level=getattr(logging, log_level.upper(), logging.INFO),
    )
    try:
        import structlog

        structlog.configure(
            processors=[
                structlog.contextvars.merge_contextvars,
                structlog.processors.add_log_level,
                structlog.processors.TimeStamper(fmt="iso"),
                structlog.processors.StackInfoRenderer(),
                structlog.processors.JSONRenderer(),
            ],
            wrapper_class=structlog.BoundLogger,
            context_class=dict,
            logger_factory=structlog.PrintLoggerFactory(),
            cache_logger_on_first_use=True,
        )
    except ImportError:
        pass


def get_logger(name: str) -> Any:
    try:
        import structlog

        return structlog.get_logger(name)
    except ImportError:
        return _StubLogger(name)
