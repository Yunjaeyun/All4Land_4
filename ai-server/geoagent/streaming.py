"""`POST /chat/stream`의 SSE 이벤트 생성.

LangGraph `astream`을 세 가지 모드로 동시에 듣는다.

| stream_mode | 받는 것                                   | 내보내는 SSE 이벤트          |
|-------------|-------------------------------------------|------------------------------|
| `custom`    | tools 노드가 `get_stream_writer()`로 쓴 값 | `tool_start`, `tool_end`     |
|             | (6일 차) 오케스트레이터의 위임 노드가 쓴 값 | `agent_start`, `agent_end`, `agent`가 붙은 `tool_*` |
| `messages`  | agent(오케스트레이터는 orchestrator) 노드 LLM의 토큰 | `token`                |
| `values`    | 단계마다 전체 상태                          | (마지막 값으로) `done`        |

이벤트 순서: `session` → (`tool_start` → `tool_end`)* → `token`* → `done`.
오케스트레이터: `session` → (`agent_start`* → 전문 에이전트들의 `tool_start`/`tool_end`(agent 포함) → `agent_end`*)* → `token`* → `done`.
전문 에이전트 안의 LLM 토큰은 LangGraph가 하위 그래프 메시지로 보고 걸러 주므로 `token`에 섞이지 않는다.
도중에 예외가 나면 `error` 하나로 끝낸다. 도구 오류(ok=false)는 예외가 아니라 `tool_end(ok=false)`이고 스트림은 계속된다.
"""

from __future__ import annotations

import json
import logging
from collections.abc import AsyncIterator, Sequence
from typing import Any

from geoagent import timing
from geoagent.graph import turn_input
from geoagent.runtime import run_config
from geoagent.schemas import AnswerTokenFilter, chat_response
from geoagent.usage import UsageCollector, with_collector

logger = logging.getLogger(__name__)

STREAM_MODES = ["custom", "messages", "values"]
ANSWER_NODES = ("agent", "orchestrator")  # 최종 답을 쓰는 노드: 단일 에이전트 / 오케스트레이터

Event = tuple[str, dict[str, Any]]


async def chat_events(
    graph: Any, agent: str, session_id: str, message: str, history: Sequence[Any] = (), model: str | None = None
) -> AsyncIterator[Event]:
    """(이벤트 이름, data) 쌍을 차례로 내보낸다. 예외를 밖으로 던지지 않고 `error` 이벤트로 끝낸다."""
    yield "session", {"session_id": session_id, "agent": agent}

    final_state: dict[str, Any] | None = None
    usage = UsageCollector()  # 10일 차: 이 질문에 쓴 토큰(모든 단계 합계) → done.usage
    config = with_collector(run_config(agent, session_id), usage)
    answer_filter = AnswerTokenFilter()  # Responses API 블록 리스트 조각에서 답 텍스트만 (commentary·추론·도구 호출 제외)
    started, first_token, route = timing.now(), None, "agent"
    try:
        turn = await turn_input(graph, config, message, history)
        async for mode, chunk in graph.astream(turn, config, stream_mode=STREAM_MODES):
            if mode == "custom":
                if isinstance(chunk, dict) and "event" in chunk:
                    if chunk["event"] == "route":  # 9일 차: 오케스트레이터가 고른 경로. 로그에만 쓰고 내보내지 않는다
                        route = str(chunk["data"].get("route") or route)
                        continue
                    if chunk["event"] == "token" and first_token is None:
                        first_token = timing.now()
                    yield chunk["event"], chunk["data"]
            elif mode == "messages":
                text = _answer_token(answer_filter, *chunk)
                if text:
                    if first_token is None:
                        first_token = timing.now()
                    yield "token", {"text": text}
            elif mode == "values":
                final_state = chunk
    except Exception as exc:  # noqa: BLE001 - 스트림은 항상 정해진 이벤트로 끝나야 한다
        logger.exception("chat stream failed (agent=%s, session=%s)", agent, session_id)
        yield "error", {"message": f"답변을 만드는 중 오류가 발생했습니다 ({type(exc).__name__}). 잠시 후 다시 시도해 주세요."}
        return
    finally:
        timing.log_stream(agent, route, started, first_token)

    if final_state is None:
        yield "error", {"message": "에이전트가 아무 결과도 내지 않았습니다."}
        return
    yield "done", chat_response(session_id, agent, final_state, usage.summary(model)).model_dump()


def _answer_token(answer_filter: AnswerTokenFilter, message: Any, metadata: dict[str, Any]) -> str:
    """agent 노드 LLM이 낸 텍스트 조각만 고른다. 도구 호출 조각·ToolMessage·사용자 입력은 버린다.

    Responses API에서는 조각의 content가 문자열이 아니라 블록 리스트(`[{"type": "text", "text": "안", "index": 1}]`)이고,
    추론(reasoning) 블록·도구 호출 전 안내(phase="commentary")가 섞일 수 있어 `AnswerTokenFilter`로 거른다.
    """
    if metadata.get("langgraph_node") not in ANSWER_NODES:
        return ""
    return answer_filter.text(message)


def format_sse(event: str, data: dict[str, Any]) -> str:
    """SSE 한 건. data는 한 줄 JSON이라 줄바꿈 이스케이프가 필요 없다."""
    return f"event: {event}\ndata: {json.dumps(data, ensure_ascii=False)}\n\n"


async def sse_stream(
    graph: Any, agent: str, session_id: str, message: str, history: Sequence[Any] = (), model: str | None = None
) -> AsyncIterator[str]:
    async for event, data in chat_events(graph, agent, session_id, message, history, model):
        yield format_sse(event, data)
