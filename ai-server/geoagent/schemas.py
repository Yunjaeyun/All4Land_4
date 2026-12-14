"""`/chat`, `/chat/stream`, `/agents`의 요청·응답 모델."""

from __future__ import annotations

from typing import Any, Literal

from langchain_core.messages import AIMessage
from pydantic import BaseModel, Field, SerializerFunctionWrapHandler, model_serializer


MAX_HISTORY_MESSAGES = 40
MAX_HISTORY_CONTENT = 8000


class HistoryMessage(BaseModel):
    """Spring이 DB에 저장해 둔 이전 대화 한 건 (5일 차). AI 서버 메모리에 그 대화가 없을 때만 쓴다."""

    role: Literal["user", "assistant"]
    content: str = Field(min_length=1, max_length=MAX_HISTORY_CONTENT)


class ChatRequest(BaseModel):
    message: str = Field(min_length=1, max_length=2000, description="사용자 질문")
    session_id: str | None = Field(default=None, description="대화를 이어갈 세션 ID. 없으면 새로 만든다.")
    agent: str | None = Field(default=None, description="에이전트 이름(GET /agents의 name). 생략하면 기본 에이전트(orchestrator).")
    history: list[HistoryMessage] = Field(
        default_factory=list,
        max_length=MAX_HISTORY_MESSAGES,
        description="이전 대화(오래된 것부터). 이 세션의 대화 기억이 비어 있을 때만 그 앞에 채워 넣고, 이미 있으면 무시한다.",
    )


class ToolCallRecord(BaseModel):
    name: str
    args: dict[str, Any]
    # (6일 차) 오케스트레이터 아래에서 이 도구를 부른 전문 에이전트 이름. 단일 에이전트 응답에는 키 자체가 없다(하위 호환).
    agent: str | None = None

    @model_serializer(mode="wrap")
    def _omit_empty_agent(self, handler: SerializerFunctionWrapHandler) -> dict[str, Any]:
        data = handler(self)
        if data.get("agent") is None:
            data.pop("agent", None)
        return data


class ChatResponse(BaseModel):
    session_id: str
    agent: str
    answer: str
    lsoa_codes: list[str]
    boroughs: list[str]
    tool_calls: list[ToolCallRecord]
    # (10일 차) 이 답변에 쓴 OpenAI 토큰 합계(geoagent.usage). 모르면 키 자체가 없다(하위 호환).
    usage: dict[str, Any] | None = None

    @model_serializer(mode="wrap")
    def _omit_empty_usage(self, handler: SerializerFunctionWrapHandler) -> dict[str, Any]:
        data = handler(self)
        if data.get("usage") is None:
            data.pop("usage", None)
        return data


class AgentInfo(BaseModel):
    name: str
    display_name: str
    role: str
    tools: list[str]
    delegates: list[str] = Field(default_factory=list, description="(6일 차) 오케스트레이터가 일을 맡기는 전문 에이전트. 일반 에이전트는 빈 목록")


class AgentList(BaseModel):
    default_agent: str
    agents: list[AgentInfo]


COMMENTARY_PHASE = "commentary"


def _text_blocks(content: Any) -> list[dict[str, Any]]:
    """content(문자열 또는 블록 리스트)의 텍스트 블록. 문자열 항목은 {"type": "text"} 블록으로 본다.

    Responses API(`output_version="responses/v1"`)는 `[{"type": "reasoning", ...}, {"type": "text", "text": ..., "index": 1}]`
    모양이고, 추론 요약(reasoning)·도구 호출(function_call) 블록은 답이 아니므로 버린다.
    """
    if isinstance(content, str):
        return [{"type": "text", "text": content}]
    blocks: list[dict[str, Any]] = []
    for block in content or []:
        if isinstance(block, str):
            blocks.append({"type": "text", "text": block})
        elif isinstance(block, dict) and block.get("type", "text") == "text":
            blocks.append(block)
    return blocks


def message_text(message: Any) -> str:
    """AIMessage(또는 AIMessageChunk)의 텍스트. content가 블록 리스트인 모델(Responses API)도 처리한다.

    gpt-5.4 계열은 도구를 부르기 전 짧은 안내(phase="commentary")를 쓸 수 있다. 답에는 넣지 않는다.
    단, commentary뿐이라 비게 되면 그것이라도 돌려준다.
    """
    if not isinstance(message, AIMessage):
        return ""
    blocks = _text_blocks(message.content)
    final = [b for b in blocks if b.get("phase") != COMMENTARY_PHASE]
    return "".join(str(b.get("text") or "") for b in (final or blocks))


class AnswerTokenFilter:
    """스트리밍 조각(AIMessageChunk)에서 사용자에게 보낼 답 텍스트만 고른다 (2026-12-14, Responses API 대응).

    - 도구 호출 조각(tool_call_chunks)이 있는 조각은 버린다.
    - Responses API는 텍스트 블록을 처음 여는 조각에만 `phase`를 붙이고 그 뒤 조각에는 `index`만 붙인다.
      그래서 commentary로 열린 (메시지 id, index)를 기억해 두고 그 뒤 조각도 버린다.
      마지막 조각(`chunk_position="last"`)에서 그 메시지의 기억을 지운다.
    LLM 호출(스트림) 하나마다 메시지 id가 같으므로, 한 그래프 실행에서 필터 하나를 계속 써도 된다.
    """

    def __init__(self) -> None:
        self._commentary: set[tuple[Any, Any]] = set()

    def text(self, message: Any) -> str:
        if not isinstance(message, AIMessage):
            return ""
        try:
            if message.tool_calls or getattr(message, "tool_call_chunks", None):
                return ""
            if isinstance(message.content, str):
                return message.content
            parts: list[str] = []
            for block in _text_blocks(message.content):
                key = (message.id, block.get("index"))
                if block.get("phase") == COMMENTARY_PHASE:
                    self._commentary.add(key)
                    continue
                if block.get("index") is not None and key in self._commentary:
                    continue
                parts.append(str(block.get("text") or ""))
            return "".join(parts)
        finally:
            if getattr(message, "chunk_position", None) == "last":
                self._commentary = {k for k in self._commentary if k[0] != message.id}


def chat_response(
    session_id: str, agent: str, state: dict[str, Any], usage: dict[str, Any] | None = None
) -> ChatResponse:
    """그래프 최종 상태 → `/chat` 응답(= SSE `done` 이벤트 본문)."""
    messages = state.get("messages") or []
    return ChatResponse(
        session_id=session_id,
        agent=agent,
        answer=message_text(messages[-1]) if messages else "",
        lsoa_codes=state.get("lsoa_codes", []),
        boroughs=state.get("boroughs", []),
        tool_calls=[ToolCallRecord(**c) for c in state.get("tool_calls", [])],
        usage=usage,
    )
