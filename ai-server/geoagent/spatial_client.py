"""Spring 공간 API(`docs/geoagent/agent-api.md`) HTTP 클라이언트.

도구가 LLM에 돌려줄 결과를 만들기 때문에, HTTP 오류를 예외로 던지지 않고
항상 dict로 돌려준다.

3일 차: SSE 스트리밍 중 도구 호출이 이벤트 루프를 막지 않도록 `httpx.AsyncClient`로 바꿨다.
모든 엔드포인트 메서드는 `async`다.

- 성공:  {"ok": True, "data": <응답 JSON>}
- 실패:  {"ok": False, "error": <코드>, "message": <사람이 읽는 문장>, ...}

오류 코드
- invalid_parameters : 400. Spring의 `message`(가능한 값 목록 포함)를 그대로 전달 → LLM이 고쳐서 재호출
- not_found          : 404 + `LSOA를 찾을 수 없습니다` 메시지 (없는 LSOA 코드)
- spatial_api_disabled : 그 밖의 404 (map-only 프로필이라 /api/agent/** 가 없음)
- connection_failed  : 서버가 안 떠 있음 / 타임아웃
- server_error       : 5xx 또는 JSON이 아닌 응답
"""

from __future__ import annotations

from typing import Any
from urllib.parse import quote

import httpx

ToolResult = dict[str, Any]

RETRY_HINT = "파라미터를 메시지에 맞게 고쳐서 같은 도구를 다시 호출하세요."


class SpatialApiClient:
    def __init__(
        self,
        base_url: str,
        timeout: float = 10.0,
        transport: httpx.AsyncBaseTransport | None = None,
    ) -> None:
        self.base_url = base_url.rstrip("/")
        self._client = httpx.AsyncClient(
            base_url=self.base_url,
            timeout=httpx.Timeout(timeout),
            transport=transport,
            headers={"Accept": "application/json"},
        )

    async def aclose(self) -> None:
        await self._client.aclose()

    # ---- 엔드포인트 ---------------------------------------------------------

    async def indicators(self) -> ToolResult:
        return await self._get("/api/agent/indicators")

    async def search_lsoas(self, params: dict[str, Any]) -> ToolResult:
        return await self._get("/api/agent/lsoas", params)

    async def lsoa_detail(self, lsoa_code: str) -> ToolResult:
        # 경로 조각은 인코딩한다: '/'·'..'가 다른 엔드포인트 경로가 되지 않게 (결함 B-1, 도구 스키마 검증 뒤 2차 방어)
        code = quote(lsoa_code.strip(), safe="")
        return await self._get(f"/api/agent/lsoas/{code}")

    async def boroughs(self, params: dict[str, Any]) -> ToolResult:
        return await self._get("/api/agent/boroughs", params)

    async def search_accommodations(self, params: dict[str, Any]) -> ToolResult:
        return await self._get("/api/accommodations/search", params)

    # ---- 공통 처리 ----------------------------------------------------------

    async def _get(self, path: str, params: dict[str, Any] | None = None) -> ToolResult:
        query = _clean_params(params or {})
        try:
            response = await self._client.get(path, params=query)
        except httpx.TimeoutException:
            return {
                "ok": False,
                "error": "connection_failed",
                "message": f"공간 데이터 서버({self.base_url})가 응답하지 않습니다(시간 초과). "
                "잠시 후 다시 시도하거나 사용자에게 서버 상태를 알려주세요.",
            }
        except httpx.TransportError:
            return {
                "ok": False,
                "error": "connection_failed",
                "message": f"공간 데이터 서버({self.base_url})에 연결할 수 없습니다. "
                "Spring 서버가 실행 중인지 확인해야 합니다. 같은 도구를 반복 호출하지 마세요.",
            }
        return _to_result(response)


def _clean_params(params: dict[str, Any]) -> dict[str, Any]:
    """None을 빼고, 리스트는 쉼표로 합치고, bool은 true/false 문자열로 바꾼다."""
    cleaned: dict[str, Any] = {}
    for key, value in params.items():
        if value is None:
            continue
        if isinstance(value, bool):
            cleaned[key] = "true" if value else "false"
        elif isinstance(value, (list, tuple)):
            if value:
                cleaned[key] = ",".join(str(v) for v in value)
        else:
            cleaned[key] = value
    return cleaned


def _message(response: httpx.Response) -> str | None:
    try:
        body = response.json()
    except ValueError:
        return None
    if isinstance(body, dict) and isinstance(body.get("message"), str):
        return body["message"]
    return None


def _to_result(response: httpx.Response) -> ToolResult:
    status = response.status_code
    if 200 <= status < 300:
        try:
            return {"ok": True, "data": response.json()}
        except ValueError:
            return {"ok": False, "error": "server_error", "message": "공간 데이터 서버가 JSON이 아닌 응답을 보냈습니다."}

    message = _message(response)
    if status == 400:
        return {
            "ok": False,
            "error": "invalid_parameters",
            "status": 400,
            "message": message or "요청 파라미터가 올바르지 않습니다.",
            "hint": RETRY_HINT,
        }
    if status == 404:
        # 컨트롤러가 던진 404(없는 LSOA)는 message가 'LSOA를 찾을 수 없습니다: ...' 형태다.
        # map-only 프로필의 404는 Spring 기본 오류 응답이라 이런 message가 없다.
        if message and message.startswith("LSOA"):
            return {"ok": False, "error": "not_found", "status": 404, "message": message}
        return {
            "ok": False,
            "error": "spatial_api_disabled",
            "status": 404,
            "message": "공간 데이터 서버가 비활성 상태입니다(Spring이 DB 없는 map-only 모드로 실행 중). "
            "지금은 지표·숙소 데이터를 조회할 수 없다고 사용자에게 알려주세요.",
        }
    return {
        "ok": False,
        "error": "server_error",
        "status": status,
        "message": message or f"공간 데이터 서버 오류(HTTP {status}).",
    }
