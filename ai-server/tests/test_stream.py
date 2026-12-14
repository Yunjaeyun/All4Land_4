"""POST /chat/stream: SSE 이벤트 순서, 토큰, 도구 오류·예외, 스트림 도중 실패."""

import json

import httpx
import pytest
from fastapi.testclient import TestClient
from langchain_core.messages import AIMessage

from geoagent.api import create_app
from geoagent.config import Settings
from geoagent.streaming import format_sse
from tests.fakes import (
    FailingChatModel,
    ScriptedChatModel,
    StreamingScriptedChatModel,
    make_runtime,
    run,
    spring_handler,
    tool_call,
)


def settings() -> Settings:
    return Settings(_env_file=None, openai_api_key=None, spatial_api_base_url="http://spring.test")


def parse_sse(body: str) -> list[tuple[str, dict]]:
    events = []
    for block in body.strip().split("\n\n"):
        lines = dict(line.split(": ", 1) for line in block.splitlines())
        events.append((lines["event"], json.loads(lines["data"])))
    return events


def stream(llm, payload, handler=spring_handler):
    runtime, spatial = make_runtime(llm, handler=handler)
    try:
        with TestClient(create_app(runtime=runtime, settings=settings())) as c:
            response = c.post("/chat/stream", json=payload)
    finally:
        run(spatial.aclose())
    return response, parse_sse(response.text) if response.status_code == 200 else []


def names(events):
    return [name for name, _ in events]


def test_event_order_and_payloads():
    llm = ScriptedChatModel(responses=[
        tool_call("summarize_boroughs", {"sort": "crimeRate"}, "c1"),
        tool_call("search_lsoas", {"borough": ["Richmond upon Thames"], "limit": 2}, "c2"),
        AIMessage(content="Richmond upon Thames를 추천합니다."),
    ])
    response, events = stream(llm, {"message": "안전한 자치구의 동네", "session_id": "s1"})

    assert response.status_code == 200
    assert response.headers["content-type"].startswith("text/event-stream")
    assert response.headers["cache-control"] == "no-cache"
    assert names(events) == ["session", "tool_start", "tool_end", "tool_start", "tool_end", "token", "done"]

    session, start1, end1, start2, end2, token, done = (data for _, data in events)
    assert session == {"session_id": "s1", "agent": "geo-agent"}
    assert start1 == {"id": "c1", "name": "summarize_boroughs", "args": {"sort": "crimeRate"},
                      "label": "자치구 치안·녹지 비교 중"}
    assert end1 == {"id": "c1", "name": "summarize_boroughs", "ok": True, "summary": "자치구 6곳 비교"}
    assert start2["label"] == "동네 조건 비교 중"
    assert end2 == {"id": "c2", "name": "search_lsoas", "ok": True, "summary": "LSOA 2곳 찾음 (조건에 맞는 곳 27곳)"}
    assert token == {"text": "Richmond upon Thames를 추천합니다."}
    # done = /chat 응답과 같은 객체. 필터 없는 자치구 비교는 상위 3곳만 강조된다.
    assert done == {
        "session_id": "s1",
        "agent": "geo-agent",
        "answer": "Richmond upon Thames를 추천합니다.",
        "lsoa_codes": ["E01004016", "E01004610"],
        "boroughs": ["Richmond upon Thames", "Kingston upon Thames", "Sutton", "Southwark", "Wandsworth"],
        "tool_calls": [
            {"name": "summarize_boroughs", "args": {"sort": "crimeRate"}},
            {"name": "search_lsoas", "args": {"borough": ["Richmond upon Thames"], "limit": 2}},
        ],
    }


def test_streaming_llm_sends_answer_in_token_pieces():
    llm = StreamingScriptedChatModel(chunk_size=4, responses=[
        tool_call("search_lsoas", {"limit": 2}, "c1"),
        AIMessage(content="두 곳을 추천합니다. 치안은 기록된 사건 기준입니다."),
    ])
    _, events = stream(llm, {"message": "동네 추천"})

    assert names(events)[:3] == ["session", "tool_start", "tool_end"]
    tokens = [data["text"] for name, data in events if name == "token"]
    assert len(tokens) > 1  # 여러 조각으로 나뉘어 온다
    assert "".join(tokens) == events[-1][1]["answer"] == "두 곳을 추천합니다. 치안은 기록된 사건 기준입니다."
    assert names(events)[-1] == "done"
    assert events[-1][1]["tool_calls"] == [{"name": "search_lsoas", "args": {"limit": 2}}]


def test_tool_error_is_tool_end_not_stream_error():
    # map-only 404 → 도구는 실패하지만 스트림은 계속되고 done으로 끝난다.
    llm = ScriptedChatModel(responses=[
        tool_call("get_lsoa_detail", {"lsoaCode": "E01000001"}, "c1"),
        AIMessage(content="지금은 데이터를 조회할 수 없습니다."),
    ])
    _, events = stream(llm, {"message": "E01000001 어때?"})

    assert names(events) == ["session", "tool_start", "tool_end", "token", "done"]
    assert events[2][1] == {"id": "c1", "name": "get_lsoa_detail", "ok": False,
                            "error": "spatial_api_disabled", "summary": "공간 데이터 서버 비활성"}
    assert events[-1][1]["lsoa_codes"] == []


def test_connection_failure_and_invalid_args_and_unknown_tool():
    def down(request: httpx.Request) -> httpx.Response:
        raise httpx.ConnectError("refused")

    llm = ScriptedChatModel(responses=[
        AIMessage(content="", tool_calls=[
            {"name": "search_lsoas", "args": {}, "id": "a", "type": "tool_call"},
            {"name": "search_lsoas", "args": {"limit": 500}, "id": "b", "type": "tool_call"},
            {"name": "drop_tables", "args": {}, "id": "c", "type": "tool_call"},
        ]),
        AIMessage(content="조회 실패"),
    ])
    _, events = stream(llm, {"message": "q"}, handler=down)

    ends = [data for name, data in events if name == "tool_end"]
    assert [(e["id"], e["error"]) for e in ends] == [
        ("a", "connection_failed"), ("b", "invalid_parameters"), ("c", "unknown_tool"),
    ]
    starts = [data for name, data in events if name == "tool_start"]
    assert starts[2]["label"] == "도구 실행 중"  # 정의에 없는 도구는 기본 문구
    assert names(events)[-1] == "done"


def test_llm_exception_ends_with_error_event():
    _, events = stream(FailingChatModel(), {"message": "q", "session_id": "s"})
    assert names(events) == ["session", "error"]
    assert "RuntimeError" in events[1][1]["message"]
    assert "upstream" not in events[1][1]["message"]  # 내부 예외 문장은 내보내지 않는다(서버 로그에만)


def test_exception_after_tools_still_ends_with_error():
    # 도구까지는 진행되고, 두 번째 LLM 호출에서 응답이 없어 예외 → tool 이벤트 뒤에 error로 끝난다.
    llm = ScriptedChatModel(responses=[tool_call("search_lsoas", {}, "c1")])
    _, events = stream(llm, {"message": "q"})
    assert names(events) == ["session", "tool_start", "tool_end", "error"]


def test_stream_validation_and_unknown_agent_are_http_errors():
    llm = ScriptedChatModel(responses=[])
    response, _ = stream(llm, {"message": ""})
    assert response.status_code == 422
    response, _ = stream(llm, {"message": "hi", "agent": "nope"})
    assert response.status_code == 404


def test_stream_and_chat_share_session():
    llm = ScriptedChatModel(responses=[AIMessage(content="첫 답"), AIMessage(content="둘째 답")])
    runtime, spatial = make_runtime(llm)
    with TestClient(create_app(runtime=runtime, settings=settings())) as c:
        c.post("/chat/stream", json={"message": "첫 질문", "session_id": "x"})
        body = c.post("/chat", json={"message": "이어서", "session_id": "x"}).json()
    run(spatial.aclose())
    assert body["answer"] == "둘째 답"
    assert [m.content for m in llm.calls[1][1:]] == ["첫 질문", "첫 답", "이어서"]


@pytest.mark.parametrize("text", ["줄바꿈\n포함", "따옴표 \" 와 :콜론"])
def test_format_sse_is_single_data_line(text):
    frame = format_sse("token", {"text": text})
    assert frame.endswith("\n\n")
    lines = frame.strip().split("\n")
    assert lines[0] == "event: token" and len(lines) == 2
    assert json.loads(lines[1][len("data: "):]) == {"text": text}
