"""QA 2차 결함 N-3: 숙소가 0건일 때 "자치구에 숙소 자료가 아예 없음"과 "조건에 맞는 숙소가 없음"을 구분한다.

운영에서 Sutton(숙소 0건)을 물었을 때 "필터를 완화하면 결과가 나올 수 있습니다"라고 답했다.
가짜 Spring: Sutton은 항상 0건, Camden은 902건이지만 `maxPrice`가 50 미만이면 0건.
"""

import httpx
import pytest
from langchain_core.messages import AIMessage, ToolMessage

from geoagent.config import DEFAULT_AGENTS_DIR
from geoagent.registry import AgentRegistry
from geoagent.spatial_client import SpatialApiClient
from geoagent.streaming import chat_events
from geoagent.tool_results import collect_highlights, summarize_tool_result
from geoagent.tools import EMPTY_FILTERS, EMPTY_NO_DATA, EMPTY_UNKNOWN_BOROUGH, build_tools
from tests.fakes import ScriptedChatModel, make_runtime, parse, run, tool_call
from tests.test_orchestrator import collect

CAMDEN_TOTAL = 902
ITEM = {"id": 7, "name": "Camden · 집 전체 · 침실 1개", "roomType": "ENTIRE_HOME", "priceTotal": 120.0,
        "lsoaCode": "E01000907", "lsoaName": "Camden 001A", "safetyLevel": 2, "latitude": 51.5}
WRONG_ADVICE = "완화하면 결과가 나올 수 있습니다"


class Spring:
    """`/api/accommodations/search` 목. 받은 쿼리를 기록한다."""

    def __init__(self, probe_status: int = 200) -> None:
        self.queries: list[dict[str, str]] = []
        self.probe_status = probe_status

    def __call__(self, request: httpx.Request) -> httpx.Response:
        if request.url.path != "/api/accommodations/search":
            return httpx.Response(404, json={"status": 404, "error": "Not Found"})
        query = dict(request.url.params)
        self.queries.append(query)
        if len(self.queries) > 1 and self.probe_status != 200:
            return httpx.Response(self.probe_status, text="boom")
        borough = query.get("borough", "").lower()
        if query.get("lsoaCode") == "E01000001":  # 숙소가 없는 LSOA
            total = 0
        elif borough == "camden":
            total = 0 if float(query.get("maxPrice", 1e9)) < 50 else CAMDEN_TOTAL
        elif borough:
            total = 0  # Sutton 등 숙소 자료가 없는 자치구, 목록에 없는 이름
        else:
            total = 9993
        return httpx.Response(200, json={
            "total": total, "page": 0, "size": int(query.get("size", 5)), "hasNext": total > 1,
            "items": [ITEM] if total else [],
        })


def search(args, spring=None):
    spring = spring or Spring()
    client = SpatialApiClient("http://spring.test", transport=httpx.MockTransport(spring))
    try:
        tool = {t.name: t for t in build_tools(client)}["search_accommodations"]
        return parse(run(tool.ainvoke(args))), spring.queries
    finally:
        run(client.aclose())


# ---- 도구 결과 --------------------------------------------------------------------------


def test_borough_without_any_accommodation_data_is_marked_as_no_data():
    result, queries = search({"borough": "Sutton", "size": 3})
    data = result["data"]
    assert result["ok"] is True and data["total"] == 0 and data["items"] == []
    assert data["emptyReason"] == EMPTY_NO_DATA and data["boroughTotal"] == 0
    assert "Sutton 자치구에는 숙소 자료가 한 건도 없습니다" in data["note"] and "숙소 자료가 없는 지역" in data["note"]
    assert WRONG_ADVICE not in data["note"]
    assert queries == [{"borough": "Sutton", "size": "3"}]  # 다른 조건이 없으면 확인 요청을 더 보내지 않는다


@pytest.mark.parametrize("args", [
    {"borough": "Sutton", "maxPrice": 100},
    {"borough": "Sutton", "roomType": "ENTIRE_HOME", "guests": 2, "sort": "PRICE_ASC"},
    {"borough": "sutton", "superhostOnly": True},  # 소문자도 같은 자치구로 본다(Spring도 대소문자를 가리지 않는다)
    {"borough": " Sutton ", "lsoaCode": "E01004016"},
])
def test_no_data_borough_with_filters_is_confirmed_by_a_borough_only_query(args):
    """조건이 함께 있으면 자치구만으로 한 번 더 물어 "조건 때문"인지 "자료가 없음"인지 확인한다."""
    result, queries = search(args)
    data = result["data"]
    assert data["emptyReason"] == EMPTY_NO_DATA and data["boroughTotal"] == 0
    assert "Sutton 자치구" in data["note"] and WRONG_ADVICE not in data["note"]
    assert len(queries) == 2 and queries[1] == {"borough": args["borough"].strip(), "size": "1"}


def test_filters_that_match_nothing_are_marked_as_filter_miss():
    result, queries = search({"borough": "Camden", "maxPrice": 10})
    data = result["data"]
    assert data["total"] == 0 and data["emptyReason"] == EMPTY_FILTERS and data["boroughTotal"] == CAMDEN_TOTAL
    assert f"숙소 자료가 {CAMDEN_TOTAL}건 있지만" in data["note"] and WRONG_ADVICE in data["note"]
    assert "숙소 자료가 없는 지역" not in data["note"]
    assert queries[1] == {"borough": "Camden", "size": "1"}


def test_unknown_borough_name_is_not_reported_as_no_data():
    result, queries = search({"borough": "Suton"})
    data = result["data"]
    assert data["emptyReason"] == EMPTY_UNKNOWN_BOROUGH and "boroughTotal" not in data
    assert "'Suton'" in data["note"] and "자료가 없는 지역" not in data["note"]
    assert len(queries) == 1


@pytest.mark.parametrize("args", [
    {"borough": "Camden"},  # 결과가 있음
    {"borough": "Camden", "maxPrice": 100},
    {"maxPrice": 100},  # 자치구를 지정하지 않음
    {"lsoaCode": "E01000001"},  # 자치구 없이 0건
    {},
])
def test_other_results_are_unchanged_and_cost_one_request(args):
    result, queries = search(args)
    assert result["ok"] is True and len(queries) == 1
    assert "emptyReason" not in result["data"] and "note" not in result["data"] and "boroughTotal" not in result["data"]


@pytest.mark.parametrize("status", [500, 404, 400])
def test_failed_confirmation_query_leaves_the_result_as_it_was(status):
    result, queries = search({"borough": "Sutton", "maxPrice": 100}, Spring(probe_status=status))
    assert result == {"ok": True, "data": {"total": 0, "page": 0, "size": 5, "hasNext": False, "items": []}}
    assert len(queries) == 2


def test_error_results_are_passed_through():
    def bad_request(request: httpx.Request) -> httpx.Response:
        return httpx.Response(400, json={"message": "최소 가격이 최대 가격보다 클 수 없습니다."})

    client = SpatialApiClient("http://spring.test", transport=httpx.MockTransport(bad_request))
    try:
        tool = {t.name: t for t in build_tools(client)}["search_accommodations"]
        result = parse(run(tool.ainvoke({"borough": "Sutton", "minPrice": 500, "maxPrice": 100})))
    finally:
        run(client.aclose())
    assert result["ok"] is False and result["error"] == "invalid_parameters"


# ---- 화면 요약·지도 강조 ------------------------------------------------------------------


def test_tool_end_summary_tells_the_two_cases_apart():
    def content(args):
        import json
        return json.dumps(search(args)[0], ensure_ascii=False)

    assert summarize_tool_result("search_accommodations", content({"borough": "Sutton"})) == {
        "ok": True, "summary": "숙소 자료가 없는 자치구"}
    assert summarize_tool_result("search_accommodations", content({"borough": "Camden", "maxPrice": 10})) == {
        "ok": True, "summary": "조건에 맞는 숙소 없음"}
    lsoa_codes, boroughs = [], []
    collect_highlights("search_accommodations", {"borough": "Sutton"}, content({"borough": "Sutton"}), lsoa_codes, boroughs)
    assert (lsoa_codes, boroughs) == ([], [])  # 강조할 것이 없다


# ---- 지침 ------------------------------------------------------------------------------


def test_agent_guidelines_separate_no_data_from_filter_miss():
    registry = AgentRegistry.load(DEFAULT_AGENTS_DIR, available_tools=[
        "get_indicator_definitions", "search_lsoas", "get_lsoa_detail", "summarize_boroughs", "search_accommodations"])
    accommodation = registry.get("accommodation-agent").system_prompt
    for phrase in ("`emptyReason`", "`no_accommodation_data`", "`no_match_for_filters`", "`unknown_borough`",
                   "숙소 자료가 없는 지역입니다", "같은 자치구로 다시 검색하지 않는다"):
        assert phrase in accommodation, phrase
    # 전의 지침("0개면 가격 조건을 완화해서 한 번 더")은 조건 때문인 경우로만 남는다
    assert "가격 조건 때문에 결과가 0개면 가격 조건을 완화해서 한 번 더 찾는다." not in accommodation
    geo = registry.get("geo-agent").system_prompt
    assert "`no_accommodation_data`" in geo and "숙소 자료가 없는 지역입니다" in geo


def test_tool_description_explains_empty_reason():
    client = SpatialApiClient("http://spring.test", transport=httpx.MockTransport(Spring()))
    try:
        description = {t.name: t for t in build_tools(client)}["search_accommodations"].description
    finally:
        run(client.aclose())
    assert "no_accommodation_data" in description and "no_match_for_filters" in description


# ---- 숙소 에이전트까지 (Q30과 같은 흐름) ---------------------------------------------------


def test_accommodation_agent_receives_the_no_data_reason_for_sutton():
    """숙소 에이전트 LLM이 답을 쓸 때 읽는 도구 결과에 "자료가 없는 자치구"가 들어 있고, 화면 단계에도 그렇게 보인다."""
    spring = Spring()
    accommodation = ScriptedChatModel(responses=[
        tool_call("search_accommodations", {"borough": "Sutton", "size": 3}, "a1"),
        AIMessage(content="Sutton은 숙소 자료가 없는 지역입니다."),
    ])
    llms = {"orchestrator": ScriptedChatModel(responses=[]), "safety-agent": ScriptedChatModel(responses=[]),
            "accommodation-agent": accommodation}
    runtime, spatial = make_runtime(llms, handler=spring, default_agent="orchestrator", fast_path=True)
    try:
        graph = runtime.graph(runtime.resolve(None))
        events = run(collect(chat_events(graph, "orchestrator", "n3", "Sutton 숙소 3개 보여줘")))
    finally:
        run(spatial.aclose())

    [tool_end] = [d for n, d in events if n == "tool_end"]
    assert tool_end["ok"] is True and tool_end["summary"] == "숙소 자료가 없는 자치구"
    [seen] = [parse(m.content) for m in accommodation.calls[1] if isinstance(m, ToolMessage)]
    assert seen["data"]["emptyReason"] == EMPTY_NO_DATA and "숙소 자료가 없는 지역" in seen["data"]["note"]
    done = events[-1][1]
    assert done["answer"] == "Sutton은 숙소 자료가 없는 지역입니다." and done["boroughs"] == [] and done["lsoa_codes"] == []
    assert len(spring.queries) == 1
