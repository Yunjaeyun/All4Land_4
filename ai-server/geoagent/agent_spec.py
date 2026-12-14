"""에이전트 정의 폴더(`agents/<name>/`) 로더.

Orca의 에이전트처럼 **에이전트 하나 = 폴더 하나**다.

    agents/geo-agent/
    ├── agent.yaml   기계가 읽는 설정: name, display_name, role, tools(도구 → 진행 문구), max_tool_calls, model(선택)
    └── SOUL.md      시스템 프롬프트: 존재 이유 한 문장 + `## How I work` + `## Never`

SOUL.md의 `{name}`, `{display_name}`, `{role}`, `{tools}`, `{max_tool_calls}`, `{max_delegations}`, `{max_rounds}`는 agent.yaml 값으로 채운다.

6일 차: **오케스트레이터**는 `tools` 대신 `delegates`(일을 맡길 전문 에이전트 이름 목록)를 가진다.
오케스트레이터는 Spring 도구를 직접 부르지 않고 위임만 한다. `max_tool_calls`는 한 질문에서 전문 에이전트들이
부르는 도구 호출의 **합계** 한도가 되고, `max_delegations`(위임 횟수)·`max_rounds`(위임 왕복 횟수)로 무한 위임을 막는다.
SOUL.md의 `{delegates}`는 다른 에이전트 정의가 필요하므로 그래프를 만들 때 채운다(`orchestrator.py`).
정의가 잘못되면(파일·필수값 누락, 없는 도구, 필수 섹션 누락) `AgentSpecError`로 이유를 분명히 알린다.
"""

from __future__ import annotations

import re
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

import yaml

AGENT_FILE = "agent.yaml"
SOUL_FILE = "SOUL.md"
REQUIRED_KEYS = ("name", "display_name", "role")
REQUIRED_SOUL_SECTIONS = ("## How I work", "## Never")
NAME_PATTERN = re.compile(r"^[a-z][a-z0-9-]*$")
DEFAULT_TOOL_LABEL = "도구 실행 중"
# 9일 차: OpenAI 추론 모델(gpt-5 계열)의 reasoning_effort. 낮을수록 빠르고 싸다.
# 2026-12-14: Responses API의 reasoning.effort 값. 모델마다 받는 값이 다르다(minimal은 옛 gpt-5 계열,
# none·xhigh는 gpt-5.1 이후 계열). 모델이 받지 않는 값이면 OpenAI가 400을 낸다. 지금 정의들은 모두 low를 쓴다.
REASONING_EFFORTS = ("none", "minimal", "low", "medium", "high", "xhigh")


@dataclass(frozen=True)
class AgentSpec:
    name: str
    display_name: str
    role: str
    system_prompt: str
    tools: list[str] = field(default_factory=list)
    tool_labels: dict[str, str] = field(default_factory=dict)
    max_tool_calls: int = 8
    model: str | None = None
    reasoning_effort: str | None = None  # 9일 차: 없으면 OPENAI_REASONING_EFFORT, 그것도 없으면 모델 기본값
    language: str = "ko"
    # 오케스트레이터 전용 (6일 차). 비어 있으면 도구를 직접 쓰는 일반(전문) 에이전트다.
    delegates: list[str] = field(default_factory=list)
    max_delegations: int = 4
    max_rounds: int = 2
    # 9일 차: 빠른 경로 규칙 {전문 에이전트: [키워드, ...]}. 질문이 한 에이전트의 키워드에만 걸리면
    # 오케스트레이터 LLM(위임 결정·통합)을 건너뛰고 그 에이전트가 바로 답한다. 둘 다 걸리거나 아무것도 안 걸리면 보통 경로.
    fast_routes: dict[str, list[str]] = field(default_factory=dict)

    @property
    def is_orchestrator(self) -> bool:
        return bool(self.delegates)

    def label_for(self, tool_name: str) -> str:
        """SSE `tool_start`에 실을 한국어 진행 문구."""
        return self.tool_labels.get(tool_name, DEFAULT_TOOL_LABEL)

    def summary(self) -> dict[str, Any]:
        """`GET /agents`에 내보내는 공개 정보 (프롬프트 본문은 내보내지 않는다)."""
        info: dict[str, Any] = {
            "name": self.name,
            "display_name": self.display_name,
            "role": self.role,
            "tools": list(self.tools),
        }
        if self.delegates:
            info["delegates"] = list(self.delegates)
        return info


class AgentSpecError(ValueError):
    pass


def load_agent_dir(directory: Path, available_tools: list[str] | None = None) -> AgentSpec:
    """`agents/<name>/` 폴더 하나를 읽어 검증된 `AgentSpec`을 돌려준다."""
    directory = Path(directory)
    where = f"에이전트 정의 '{directory.name}'"
    meta = _read_yaml(directory / AGENT_FILE, where)
    soul_path = directory / SOUL_FILE
    if not soul_path.is_file():
        raise AgentSpecError(f"{where}: {SOUL_FILE} 파일이 없습니다 ({soul_path}).")
    soul = soul_path.read_text(encoding="utf-8")

    missing = [key for key in REQUIRED_KEYS if not meta.get(key)]
    if missing:
        raise AgentSpecError(f"{where}: {AGENT_FILE}에 필수값 {missing}이(가) 없습니다.")

    name = str(meta["name"])
    if not NAME_PATTERN.match(name):
        raise AgentSpecError(f"{where}: name '{name}'은 소문자·숫자·하이픈만 쓸 수 있습니다 (예: geo-agent).")
    if name != directory.name:
        raise AgentSpecError(f"{where}: name '{name}'과 폴더 이름 '{directory.name}'이 다릅니다. 같게 맞추세요.")

    has_tools, has_delegates = meta.get("tools") is not None, meta.get("delegates") is not None
    if has_tools and has_delegates:
        raise AgentSpecError(f"{where}: tools와 delegates를 함께 쓸 수 없습니다. 오케스트레이터는 위임만 합니다.")
    if not has_tools and not has_delegates:
        raise AgentSpecError(f"{where}: {AGENT_FILE}에 필수값 tools(또는 오케스트레이터면 delegates)가 없습니다.")
    fast_routes: dict[str, list[str]] = {}
    if has_delegates:
        tools, labels = [], {}
        delegates = _parse_delegates(meta["delegates"], name, where)
        fast_routes = _parse_fast_routes(meta.get("fast_routes"), delegates, where)
    else:
        if meta.get("fast_routes") is not None:
            raise AgentSpecError(f"{where}: fast_routes는 오케스트레이터(delegates가 있는 정의)만 쓸 수 있습니다.")
        tools, labels = _parse_tools(meta["tools"], where)
        delegates = []
    if available_tools is not None:
        unknown = sorted(set(tools) - set(available_tools))
        if unknown:
            raise AgentSpecError(f"{where}: 알 수 없는 도구 {unknown}. 가능한 값: {sorted(available_tools)}")

    max_tool_calls = _positive_int(meta, "max_tool_calls", 8, where)
    max_delegations = _positive_int(meta, "max_delegations", 4, where)
    max_rounds = _positive_int(meta, "max_rounds", 2, where)

    absent = [section for section in REQUIRED_SOUL_SECTIONS if section not in soul]
    if absent:
        raise AgentSpecError(f"{where}: {SOUL_FILE}에 필수 섹션 {absent}이(가) 없습니다.")

    model = meta.get("model")
    effort = meta.get("reasoning_effort")
    if effort is not None and str(effort) not in REASONING_EFFORTS:
        raise AgentSpecError(f"{where}: reasoning_effort는 {list(REASONING_EFFORTS)} 중 하나여야 합니다.")
    prompt = (
        soul.strip()
        .replace("{name}", name)
        .replace("{display_name}", str(meta["display_name"]))
        .replace("{role}", str(meta["role"]))
        .replace("{tools}", ", ".join(f"`{t}`" for t in tools))
        .replace("{max_tool_calls}", str(max_tool_calls))
        .replace("{max_delegations}", str(max_delegations))
        .replace("{max_rounds}", str(max_rounds))
    )
    return AgentSpec(
        name=name,
        display_name=str(meta["display_name"]),
        role=str(meta["role"]),
        system_prompt=prompt,
        tools=tools,
        tool_labels=labels,
        max_tool_calls=max_tool_calls,
        model=str(model) if model else None,
        reasoning_effort=str(effort) if effort is not None else None,
        language=str(meta.get("language", "ko")),
        delegates=delegates,
        max_delegations=max_delegations,
        max_rounds=max_rounds,
        fast_routes=fast_routes,
    )


def _positive_int(meta: dict[str, Any], key: str, default: int, where: str) -> int:
    try:
        value = int(meta.get(key, default))
    except (TypeError, ValueError) as exc:
        raise AgentSpecError(f"{where}: {key}는 정수여야 합니다.") from exc
    if value < 1:
        raise AgentSpecError(f"{where}: {key}는 1 이상이어야 합니다.")
    return value


def _parse_delegates(raw: Any, name: str, where: str) -> list[str]:
    """`delegates`는 전문 에이전트 이름 목록. 실제로 있는지·깊이 규칙은 레지스트리가 모두 읽은 뒤 확인한다."""
    if not isinstance(raw, list) or not raw:
        raise AgentSpecError(f"{where}: delegates는 비어 있지 않은 에이전트 이름 목록이어야 합니다.")
    delegates = [str(d) for d in raw]
    if name in delegates:
        raise AgentSpecError(f"{where}: 자기 자신에게 위임할 수 없습니다.")
    if len(set(delegates)) != len(delegates):
        raise AgentSpecError(f"{where}: delegates에 같은 이름이 두 번 있습니다.")
    return delegates


def _parse_fast_routes(raw: Any, delegates: list[str], where: str) -> dict[str, list[str]]:
    """`fast_routes`: {위임 대상 이름: 키워드 목록}. 없으면 빠른 경로를 쓰지 않는다."""
    if raw is None:
        return {}
    if not isinstance(raw, dict):
        raise AgentSpecError(f"{where}: fast_routes는 '에이전트 이름: 키워드 목록' 매핑이어야 합니다.")
    routes: dict[str, list[str]] = {}
    for agent, words in raw.items():
        if str(agent) not in delegates:
            raise AgentSpecError(f"{where}: fast_routes의 '{agent}'는 delegates에 없습니다. 가능한 값: {delegates}")
        if not isinstance(words, list) or not all(isinstance(w, str) and w.strip() for w in words) or not words:
            raise AgentSpecError(f"{where}: fast_routes.{agent}는 비어 있지 않은 키워드 목록이어야 합니다.")
        routes[str(agent)] = [w.strip().lower() for w in words]
    return routes


def _read_yaml(path: Path, where: str) -> dict[str, Any]:
    if not path.is_file():
        raise AgentSpecError(f"{where}: {AGENT_FILE} 파일이 없습니다 ({path}).")
    try:
        meta = yaml.safe_load(path.read_text(encoding="utf-8")) or {}
    except yaml.YAMLError as exc:
        raise AgentSpecError(f"{where}: {AGENT_FILE}의 YAML 형식이 잘못되었습니다: {exc}") from exc
    if not isinstance(meta, dict):
        raise AgentSpecError(f"{where}: {AGENT_FILE}은 키: 값 형태여야 합니다.")
    return meta


def _parse_tools(raw: Any, where: str) -> tuple[list[str], dict[str, str]]:
    """`tools`는 {도구: 진행 문구} 매핑(권장) 또는 도구 이름 목록(문구는 기본값)."""
    if isinstance(raw, dict):
        tools = [str(name) for name in raw]
        labels = {str(name): str(label) for name, label in raw.items() if label}
    elif isinstance(raw, list):
        tools = [str(name) for name in raw]
        labels = {}
    else:
        raise AgentSpecError(f"{where}: tools는 '도구: 진행 문구' 매핑이나 도구 이름 목록이어야 합니다.")
    if not tools:
        raise AgentSpecError(f"{where}: tools가 비어 있습니다.")
    return tools, labels
