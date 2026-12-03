"""도구 결과 해석: tool_end 요약 문구와 지도 강조 규칙."""

import json

import pytest

from geoagent.tool_results import borough_highlight_count, collect_highlights, summarize_tool_result
from tests.fakes import LSOA_SEARCH_RESPONSE

ALL_33 = [f"Borough {i:02d}" for i in range(33)]


def ok(data) -> str:
    return json.dumps({"ok": True, "data": data}, ensure_ascii=False)


def boroughs_result(names):
    return ok({"total": len(names), "returned": len(names), "items": [{"borough": n} for n in names]})


def highlights(tool, args, content):
    lsoa_codes, boroughs = [], []
    collect_highlights(tool, args, content, lsoa_codes, boroughs)
    return lsoa_codes, boroughs


def test_unfiltered_borough_summary_highlights_top_3_only():
    _, boroughs = highlights("summarize_boroughs", {"sort": "crimeRate"}, boroughs_result(ALL_33))
    assert boroughs == ALL_33[:3]


def test_unfiltered_borough_summary_follows_limit_up_to_5():
    assert highlights("summarize_boroughs", {"limit": 4}, boroughs_result(ALL_33[:4]))[1] == ALL_33[:4]
    assert highlights("summarize_boroughs", {"limit": 1}, boroughs_result(ALL_33[:1]))[1] == ALL_33[:1]
    assert highlights("summarize_boroughs", {"limit": 33}, boroughs_result(ALL_33))[1] == ALL_33[:5]


def test_filtered_borough_summary_highlights_all_requested():
    chosen = ALL_33[:7]
    _, boroughs = highlights("summarize_boroughs", {"borough": chosen}, boroughs_result(chosen))
    assert boroughs == chosen


@pytest.mark.parametrize(("limit", "expected"), [(None, 3), (2, 2), (10, 5), (0, 1), ("x", 3)])
def test_borough_highlight_count(limit, expected):
    assert borough_highlight_count(limit) == expected


def test_lsoa_results_highlight_all_codes_and_their_boroughs():
    codes, boroughs = highlights("search_lsoas", {}, ok(LSOA_SEARCH_RESPONSE))
    assert codes == ["E01004016", "E01004610"]
    assert boroughs == ["Southwark", "Wandsworth"]


def test_detail_and_failed_results():
    codes, boroughs = highlights("get_lsoa_detail", {}, ok({"lsoaCode": "E01000001", "borough": "City of London"}))
    assert (codes, boroughs) == (["E01000001"], ["City of London"])
    failed = json.dumps({"ok": False, "error": "not_found", "message": "x"})
    assert highlights("get_lsoa_detail", {}, failed) == ([], [])
    assert highlights("search_lsoas", {}, "not json") == ([], [])


def test_summaries_for_each_tool():
    assert summarize_tool_result("search_lsoas", ok(LSOA_SEARCH_RESPONSE)) == {
        "ok": True, "summary": "LSOA 2곳 찾음 (조건에 맞는 곳 27곳)"}
    assert summarize_tool_result("search_lsoas", ok({"total": 0, "items": []}))["summary"] == "조건에 맞는 LSOA 없음"
    assert summarize_tool_result("summarize_boroughs", boroughs_result(ALL_33))["summary"] == "자치구 33곳 비교"
    assert summarize_tool_result("search_accommodations", ok({"total": 9, "items": [{}] * 5}))["summary"] == "숙소 5개 찾음 (전체 9개)"
    assert summarize_tool_result("search_accommodations", ok({"total": 0, "items": []}))["summary"] == "조건에 맞는 숙소 없음"
    assert summarize_tool_result("get_lsoa_detail", ok({"lsoaCode": "E1", "lsoaName": "Camden 001A"}))["summary"] == "Camden 001A 지표 확인"
    assert summarize_tool_result("get_indicator_definitions", ok([{}, {}, {}, {}]))["summary"] == "지표 4개 정의 확인"


def test_error_summaries():
    failed = json.dumps({"ok": False, "error": "connection_failed", "message": "긴 설명"})
    assert summarize_tool_result("search_lsoas", failed) == {
        "ok": False, "error": "connection_failed", "summary": "공간 데이터 서버 연결 실패"}
    odd = json.dumps({"ok": False, "error": "weird"})
    assert summarize_tool_result("search_lsoas", odd)["summary"] == "실패"
