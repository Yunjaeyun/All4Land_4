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


def message_text(message: Any) -> str:
    """AIMessage(또는 AIMessageChunk)의 텍스트. content가 블록 리스트인 모델도 처리한다."""
    if not isinstance(message, AIMessage):
        return ""
    if isinstance(message.content, str):
        return message.content
    return "".join(
        block.get("text", "") for block in message.content if isinstance(block, dict) and block.get("type", "text") == "text"
    )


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
