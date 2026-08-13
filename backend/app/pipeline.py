from __future__ import annotations

import logging
import math
import uuid
from datetime import UTC, datetime, timedelta

from sqlalchemy import delete, func, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.facts import remove_event_facts
from app.models import (
    AudioChunk,
    ChunkState,
    DeletionTombstone,
    EventState,
    MemoryEvent,
    MemoryFact,
    MemoryTask,
    Transcript,
    json_array_contains,
)
from app.providers.embeddings import Embedder
from app.providers.llm import MemoryIntelligence
from app.providers.transcription import Transcriber
from app.settings import Settings
from app.storage import ContentAddressedStore

log = logging.getLogger(__name__)
EVENT_NAMESPACE = uuid.UUID("8cf03ca2-f313-44d3-98ca-0cf94fc2db5c")


class ChunkProcessor:
    def __init__(
        self,
        settings: Settings,
        store: ContentAddressedStore,
        transcriber: Transcriber,
        embedder: Embedder,
        intelligence: MemoryIntelligence,
    ):
        self.settings = settings
        self.store = store
        self.transcriber = transcriber
        self.embedder = embedder
        self.intelligence = intelligence

    async def process(self, session: AsyncSession, chunk_id: str) -> MemoryEvent | None:
        chunk = (
            await session.execute(
                select(AudioChunk).where(AudioChunk.id == chunk_id).with_for_update()
            )
        ).scalar_one_or_none()
        if chunk is None:
            raise ValueError(f"Unknown chunk {chunk_id}")
        if chunk.state == ChunkState.DELETED or await self._is_tombstoned(
            session, "chunk", chunk.id
        ):
            return None
        existing_transcript = await session.scalar(
            select(Transcript).where(Transcript.chunk_id == chunk.id)
        )
        if chunk.state == ChunkState.PROCESSED and existing_transcript is not None:
            return await self._event_for_chunk(session, chunk.id)

        chunk.state = ChunkState.PROCESSING
        chunk.processing_error = None
        await session.commit()

        result = None
        if existing_transcript is None:
            path = self.store.path_for_key(chunk.object_key)
            result = await self.transcriber.transcribe(path, chunk.content_type)

        # Re-lock after model inference. Another retried worker may have completed
        # the same chunk while this process was unavailable.
        chunk = (
            await session.execute(
                select(AudioChunk).where(AudioChunk.id == chunk_id).with_for_update()
            )
        ).scalar_one()
        existing_transcript = await session.scalar(
            select(Transcript).where(Transcript.chunk_id == chunk.id)
        )
        if chunk.state == ChunkState.PROCESSED and existing_transcript is not None:
            return await self._event_for_chunk(session, chunk.id)

        transcript = existing_transcript
        if transcript is None:
            if result is None:
                raise RuntimeError("Transcript disappeared during retry")
            transcript = Transcript(
                chunk_id=chunk.id,
                text=result.text,
                language=result.language,
                language_probability=result.language_probability,
                words=[word.__dict__ for word in result.words],
                segments=[segment.__dict__ for segment in result.segments],
                provider=result.provider,
                model=result.model,
                model_revision=result.model_revision,
            )
            session.add(transcript)
            await session.flush()

        event = await self._append_to_event(session, chunk, transcript)
        await session.commit()

        # Enrichment happens on the complete current event. Evidence validation in
        # the adapter prevents model-generated facts without transcript support.
        enrichment = await self.intelligence.enrich(
            event.transcript, event.started_at.isoformat(), event.ended_at.isoformat()
        )
        vectors = await self.embedder.embed_documents(
            [f"{enrichment.title}\n{enrichment.summary}\n{event.transcript}"]
        )

        event = (
            await session.execute(
                select(MemoryEvent).where(MemoryEvent.id == event.id).with_for_update()
            )
        ).scalar_one()
        event.title = enrichment.title
        event.summary = enrichment.summary
        event.important_statements = enrichment.important_statements
        event.people = enrichment.people
        event.topics = enrichment.topics
        event.places = enrichment.places
        event.embedding = vectors[0]
        event.embedding_model = self.embedder.name
        event.extraction_version = self.intelligence.EXTRACTION_VERSION

        # Rebuild derived items from this versioned event transcript. Contradictory
        # facts close the prior validity interval and link to it; no evidence row
        # is destructively overwritten.
        await remove_event_facts(session, event.id)
        await session.execute(delete(MemoryTask).where(MemoryTask.event_id == event.id))

        for fact in enrichment.facts:
            await self._add_reconciled_fact(
                session,
                event,
                subject=fact.subject,
                predicate=fact.predicate,
                object_value=fact.object_value,
                confidence=fact.confidence,
                evidence_quote=fact.evidence_quote,
                is_inference=fact.is_inference,
            )
        for task in enrichment.tasks:
            session.add(
                MemoryTask(
                    event_id=event.id,
                    text=task.text,
                    assignee=task.assignee,
                    due_at=_parse_datetime(task.due_at),
                    confidence=task.confidence,
                    evidence_quote=task.evidence_quote,
                )
            )

        chunk.state = ChunkState.PROCESSED
        chunk.processed_at = datetime.now(UTC)
        chunk.processing_error = None
        await session.flush()
        return event

    async def _append_to_event(
        self, session: AsyncSession, chunk: AudioChunk, transcript: Transcript
    ) -> MemoryEvent:
        gap_cutoff = chunk.started_at - timedelta(seconds=self.settings.event_gap_seconds)
        max_cutoff = chunk.ended_at - timedelta(minutes=self.settings.event_max_minutes)
        candidates = (
            (
                await session.execute(
                    select(MemoryEvent)
                    .where(
                        MemoryEvent.device_id == chunk.device_id,
                        MemoryEvent.state == EventState.OPEN,
                        MemoryEvent.ended_at >= gap_cutoff,
                        MemoryEvent.started_at >= max_cutoff,
                    )
                    .order_by(MemoryEvent.ended_at.desc())
                    .with_for_update()
                    .limit(1)
                )
            )
            .scalars()
            .all()
        )

        event = candidates[0] if candidates else None
        if event is not None and await self._should_split_event(event, transcript):
            event.state = EventState.FINAL
            event.finalized_at = datetime.now(UTC)
            event = None
        if event is None or chunk.recording_kind == "question":
            stable_id = str(uuid.uuid5(EVENT_NAMESPACE, chunk.id))
            event = MemoryEvent(
                id=stable_id,
                device_id=chunk.device_id,
                source_type="audio",
                source_refs=[{"type": "audio_chunk", "id": chunk.id}],
                state=(
                    EventState.FINAL
                    if chunk.recording_kind == "question"
                    else EventState.OPEN
                ),
                started_at=chunk.started_at,
                ended_at=chunk.ended_at,
                transcript=transcript.text,
                source_chunk_ids=[chunk.id],
                transcript_spans=[
                    {
                        "chunk_id": chunk.id,
                        "start": 0,
                        "end": len(transcript.text),
                        "started_at": chunk.started_at.isoformat(),
                        "ended_at": chunk.ended_at.isoformat(),
                        "speakers": _speakers(transcript),
                    }
                ],
                finalized_at=(
                    datetime.now(UTC) if chunk.recording_kind == "question" else None
                ),
            )
            session.add(event)
            await session.flush()
            return event

        if chunk.id in event.source_chunk_ids:
            return event
        separator = "\n" if event.transcript and transcript.text else ""
        offset = len(event.transcript) + len(separator)
        event.transcript += separator + transcript.text
        event.ended_at = max(event.ended_at, chunk.ended_at)
        event.source_chunk_ids = [*event.source_chunk_ids, chunk.id]
        event.source_refs = [*event.source_refs, {"type": "audio_chunk", "id": chunk.id}]
        event.transcript_spans = [
            *event.transcript_spans,
            {
                "chunk_id": chunk.id,
                "start": offset,
                "end": offset + len(transcript.text),
                "started_at": chunk.started_at.isoformat(),
                "ended_at": chunk.ended_at.isoformat(),
                "speakers": _speakers(transcript),
            },
        ]
        return event

    async def _should_split_event(self, event: MemoryEvent, transcript: Transcript) -> bool:
        new_speakers = set(_speakers(transcript))
        prior_speakers = {
            speaker for span in event.transcript_spans[-3:] for speaker in span.get("speakers", [])
        }
        if (
            self.settings.event_split_on_speaker_change
            and new_speakers
            and prior_speakers
            and new_speakers.isdisjoint(prior_speakers)
        ):
            return True

        event_seconds = (event.ended_at - event.started_at).total_seconds()
        threshold = self.settings.event_topic_similarity_threshold
        if event_seconds < self.settings.event_topic_min_seconds or threshold <= 0:
            return False
        previous = event.transcript[-3000:]
        if len(previous.split()) < 8 or len(transcript.text.split()) < 5:
            return False
        left, right = await self.embedder.embed([previous, transcript.text])
        similarity = _cosine(left, right)
        return similarity < threshold

    async def _add_reconciled_fact(
        self,
        session: AsyncSession,
        event: MemoryEvent,
        *,
        subject: str,
        predicate: str,
        object_value: str,
        confidence: float,
        evidence_quote: str,
        is_inference: bool,
    ) -> None:
        prior = await session.scalar(
            select(MemoryFact)
            .where(
                MemoryFact.event_id != event.id,
                MemoryFact.subject == subject,
                MemoryFact.predicate == predicate,
                MemoryFact.valid_to.is_(None),
                MemoryFact.observed_at <= event.started_at,
            )
            .order_by(MemoryFact.observed_at.desc())
            .with_for_update()
            .limit(1)
        )
        supersedes_id = None
        if prior is not None and prior.object_value != object_value:
            prior.valid_to = event.started_at
            supersedes_id = prior.id
        session.add(
            MemoryFact(
                event_id=event.id,
                subject=subject,
                predicate=predicate,
                object_value=object_value,
                confidence=confidence,
                valid_from=event.started_at,
                observed_at=event.started_at,
                supersedes_id=supersedes_id,
                is_inference=is_inference,
                evidence_quote=evidence_quote,
            )
        )

    async def finalize_stale_events(self, session: AsyncSession) -> int:
        cutoff = datetime.now(UTC) - timedelta(seconds=self.settings.event_close_silence_seconds)
        events = (
            (
                await session.execute(
                    select(MemoryEvent).where(
                        MemoryEvent.state == EventState.OPEN,
                        MemoryEvent.ended_at < cutoff,
                    )
                )
            )
            .scalars()
            .all()
        )
        now = datetime.now(UTC)
        for event in events:
            event.state = EventState.FINAL
            event.finalized_at = now
        return len(events)

    async def apply_raw_audio_retention(self, session: AsyncSession) -> int:
        cutoff = datetime.now(UTC) - timedelta(days=self.settings.raw_audio_retention_days)
        chunks = (
            (
                await session.execute(
                    select(AudioChunk).where(
                        AudioChunk.state == ChunkState.PROCESSED,
                        AudioChunk.ended_at < cutoff,
                        AudioChunk.raw_audio_deleted_at.is_(None),
                    )
                )
            )
            .scalars()
            .all()
        )
        if not chunks:
            return 0
        now = datetime.now(UTC)
        object_keys = {chunk.object_key for chunk in chunks}
        for chunk in chunks:
            chunk.raw_audio_deleted_at = now
        await session.flush()
        for key in object_keys:
            retained_references = await session.scalar(
                select(func.count(AudioChunk.id)).where(
                    AudioChunk.object_key == key,
                    AudioChunk.state != ChunkState.DELETED,
                    AudioChunk.raw_audio_deleted_at.is_(None),
                )
            )
            if not retained_references:
                self.store.delete(key)
        return len(chunks)

    async def _event_for_chunk(self, session: AsyncSession, chunk_id: str) -> MemoryEvent | None:
        dialect = session.get_bind().dialect.name
        events = (
            (
                await session.execute(
                    select(MemoryEvent).where(
                        json_array_contains(MemoryEvent.source_chunk_ids, chunk_id, dialect)
                    )
                )
            )
            .scalars()
            .all()
        )
        return events[0] if events else None

    async def _is_tombstoned(
        self, session: AsyncSession, resource_type: str, resource_id: str
    ) -> bool:
        found = await session.scalar(
            select(DeletionTombstone.id).where(
                DeletionTombstone.resource_type == resource_type,
                DeletionTombstone.resource_id == resource_id,
            )
        )
        return found is not None


def _parse_datetime(value: str | None) -> datetime | None:
    if not value:
        return None
    try:
        parsed = datetime.fromisoformat(value.replace("Z", "+00:00"))
    except ValueError:
        return None
    return parsed if parsed.tzinfo else parsed.replace(tzinfo=UTC)


def _speakers(transcript: Transcript) -> list[str]:
    return sorted(
        {
            str(item["speaker"])
            for item in [*transcript.segments, *transcript.words]
            if item.get("speaker")
        }
    )


def _cosine(left: list[float], right: list[float]) -> float:
    if not left or len(left) != len(right):
        return 0.0
    left_norm = math.sqrt(sum(value * value for value in left))
    right_norm = math.sqrt(sum(value * value for value in right))
    if not left_norm or not right_norm:
        return 0.0
    return sum(a * b for a, b in zip(left, right, strict=True)) / (left_norm * right_norm)
