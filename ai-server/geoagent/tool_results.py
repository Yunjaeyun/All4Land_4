"""도구 결과(JSON 문자열) 해석: SSE `tool_end` 요약 문구와 지도 강조 목록.

도구는 항상 `{"ok": true, "data": ...}` 또는 `{"ok": false, "error": ..., "message": ...}`를 돌려준다
(`spatial_client.py`). 여기서는 그 결과를 사람이 읽는 짧은 문장과 지도 강조 값으로 바꾼다.

지도 강조 규칙 (3일 차)
- `summarize_boroughs`
  - `borough` 필터를 주었으면: 돌려받은 자치구를 모두 강조한다(사용자가 직접 고른 비교 대상이다).
  - 필터가 없으면: 정렬된 결과의 **상위 N개만** 강조한다. N = `limit`(있으면) 또는 3, 최대 5.
    필터 없이 부르면 33개 자치구가 모두 오는데, 전부 칠하면 런던 전체가 강조되어 아무 정보도 주지 못한다.
    결과는 요청한 지표로 이미 정렬되어 있으므로 앞쪽이 곧 "순위 질문의 답"이다.
- 그 밖의 도구: 결과의 `lsoaCode`·`borough`를 순서대로 모두 모은다(2일 차와 같음).
"""

from __future__ import annotations

import json
from typing import Any

BOROUGH_HIGHLIGHT_DEFAULT = 3
BOROUGH_HIGHLIGHT_MAX = 5

ERROR_SUMMARIES = {
    "invalid_parameters": "파라미터 오류",
    "not_found": "찾을 수 없음",
    "spatial_api_disabled": "공간 데이터 서버 비활성",
    "connection_failed": "공간 데이터 서버 연결 실패",
    "server_error": "공간 데이터 서버 오류",
    "tool_error": "도구 실행 오류",
    "tool_limit_reached": "도구 호출 한도 초과",
    "unknown_tool": "알 수 없는 도구",
}


def parse_result(content: str) -> dict[str, Any] | None:
    try:
        result = json.loads(content)
    except (TypeError, ValueError):
        return None
    return result if isinstance(result, dict) else None


# ---- tool_end 요약 ------------------------------------------------------------


def summarize_tool_result(tool_name: str, content: str) -> dict[str, Any]:
    """`{"ok": bool, "error"?: str, "summary": str}`. SSE `tool_end`의 본문이 된다."""
    result = parse_result(content)
    if result is None:
        return {"ok": True, "summary": "완료"}
    if not result.get("ok"):
        code = str(result.get("error") or "tool_error")
        return {"ok": False, "error": code, "summary": ERROR_SUMMARIES.get(code, "실패")}
    return {"ok": True, "summary": _success_summary(tool_name, result.get("data"))}


def _success_summary(tool_name: str, data: Any) -> str:
    items = data.get("items") if isinstance(data, dict) else None
    count = len(items) if isinstance(items, list) else 0
    total = data.get("total") if isinstance(data, dict) else None

    if tool_name == "search_lsoas":
        if count == 0:
            return "조건에 맞는 LSOA 없음"
        return f"LSOA {count}곳 찾음" + (f" (조건에 맞는 곳 {total}곳)" if total and total > count else "")
    if tool_name == "summarize_boroughs":
        return f"자치구 {count}곳 비교"
    if tool_name == "search_accommodations":
        if count == 0:
            if isinstance(data, dict) and data.get("emptyReason") == "no_accommodation_data":
                return "숙소 자료가 없는 자치구"  # 필터 때문이 아니라 자료 자체가 없음 (결함 N-3)
            return "조건에 맞는 숙소 없음"
        return f"숙소 {count}개 찾음" + (f" (전체 {total}개)" if total and total > count else "")
    if tool_name == "get_lsoa_detail" and isinstance(data, dict):
        name = data.get("lsoaName") or data.get("lsoaCode") or "LSOA"
        return f"{name} 지표 확인"
    if tool_name == "get_indicator_definitions" and isinstance(data, list):
        return f"지표 {len(data)}개 정의 확인"
    return "완료"


# ---- 지도 강조 -----------------------------------------------------------------


def collect_highlights(
    tool_name: str,
    args: dict[str, Any],
    content: str,
    lsoa_codes: list[str],
    boroughs: list[str],
) -> None:
    """성공한 도구 결과에서 지도 강조 값을 순서대로, 중복 없이 모은다 (리스트를 직접 고친다)."""
    result = parse_result(content)
    if result is None or not result.get("ok"):
        return
    data = result.get("data")
    entries = data.get("items") if isinstance(data, dict) and "items" in data else [data]
    entries = [e for e in entries or [] if isinstance(e, dict)]

    if tool_name == "summarize_boroughs" and not args.get("borough"):
        entries = entries[: borough_highlight_count(args.get("limit"))]

    for entry in entries:
        _add(lsoa_codes, entry.get("lsoaCode"))
        _add(boroughs, entry.get("borough"))


def borough_highlight_count(limit: Any) -> int:
    """필터 없는 자치구 비교에서 강조할 개수: limit(있으면) 또는 3, 최대 5."""
    try:
        wanted = int(limit) if limit is not None else BOROUGH_HIGHLIGHT_DEFAULT
    except (TypeError, ValueError):
        wanted = BOROUGH_HIGHLIGHT_DEFAULT
    return max(1, min(wanted, BOROUGH_HIGHLIGHT_MAX))


def _add(target: list[str], value: Any) -> None:
    if isinstance(value, str) and value and value not in target:
        target.append(value)
