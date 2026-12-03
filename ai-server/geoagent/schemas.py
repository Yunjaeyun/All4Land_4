"""`/chat`, `/chat/stream`, `/agents`의 요청·응답 모델."""

from __future__ import annotations

from typing import Any

from langchain_core.messages import AIMessage
from pydantic import BaseModel, Field


class ChatRequest(BaseModel):
    message: str = Field(min_length=1, max_length=2000, description="사용자 질문")
    session_id: str | None = Field(default=None, description="대화를 이어갈 세션 ID. 없으면 새로 만든다.")
    agent: str | None = Field(default=None, description="에이전트 이름(GET /agents의 name). 생략하면 geo-agent.")


class ToolCallRecord(BaseModel):
    name: str
    args: dict[str, Any]


class ChatResponse(BaseModel):
    session_id: str
    agent: str
    answer: str
    lsoa_codes: list[str]
    boroughs: list[str]
    tool_calls: list[ToolCallRecord]


class AgentInfo(BaseModel):
    name: str
    display_name: str
    role: str
    tools: list[str]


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


def chat_response(session_id: str, agent: str, state: dict[str, Any]) -> ChatResponse:
    """그래프 최종 상태 → `/chat` 응답(= SSE `done` 이벤트 본문)."""
    messages = state.get("messages") or []
    return ChatResponse(
        session_id=session_id,
        agent=agent,
        answer=message_text(messages[-1]) if messages else "",
        lsoa_codes=state.get("lsoa_codes", []),
        boroughs=state.get("boroughs", []),
        tool_calls=[ToolCallRecord(**c) for c in state.get("tool_calls", [])],
    )
