"""LangGraph 루프: 가짜 LLM으로 도구 호출 → 결과 → 답변, lsoa_codes 수집, 도구 호출 한도, 대화 이어가기."""

import httpx
import pytest
from langchain_core.messages import AIMessage, HumanMessage, SystemMessage, ToolMessage
from langgraph.checkpoint.memory import InMemorySaver

from geoagent.agent_spec import AgentSpec, load_agent_dir
from geoagent.config import DEFAULT_AGENTS_DIR
from geoagent.graph import build_graph, new_turn_input
from geoagent.spatial_client import SpatialApiClient
from geoagent.tools import build_tools
from tests.fakes import ScriptedChatModel, parse, run, spring_handler, tool_call


@pytest.fixture
def tools():
    client = SpatialApiClient("http://spring.test", transport=httpx.MockTransport(spring_handler))
    yield build_tools(client)
    run(client.aclose())


@pytest.fixture
def spec(tools):
    return load_agent_dir(DEFAULT_AGENTS_DIR / "geo-agent", available_tools=[t.name for t in tools])


def config(thread="t1"):
    return {"configurable": {"thread_id": thread}}


def test_one_round_tool_call_then_answer(tools, spec):
    llm = ScriptedChatModel(responses=[
        tool_call("search_lsoas", {"maxSafetyLevel": 2, "sort": "greenspacePercent", "limit": 2}, "call_1"),
        AIMessage(content="Southwark 029B(E01004016)를 추천합니다. 치안은 기록된 사건 기준입니다."),
    ])
    graph = build_graph(llm, tools, spec, checkpointer=InMemorySaver())

    result = run(graph.ainvoke(new_turn_input("안전하고 공원 많은 동네 알려줘"), config()))

    assert llm.bound_tools == spec.tools
    assert result["messages"][-1].content.startswith("Southwark 029B")
    assert result["tool_calls"] == [
        {"name": "search_lsoas", "args": {"maxSafetyLevel": 2, "sort": "greenspacePercent", "limit": 2}}
    ]
    assert result["lsoa_codes"] == ["E01004016", "E01004610"]
    assert result["boroughs"] == ["Southwark", "Wandsworth"]
    assert result["tool_call_count"] == 1

    # 두 번째 LLM 호출에는 시스템 프롬프트, 질문, 도구 호출, 도구 결과가 순서대로 들어간다.
    second = llm.calls[1]
    assert isinstance(second[0], SystemMessage) and "GeoAgent" in second[0].content
    assert isinstance(second[1], HumanMessage)
    tool_msg = second[3]
    assert isinstance(tool_msg, ToolMessage) and tool_msg.tool_call_id == "call_1"
    assert parse(tool_msg.content)["data"]["total"] == 27


def test_tool_error_goes_back_to_llm(tools, spec):
    # map-only 404 → 도구 결과로 돌아가고, LLM이 그걸 보고 답한다. 강조 목록은 비어 있다.
    llm = ScriptedChatModel(responses=[
        tool_call("get_lsoa_detail", {"lsoaCode": "E01000001"}, "c1"),
        AIMessage(content="지금은 공간 데이터 서버가 비활성이라 조회할 수 없습니다."),
    ])
    graph = build_graph(llm, tools, spec)
    result = run(graph.ainvoke(new_turn_input("E01000001 어때?")))

    tool_msg = llm.calls[1][-1]
    assert parse(tool_msg.content)["error"] == "spatial_api_disabled"
    assert result["lsoa_codes"] == []


def test_invalid_args_become_tool_result(tools, spec):
    llm = ScriptedChatModel(responses=[
        tool_call("search_lsoas", {"limit": 500}, "c1"),
        AIMessage(content="ok"),
    ])
    graph = build_graph(llm, tools, spec)
    run(graph.ainvoke(new_turn_input("q")))
    result = parse(llm.calls[1][-1].content)
    assert result["error"] == "invalid_parameters"
    assert "limit" in result["message"]


def test_tool_call_limit_forces_final_answer(tools):
    spec = AgentSpec(name="geo-agent", display_name="GeoAgent", role="r", system_prompt="p", tools=[t.name for t in tools], max_tool_calls=2)
    llm = ScriptedChatModel(responses=[
        AIMessage(content="", tool_calls=[
            {"name": "search_lsoas", "args": {}, "id": "a", "type": "tool_call"},
            {"name": "search_lsoas", "args": {"limit": 1}, "id": "b", "type": "tool_call"},
            {"name": "search_lsoas", "args": {"limit": 2}, "id": "c", "type": "tool_call"},  # 한도 초과
        ]),
        AIMessage(content="한도 안에서 확인한 결과입니다."),
    ])
    graph = build_graph(llm, tools, spec)
    result = run(graph.ainvoke(new_turn_input("q")))

    assert len(result["tool_calls"]) == 2
    last_tool = llm.calls[1][-2]  # 마지막은 한도 안내 SystemMessage
    assert isinstance(last_tool, ToolMessage) and parse(last_tool.content)["error"] == "tool_limit_reached"
    assert isinstance(llm.calls[1][-1], SystemMessage) and "한도" in llm.calls[1][-1].content
    assert result["messages"][-1].content == "한도 안에서 확인한 결과입니다."


def test_unknown_tool_name(tools, spec):
    llm = ScriptedChatModel(responses=[tool_call("drop_tables", {}, "x"), AIMessage(content="ok")])
    graph = build_graph(llm, tools, spec)
    result = run(graph.ainvoke(new_turn_input("q")))
    assert parse(llm.calls[1][-1].content)["error"] == "unknown_tool"
    assert result["tool_calls"] == []


def test_session_memory_and_per_turn_reset(tools, spec):
    llm = ScriptedChatModel(responses=[
        tool_call("search_lsoas", {}, "c1"),
        AIMessage(content="첫 답"),
        AIMessage(content="두 번째 답"),
    ])
    graph = build_graph(llm, tools, spec, checkpointer=InMemorySaver())

    run(graph.ainvoke(new_turn_input("첫 질문"), config("s")))
    second = run(graph.ainvoke(new_turn_input("이어서 질문"), config("s")))

    # 두 번째 턴의 LLM 입력에 첫 턴 대화가 들어 있다.
    contents = [m.content for m in llm.calls[2] if isinstance(m, (HumanMessage, AIMessage))]
    assert "첫 질문" in contents and "첫 답" in contents and contents[-1] == "이어서 질문"
    # 턴 단위 필드는 초기화된다.
    assert second["tool_calls"] == [] and second["lsoa_codes"] == []


def test_tool_exception_becomes_tool_error(spec):
    # 도구 코드 자체가 예외를 던져도 그래프는 멈추지 않고 tool_error 결과를 LLM에 돌려준다.
    from langchain_core.tools import StructuredTool

    async def broken() -> str:
        raise RuntimeError("bug")

    tool = StructuredTool.from_function(coroutine=broken, name="search_lsoas", description="broken search tool for tests")
    llm = ScriptedChatModel(responses=[tool_call("search_lsoas", {}, "c1"), AIMessage(content="ok")])
    graph = build_graph(llm, [tool], spec)
    result = run(graph.ainvoke(new_turn_input("q")))
    tool_result = parse(llm.calls[1][-1].content)
    assert tool_result["error"] == "tool_error" and "RuntimeError" in tool_result["message"]
    assert result["messages"][-1].content == "ok"
