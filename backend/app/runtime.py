from __future__ import annotations

from dataclasses import dataclass
from functools import lru_cache

from app.pipeline import ChunkProcessor
from app.providers.embeddings import Embedder, make_embedder
from app.providers.llm import MemoryIntelligence
from app.providers.transcription import Transcriber, make_transcriber
from app.providers.tts import CompatibleTts
from app.settings import Settings, get_settings
from app.storage import ContentAddressedStore


@dataclass(frozen=True)
class Runtime:
    settings: Settings
    store: ContentAddressedStore
    transcriber: Transcriber
    embedder: Embedder
    intelligence: MemoryIntelligence
    tts: CompatibleTts
    processor: ChunkProcessor


@lru_cache
def get_runtime() -> Runtime:
    settings = get_settings()
    store = ContentAddressedStore(settings)
    transcriber = make_transcriber(settings)
    embedder = make_embedder(settings)
    intelligence = MemoryIntelligence(settings)
    tts = CompatibleTts(settings)
    processor = ChunkProcessor(settings, store, transcriber, embedder, intelligence)
    return Runtime(settings, store, transcriber, embedder, intelligence, tts, processor)
