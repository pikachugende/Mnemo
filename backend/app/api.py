from __future__ import annotations

import base64
import binascii
import io
import json
import sys
import uuid
import wave
from array import array
from datetime import UTC, datetime, timedelta
from typing import Annotated, Literal
from zoneinfo import ZoneInfo

from fastapi import APIRouter, Depends, Header, HTTPException, Query, Request, Response, status
from sqlalchemy import delete, func, or_, select, text
from sqlalchemy.ext.asyncio import AsyncSession

from app.db import get_session
from app.facts import remove_event_facts
from app.jobs import enqueue
from app.models import (
    ApiToken,
    AudioChunk,
    ChunkState,
    DeletionTombstone,
    Device,
    EventState,
    MemoryEvent,
    MemoryFact,
    MemoryTask,
    TaskState,
    Transcript,
    json_array_contains,
)
from app.runtime import Runtime, get_runtime
from app.schemas import (
    AdminCreated,
    ChatRequest,
    ChatResponse,
    ChunkAccepted,
    ChunkMetadata,
    Citation,
    DeviceCreate,
    DeviceCreated,
    DeviceIngestState,
    EventListItem,
    EventRead,
    FactRead,
    SearchHit,
    SummaryRead,
    TaskRead,
    TaskUpdate,
    TokenGranted,
    TokenGrantRequest,
    TtsRequest,
)
from app.search import best_quote, hybrid_search
from app.security import (
    Principal,
    hash_token,
    new_token,
    require_bootstrap_token,
    require_scope,
)
from app.settings import Settings, get_settings
from app.storage import ChunkTooLargeError, StorageFullError

router = APIRouter(prefix="/v1")


@router.post("/admin/bootstrap", response_model=AdminCreated, status_code=201)
async def bootstrap_admin(
    _: Annotated[str, Depends(require_bootstrap_token)],
    session: Annotated[AsyncSession, Depends(get_session)],
) -> AdminCreated:
    # Serialize the check and insert in production so concurrent first-start
    # requests cannot mint two administrators. SQLite is test-only here and
    # has no PostgreSQL-style advisory locks.
    if session.bind is not None and session.bind.dialect.name == "postgresql":
        await session.execute(text("SELECT pg_advisory_xact_lock(7149073115548245078)"))
    scopes = (await session.execute(select(ApiToken.scopes))).scalars().all()
    if any("admin" in token_scopes for token_scopes in scopes):
        raise HTTPException(
            status.HTTP_409_CONFLICT,
            "Administrator bootstrap has already been completed",
        )
    raw = new_token()
    token = ApiToken(
        token_hash=hash_token(raw),
        label="initial local administrator",
        scopes=["admin", "memory:read", "memory:write", "device:enroll"],
    )
    session.add(token)
    await session.commit()
    return AdminCreated(token=raw, scopes=token.scopes)


@router.post("/admin/tokens", response_model=TokenGranted, status_code=201)
async def grant_token(
    payload: TokenGrantRequest,
    principal: Annotated[Principal, Depends(require_scope("admin"))],
    session: Annotated[AsyncSession, Depends(get_session)],
) -> TokenGranted:
    del principal
    raw = new_token()
    scopes = sorted(set(payload.scopes))
    expires_at = (
        datetime.now(UTC) + timedelta(days=payload.expires_in_days)
        if payload.expires_in_days is not None
        else None
    )
    token = ApiToken(
        token_hash=hash_token(raw),
        label=payload.label,
        scopes=scopes,
        expires_at=expires_at,
    )
    session.add(token)
    await session.commit()
    return TokenGranted(
        token_id=token.id,
        token=raw,
        scopes=scopes,
        expires_at=expires_at,
    )


@router.delete("/admin/tokens/{token_id}", status_code=204)
async def revoke_token(
    token_id: str,
    principal: Annotated[Principal, Depends(require_scope("admin"))],
    session: Annotated[AsyncSession, Depends(get_session)],
) -> Response:
    del principal
    token = await session.get(ApiToken, token_id)
    if token is not None and token.revoked_at is None:
        token.revoked_at = datetime.now(UTC)
        await session.commit()
    return Response(status_code=204)


@router.post("/devices", response_model=DeviceCreated, status_code=201)
async def create_device(
    payload: DeviceCreate,
    principal: Annotated[Principal, Depends(require_scope("device:enroll"))],
    session: Annotated[AsyncSession, Depends(get_session)],
) -> DeviceCreated:
    del principal
    existing = await session.scalar(select(Device).where(Device.hardware_id == payload.hardware_id))
    if existing is not None:
        raise HTTPException(status.HTTP_409_CONFLICT, "Hardware ID is already enrolled")
    device = Device(name=payload.name, hardware_id=payload.hardware_id)
    session.add(device)
    await session.flush()
    raw = new_token()
    scopes = ["audio:ingest", "device:state"]
    session.add(
        ApiToken(
            token_hash=hash_token(raw),
            label=f"gateway for {payload.name}",
            scopes=scopes,
            device_id=device.id,
        )
    )
    await session.commit()
    return DeviceCreated(device_id=device.id, token=raw, scopes=scopes)


@router.put("/ingest/chunks/{chunk_id}", response_model=ChunkAccepted, status_code=201)
async def ingest_chunk(
    chunk_id: str,
    request: Request,
    response: Response,
    principal: Annotated[Principal, Depends(require_scope("audio:ingest"))],
    session: Annotated[AsyncSession, Depends(get_session)],
    runtime: Annotated[Runtime, Depends(get_runtime)],
    idempotency_key: Annotated[str | None, Header(alias="Idempotency-Key")] = None,
    digest_header: Annotated[str | None, Header(alias="Digest")] = None,
    metadata_header: Annotated[str | None, Header(alias="X-Mnemo-Metadata")] = None,
) -> ChunkAccepted:
    try:
        canonical_chunk_id = str(uuid.UUID(chunk_id))
    except ValueError as exc:
        raise HTTPException(
            status.HTTP_422_UNPROCESSABLE_ENTITY,
            "chunk_id must be a canonical UUID",
        ) from exc
    if canonical_chunk_id != chunk_id:
        raise HTTPException(
            status.HTTP_422_UNPROCESSABLE_ENTITY,
            "chunk_id must be a canonical UUID",
        )
    if idempotency_key != chunk_id:
        raise HTTPException(status.HTTP_400_BAD_REQUEST, "Idempotency-Key must equal chunk_id")
    if digest_header is None or metadata_header is None:
        raise HTTPException(status.HTTP_400_BAD_REQUEST, "Digest and X-Mnemo-Metadata are required")
    try:
        metadata = _parse_metadata(metadata_header)
        expected_sha256 = _parse_digest(digest_header)
    except (ValueError, binascii.Error, json.JSONDecodeError) as exc:
        raise HTTPException(status.HTTP_400_BAD_REQUEST, str(exc)) from exc
    if principal.device_id is None or metadata.device_id != principal.device_id:
        raise HTTPException(status.HTTP_403_FORBIDDEN, "Token is not bound to metadata device")

    existing = await session.get(AudioChunk, chunk_id)
    if existing is not None:
        if existing.state == ChunkState.DELETED:
            raise HTTPException(status.HTTP_410_GONE, "Chunk ID has been deleted")
        if existing.device_id != principal.device_id:
            raise HTTPException(status.HTTP_403_FORBIDDEN, "Chunk ID belongs to another device")
        if existing.sha256_hex != expected_sha256 or not _chunk_matches_metadata(
            existing, metadata
        ):
            raise HTTPException(
                status.HTTP_409_CONFLICT,
                "Chunk ID already has different content or immutable metadata",
            )
        response.status_code = status.HTTP_200_OK
        return ChunkAccepted(
            chunk_id=existing.id,
            sha256=existing.sha256_hex,
            byte_size=existing.byte_size,
            state=existing.state.value,
            created=False,
        )

    try:
        stored = await runtime.store.put_stream(request.stream(), expected_sha256)
    except ChunkTooLargeError as exc:
        raise HTTPException(status.HTTP_413_REQUEST_ENTITY_TOO_LARGE, str(exc)) from exc
    except StorageFullError as exc:
        raise HTTPException(status.HTTP_507_INSUFFICIENT_STORAGE, str(exc)) from exc
    except ValueError as exc:
        raise HTTPException(status.HTTP_422_UNPROCESSABLE_ENTITY, str(exc)) from exc

    chunk = AudioChunk(
        id=chunk_id,
        device_id=metadata.device_id,
        session_id=metadata.session_id,
        first_sequence=metadata.first_sequence,
        final_sequence=metadata.final_sequence,
        started_at=metadata.started_at,
        ended_at=metadata.ended_at,
        monotonic_start_us=metadata.monotonic_start_us,
        clock_uncertainty_ms=metadata.clock_uncertainty_ms,
        duration_ms=metadata.duration_ms,
        codec=metadata.codec,
        sample_rate=metadata.sample_rate,
        channels=metadata.channels,
        recording_kind=metadata.recording_kind,
        content_type=request.headers.get("content-type", "application/octet-stream")[:120],
        sha256_hex=stored.sha256_hex,
        byte_size=stored.byte_size,
        object_key=stored.key,
    )
    session.add(chunk)
    await enqueue(
        session,
        kind="process_chunk",
        dedupe_key=f"process_chunk:{chunk_id}",
        payload={"chunk_id": chunk_id},
    )
    device = await session.get(Device, metadata.device_id)
    if device is not None:
        device.last_seen_at = datetime.now(UTC)
    try:
        await session.commit()
    except Exception:
        await session.rollback()
        # The content object is content-addressed and safe to leave for another
        # retry or a later orphan collector. Never delete a potentially shared hash.
        raise
    return ChunkAccepted(
        chunk_id=chunk.id,
        sha256=stored.sha256_hex,
        byte_size=stored.byte_size,
        state=chunk.state.value,
        created=True,
    )


@router.get("/ingest/devices/{device_id}/state", response_model=DeviceIngestState)
async def ingest_state(
    device_id: str,
    principal: Annotated[Principal, Depends(require_scope("device:state"))],
    session: Annotated[AsyncSession, Depends(get_session)],
) -> DeviceIngestState:
    if principal.device_id != device_id and "admin" not in principal.scopes:
        raise HTTPException(status.HTTP_403_FORBIDDEN, "Token is bound to another device")
    chunks = (
        (
            await session.execute(
                select(AudioChunk)
                .where(AudioChunk.device_id == device_id)
                .order_by(AudioChunk.first_sequence)
            )
        )
        .scalars()
        .all()
    )
    contiguous: int | None = None
    if chunks and chunks[0].first_sequence == 0:
        contiguous = chunks[0].final_sequence
        for chunk in chunks[1:]:
            if chunk.first_sequence > contiguous + 1:
                break
            contiguous = max(contiguous, chunk.final_sequence)
    return DeviceIngestState(
        device_id=device_id,
        highest_contiguous_sequence=contiguous,
        recent_chunk_ids=[chunk.id for chunk in chunks[-100:]],
    )


@router.get("/events", response_model=list[EventListItem])
async def list_events(
    principal: Annotated[Principal, Depends(require_scope("memory:read"))],
    session: Annotated[AsyncSession, Depends(get_session)],
    from_time: Annotated[datetime | None, Query(alias="from")] = None,
    to_time: Annotated[datetime | None, Query(alias="to")] = None,
    person: str | None = None,
    topic: str | None = None,
    q: str | None = None,
    limit: Annotated[int, Query(ge=1, le=500)] = 100,
    offset: Annotated[int, Query(ge=0)] = 0,
) -> list[MemoryEvent]:
    del principal
    query = select(MemoryEvent).where(MemoryEvent.state != EventState.DELETED)
    dialect = session.get_bind().dialect.name
    if from_time:
        query = query.where(MemoryEvent.ended_at >= from_time)
    if to_time:
        query = query.where(MemoryEvent.started_at <= to_time)
    if person:
        query = query.where(json_array_contains(MemoryEvent.people, person, dialect))
    if topic:
        query = query.where(json_array_contains(MemoryEvent.topics, topic, dialect))
    if q:
        pattern = f"%{_escape_like(q)}%"
        query = query.where(
            or_(
                MemoryEvent.title.ilike(pattern, escape="\\"),
                MemoryEvent.summary.ilike(pattern, escape="\\"),
                MemoryEvent.transcript.ilike(pattern, escape="\\"),
            )
        )
    return (
        (
            await session.execute(
                query.order_by(MemoryEvent.started_at.desc()).offset(offset).limit(limit)
            )
        )
        .scalars()
        .all()
    )


@router.get("/events/{event_id}", response_model=EventRead)
async def get_event(
    event_id: str,
    principal: Annotated[Principal, Depends(require_scope("memory:read"))],
    session: Annotated[AsyncSession, Depends(get_session)],
) -> MemoryEvent:
    del principal
    event = await session.get(MemoryEvent, event_id)
    if event is None or event.state == EventState.DELETED:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "Event not found")
    return event


@router.get("/search", response_model=list[SearchHit])
async def search_memories(
    q: str,
    principal: Annotated[Principal, Depends(require_scope("memory:read"))],
    session: Annotated[AsyncSession, Depends(get_session)],
    runtime: Annotated[Runtime, Depends(get_runtime)],
    from_time: Annotated[datetime | None, Query(alias="from")] = None,
    to_time: Annotated[datetime | None, Query(alias="to")] = None,
    person: str | None = None,
    topic: str | None = None,
    limit: Annotated[int, Query(ge=1, le=100)] = 20,
) -> list[SearchHit]:
    del principal
    ranked = await hybrid_search(
        session,
        runtime.embedder,
        q,
        from_time=from_time,
        to_time=to_time,
        person=person,
        topic=topic,
        limit=limit,
    )
    return [
        SearchHit(
            event=EventListItem.model_validate(event),
            score=score,
            lexical_score=lexical,
            semantic_score=semantic,
            matched_text=best_quote(event, q),
        )
        for event, score, lexical, semantic in ranked
    ]


@router.post("/chat", response_model=ChatResponse)
async def chat(
    payload: ChatRequest,
    principal: Annotated[Principal, Depends(require_scope("memory:read"))],
    session: Annotated[AsyncSession, Depends(get_session)],
    runtime: Annotated[Runtime, Depends(get_runtime)],
) -> ChatResponse:
    del principal
    ranked = await hybrid_search(
        session,
        runtime.embedder,
        payload.question,
        from_time=payload.from_time,
        to_time=payload.to_time,
        limit=payload.max_sources,
    )
    if not ranked:
        return ChatResponse(
            answer="Ich habe dazu keine belastbare gespeicherte Erinnerung gefunden.",
            citations=[],
            degraded=not runtime.intelligence.available,
        )
    sources = []
    source_map = {}
    for index, (event, score, _, _) in enumerate(ranked, 1):
        citation_id = f"E{index}"
        source = {
            "citation_id": citation_id,
            "event_id": event.id,
            "started_at": event.started_at.isoformat(),
            "ended_at": event.ended_at.isoformat(),
            "title": event.title,
            "summary": event.summary,
            "quote": best_quote(event, payload.question),
            "score": score,
        }
        sources.append(source)
        source_map[citation_id] = (event, source)
    generated = await runtime.intelligence.answer(payload.question, sources)
    citations = [
        Citation(
            event_id=source_map[citation_id][0].id,
            quote=source_map[citation_id][1]["quote"],
            started_at=source_map[citation_id][0].started_at,
            ended_at=source_map[citation_id][0].ended_at,
            score=source_map[citation_id][1]["score"],
        )
        for citation_id in generated.citation_ids
        if citation_id in source_map
    ]
    return ChatResponse(
        answer=generated.answer,
        citations=citations,
        inference=generated.inference,
        degraded=not runtime.intelligence.available,
    )


@router.get("/tasks", response_model=list[TaskRead])
async def list_tasks(
    principal: Annotated[Principal, Depends(require_scope("memory:read"))],
    session: Annotated[AsyncSession, Depends(get_session)],
    state_filter: Annotated[TaskState | None, Query(alias="state")] = TaskState.OPEN,
) -> list[MemoryTask]:
    del principal
    query = select(MemoryTask).join(MemoryEvent).where(MemoryEvent.state != EventState.DELETED)
    if state_filter:
        query = query.where(MemoryTask.state == state_filter)
    result = await session.execute(query.order_by(MemoryTask.due_at, MemoryTask.created_at))
    return result.scalars().all()


@router.get("/facts", response_model=list[FactRead])
async def list_facts(
    principal: Annotated[Principal, Depends(require_scope("memory:read"))],
    session: Annotated[AsyncSession, Depends(get_session)],
    subject: str | None = None,
    predicate: str | None = None,
    at: datetime | None = None,
    current_only: bool = True,
    limit: Annotated[int, Query(ge=1, le=500)] = 100,
) -> list[MemoryFact]:
    del principal
    query = select(MemoryFact).join(MemoryEvent).where(MemoryEvent.state != EventState.DELETED)
    if subject:
        query = query.where(MemoryFact.subject.ilike(f"%{_escape_like(subject)}%", escape="\\"))
    if predicate:
        query = query.where(MemoryFact.predicate.ilike(f"%{_escape_like(predicate)}%", escape="\\"))
    if at is not None:
        query = query.where(
            or_(MemoryFact.valid_from.is_(None), MemoryFact.valid_from <= at),
            or_(MemoryFact.valid_to.is_(None), MemoryFact.valid_to > at),
        )
    elif current_only:
        query = query.where(MemoryFact.valid_to.is_(None))
    result = await session.execute(query.order_by(MemoryFact.observed_at.desc()).limit(limit))
    return result.scalars().all()


@router.patch("/tasks/{task_id}", response_model=TaskRead)
async def update_task(
    task_id: str,
    payload: TaskUpdate,
    principal: Annotated[Principal, Depends(require_scope("memory:write"))],
    session: Annotated[AsyncSession, Depends(get_session)],
) -> MemoryTask:
    del principal
    task = await session.get(MemoryTask, task_id)
    if task is None:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "Task not found")
    task.state = TaskState(payload.state)
    await session.commit()
    return task


@router.get("/summaries/{period}", response_model=SummaryRead)
async def period_summary(
    period: Literal["day", "week"],
    principal: Annotated[Principal, Depends(require_scope("memory:read"))],
    session: Annotated[AsyncSession, Depends(get_session)],
    settings: Annotated[Settings, Depends(get_settings)],
    at: datetime | None = None,
) -> SummaryRead:
    del principal
    local_zone = ZoneInfo(settings.timezone)
    reference = at or datetime.now(local_zone)
    reference = (
        reference.replace(tzinfo=local_zone)
        if reference.tzinfo is None
        else reference.astimezone(local_zone)
    )
    if period == "day":
        start = reference.replace(hour=0, minute=0, second=0, microsecond=0)
        end = start + timedelta(days=1)
    else:
        start = (reference - timedelta(days=reference.weekday())).replace(
            hour=0, minute=0, second=0, microsecond=0
        )
        end = start + timedelta(days=7)
    events = (
        (
            await session.execute(
                select(MemoryEvent)
                .where(
                    MemoryEvent.state != EventState.DELETED,
                    MemoryEvent.started_at < end,
                    MemoryEvent.ended_at >= start,
                )
                .order_by(MemoryEvent.started_at)
            )
        )
        .scalars()
        .all()
    )
    if not events:
        summary = "Für diesen Zeitraum sind keine Ereignisse gespeichert."
    else:
        summary = "\n".join(
            f"- {_utc(event.started_at).astimezone(local_zone):%Y-%m-%d %H:%M}: "
            f"{event.summary or event.title}"
            for event in events
        )
    return SummaryRead(
        period=period,
        start=start,
        end=end,
        summary=summary,
        event_ids=[event.id for event in events],
    )


@router.post("/tts")
async def synthesize(
    payload: TtsRequest,
    principal: Annotated[Principal, Depends(require_scope("memory:read"))],
    runtime: Annotated[Runtime, Depends(get_runtime)],
) -> Response:
    del principal
    if not runtime.tts.available:
        raise HTTPException(status.HTTP_503_SERVICE_UNAVAILABLE, "No TTS provider configured")
    audio = await runtime.tts.synthesize(payload.text, payload.voice, payload.response_format)
    content_types = {"opus": "audio/ogg", "mp3": "audio/mpeg", "wav": "audio/wav"}
    return Response(audio, media_type=content_types[payload.response_format])


@router.get("/questions/{chunk_id}/reply.wav")
async def question_reply(
    chunk_id: str,
    principal: Annotated[Principal, Depends(require_scope("device:state"))],
    session: Annotated[AsyncSession, Depends(get_session)],
    runtime: Annotated[Runtime, Depends(get_runtime)],
) -> Response:
    chunk = await session.get(AudioChunk, chunk_id)
    if chunk is None or chunk.state == ChunkState.DELETED:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "Question chunk not found")
    if principal.device_id != chunk.device_id and "admin" not in principal.scopes:
        raise HTTPException(status.HTTP_403_FORBIDDEN, "Token is bound to another device")
    if chunk.recording_kind != "question":
        raise HTTPException(status.HTTP_409_CONFLICT, "Chunk is not a push-to-talk question")
    transcript = await session.scalar(select(Transcript).where(Transcript.chunk_id == chunk_id))
    if transcript is None or chunk.state != ChunkState.PROCESSED:
        return Response(status_code=status.HTTP_202_ACCEPTED, headers={"Retry-After": "5"})
    ranked = await hybrid_search(session, runtime.embedder, transcript.text, limit=9)
    ranked = [item for item in ranked if chunk_id not in item[0].source_chunk_ids][:8]
    sources = []
    for index, (event, score, _, _) in enumerate(ranked, 1):
        sources.append(
            {
                "citation_id": f"E{index}",
                "event_id": event.id,
                "started_at": event.started_at.isoformat(),
                "ended_at": event.ended_at.isoformat(),
                "title": event.title,
                "summary": event.summary,
                "quote": best_quote(event, transcript.text),
                "score": score,
            }
        )
    generated = await runtime.intelligence.answer(transcript.text, sources)
    if not runtime.tts.available:
        raise HTTPException(status.HTTP_503_SERVICE_UNAVAILABLE, "No TTS provider configured")
    original = await runtime.tts.synthesize(generated.answer, None, "wav")
    try:
        normalized = _normalize_wav(original)
    except (ValueError, wave.Error) as exc:
        raise HTTPException(
            status.HTTP_502_BAD_GATEWAY,
            f"TTS returned invalid PCM WAV: {exc}",
        ) from exc
    answer_header = base64.urlsafe_b64encode(generated.answer.encode()).decode().rstrip("=")
    return Response(
        normalized,
        media_type="audio/wav",
        headers={"X-Mnemo-Answer": answer_header[:6000]},
    )


@router.delete("/events/{event_id}", status_code=204)
async def delete_event(
    event_id: str,
    principal: Annotated[Principal, Depends(require_scope("memory:write"))],
    session: Annotated[AsyncSession, Depends(get_session)],
    runtime: Annotated[Runtime, Depends(get_runtime)],
) -> Response:
    del principal
    event = await session.get(MemoryEvent, event_id)
    if event is None or event.state == EventState.DELETED:
        return Response(status_code=204)
    now = datetime.now(UTC)
    event.state = EventState.DELETED
    event.deleted_at = now
    event.title = "Gelöscht"
    event.transcript = ""
    event.summary = ""
    event.important_statements = []
    event.people = []
    event.topics = []
    event.places = []
    event.embedding = None
    session.add(
        DeletionTombstone(resource_type="event", resource_id=event.id, reason="user request")
    )
    await remove_event_facts(session, event.id)
    await session.execute(delete(MemoryTask).where(MemoryTask.event_id == event.id))
    object_keys: list[str] = []
    for chunk_id in event.source_chunk_ids:
        chunk = await session.get(AudioChunk, chunk_id)
        if chunk is None:
            continue
        chunk.state = ChunkState.DELETED
        chunk.deleted_at = now
        chunk.raw_audio_deleted_at = now
        object_keys.append(chunk.object_key)
        session.add(
            DeletionTombstone(resource_type="chunk", resource_id=chunk.id, reason="event deletion")
        )
        await session.execute(delete(Transcript).where(Transcript.chunk_id == chunk.id))
    event.source_chunk_ids = []
    event.transcript_spans = []
    await session.flush()
    for key in set(object_keys):
        other_count = await session.scalar(
            select(func.count(AudioChunk.id)).where(
                AudioChunk.object_key == key,
                AudioChunk.state != ChunkState.DELETED,
                AudioChunk.raw_audio_deleted_at.is_(None),
            )
        )
        if not other_count:
            runtime.store.delete(key)
    await session.commit()
    return Response(status_code=204)


def _parse_metadata(encoded: str) -> ChunkMetadata:
    if len(encoded) > 16_384:
        raise ValueError("Metadata header is too large")
    padding = "=" * (-len(encoded) % 4)
    raw = base64.urlsafe_b64decode(encoded + padding)
    return ChunkMetadata.model_validate_json(raw)


def _parse_digest(value: str) -> str:
    algorithm, separator, encoded = value.partition("=")
    if separator != "=" or algorithm.casefold() != "sha-256":
        raise ValueError("Digest must use sha-256")
    raw = base64.b64decode(encoded, validate=True)
    if len(raw) != 32:
        raise ValueError("Digest must contain a 32-byte SHA-256")
    return raw.hex()


def _chunk_matches_metadata(chunk: AudioChunk, metadata: ChunkMetadata) -> bool:
    return (
        chunk.device_id == metadata.device_id
        and chunk.session_id == metadata.session_id
        and chunk.first_sequence == metadata.first_sequence
        and chunk.final_sequence == metadata.final_sequence
        and _utc(chunk.started_at) == _utc(metadata.started_at)
        and _utc(chunk.ended_at) == _utc(metadata.ended_at)
        and chunk.monotonic_start_us == metadata.monotonic_start_us
        and chunk.clock_uncertainty_ms == metadata.clock_uncertainty_ms
        and chunk.duration_ms == metadata.duration_ms
        and chunk.codec == metadata.codec
        and chunk.sample_rate == metadata.sample_rate
        and chunk.channels == metadata.channels
        and chunk.recording_kind == metadata.recording_kind
    )


def _utc(value: datetime) -> datetime:
    if value.tzinfo is None:
        return value.replace(tzinfo=UTC)
    return value.astimezone(UTC)


def _escape_like(value: str) -> str:
    return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")


def _normalize_wav(source: bytes) -> bytes:
    with wave.open(io.BytesIO(source), "rb") as reader:
        channels = reader.getnchannels()
        width = reader.getsampwidth()
        rate = reader.getframerate()
        frames = reader.readframes(reader.getnframes())
    if width != 2:
        raise ValueError("only PCM16 WAV is supported")
    samples = array("h")
    samples.frombytes(frames)
    if sys.byteorder != "little":
        samples.byteswap()
    if channels == 2:
        samples = array(
            "h",
            (
                max(-32768, min(32767, int((samples[index] + samples[index + 1]) / 2)))
                for index in range(0, len(samples) - 1, 2)
            ),
        )
        channels = 1
    if channels != 1:
        raise ValueError("only mono/stereo WAV is supported")
    if rate != 16000:
        if rate <= 0 or not samples:
            raise ValueError("invalid sample rate or empty PCM data")
        target_count = max(1, round(len(samples) * 16000 / rate))
        resampled = array("h")
        for index in range(target_count):
            position = index * rate / 16000
            left = min(int(position), len(samples) - 1)
            right = min(left + 1, len(samples) - 1)
            fraction = position - left
            value = round(samples[left] * (1 - fraction) + samples[right] * fraction)
            resampled.append(max(-32768, min(32767, value)))
        samples = resampled
    if sys.byteorder != "little":
        samples.byteswap()
    frames = samples.tobytes()
    output = io.BytesIO()
    with wave.open(output, "wb") as writer:
        writer.setnchannels(1)
        writer.setsampwidth(2)
        writer.setframerate(16000)
        writer.writeframes(frames)
    return output.getvalue()
