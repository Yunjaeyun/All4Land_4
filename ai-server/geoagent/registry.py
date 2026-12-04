"""에이전트 레지스트리: `agents/` 아래 폴더를 모두 읽어 이름으로 찾는다.

- 폴더 하나 = 에이전트 하나 (`agent.yaml` + `SOUL.md`). `.`이나 `_`로 시작하는 폴더는 건너뛴다.
- 하나라도 정의가 잘못되면 시작 때 `AgentSpecError`로 멈춘다(잘못된 에이전트가 조용히 빠지는 일을 막는다).
- 6일 차: 오케스트레이터는 이 레지스트리에서 숙소·치안 에이전트를 이름으로 찾아 부른다.
  모두 읽은 뒤 `delegates`를 확인한다: 있는 에이전트여야 하고, 위임받는 쪽은 오케스트레이터가 아니어야 한다
  (위임 깊이 1 — 전문 에이전트는 다시 위임하지 못하므로 위임이 끝없이 이어질 수 없다).
"""

from __future__ import annotations

from collections.abc import Iterator
from pathlib import Path

from geoagent.agent_spec import AgentSpec, AgentSpecError, load_agent_dir


class UnknownAgentError(KeyError):
    def __init__(self, name: str, available: list[str]) -> None:
        super().__init__(name)
        self.name = name
        self.available = available

    def __str__(self) -> str:
        return f"알 수 없는 에이전트: '{self.name}'. 가능한 값: {self.available}"


class AgentRegistry:
    def __init__(self, specs: list[AgentSpec]) -> None:
        self._specs: dict[str, AgentSpec] = {}
        for spec in specs:
            if spec.name in self._specs:
                raise AgentSpecError(f"에이전트 이름 '{spec.name}'이 중복됩니다.")
            self._specs[spec.name] = spec
        for spec in self._specs.values():
            for target in spec.delegates:
                if target not in self._specs:
                    raise AgentSpecError(
                        f"에이전트 '{spec.name}': 위임 대상 '{target}'의 정의가 없습니다. 가능한 값: {self.names()}"
                    )
                if self._specs[target].is_orchestrator:
                    raise AgentSpecError(
                        f"에이전트 '{spec.name}': '{target}'도 오케스트레이터라 위임할 수 없습니다 (위임 깊이는 1단계)."
                    )

    @classmethod
    def load(cls, agents_dir: Path, available_tools: list[str] | None = None) -> AgentRegistry:
        agents_dir = Path(agents_dir)
        if not agents_dir.is_dir():
            raise AgentSpecError(f"에이전트 폴더가 없습니다: {agents_dir}")
        folders = sorted(
            p for p in agents_dir.iterdir() if p.is_dir() and not p.name.startswith((".", "_"))
        )
        if not folders:
            raise AgentSpecError(f"{agents_dir} 아래에 에이전트 정의 폴더가 없습니다.")
        return cls([load_agent_dir(folder, available_tools) for folder in folders])

    def get(self, name: str) -> AgentSpec:
        try:
            return self._specs[name]
        except KeyError:
            raise UnknownAgentError(name, self.names()) from None

    def names(self) -> list[str]:
        return list(self._specs)

    def __contains__(self, name: object) -> bool:
        return name in self._specs

    def __iter__(self) -> Iterator[AgentSpec]:
        return iter(self._specs.values())

    def __len__(self) -> int:
        return len(self._specs)
