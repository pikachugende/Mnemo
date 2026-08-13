from __future__ import annotations

import asyncio
import hashlib
import os
import shutil
import tempfile
from collections.abc import AsyncIterator
from dataclasses import dataclass
from pathlib import Path

from app.settings import Settings


class StorageFullError(RuntimeError):
    pass


class ChunkTooLargeError(ValueError):
    pass


@dataclass(frozen=True)
class StoredObject:
    key: str
    sha256_hex: str
    byte_size: int
    created: bool


class ContentAddressedStore:
    def __init__(self, settings: Settings):
        self.root = settings.object_root.resolve()
        self.max_chunk_bytes = settings.max_chunk_bytes
        self.reserve_bytes = settings.storage_reserve_bytes
        self.root.mkdir(parents=True, exist_ok=True, mode=0o700)
        (self.root / ".tmp").mkdir(mode=0o700, exist_ok=True)

    def path_for_key(self, key: str) -> Path:
        digest = key.removeprefix("sha256/")
        if len(digest) != 64 or any(c not in "0123456789abcdef" for c in digest):
            raise ValueError("Invalid content key")
        return self.root / digest[:2] / digest[2:4] / digest

    def _check_capacity(self) -> None:
        free = shutil.disk_usage(self.root).free
        if free < self.reserve_bytes + self.max_chunk_bytes:
            raise StorageFullError("Object storage is below its configured free-space reserve")

    async def put_stream(
        self,
        stream: AsyncIterator[bytes],
        expected_sha256_hex: str,
    ) -> StoredObject:
        expected = expected_sha256_hex.lower()
        if len(expected) != 64 or any(c not in "0123456789abcdef" for c in expected):
            raise ValueError("Expected SHA-256 must be 64 lowercase hexadecimal characters")
        self._check_capacity()

        digest = hashlib.sha256()
        size = 0
        fd, temp_name = tempfile.mkstemp(prefix="ingest-", dir=self.root / ".tmp")
        temp_path = Path(temp_name)
        try:
            with os.fdopen(fd, "wb", buffering=0) as handle:
                async for block in stream:
                    if not block:
                        continue
                    size += len(block)
                    if size > self.max_chunk_bytes:
                        raise ChunkTooLargeError(
                            f"Chunk exceeds configured maximum of {self.max_chunk_bytes} bytes"
                        )
                    digest.update(block)
                    handle.write(block)
                handle.flush()
                os.fsync(handle.fileno())

            actual = digest.hexdigest()
            if actual != expected:
                raise ValueError("Content digest does not match Digest header")

            key = f"sha256/{actual}"
            destination = self.path_for_key(key)
            destination.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
            if destination.exists():
                return StoredObject(key=key, sha256_hex=actual, byte_size=size, created=False)

            os.replace(temp_path, destination)
            directory_fd = os.open(destination.parent, os.O_DIRECTORY)
            try:
                os.fsync(directory_fd)
            finally:
                os.close(directory_fd)
            return StoredObject(key=key, sha256_hex=actual, byte_size=size, created=True)
        finally:
            await asyncio.to_thread(temp_path.unlink, missing_ok=True)

    def open(self, key: str, mode: str = "rb"):
        return self.path_for_key(key).open(mode)

    def delete(self, key: str) -> None:
        path = self.path_for_key(key)
        try:
            path.unlink()
        except FileNotFoundError:
            return
        directory_fd = os.open(path.parent, os.O_DIRECTORY)
        try:
            os.fsync(directory_fd)
        finally:
            os.close(directory_fd)
