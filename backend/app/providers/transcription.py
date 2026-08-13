from __future__ import annotations

import asyncio
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Protocol

import httpx

from app.settings import Settings


@dataclass(frozen=True)
class TranscriptWord:
    word: str
    start: float
    end: float
    probability: float | None = None
    speaker: str | None = None


@dataclass(frozen=True)
class TranscriptSegment:
    text: str
    start: float
    end: float
    speaker: str | None = None


@dataclass(frozen=True)
class TranscriptionResult:
    text: str
    language: str | None
    language_probability: float | None
    words: list[TranscriptWord] = field(default_factory=list)
    segments: list[TranscriptSegment] = field(default_factory=list)
    provider: str = "unknown"
    model: str = "unknown"
    model_revision: str | None = None


class Transcriber(Protocol):
    async def transcribe(self, path: Path, content_type: str) -> TranscriptionResult: ...


class CompatibleTranscriber:
    def __init__(self, settings: Settings):
        self.settings = settings

    async def transcribe(self, path: Path, content_type: str) -> TranscriptionResult:
        url = self.settings.whisper_base_url.rstrip("/") + "/audio/transcriptions"
        data: list[tuple[str, str]] = [
            ("model", self.settings.whisper_model),
            ("response_format", "verbose_json"),
            ("timestamp_granularities[]", "word"),
            ("timestamp_granularities[]", "segment"),
        ]
        if self.settings.whisper_language != "auto":
            data.append(("language", self.settings.whisper_language))
        headers = {"Authorization": f"Bearer {self.settings.whisper_api_key}"}
        timeout = httpx.Timeout(300, connect=15)
        async with httpx.AsyncClient(timeout=timeout) as client:
            with path.open("rb") as handle:
                response = await client.post(
                    url,
                    data=data,
                    headers=headers,
                    files={"file": (path.name, handle, content_type)},
                )
        response.raise_for_status()
        payload = response.json()
        return _result_from_verbose_json(
            payload,
            provider="compatible",
            model=self.settings.whisper_model,
        )


class LocalWhisperTranscriber:
    def __init__(self, settings: Settings):
        self.settings = settings
        self._model = None
        self._lock = asyncio.Lock()

    async def _get_model(self):
        async with self._lock:
            if self._model is None:
                try:
                    from faster_whisper import WhisperModel
                except ImportError as exc:
                    raise RuntimeError(
                        "Install backend[local-transcription] to use the local provider"
                    ) from exc
                self._model = await asyncio.to_thread(
                    WhisperModel,
                    self.settings.whisper_model,
                    device=self.settings.local_whisper_device,
                    compute_type=self.settings.local_whisper_compute_type,
                )
        return self._model

    async def transcribe(self, path: Path, content_type: str) -> TranscriptionResult:
        del content_type
        model = await self._get_model()

        def run():
            language = (
                None if self.settings.whisper_language == "auto" else self.settings.whisper_language
            )
            segments, info = model.transcribe(
                str(path),
                language=language,
                beam_size=5,
                vad_filter=True,
                word_timestamps=True,
                condition_on_previous_text=False,
            )
            realized = list(segments)
            words: list[TranscriptWord] = []
            result_segments: list[TranscriptSegment] = []
            for segment in realized:
                result_segments.append(
                    TranscriptSegment(
                        text=segment.text.strip(), start=segment.start, end=segment.end
                    )
                )
                for word in segment.words or []:
                    words.append(
                        TranscriptWord(
                            word=word.word,
                            start=word.start,
                            end=word.end,
                            probability=word.probability,
                        )
                    )
            return TranscriptionResult(
                text=" ".join(segment.text for segment in result_segments).strip(),
                language=info.language,
                language_probability=info.language_probability,
                words=words,
                segments=result_segments,
                provider="faster-whisper",
                model=self.settings.whisper_model,
            )

        return await asyncio.to_thread(run)


class FakeTranscriber:
    """Deterministic adapter for tests and end-to-end development fixtures."""

    async def transcribe(self, path: Path, content_type: str) -> TranscriptionResult:
        del content_type
        raw = await asyncio.to_thread(path.read_bytes)
        marker = b"MNEMO_TEST_TRANSCRIPT:"
        text = raw.split(marker, 1)[1].decode("utf-8").strip() if marker in raw else ""
        words: list[TranscriptWord] = []
        cursor = 0.0
        for token in text.split():
            duration = max(0.12, min(0.6, len(token) * 0.04))
            words.append(TranscriptWord(token, cursor, cursor + duration, 1.0))
            cursor += duration + 0.04
        segments = [TranscriptSegment(text, 0.0, cursor)] if text else []
        return TranscriptionResult(
            text=text,
            language="de",
            language_probability=1.0,
            words=words,
            segments=segments,
            provider="fake",
            model="fixture-v1",
        )


def _result_from_verbose_json(
    payload: dict[str, Any], *, provider: str, model: str
) -> TranscriptionResult:
    words = [
        TranscriptWord(
            word=str(item.get("word", "")),
            start=float(item.get("start", 0)),
            end=float(item.get("end", 0)),
            probability=_optional_float(item.get("probability")),
            speaker=item.get("speaker"),
        )
        for item in payload.get("words", [])
    ]
    segments = [
        TranscriptSegment(
            text=str(item.get("text", "")).strip(),
            start=float(item.get("start", 0)),
            end=float(item.get("end", 0)),
            speaker=item.get("speaker"),
        )
        for item in payload.get("segments", [])
    ]
    return TranscriptionResult(
        text=str(payload.get("text", "")).strip(),
        language=payload.get("language"),
        language_probability=_optional_float(payload.get("language_probability")),
        words=words,
        segments=segments,
        provider=provider,
        model=model,
        model_revision=payload.get("model_revision"),
    )


def _optional_float(value: Any) -> float | None:
    return float(value) if value is not None else None


def make_transcriber(settings: Settings) -> Transcriber:
    if settings.transcription_provider == "local":
        return LocalWhisperTranscriber(settings)
    if settings.transcription_provider == "fake":
        return FakeTranscriber()
    return CompatibleTranscriber(settings)
