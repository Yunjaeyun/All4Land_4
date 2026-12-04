"""FastAPI 앱: GET /health, GET /agents, POST /chat, POST /chat/stream.

실행: `uvicorn geoagent.api:app --port 8000` (ai-server 디렉터리에서)
에이전트 정의(`agents/*/`)는 앱을 만들 때 읽고 검증한다. 잘못되면 서버가 뜨지 않고 이유를 알려준다.
"""

from __future__ import annotations

import uuid
from typing import Any

from fastapi import FastAPI, HTTPException
from fastapi.responses import StreamingResponse

from geoagent.agent_spec import AgentSpec
from geoagent.config import Settings, get_settings
from geoagent.graph import turn_input
from geoagent.registry import UnknownAgentError
from geoagent.runtime import AgentRuntime, build_default_runtime, run_config
from geoagent.schemas import AgentInfo, AgentList, ChatRequest, ChatResponse, chat_response
from geoagent.streaming import sse_stream

SSE_HEADERS = {
    "Cache-Control": "no-cache",
    "X-Accel-Buffering": "no",  # 프록시(nginx)가 이벤트를 모아서 보내지 않게
}


def create_app(runtime: AgentRuntime | None = None, settings: Settings | None = None) -> FastAPI:
    """runtime을 주면 그대로 쓰고(테스트), 없으면 설정으로 만든다(레지스트리는 이때 검증)."""
    s = settings or get_settings()
    rt = runtime or build_default_runtime(s)

    app = FastAPI(title="GeoAgent AI Server", version="0.3.0")

    def prepare(request: ChatRequest) -> tuple[AgentSpec, Any, str]:
        """에이전트 이름 확인(404) → 그래프 준비(키 없으면 503) → session_id. 스트림 시작 전에 끝낸다."""
        try:
            spec = rt.resolve(request.agent)
        except UnknownAgentError as exc:
            raise HTTPException(status_code=404, detail=str(exc)) from exc
        try:
            graph = rt.graph(spec)
        except RuntimeError as exc:
            raise HTTPException(status_code=503, detail=str(exc)) from exc
        return spec, graph, request.session_id or uuid.uuid4().hex

    @app.get("/health")
    def health() -> dict[str, Any]:
        return {
            "status": "ok",
            "model": s.openai_model,
            "openai_key_configured": s.has_openai_key,
            "spatial_api_base_url": s.spatial_api_base_url,
            "agents": rt.registry.names(),
        }

    @app.get("/agents", response_model=AgentList)
    def agents() -> AgentList:
        return AgentList(
            default_agent=rt.default_agent,
            agents=[AgentInfo(**spec.summary()) for spec in rt.registry],
        )

    @app.post("/chat", response_model=ChatResponse)
    async def chat(request: ChatRequest) -> ChatResponse:
        spec, graph, session_id = prepare(request)
        config = run_config(spec.name, session_id)
        state = await graph.ainvoke(await turn_input(graph, config, request.message, request.history), config)
        return chat_response(session_id, spec.name, state)

    @app.post("/chat/stream")
    async def chat_stream(request: ChatRequest) -> StreamingResponse:
        spec, graph, session_id = prepare(request)
        return StreamingResponse(
            sse_stream(graph, spec.name, session_id, request.message, request.history),
            media_type="text/event-stream",
            headers=SSE_HEADERS,
        )

    return app


app = create_app()
