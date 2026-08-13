from __future__ import annotations

import math
import re
from datetime import datetime

from sqlalchemy import func, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.models import EventState, MemoryEvent, json_array_contains
from app.providers.embeddings import Embedder

TOKEN_RE = re.compile(r"\w+", re.UNICODE)


async def hybrid_search(
    session: AsyncSession,
    embedder: Embedder,
    query: str,
    *,
    from_time: datetime | None = None,
    to_time: datetime | None = None,
    person: str | None = None,
    topic: str | None = None,
    limit: int = 20,
) -> list[tuple[MemoryEvent, float, float, float]]:
    statement = select(MemoryEvent).where(MemoryEvent.state != EventState.DELETED)
    dialect = session.get_bind().dialect.name
    if from_time is not None:
        statement = statement.where(MemoryEvent.ended_at >= from_time)
    if to_time is not None:
        statement = statement.where(MemoryEvent.started_at <= to_time)
    if person:
        statement = statement.where(json_array_contains(MemoryEvent.people, person, dialect))
    if topic:
        statement = statement.where(json_array_contains(MemoryEvent.topics, topic, dialect))
    query_vector = await embedder.embed_query(query)
    if dialect == "postgresql":
        events = await _postgres_candidates(session, statement, query, query_vector, limit)
    else:
        # Deterministic bounded fallback for SQLite tests and development.
        fallback = statement.order_by(MemoryEvent.started_at.desc()).limit(2000)
        events = (await session.execute(fallback)).scalars().all()
    if not events:
        return []
    query_tokens = set(TOKEN_RE.findall(query.casefold()))
    ranked: list[tuple[MemoryEvent, float, float, float]] = []
    for event in events:
        document = f"{event.title} {event.summary} {event.transcript}".casefold()
        document_tokens = set(TOKEN_RE.findall(document))
        lexical = (
            len(query_tokens & document_tokens)
            / math.sqrt(len(query_tokens) * len(document_tokens))
            if query_tokens and document_tokens
            else 0.0
        )
        semantic = _cosine(
            query_vector,
            list(event.embedding) if event.embedding is not None else [],
        )
        recency_tiebreak = min(0.01, max(0.0, event.started_at.timestamp() / 1e12))
        score = 0.45 * lexical + 0.55 * max(0.0, semantic) + recency_tiebreak
        if score > 0:
            ranked.append((event, score, lexical, semantic))
    ranked.sort(key=lambda item: item[1], reverse=True)
    return ranked[:limit]


async def _postgres_candidates(
    session: AsyncSession,
    statement,
    query: str,
    query_vector: list[float],
    limit: int,
) -> list[MemoryEvent]:
    candidate_limit = max(100, limit * 10)
    vector_statement = (
        statement.where(MemoryEvent.embedding.is_not(None))
        .order_by(MemoryEvent.embedding.cosine_distance(query_vector))
        .limit(candidate_limit)
    )
    document_text = (
        func.coalesce(MemoryEvent.title, "")
        + " "
        + func.coalesce(MemoryEvent.summary, "")
        + " "
        + func.coalesce(MemoryEvent.transcript, "")
    )
    document = func.to_tsvector("simple", document_text)
    ts_query = func.websearch_to_tsquery("simple", query)
    lexical_statement = (
        statement.where(document.op("@@")(ts_query))
        .order_by(func.ts_rank_cd(document, ts_query).desc())
        .limit(candidate_limit)
    )
    vector_events = (await session.execute(vector_statement)).scalars().all()
    lexical_events = (await session.execute(lexical_statement)).scalars().all()
    by_id = {event.id: event for event in [*vector_events, *lexical_events]}
    return list(by_id.values())


def best_quote(event: MemoryEvent, query: str, max_length: int = 400) -> str:
    sentences = re.split(r"(?<=[.!?])\s+|\n+", event.transcript)
    tokens = set(TOKEN_RE.findall(query.casefold()))
    best = max(
        sentences or [event.summary],
        key=lambda sentence: len(tokens & set(TOKEN_RE.findall(sentence.casefold()))),
    )
    clean = " ".join(best.split())
    return clean[:max_length]


def _cosine(left: list[float], right: list[float]) -> float:
    if not left or not right or len(left) != len(right):
        return 0.0
    left_norm = math.sqrt(sum(value * value for value in left))
    right_norm = math.sqrt(sum(value * value for value in right))
    if not left_norm or not right_norm:
        return 0.0
    return sum(a * b for a, b in zip(left, right, strict=True)) / (left_norm * right_norm)
