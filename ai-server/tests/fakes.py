"""테스트용 가짜 LLM과 Spring API 목."""

from __future__ import annotations

import asyncio
import json
from typing import Any

import httpx
from langchain_core.language_models import BaseChatModel
from langchain_core.messages import AIMessage, AIMessageChunk, BaseMessage
from langchain_core.outputs import ChatGeneration, ChatGenerationChunk, ChatResult
from pydantic import PrivateAttr


class ScriptedChatModel(BaseChatModel):
    """미리 정한 AIMessage를 차례로 돌려주는 가짜 LLM. 받은 메시지와 bind_tools 호출을 기록한다."""

    responses: list[AIMessage]
    _calls: list[list[BaseMessage]] = PrivateAttr(default_factory=list)
    _bound_tools: list[str] = PrivateAttr(default_factory=list)

    @property
    def _llm_type(self) -> str:
        return "scripted-fake"

    def bind_tools(self, tools, **kwargs: Any):  # noqa: ANN001
        self._bound_tools = [t.name for t in tools]
        return self

    def _generate(self, messages, stop=None, run_manager=None, **kwargs: Any) -> ChatResult:  # noqa: ANN001
        self._calls.append(list(messages))
        index = len(self._calls) - 1
        if index >= len(self.responses):
            raise AssertionError(f"가짜 LLM이 예상보다 많이 호출됨({index + 1}번째)")
        return ChatResult(generations=[ChatGeneration(message=self.responses[index])])

    @property
    def calls(self) -> list[list[BaseMessage]]:
        return self._calls

    @property
    def bound_tools(self) -> list[str]:
        return self._bound_tools


class StreamingScriptedChatModel(ScriptedChatModel):
    """토큰 스트리밍을 흉내 내는 가짜 LLM. 텍스트 답은 `chunk_size` 글자씩 나눠 보내고,
    도구 호출은 tool_call_chunks 하나로 보낸다 (OpenAI 스트리밍과 같은 모양)."""

    chunk_size: int = 4

    async def _astream(self, messages, stop=None, run_manager=None, **kwargs: Any):  # noqa: ANN001
        self._calls.append(list(messages))
        index = len(self._calls) - 1
        if index >= len(self.responses):
            raise AssertionError(f"가짜 LLM이 예상보다 많이 호출됨({index + 1}번째)")
        response = self.responses[index]
        if response.tool_calls:
            chunks = [AIMessageChunk(content="", tool_call_chunks=[
                {"name": c["name"], "args": json.dumps(c["args"]), "id": c["id"], "index": i}
                for i, c in enumerate(response.tool_calls)
            ])]
        else:
            text = response.content
            chunks = [AIMessageChunk(content=text[i:i + self.chunk_size]) for i in range(0, len(text), self.chunk_size)]
        if response.usage_metadata:  # (10일 차) OpenAI stream_usage처럼 usage는 마지막 조각에만 붙인다
            chunks[-1] = chunks[-1].model_copy(update={"usage_metadata": response.usage_metadata,
                                                       "response_metadata": response.response_metadata})
        for chunk in chunks:
            if run_manager:
                await run_manager.on_llm_new_token(chunk.content, chunk=ChatGenerationChunk(message=chunk))
            yield ChatGenerationChunk(message=chunk)


class FailingChatModel(ScriptedChatModel):
    """호출되면 예외를 던지는 가짜 LLM (OpenAI 장애 흉내)."""

    responses: list[AIMessage] = []

    def _generate(self, messages, stop=None, run_manager=None, **kwargs: Any) -> ChatResult:  # noqa: ANN001
        raise RuntimeError("upstream LLM unavailable")


class FlakyChatModel(ScriptedChatModel):
    """정해 둔 시도에서만 예외를 던지는 가짜 LLM (일시적인 OpenAI 오류 흉내, 결함 N-1).

    errors[i]가 예외면 i번째 시도(0부터)는 그 예외를 던지고 `responses`를 쓰지 않는다. None이거나 목록을 넘으면 정상 응답.
    `attempts`는 실패한 시도까지 센 호출 수, `calls`는 성공한 호출만이다.
    """

    errors: list[Any] = []
    _attempts: int = PrivateAttr(default=0)

    def _next_error(self) -> Any:
        attempt = self._attempts
        self._attempts += 1
        return self.errors[attempt] if attempt < len(self.errors) else None

    def _generate(self, messages, stop=None, run_manager=None, **kwargs: Any) -> ChatResult:  # noqa: ANN001
        error = self._next_error()
        if error is not None:
            raise error
        return super()._generate(messages, stop=stop, run_manager=run_manager, **kwargs)

    @property
    def attempts(self) -> int:
        return self._attempts


class FlakyStreamingChatModel(FlakyChatModel, StreamingScriptedChatModel):
    """스트리밍 중에 실패하는 가짜 LLM. 실패하는 시도는 `partial`의 글자 조각을 먼저 보낸 뒤 예외를 던진다
    (빈 목록이면 한 글자도 보내기 전에 실패)."""

    partial: list[str] = []

    async def _astream(self, messages, stop=None, run_manager=None, **kwargs: Any):  # noqa: ANN001
        error = self._next_error()
        if error is None:
            async for chunk in StreamingScriptedChatModel._astream(self, messages, stop, run_manager, **kwargs):
                yield chunk
            return
        for text in self.partial:
            chunk = AIMessageChunk(content=text)
            if run_manager:
                await run_manager.on_llm_new_token(text, chunk=ChatGenerationChunk(message=chunk))
            yield ChatGenerationChunk(message=chunk)
        raise error


def run(coro):
    """동기 테스트에서 코루틴 하나를 실행한다 (pytest-asyncio 없이)."""
    return asyncio.run(coro)


def tool_call(name: str, args: dict[str, Any], call_id: str) -> AIMessage:
    return AIMessage(content="", tool_calls=[{"name": name, "args": args, "id": call_id, "type": "tool_call"}])


LSOA_SEARCH_RESPONSE = {
    "total": 27,
    "returned": 2,
    "sort": "greenspacePercent",
    "order": "desc",
    "items": [
        {"lsoaCode": "E01004016", "lsoaName": "Southwark 029B", "borough": "Southwark", "medianPrice": 48.92,
         "priceLevel": 1, "crimeRate": 54.46, "safetyLevel": 2, "populationDensity": 4373.65,
         "populationLevel": 1, "greenspacePercent": 60.78, "greenspaceLevel": 5},
        {"lsoaCode": "E01004610", "lsoaName": "Wandsworth 033C", "borough": "Wandsworth", "medianPrice": 152.21,
         "priceLevel": 2, "crimeRate": 49.88, "safetyLevel": 1, "populationDensity": 7280.57,
         "populationLevel": 2, "greenspacePercent": 48.26, "greenspaceLevel": 5},
    ],
}


BOROUGHS_ALL = ["Richmond upon Thames", "Kingston upon Thames", "Sutton", "Harrow", "Bexley", "Havering"]
BOROUGH_SUMMARY_RESPONSE = {
    "total": len(BOROUGHS_ALL),
    "returned": len(BOROUGHS_ALL),
    "sort": "crimeRate",
    "order": "asc",
    "items": [{"borough": b, "crimeRate": 50.0 + i, "safetyLevel": 1} for i, b in enumerate(BOROUGHS_ALL)],
}


def spring_handler(request: httpx.Request) -> httpx.Response:
    """정상 응답만 하는 간단한 Spring 목 (그래프·엔드포인트 테스트용)."""
    if request.url.path == "/api/agent/lsoas":
        return httpx.Response(200, json=LSOA_SEARCH_RESPONSE)
    if request.url.path == "/api/agent/boroughs":
        return httpx.Response(200, json=BOROUGH_SUMMARY_RESPONSE)
    return httpx.Response(404, json={"timestamp": "x", "status": 404, "error": "Not Found"})


def parse(content: str) -> dict[str, Any]:
    return json.loads(content)


def spatial_client(handler=spring_handler):
    from geoagent.spatial_client import SpatialApiClient

    return SpatialApiClient("http://spring.test", transport=httpx.MockTransport(handler))


def make_runtime(llms, handler=spring_handler, agents_dir=None, default_agent="geo-agent", fast_path=False):
    """실제 agents/ 정의 + 가짜 Spring + 에이전트별 가짜 LLM으로 AgentRuntime을 만든다.

    llms: {에이전트 이름: 가짜 LLM} 또는 가짜 LLM 하나(모든 에이전트에 사용).
    그래프는 실제 서버와 같은 `make_graph_factory`로 만든다(오케스트레이터 → 전문 에이전트 연결 포함).
    돌려주는 값: (runtime, spatial_client) — 테스트가 끝나면 client를 닫는다.
    """
    from langgraph.checkpoint.memory import InMemorySaver

    from geoagent.config import DEFAULT_AGENTS_DIR
    from geoagent.registry import AgentRegistry
    from geoagent.runtime import AgentRuntime, make_graph_factory
    from geoagent.tools import build_tools

    client = spatial_client(handler)
    tools = build_tools(client)
    registry = AgentRegistry.load(agents_dir or DEFAULT_AGENTS_DIR, available_tools=[t.name for t in tools])

    def llm_for(spec):
        return llms[spec.name] if isinstance(llms, dict) else llms

    factory = make_graph_factory(registry, tools, llm_for, InMemorySaver(), fast_path=fast_path)
    return AgentRuntime(registry, factory, default_agent), client
