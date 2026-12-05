"""도구 ↔ Spring API: 정상·400·404·연결 실패. 네트워크 없이 respx로 목."""

import httpx
import pytest
import respx

from geoagent.spatial_client import SpatialApiClient
from geoagent.tools import build_tools
from tests.fakes import LSOA_SEARCH_RESPONSE, parse, run

BASE = "http://spring.test"


def run_tool(tools, name, args):
    return run(tools[name].ainvoke(args))


@pytest.fixture
def tools():
    client = SpatialApiClient(BASE, timeout=2)
    yield {t.name: t for t in build_tools(client)}
    run(client.aclose())


def test_tool_names_and_schemas(tools):
    assert set(tools) == {
        "get_indicator_definitions", "search_lsoas", "get_lsoa_detail",
        "summarize_boroughs", "search_accommodations",
    }
    for tool in tools.values():
        assert len(tool.description) > 30
    sort_schema = tools["search_lsoas"].args["sort"]
    enum = sort_schema["anyOf"][0]["enum"]
    assert enum == ["crimeRate", "medianPrice", "populationDensity", "greenspacePercent"]


@respx.mock
def test_search_lsoas_success_sends_clean_params(tools):
    route = respx.get(f"{BASE}/api/agent/lsoas").mock(return_value=httpx.Response(200, json=LSOA_SEARCH_RESPONSE))

    result = parse(run_tool(tools, "search_lsoas", 
        {"borough": ["Camden", "Islington"], "maxSafetyLevel": 2, "hasPrice": True, "sort": "greenspacePercent"}
    ))

    assert result["ok"] is True
    assert result["data"]["items"][0]["lsoaCode"] == "E01004016"
    params = dict(route.calls.last.request.url.params)
    assert params == {"borough": "Camden,Islington", "maxSafetyLevel": "2", "hasPrice": "true", "sort": "greenspacePercent"}


@respx.mock
def test_indicators_success(tools):
    respx.get(f"{BASE}/api/agent/indicators").mock(
        return_value=httpx.Response(200, json=[{"key": "crimeRate", "breaks": [50.84, 73.57, 100.38, 147.06]}])
    )
    result = parse(run_tool(tools, "get_indicator_definitions", {}))
    assert result == {"ok": True, "data": [{"key": "crimeRate", "breaks": [50.84, 73.57, 100.38, 147.06]}]}


@respx.mock
def test_400_message_is_returned_not_raised(tools):
    message = "알 수 없는 자치구입니다: 'Gotham'. 가능한 값: Barking and Dagenham, Barnet"
    respx.get(f"{BASE}/api/agent/boroughs").mock(return_value=httpx.Response(400, json={"message": message}))

    result = parse(run_tool(tools, "summarize_boroughs", {"borough": ["Gotham"]}))

    assert result["ok"] is False
    assert result["error"] == "invalid_parameters"
    assert result["message"] == message
    assert "다시 호출" in result["hint"]


@respx.mock
def test_404_unknown_lsoa_is_not_found(tools):
    respx.get(f"{BASE}/api/agent/lsoas/E01999999").mock(
        return_value=httpx.Response(404, json={"message": "LSOA를 찾을 수 없습니다: E01999999"})
    )
    result = parse(run_tool(tools, "get_lsoa_detail", {"lsoaCode": " E01999999 "}))
    assert result["error"] == "not_found"
    assert "E01999999" in result["message"]


@respx.mock
def test_404_map_only_means_spatial_server_disabled(tools):
    # map-only 프로필에서는 컨트롤러가 없어 Spring 기본 404가 온다.
    respx.get(f"{BASE}/api/agent/lsoas").mock(
        return_value=httpx.Response(404, json={"timestamp": "2026-12-03T00:00:00", "status": 404, "error": "Not Found", "path": "/api/agent/lsoas"})
    )
    result = parse(run_tool(tools, "search_lsoas", {}))
    assert result["error"] == "spatial_api_disabled"
    assert "비활성" in result["message"]


@respx.mock
def test_connection_failure_is_friendly(tools):
    respx.get(f"{BASE}/api/agent/boroughs").mock(side_effect=httpx.ConnectError("refused"))
    result = parse(run_tool(tools, "summarize_boroughs", {}))
    assert result["error"] == "connection_failed"
    assert "연결할 수 없습니다" in result["message"]
    assert BASE in result["message"]


@respx.mock
def test_timeout_is_friendly(tools):
    respx.get(f"{BASE}/api/agent/indicators").mock(side_effect=httpx.ReadTimeout("slow"))
    result = parse(run_tool(tools, "get_indicator_definitions", {}))
    assert result["error"] == "connection_failed"
    assert "시간 초과" in result["message"]


@respx.mock
def test_500_is_server_error(tools):
    respx.get(f"{BASE}/api/agent/indicators").mock(return_value=httpx.Response(500, text="boom"))
    result = parse(run_tool(tools, "get_indicator_definitions", {}))
    assert result == {"ok": False, "error": "server_error", "status": 500, "message": "공간 데이터 서버 오류(HTTP 500)."}


@respx.mock
def test_search_accommodations_trims_fields_and_defaults_size(tools):
    item = {
        "id": 1234, "name": "Southwark · 개인실 · 침실 1개", "roomType": "PRIVATE_ROOM", "priceTotal": 41.5,
        "latitude": 51.45, "longitude": -0.07, "maxGuests": 2, "bedrooms": 1, "cleanlinessScore": 9.0,
        "satisfactionScore": 93.0, "isSuperhost": False, "distanceCityCenterKm": 6.1, "distanceMetroKm": 0.8,
        "dayType": "weekday", "lsoaCode": "E01004016", "lsoaName": "Southwark 029B", "safetyLevel": 2,
        "rank": None, "favorited": False,
    }
    route = respx.get(f"{BASE}/api/accommodations/search").mock(
        return_value=httpx.Response(200, json={"total": 9, "page": 0, "size": 5, "hasNext": True, "items": [item]})
    )

    result = parse(run_tool(tools, "search_accommodations", {"lsoaCode": "E01004016", "maxPrice": 100}))

    params = dict(route.calls.last.request.url.params)
    assert params == {"lsoaCode": "E01004016", "maxPrice": "100.0", "size": "5"}
    trimmed = result["data"]["items"][0]
    assert trimmed["lsoaCode"] == "E01004016"
    assert "latitude" not in trimmed and "favorited" not in trimmed
    assert result["data"]["total"] == 9


def test_schema_validation_error_raised_by_tool(tools):
    # 범위 밖 값은 도구 자체가 거부한다. 그래프의 tools 노드가 이 예외를 LLM용 결과로 바꾼다.
    with pytest.raises(Exception):
        run_tool(tools, "search_lsoas", {"limit": 500})
