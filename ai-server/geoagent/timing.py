"""단계별 시간 로그 (9일 차).

질문 하나가 어디서 시간을 쓰는지 숫자로 보려고, LLM 호출·도구 호출·전문 에이전트·스트림 전체를 한 줄씩 남긴다.
로거 이름은 `geoagent.timing`이고 INFO 수준이다. 한 줄 예:

    timing llm agent=orchestrator phase=decide 12.4s in=2310 out=410 reasoning=320
    timing tool agent=safety-agent name=summarize_boroughs 0.08s ok=True
    timing specialist agent=safety-agent 31.2s llm_calls=2 tools=1
    timing stream agent=orchestrator route=fast first_token=34.1s total=40.2s

phase: `decide`(오케스트레이터가 위임을 정함) / `answer`(최종 답을 씀) / `step`(전문 에이전트의 도구 고르기·답 쓰기).
`reasoning`은 OpenAI가 알려 주는 추론 토큰 수(모르면 0). 질문 내용·답 내용은 남기지 않는다.
"""

from __future__ import annotations

import logging
import time
from typing import Any

from geoagent.usage import token_detail

logger = logging.getLogger("geoagent.timing")


def now() -> float:
    return time.perf_counter()


def usage_of(message: Any) -> dict[str, int]:
    """LangChain AIMessage의 usage_metadata에서 입력·출력·추론 토큰 수. 없으면 0.
    추론 토큰은 Responses API의 service_tier 접두어 키(flex_reasoning 등)까지 `usage.token_detail` 규칙으로 센다."""
    usage = getattr(message, "usage_metadata", None) or {}
    return {
        "in": int(usage.get("input_tokens") or 0),
        "out": int(usage.get("output_tokens") or 0),
        "reasoning": token_detail(usage.get("output_token_details"), "reasoning"),
    }


def log_llm(agent: str, phase: str, started: float, message: Any) -> None:
    u = usage_of(message)
    logger.info(
        "timing llm agent=%s phase=%s %.1fs in=%d out=%d reasoning=%d",
        agent, phase, now() - started, u["in"], u["out"], u["reasoning"],
    )


def log_tool(agent: str, name: str, started: float, ok: bool) -> None:
    logger.info("timing tool agent=%s name=%s %.2fs ok=%s", agent, name, now() - started, ok)


def log_specialist(agent: str, started: float, llm_calls: int, tools: int) -> None:
    logger.info("timing specialist agent=%s %.1fs llm_calls=%d tools=%d", agent, now() - started, llm_calls, tools)


def log_stream(agent: str, route: str, started: float, first_token: float | None) -> None:
    first = f"{first_token - started:.1f}s" if first_token is not None else "-"
    logger.info("timing stream agent=%s route=%s first_token=%s total=%.1fs", agent, route, first, now() - started)
