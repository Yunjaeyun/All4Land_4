"""답변 말투: 모든 에이전트 지침에 존댓말(합니다체) 규칙이 있고, 답에 그대로 옮겨질 고정 문구도 존댓말인지 확인한다.

오너 보고(10일 차 뒤): 주의사항 끝에 '숙소(가격/예약)는 확인하지 않았다.'처럼 반말이 섞여 나왔다.
원인은 SOUL.md에 '"숙소는 확인하지 않았다"고 밝힌다'처럼 따옴표 안 문구가 반말로 박혀 있던 것이다.
"""

import re

import pytest

from geoagent.config import DEFAULT_AGENTS_DIR
from geoagent.graph import LIMIT_REACHED_NOTE
from geoagent.orchestrator import DIRECT_NOTE, FINAL_NOTE
from geoagent.registry import AgentRegistry

AGENTS = ["orchestrator", "safety-agent", "accommodation-agent", "geo-agent"]
RULE = "답변은 처음부터 끝까지 존댓말(합니다체)로 쓴다"

# 따옴표 안 문구를 "답에 이렇게 쓰라"고 시키는 자리: "…"라고 밝힌다 / "…"고 쓴다 등
SAY = re.compile(r'"([^"\n]+)"(?:이?라고|고) (?:밝힌다|밝히고|쓴다|말한다|덧붙인다|알린다)')


def is_banmal(sentence: str) -> bool:
    """문장이 반말(~다, ~했다, ~않았다)로 끝나는가. ~니다/~습니다는 존댓말, 명사로 끝나면 해당 없음."""
    text = sentence.strip().rstrip(".!")
    return text.endswith("다") and not text.endswith("니다")


@pytest.fixture(scope="module")
def registry():
    return AgentRegistry.load(DEFAULT_AGENTS_DIR)


@pytest.mark.parametrize("name", AGENTS)
def test_every_agent_prompt_requires_polite_speech(registry, name):
    prompt = registry.get(name).system_prompt
    assert RULE in prompt, name
    assert "확인되지 않았습니다" in prompt or "확인하지 못했습니다" in prompt, "확인 못 한 항목의 예시도 존댓말"
    assert "답변을 반말로 끝내지 않는다" in prompt, "## Never에도 있다"


@pytest.mark.parametrize("name", AGENTS)
def test_phrases_the_answer_should_contain_are_polite(registry, name):
    phrases = SAY.findall(registry.get(name).system_prompt)
    for phrase in phrases:
        assert not is_banmal(phrase), (name, phrase)


def test_reported_phrase_is_fixed(registry):
    safety = registry.get("safety-agent").system_prompt
    assert "확인하지 않았다" not in safety
    assert '"숙소(가격/예약)는 확인되지 않았습니다."' in safety
    accommodation = registry.get("accommodation-agent").system_prompt
    assert "확인하지 않았다" not in accommodation
    assert '"치안은 확인되지 않았습니다."' in accommodation


@pytest.mark.parametrize("note", [DIRECT_NOTE, FINAL_NOTE, LIMIT_REACHED_NOTE], ids=["direct(빠른 경로)", "final", "limit"])
def test_code_notes_also_require_polite_speech(note):
    assert "존댓말(합니다체)" in note
    assert "확인하지 못했다고" not in note


def test_banmal_detector():
    assert is_banmal("숙소(가격/예약)는 확인하지 않았다.")
    assert is_banmal("지금 확인하지 못했다")
    assert not is_banmal("숙소(가격/예약)는 확인되지 않았습니다.")
    assert not is_banmal("가격 데이터 없음")
