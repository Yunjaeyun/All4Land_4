"""GeoAgent 도구 5개 (비동기).

각 도구는 Spring 공간 API 하나를 HTTP로 호출하고, 결과를 JSON 문자열로 LLM에 돌려준다.
오류도 JSON 문자열(`{"ok": false, "error": ..., "message": ...}`)로 돌려주므로
LLM이 메시지를 읽고 파라미터를 고쳐 다시 호출할 수 있다.

도구 이름·설명·파라미터 설명은 LLM이 도구를 고르는 유일한 단서이므로 구체적으로 쓴다.
"""

from __future__ import annotations

import json
from typing import Any, Literal

from langchain_core.tools import BaseTool, StructuredTool
from pydantic import BaseModel, Field, field_validator

from geoagent.spatial_client import SpatialApiClient, ToolResult

LONDON_BOROUGHS = [
    "Barking and Dagenham", "Barnet", "Bexley", "Brent", "Bromley", "Camden", "City of London",
    "Croydon", "Ealing", "Enfield", "Greenwich", "Hackney", "Hammersmith and Fulham", "Haringey",
    "Harrow", "Havering", "Hillingdon", "Hounslow", "Islington", "Kensington and Chelsea",
    "Kingston upon Thames", "Lambeth", "Lewisham", "Merton", "Newham", "Redbridge",
    "Richmond upon Thames", "Southwark", "Sutton", "Tower Hamlets", "Waltham Forest",
    "Wandsworth", "Westminster",
]

BOROUGH_FIELD_DESCRIPTION = (
    "런던 자치구 영문 이름 목록(여러 개면 OR). 한국어 지명은 영문으로 바꿔 넣는다. 가능한 값: "
    + ", ".join(LONDON_BOROUGHS)
)

# 숙소 결과에서 LLM에게 필요 없는 필드(좌표·화면용 값)는 빼서 토큰을 아낀다.
ACCOMMODATION_FIELDS = (
    "id", "name", "roomType", "priceTotal", "maxGuests", "bedrooms", "satisfactionScore",
    "isSuperhost", "distanceCityCenterKm", "distanceMetroKm", "lsoaCode", "lsoaName", "safetyLevel",
)


# ---- 파라미터 스키마 ------------------------------------------------------------


class NoArgs(BaseModel):
    """파라미터 없음."""


class SearchLsoasArgs(BaseModel):
    borough: list[str] | None = Field(default=None, description=BOROUGH_FIELD_DESCRIPTION)
    maxSafetyLevel: int | None = Field(
        default=None, ge=1, le=5,
        description="치안 등급 상한(1=매우 안전 … 5=위험). '안전한 곳'이면 2.",
    )
    maxCrimeRate: float | None = Field(default=None, ge=0, description="연간 인구 1,000명당 기록 사건 수 상한.")
    minMedianPrice: float | None = Field(
        default=None, ge=0,
        description="숙소 중위가격 하한. 지정하면 가격 데이터가 없는 LSOA(대부분)가 빠진다.",
    )
    maxMedianPrice: float | None = Field(
        default=None, ge=0,
        description="숙소 중위가격 상한. 지정하면 가격 데이터가 있는 약 720개 LSOA 안에서만 찾는다.",
    )
    minGreenspacePercent: float | None = Field(default=None, ge=0, description="녹지 비율 하한(%). '공원 많은' 조건.")
    minPopulationDensity: float | None = Field(default=None, ge=0, description="인구밀도 하한(명/km²).")
    maxPopulationDensity: float | None = Field(
        default=None, ge=0, description="인구밀도 상한(명/km²). '조용한/한적한' 조건."
    )
    hasPrice: bool | None = Field(default=None, description="true면 숙소 중위가격이 있는 LSOA만.")
    sort: Literal["crimeRate", "medianPrice", "populationDensity", "greenspacePercent"] | None = Field(
        default=None,
        description="정렬 기준. 기본 crimeRate(안전한 순). 조용한 곳=populationDensity+order asc, 공원=greenspacePercent.",
    )
    order: Literal["asc", "desc"] | None = Field(
        default=None,
        description="생략하면 기준별 기본값(crimeRate·medianPrice는 asc, populationDensity·greenspacePercent는 desc).",
    )
    limit: int | None = Field(default=None, ge=1, le=50, description="돌려받을 개수(1~50, 기본 10).")


class LsoaDetailArgs(BaseModel):
    # 형식을 Spring(AgentQueryService.LSOA_CODE)과 맞춘다. 형식 밖 값(예: '../../accommodations/search')은
    # invalid_parameters로 끝나 Spring에 요청이 가지 않는다(결함 B-1). [0-9]: 유니코드 숫자는 받지 않는다.
    lsoaCode: str = Field(pattern=r"^E0[0-9]{7}$", description="LSOA 코드. 'E0' + 숫자 7자리, 예: E01004016.")

    @field_validator("lsoaCode", mode="before")
    @classmethod
    def _normalize_code(cls, value: Any) -> Any:
        # Spring처럼 앞뒤 공백·소문자는 받아 준다 (' e01004016 ' → 'E01004016')
        return value.strip().upper() if isinstance(value, str) else value


class SummarizeBoroughsArgs(BaseModel):
    borough: list[str] | None = Field(
        default=None, description=BOROUGH_FIELD_DESCRIPTION + ". 생략하면 33개 자치구 전체."
    )
    sort: Literal[
        "crimeRate", "medianPrice", "populationDensity", "greenspacePercent", "listingCount", "borough"
    ] | None = Field(default=None, description="정렬 기준. 기본 crimeRate(안전한 순).")
    order: Literal["asc", "desc"] | None = Field(
        default=None,
        description="생략하면 crimeRate·medianPrice·borough는 asc, 나머지는 desc.",
    )
    limit: int | None = Field(default=None, ge=1, le=33, description="돌려받을 자치구 수. 생략하면 전체.")


class SearchAccommodationsArgs(BaseModel):
    lsoaCode: str | None = Field(default=None, description="LSOA 코드 정확히 일치. 예: E01004016.")
    borough: str | None = Field(default=None, description="자치구 이름 하나 정확히 일치. 예: Camden.")
    keyword: str | None = Field(default=None, description="숙소 이름·LSOA 이름 부분 일치.")
    roomType: Literal["ENTIRE_HOME", "PRIVATE_ROOM", "SHARED_ROOM"] | None = Field(
        default=None, description="방 유형: 집 전체 / 개인실 / 다인실."
    )
    minPrice: float | None = Field(default=None, ge=0, description="숙소 총가격 하한.")
    maxPrice: float | None = Field(default=None, ge=0, description="숙소 총가격 상한.")
    guests: int | None = Field(default=None, ge=1, description="묵을 인원(최대 인원이 이 이상인 숙소).")
    minBedrooms: int | None = Field(default=None, ge=0, description="침실 수 하한.")
    superhostOnly: bool | None = Field(default=None, description="true면 슈퍼호스트 숙소만.")
    maxSafetyLevel: int | None = Field(default=None, ge=1, le=5, description="숙소 위치의 치안 등급 상한(1~5).")
    minSatisfaction: float | None = Field(default=None, ge=0, le=100, description="만족도 하한(0~100).")
    sort: Literal["PRICE_ASC", "PRICE_DESC", "SATISFACTION_DESC", "CITY_CENTER_ASC", "METRO_ASC"] | None = Field(
        default=None, description="정렬. 기본 PRICE_ASC(싼 순). 지하철 가까운 순=METRO_ASC."
    )
    size: int = Field(default=5, ge=1, le=20, description="돌려받을 숙소 수(기본 5).")


# ---- 도구 생성 ------------------------------------------------------------------


def to_tool_content(result: ToolResult) -> str:
    return json.dumps(result, ensure_ascii=False)


def _trim_accommodations(result: ToolResult) -> ToolResult:
    if not result.get("ok"):
        return result
    data = dict(result["data"])
    data["items"] = [
        {key: item.get(key) for key in ACCOMMODATION_FIELDS} for item in data.get("items", [])
    ]
    return {"ok": True, "data": data}


def build_tools(client: SpatialApiClient) -> list[BaseTool]:
    # 도구는 모두 비동기(coroutine)다. 그래프는 `ainvoke`로 부르고, 동기 `invoke`는 지원하지 않는다.
    async def get_indicator_definitions() -> str:
        return to_tool_content(await client.indicators())

    async def search_lsoas(**kwargs: Any) -> str:
        return to_tool_content(await client.search_lsoas(kwargs))

    async def get_lsoa_detail(lsoaCode: str) -> str:
        return to_tool_content(await client.lsoa_detail(lsoaCode))

    async def summarize_boroughs(**kwargs: Any) -> str:
        return to_tool_content(await client.boroughs(kwargs))

    async def search_accommodations(**kwargs: Any) -> str:
        return to_tool_content(_trim_accommodations(await client.search_accommodations(kwargs)))

    return [
        StructuredTool.from_function(
            coroutine=get_indicator_definitions,
            name="get_indicator_definitions",
            description=(
                "가격·치안(사건률)·인구밀도·녹지 지표의 의미, 단위, 출처, 1~5 등급 경계값을 알려준다. "
                "'3등급이 무슨 뜻이야?', '사건률 단위가 뭐야?' 같은 질문이나 수치를 해석할 때 쓴다."
            ),
            args_schema=NoArgs,
        ),
        StructuredTool.from_function(
            coroutine=search_lsoas,
            name="search_lsoas",
            description=(
                "런던 LSOA(인구 약 1,500명 단위의 소지역, 동네)를 자치구·치안 등급·사건률·숙소 중위가격·"
                "녹지 비율·인구밀도 조건으로 거르고 한 지표로 정렬해 상위 N개를 돌려준다. "
                "'안전하고 공원 많은 동네', '캠든에서 조용한 곳' 같은 동네 추천에 쓴다. "
                "결과의 total이 0이면 가격 조건부터 완화해서 다시 호출한다."
            ),
            args_schema=SearchLsoasArgs,
        ),
        StructuredTool.from_function(
            coroutine=get_lsoa_detail,
            name="get_lsoa_detail",
            description=(
                "LSOA 코드 하나의 모든 지표(인구, 면적, 사건 수, 사건률, 치안 등급, 숙소 중위가격과 표본 수, "
                "녹지 비율, 숙소 수)를 돌려준다. 특정 동네를 자세히 설명할 때 쓴다."
            ),
            args_schema=LsoaDetailArgs,
        ),
        StructuredTool.from_function(
            coroutine=summarize_boroughs,
            name="summarize_boroughs",
            description=(
                "런던 33개 자치구(borough)별 사건률(사건 합/인구 합×1,000), 치안 등급, 인구밀도, 녹지 비율, "
                "숙소 수, 숙소 중위가격을 비교·정렬한다. 자치구끼리 비교하거나 후보 자치구를 좁힐 때 쓴다."
            ),
            args_schema=SummarizeBoroughsArgs,
        ),
        StructuredTool.from_function(
            coroutine=search_accommodations,
            name="search_accommodations",
            description=(
                "Airbnb 숙소를 LSOA 코드·자치구·가격·방 유형·인원·침실 수·슈퍼호스트·치안 등급·만족도로 검색한다. "
                "동네를 정한 뒤 그 안의 숙소를 찾을 때 쓴다. 숙소 이름은 실제 이름이 아니라 '자치구 · 방 유형 · 침실 수' 형식이다."
            ),
            args_schema=SearchAccommodationsArgs,
        ),
    ]
