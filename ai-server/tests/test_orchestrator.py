"""6일 차 오케스트레이터: 위임(한 에이전트/두 에이전트·병렬), 하위 에이전트 실패, 위임 한도, 결과 합치기, SSE 순서."""

import asyncio
import json
import shutil
from typing import Any

import httpx
from fastapi.testclient import TestClient
from langchain_core.messages import AIMessage, HumanMessage, SystemMessage, ToolMessage

from geoagent.api import create_app
from geoagent.config import DEFAULT_AGENTS_DIR, Settings
from geoagent.orchestrator import DELEGATE_TOOL, FINAL_NOTE
from geoagent.streaming import chat_events
from tests.fakes import (
    BOROUGH_SUMMARY_RESPONSE,
    LSOA_SEARCH_RESPONSE,
    FailingChatModel,
    ScriptedChatModel,
    StreamingScriptedChatModel,
    make_runtime,
    run,
    tool_call,
)

ACCOMMODATION_RESPONSE = {
    "total": 14,
    "returned": 1,
    "items": [{"id": 7, "name": "Camden · Entire home · 1BR", "roomType": "Entire home/apt", "priceTotal": 120.0,
               "lsoaCode": "E01000907", "lsoaName": "Camden 001A", "safetyLevel": 2, "latitude": 51.5}],
}


def handler(request: httpx.Request) -> httpx.Response:
    if request.url.path == "/api/agent/lsoas":
        return httpx.Response(200, json=LSOA_SEARCH_RESPONSE)
    if request.url.path == "/api/agent/boroughs":
        return httpx.Response(200, json=BOROUGH_SUMMARY_RESPONSE)
    if request.url.path == "/api/accommodations/search":
        return httpx.Response(200, json=ACCOMMODATION_RESPONSE)
    return httpx.Response(404, json={"status": 404, "error": "Not Found"})


def delegate(*jobs: tuple[str, str, str]) -> AIMessage:
    """오케스트레이터 LLM의 위임 응답. jobs: (에이전트, 작업, 호출 ID)."""
    return AIMessage(content="", tool_calls=[
        {"name": DELEGATE_TOOL, "args": {"agent": agent, "task": task}, "id": call_id, "type": "tool_call"}
        for agent, task, call_id in jobs
    ])


async def collect(events):
    return [event async for event in events]


def orchestrate(llms, message="질문", session="s1", agents_dir=None, history=()):
    runtime, spatial = make_runtime(llms, handler=handler, agents_dir=agents_dir, default_agent="orchestrator")
    try:
        graph = runtime.graph(runtime.resolve(None))
        return run(collect(chat_events(graph, "orchestrator", session, message, history)))
    finally:
        run(spatial.aclose())


def names(events):
    return [name for name, _ in events]


def of_agent(events, agent):
    return [(name, data) for name, data in events if name.startswith(("agent_", "tool_")) and data.get("agent") == agent]


def tool_messages(call_messages):
    return {m.tool_call_id: json.loads(m.content) for m in call_messages if isinstance(m, ToolMessage)}


# ---- 한 에이전트만 ------------------------------------------------------------------


def test_delegates_to_one_specialist_and_merges_its_result():
    orchestrator = ScriptedChatModel(responses=[
        delegate(("safety-agent", "치안 사건률이 가장 낮은 자치구 3곳", "d1")),
        AIMessage(content="치안 에이전트 결과: Richmond upon Thames가 가장 낮습니다."),
    ])
    safety = ScriptedChatModel(responses=[
        tool_call("summarize_boroughs", {"sort": "crimeRate", "limit": 3}, "t1"),
        AIMessage(content="Richmond upon Thames, Kingston upon Thames, Sutton 순 (기록된 사건 기준)."),
    ])
    accommodation = ScriptedChatModel(responses=[])
    events = orchestrate({"orchestrator": orchestrator, "safety-agent": safety, "accommodation-agent": accommodation},
                         message="가장 안전한 자치구 3곳은?")

    assert names(events) == ["session", "agent_start", "tool_start", "tool_end", "agent_end", "token", "done"]
    session, start, tool_start, tool_end, end, token, done = (data for _, data in events)
    assert session == {"session_id": "s1", "agent": "orchestrator"}
    assert start == {"id": "d1", "agent": "safety-agent", "display_name": "치안 에이전트",
                     "task": "치안 사건률이 가장 낮은 자치구 3곳"}
    assert tool_start == {"id": "t1", "name": "summarize_boroughs", "args": {"sort": "crimeRate", "limit": 3},
                          "label": "자치구 비교 중", "agent": "safety-agent"}
    assert tool_end == {"id": "t1", "name": "summarize_boroughs", "ok": True, "summary": "자치구 6곳 비교",
                        "agent": "safety-agent"}
    assert end == {"id": "d1", "agent": "safety-agent", "display_name": "치안 에이전트", "ok": True,
                   "summary": "도구 1번 사용 · 지도 강조 3곳"}
    assert token == {"text": "치안 에이전트 결과: Richmond upon Thames가 가장 낮습니다."}
    assert done == {
        "session_id": "s1",
        "agent": "orchestrator",
        "answer": "치안 에이전트 결과: Richmond upon Thames가 가장 낮습니다.",
        "lsoa_codes": [],
        "boroughs": ["Richmond upon Thames", "Kingston upon Thames", "Sutton"],
        "tool_calls": [{"name": "summarize_boroughs", "args": {"sort": "crimeRate", "limit": 3}, "agent": "safety-agent"}],
    }

    assert accommodation.calls == []  # 맡기지 않은 에이전트는 부르지 않는다
    assert orchestrator.bound_tools == [DELEGATE_TOOL]  # 오케스트레이터는 위임 도구만 본다
    assert sorted(safety.bound_tools) == ["get_indicator_definitions", "get_lsoa_detail", "search_lsoas", "summarize_boroughs"]
    # 전문 에이전트는 대화 기록 없이 맡은 일만 받는다
    assert [type(m) for m in safety.calls[0]] == [SystemMessage, HumanMessage]
    assert safety.calls[0][1].content == "치안 사건률이 가장 낮은 자치구 3곳"
    assert "# 치안 에이전트" in safety.calls[0][0].content
    # 오케스트레이터의 두 번째 호출(통합)은 위임 결과를 ToolMessage로 받는다
    result = tool_messages(orchestrator.calls[1])["d1"]
    assert result["ok"] is True and result["agent"] == "safety-agent" and result["display_name"] == "치안 에이전트"
    assert result["answer"].startswith("Richmond upon Thames")
    assert result["boroughs"] == ["Richmond upon Thames", "Kingston upon Thames", "Sutton"]
    # SOUL의 {delegates} 자리에 전문 에이전트 소개가 들어간다
    system = orchestrator.calls[0][0].content
    assert "`safety-agent` (치안 에이전트)" in system and "`accommodation-agent` (숙소 에이전트)" in system
    assert "{" not in system


def test_direct_answer_without_delegation():
    orchestrator = ScriptedChatModel(responses=[AIMessage(content="안녕하세요! 런던 동네·숙소를 물어보세요.")])
    events = orchestrate({"orchestrator": orchestrator, "safety-agent": ScriptedChatModel(responses=[]),
                          "accommodation-agent": ScriptedChatModel(responses=[])}, message="안녕")
    assert names(events) == ["session", "token", "done"]
    assert events[-1][1]["tool_calls"] == [] and events[-1][1]["boroughs"] == []


# ---- 두 에이전트 모두 (병렬) ---------------------------------------------------------


def both_llms(accommodation=None):
    orchestrator = ScriptedChatModel(responses=[
        delegate(("safety-agent", "Camden에서 치안 등급 2 이하 동네", "d1"),
                 ("accommodation-agent", "Camden의 1박 150 이하 숙소", "d2")),
        AIMessage(content="종합 답변"),
    ])
    safety = ScriptedChatModel(responses=[
        tool_call("search_lsoas", {"borough": ["Camden"], "maxSafetyLevel": 2}, "s-t1"),
        AIMessage(content="E01004016, E01004610 (기록된 사건 기준)"),
    ])
    accommodation = accommodation or ScriptedChatModel(responses=[
        tool_call("search_accommodations", {"borough": "Camden", "maxPrice": 150}, "a-t1"),
        AIMessage(content="E01000907의 숙소 1개"),
    ])
    return {"orchestrator": orchestrator, "safety-agent": safety, "accommodation-agent": accommodation}


def test_delegates_to_both_and_merges_in_call_order():
    llms = both_llms()
    events = orchestrate(llms, message="Camden에서 치안 괜찮은 동네의 숙소 찾아줘")

    # SSE 순서 규칙: 위임 시작은 호출 순서대로 먼저, 에이전트마다 시작 → 도구(시작→끝) → 끝, 모든 위임이 끝난 뒤 답
    assert names(events)[:3] == ["session", "agent_start", "agent_start"]
    assert [d["agent"] for n, d in events if n == "agent_start"] == ["safety-agent", "accommodation-agent"]
    assert names(events)[-2:] == ["token", "done"]
    last_agent_end = max(i for i, (n, _) in enumerate(events) if n == "agent_end")
    assert last_agent_end < names(events).index("token")
    assert [n for n, _ in of_agent(events, "safety-agent")] == ["agent_start", "tool_start", "tool_end", "agent_end"]
    assert [n for n, _ in of_agent(events, "accommodation-agent")] == ["agent_start", "tool_start", "tool_end", "agent_end"]
    labels = {d["agent"]: d["label"] for n, d in events if n == "tool_start"}
    assert labels == {"safety-agent": "치안 기준으로 동네 찾는 중", "accommodation-agent": "숙소 찾는 중"}

    done = events[-1][1]
    # 합치기: 완료 순서와 관계없이 위임 호출 순서(치안 → 숙소)
    assert done["tool_calls"] == [
        {"name": "search_lsoas", "args": {"borough": ["Camden"], "maxSafetyLevel": 2}, "agent": "safety-agent"},
        {"name": "search_accommodations", "args": {"borough": "Camden", "maxPrice": 150}, "agent": "accommodation-agent"},
    ]
    assert done["lsoa_codes"] == ["E01004016", "E01004610", "E01000907"]
    assert done["boroughs"] == ["Southwark", "Wandsworth"]
    assert done["answer"] == "종합 답변"

    results = tool_messages(llms["orchestrator"].calls[1])
    assert list(results) == ["d1", "d2"]
    assert results["d2"]["lsoa_codes"] == ["E01000907"] and results["d2"]["answer"] == "E01000907의 숙소 1개"


class GatedChatModel(ScriptedChatModel):
    """첫 호출에서 다른 에이전트도 LLM을 부를 때까지 기다린다. 순서대로 실행되면 기다림이 끝나지 않아 실패한다."""

    gate: Any = None

    async def _agenerate(self, messages, stop=None, run_manager=None, **kwargs):  # noqa: ANN001
        if not self._calls:
            await asyncio.wait_for(self.gate.wait(), timeout=3)
        return self._generate(messages, stop, run_manager, **kwargs)


def test_two_specialists_run_in_parallel():
    gate = asyncio.Barrier(2)
    llms = both_llms()
    llms["safety-agent"] = GatedChatModel(gate=gate, responses=llms["safety-agent"].responses)
    llms["accommodation-agent"] = GatedChatModel(gate=gate, responses=llms["accommodation-agent"].responses)
    events = orchestrate(llms)
    ends = {d["agent"]: d for n, d in events if n == "agent_end"}
    assert ends["safety-agent"]["ok"] and ends["accommodation-agent"]["ok"], ends


# ---- 하위 에이전트 실패 ----------------------------------------------------------


def test_failed_specialist_does_not_stop_the_answer():
    llms = both_llms(accommodation=FailingChatModel())
    events = orchestrate(llms)

    assert names(events)[-1] == "done"
    ends = {d["agent"]: d for n, d in events if n == "agent_end"}
    assert ends["accommodation-agent"] == {"id": "d2", "agent": "accommodation-agent", "display_name": "숙소 에이전트",
                                           "ok": False, "error": "agent_error", "summary": "에이전트 실행 오류"}
    assert ends["safety-agent"]["ok"] is True
    done = events[-1][1]
    assert done["lsoa_codes"] == ["E01004016", "E01004610"]  # 치안 결과만
    assert [c["agent"] for c in done["tool_calls"]] == ["safety-agent"]
    results = tool_messages(llms["orchestrator"].calls[1])
    assert results["d1"]["ok"] is True
    assert results["d2"]["ok"] is False and results["d2"]["error"] == "agent_error"
    assert "upstream" not in results["d2"]["message"]  # 내부 예외 문장은 LLM·화면에 내보내지 않는다


def test_failed_specialist_keeps_tools_it_ran_but_not_its_highlights():
    accommodation = ScriptedChatModel(responses=[
        tool_call("search_accommodations", {"borough": "Camden"}, "a-t1"),
        # 두 번째 응답이 없어 예외 → 도구는 실행됐지만 에이전트는 실패
    ])
    events = orchestrate(both_llms(accommodation=accommodation))
    done = events[-1][1]
    assert [c["agent"] for c in done["tool_calls"]] == ["safety-agent", "accommodation-agent"]
    assert "E01000907" not in done["lsoa_codes"]


# ---- 위임 한도 -------------------------------------------------------------------


def limited_agents_dir(tmp_path, **limits):
    target = tmp_path / "agents"
    shutil.copytree(DEFAULT_AGENTS_DIR, target)
    yaml_path = target / "orchestrator" / "agent.yaml"
    text = yaml_path.read_text(encoding="utf-8")
    for key, value in limits.items():
        lines = [f"{key}: {value}" if line.startswith(f"{key}:") else line for line in text.splitlines()]
        text = "\n".join(lines) + "\n"
    yaml_path.write_text(text, encoding="utf-8")
    return target


def test_delegation_limit_rejects_extra_and_tool_budget_is_shared(tmp_path):
    agents_dir = limited_agents_dir(tmp_path, max_delegations=2, max_tool_calls=3)
    orchestrator = ScriptedChatModel(responses=[
        delegate(("safety-agent", "치안", "d1"), ("accommodation-agent", "숙소", "d2"), ("safety-agent", "또 치안", "d3")),
        AIMessage(content="한도 안에서 답합니다."),
    ])
    safety = ScriptedChatModel(responses=[
        AIMessage(content="", tool_calls=[
            {"name": "summarize_boroughs", "args": {"limit": 3}, "id": "s1", "type": "tool_call"},
            {"name": "search_lsoas", "args": {"limit": 2}, "id": "s2", "type": "tool_call"},
            {"name": "search_lsoas", "args": {"limit": 1}, "id": "s3", "type": "tool_call"},
        ]),
        AIMessage(content="치안 답"),
    ])
    accommodation = ScriptedChatModel(responses=[
        AIMessage(content="", tool_calls=[
            {"name": "search_accommodations", "args": {}, "id": "a1", "type": "tool_call"},
            {"name": "search_accommodations", "args": {"maxPrice": 100}, "id": "a2", "type": "tool_call"},
        ]),
        AIMessage(content="숙소 답"),
    ])
    events = orchestrate({"orchestrator": orchestrator, "safety-agent": safety, "accommodation-agent": accommodation},
                         agents_dir=agents_dir)

    # 세 번째 위임은 바로 거절(시작·끝 이벤트), 앞의 둘만 실행
    rejected = [(n, d) for n, d in events if d.get("id") == "d3"]
    assert rejected == [
        ("agent_start", {"id": "d3", "agent": "safety-agent", "display_name": "치안 에이전트", "task": "또 치안"}),
        ("agent_end", {"id": "d3", "agent": "safety-agent", "display_name": "치안 에이전트", "ok": False,
                       "error": "delegation_limit_reached", "summary": "위임 한도 초과"}),
    ]
    # 도구 예산 3을 앞쪽부터 나눔: 치안 2, 숙소 1 → 초과 호출은 tool_limit_reached
    errors = {d["id"]: d.get("error") for n, d in events if n == "tool_end"}
    assert errors == {"s1": None, "s2": None, "s3": "tool_limit_reached", "a1": None, "a2": "tool_limit_reached"}
    done = events[-1][1]
    assert len(done["tool_calls"]) == 3
    # 위임 2번을 다 써서 통합 단계는 위임 도구 없이 마무리 문구와 함께 불린다
    final_call = orchestrator.calls[1]
    assert isinstance(final_call[-1], SystemMessage) and final_call[-1].content == FINAL_NOTE
    assert tool_messages(final_call)["d3"]["error"] == "delegation_limit_reached"
    assert done["answer"] == "한도 안에서 답합니다."


def test_rounds_limit_and_follow_up_delegation_sees_previous_result():
    orchestrator = ScriptedChatModel(responses=[
        delegate(("safety-agent", "가장 안전한 자치구", "d1")),
        delegate(("accommodation-agent", "Richmond upon Thames의 숙소", "d2")),
        AIMessage(content="두 라운드 결과를 합친 답"),
    ])
    safety = ScriptedChatModel(responses=[AIMessage(content="Richmond upon Thames")])
    accommodation = ScriptedChatModel(responses=[AIMessage(content="숙소 없음")])
    events = orchestrate({"orchestrator": orchestrator, "safety-agent": safety, "accommodation-agent": accommodation})

    assert names(events) == ["session", "agent_start", "agent_end", "agent_start", "agent_end", "token", "done"]
    # 두 번째 위임 때 첫 결과를 읽을 수 있다
    assert tool_messages(orchestrator.calls[1])["d1"]["answer"] == "Richmond upon Thames"
    # max_rounds 2를 다 써서 세 번째 호출은 마무리 문구와 함께
    assert orchestrator.calls[2][-1].content == FINAL_NOTE
    assert FINAL_NOTE not in [m.content for m in orchestrator.calls[1]]


def test_unknown_or_empty_delegation_is_rejected_without_running():
    orchestrator = ScriptedChatModel(responses=[
        delegate(("geo-agent", "아무거나", "d1"), ("safety-agent", "  ", "d2")),
        AIMessage(content="맡길 수 없었습니다."),
    ])
    safety = ScriptedChatModel(responses=[])
    events = orchestrate({"orchestrator": orchestrator, "safety-agent": safety,
                          "accommodation-agent": ScriptedChatModel(responses=[])})
    ends = [d for n, d in events if n == "agent_end"]
    assert [(e["id"], e["error"]) for e in ends] == [("d1", "unknown_agent"), ("d2", "invalid_parameters")]
    assert ends[0]["display_name"] == "geo-agent"  # 위임 목록에 없는 에이전트(단일 geo-agent 포함)는 맡지 못한다
    assert safety.calls == []
    assert names(events)[-1] == "done"


def test_limits_reset_for_each_question_and_conversation_is_remembered():
    orchestrator = ScriptedChatModel(responses=[
        delegate(("safety-agent", "첫 질문 일", "d1")),
        delegate(("safety-agent", "첫 질문 일 2", "d2")),
        AIMessage(content="첫 답"),
        delegate(("safety-agent", "둘째 질문 일", "d3")),
        AIMessage(content="둘째 답"),
    ])
    safety = ScriptedChatModel(responses=[AIMessage(content="r1"), AIMessage(content="r2"), AIMessage(content="r3")])
    llms = {"orchestrator": orchestrator, "safety-agent": safety, "accommodation-agent": ScriptedChatModel(responses=[])}
    runtime, spatial = make_runtime(llms, handler=handler, default_agent="orchestrator")
    graph = runtime.graph(runtime.resolve(None))
    try:
        run(collect(chat_events(graph, "orchestrator", "same", "첫 질문")))
        second = run(collect(chat_events(graph, "orchestrator", "same", "이어서")))
    finally:
        run(spatial.aclose())
    # 첫 질문에서 라운드 2번을 다 썼어도 둘째 질문에서 다시 위임할 수 있다
    assert [d["id"] for n, d in second if n == "agent_start"] == ["d3"]
    assert second[-1][1]["answer"] == "둘째 답"
    # 둘째 질문의 오케스트레이터는 첫 질문·위임 결과·첫 답을 기억한다
    contents = [m.content for m in orchestrator.calls[3]]
    assert "첫 질문" in contents and "첫 답" in contents and "이어서" in contents
    # 응답의 tool_calls·강조는 질문마다 새로 (둘째 질문은 도구를 안 씀)
    assert second[-1][1]["tool_calls"] == []


# ---- 토큰 스트리밍·HTTP ------------------------------------------------------------


def test_only_the_orchestrator_final_answer_is_streamed_as_tokens():
    llms = {
        "orchestrator": StreamingScriptedChatModel(chunk_size=3, responses=[
            delegate(("safety-agent", "치안", "d1")),
            AIMessage(content="최종 통합 답변입니다."),
        ]),
        "safety-agent": StreamingScriptedChatModel(chunk_size=3, responses=[
            tool_call("summarize_boroughs", {"limit": 2}, "t1"),
            AIMessage(content="전문 에이전트의 중간 답"),
        ]),
        "accommodation-agent": ScriptedChatModel(responses=[]),
    }
    events = orchestrate(llms)
    tokens = [d["text"] for n, d in events if n == "token"]
    assert len(tokens) > 1
    assert "".join(tokens) == "최종 통합 답변입니다." == events[-1][1]["answer"]
    assert all(n != "token" for n in names(events)[: names(events).index("agent_end")])


def test_stream_endpoint_uses_orchestrator_as_default_agent():
    llms = both_llms()
    runtime, spatial = make_runtime(llms, handler=handler, default_agent="orchestrator")
    settings = Settings(_env_file=None, openai_api_key=None, spatial_api_base_url="http://spring.test")
    with TestClient(create_app(runtime=runtime, settings=settings)) as c:
        body = c.post("/chat/stream", json={"message": "Camden 숙소"}).text
    run(spatial.aclose())
    frames = [block.splitlines() for block in body.strip().split("\n\n")]
    assert frames[0][0] == "event: session" and '"agent": "orchestrator"' in frames[0][1]
    assert [f[0] for f in frames].count("event: agent_start") == 2
    assert frames[-1][0] == "event: done"
    done = json.loads(frames[-1][1][len("data: "):])
    assert {c["agent"] for c in done["tool_calls"]} == {"safety-agent", "accommodation-agent"}


def test_history_fills_empty_orchestrator_thread():
    from geoagent.schemas import HistoryMessage

    orchestrator = ScriptedChatModel(responses=[AIMessage(content="이어서 답")])
    history = [HistoryMessage(role="user", content="이전 질문"), HistoryMessage(role="assistant", content="이전 답")]
    orchestrate({"orchestrator": orchestrator, "safety-agent": ScriptedChatModel(responses=[]),
                 "accommodation-agent": ScriptedChatModel(responses=[])}, message="그 동네 숙소는?", history=history)
    assert [m.content for m in orchestrator.calls[0][1:]] == ["이전 질문", "이전 답", "그 동네 숙소는?"]


def test_single_geo_agent_is_unchanged_next_to_orchestrator():
    # 오케스트레이터가 기본이어도 agent=geo-agent는 2~5일 차와 같은 이벤트·응답(agent 필드 없음)
    geo = ScriptedChatModel(responses=[tool_call("search_lsoas", {"limit": 2}, "c1"), AIMessage(content="geo 답")])
    runtime, spatial = make_runtime({"geo-agent": geo}, handler=handler, default_agent="orchestrator")
    graph = runtime.graph(runtime.resolve("geo-agent"))
    try:
        events = run(collect(chat_events(graph, "geo-agent", "g", "공원 많은 동네")))
    finally:
        run(spatial.aclose())
    assert names(events) == ["session", "tool_start", "tool_end", "token", "done"]
    assert "agent" not in events[1][1] and "agent" not in events[2][1]
    assert events[-1][1]["tool_calls"] == [{"name": "search_lsoas", "args": {"limit": 2}}]
    assert geo.bound_tools == ["get_indicator_definitions", "search_lsoas", "get_lsoa_detail",
                               "summarize_boroughs", "search_accommodations"]
