from __future__ import annotations

import uuid
from datetime import datetime
from enum import StrEnum
from typing import Any

from pgvector.sqlalchemy import Vector
from sqlalchemy import (
    JSON,
    BigInteger,
    Boolean,
    DateTime,
    Enum,
    Float,
    ForeignKey,
    Index,
    Integer,
    LargeBinary,
    String,
    Text,
    UniqueConstraint,
    func,
)
from sqlalchemy.dialects.postgresql import JSONB
from sqlalchemy.orm import Mapped, mapped_column, relationship

from app.db import Base

JSON_DOCUMENT = JSON().with_variant(JSONB(), "postgresql")


def json_array_contains(column: Any, value: str, dialect: str):
    """Return exact JSON-array membership for the active database dialect."""
    if dialect == "postgresql":
        return column.op("@>")([value])
    return column.contains([value])


def uuid_str() -> str:
    return str(uuid.uuid4())


class ChunkState(StrEnum):
    STORED = "stored"
    PROCESSING = "processing"
    PROCESSED = "processed"
    RETRY = "retry"
    FAILED = "failed"
    DELETED = "deleted"


class JobState(StrEnum):
    PENDING = "pending"
    LEASED = "leased"
    COMPLETE = "complete"
    FAILED = "failed"


class EventState(StrEnum):
    OPEN = "open"
    FINAL = "final"
    DELETED = "deleted"


class TaskState(StrEnum):
    OPEN = "open"
    DONE = "done"
    DISMISSED = "dismissed"


class Device(Base):
    __tablename__ = "devices"

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=uuid_str)
    name: Mapped[str] = mapped_column(String(120))
    hardware_id: Mapped[str] = mapped_column(String(128), unique=True, index=True)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())
    last_seen_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    revoked_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))

    tokens: Mapped[list[ApiToken]] = relationship(back_populates="device")
    chunks: Mapped[list[AudioChunk]] = relationship(back_populates="device")


class ApiToken(Base):
    __tablename__ = "api_tokens"

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=uuid_str)
    token_hash: Mapped[bytes] = mapped_column(LargeBinary(32), unique=True, index=True)
    label: Mapped[str] = mapped_column(String(120))
    scopes: Mapped[list[str]] = mapped_column(JSON_DOCUMENT, default=list)
    device_id: Mapped[str | None] = mapped_column(ForeignKey("devices.id", ondelete="CASCADE"))
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())
    expires_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    revoked_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))

    device: Mapped[Device | None] = relationship(back_populates="tokens")


class AudioChunk(Base):
    __tablename__ = "audio_chunks"

    id: Mapped[str] = mapped_column(String(36), primary_key=True)
    device_id: Mapped[str] = mapped_column(
        ForeignKey("devices.id", ondelete="RESTRICT"), index=True
    )
    session_id: Mapped[str] = mapped_column(String(64), index=True)
    first_sequence: Mapped[int] = mapped_column(BigInteger)
    final_sequence: Mapped[int] = mapped_column(BigInteger)
    started_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), index=True)
    ended_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), index=True)
    monotonic_start_us: Mapped[int] = mapped_column(BigInteger)
    clock_uncertainty_ms: Mapped[int] = mapped_column(BigInteger, default=0)
    duration_ms: Mapped[int] = mapped_column(Integer)
    codec: Mapped[str] = mapped_column(String(32), default="opus")
    sample_rate: Mapped[int] = mapped_column(Integer, default=16000)
    channels: Mapped[int] = mapped_column(Integer, default=1)
    recording_kind: Mapped[str] = mapped_column(String(32), default="ambient")
    content_type: Mapped[str] = mapped_column(String(120))
    sha256_hex: Mapped[str] = mapped_column(String(64))
    byte_size: Mapped[int] = mapped_column(BigInteger)
    object_key: Mapped[str] = mapped_column(String(180))
    state: Mapped[ChunkState] = mapped_column(
        Enum(ChunkState), default=ChunkState.STORED, index=True
    )
    processing_error: Mapped[str | None] = mapped_column(Text)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())
    processed_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    raw_audio_deleted_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    deleted_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))

    device: Mapped[Device] = relationship(back_populates="chunks")
    transcript: Mapped[Transcript | None] = relationship(back_populates="chunk", uselist=False)

    __table_args__ = (
        UniqueConstraint("device_id", "session_id", "first_sequence", name="uq_chunk_source"),
        Index("ix_chunk_device_sequences", "device_id", "first_sequence", "final_sequence"),
    )


class Transcript(Base):
    __tablename__ = "transcripts"

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=uuid_str)
    chunk_id: Mapped[str] = mapped_column(
        ForeignKey("audio_chunks.id", ondelete="CASCADE"), unique=True, index=True
    )
    text: Mapped[str] = mapped_column(Text, default="")
    language: Mapped[str | None] = mapped_column(String(16))
    language_probability: Mapped[float | None] = mapped_column(Float)
    words: Mapped[list[dict[str, Any]]] = mapped_column(JSON_DOCUMENT, default=list)
    segments: Mapped[list[dict[str, Any]]] = mapped_column(JSON_DOCUMENT, default=list)
    provider: Mapped[str] = mapped_column(String(80))
    model: Mapped[str] = mapped_column(String(120))
    model_revision: Mapped[str | None] = mapped_column(String(120))
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())

    chunk: Mapped[AudioChunk] = relationship(back_populates="transcript")


class MemoryEvent(Base):
    __tablename__ = "memory_events"

    id: Mapped[str] = mapped_column(String(36), primary_key=True)
    device_id: Mapped[str | None] = mapped_column(
        ForeignKey("devices.id", ondelete="RESTRICT"), index=True
    )
    source_type: Mapped[str] = mapped_column(String(60), default="audio", index=True)
    source_refs: Mapped[list[dict[str, Any]]] = mapped_column(JSON_DOCUMENT, default=list)
    state: Mapped[EventState] = mapped_column(Enum(EventState), default=EventState.OPEN, index=True)
    started_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), index=True)
    ended_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), index=True)
    title: Mapped[str] = mapped_column(String(240), default="Unbenanntes Ereignis")
    transcript: Mapped[str] = mapped_column(Text, default="")
    summary: Mapped[str] = mapped_column(Text, default="")
    important_statements: Mapped[list[str]] = mapped_column(JSON_DOCUMENT, default=list)
    people: Mapped[list[str]] = mapped_column(JSON_DOCUMENT, default=list)
    topics: Mapped[list[str]] = mapped_column(JSON_DOCUMENT, default=list)
    places: Mapped[list[str]] = mapped_column(JSON_DOCUMENT, default=list)
    source_chunk_ids: Mapped[list[str]] = mapped_column(JSON_DOCUMENT, default=list)
    transcript_spans: Mapped[list[dict[str, Any]]] = mapped_column(JSON_DOCUMENT, default=list)
    embedding: Mapped[list[float] | None] = mapped_column(Vector(384))
    embedding_model: Mapped[str | None] = mapped_column(String(120))
    extraction_version: Mapped[str | None] = mapped_column(String(80))
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())
    updated_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), onupdate=func.now()
    )
    finalized_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    deleted_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))

    facts: Mapped[list[MemoryFact]] = relationship(back_populates="event")
    tasks: Mapped[list[MemoryTask]] = relationship(back_populates="event")

    __table_args__ = (
        Index(
            "ix_memory_events_embedding_hnsw",
            embedding,
            postgresql_using="hnsw",
            postgresql_ops={"embedding": "vector_cosine_ops"},
        ).ddl_if(dialect="postgresql"),
        Index(
            "ix_memory_events_people_gin",
            people,
            postgresql_using="gin",
        ).ddl_if(dialect="postgresql"),
        Index(
            "ix_memory_events_topics_gin",
            topics,
            postgresql_using="gin",
        ).ddl_if(dialect="postgresql"),
        Index(
            "ix_memory_events_source_chunks_gin",
            source_chunk_ids,
            postgresql_using="gin",
        ).ddl_if(dialect="postgresql"),
    )


class MemoryFact(Base):
    __tablename__ = "memory_facts"

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=uuid_str)
    event_id: Mapped[str] = mapped_column(
        ForeignKey("memory_events.id", ondelete="CASCADE"), index=True
    )
    subject: Mapped[str] = mapped_column(String(240), index=True)
    predicate: Mapped[str] = mapped_column(String(240), index=True)
    object_value: Mapped[str] = mapped_column(Text)
    confidence: Mapped[float] = mapped_column(Float, default=0.5)
    valid_from: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    valid_to: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    observed_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), index=True)
    supersedes_id: Mapped[str | None] = mapped_column(ForeignKey("memory_facts.id"))
    is_inference: Mapped[bool] = mapped_column(Boolean, default=False)
    evidence_quote: Mapped[str] = mapped_column(Text)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())

    event: Mapped[MemoryEvent] = relationship(back_populates="facts", foreign_keys=[event_id])


class MemoryTask(Base):
    __tablename__ = "memory_tasks"

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=uuid_str)
    event_id: Mapped[str] = mapped_column(
        ForeignKey("memory_events.id", ondelete="CASCADE"), index=True
    )
    text: Mapped[str] = mapped_column(Text)
    assignee: Mapped[str | None] = mapped_column(String(240))
    due_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), index=True)
    state: Mapped[TaskState] = mapped_column(Enum(TaskState), default=TaskState.OPEN, index=True)
    confidence: Mapped[float] = mapped_column(Float, default=0.5)
    evidence_quote: Mapped[str] = mapped_column(Text)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())
    updated_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), onupdate=func.now()
    )

    event: Mapped[MemoryEvent] = relationship(back_populates="tasks")


class ProcessingJob(Base):
    __tablename__ = "processing_jobs"

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=uuid_str)
    kind: Mapped[str] = mapped_column(String(80), index=True)
    dedupe_key: Mapped[str] = mapped_column(String(180), unique=True)
    payload: Mapped[dict[str, Any]] = mapped_column(JSON_DOCUMENT)
    state: Mapped[JobState] = mapped_column(Enum(JobState), default=JobState.PENDING, index=True)
    attempts: Mapped[int] = mapped_column(Integer, default=0)
    available_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now()
    )
    lease_owner: Mapped[str | None] = mapped_column(String(120))
    lease_until: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), index=True)
    last_error: Mapped[str | None] = mapped_column(Text)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())
    completed_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))

    __table_args__ = (Index("ix_job_claim", "state", "available_at", "lease_until"),)


class DeletionTombstone(Base):
    __tablename__ = "deletion_tombstones"

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=uuid_str)
    resource_type: Mapped[str] = mapped_column(String(60))
    resource_id: Mapped[str] = mapped_column(String(180))
    reason: Mapped[str | None] = mapped_column(Text)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())

    __table_args__ = (
        UniqueConstraint("resource_type", "resource_id", name="uq_deletion_tombstone"),
    )
