from __future__ import annotations

import asyncio
import hashlib
import math
import re
import unicodedata
from typing import Protocol

from app.settings import Settings

TOKEN_RE = re.compile(r"\w+", re.UNICODE)


class Embedder(Protocol):
    name: str
    dimensions: int

    async def embed(self, texts: list[str]) -> list[list[float]]: ...

    async def embed_query(self, text: str) -> list[float]: ...

    async def embed_documents(self, texts: list[str]) -> list[list[float]]: ...


class HashingEmbedder:
    """Download-free signed feature hashing baseline.

    This is intentionally deterministic and private, but not a substitute for a
    multilingual semantic model. It keeps search working during first startup.
    """

    name = "mnemo-hashing-v1"

    def __init__(self, dimensions: int):
        self.dimensions = dimensions

    async def embed(self, texts: list[str]) -> list[list[float]]:
        return [self._one(text) for text in texts]

    async def embed_query(self, text: str) -> list[float]:
        return self._one(text)

    async def embed_documents(self, texts: list[str]) -> list[list[float]]:
        return await self.embed(texts)

    def _one(self, text: str) -> list[float]:
        vector = [0.0] * self.dimensions
        normalized = unicodedata.normalize("NFKC", text).casefold()
        tokens = TOKEN_RE.findall(normalized)
        features = tokens + [f"{a}_{b}" for a, b in zip(tokens, tokens[1:], strict=False)]
        for feature in features:
            digest = hashlib.blake2b(feature.encode(), digest_size=8).digest()
            value = int.from_bytes(digest, "little")
            index = value % self.dimensions
            vector[index] += -1.0 if value & (1 << 63) else 1.0
        norm = math.sqrt(sum(value * value for value in vector))
        return [value / norm for value in vector] if norm else vector


class SentenceTransformerEmbedder:
    def __init__(self, settings: Settings):
        self.name = settings.embedding_model
        self.dimensions = settings.embedding_dimensions
        self._model = None
        self._lock = asyncio.Lock()

    async def _get_model(self):
        async with self._lock:
            if self._model is None:
                try:
                    from sentence_transformers import SentenceTransformer
                except ImportError as exc:
                    raise RuntimeError(
                        "Install backend[local-embeddings] to use sentence-transformers"
                    ) from exc
                self._model = await asyncio.to_thread(SentenceTransformer, self.name)
                actual = self._model.get_sentence_embedding_dimension()
                if actual != self.dimensions:
                    raise RuntimeError(
                        f"Embedding model outputs {actual} dimensions, configured {self.dimensions}"
                    )
        return self._model

    async def embed(self, texts: list[str]) -> list[list[float]]:
        return await self._encode(texts, prefix="query")

    async def embed_query(self, text: str) -> list[float]:
        return (await self._encode([text], prefix="query"))[0]

    async def embed_documents(self, texts: list[str]) -> list[list[float]]:
        return await self._encode(texts, prefix="passage")

    async def _encode(self, texts: list[str], *, prefix: str) -> list[list[float]]:
        model = await self._get_model()
        prepared = (
            [f"{prefix}: {text}" for text in texts]
            if "e5" in self.name.casefold()
            else texts
        )
        vectors = await asyncio.to_thread(
            model.encode,
            prepared,
            normalize_embeddings=True,
            convert_to_numpy=True,
        )
        return [vector.tolist() for vector in vectors]


def make_embedder(settings: Settings) -> Embedder:
    if settings.embedding_provider == "sentence_transformers":
        return SentenceTransformerEmbedder(settings)
    return HashingEmbedder(settings.embedding_dimensions)
