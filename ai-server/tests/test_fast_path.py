"""9일 차: 빠른 경로(한 분야 질문은 오케스트레이터 LLM 없이 전문 에이전트가 바로 답함), reasoning_effort, 시간 로그."""

import logging
import shutil

import pytest
from langchain_core.messages import AIMessage, HumanMessage, SystemMessage

from geoagent.agent_spec import AgentSpecError, load_agent_dir
from geoagent.config import DEFAULT_AGENTS_DIR, Settings
from geoagent.orchestrator import DIRECT_NOTE, pick_fast_agent, recent_dialogue
from geoagent.streaming import chat_events
from tests.fakes import FailingChatModel, ScriptedChatModel, StreamingScriptedChatModel, make_runtime, run, tool_call
from tests.test_orchestrator import collect, delegate, handler, names

ROUTES = load_agent_dir(DEFAULT_AGENTS_DIR / "orchestrator").fast_routes


def ask(llms, *messages, session="f1", fast_path=True):
    """같은 대화에서 질문들을 차례로 보내고 질문마다 이벤트 목록을 돌려준다."""
    runtime, spatial = make_runtime(llms, handler=handler, default_agent="orchestrator", fast_path=fast_path)
    graph = runtime.graph(runtime.resolve(None))
    try:
        return [run(collect(chat_events(graph, "orchestrator", session, m))) for m in messages]
    finally:
        run(spatial.aclose())


@pytest.mark.parametrize(("question", "expected"), [
    ("안전한 자치구에서 공원 많은 동네 2곳 알려줘", "safety-agent"),
    ("그 두 곳 중에 인구밀도가 낮은 곳은 어디야?", "safety-agent"),
    ("Camden 숙소 중 저렴한 곳 3개 알려줘", "accommodation-agent"),
    ("Airbnb 1박 가격 비교", "accommodation-agent"),
    ("Camden에서 치안 괜찮은 동네의 숙소 찾아줘", None),  # 두 분야 → 오케스트레이터
    ("안녕하세요", None),  # 키워드 없음 → 오케스트레이터가 바로 답
])
def test_pick_fast_agent_uses_the_orchestrator_keywords(question, expected):
    assert pick_fast_agent(question, ROUTES) == expected


def test_fast_path_skips_the_orchestrator_llm_and_streams_the_specialist_answer():
    orchestrator = ScriptedChatModel(responses=[])  # 불리면 AssertionError
    safety = StreamingScriptedChatModel(chunk_size=3, responses=[
        tool_call("summarize_boroughs", {"sort": "crimeRate", "limit": 3}, "t1"),
        AIMessage(content="Richmond upon Thames가 가장 낮습니다."),
    ])
    [events] = ask({"orchestrator": orchestrator, "safety-agent": safety,
                    "accommodation-agent": ScriptedChatModel(responses=[])}, "가장 안전한 자치구 3곳은?")

    assert orchestrator.calls == []
    order = names(events)
    assert order[:4] == ["session", "agent_start", "tool_start", "tool_end"]
    assert order[-2:] == ["agent_end", "done"] and "token" in order
    assert "route" not in order  # 경로 표시는 로그에만
    start = events[1][1]
    assert start["agent"] == "safety-agent" and start["display_name"] == "치안 에이전트"
    assert start["task"] == "가장 안전한 자치구 3곳은?" and start["id"].startswith("fast-")
    assert events[2][1]["agent"] == "safety-agent"
    tokens = [d["text"] for n, d in events if n == "token"]
    assert len(tokens) > 1 and "".join(tokens) == "Richmond upon Thames가 가장 낮습니다."
    end = events[-2][1]
    assert end["ok"] is True and end["summary"] == "도구 1번 사용 · 지도 강조 3곳"
    done = events[-1][1]
    assert done["answer"] == "Richmond upon Thames가 가장 낮습니다."
    assert done["boroughs"] == ["Richmond upon Thames", "Kingston upon Thames", "Sutton"]
    assert done["tool_calls"] == [{"name": "summarize_boroughs", "args": {"sort": "crimeRate", "limit": 3},
                                   "agent": "safety-agent"}]
    # 전문 에이전트는 바로 답한다는 지시 + 질문을 받는다
    first = safety.calls[0]
    assert [type(m) for m in first] == [SystemMessage, SystemMessage, HumanMessage]
    assert first[1].content == DIRECT_NOTE


def test_fast_path_passes_recent_dialogue_and_is_remembered_by_the_orchestrator():
    orchestrator = ScriptedChatModel(responses=[AIMessage(content="안녕하세요!")])
    safety = ScriptedChatModel(responses=[AIMessage(content="Sutton과 Harrow입니다."), AIMessage(content="Harrow가 낮습니다.")])
    llms = {"orchestrator": orchestrator, "safety-agent": safety, "accommodation-agent": ScriptedChatModel(responses=[])}
    greeting, first, second = ask(llms, "안녕", "공원 많은 동네 2곳", "그 두 곳 중 인구밀도가 낮은 곳은?")

    assert greeting[-1][1]["answer"] == "안녕하세요!"  # 키워드 없음 → 오케스트레이터
    assert second[-1][1]["answer"] == "Harrow가 낮습니다."
    # 두 번째 빠른 질문: 앞의 질문·답(도구 호출 없는 것만)을 맥락으로 받는다
    contents = [m.content for m in safety.calls[1][2:]]
    assert contents == ["안녕", "안녕하세요!", "공원 많은 동네 2곳", "Sutton과 Harrow입니다.", "그 두 곳 중 인구밀도가 낮은 곳은?"]


def test_two_domain_question_still_goes_through_the_orchestrator():
    orchestrator = ScriptedChatModel(responses=[
        delegate(("safety-agent", "Camden 치안", "d1"), ("accommodation-agent", "Camden 숙소", "d2")),
        AIMessage(content="종합 답"),
    ])
    llms = {"orchestrator": orchestrator, "safety-agent": ScriptedChatModel(responses=[AIMessage(content="치안 결과")]),
            "accommodation-agent": ScriptedChatModel(responses=[AIMessage(content="숙소 결과")])}
    [events] = ask(llms, "Camden에서 치안 괜찮은 동네의 숙소 찾아줘")
    assert len(orchestrator.calls) == 2
    assert [d["id"] for n, d in events if n == "agent_start"] == ["d1", "d2"]
    assert events[-1][1]["answer"] == "종합 답"


def test_failed_fast_path_falls_back_to_the_orchestrator():
    orchestrator = ScriptedChatModel(responses=[AIMessage(content="지금은 확인하지 못했습니다.")])
    llms = {"orchestrator": orchestrator, "safety-agent": FailingChatModel(),
            "accommodation-agent": ScriptedChatModel(responses=[])}
    [events] = ask(llms, "치안 좋은 자치구")
    ends = [d for n, d in events if n == "agent_end"]
    assert ends[0]["ok"] is False and ends[0]["error"] == "agent_error"
    assert len(orchestrator.calls) == 1
    assert events[-1][1]["answer"] == "지금은 확인하지 못했습니다."


def test_fast_path_is_off_by_default_in_the_graph_factory():
    orchestrator = ScriptedChatModel(responses=[AIMessage(content="오케스트레이터 답")])
    llms = {"orchestrator": orchestrator, "safety-agent": ScriptedChatModel(responses=[]),
            "accommodation-agent": ScriptedChatModel(responses=[])}
    [events] = ask(llms, "치안 좋은 자치구", fast_path=False)
    assert events[-1][1]["answer"] == "오케스트레이터 답"
    assert Settings(_env_file=None).geoagent_fast_path is True  # 실제 서버 기본값은 켬


def test_recent_dialogue_keeps_only_questions_and_final_answers():
    messages = [HumanMessage(content="q1"), AIMessage(content="", tool_calls=[
        {"name": "delegate_task", "args": {}, "id": "d1", "type": "tool_call"}]), AIMessage(content="a1"),
        HumanMessage(content="q2"), AIMessage(content="a2")]
    assert [m.content for m in recent_dialogue(messages)] == ["q1", "a1", "q2", "a2"]
    assert [m.content for m in recent_dialogue(messages, limit=2)] == ["q2", "a2"]


def test_fast_routes_and_reasoning_effort_are_validated(tmp_path):
    spec = load_agent_dir(DEFAULT_AGENTS_DIR / "orchestrator")
    assert set(spec.fast_routes) == {"safety-agent", "accommodation-agent"}
    assert spec.reasoning_effort == "low"

    def broken(name, extra):
        target = tmp_path / name
        shutil.copytree(DEFAULT_AGENTS_DIR / name, target, dirs_exist_ok=True)
        (target / "agent.yaml").write_text((target / "agent.yaml").read_text(encoding="utf-8") + extra, encoding="utf-8")
        return target

    with pytest.raises(AgentSpecError, match="delegates에 없습니다"):
        load_agent_dir(broken("orchestrator", "\n  geo-agent: [동네]\n"))
    with pytest.raises(AgentSpecError, match="오케스트레이터"):
        load_agent_dir(broken("safety-agent", "\nfast_routes:\n  x: [y]\n"))
    with pytest.raises(AgentSpecError, match="reasoning_effort"):
        load_agent_dir(broken("geo-agent", "\nreasoning_effort: turbo\n"))


def test_timing_lines_are_logged_without_question_text(caplog):
    timing_logger = logging.getLogger("geoagent.timing")
    timing_logger.propagate = True  # api.enable_timing_log가 끈 경우에도 caplog로 받는다
    safety = ScriptedChatModel(responses=[tool_call("summarize_boroughs", {"limit": 2}, "t1"), AIMessage(content="답")])
    with caplog.at_level(logging.INFO, logger="geoagent.timing"):
        ask({"orchestrator": ScriptedChatModel(responses=[]), "safety-agent": safety,
             "accommodation-agent": ScriptedChatModel(responses=[])}, "비밀스러운 치안 질문")
    lines = [r.getMessage() for r in caplog.records if r.name == "geoagent.timing"]
    assert any(line.startswith("timing llm agent=safety-agent phase=step") for line in lines)
    assert any(line.startswith("timing tool agent=safety-agent name=summarize_boroughs") for line in lines)
    assert any(line.startswith("timing specialist agent=safety-agent") for line in lines)
    assert any(line.startswith("timing stream agent=orchestrator route=fast first_token=") for line in lines)
    assert not any("비밀스러운" in line for line in lines)
