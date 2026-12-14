"""FastAPI 엔드포인트: /health, /agents, /chat (가짜 LLM + Spring 목)."""

import shutil

import pytest
from fastapi.testclient import TestClient
from langchain_core.messages import AIMessage

from geoagent.api import create_app
from geoagent.config import DEFAULT_AGENTS_DIR, Settings
from tests.fakes import ScriptedChatModel, make_runtime, run, tool_call


def no_key_settings(**overrides) -> Settings:
    return Settings(_env_file=None, openai_api_key=None, spatial_api_base_url="http://spring.test", **overrides)


@pytest.fixture
def llm():
    return ScriptedChatModel(responses=[
        tool_call("search_lsoas", {"sort": "greenspacePercent", "limit": 2}, "c1"),
        AIMessage(content="두 곳을 추천합니다."),
        AIMessage(content="이어서 답합니다."),
    ])


@pytest.fixture
def client(llm):
    runtime, spatial = make_runtime(llm)
    with TestClient(create_app(runtime=runtime, settings=no_key_settings())) as c:
        yield c
    run(spatial.aclose())


def test_health(client):
    body = client.get("/health").json()
    assert body["status"] == "ok"
    assert body["openai_key_configured"] is False
    assert body["agents"] == ["accommodation-agent", "geo-agent", "orchestrator", "safety-agent"]
    assert "api_key" not in str(body).replace("openai_key_configured", "")


def test_agents_lists_definitions(client):
    body = client.get("/agents").json()
    assert body["default_agent"] == "geo-agent"  # make_runtime 기본값. 실제 서버 기본값은 orchestrator (아래 설정 테스트)
    agents = {a["name"]: a for a in body["agents"]}
    assert list(agents) == ["accommodation-agent", "geo-agent", "orchestrator", "safety-agent"]
    assert agents["geo-agent"] == {
        "name": "geo-agent",
        "display_name": "GeoAgent",
        "role": "런던 숙소·동네 공간분석 도우미",
        "tools": [
            "get_indicator_definitions", "search_lsoas", "get_lsoa_detail",
            "summarize_boroughs", "search_accommodations",
        ],
        "delegates": [],
    }
    assert agents["orchestrator"]["tools"] == []
    assert agents["orchestrator"]["delegates"] == ["safety-agent", "accommodation-agent"]
    assert agents["safety-agent"]["display_name"] == "치안 에이전트"
    assert agents["accommodation-agent"]["display_name"] == "숙소 에이전트"
    assert "system_prompt" not in str(body)  # 프롬프트 본문은 공개하지 않는다


def test_chat_returns_answer_highlights_and_tool_calls(client):
    response = client.post("/chat", json={"message": "공원 많은 동네"})
    assert response.status_code == 200
    body = response.json()
    assert body["session_id"]
    assert body["agent"] == "geo-agent"
    assert body["answer"] == "두 곳을 추천합니다."
    assert body["lsoa_codes"] == ["E01004016", "E01004610"]
    assert body["boroughs"] == ["Southwark", "Wandsworth"]
    assert body["tool_calls"] == [{"name": "search_lsoas", "args": {"sort": "greenspacePercent", "limit": 2}}]


def test_chat_continues_session(client, llm):
    first = client.post("/chat", json={"message": "공원 많은 동네", "session_id": "abc"}).json()
    second = client.post("/chat", json={"message": "그중 첫 번째는?", "session_id": "abc"}).json()
    assert first["session_id"] == second["session_id"] == "abc"
    assert second["answer"] == "이어서 답합니다."
    assert second["tool_calls"] == []
    assert any(getattr(m, "content", None) == "공원 많은 동네" for m in llm.calls[2])


def test_chat_explicit_agent_and_unknown_agent(client):
    ok = client.post("/chat", json={"message": "공원 많은 동네", "agent": "geo-agent"})
    assert ok.status_code == 200 and ok.json()["agent"] == "geo-agent"

    missing = client.post("/chat", json={"message": "hi", "agent": "stay-agent"})
    assert missing.status_code == 404
    assert "stay-agent" in missing.json()["detail"] and "geo-agent" in missing.json()["detail"]


def test_chat_routes_to_selected_agent(tmp_path):
    # 같은 형식으로 두 번째 에이전트를 추가하면 agent 필드로 골라 부를 수 있다 (6일 차 준비).
    shutil.copytree(DEFAULT_AGENTS_DIR / "geo-agent", tmp_path / "geo-agent")
    other = tmp_path / "stay-agent"
    other.mkdir()
    (other / "agent.yaml").write_text(
        "name: stay-agent\ndisplay_name: StayAgent\nrole: 숙소 도우미\ntools:\n  search_accommodations: 숙소 찾는 중\n",
        encoding="utf-8",
    )
    (other / "SOUL.md").write_text("# {display_name}\n숙소만 찾는다.\n## How I work\n- 숙소\n## Never\n- 추측\n", encoding="utf-8")

    geo = ScriptedChatModel(responses=[AIMessage(content="geo 답")])
    stay = ScriptedChatModel(responses=[AIMessage(content="stay 답")])
    runtime, spatial = make_runtime({"geo-agent": geo, "stay-agent": stay}, agents_dir=tmp_path)
    with TestClient(create_app(runtime=runtime, settings=no_key_settings())) as c:
        assert [a["name"] for a in c.get("/agents").json()["agents"]] == ["geo-agent", "stay-agent"]
        body = c.post("/chat", json={"message": "숙소", "agent": "stay-agent", "session_id": "s"}).json()
        default = c.post("/chat", json={"message": "동네", "session_id": "s"}).json()
    run(spatial.aclose())

    assert body["agent"] == "stay-agent" and body["answer"] == "stay 답"
    assert stay.bound_tools == ["search_accommodations"]
    assert "StayAgent" in stay.calls[0][0].content
    # 같은 session_id라도 에이전트별로 대화가 나뉜다.
    assert default["agent"] == "geo-agent" and default["answer"] == "geo 답"
    assert [m.content for m in geo.calls[0][1:]] == ["동네"]


def test_chat_validates_message(client):
    assert client.post("/chat", json={"message": ""}).status_code == 422


def test_without_key_chat_is_503_but_agents_work():
    with TestClient(create_app(settings=no_key_settings())) as c:
        response = c.post("/chat", json={"message": "hi"})
        stream = c.post("/chat/stream", json={"message": "hi"})
        agents = c.get("/agents")
    assert response.status_code == 503
    assert "OPENAI_API_KEY" in response.json()["detail"]
    assert stream.status_code == 503
    assert agents.status_code == 200 and agents.json()["default_agent"] == "orchestrator"


def test_invalid_agent_definitions_fail_at_startup(tmp_path):
    bad = tmp_path / "geo-agent"
    bad.mkdir()
    (bad / "agent.yaml").write_text("name: geo-agent\ndisplay_name: G\nrole: r\ntools: [drop_tables]\n", encoding="utf-8")
    (bad / "SOUL.md").write_text("# G\n## How I work\n## Never\n", encoding="utf-8")
    with pytest.raises(ValueError, match="drop_tables"):
        create_app(settings=no_key_settings(agents_dir=tmp_path))


def test_empty_env_values_fall_back_to_defaults(monkeypatch):
    monkeypatch.setenv("OPENAI_MODEL", "")
    monkeypatch.setenv("OPENAI_API_KEY", "")
    s = Settings(_env_file=None)
    assert s.openai_model == "gpt-5.4-mini"
    assert s.has_openai_key is False
    assert s.spatial_api_base_url == "http://localhost:8080"
    assert s.default_agent == "orchestrator"  # 6일 차: 기본 에이전트 = 오케스트레이터
    assert s.agents_dir == DEFAULT_AGENTS_DIR
