from __future__ import annotations

from sqlalchemy import delete, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.models import MemoryFact


async def remove_event_facts(session: AsyncSession, event_id: str) -> None:
    """Remove an event's facts while keeping the remaining supersession chain valid."""
    facts = (
        (await session.execute(select(MemoryFact).where(MemoryFact.event_id == event_id)))
        .scalars()
        .all()
    )
    if not facts:
        return
    deleting_ids = {fact.id for fact in facts}
    for fact in facts:
        successor = await session.scalar(
            select(MemoryFact)
            .where(
                MemoryFact.supersedes_id == fact.id,
                MemoryFact.id.not_in(deleting_ids),
            )
            .order_by(MemoryFact.observed_at)
            .limit(1)
        )
        prior_id = fact.supersedes_id
        while prior_id in deleting_ids:
            deleting_prior = await session.get(MemoryFact, prior_id)
            prior_id = deleting_prior.supersedes_id if deleting_prior is not None else None
        prior = await session.get(MemoryFact, prior_id) if prior_id else None
        if successor is not None:
            successor.supersedes_id = prior.id if prior is not None else None
            if prior is not None:
                prior.valid_to = successor.valid_from or successor.observed_at
        elif prior is not None:
            prior.valid_to = None
    await session.flush()
    await session.execute(delete(MemoryFact).where(MemoryFact.event_id == event_id))
