"""2026-12-14: OpenAI Responses API(`/v1/responses`) + gpt-5.4-mini 대응.

gpt-5-mini가 폐기되고, gpt-5.4 계열은 `/v1/chat/completions`에서 함수 도구 + reasoning_effort를 함께 받지 않아(400)
ChatOpenAI를 Responses API로 바꿨다. 여기서는 **실제 ChatOpenAI**(langchain-openai)를 쓰되 HTTP만 가짜 transport로 바꿔
OpenAI가 보내는 것과 같은 모양의 SSE 스트림(`response.output_text.delta` 등)을 돌려준다. 네트워크·API 키는 쓰지 않는다.

확인하는 것:
- 요청: `/v1/responses`로 가고, 추론 강도는 `reasoning={"effort": "low"}`(Chat Completions의 reasoning_effort가 아님),
  도구는 Responses 형식(`{"type": "function", "name": ...}`), 도구 결과는 `function_call_output`.
- 스트리밍 토큰: content가 블록 리스트여도 답 텍스트만 나오고, 추론 블록·도구 호출 전 안내(phase="commentary")는 빠진다.
- 최종 답(`done.answer`)과 사용량(`done.usage`: 추론·캐시 토큰 포함, 모든 LLM 호출 합계).
"""

from __future__ import annotations

import json
from typing import Any

import pytest
from langchain_core.messages import AIMessage, AIMessageChunk

from geoagent.agent_spec import AgentSpec
from geoagent.config import Settings
from geoagent.runtime import chat_model_options
from geoagent.schemas import AnswerTokenFilter, message_text
from geoagent.streaming import chat_events
from geoagent.timing import usage_of
from geoagent.usage import UsageCollector, token_detail
from tests.fakes import make_runtime, run
from tests.test_orchestrator import collect, handler

# openai SDK(3.x)는 httpx가 아니라 httpx2로 통신한다(respx가 가로채지 못함). SDK가 쓰는 모듈을 그대로 가져와 MockTransport를 꽂는다.
httpx2 = pytest.importorskip("httpx2")

BASE_URL = "https://api.openai.test/v1"  # 실제 OpenAI 주소가 아니다. MockTransport가 받는다
MODEL_SNAPSHOT = "gpt-5.4-mini-2026-03-17"
COMMENTARY = "자치구 치안 자료를 찾아볼게요."
ANSWER = "가장 안전한 자치구는 Richmond upon Thames입니다."


# ---- OpenAI Responses API SSE 흉내 ------------------------------------------------------------


def _reasoning(index: int, rid: str) -> tuple[list[dict[str, Any]], dict[str, Any]]:
    item = {"id": rid, "type": "reasoning", "summary": []}
    return [
        {"type": "response.output_item.added", "output_index": index, "item": item},
        {"type": "response.output_item.done", "output_index": index, "item": item},
    ], item


def _message(index: int, mid: str, text: str, phase: str, size: int = 5) -> tuple[list[dict[str, Any]], dict[str, Any]]:
    done_item = {
        "id": mid, "type": "message", "role": "assistant", "status": "completed", "phase": phase,
        "content": [{"type": "output_text", "text": text, "annotations": [], "logprobs": []}],
    }
    events: list[dict[str, Any]] = [
        {"type": "response.output_item.added", "output_index": index,
         "item": {**done_item, "status": "in_progress", "content": []}},
        {"type": "response.content_part.added", "item_id": mid, "output_index": index, "content_index": 0,
         "part": {"type": "output_text", "text": "", "annotations": []}},
    ]
    for i in range(0, len(text), size):
        events.append({"type": "response.output_text.delta", "item_id": mid, "output_index": index,
                       "content_index": 0, "delta": text[i:i + size], "logprobs": []})
    events += [
        {"type": "response.output_text.done", "item_id": mid, "output_index": index, "content_index": 0,
         "text": text, "logprobs": []},
        {"type": "response.content_part.done", "item_id": mid, "output_index": index, "content_index": 0,
         "part": done_item["content"][0]},
        {"type": "response.output_item.done", "output_index": index, "item": done_item},
    ]
    return events, done_item


def _function_call(index: int, fid: str, call_id: str, name: str, args: dict[str, Any]):
    arguments = json.dumps(args)
    done_item = {"id": fid, "type": "function_call", "call_id": call_id, "name": name, "arguments": arguments,
                 "status": "completed"}
    return [
        {"type": "response.output_item.added", "output_index": index,
         "item": {**done_item, "arguments": "", "status": "in_progress"}},
        {"type": "response.function_call_arguments.delta", "item_id": fid, "output_index": index, "delta": arguments},
        {"type": "response.function_call_arguments.done", "item_id": fid, "output_index": index, "arguments": arguments},
        {"type": "response.output_item.done", "output_index": index, "item": done_item},
    ], done_item


def _response(rid: str, status: str, output: list[dict[str, Any]], usage: dict[str, Any] | None) -> dict[str, Any]:
    return {
        "id": rid, "object": "response", "created_at": 1765670400, "model": MODEL_SNAPSHOT, "status": status,
        "output": output, "parallel_tool_calls": True, "tool_choice": "auto", "tools": [], "usage": usage,
        "error": None, "incomplete_details": None, "metadata": {},
    }


def sse_body(rid: str, parts: list[tuple[list[dict[str, Any]], dict[str, Any]]], usage: dict[str, Any]) -> bytes:
    events = [{"type": "response.created", "response": _response(rid, "in_progress", [], None)}]
    for part_events, _ in parts:
        events += part_events
    events.append({"type": "response.completed", "response": _response(rid, "completed", [i for _, i in parts], usage)})
    lines = []
    for seq, event in enumerate(events):
        event = {**event, "sequence_number": seq}
        lines.append(f"event: {event['type']}\ndata: {json.dumps(event, ensure_ascii=False)}\n\n")
    return "".join(lines).encode("utf-8")


def usage_body(input_tokens: int, output_tokens: int, reasoning: int, cached: int) -> dict[str, Any]:
    return {
        "input_tokens": input_tokens, "input_tokens_details": {"cached_tokens": cached},
        "output_tokens": output_tokens, "output_tokens_details": {"reasoning_tokens": reasoning},
        "total_tokens": input_tokens + output_tokens,
    }


def tool_then_answer_script() -> list[bytes]:
    """1번째 호출: 추론 → 안내(commentary) → summarize_boroughs 호출. 2번째 호출: 추론 → 최종 답."""
    return [
        sse_body("resp_1", [
            _reasoning(0, "rs_1"),
            _message(1, "msg_1", COMMENTARY, "commentary"),
            _function_call(2, "fc_1", "call_1", "summarize_boroughs", {"sort": "crimeRate", "order": "asc"}),
        ], usage_body(1000, 80, reasoning=40, cached=0)),
        sse_body("resp_2", [
            _reasoning(0, "rs_2"),
            _message(1, "msg_2", ANSWER, "final_answer"),
        ], usage_body(1500, 120, reasoning=60, cached=1024)),
    ]


class FakeResponsesApi:
    """`POST {BASE_URL}/responses`에 준비한 SSE 본문을 차례로 돌려주고, 받은 요청 본문을 기록한다."""

    def __init__(self, bodies: list[bytes]) -> None:
        self.bodies = list(bodies)
        self.requests: list[dict[str, Any]] = []

    def __call__(self, request: Any) -> Any:
        assert request.method == "POST" and request.url.path == "/v1/responses", request.url
        self.requests.append(json.loads(request.content))
        if not self.bodies:
            raise AssertionError(f"OpenAI가 예상보다 많이 호출됨({len(self.requests)}번째)")
        return httpx2.Response(200, content=self.bodies.pop(0), headers={"content-type": "text/event-stream"})


def real_chat_openai(spec: AgentSpec, api: FakeResponsesApi | None = None):
    """실제 서버와 같은 인자(`chat_model_options`)로 만든 ChatOpenAI. 주소·HTTP 연결만 가짜, 키는 더미."""
    from langchain_openai import ChatOpenAI

    options = chat_model_options(spec, Settings(_env_file=None))
    transport = httpx2.MockTransport(api or FakeResponsesApi([]))
    return ChatOpenAI(
        api_key="sk-test-not-a-real-key", base_url=BASE_URL,
        http_client=httpx2.Client(transport=transport), http_async_client=httpx2.AsyncClient(transport=transport),
        **options,
    )


def stream_with_real_chat_openai(agent: str, question: str, bodies: list[bytes], fast_path: bool = False):
    api = FakeResponsesApi(bodies)
    llms: dict[str, Any] = {}
    runtime, spatial = make_runtime(llms, handler=handler, default_agent=agent, fast_path=fast_path)
    for name in runtime.registry.names():
        llms[name] = real_chat_openai(runtime.registry.get(name), api)
    try:
        graph = runtime.graph(runtime.resolve(agent))
        events = run(collect(chat_events(graph, agent, "u1", question, model="gpt-5.4-mini")))
    finally:
        run(spatial.aclose())
    return events, api.requests


# ---- 설정 -----------------------------------------------------------------------------------


def spec(**overrides: Any) -> AgentSpec:
    base = {"name": "safety-agent", "display_name": "치안", "role": "r", "tools": ["summarize_boroughs"],
            "tool_labels": {}, "system_prompt": "s", "reasoning_effort": "low"}
    return AgentSpec(**{**base, **overrides})


def test_default_model_is_gpt_5_4_mini_on_responses_api():
    options = chat_model_options(spec(), Settings(_env_file=None))
    assert options["model"] == "gpt-5.4-mini"
    assert options["use_responses_api"] is True
    assert options["output_version"] == "responses/v1"
    assert options["reasoning"] == {"effort": "low"}
    assert "reasoning_effort" not in options


def test_model_and_effort_overrides():
    settings = Settings(_env_file=None, openai_model="gpt-5.1", openai_reasoning_effort="medium")
    assert chat_model_options(spec(reasoning_effort=None), settings)["reasoning"] == {"effort": "medium"}
    assert chat_model_options(spec(model="gpt-5.4"), settings)["model"] == "gpt-5.4"
    assert "reasoning" not in chat_model_options(spec(reasoning_effort=None), Settings(_env_file=None))


def test_request_payload_uses_reasoning_object_with_function_tools():
    """운영 400의 원인 조합(함수 도구 + 추론 강도)이 Responses 형식으로 나가는지. HTTP는 보내지 않는다."""
    from langchain_core.messages import HumanMessage
    from langchain_core.tools import tool

    @tool
    def summarize_boroughs(sort: str) -> str:
        """자치구 요약"""
        return sort

    llm = real_chat_openai(spec())
    bound = llm.bind_tools([summarize_boroughs])
    payload = llm._get_request_payload([HumanMessage(content="안전한 곳")], **bound.kwargs)
    assert payload["model"] == "gpt-5.4-mini"
    assert payload["reasoning"] == {"effort": "low"}
    assert "reasoning_effort" not in payload
    assert "messages" not in payload and payload["input"]
    assert payload["tools"][0]["type"] == "function" and payload["tools"][0]["name"] == "summarize_boroughs"


# ---- 실제 ChatOpenAI + 가짜 Responses API 스트림 ---------------------------------------------


def _tokens(events) -> str:
    return "".join(data["text"] for name, data in events if name == "token")


@pytest.mark.parametrize(("agent", "fast_path"), [("safety-agent", False), ("orchestrator", True)])
def test_stream_answer_usage_and_tool_loop(agent, fast_path):
    """단일 에이전트(`_answer_token`)와 오케스트레이터 빠른 경로(`_answer_chunk`) 둘 다."""
    events, requests = stream_with_real_chat_openai(agent, "가장 안전한 자치구", tool_then_answer_script(), fast_path)
    names = [name for name, _ in events]
    assert "error" not in names, events

    # 토큰: 최종 답만. commentary·추론 블록은 화면에 나가지 않는다
    assert _tokens(events) == ANSWER
    assert COMMENTARY not in _tokens(events)

    done = events[-1]
    assert done[0] == "done"
    assert done[1]["answer"] == ANSWER
    assert [c["name"] for c in done[1]["tool_calls"]] == ["summarize_boroughs"]
    assert done[1]["usage"] == {
        "model": MODEL_SNAPSHOT, "input_tokens": 2500, "output_tokens": 200, "reasoning_tokens": 100,
        "cached_input_tokens": 1024, "total_tokens": 2700, "llm_calls": 2,
    }
    tool_end = next(data for name, data in events if name == "tool_end")
    assert tool_end["ok"] is True

    # 요청: 둘 다 /v1/responses, reasoning.effort=low, 스트리밍
    assert len(requests) == 2
    for body in requests:
        assert body["model"] == "gpt-5.4-mini"
        assert body["reasoning"] == {"effort": "low"}
        assert body["stream"] is True
        assert "reasoning_effort" not in body and "messages" not in body
    # 두 번째 요청: 첫 응답의 추론·도구 호출과 그 결과(function_call_output)를 이어서 보낸다
    second = requests[1]["input"]
    assert any(item.get("type") == "function_call" and item.get("call_id") == "call_1" for item in second)
    outputs = [item for item in second if item.get("type") == "function_call_output"]
    assert outputs and outputs[0]["call_id"] == "call_1" and "Richmond" in outputs[0]["output"]


def test_answer_without_tools_streams_plain_text():
    body = sse_body("resp_1", [_reasoning(0, "rs_1"), _message(1, "msg_1", ANSWER, "final_answer", size=3)],
                    usage_body(300, 20, reasoning=0, cached=0))
    events, requests = stream_with_real_chat_openai("safety-agent", "안녕", [body])
    assert _tokens(events) == ANSWER
    assert events[-1][1]["answer"] == ANSWER
    assert events[-1][1]["usage"]["llm_calls"] == 1
    assert len(requests) == 1


# ---- 블록 리스트 content 단위 테스트 -----------------------------------------------------------


def test_message_text_reads_responses_blocks():
    message = AIMessage(content=[
        {"type": "reasoning", "id": "rs_1", "summary": [{"type": "summary_text", "text": "생각"}], "index": 0},
        {"type": "text", "text": COMMENTARY, "phase": "commentary", "index": 1},
        {"type": "text", "text": "답", "phase": "final_answer", "index": 2},
        {"type": "function_call", "name": "x", "arguments": "{}", "index": 3},
    ])
    assert message_text(message) == "답"
    # commentary뿐이면 그것이라도 돌려준다(빈 답보다 낫다)
    assert message_text(AIMessage(content=[{"type": "text", "text": "안내", "phase": "commentary"}])) == "안내"
    assert message_text(AIMessage(content="문자열")) == "문자열"
    assert message_text(AIMessage(content=["조각", {"type": "text", "text": "들"}])) == "조각들"


def test_answer_token_filter_tracks_commentary_by_index_and_resets():
    f = AnswerTokenFilter()

    def chunk(content: list[Any], **kw: Any) -> AIMessageChunk:
        return AIMessageChunk(content=content, id="resp_1", **kw)

    assert f.text(chunk([{"type": "reasoning", "summary": [], "index": 0}])) == ""
    assert f.text(chunk([{"type": "text", "text": "", "phase": "commentary", "index": 1}])) == ""
    assert f.text(chunk([{"type": "text", "text": "찾아볼게요", "index": 1}])) == ""  # phase 없는 뒤 조각도 버린다
    assert f.text(chunk([], tool_call_chunks=[{"name": "t", "args": "{}", "id": "c", "index": 2}])) == ""
    assert f.text(chunk([{"type": "text", "text": "", "phase": "final_answer", "index": 3}])) == ""
    assert f.text(chunk([{"type": "text", "text": "답", "index": 3}])) == "답"
    assert f.text(chunk([], chunk_position="last")) == ""
    # 다음 LLM 호출(다른 id)에서 같은 index를 써도 영향이 없다
    assert f.text(AIMessageChunk(content=[{"type": "text", "text": "다음", "index": 1}], id="resp_2")) == "다음"


def test_usage_counts_service_tier_prefixed_details():
    """service_tier=flex/priority면 langchain-openai가 `flex_reasoning`처럼 접두어를 붙인다."""
    assert token_detail({"flex_reasoning": 30, "flex": 70}, "reasoning") == 30
    assert token_detail({"reasoning": 5}, "reasoning") == 5
    assert token_detail(None, "reasoning") == 0
    message = AIMessage(content="x", usage_metadata={
        "input_tokens": 100, "output_tokens": 50, "total_tokens": 150,
        "input_token_details": {"priority_cache_read": 40, "priority": 60},
        "output_token_details": {"priority_reasoning": 20, "priority": 30},
    })
    assert usage_of(message) == {"in": 100, "out": 50, "reasoning": 20}
    from langchain_core.outputs import ChatGeneration, LLMResult

    collector = UsageCollector()
    collector.on_llm_end(LLMResult(generations=[[ChatGeneration(message=message)]]))
    summary = collector.summary("gpt-5.4-mini")
    assert (summary["reasoning_tokens"], summary["cached_input_tokens"]) == (20, 40)
