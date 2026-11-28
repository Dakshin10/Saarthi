"""Rate limiting, usage aggregation, and anomaly detection (P10)."""
from __future__ import annotations

from datetime import UTC, datetime
from statistics import median

from sqlalchemy import select, update
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.logging import get_logger
from app.db.models import Install, UsageVoice
from app.integrations.wispr import revoke_client_token

log = get_logger(__name__)

ANOMALY_MULTIPLIER = 3.0
MIN_MEDIAN_SECONDS_FLOOR = 60  # avoid false positives when median is 0


async def record_voice_usage(
    db: AsyncSession, install_id: str, audio_seconds: float
) -> None:
    """Aggregate utterance audio seconds into usage_voice."""
    today = datetime.now(tz=UTC).strftime("%Y-%m-%d")
    res = await db.execute(
        select(UsageVoice).where(
            UsageVoice.install_id == install_id,
            UsageVoice.day == today,
        )
    )
    row = res.scalar_one_or_none()
    if row is None:
        row = UsageVoice(
            install_id=install_id,
            day=today,
            seconds=int(round(audio_seconds)),
            utterances=1,
            token_mints=0,
        )
        db.add(row)
    else:
        row.seconds += int(round(audio_seconds))
        row.utterances += 1
    await db.commit()


async def check_and_enforce_usage_anomaly(
    db: AsyncSession, install_id: str
) -> bool:
    """
    If today's usage > 3x the install's daily median (floored at MIN_MEDIAN_SECONDS_FLOOR),
    revoke tokens, mark install as 'revoked' (forcing re-registration), and return True.
    """
    res = await db.execute(
        select(UsageVoice)
        .where(UsageVoice.install_id == install_id)
        .order_by(UsageVoice.day.asc())
    )
    rows = list(res.scalars().all())
    if len(rows) < 2:
        return False

    today = datetime.now(tz=UTC).strftime("%Y-%m-%d")
    history = [r.seconds for r in rows if r.day != today]
    today_row = next((r for r in rows if r.day == today), None)
    if not history or today_row is None:
        return False

    med = max(median(history), MIN_MEDIAN_SECONDS_FLOOR)
    if today_row.seconds > ANOMALY_MULTIPLIER * med:
        await db.execute(
            update(Install)
            .where(Install.install_id == install_id)
            .values(status="revoked")
        )
        await db.commit()
        await revoke_client_token(install_id)
        log.warning("usage_anomaly_revoked", install_id=install_id)
        return True
    return False
