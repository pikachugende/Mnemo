from unittest.mock import AsyncMock

import pytest

from app.providers.llm import MemoryIntelligence, _parse_enrichment
from app.settings import Settings


def test_enrichment_drops_people_places_and_statements_without_exact_evidence():
    result = _parse_enrichment(
        {
            "title": "Treffen",
            "summary": "Kurz",
            "important_statements": ["Anna fährt nach Graz.", "Erfundene Behauptung"],
            "people": ["Anna", "Berta"],
            "places": ["Graz", "Wien"],
            "topics": ["Reise"],
        },
        "Anna fährt nach Graz.",
    )
    assert result.important_statements == ["Anna fährt nach Graz."]
    assert result.people == ["Anna"]
    assert result.places == ["Graz"]
    assert result.topics == ["Reise"]


@pytest.mark.asyncio
async def test_answer_without_valid_citations_falls_back_to_evidence():
    intelligence = MemoryIntelligence(
        Settings(env="test", llm_base_url="http://local.invalid/v1")
    )
    intelligence._json_completion = AsyncMock(
        return_value={"answer": "Unbelegt", "citation_ids": ["NOT_ALLOWED"]}
    )
    generated = await intelligence.answer(
        "Wo?",
        [{"citation_id": "E1", "quote": "Der Schlüssel liegt im Flur."}],
    )
    assert generated.citation_ids == ["E1"]
    assert "Schlüssel liegt im Flur" in generated.answer
