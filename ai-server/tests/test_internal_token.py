"""7일 차: Spring ↔ AI 서버 내부 토큰 (X-Internal-Token)."""

import logging

from fastapi.testclient import TestClient
from langchain_core.messages import AIMessage

from geoagent.api import INTERNAL_TOKEN_HEADER, create_app
from geoagent.config import Settings
from tests.fakes import ScriptedChatModel, make_runtime, run

TOKEN = "s3cret-token"


def settings(token: str | None) -> Settings:
    return Settings(
        _env_file=None, openai_api_key=None, spatial_api_base_url="http://spring.test", geoagent_internal_token=token
    )


def make_client(token: str | None):
    llm = ScriptedChatModel(responses=[AIMessage(content="답")] * 4)
    runtime, spatial = make_runtime(llm)
    return TestClient(create_app(runtime=runtime, settings=settings(token))), spatial


def test_requests_without_or_with_wrong_token_are_rejected():
    client, spatial = make_client(TOKEN)
    with client:
        for headers in ({}, {INTERNAL_TOKEN_HEADER: "wrong"}, {INTERNAL_TOKEN_HEADER: TOKEN + "x"}):
            for method, path, body in (("get", "/agents", None), ("post", "/chat", {"message": "hi"}),
                                       ("post", "/chat/stream", {"message": "hi"})):
                response = getattr(client, method)(path, headers=headers, **({"json": body} if body else {}))
                assert response.status_code == 401, (path, headers)
                assert response.json() == {"detail": "내부 토큰이 없거나 올바르지 않습니다."}
                assert TOKEN not in response.text
    run(spatial.aclose())


def test_correct_token_passes_and_stream_is_unchanged():
    client, spatial = make_client(TOKEN)
    with client:
        headers = {INTERNAL_TOKEN_HEADER: TOKEN}
        assert client.get("/agents", headers=headers).status_code == 200
        assert client.post("/chat", json={"message": "hi"}, headers=headers).json()["answer"] == "답"
        stream = client.post("/chat/stream", json={"message": "hi"}, headers=headers)
        assert stream.status_code == 200
        assert stream.headers["content-type"].startswith("text/event-stream")
        assert stream.text.startswith("event: session\n") and "event: done\n" in stream.text
        # 헤더 이름은 대소문자를 가리지 않는다 (HTTP 규칙)
        assert client.get("/agents", headers={INTERNAL_TOKEN_HEADER.lower(): TOKEN}).status_code == 200
    run(spatial.aclose())


def test_health_is_open_for_container_healthchecks():
    client, spatial = make_client(TOKEN)
    with client:
        body = client.get("/health").json()
    run(spatial.aclose())
    assert body["status"] == "ok"
    assert "token" not in str(body).lower()


def test_empty_token_disables_the_check_with_a_warning(caplog):
    for token in (None, "", "   "):
        caplog.clear()
        with caplog.at_level(logging.WARNING, logger="geoagent.api"):
            client, spatial = make_client(token)
        with client:
            assert client.get("/agents").status_code == 200
        run(spatial.aclose())
        assert "GEOAGENT_INTERNAL_TOKEN" in caplog.text, repr(token)


def test_token_is_read_from_environment_and_hidden(monkeypatch):
    monkeypatch.setenv("GEOAGENT_INTERNAL_TOKEN", f"  {TOKEN}  ")
    s = Settings(_env_file=None)
    assert s.internal_token == TOKEN
    assert TOKEN not in repr(s)
