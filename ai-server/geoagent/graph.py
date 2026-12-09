"""GeoAgent LangGraph: agent 노드 + tools 노드의 ReAct 루프 (비동기).

    START ──▶ agent ──(tool_calls 있음)──▶ tools ──┐
                ▲  └──(tool_calls 없음)──▶ END      │
                └───────────────────────────────────┘

- agent: 시스템 프롬프트(SOUL.md) + 대화 기록으로 LLM 호출. 도구를 고르거나 최종 답을 낸다.
- tools: LLM이 고른 도구를 실행해 ToolMessage로 돌려주고, 결과에서 지도 강조용 lsoaCode·borough를 모은다.
  도구마다 실행 직전·직후에 `tool_start`/`tool_end` 사용자 정의 이벤트를 스트림에 쓴다
  (`graph.astream(stream_mode=[..., "custom"])`일 때만 전달되고, `ainvoke`에서는 아무 일도 하지 않는다).
- 도구 호출 한도(max_tool_calls)에 닿으면 agent는 도구 없이 LLM을 불러 지금까지의 결과로 답하게 한다.
- 대화 기록은 체크포인터에 thread_id별로 남는다. 아래 "턴 단위" 필드는 매 질문마다 초기화한다.

6일 차: 오케스트레이터가 이 그래프를 전문 에이전트(숙소·치안)의 실행기로도 쓴다(`orchestrator.py`).
그때는 입력에 `tool_budget`을 넣어 이번 위임에서 쓸 수 있는 도구 호출 수를 정의의 `max_tool_calls`보다 작게 줄인다.

3일 차: 노드를 `async`로 바꿨다. LLM은 `ainvoke`, 도구는 `httpx.AsyncClient` 기반 코루틴이라
스트리밍 중에도 이벤트 루프가 막히지 않는다. 그래서 그래프는 `ainvoke`/`astream`으로만 실행한다.
"""

from __future__ import annotations

import json
from collections.abc import Sequence
from typing import Annotated, Any, TypedDict

from langchain_core.language_models import BaseChatModel
from langchain_core.messages import AIMessage, AnyMessage, HumanMessage, SystemMessage, ToolMessage
from langchain_core.runnables import RunnableConfig
from langchain_core.tools import BaseTool
from langgraph.checkpoint.base import BaseCheckpointSaver
from langgraph.config import get_stream_writer
from langgraph.graph import END, START, StateGraph
from langgraph.graph.message import add_messages
from pydantic import ValidationError

from geoagent import timing
from geoagent.agent_spec import AgentSpec
from geoagent.llm_retry import ainvoke_with_retry
from geoagent.tool_results import collect_highlights, summarize_tool_result

LIMIT_REACHED_NOTE = (
    "도구 호출 한도에 도달했다. 더 이상 도구를 부르지 말고, 지금까지 확인한 결과만으로 "
    "한국어 답변을 마무리하라. 확인하지 못한 부분은 \"확인하지 못했습니다\"처럼 밝혀라. "
    "답변은 처음부터 끝까지 존댓말(합니다체)로 쓰고, 주의사항·확인하지 못한 항목도 \"~습니다/~됩니다\"로 끝내라(반말 \"~다/~했다/~않았다\" 금지)."
)


class AgentState(TypedDict, total=False):
    # 대화 전체(세션 단위로 누적)
    messages: Annotated[list[AnyMessage], add_messages]
    # 턴 단위(질문마다 초기화)
    tool_call_count: int
    tool_calls: list[dict[str, Any]]
    lsoa_codes: list[str]
    boroughs: list[str]
    # (선택) 이번 턴의 도구 호출 한도. 없으면 정의의 max_tool_calls. 오케스트레이터가 위임할 때 넣는다.
    tool_budget: int


def new_turn_input(message: str) -> AgentState:
    """새 질문 하나에 대한 그래프 입력. 턴 단위 필드를 초기화한다."""
    return {
        "messages": [HumanMessage(content=message)],
        "tool_call_count": 0,
        "tool_calls": [],
        "lsoa_codes": [],
        "boroughs": [],
    }


def history_messages(history: Sequence[Any]) -> list[AnyMessage]:
    """`ChatRequest.history`(role·content) → LangChain 메시지. user는 HumanMessage, assistant는 AIMessage."""
    return [
        HumanMessage(content=h.content) if h.role == "user" else AIMessage(content=h.content)
        for h in history
    ]


async def turn_input(graph: Any, config: dict[str, Any], message: str, history: Sequence[Any] = ()) -> AgentState:
    """새 질문의 그래프 입력. `history`가 있고 이 thread의 대화 기억이 **비어 있을 때만** 질문 앞에 채운다.

    AI 서버가 다시 켜져 메모리(InMemorySaver)의 대화가 사라진 경우, Spring이 DB에 저장한 최근 대화를 보내 맥락을 되살린다.
    이미 대화가 있으면(서버가 계속 떠 있었으면) history를 무시해 같은 대화가 두 번 들어가지 않게 한다.
    """
    turn = new_turn_input(message)
    if history:
        try:
            snapshot = await graph.aget_state(config)
        except ValueError:  # 체크포인터 없이 만든 그래프: 기억이 없으므로 항상 채운다
            snapshot = None
        existing = (snapshot.values or {}).get("messages") if snapshot is not None else None
        if not existing:
            turn["messages"] = [*history_messages(history), *turn["messages"]]
    return turn


def build_graph(
    llm: BaseChatModel,
    tools: list[BaseTool],
    spec: AgentSpec,
    checkpointer: BaseCheckpointSaver | bool | None = None,
):
    """checkpointer: 대화 기억 저장소. 전문 에이전트처럼 기억이 필요 없는 실행기는 `False`
    (다른 그래프의 노드 안에서 실행될 때 부모의 체크포인터를 물려받지 않게 한다)."""
    allowed = [t for t in tools if t.name in spec.tools]
    tools_by_name = {t.name: t for t in allowed}
    llm_with_tools = llm.bind_tools(allowed)
    system = SystemMessage(content=spec.system_prompt)

    # ---- 노드 -------------------------------------------------------------------

    def limit_of(state: AgentState) -> int:
        return state.get("tool_budget") or spec.max_tool_calls

    async def agent(state: AgentState, config: RunnableConfig) -> dict[str, Any]:
        messages = [system, *state["messages"]]
        started = timing.now()
        # 일시적인 LLM 오류(타임아웃·연결·5xx·rate limit)는 잠깐 쉬고 한 번만 다시 부른다(결함 N-1, llm_retry.py)
        if state.get("tool_call_count", 0) >= limit_of(state):
            response = await ainvoke_with_retry(
                llm, [*messages, SystemMessage(content=LIMIT_REACHED_NOTE)], config, spec.name
            )
        else:
            response = await ainvoke_with_retry(llm_with_tools, messages, config, spec.name)
        timing.log_llm(spec.name, "step", started, response)
        return {"messages": [response]}

    async def run_tools(state: AgentState) -> dict[str, Any]:
        last = state["messages"][-1]
        assert isinstance(last, AIMessage)
        emit = get_stream_writer()
        used = state.get("tool_call_count", 0)
        limit = limit_of(state)
        lsoa_codes = list(state.get("lsoa_codes", []))
        boroughs = list(state.get("boroughs", []))
        records = list(state.get("tool_calls", []))
        results: list[ToolMessage] = []

        # 순서대로 하나씩 실행한다: 호출 한도 계산과 SSE 이벤트 순서가 결정적이 된다.
        for call in last.tool_calls:
            name, args, call_id = call["name"], call.get("args") or {}, call["id"]
            emit({"event": "tool_start", "data": {
                "id": call_id, "name": name, "args": args, "label": spec.label_for(name),
            }})
            # OpenAI는 모든 tool_call에 대응하는 ToolMessage를 요구하므로, 건너뛰는 호출에도 결과를 남긴다.
            if used >= limit:
                content = _error("tool_limit_reached", f"도구 호출 한도({limit}회)를 넘었습니다. 지금까지의 결과로 답하세요.")
            elif name not in tools_by_name:
                content = _error("unknown_tool", f"알 수 없는 도구: {name}. 가능한 값: {sorted(tools_by_name)}")
            else:
                used += 1
                records.append({"name": name, "args": args})
                started = timing.now()
                content = await _invoke_tool(tools_by_name[name], args)
                timing.log_tool(spec.name, name, started, '"ok": false' not in content[:40])
                collect_highlights(name, args, content, lsoa_codes, boroughs)
            emit({"event": "tool_end", "data": {"id": call_id, "name": name, **summarize_tool_result(name, content)}})
            results.append(ToolMessage(content=content, tool_call_id=call_id, name=name))

        return {
            "messages": results,
            "tool_call_count": used,
            "tool_calls": records,
            "lsoa_codes": lsoa_codes,
            "boroughs": boroughs,
        }

    # ---- 분기 -------------------------------------------------------------------

    def route_after_agent(state: AgentState) -> str:
        last = state["messages"][-1]
        if isinstance(last, AIMessage) and last.tool_calls:
            return "tools"
        return END

    graph = StateGraph(AgentState)
    graph.add_node("agent", agent)
    graph.add_node("tools", run_tools)
    graph.add_edge(START, "agent")
    graph.add_conditional_edges("agent", route_after_agent, {"tools": "tools", END: END})
    graph.add_edge("tools", "agent")
    return graph.compile(checkpointer=checkpointer)


# ---- 도우미 -----------------------------------------------------------------------


def _error(code: str, message: str) -> str:
    return json.dumps({"ok": False, "error": code, "message": message}, ensure_ascii=False)


async def _invoke_tool(tool: BaseTool, args: dict[str, Any]) -> str:
    """도구 실행. 예외도 LLM이 읽을 수 있는 결과로 바꿔서 그래프(와 스트림)가 끊기지 않게 한다.

    - 파라미터 스키마 위반(Pydantic ValidationError) → `invalid_parameters` (LLM이 고쳐서 재호출)
    - 그 밖의 예외(도구 코드 버그 등)            → `tool_error`
    """
    try:
        result = await tool.ainvoke(args)
    except ValidationError as exc:
        return _error("invalid_parameters", f"{type(exc).__name__}: {exc}. 파라미터를 고쳐 다시 호출하세요.")
    except Exception as exc:  # noqa: BLE001 - LLM에게 오류를 돌려주는 것이 목적
        return _error("tool_error", f"도구 실행 중 오류: {type(exc).__name__}: {exc}. 같은 호출을 반복하지 마세요.")
    return result if isinstance(result, str) else json.dumps(result, ensure_ascii=False)
