"""FastAPI 앱: GET /health, GET /agents, POST /chat, POST /chat/stream.

실행: `uvicorn geoagent.api:app --port 8000` (ai-server 디렉터리에서)
에이전트 정의(`agents/*/`)는 앱을 만들 때 읽고 검증한다. 잘못되면 서버가 뜨지 않고 이유를 알려준다.
"""

from __future__ import annotations

import logging
import secrets
import uuid
from typing import Any

from fastapi import FastAPI, HTTPException
from fastapi.responses import JSONResponse, StreamingResponse

from geoagent.agent_spec import AgentSpec
from geoagent.config import Settings, get_settings
from geoagent.graph import turn_input
from geoagent.registry import UnknownAgentError
from geoagent.runtime import AgentRuntime, build_default_runtime, run_config
from geoagent.schemas import AgentInfo, AgentList, ChatRequest, ChatResponse, chat_response
from geoagent.streaming import sse_stream
from geoagent.usage import UsageCollector, with_collector

SSE_HEADERS = {
    "Cache-Control": "no-cache",
    "X-Accel-Buffering": "no",  # 프록시(nginx)가 이벤트를 모아서 보내지 않게
}

# 7일 차: Spring → AI 서버 내부 토큰 헤더. Spring AgentChatClient와 같은 이름을 쓴다.
INTERNAL_TOKEN_HEADER = "X-Internal-Token"
# 토큰 없이 부를 수 있는 경로. 컨테이너 헬스체크(docker compose)가 토큰 없이 부른다.
PUBLIC_PATHS = frozenset({"/health"})

logger = logging.getLogger(__name__)


def create_app(runtime: AgentRuntime | None = None, settings: Settings | None = None) -> FastAPI:
    """runtime을 주면 그대로 쓰고(테스트), 없으면 설정으로 만든다(레지스트리는 이때 검증)."""
    s = settings or get_settings()
    rt = runtime or build_default_runtime(s)
    enable_timing_log()

    app = FastAPI(title="GeoAgent AI Server", version="0.3.0")
    install_internal_token_check(app, s.internal_token)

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
        usage = UsageCollector()
        config = with_collector(run_config(spec.name, session_id), usage)
        state = await graph.ainvoke(await turn_input(graph, config, request.message, request.history), config)
        return chat_response(session_id, spec.name, state, usage.summary(s.openai_model))

    @app.post("/chat/stream")
    async def chat_stream(request: ChatRequest) -> StreamingResponse:
        spec, graph, session_id = prepare(request)
        return StreamingResponse(
            sse_stream(graph, spec.name, session_id, request.message, request.history, s.openai_model),
            media_type="text/event-stream",
            headers=SSE_HEADERS,
        )

    return app


def enable_timing_log() -> None:
    """9일 차: `geoagent.timing`(단계별 시간) INFO 로그를 uvicorn 로그와 같은 곳(stderr)에 쓴다.
    uvicorn은 자기 로거만 설정하므로, 따로 핸들러를 붙이지 않으면 루트 기본값(WARNING)에 막혀 보이지 않는다."""
    timing_logger = logging.getLogger("geoagent.timing")
    timing_logger.setLevel(logging.INFO)
    if not timing_logger.handlers:
        handler = logging.StreamHandler()
        handler.setFormatter(logging.Formatter("%(asctime)s %(levelname)s %(message)s"))
        timing_logger.addHandler(handler)
        timing_logger.propagate = False


def install_internal_token_check(app: FastAPI, token: str | None) -> None:
    """X-Internal-Token 검사 (7일 차).

    - 토큰이 설정돼 있으면 /health 밖의 모든 요청에 같은 값이 있어야 한다. 없거나 다르면 401 `{"detail"}`.
    - 비어 있으면 검사하지 않고 경고만 남긴다. 로컬에서 `uvicorn`만 띄워 curl로 시험할 때 편하게 하려는 것이다.
      운영에서는 compose가 AI 서버의 외부 포트를 열지 않아 1차로 막히고, 토큰이 2차 방어다.
    """
    if token is None:
        logger.warning(
            "GEOAGENT_INTERNAL_TOKEN이 비어 있어 내부 토큰 검사를 하지 않습니다. "
            "로컬 개발용 설정입니다. 운영에서는 Spring과 같은 값을 넣으세요."
        )
        return
    app.add_middleware(InternalTokenMiddleware, token=token)


class InternalTokenMiddleware:
    """순수 ASGI 미들웨어. `@app.middleware("http")`(BaseHTTPMiddleware)를 쓰지 않은 이유:
    그쪽은 응답을 한 겹 더 감싸서 SSE 스트림의 연결 끊김 전달·취소가 덜 직접적이다. 여기서는 통과한 요청을 손대지 않는다.
    비교는 secrets.compare_digest(값에 따라 걸리는 시간이 달라지지 않게).
    """

    def __init__(self, app: Any, token: str) -> None:
        self.app = app
        self.expected = token.encode("utf-8")

    async def __call__(self, scope: dict[str, Any], receive: Any, send: Any) -> None:
        if scope["type"] == "http" and scope.get("path") not in PUBLIC_PATHS:
            given = b""
            for name, value in scope.get("headers", []):
                if name.decode("latin-1").lower() == INTERNAL_TOKEN_HEADER.lower():
                    given = value
                    break
            if not secrets.compare_digest(given, self.expected):
                response = JSONResponse(status_code=401, content={"detail": "내부 토큰이 없거나 올바르지 않습니다."})
                await response(scope, receive, send)
                return
        await self.app(scope, receive, send)


app = create_app()
