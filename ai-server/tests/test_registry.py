"""에이전트 정의 폴더 로더 + 레지스트리: 정상 정의와 잘못된 정의."""

import pytest

from geoagent.agent_spec import DEFAULT_TOOL_LABEL, AgentSpecError, load_agent_dir
from geoagent.config import DEFAULT_AGENTS_DIR
from geoagent.registry import AgentRegistry, UnknownAgentError
from geoagent.runtime import AgentRuntime

TOOLS = ["get_indicator_definitions", "search_lsoas", "get_lsoa_detail", "summarize_boroughs", "search_accommodations"]

GOOD_YAML = """name: {name}
display_name: Test Agent
role: 테스트 도우미
max_tool_calls: 3
model: gpt-test
tools:
  search_lsoas: 동네 찾는 중
  get_lsoa_detail:
"""
GOOD_SOUL = """# {display_name}

나는 {role}다.

## How I work
- 도구: {tools}, 최대 {max_tool_calls}번

## Never
- 추측
"""


def make_agent(root, name="test-agent", yaml_text=GOOD_YAML, soul=GOOD_SOUL):
    folder = root / name
    folder.mkdir(parents=True)
    if yaml_text is not None:
        (folder / "agent.yaml").write_text(yaml_text.replace("{name}", name), encoding="utf-8")
    if soul is not None:
        (folder / "SOUL.md").write_text(soul, encoding="utf-8")
    return folder


def test_real_geo_agent_definition():
    spec = load_agent_dir(DEFAULT_AGENTS_DIR / "geo-agent", available_tools=TOOLS)
    assert (spec.name, spec.display_name, spec.max_tool_calls, spec.model) == ("geo-agent", "GeoAgent", 8, None)
    assert spec.tools == TOOLS
    assert spec.label_for("search_lsoas") == "동네 조건 비교 중"
    assert spec.label_for("summarize_boroughs") == "자치구 치안·녹지 비교 중"
    assert "{" not in spec.system_prompt
    assert spec.system_prompt.startswith("# GeoAgent")
    for phrase in ("## How I work", "## Never", "한국어", "기록된 사건 기준", "720", "추측하지 않는다",
                   "안전을 보장하지 않는다", "최대 8번", "`search_accommodations`"):
        assert phrase in spec.system_prompt


def test_loads_folder_and_renders_placeholders(tmp_path):
    spec = load_agent_dir(make_agent(tmp_path), available_tools=TOOLS)
    assert spec.name == "test-agent"
    assert spec.model == "gpt-test"
    assert spec.tools == ["search_lsoas", "get_lsoa_detail"]
    assert spec.label_for("search_lsoas") == "동네 찾는 중"
    assert spec.label_for("get_lsoa_detail") == DEFAULT_TOOL_LABEL  # 문구를 비워 두면 기본 문구
    assert "# Test Agent" in spec.system_prompt
    assert "나는 테스트 도우미다." in spec.system_prompt
    assert "`search_lsoas`, `get_lsoa_detail`, 최대 3번" in spec.system_prompt
    assert spec.summary() == {"name": "test-agent", "display_name": "Test Agent", "role": "테스트 도우미",
                              "tools": ["search_lsoas", "get_lsoa_detail"]}


def test_tools_as_plain_list(tmp_path):
    yaml_text = "name: {name}\ndisplay_name: T\nrole: r\ntools: [search_lsoas]\n"
    spec = load_agent_dir(make_agent(tmp_path, yaml_text=yaml_text), available_tools=TOOLS)
    assert spec.tools == ["search_lsoas"] and spec.label_for("search_lsoas") == DEFAULT_TOOL_LABEL


@pytest.mark.parametrize(
    ("yaml_text", "soul", "match"),
    [
        (GOOD_YAML.replace("search_lsoas:", "drop_tables:"), GOOD_SOUL, "알 수 없는 도구.*drop_tables"),
        (GOOD_YAML.replace("display_name: Test Agent\n", ""), GOOD_SOUL, "display_name"),
        (GOOD_YAML.replace("role: 테스트 도우미\n", ""), GOOD_SOUL, "role"),
        ("name: {name}\ndisplay_name: T\nrole: r\ntools: []\n", GOOD_SOUL, "tools"),
        ("name: {name}\ndisplay_name: T\nrole: r\ntools: search_lsoas\n", GOOD_SOUL, "tools는"),
        (GOOD_YAML.replace("max_tool_calls: 3", "max_tool_calls: 0"), GOOD_SOUL, "max_tool_calls"),
        (GOOD_YAML.replace("max_tool_calls: 3", "max_tool_calls: many"), GOOD_SOUL, "정수"),
        ("name: {name}\n  bad: [yaml\n", GOOD_SOUL, "YAML"),
        (GOOD_YAML, GOOD_SOUL.replace("## Never\n- 추측\n", ""), "## Never"),
        (None, GOOD_SOUL, "agent.yaml 파일이 없습니다"),
        (GOOD_YAML, None, "SOUL.md 파일이 없습니다"),
    ],
    ids=["unknown-tool", "no-display-name", "no-role", "empty-tools", "tools-not-list", "zero-limit",
         "limit-not-int", "broken-yaml", "no-never-section", "no-agent-yaml", "no-soul"],
)
def test_invalid_definitions_are_rejected(tmp_path, yaml_text, soul, match):
    folder = make_agent(tmp_path, yaml_text=yaml_text, soul=soul)
    with pytest.raises(AgentSpecError, match=match):
        load_agent_dir(folder, available_tools=TOOLS)


def test_name_must_match_folder_and_be_kebab_case(tmp_path):
    folder = make_agent(tmp_path, name="test-agent", yaml_text=GOOD_YAML.replace("{name}", "other-agent"))
    with pytest.raises(AgentSpecError, match="폴더 이름"):
        load_agent_dir(folder, available_tools=TOOLS)
    folder = make_agent(tmp_path, name="Bad_Name")
    with pytest.raises(AgentSpecError, match="소문자"):
        load_agent_dir(folder, available_tools=TOOLS)


def test_registry_loads_all_folders_and_finds_by_name(tmp_path):
    make_agent(tmp_path, "b-agent")
    make_agent(tmp_path, "a-agent")
    (tmp_path / "_drafts").mkdir()  # _ 로 시작하는 폴더는 건너뛴다
    (tmp_path / "notes.txt").write_text("not an agent", encoding="utf-8")

    registry = AgentRegistry.load(tmp_path, available_tools=TOOLS)

    assert registry.names() == ["a-agent", "b-agent"]
    assert registry.get("b-agent").name == "b-agent"
    assert "a-agent" in registry and len(registry) == 2
    with pytest.raises(UnknownAgentError, match="가능한 값"):
        registry.get("nope")


def test_registry_fails_fast_on_any_bad_definition(tmp_path):
    make_agent(tmp_path, "good-agent")
    make_agent(tmp_path, "bad-agent", soul="# X\n## How I work\n")
    with pytest.raises(AgentSpecError, match="bad-agent"):
        AgentRegistry.load(tmp_path, available_tools=TOOLS)


def test_registry_requires_existing_non_empty_dir(tmp_path):
    with pytest.raises(AgentSpecError, match="없습니다"):
        AgentRegistry.load(tmp_path / "missing")
    with pytest.raises(AgentSpecError, match="정의 폴더가 없습니다"):
        AgentRegistry.load(tmp_path)


def test_runtime_requires_default_agent_and_caches_graphs(tmp_path):
    make_agent(tmp_path, "test-agent")
    registry = AgentRegistry.load(tmp_path, available_tools=TOOLS)
    with pytest.raises(AgentSpecError, match="기본 에이전트"):
        AgentRuntime(registry, lambda spec: object(), "geo-agent")

    built = []
    runtime = AgentRuntime(registry, lambda spec: built.append(spec.name) or object(), "test-agent")
    spec = runtime.resolve(None)
    assert spec.name == "test-agent"
    assert runtime.graph(spec) is runtime.graph(spec)
    assert built == ["test-agent"]


# ---- 6일 차: 오케스트레이터 + 전문 에이전트 ------------------------------------------

ORCH_YAML = """name: {name}
display_name: Orch
role: 조율자
delegates: [test-agent]
max_delegations: 3
max_rounds: 1
max_tool_calls: 6
"""
ORCH_SOUL = "# {display_name}\n{delegates}\n최대 {max_rounds}번, {max_delegations}번\n## How I work\n- 위임\n## Never\n- 추측\n"


def test_real_registry_loads_orchestrator_and_two_specialists():
    registry = AgentRegistry.load(DEFAULT_AGENTS_DIR, available_tools=TOOLS)
    assert registry.names() == ["accommodation-agent", "geo-agent", "orchestrator", "safety-agent"]

    orchestrator = registry.get("orchestrator")
    assert orchestrator.is_orchestrator and orchestrator.tools == []
    assert orchestrator.delegates == ["safety-agent", "accommodation-agent"]
    assert (orchestrator.max_delegations, orchestrator.max_rounds, orchestrator.max_tool_calls) == (4, 2, 10)
    assert "{delegates}" in orchestrator.system_prompt  # 다른 정의가 필요해서 그래프를 만들 때 채운다
    assert "최대 2번" in orchestrator.system_prompt and "{max_rounds}" not in orchestrator.system_prompt
    assert orchestrator.summary()["delegates"] == ["safety-agent", "accommodation-agent"]

    safety = registry.get("safety-agent")
    assert not safety.is_orchestrator
    assert safety.tools == ["summarize_boroughs", "search_lsoas", "get_lsoa_detail", "get_indicator_definitions"]
    assert safety.label_for("summarize_boroughs") == "자치구 비교 중"
    accommodation = registry.get("accommodation-agent")
    assert accommodation.tools == ["search_accommodations", "search_lsoas", "get_lsoa_detail"]
    assert "summarize_boroughs" not in accommodation.tools  # 치안 비교는 맡지 않는다
    for spec, phrases in (
        (safety, ("## Never", "범위 밖을 판단하지 않는다", "추측하지 않는다", "안전을 보장하지 않는다", "숙소 에이전트의 일", "최대 5번")),
        (accommodation, ("## Never", "범위 밖을 판단하지 않는다", "추측하지 않는다", "치안 에이전트의 일", "720")),
        (orchestrator, ("## Never", "추측하지 않는다", "delegate_task", "확인하지 못했습니다")),
    ):
        for phrase in phrases:
            assert phrase in spec.system_prompt, (spec.name, phrase)
    assert "delegates" not in registry.get("geo-agent").summary()  # 일반 에이전트 정보는 3일 차와 같다


def test_orchestrator_definition_rules(tmp_path):
    make_agent(tmp_path, "test-agent")
    make_agent(tmp_path, "orch", yaml_text=ORCH_YAML, soul=ORCH_SOUL)
    registry = AgentRegistry.load(tmp_path, available_tools=TOOLS)
    orch = registry.get("orch")
    assert orch.is_orchestrator and orch.delegates == ["test-agent"]
    assert (orch.max_delegations, orch.max_rounds, orch.max_tool_calls) == (3, 1, 6)
    assert "최대 1번, 3번" in orch.system_prompt


@pytest.mark.parametrize(
    ("yaml_text", "match"),
    [
        (ORCH_YAML + "tools: [search_lsoas]\n", "함께 쓸 수 없습니다"),
        (ORCH_YAML.replace("delegates: [test-agent]", "delegates: []"), "비어 있지 않은"),
        (ORCH_YAML.replace("delegates: [test-agent]", "delegates: [orch]"), "자기 자신"),
        (ORCH_YAML.replace("delegates: [test-agent]", "delegates: [test-agent, test-agent]"), "두 번"),
        (ORCH_YAML.replace("max_rounds: 1", "max_rounds: 0"), "max_rounds"),
        ("name: {name}\ndisplay_name: O\nrole: r\n", "tools"),
    ],
    ids=["tools-and-delegates", "empty-delegates", "self", "duplicate", "zero-rounds", "neither"],
)
def test_invalid_orchestrator_definitions(tmp_path, yaml_text, match):
    folder = make_agent(tmp_path, "orch", yaml_text=yaml_text, soul=ORCH_SOUL)
    with pytest.raises(AgentSpecError, match=match):
        load_agent_dir(folder, available_tools=TOOLS)


def test_registry_checks_delegate_targets_and_depth(tmp_path):
    make_agent(tmp_path, "orch", yaml_text=ORCH_YAML.replace("[test-agent]", "[missing-agent]"), soul=ORCH_SOUL)
    with pytest.raises(AgentSpecError, match="missing-agent"):
        AgentRegistry.load(tmp_path, available_tools=TOOLS)

    nested = tmp_path / "nested"
    make_agent(nested, "test-agent")
    make_agent(nested, "orch", yaml_text=ORCH_YAML, soul=ORCH_SOUL)
    make_agent(nested, "boss", yaml_text=ORCH_YAML.replace("[test-agent]", "[orch]"), soul=ORCH_SOUL)
    with pytest.raises(AgentSpecError, match="위임 깊이"):  # 오케스트레이터에게 위임 금지 → 무한 위임 불가
        AgentRegistry.load(nested, available_tools=TOOLS)
