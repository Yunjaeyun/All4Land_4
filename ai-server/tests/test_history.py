"""5일 차: `history` 시드. AI 서버 메모리에 대화가 없을 때만 Spring이 보낸 이전 대화를 앞에 채운다."""

from fastapi.testclient import TestClient
from langchain_core.messages import AIMessage, HumanMessage

from geoagent.api import create_app
from geoagent.config import Settings
from tests.fakes import ScriptedChatModel, make_runtime, run

HISTORY = [
    {"role": "user", "content": "공원 많은 동네 알려줘"},
    {"role": "assistant", "content": "Southwark 029B를 추천합니다."},
]


def settings() -> Settings:
    return Settings(_env_file=None, openai_api_key=None, spatial_api_base_url="http://spring.test")


def client_for(llm):
    runtime, spatial = make_runtime(llm)
    return TestClient(create_app(runtime=runtime, settings=settings())), spatial


def contents(messages):
    """LLM이 받은 메시지에서 시스템 프롬프트를 뺀 (종류, 내용) 목록."""
    return [(type(m).__name__, m.content) for m in messages[1:]]


def test_empty_thread_is_seeded_with_history_before_question():
    llm = ScriptedChatModel(responses=[AIMessage(content="그 동네의 숙소는 …")])
    client, spatial = client_for(llm)
    with client as c:
        body = c.post("/chat", json={"message": "그 동네 숙소는?", "session_id": "restored", "history": HISTORY}).json()
    run(spatial.aclose())

    assert body["answer"] == "그 동네의 숙소는 …"
    assert contents(llm.calls[0]) == [
        ("HumanMessage", "공원 많은 동네 알려줘"),
        ("AIMessage", "Southwark 029B를 추천합니다."),
        ("HumanMessage", "그 동네 숙소는?"),
    ]


def test_history_is_ignored_when_thread_already_has_messages():
    llm = ScriptedChatModel(responses=[AIMessage(content="첫 답"), AIMessage(content="둘째 답")])
    client, spatial = client_for(llm)
    with client as c:
        c.post("/chat", json={"message": "첫 질문", "session_id": "live"})
        c.post("/chat", json={"message": "이어서", "session_id": "live", "history": HISTORY})
    run(spatial.aclose())

    # 서버 메모리의 대화가 그대로 쓰이고, history는 끼어들지 않는다
    assert contents(llm.calls[1]) == [
        ("HumanMessage", "첫 질문"),
        ("AIMessage", "첫 답"),
        ("HumanMessage", "이어서"),
    ]


def test_stream_seeds_history_once_and_keeps_it_for_next_turn():
    llm = ScriptedChatModel(responses=[AIMessage(content="답 1"), AIMessage(content="답 2")])
    client, spatial = client_for(llm)
    with client as c:
        first = c.post("/chat/stream", json={"message": "질문 1", "session_id": "s", "history": HISTORY})
        # Spring은 이어 물을 때마다 history를 보내지만, 이번에는 이미 기억이 있어 무시된다
        c.post("/chat/stream", json={"message": "질문 2", "session_id": "s", "history": HISTORY})
    run(spatial.aclose())

    assert first.status_code == 200 and "event: done" in first.text
    assert contents(llm.calls[1]) == [
        ("HumanMessage", "공원 많은 동네 알려줘"),
        ("AIMessage", "Southwark 029B를 추천합니다."),
        ("HumanMessage", "질문 1"),
        ("AIMessage", "답 1"),
        ("HumanMessage", "질문 2"),
    ]


def test_history_seeds_only_the_empty_session():
    llm = ScriptedChatModel(responses=[AIMessage(content="a"), AIMessage(content="b")])
    client, spatial = client_for(llm)
    with client as c:
        c.post("/chat", json={"message": "q1", "session_id": "same"})
        # 다른 session_id의 thread는 비어 있으므로 시드된다
        c.post("/chat", json={"message": "q2", "session_id": "other", "history": HISTORY})
    run(spatial.aclose())
    assert contents(llm.calls[1])[0] == ("HumanMessage", "공원 많은 동네 알려줘")


def test_history_validation():
    llm = ScriptedChatModel(responses=[])
    client, spatial = client_for(llm)
    with client as c:
        bad_role = c.post("/chat", json={"message": "q", "history": [{"role": "system", "content": "x"}]})
        empty = c.post("/chat", json={"message": "q", "history": [{"role": "user", "content": ""}]})
        too_many = c.post("/chat", json={"message": "q", "history": [HISTORY[0]] * 41})
    run(spatial.aclose())
    assert bad_role.status_code == empty.status_code == too_many.status_code == 422
    assert llm.calls == []


def test_without_history_behaves_as_before():
    llm = ScriptedChatModel(responses=[AIMessage(content="답")])
    client, spatial = client_for(llm)
    with client as c:
        c.post("/chat", json={"message": "질문", "session_id": "plain", "history": []})
    run(spatial.aclose())
    assert contents(llm.calls[0]) == [("HumanMessage", "질문")]
    assert isinstance(llm.calls[0][1], HumanMessage)
