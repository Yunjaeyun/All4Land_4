"""오케스트레이터 LangGraph (6일 차): 질문을 전문 에이전트에게 나눠 맡기고 결과를 합친다.

    START ─▶ start_turn ─▶ orchestrator ──(delegate_task 호출 없음: 최종 답 = 통합)──▶ END
                              ▲   │
                              │   └──(delegate_task 호출 있음)──▶ dispatch
                              │                                     │ Send × N (병렬)
                              │                       ┌─────────────┴─────────────┐
                              │                       ▼                           ▼
                              │              specialist(숙소 에이전트)    specialist(치안 에이전트)
                              │              └ 전문 에이전트 그래프(graph.py: agent ⇄ tools) 실행
                              │                       └─────────────┬─────────────┘
                              └──────────────────────────────── merge (호출 순서대로 결과 합치기)

- orchestrator: 오케스트레이터 SOUL + 대화 기록으로 LLM을 부른다. 도구는 `delegate_task(agent, task)` 하나뿐이다.
  위임 결과(ToolMessage)를 읽은 다음 차례에는 결과를 합쳐 최종 답을 쓴다(= 통합 단계).
  한도에 닿으면 도구 없이 불러 지금까지의 결과로 답하게 한다.
- dispatch: 위임 요청을 검사한다(모르는 에이전트·빈 작업·위임 한도·도구 한도). 받아들인 위임마다 도구 예산을
  나눠 주고 `agent_start`를 **호출 순서대로** 쓴 뒤, `Send`로 전문 에이전트를 **동시에** 실행한다.
  거절한 위임은 `agent_start` + `agent_end(ok=false)`를 바로 쓴다.
- specialist: 레지스트리에서 이름으로 찾은 전문 에이전트의 그래프를 실행한다. 그 안의 `tool_start`/`tool_end`에
  `agent` 필드를 붙여 그대로 다시 쓰고, 끝나면 `agent_end`를 쓴다. 예외가 나도 그래프를 멈추지 않고
  실패 결과(`agent_error`)를 돌려줘, 오케스트레이터가 나머지 결과로 답할 수 있게 한다.
- merge: 전문 에이전트 결과를 **위임 호출 순서대로** 합친다(완료 순서와 무관 → 결과가 결정적).
  `tool_calls`(어느 에이전트가 불렀는지 `agent` 포함)·`lsoa_codes`·`boroughs`를 모으고, 위임 하나당 ToolMessage를 남긴다.

무한 위임을 막는 장치
- 위임 깊이 1: 위임 대상은 오케스트레이터일 수 없다(레지스트리가 시작 때 검사). 전문 에이전트 그래프에는 위임 도구가 없다.
- `max_rounds`: 위임 왕복 횟수(기본 2 — "치안으로 자치구를 좁힌 뒤 그 자치구의 숙소"처럼 앞 결과가 필요한 질문용).
- `max_delegations`: 한 질문의 위임 총횟수(기본 4).
- `max_tool_calls`: 전문 에이전트들이 부르는 도구 호출의 합계. 위임마다 남은 예산을 나눠 `tool_budget`으로 넘긴다.
"""

from __future__ import annotations

import json
import logging
import uuid
from collections.abc import Callable
from typing import Annotated, Any, Literal, TypedDict

from langchain_core.language_models import BaseChatModel
from langchain_core.messages import AIMessage, AIMessageChunk, AnyMessage, HumanMessage, SystemMessage, ToolMessage
from langchain_core.runnables import RunnableConfig
from langchain_core.tools import BaseTool, StructuredTool
from langgraph.checkpoint.base import BaseCheckpointSaver
from langgraph.config import get_stream_writer
from langgraph.graph import END, START, StateGraph
from langgraph.graph.message import add_messages
from langgraph.types import Send
from pydantic import BaseModel, Field

from geoagent import timing
from geoagent.agent_spec import AgentSpec
from geoagent.graph import new_turn_input
from geoagent.llm_retry import ainvoke_with_retry
from geoagent.registry import AgentRegistry
from geoagent.schemas import message_text

logger = logging.getLogger(__name__)

DELEGATE_TOOL = "delegate_task"
MAX_TASK_LENGTH = 1000  # 위임 task 최대 글자 수 (DelegateArgs 스키마와 dispatch 검사가 함께 쓴다)
SPECIALIST_RECURSION_LIMIT = 50

FINAL_NOTE = (
    "위임 한도에 도달했다. 더 이상 delegate_task를 부르지 말고, 지금까지 전문 에이전트가 확인한 결과만으로 "
    "한국어 최종 답변을 써라. 확인하지 못한 부분은 \"확인하지 못했습니다\"처럼 밝혀라. "
    "답변은 처음부터 끝까지 존댓말(합니다체)로 쓰고, 주의사항·확인하지 못한 항목도 \"~습니다/~됩니다\"로 끝내라(반말 \"~다/~했다/~않았다\" 금지)."
)

DIRECT_NOTE = (
    "이번 질문은 오케스트레이터를 거치지 않고 네 답이 사용자에게 바로 전해진다. "
    "한국어로 결론 → 근거(도구로 확인한 수치) → 주의사항 순서로 짧게 쓴다. "
    "답변은 처음부터 끝까지 존댓말(합니다체)로 쓰고, 주의사항·확인하지 못한 항목도 \"~습니다/~됩니다\"로 끝내라(반말 \"~다/~했다/~않았다\" 금지). "
    "여러 곳을 같은 지표로 비교하면 마크다운 표(첫 줄 열 이름, 둘째 줄 `| --- | --- |` 구분 줄, 한 줄에 한 곳, 열 5개 이하)로 쓴다. "
    "앞의 대화는 '그 동네' 같은 말이 무엇을 가리키는지 알기 위한 맥락이다. 이번 답의 수치는 도구로 확인한 것만 쓴다."
)
DIRECT_HISTORY = 6  # 빠른 경로에서 전문 에이전트에게 맥락으로 넘기는 최근 대화(질문·답) 메시지 수

AGENT_ERROR_SUMMARIES = {
    "unknown_agent": "알 수 없는 에이전트",
    "invalid_parameters": "위임 내용 오류",
    "delegation_limit_reached": "위임 한도 초과",
    "tool_limit_reached": "도구 호출 한도 초과",
    "agent_error": "에이전트 실행 오류",
}

SpecialistGraph = Callable[[AgentSpec], Any]


def _results(left: list[dict[str, Any]] | None, right: list[dict[str, Any]] | None) -> list[dict[str, Any]]:
    """전문 에이전트 결과 모으기. 병렬 실행한 노드들의 결과를 더하고, `None`을 쓰면 비운다(라운드마다)."""
    if right is None:
        return []
    return [*(left or []), *right]


class OrchestratorState(TypedDict, total=False):
    # 대화 전체(세션 단위로 누적). 위임 요청(AIMessage.tool_calls)과 결과(ToolMessage)도 남아 다음 질문의 맥락이 된다.
    messages: Annotated[list[AnyMessage], add_messages]
    # 턴 단위 — 응답(`done`)에 쓰는 값. 전문 에이전트 결과를 합친 것이다.
    tool_call_count: int  # 전문 에이전트들이 부른 도구 호출 합계
    tool_calls: list[dict[str, Any]]  # [{name, args, agent}]
    lsoa_codes: list[str]
    boroughs: list[str]
    # 턴 단위 — 위임 관리
    delegation_count: int
    rounds: int
    jobs: list[dict[str, Any]]  # 이번 라운드의 위임(호출 순서). 거절된 것은 error가 있다
    results: Annotated[list[dict[str, Any]], _results]  # 이번 라운드의 전문 에이전트 결과(완료 순서)
    # 9일 차: 빠른 경로로 바로 답할 전문 에이전트(없으면 보통 경로)와 그 실행이 답을 냈는지
    fast_agent: str | None
    fast_answered: bool


def _text(message: Any) -> str:
    """사용자 질문·AI 답 모두의 텍스트 (schemas.message_text는 AIMessage만 본다)."""
    if isinstance(message, AIMessage):
        return message_text(message)
    content = getattr(message, "content", "")
    if isinstance(content, str):
        return content
    return "".join(b.get("text", "") for b in content if isinstance(b, dict) and b.get("type", "text") == "text")


def pick_fast_agent(question: str, routes: dict[str, list[str]]) -> str | None:
    """질문이 **한** 전문 에이전트의 키워드에만 걸리면 그 이름, 아니면 None(보통 경로).

    둘 다 걸리는 질문("안전한 동네의 숙소")은 앞 결과가 필요하거나 합쳐야 하므로 오케스트레이터가 맡는다.
    아무것도 안 걸리는 질문(인사, 서비스 설명)도 오케스트레이터가 바로 짧게 답한다.
    """
    text = question.lower()
    hits = [agent for agent, words in routes.items() if any(word in text for word in words)]
    return hits[0] if len(hits) == 1 else None


def recent_dialogue(messages: list[AnyMessage], limit: int = DIRECT_HISTORY) -> list[AnyMessage]:
    """이전 대화에서 사용자 질문과 최종 답(도구 호출이 없는 AIMessage)만 골라 최근 `limit`개."""
    kept: list[AnyMessage] = []
    for message in messages:
        if isinstance(message, HumanMessage):
            kept.append(HumanMessage(content=_text(message)))
        elif isinstance(message, AIMessage) and not message.tool_calls and message_text(message):
            kept.append(AIMessage(content=message_text(message)))
    return kept[-limit:] if limit else []


def describe_delegates(members: list[AgentSpec]) -> str:
    """SOUL.md의 `{delegates}` 자리에 넣는 전문 에이전트 소개."""
    return "\n".join(
        f"- `{m.name}` ({m.display_name}): {m.role}. 쓰는 도구: {', '.join(m.tools)}" for m in members
    )


def make_delegate_tool(members: list[AgentSpec]) -> BaseTool:
    """LLM에게 보여 줄 위임 도구. 실행은 그래프의 dispatch/specialist 노드가 맡으므로 함수 본문은 쓰이지 않는다."""
    names = tuple(m.name for m in members)
    roster = "; ".join(f"{m.name} = {m.display_name}({m.role})" for m in members)

    class DelegateArgs(BaseModel):
        agent: Literal[names] = Field(description=f"일을 맡길 전문 에이전트 이름. {roster}")  # type: ignore[valid-type]
        task: str = Field(
            min_length=1,
            max_length=MAX_TASK_LENGTH,
            description=(
                "그 에이전트에게 맡길 일. 전문 에이전트는 이전 대화를 보지 못하므로 자치구·조건·인원 등 필요한 맥락을 "
                "모두 담은 한국어 문장으로 쓴다. 예: 'Camden에서 치안 등급 2 이하인 동네 3곳을 찾아 코드와 사건률을 알려줘'"
            ),
        )

    async def _handled_by_graph(**_: Any) -> str:  # pragma: no cover - 그래프가 직접 처리한다
        raise RuntimeError("delegate_task는 오케스트레이터 그래프가 처리합니다.")

    return StructuredTool.from_function(
        coroutine=_handled_by_graph,
        name=DELEGATE_TOOL,
        description=(
            "전문 에이전트에게 일을 맡기고 그 결과(답변, 강조할 LSOA·자치구)를 받는다. "
            "숙소·가격은 숙소 에이전트, 치안·동네 환경은 치안 에이전트. 서로 독립적인 일이면 한 번에 여러 번 불러 동시에 맡긴다."
        ),
        args_schema=DelegateArgs,
    )


def build_orchestrator_graph(
    llm: BaseChatModel,
    spec: AgentSpec,
    registry: AgentRegistry,
    specialist_graph: SpecialistGraph,
    checkpointer: BaseCheckpointSaver | None = None,
    fast_path: bool = False,
):
    """spec: 오케스트레이터 정의. specialist_graph: 전문 에이전트 정의 → 실행 그래프(캐시는 호출 쪽이 맡는다).
    fast_path(9일 차): True면 정의의 `fast_routes`로 한 분야 질문을 전문 에이전트에게 바로 보낸다."""
    members = [registry.get(name) for name in spec.delegates]
    members_by_name = {m.name: m for m in members}
    routes = spec.fast_routes if fast_path else {}
    system = SystemMessage(content=spec.system_prompt.replace("{delegates}", describe_delegates(members)))
    llm_with_delegate = llm.bind_tools([make_delegate_tool(members)])

    def can_delegate(state: OrchestratorState) -> bool:
        return (
            state.get("rounds", 0) < spec.max_rounds
            and state.get("delegation_count", 0) < spec.max_delegations
            and state.get("tool_call_count", 0) < spec.max_tool_calls
        )

    # ---- 노드 -------------------------------------------------------------------

    async def start_turn(state: OrchestratorState) -> dict[str, Any]:
        """질문마다 위임 관리 값을 비우고(체크포인터에 지난 질문의 값이 남아 있으므로) 경로를 고른다."""
        question = state["messages"][-1]
        agent = pick_fast_agent(_text(question), routes) if isinstance(question, HumanMessage) else None
        get_stream_writer()({"event": "route", "data": {"route": "fast" if agent else "orchestrator", "agent": agent}})
        return {"delegation_count": 0, "rounds": 0, "jobs": [], "results": None, "fast_agent": agent, "fast_answered": False}

    async def direct(state: OrchestratorState) -> dict[str, Any]:
        """9일 차 빠른 경로: 고른 전문 에이전트 하나가 질문에 바로 답한다. 오케스트레이터 LLM은 부르지 않는다.

        화면은 보통 경로와 같은 모양이다: `agent_start` → 그 에이전트의 tool_* → `token`* → `agent_end`.
        전문 에이전트는 대화 기억이 없으므로 최근 질문·답(DIRECT_HISTORY개)을 맥락으로 함께 넘긴다.
        답을 내지 못하고 실패하면(토큰을 보내기 전) 보통 경로(오케스트레이터)로 넘어간다.
        """
        member = members_by_name[state["fast_agent"]]
        emit = get_stream_writer()
        question = state["messages"][-1]
        job_id = f"fast-{uuid.uuid4().hex[:8]}"
        emit({"event": "agent_start", "data": {
            "id": job_id, "agent": member.name, "display_name": member.display_name, "task": _text(question),
        }})
        turn = {
            **new_turn_input(_text(question)),
            "tool_budget": min(member.max_tool_calls, spec.max_tool_calls),
        }
        turn["messages"] = [SystemMessage(content=DIRECT_NOTE), *recent_dialogue(state["messages"][:-1]), *turn["messages"]]
        final, failure, streamed = await run_specialist(member, turn, stream_answer=True)

        messages = final.get("messages") or []
        answer = message_text(messages[-1]) if messages and failure is None else ""
        records = [{**record, "agent": member.name} for record in final.get("tool_calls", [])]
        used = final.get("tool_call_count", 0)
        if failure is not None and not streamed:
            emit({"event": "agent_end", "data": {
                "id": job_id, "agent": member.name, "display_name": member.display_name,
                "ok": False, "error": "agent_error", "summary": AGENT_ERROR_SUMMARIES["agent_error"],
            }})
            # 실행된 도구 기록은 남기고 보통 경로로. 오케스트레이터가 이 에이전트를 다시 부를 수 있도록 위임 횟수는 쓰지 않는다
            return {"tool_calls": records, "tool_call_count": used, "fast_answered": False}
        if not answer:  # 토큰을 보내다 끊긴 경우: 지금까지 보낸 글이 답이다
            answer = "답을 끝까지 만들지 못했습니다. 잠시 후 다시 질문해 주세요."
            emit({"event": "token", "data": {"text": "\n\n" + answer}})
        lsoa_codes, boroughs = list(final.get("lsoa_codes", [])), list(final.get("boroughs", []))
        highlighted = len(lsoa_codes) + len(boroughs)
        emit({"event": "agent_end", "data": {
            "id": job_id, "agent": member.name, "display_name": member.display_name, "ok": True,
            "summary": f"도구 {used}번 사용" + (f" · 지도 강조 {highlighted}곳" if highlighted else ""),
        }})
        return {
            "messages": [AIMessage(content=answer)],
            "tool_calls": records,
            "tool_call_count": used,
            "lsoa_codes": lsoa_codes,
            "boroughs": boroughs,
            "fast_answered": True,
        }

    async def orchestrator(state: OrchestratorState, config: RunnableConfig) -> dict[str, Any]:
        messages = [system, *state["messages"]]
        started = timing.now()
        # 전문 에이전트와 같은 규칙으로 일시적 LLM 오류를 한 번 다시 시도한다(결함 N-1, llm_retry.py)
        if can_delegate(state):
            response = await ainvoke_with_retry(llm_with_delegate, messages, config, spec.name)
        else:
            response = await ainvoke_with_retry(llm, [*messages, SystemMessage(content=FINAL_NOTE)], config, spec.name)
        phase = "decide" if isinstance(response, AIMessage) and response.tool_calls else "answer"
        timing.log_llm(spec.name, phase, started, response)
        return {"messages": [response]}

    async def dispatch(state: OrchestratorState) -> dict[str, Any]:
        last = state["messages"][-1]
        assert isinstance(last, AIMessage)
        emit = get_stream_writer()
        rounds = state.get("rounds", 0)
        count = state.get("delegation_count", 0)
        remaining = spec.max_tool_calls - state.get("tool_call_count", 0)

        jobs: list[dict[str, Any]] = []
        for call in last.tool_calls:
            args = call.get("args") or {}
            job: dict[str, Any] = {"id": call["id"], "agent": str(args.get("agent") or ""), "task": str(args.get("task") or "").strip()}
            if call["name"] != DELEGATE_TOOL or job["agent"] not in members_by_name:
                job["error"] = "unknown_agent"
                job["message"] = f"알 수 없는 에이전트: {job['agent'] or call['name']}. 가능한 값: {sorted(members_by_name)}"
            elif not job["task"]:
                job["error"] = "invalid_parameters"
                job["message"] = "task가 비어 있습니다. 맡길 일을 문장으로 써서 다시 위임하세요."
            elif len(job["task"]) > MAX_TASK_LENGTH:
                # 스키마(DelegateArgs.task max_length)는 LLM에게 보여 주기만 하므로 여기서 실제로 검사한다(결함 B-2)
                job["error"] = "invalid_parameters"
                job["message"] = f"task가 너무 깁니다({len(job['task'])}자). {MAX_TASK_LENGTH}자 이하로 줄여 다시 위임하세요."
            elif rounds >= spec.max_rounds or count >= spec.max_delegations:
                job["error"] = "delegation_limit_reached"
                job["message"] = (
                    f"위임 한도(라운드 {spec.max_rounds}번, 위임 {spec.max_delegations}번)를 넘었습니다. 지금까지의 결과로 답하세요."
                )
            else:
                count += 1
            jobs.append(job)

        # 남은 도구 예산을 받아들인 위임에 고르게 나눈다(앞쪽부터 나머지 1씩). 각자 정의의 max_tool_calls를 넘지 않는다.
        accepted = [job for job in jobs if "error" not in job]
        for index, job in enumerate(accepted):
            share = max(remaining, 0) // len(accepted) + (1 if index < max(remaining, 0) % len(accepted) else 0)
            budget = min(members_by_name[job["agent"]].max_tool_calls, share)
            if budget < 1:
                count -= 1
                job["error"] = "tool_limit_reached"
                job["message"] = f"도구 호출 한도({spec.max_tool_calls}회)를 다 썼습니다. 지금까지의 결과로 답하세요."
            else:
                job["budget"] = budget

        for job in jobs:  # 호출 순서대로 시작(과 거절) 이벤트를 쓴다
            member = members_by_name.get(job["agent"])
            display_name = member.display_name if member else job["agent"]
            emit({"event": "agent_start", "data": {
                "id": job["id"], "agent": job["agent"], "display_name": display_name, "task": job["task"],
            }})
            if "error" in job:
                emit({"event": "agent_end", "data": {
                    "id": job["id"], "agent": job["agent"], "display_name": display_name, "ok": False,
                    "error": job["error"], "summary": AGENT_ERROR_SUMMARIES[job["error"]],
                }})
        return {"jobs": jobs, "results": None, "delegation_count": count, "rounds": rounds + 1}

    async def run_specialist(
        member: AgentSpec, turn: dict[str, Any], stream_answer: bool = False
    ) -> tuple[dict[str, Any], Exception | None, bool]:
        """전문 에이전트 그래프를 실행하며 그 안의 tool_* 이벤트에 `agent`를 붙여 다시 쓴다.
        stream_answer(빠른 경로): 그 에이전트가 쓰는 최종 답 토큰도 `token` 이벤트로 바로 흘려보낸다.
        돌려주는 값: (마지막 상태, 예외 또는 None, 토큰을 하나라도 보냈는지)."""
        emit = get_stream_writer()
        final: dict[str, Any] = {}
        failure: Exception | None = None
        streamed = False
        modes = ["custom", "messages", "values"] if stream_answer else ["custom", "values"]
        started = timing.now()
        try:
            graph = specialist_graph(member)
            async for mode, chunk in graph.astream(turn, {"recursion_limit": SPECIALIST_RECURSION_LIMIT}, stream_mode=modes):
                if mode == "custom" and isinstance(chunk, dict) and "event" in chunk:
                    emit({"event": chunk["event"], "data": {**chunk["data"], "agent": member.name}})
                elif mode == "messages":
                    text = _answer_chunk(*chunk)
                    if text:
                        streamed = True
                        emit({"event": "token", "data": {"text": text}})
                elif mode == "values":
                    final = chunk
        except Exception as exc:  # noqa: BLE001 - 한 에이전트의 실패가 전체 답을 막지 않게 한다
            logger.exception("specialist %s failed", member.name)
            failure = exc
        timing.log_specialist(
            member.name, started,
            sum(1 for m in final.get("messages") or [] if isinstance(m, AIMessage)), final.get("tool_call_count", 0),
        )
        return final, failure, streamed

    async def specialist(job: dict[str, Any]) -> dict[str, Any]:
        """전문 에이전트 하나를 실행한다 (`Send`로 받은 위임 하나가 입력)."""
        member = members_by_name[job["agent"]]
        emit = get_stream_writer()
        turn = {**new_turn_input(job["task"]), "tool_budget": job["budget"]}
        final, failure, _ = await run_specialist(member, turn)

        records = [{**record, "agent": member.name} for record in final.get("tool_calls", [])]
        result: dict[str, Any] = {
            "id": job["id"],
            "agent": member.name,
            "tool_calls": records,
            "tool_call_count": final.get("tool_call_count", 0),
        }
        if failure is None:
            messages = final.get("messages") or []
            result.update(
                ok=True,
                answer=message_text(messages[-1]) if messages else "",
                lsoa_codes=list(final.get("lsoa_codes", [])),
                boroughs=list(final.get("boroughs", [])),
            )
            highlighted = len(result["lsoa_codes"]) + len(result["boroughs"])
            summary = f"도구 {result['tool_call_count']}번 사용" + (f" · 지도 강조 {highlighted}곳" if highlighted else "")
            end = {"ok": True, "summary": summary}
        else:
            # 실패한 에이전트의 강조는 버린다(답에 근거로 쓰이지 않으므로). 실제로 실행된 도구 기록은 남긴다.
            result.update(
                ok=False,
                error="agent_error",
                message=f"{member.display_name} 실행 중 오류({type(failure).__name__}). 다른 결과로 답하세요.",
                lsoa_codes=[],
                boroughs=[],
            )
            end = {"ok": False, "error": "agent_error", "summary": AGENT_ERROR_SUMMARIES["agent_error"]}
        emit({"event": "agent_end", "data": {
            "id": job["id"], "agent": member.name, "display_name": member.display_name, **end,
        }})
        return {"results": [result]}

    async def merge(state: OrchestratorState) -> dict[str, Any]:
        by_id = {result["id"]: result for result in state.get("results") or []}
        records = list(state.get("tool_calls", []))
        lsoa_codes = list(state.get("lsoa_codes", []))
        boroughs = list(state.get("boroughs", []))
        used = state.get("tool_call_count", 0)
        messages: list[ToolMessage] = []

        for job in state.get("jobs", []):  # 호출 순서 = 합치는 순서
            if "error" in job:
                content = {"ok": False, "agent": job["agent"], "error": job["error"], "message": job["message"]}
            else:
                result = by_id.get(job["id"]) or {
                    "ok": False, "error": "agent_error", "message": "결과가 없습니다.", "tool_calls": [], "tool_call_count": 0,
                }
                records.extend(result["tool_calls"])
                used += result["tool_call_count"]
                if result["ok"]:
                    for code in result["lsoa_codes"]:
                        _add(lsoa_codes, code)
                    for borough in result["boroughs"]:
                        _add(boroughs, borough)
                    content = {
                        "ok": True,
                        "agent": job["agent"],
                        "display_name": members_by_name[job["agent"]].display_name,
                        "answer": result["answer"],
                        "lsoa_codes": result["lsoa_codes"],
                        "boroughs": result["boroughs"],
                    }
                else:
                    content = {"ok": False, "agent": job["agent"], "error": result["error"], "message": result["message"]}
            messages.append(ToolMessage(
                content=json.dumps(content, ensure_ascii=False), tool_call_id=job["id"], name=DELEGATE_TOOL,
            ))

        return {
            "messages": messages,
            "tool_calls": records,
            "tool_call_count": used,
            "lsoa_codes": lsoa_codes,
            "boroughs": boroughs,
        }

    # ---- 분기 -------------------------------------------------------------------

    def route_after_start(state: OrchestratorState) -> str:
        return "direct" if state.get("fast_agent") else "orchestrator"

    def route_after_direct(state: OrchestratorState) -> str:
        return END if state.get("fast_answered") else "orchestrator"

    def route_after_orchestrator(state: OrchestratorState) -> str:
        last = state["messages"][-1]
        if isinstance(last, AIMessage) and last.tool_calls:
            return "dispatch"
        return END

    def fan_out(state: OrchestratorState) -> list[Send] | str:
        sends = [
            Send("specialist", {"id": job["id"], "agent": job["agent"], "task": job["task"], "budget": job["budget"]})
            for job in state.get("jobs", [])
            if "error" not in job
        ]
        return sends or "merge"

    graph = StateGraph(OrchestratorState)
    graph.add_node("start_turn", start_turn)
    graph.add_node("direct", direct)
    graph.add_node("orchestrator", orchestrator)
    graph.add_node("dispatch", dispatch)
    graph.add_node("specialist", specialist)
    graph.add_node("merge", merge)
    graph.add_edge(START, "start_turn")
    graph.add_conditional_edges("start_turn", route_after_start, {"direct": "direct", "orchestrator": "orchestrator"})
    graph.add_conditional_edges("direct", route_after_direct, {END: END, "orchestrator": "orchestrator"})
    graph.add_conditional_edges("orchestrator", route_after_orchestrator, {"dispatch": "dispatch", END: END})
    graph.add_conditional_edges("dispatch", fan_out, ["specialist", "merge"])
    graph.add_edge("specialist", "merge")
    graph.add_edge("merge", "orchestrator")
    return graph.compile(checkpointer=checkpointer)


def _answer_chunk(message: Any, metadata: dict[str, Any]) -> str:
    """빠른 경로: 전문 에이전트 그래프의 agent 노드가 쓰는 답 텍스트 조각만. 도구 호출 조각·도구 결과는 버린다."""
    if metadata.get("langgraph_node") != "agent" or not isinstance(message, (AIMessage, AIMessageChunk)):
        return ""
    if message.tool_calls or getattr(message, "tool_call_chunks", None):
        return ""
    return message_text(message)


def _add(target: list[str], value: Any) -> None:
    if isinstance(value, str) and value and value not in target:
        target.append(value)
