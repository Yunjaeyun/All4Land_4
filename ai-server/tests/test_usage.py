"""10일 차: done 이벤트의 usage = 답변 한 번에 쓴 모든 LLM 호출의 토큰 합계."""

from langchain_core.messages import AIMessage
from langchain_core.outputs import ChatGeneration, LLMResult

from geoagent.streaming import chat_events
from geoagent.usage import UsageCollector, with_collector
from tests.fakes import ScriptedChatModel, StreamingScriptedChatModel, make_runtime, run, tool_call
from tests.test_orchestrator import collect, delegate, handler


def used(message: AIMessage, input_tokens: int, output_tokens: int, reasoning: int = 0, model: str = "gpt-5-mini"):
    """가짜 응답에 OpenAI처럼 usage_metadata·모델 이름을 붙인다."""
    message.usage_metadata = {
        "input_tokens": input_tokens,
        "output_tokens": output_tokens,
        "total_tokens": input_tokens + output_tokens,
        "output_token_details": {"reasoning": reasoning},
        "input_token_details": {"cache_read": 0},
    }
    message.response_metadata = {"model_name": model}
    return message


def events_for(llms, agent, message="질문"):
    runtime, spatial = make_runtime(llms, handler=handler, default_agent=agent)
    try:
        graph = runtime.graph(runtime.resolve(agent))
        return run(collect(chat_events(graph, agent, "u1", message, model="gpt-5-mini")))
    finally:
        run(spatial.aclose())


def test_single_agent_sums_every_llm_call():
    llm = ScriptedChatModel(responses=[
        used(tool_call("search_lsoas", {"limit": 2}, "c1"), 1000, 50, reasoning=30),
        used(AIMessage(content="공원이 많은 곳입니다."), 1400, 120, reasoning=60),
    ])
    done = events_for(llm, "geo-agent")[-1]
    assert done[0] == "done"
    assert done[1]["usage"] == {
        "model": "gpt-5-mini", "input_tokens": 2400, "output_tokens": 170, "reasoning_tokens": 90,
        "cached_input_tokens": 0, "total_tokens": 2570, "llm_calls": 2,
    }


def test_orchestrator_includes_specialist_calls():
    orchestrator = ScriptedChatModel(responses=[
        used(delegate(("safety-agent", "안전한 자치구", "d1")), 800, 40),
        used(AIMessage(content="Richmond가 가장 안전합니다."), 1200, 200),
    ])
    safety = ScriptedChatModel(responses=[
        used(tool_call("summarize_boroughs", {"sort": "crimeRate"}, "t1"), 900, 30),
        used(AIMessage(content="Richmond, Kingston 순"), 1100, 60),
    ])
    llms = {"orchestrator": orchestrator, "safety-agent": safety, "accommodation-agent": ScriptedChatModel(responses=[])}
    usage = events_for(llms, "orchestrator", "가장 안전한 자치구")[-1][1]["usage"]
    # 오케스트레이터 2번 + 치안 에이전트 2번 (하위 그래프 호출도 빠지지 않는다)
    assert usage["llm_calls"] == 4
    assert (usage["input_tokens"], usage["output_tokens"], usage["total_tokens"]) == (4000, 330, 4330)


def test_streaming_model_usage_is_counted_once():
    llm = StreamingScriptedChatModel(responses=[used(AIMessage(content="스트리밍 답변입니다."), 500, 80)])
    usage = events_for(llm, "geo-agent")[-1][1]["usage"]
    assert usage["llm_calls"] == 1 and usage["input_tokens"] == 500 and usage["output_tokens"] == 80


def test_no_usage_metadata_means_no_usage_key():
    llm = ScriptedChatModel(responses=[AIMessage(content="답")])
    assert "usage" not in events_for(llm, "geo-agent")[-1][1]


def test_collector_falls_back_to_default_model_and_keeps_existing_callbacks():
    collector = UsageCollector()
    message = AIMessage(content="x", usage_metadata={"input_tokens": 3, "output_tokens": 4, "total_tokens": 7})
    collector.on_llm_end(LLMResult(generations=[[ChatGeneration(message=message)]]))
    assert collector.summary("gpt-5-mini")["model"] == "gpt-5-mini"
    assert UsageCollector().summary() is None
    config = with_collector({"callbacks": ["existing"], "recursion_limit": 5}, collector)
    assert config["callbacks"] == ["existing", collector] and config["recursion_limit"] == 5
