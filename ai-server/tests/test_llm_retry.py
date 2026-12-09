"""QA 2차 결함 N-1: LLM 호출의 일시적 오류(타임아웃·연결·5xx·rate limit)는 잠깐 쉬고 한 번만 다시 시도한다.

가짜 LLM이 정해 둔 시도에서만 예외를 던진다(`tests.fakes.FlakyChatModel`). OpenAI·네트워크는 쓰지 않는다.
"""

import logging

import httpx
import pytest
from langchain_core.exceptions import (
    ContextOverflowError,
    ModelAPIError,
    ModelAuthenticationError,
    ModelConnectionError,
    ModelInvalidRequestError,
    ModelNotFoundError,
    ModelPermissionDeniedError,
    ModelRateLimitError,
    ModelTimeoutError,
)
from langchain_core.messages import AIMessage

from geoagent import llm_retry
from geoagent.llm_retry import is_transient
from geoagent.streaming import chat_events
from tests.fakes import (
    FlakyChatModel,
    FlakyStreamingChatModel,
    ScriptedChatModel,
    make_runtime,
    run,
    tool_call,
)
from tests.test_orchestrator import collect, delegate, handler, names
from tests.test_usage import used

QUESTION = "가장 안전한 자치구 3곳은 어디야?"  # 운영에서 실패한 질문 (치안 에이전트 빠른 경로)
ANSWER = "Richmond upon Thames, Kingston upon Thames, Sutton 순입니다."


@pytest.fixture(autouse=True)
def sleeps(monkeypatch):
    """재시도 전 대기를 실제로 기다리지 않고 기록만 한다."""
    waited: list[float] = []

    async def fake_sleep(seconds: float) -> None:
        waited.append(seconds)

    monkeypatch.setattr(llm_retry.asyncio, "sleep", fake_sleep)
    return waited


def ask(llms, message=QUESTION, agent="orchestrator", fast_path=True):
    runtime, spatial = make_runtime(llms, handler=handler, default_agent=agent, fast_path=fast_path)
    try:
        graph = runtime.graph(runtime.resolve(agent))
        return run(collect(chat_events(graph, agent, "n1", message, model="gpt-5-mini")))
    finally:
        run(spatial.aclose())


def safety_script():
    return [tool_call("summarize_boroughs", {"sort": "crimeRate", "limit": 3}, "t1"), AIMessage(content=ANSWER)]


def team(safety, orchestrator=None, accommodation=None):
    return {
        "orchestrator": orchestrator or ScriptedChatModel(responses=[]),  # 불리면 AssertionError
        "safety-agent": safety,
        "accommodation-agent": accommodation or ScriptedChatModel(responses=[]),
    }


# ---- 어떤 오류를 다시 시도하는가 --------------------------------------------------------


class QuotaError(ModelRateLimitError):
    code = "insufficient_quota"


@pytest.mark.parametrize("error", [
    ModelAPIError("503"), ModelRateLimitError("429"), ModelConnectionError("reset"), ModelTimeoutError("timeout"),
    TimeoutError("timed out"), ConnectionResetError("reset"), httpx.ConnectError("refused"), httpx.ReadTimeout("slow"),
])
def test_transient_errors_are_retryable(error):
    assert is_transient(error) is True


@pytest.mark.parametrize("error", [
    ModelAuthenticationError("401"), ModelPermissionDeniedError("403"), ModelInvalidRequestError("400"),
    ModelNotFoundError("404"), ContextOverflowError("too long"), QuotaError("no credit"),
    RuntimeError("bug"), ValueError("bad"), AssertionError("test"), KeyError("x"),
])
def test_permanent_errors_are_not_retryable(error):
    assert is_transient(error) is False


def test_real_openai_error_classes_are_classified():
    """운영에서 본 `OpenAIAPIError`를 포함해, langchain-openai가 던지는 실제 클래스가 같은 규칙으로 나뉜다."""
    from langchain_openai.chat_models import base as openai_models

    def instance(name):  # 생성자가 HTTP 응답 객체를 요구하므로 클래스만 빌린다
        cls = getattr(openai_models, name)
        return cls.__new__(cls)

    for name in ("OpenAIAPIError", "OpenAIRateLimitError", "OpenAIConnectionError", "OpenAITimeoutError",
                 "OpenAIStreamServerError"):
        assert is_transient(instance(name)) is True, name
    for name in ("OpenAIAuthenticationError", "OpenAIPermissionDeniedError", "OpenAIInvalidRequestError",
                 "OpenAIModelNotFoundError", "OpenAIContextOverflowError"):
        assert is_transient(instance(name)) is False, name


# ---- 첫 시도만 실패 → 한 번 다시 불러 정상 답 ---------------------------------------------


@pytest.mark.parametrize("error", [
    ModelAPIError("server had an error"), ModelTimeoutError("timeout"), ModelConnectionError("reset"),
    ModelRateLimitError("429"), httpx.ConnectError("refused"),
])
def test_fast_path_specialist_recovers_from_one_transient_error(error, sleeps, caplog):
    safety = FlakyChatModel(errors=[error], responses=safety_script())
    with caplog.at_level(logging.WARNING, logger="geoagent.llm_retry"):
        events = ask(team(safety))

    assert safety.attempts == 3 and len(safety.calls) == 2  # 실패 1 + 도구 고르기 + 답
    assert sleeps == [llm_retry.RETRY_DELAY_SECONDS]
    assert "error" not in names(events)
    ends = [d for n, d in events if n == "agent_end"]
    assert len(ends) == 1 and ends[0]["ok"] is True  # 실패한 시도는 화면에 보이지 않는다
    assert names(events).count("agent_start") == 1 and names(events).count("tool_start") == 1
    assert events[-1][0] == "done" and events[-1][1]["answer"] == ANSWER
    assert events[-1][1]["boroughs"] == ["Richmond upon Thames", "Kingston upon Thames", "Sutton"]
    # 원인이 로그에 남는다(운영에서는 원인 로그를 보지 못했다)
    retries = [r.getMessage() for r in caplog.records if r.name == "geoagent.llm_retry"]
    assert len(retries) == 1 and "agent=safety-agent" in retries[0] and type(error).__name__ in retries[0]


def test_transient_error_in_the_second_llm_call_is_retried_too():
    safety = FlakyChatModel(errors=[None, ModelAPIError("503")], responses=safety_script())
    events = ask(team(safety))
    assert safety.attempts == 3 and events[-1][1]["answer"] == ANSWER
    assert names(events).count("tool_start") == 1  # 도구는 다시 부르지 않는다


def test_delegated_specialist_and_orchestrator_calls_are_retried(sleeps):
    orchestrator = FlakyChatModel(
        errors=[ModelAPIError("503")],
        responses=[delegate(("safety-agent", "안전한 자치구 3곳", "d1")), AIMessage(content="종합 답입니다.")],
    )
    safety = FlakyChatModel(errors=[ModelTimeoutError("timeout")], responses=safety_script())
    events = ask(team(safety, orchestrator), fast_path=False)

    assert orchestrator.attempts == 3 and safety.attempts == 3
    assert sleeps == [llm_retry.RETRY_DELAY_SECONDS] * 2
    assert [d["ok"] for n, d in events if n == "agent_end"] == [True]
    assert events[-1][1]["answer"] == "종합 답입니다."


def test_single_agent_recovers():
    llm = FlakyChatModel(errors=[ModelAPIError("503")], responses=[AIMessage(content="안녕하세요.")])
    events = ask(llm, "안녕", agent="geo-agent")
    assert llm.attempts == 2 and events[-1][0] == "done" and events[-1][1]["answer"] == "안녕하세요."


# ---- 다시 시도해도 실패 / 다시 시도하지 않는 경우 → 전과 같은 오류 ------------------------------


def test_two_transient_errors_fail_as_before(sleeps):
    """두 번째 시도도 실패하면 전과 같다: 빠른 경로는 `agent_error` 뒤 오케스트레이터로 넘어간다. 세 번째 시도는 없다."""
    safety = FlakyChatModel(errors=[ModelAPIError("503"), ModelAPIError("503")], responses=safety_script())
    orchestrator = ScriptedChatModel(responses=[AIMessage(content="지금은 확인하지 못했습니다.")])
    events = ask(team(safety, orchestrator))

    assert safety.attempts == 2 and safety.calls == []
    assert sleeps == [llm_retry.RETRY_DELAY_SECONDS]
    ends = [d for n, d in events if n == "agent_end"]
    assert ends == [{**ends[0], "ok": False, "error": "agent_error", "summary": "에이전트 실행 오류"}]
    assert events[-1][1]["answer"] == "지금은 확인하지 못했습니다."


def test_two_transient_errors_end_the_stream_with_the_error_name():
    class OpenAIAPIError(ModelAPIError):  # 화면 문구에는 클래스 이름이 들어간다
        pass

    llm = FlakyChatModel(errors=[OpenAIAPIError("503"), OpenAIAPIError("503")], responses=[AIMessage(content="답")])
    events = ask(llm, "안녕", agent="geo-agent")
    assert llm.attempts == 2
    assert events[-1] == ("error", {"message": "답변을 만드는 중 오류가 발생했습니다 (OpenAIAPIError). 잠시 후 다시 시도해 주세요."})


@pytest.mark.parametrize("error", [
    ModelAuthenticationError("401"), ModelInvalidRequestError("400"), ModelPermissionDeniedError("403"),
    QuotaError("no credit"), RuntimeError("bug"),
])
def test_permanent_errors_are_not_retried(error, sleeps):
    llm = FlakyChatModel(errors=[error], responses=[AIMessage(content="답")])
    events = ask(llm, "안녕", agent="geo-agent")
    assert llm.attempts == 1 and sleeps == []
    assert events[-1][0] == "error" and type(error).__name__ in events[-1][1]["message"]


def test_slow_first_attempt_is_not_retried(monkeypatch, sleeps):
    """첫 시도가 한도(30초)보다 오래 걸려 실패했으면 다시 부르지 않는다(사용자가 이미 오래 기다렸다)."""
    monkeypatch.setattr(llm_retry, "MAX_FIRST_ATTEMPT_SECONDS", -1.0)
    llm = FlakyChatModel(errors=[ModelTimeoutError("timeout")], responses=[AIMessage(content="답")])
    events = ask(llm, "안녕", agent="geo-agent")
    assert llm.attempts == 1 and sleeps == [] and events[-1][0] == "error"


# ---- 스트리밍 --------------------------------------------------------------------------


def test_streaming_failure_before_any_text_is_retried_and_text_appears_once():
    safety = FlakyStreamingChatModel(errors=[ModelAPIError("stream error")], responses=safety_script(), chunk_size=5)
    events = ask(team(safety))
    assert safety.attempts == 3
    assert "".join(d["text"] for n, d in events if n == "token") == ANSWER
    assert events[-1][1]["answer"] == ANSWER


def test_streaming_failure_after_text_was_sent_is_not_retried(sleeps):
    """답 글자가 이미 화면에 나갔으면 다시 부르지 않는다(같은 답이 두 번 보이지 않게). 전과 같이 안내 문구로 끝난다."""
    safety = FlakyStreamingChatModel(
        errors=[None, ModelAPIError("stream error")], partial=["Richmond ", "upon "], responses=safety_script(),
    )
    events = ask(team(safety))
    assert safety.attempts == 2 and sleeps == []
    text = "".join(d["text"] for n, d in events if n == "token")
    assert text == "Richmond upon \n\n답을 끝까지 만들지 못했습니다. 잠시 후 다시 질문해 주세요."
    assert text.count("Richmond") == 1


# ---- 사용량 ----------------------------------------------------------------------------


def test_retried_call_is_counted_once_in_usage():
    """실패한 시도는 usage를 내지 않으므로 llm_calls·토큰은 성공한 호출만 센다(두 번 세지 않는다)."""
    plain = ScriptedChatModel(responses=[
        used(tool_call("summarize_boroughs", {"sort": "crimeRate", "limit": 3}, "t1"), 900, 30, reasoning=10),
        used(AIMessage(content=ANSWER), 1100, 60, reasoning=20),
    ])
    flaky = FlakyChatModel(errors=[ModelAPIError("503"), None, ModelTimeoutError("timeout")], responses=[
        used(tool_call("summarize_boroughs", {"sort": "crimeRate", "limit": 3}, "t1"), 900, 30, reasoning=10),
        used(AIMessage(content=ANSWER), 1100, 60, reasoning=20),
    ])
    expected = ask(team(plain))[-1][1]["usage"]
    usage = ask(team(flaky))[-1][1]["usage"]

    assert flaky.attempts == 4  # 실패 2 + 성공 2
    assert usage == expected == {
        "model": "gpt-5-mini", "input_tokens": 2000, "output_tokens": 90, "reasoning_tokens": 30,
        "cached_input_tokens": 0, "total_tokens": 2090, "llm_calls": 2,
    }


def test_streaming_retry_is_counted_once_in_usage():
    safety = FlakyStreamingChatModel(errors=[ModelAPIError("stream error")], responses=[
        used(tool_call("summarize_boroughs", {"sort": "crimeRate", "limit": 3}, "t1"), 900, 30),
        used(AIMessage(content=ANSWER), 1100, 60),
    ])
    usage = ask(team(safety))[-1][1]["usage"]
    assert (usage["llm_calls"], usage["input_tokens"], usage["output_tokens"]) == (2, 2000, 90)
