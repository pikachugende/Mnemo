from datetime import UTC, datetime, timedelta

import pytest
from pydantic import ValidationError

from app.schemas import ChunkMetadata
from app.settings import Settings


def test_chunk_metadata_rejects_sequence_and_time_conflicts():
    start = datetime.now(UTC)
    valid = dict(
        device_id="device",
        session_id="session",
        first_sequence=10,
        final_sequence=12,
        started_at=start,
        ended_at=start + timedelta(seconds=5),
        monotonic_start_us=1,
        duration_ms=5000,
    )
    assert ChunkMetadata(**valid).codec == "opus"
    phone = ChunkMetadata(
        **valid,
        codec="wav",
        sample_rate=48000,
        channels=1,
        recording_kind="ambient",
    )
    assert (phone.codec, phone.sample_rate, phone.channels) == ("wav", 48000, 1)
    assert ChunkMetadata(**{**valid, "clock_uncertainty_ms": 315_576_000_000})
    with pytest.raises(ValidationError):
        ChunkMetadata(**{**valid, "final_sequence": 9})
    with pytest.raises(ValidationError):
        ChunkMetadata(**{**valid, "ended_at": start - timedelta(seconds=1)})


def test_production_rejects_example_secrets_and_database_passwords():
    with pytest.raises(RuntimeError, match="bootstrap_token"):
        Settings(
            env="production",
            bootstrap_token="CHANGE_ME_LONG_RANDOM_VALUE________________",
        ).validate_for_startup()
    with pytest.raises(RuntimeError, match="database password"):
        Settings(
            env="production",
            bootstrap_token="a" * 48,
            database_url="postgresql+psycopg://mnemo:CHANGE_ME@postgres/mnemo",
        ).validate_for_startup()
