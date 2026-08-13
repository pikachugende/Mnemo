from __future__ import annotations

from functools import lru_cache
from pathlib import Path
from typing import Literal
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

from pydantic import field_validator
from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    model_config = SettingsConfigDict(
        env_file=".env",
        env_prefix="MNEMO_",
        case_sensitive=False,
        extra="ignore",
    )

    env: Literal["development", "test", "production"] = "development"
    api_host: str = "0.0.0.0"
    api_port: int = 8080
    database_url: str = "postgresql+psycopg://mnemo:mnemo@localhost:5432/mnemo"
    object_root: Path = Path("./data/objects")
    bootstrap_token: str = "development-only-change-me"
    max_chunk_bytes: int = 16 * 1024 * 1024
    storage_reserve_bytes: int = 2 * 1024 * 1024 * 1024
    raw_audio_retention_days: int = 30
    timezone: str = "UTC"

    transcription_provider: Literal["compatible", "local", "fake"] = "compatible"
    whisper_base_url: str = "http://localhost:9000/v1"
    whisper_api_key: str = "local"
    whisper_model: str = "large-v3-turbo"
    whisper_language: str = "auto"
    local_whisper_device: Literal["auto", "cpu", "cuda"] = "auto"
    local_whisper_compute_type: str = "int8"

    llm_base_url: str | None = None
    llm_api_key: str = "local"
    llm_model: str = "qwen3:8b"
    llm_timeout_seconds: float = 120.0

    tts_base_url: str | None = None
    tts_api_key: str = "local"
    tts_model: str = "kokoro"
    tts_voice: str = "af_heart"

    embedding_provider: Literal["hashing", "sentence_transformers"] = "hashing"
    embedding_model: str = "intfloat/multilingual-e5-small"
    # The MVP schema and HNSW index use a fixed-width pgvector column.
    embedding_dimensions: Literal[384] = 384

    worker_poll_seconds: float = 1.0
    worker_lease_seconds: int = 300
    worker_max_attempts: int = 8
    event_max_minutes: int = 45
    event_gap_seconds: int = 120
    event_close_silence_seconds: int = 30
    event_topic_similarity_threshold: float = 0.08
    event_topic_min_seconds: int = 20
    event_split_on_speaker_change: bool = False

    log_level: str = "INFO"

    @field_validator("database_url")
    @classmethod
    def normalize_async_driver(cls, value: str) -> str:
        if value.startswith("postgresql://"):
            return value.replace("postgresql://", "postgresql+psycopg://", 1)
        return value

    @field_validator("bootstrap_token")
    @classmethod
    def require_real_secrets_in_production(cls, value: str, info) -> str:
        # Cross-field environment validation also happens in main lifespan. This
        # catches obviously unsafe defaults without making local setup painful.
        if not value.strip():
            raise ValueError(f"{info.field_name} must not be empty")
        return value

    @field_validator("raw_audio_retention_days")
    @classmethod
    def require_nonnegative_retention(cls, value: int) -> int:
        if value < 0:
            raise ValueError("raw_audio_retention_days must be non-negative")
        return value

    @field_validator("timezone")
    @classmethod
    def require_iana_timezone(cls, value: str) -> str:
        try:
            ZoneInfo(value)
        except ZoneInfoNotFoundError as exc:
            raise ValueError("timezone must be a valid IANA timezone") from exc
        return value

    def validate_for_startup(self) -> None:
        if self.env == "production":
            bad = {"bootstrap_token": self.bootstrap_token}
            for name, value in bad.items():
                normalized = value.lower()
                if (
                    "change-me" in normalized
                    or "change_me" in normalized
                    or len(value) < 32
                ):
                    raise RuntimeError(
                        f"Unsafe {name}; set a random value of at least 32 characters"
                    )
            database_url = self.database_url.lower()
            if "change-me" in database_url or "change_me" in database_url:
                raise RuntimeError("Unsafe database password placeholder in database_url")


@lru_cache
def get_settings() -> Settings:
    return Settings()
