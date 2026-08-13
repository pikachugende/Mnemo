from __future__ import annotations

import httpx

from app.settings import Settings


class CompatibleTts:
    def __init__(self, settings: Settings):
        self.settings = settings

    @property
    def available(self) -> bool:
        return bool(self.settings.tts_base_url)

    async def synthesize(self, text: str, voice: str | None, response_format: str) -> bytes:
        if not self.settings.tts_base_url:
            raise RuntimeError("No compatible TTS endpoint configured")
        url = self.settings.tts_base_url.rstrip("/") + "/audio/speech"
        payload = {
            "model": self.settings.tts_model,
            "input": text,
            "voice": voice or self.settings.tts_voice,
            "response_format": response_format,
        }
        headers = {"Authorization": f"Bearer {self.settings.tts_api_key}"}
        async with httpx.AsyncClient(timeout=self.settings.llm_timeout_seconds) as client:
            response = await client.post(url, json=payload, headers=headers)
        response.raise_for_status()
        return response.content
