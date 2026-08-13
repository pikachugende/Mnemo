from __future__ import annotations

import random
from datetime import UTC, datetime, timedelta
from typing import Any

from sqlalchemy import or_, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.models import JobState, ProcessingJob
from app.settings import Settings


async def enqueue(
    session: AsyncSession,
    *,
    kind: str,
    dedupe_key: str,
    payload: dict[str, Any],
) -> ProcessingJob:
    existing = (
        await session.execute(select(ProcessingJob).where(ProcessingJob.dedupe_key == dedupe_key))
    ).scalar_one_or_none()
    if existing is not None:
        return existing
    job = ProcessingJob(kind=kind, dedupe_key=dedupe_key, payload=payload)
    session.add(job)
    await session.flush()
    return job


async def claim(
    session: AsyncSession,
    *,
    worker_id: str,
    settings: Settings,
) -> ProcessingJob | None:
    now = datetime.now(UTC)
    query = (
        select(ProcessingJob)
        .where(
            ProcessingJob.available_at <= now,
            ProcessingJob.attempts < settings.worker_max_attempts,
            or_(
                ProcessingJob.state == JobState.PENDING,
                ProcessingJob.state == JobState.LEASED,
                ProcessingJob.state == JobState.FAILED,
            ),
            or_(ProcessingJob.lease_until.is_(None), ProcessingJob.lease_until < now),
        )
        .order_by(ProcessingJob.available_at, ProcessingJob.created_at)
        .with_for_update(skip_locked=True)
        .limit(1)
    )
    job = (await session.execute(query)).scalar_one_or_none()
    if job is None:
        return None
    job.state = JobState.LEASED
    job.lease_owner = worker_id
    job.lease_until = now + timedelta(seconds=settings.worker_lease_seconds)
    job.attempts += 1
    await session.flush()
    return job


async def complete(session: AsyncSession, job: ProcessingJob) -> None:
    job.state = JobState.COMPLETE
    job.completed_at = datetime.now(UTC)
    job.lease_owner = None
    job.lease_until = None
    job.last_error = None
    await session.flush()


async def fail(
    session: AsyncSession,
    job: ProcessingJob,
    error: Exception,
    settings: Settings,
) -> None:
    exhausted = job.attempts >= settings.worker_max_attempts
    job.state = JobState.FAILED if exhausted else JobState.PENDING
    base = min(900, 2 ** min(job.attempts, 10))
    job.available_at = datetime.now(UTC) + timedelta(seconds=base + random.random() * base)
    job.lease_owner = None
    job.lease_until = None
    job.last_error = f"{type(error).__name__}: {error}"[:8000]
    await session.flush()
