"""Standardized API error responses (06 §3)."""
from __future__ import annotations

from typing import Literal

from fastapi import status
from fastapi.responses import JSONResponse

from app.agent.schemas import ErrorBody, ErrorDetail

ErrorCode = Literal[
    "INVALID_EVENT",
    "TOKEN_EXPIRED",
    "SESSION_NOT_FOUND",
    "STALE_EVENT",
    "RATE_LIMITED",
    "UPSTREAM_UNAVAILABLE",
]


class ApiError(Exception):
    def __init__(
        self,
        http_status: int,
        code: ErrorCode,
        message: str,
        retryable: bool = False,
    ) -> None:
        self.http_status = http_status
        self.code: ErrorCode = code
        self.message = message
        self.retryable = retryable
        super().__init__(message)

    def to_response(self) -> JSONResponse:
        body = ErrorBody(
            error=ErrorDetail(
                code=self.code,
                message=self.message,
                retryable=self.retryable,
            )
        )
        return JSONResponse(status_code=self.http_status, content=body.model_dump())


def token_expired(message: str = "Missing or expired device token") -> ApiError:
    return ApiError(status.HTTP_401_UNAUTHORIZED, "TOKEN_EXPIRED", message, retryable=False)


def session_not_found(message: str = "Session not found") -> ApiError:
    return ApiError(status.HTTP_404_NOT_FOUND, "SESSION_NOT_FOUND", message, retryable=False)


def stale_event(message: str = "Stale event_seq") -> ApiError:
    return ApiError(status.HTTP_409_CONFLICT, "STALE_EVENT", message, retryable=False)


def rate_limited(message: str = "Daily rate limit reached") -> ApiError:
    return ApiError(status.HTTP_429_TOO_MANY_REQUESTS, "RATE_LIMITED", message, retryable=False)


def upstream_unavailable(message: str = "Upstream service unavailable") -> ApiError:
    return ApiError(
        status.HTTP_503_SERVICE_UNAVAILABLE, "UPSTREAM_UNAVAILABLE", message, retryable=True
    )
