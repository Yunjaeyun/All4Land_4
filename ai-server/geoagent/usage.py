"""답변 한 번에 쓴 OpenAI 토큰 합계 (10일 차).

오케스트레이터 → 전문 에이전트 → 통합까지 LangGraph 안의 모든 LLM 호출을 더한다.
콜백(`UsageCollector`, langchain-core `UsageMetadataCallbackHandler`와 같은 방식)을 그래프 실행 config의 callbacks에 넣으면,
노드 안의 `llm.ainvoke`와 전문 에이전트 하위 그래프 호출까지 콜백이 이어져 `on_llm_end`마다 usage_metadata가 쌓인다.
(OpenAI 스트리밍은 `stream_usage=True`일 때만 마지막 조각에 usage가 온다. runtime.py의 ChatOpenAI에서 켜 둔다.)

돌려주는 모양(SSE `done`의 `usage`, Spring이 agent_messages.usage에 그대로 저장):
    {"model": "gpt-5-mini", "input_tokens": 1234, "output_tokens": 567, "reasoning_tokens": 300,
     "cached_input_tokens": 0, "total_tokens": 1801, "llm_calls": 3}
가짜 LLM처럼 usage를 하나도 주지 않으면 None → `done`에 usage 키가 없다(하위 호환).
"""

from __future__ import annotations

from typing import Any

from langchain_core.callbacks import BaseCallbackHandler
from langchain_core.outputs import ChatGeneration, LLMResult


class UsageCollector(BaseCallbackHandler):
    """LLM 호출이 끝날 때마다 usage_metadata를 더한다. 병렬 전문 에이전트도 같은 이벤트 루프라 잠금 없이 안전하다."""

    def __init__(self) -> None:
        super().__init__()
        self.input_tokens = 0
        self.output_tokens = 0
        self.reasoning_tokens = 0
        self.cached_input_tokens = 0
        self.llm_calls = 0
        self.models: list[str] = []

    def on_llm_end(self, response: LLMResult, **kwargs: Any) -> None:
        for generations in response.generations:
            for generation in generations:
                message = getattr(generation, "message", None) if isinstance(generation, ChatGeneration) else None
                usage = getattr(message, "usage_metadata", None)
                if not usage:
                    continue
                self.llm_calls += 1
                self.input_tokens += int(usage.get("input_tokens") or 0)
                self.output_tokens += int(usage.get("output_tokens") or 0)
                self.reasoning_tokens += int((usage.get("output_token_details") or {}).get("reasoning") or 0)
                self.cached_input_tokens += int((usage.get("input_token_details") or {}).get("cache_read") or 0)
                model = (getattr(message, "response_metadata", None) or {}).get("model_name")
                if model and model not in self.models:
                    self.models.append(str(model))

    def summary(self, default_model: str | None = None) -> dict[str, Any] | None:
        if not self.llm_calls:
            return None
        return {
            "model": self.models[0] if self.models else default_model,
            "input_tokens": self.input_tokens,
            "output_tokens": self.output_tokens,
            "reasoning_tokens": self.reasoning_tokens,
            "cached_input_tokens": self.cached_input_tokens,
            "total_tokens": self.input_tokens + self.output_tokens,
            "llm_calls": self.llm_calls,
        }


def with_collector(config: dict[str, Any], collector: UsageCollector) -> dict[str, Any]:
    """그래프 실행 config에 collector를 더한 사본."""
    return {**config, "callbacks": [*(config.get("callbacks") or []), collector]}
