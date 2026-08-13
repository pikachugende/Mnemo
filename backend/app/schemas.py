from __future__ import annotations

from datetime import datetime
from typing import Any, Literal

from pydantic import BaseModel, ConfigDict, Field, model_validator


class OrmModel(BaseModel):
    model_config = ConfigDict(from_attributes=True)


class DeviceCreate(BaseModel):
    name: str = Field(min_length=1, max_length=120)
    hardware_id: str = Field(min_length=4, max_length=128)


class DeviceCreated(BaseModel):
    device_id: str
    token: str
    scopes: list[str]


class AdminCreated(BaseModel):
    token: str
    scopes: list[str]


class TokenGrantRequest(BaseModel):
    label: str = Field(min_length=1, max_length=120)
    scopes: list[Literal["memory:read", "memory:write", "device:enroll", "admin"]] = Field(
        min_length=1,
        max_length=4,
    )
    expires_in_days: int | None = Field(default=None, ge=1, le=3650)


class TokenGranted(BaseModel):
    token_id: str
    token: str
    scopes: list[str]
    expires_at: datetime | None


class ChunkMetadata(BaseModel):
    device_id: str
    session_id: str = Field(min_length=1, max_length=64)
    first_sequence: int = Field(ge=0)
    final_sequence: int = Field(ge=0)
    started_at: datetime
    ended_at: datetime
    monotonic_start_us: int = Field(ge=0)
    clock_uncertainty_ms: int = Field(default=0, ge=0, le=315_576_000_000)
    duration_ms: int = Field(gt=0, le=300_000)
    codec: Literal["opus", "flac", "wav"] = "opus"
    sample_rate: int = Field(default=16000, ge=8000, le=48000)
    channels: int = Field(default=1, ge=1, le=2)
    recording_kind: Literal["ambient", "question", "bookmark"] = "ambient"

    @model_validator(mode="after")
    def validate_ranges(self) -> ChunkMetadata:
        if self.final_sequence < self.first_sequence:
            raise ValueError("final_sequence must be at least first_sequence")
        if self.ended_at <= self.started_at:
            raise ValueError("ended_at must be after started_at")
        observed_ms = (self.ended_at - self.started_at).total_seconds() * 1000
        if abs(observed_ms - self.duration_ms) > max(5000, self.clock_uncertainty_ms * 2):
            raise ValueError("duration_ms conflicts with start/end timestamps")
        return self


class ChunkAccepted(BaseModel):
    chunk_id: str
    sha256: str
    byte_size: int
    state: str
    created: bool


class DeviceIngestState(BaseModel):
    device_id: str
    highest_contiguous_sequence: int | None
    recent_chunk_ids: list[str]


class TranscriptRead(OrmModel):
    id: str
    text: str
    language: str | None
    words: list[dict[str, Any]]
    segments: list[dict[str, Any]]
    provider: str
    model: str


class EventRead(OrmModel):
    id: str
    source_type: str
    source_refs: list[dict[str, Any]]
    state: str
    started_at: datetime
    ended_at: datetime
    title: str
    transcript: str
    summary: str
    important_statements: list[str]
    people: list[str]
    topics: list[str]
    places: list[str]
    source_chunk_ids: list[str]
    transcript_spans: list[dict[str, Any]]


class EventListItem(OrmModel):
    id: str
    source_type: str
    source_refs: list[dict[str, Any]]
    state: str
    started_at: datetime
    ended_at: datetime
    title: str
    summary: str
    people: list[str]
    topics: list[str]
    places: list[str]
    source_chunk_ids: list[str]


class SearchHit(BaseModel):
    event: EventListItem
    score: float
    lexical_score: float = 0
    semantic_score: float = 0
    matched_text: str


class ChatRequest(BaseModel):
    question: str = Field(min_length=2, max_length=4000)
    from_time: datetime | None = None
    to_time: datetime | None = None
    max_sources: int = Field(default=8, ge=1, le=20)


class Citation(BaseModel):
    event_id: str
    quote: str
    started_at: datetime
    ended_at: datetime
    score: float


class ChatResponse(BaseModel):
    answer: str
    citations: list[Citation]
    inference: bool = False
    degraded: bool = False


class TaskRead(OrmModel):
    id: str
    event_id: str
    text: str
    assignee: str | None
    due_at: datetime | None
    state: str
    confidence: float
    evidence_quote: str


class FactRead(OrmModel):
    id: str
    event_id: str
    subject: str
    predicate: str
    object_value: str
    confidence: float
    valid_from: datetime | None
    valid_to: datetime | None
    observed_at: datetime
    supersedes_id: str | None
    is_inference: bool
    evidence_quote: str


class TaskUpdate(BaseModel):
    state: Literal["open", "done", "dismissed"]


class SummaryRead(BaseModel):
    period: Literal["day", "week"]
    start: datetime
    end: datetime
    summary: str
    event_ids: list[str]


class TtsRequest(BaseModel):
    text: str = Field(min_length=1, max_length=4000)
    voice: str | None = None
    response_format: Literal["opus", "mp3", "wav"] = "opus"


class HealthResponse(BaseModel):
    status: Literal["ok", "degraded"]
    database: bool
    object_store: bool
    version: str
