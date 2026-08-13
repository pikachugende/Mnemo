import hashlib

import pytest

from app.settings import Settings
from app.storage import ChunkTooLargeError, ContentAddressedStore


async def stream(*blocks: bytes):
    for block in blocks:
        yield block


@pytest.mark.asyncio
async def test_content_addressed_store_is_idempotent_and_validates_digest(tmp_path):
    settings = Settings(
        env="test",
        database_url="sqlite+aiosqlite:///:memory:",
        object_root=tmp_path,
        max_chunk_bytes=1024,
        storage_reserve_bytes=0,
    )
    store = ContentAddressedStore(settings)
    content = b"one immutable audio object"
    digest = hashlib.sha256(content).hexdigest()

    first = await store.put_stream(stream(content[:5], content[5:]), digest)
    second = await store.put_stream(stream(content), digest)

    assert first.created is True
    assert second.created is False
    assert store.path_for_key(first.key).read_bytes() == content

    with pytest.raises(ValueError, match="digest"):
        await store.put_stream(stream(content), "0" * 64)


@pytest.mark.asyncio
async def test_store_rejects_oversized_chunk_without_committing(tmp_path):
    settings = Settings(
        env="test",
        database_url="sqlite+aiosqlite:///:memory:",
        object_root=tmp_path,
        max_chunk_bytes=3,
        storage_reserve_bytes=0,
    )
    store = ContentAddressedStore(settings)
    content = b"four"
    with pytest.raises(ChunkTooLargeError):
        await store.put_stream(stream(content), hashlib.sha256(content).hexdigest())
    assert list(tmp_path.glob("[0-9a-f][0-9a-f]/*/*")) == []
