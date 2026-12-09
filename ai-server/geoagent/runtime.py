"""에이전트 런타임: 레지스트리(정의) + 에이전트별 그래프(실행기).

- 레지스트리는 **시작 때** 읽고 검증한다. 정의가 잘못되면 서버가 뜨지 않는다.
- 그래프는 에이전트별로 **처음 쓸 때** 만들고 캐시한다. OpenAI 키가 없어도 `/agents`·`/health`는 동작하고,
  `/chat`만 503을 돌려주게 하려는 것이다.
- 모든 에이전트가 체크포인터 하나를 같이 쓰고, thread_id를 `<agent>:<session_id>`로 나눠
  같은 session_id라도 에이전트끼리 대화가 섞이지 않게 한다.
- 6일 차: 오케스트레이터 정의(`delegates`가 있음)는 `build_orchestrator_graph`로, 나머지는 `build_graph`로 만든다
  (`make_graph_factory`). 오케스트레이터가 부르는 전문 에이전트 실행기는 대화 기억 없이(위임받은 일만 보고) 따로 캐시한다.
"""

from __future__ import annotations

from collections.abc import Callable
from typing import Any

from langgraph.checkpoint.memory import InMemorySaver

from geoagent.agent_spec import AgentSpec, AgentSpecError
from geoagent.config import Settings
from geoagent.graph import build_graph
from geoagent.orchestrator import build_orchestrator_graph
from geoagent.registry import AgentRegistry
from geoagent.spatial_client import SpatialApiClient
from geoagent.tools import build_tools

GraphFactory = Callable[[AgentSpec], Any]
LlmFactory = Callable[[AgentSpec], Any]

RECURSION_LIMIT = 50


class AgentRuntime:
    def __init__(self, registry: AgentRegistry, graph_factory: GraphFactory, default_agent: str) -> None:
        if default_agent not in registry:
            raise AgentSpecError(f"기본 에이전트 '{default_agent}'의 정의가 없습니다. 가능한 값: {registry.names()}")
        self.registry = registry
        self.default_agent = default_agent
        self._factory = graph_factory
        self._graphs: dict[str, Any] = {}

    def resolve(self, name: str | None) -> AgentSpec:
        """이름(없으면 기본 에이전트)으로 정의를 찾는다. 없으면 `UnknownAgentError`."""
        return self.registry.get(name or self.default_agent)

    def graph(self, spec: AgentSpec) -> Any:
        if spec.name not in self._graphs:
            self._graphs[spec.name] = self._factory(spec)
        return self._graphs[spec.name]


def run_config(agent: str, session_id: str) -> dict[str, Any]:
    return {"configurable": {"thread_id": f"{agent}:{session_id}"}, "recursion_limit": RECURSION_LIMIT}


def make_graph_factory(
    registry: AgentRegistry, tools: list[Any], llm_for: LlmFactory, checkpointer: Any, fast_path: bool = False
) -> GraphFactory:
    """정의 → 그래프. 오케스트레이터면 전문 에이전트 실행기(기억 없음, 이름별 캐시)를 레지스트리에서 찾아 연결한다."""
    specialists: dict[str, Any] = {}

    def specialist_graph(spec: AgentSpec) -> Any:
        if spec.name not in specialists:
            specialists[spec.name] = build_graph(llm_for(spec), tools, spec, checkpointer=False)
        return specialists[spec.name]

    def factory(spec: AgentSpec) -> Any:
        if spec.is_orchestrator:
            return build_orchestrator_graph(
                llm_for(spec), spec, registry, specialist_graph, checkpointer=checkpointer, fast_path=fast_path
            )
        return build_graph(llm_for(spec), tools, spec, checkpointer=checkpointer)

    return factory


def build_default_runtime(settings: Settings) -> AgentRuntime:
    """실제 구성: Spring 비동기 클라이언트 + 도구 + 레지스트리 + (지연) OpenAI LLM + 메모리 체크포인터."""
    client = SpatialApiClient(settings.spatial_api_base_url, timeout=settings.spatial_api_timeout_seconds)
    tools = build_tools(client)
    registry = AgentRegistry.load(settings.agents_dir, available_tools=[t.name for t in tools])
    checkpointer = InMemorySaver()

    def llm_for(spec: AgentSpec) -> Any:
        from langchain_openai import ChatOpenAI  # 테스트에서 import 비용·키 요구를 피하려고 지연 import

        if not settings.has_openai_key:
            raise RuntimeError("OPENAI_API_KEY가 설정되지 않았습니다. 저장소 루트 .env 또는 환경변수에 넣으세요.")
        options: dict[str, Any] = {}
        effort = spec.reasoning_effort or settings.openai_reasoning_effort
        if effort:
            options["reasoning_effort"] = effort
        return ChatOpenAI(
            model=spec.model or settings.openai_model,
            api_key=settings.openai_api_key,
            timeout=60,
            max_retries=2,  # SDK 재시도(요청 단계, 0.5초·1초 간격). 그 뒤에도 일시적 오류면 llm_retry.py가 2초 뒤 한 번 더 부른다(N-1)
            stream_usage=True,  # 9일 차: 스트리밍 중에도 토큰 사용량(추론 토큰 포함)을 받아 timing 로그에 쓴다
            **options,
        )

    factory = make_graph_factory(registry, tools, llm_for, checkpointer, fast_path=settings.geoagent_fast_path)
    return AgentRuntime(registry, factory, settings.default_agent)
