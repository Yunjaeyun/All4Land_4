"""데이터 품질 검사 공용 코드 (표준 라이브러리만 사용).

데이터 파일은 읽기만 한다. 서버·DB·네트워크를 쓰지 않는다.
"""

from __future__ import annotations

import json
import math
from collections import defaultdict
from functools import lru_cache
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
LSOA_PATH = ROOT / "src/main/resources/static/data/london-lsoa-themes.json"
AIRBNB_PATH = ROOT / "src/main/resources/data/london-airbnb-listings.json"

# 기대값 (docs/testing/qa-plan.md ②)
EXPECTED_LSOA_COUNT = 4994
EXPECTED_BOROUGH_COUNT = 33
EXPECTED_LISTING_COUNT = 9993
LSOA_CODE_PATTERN = r"^E0[0-9]{7}$"
# 런던(Greater London) 경계 상자: 서·남·동·북 (WGS84, 소수 둘째 자리로 넉넉하게 잡음)
LONDON_BBOX = (-0.52, 51.28, 0.34, 51.70)

LSOA_NUMERIC_FIELDS = (
    "areaKm2",
    "accommodationMedianPrice",
    "accommodationSampleCount",
    "accommodationLevel",
    "crimeCount",
    "safetyIncidentRate",
    "safetyLevel",
    "population",
    "populationDensity",
    "populationLevel",
    "greenspacePercent",
    "greenspaceLevel",
)
LISTING_REQUIRED_FIELDS = (
    "id",
    "roomType",
    "priceTotal",
    "maxGuests",
    "bedrooms",
    "cleanlinessScore",
    "satisfactionScore",
    "isSuperhost",
    "distanceCityCenter",
    "distanceMetro",
    "dayType",
    "latitude",
    "longitude",
)


@lru_cache(maxsize=1)
def lsoa_collection() -> dict:
    return json.loads(LSOA_PATH.read_text(encoding="utf-8"))


@lru_cache(maxsize=1)
def airbnb_payload() -> dict:
    return json.loads(AIRBNB_PATH.read_text(encoding="utf-8"))


def lsoa_properties() -> list[dict]:
    return [feature["properties"] for feature in lsoa_collection()["features"]]


def listings() -> list[dict]:
    return airbnb_payload()["listings"]


def is_bad_number(value) -> bool:
    """숫자가 아니거나 NaN·무한대면 True. bool은 숫자로 보지 않는다."""
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        return True
    return math.isnan(value) or math.isinf(value)


def quantile(sorted_values: list[float], fraction: float) -> float:
    """build_thematic_geojson.py와 같은 선형 보간 분위수."""
    position = (len(sorted_values) - 1) * fraction
    lower, upper = math.floor(position), math.ceil(position)
    if lower == upper:
        return sorted_values[lower]
    return sorted_values[lower] + (sorted_values[upper] - sorted_values[lower]) * (position - lower)


def level_for(value, breaks: list[float], offset: int = 1):
    """build_thematic_geojson.py의 level()과 같은 규칙: 경계값 이하면 그 등급."""
    if value is None:
        return None
    for index, boundary in enumerate(breaks, start=offset):
        if value <= boundary:
            return index
    return offset + len(breaks)


# ---------- 도형 ----------

def polygons_of(geometry: dict) -> list[list[list[list[float]]]]:
    """Polygon·MultiPolygon을 [폴리곤[링[점]]] 목록으로 푼다."""
    if geometry["type"] == "Polygon":
        return [geometry["coordinates"]]
    if geometry["type"] == "MultiPolygon":
        return list(geometry["coordinates"])
    raise ValueError(f"지원하지 않는 도형: {geometry['type']}")


def ring_signed_area(ring: list[list[float]]) -> float:
    total = 0.0
    for (x1, y1), (x2, y2) in zip(ring, ring[1:]):
        total += x1 * y2 - x2 * y1
    return total / 2


def geometry_area_km2(geometry: dict) -> float:
    """구면 근사(위도별 경도 축척) 넓이. 원본은 EPSG:27700 넓이라 1% 안팎 차이가 날 수 있다."""
    total = 0.0
    for polygon in polygons_of(geometry):
        for index, ring in enumerate(polygon):
            mean_lat = sum(point[1] for point in ring) / len(ring)
            scale_x = 111.320 * math.cos(math.radians(mean_lat))
            scale_y = 111.132
            area = abs(ring_signed_area([[x * scale_x, y * scale_y] for x, y in ring]))
            total += area if index == 0 else -area
    return total


def point_in_ring(x: float, y: float, ring: list[list[float]]) -> bool:
    inside = False
    for (x1, y1), (x2, y2) in zip(ring, ring[1:]):
        if (y1 > y) != (y2 > y) and x < (x2 - x1) * (y - y1) / (y2 - y1) + x1:
            inside = not inside
    return inside


def point_in_geometry(x: float, y: float, geometry: dict) -> bool:
    for polygon in polygons_of(geometry):
        if point_in_ring(x, y, polygon[0]) and not any(point_in_ring(x, y, hole) for hole in polygon[1:]):
            return True
    return False


def geometry_bbox(geometry: dict) -> tuple[float, float, float, float]:
    xs, ys = [], []
    for polygon in polygons_of(geometry):
        for point in polygon[0]:
            xs.append(point[0])
            ys.append(point[1])
    return min(xs), min(ys), max(xs), max(ys)


@lru_cache(maxsize=1)
def listing_lsoa_matches() -> list[list[str]]:
    """숙소마다 좌표를 품는 LSOA 코드 목록 (격자 색인 + 점-폴리곤 판정).

    AccommodationDataLoader의 ST_Covers 연결을 DB 없이 흉내 낸다. 경계선 위의 점은 다를 수 있다.
    """
    cell = 0.01
    grid: dict[tuple[int, int], list[int]] = defaultdict(list)
    features = lsoa_collection()["features"]
    for index, feature in enumerate(features):
        west, south, east, north = geometry_bbox(feature["geometry"])
        for gx in range(math.floor(west / cell), math.floor(east / cell) + 1):
            for gy in range(math.floor(south / cell), math.floor(north / cell) + 1):
                grid[(gx, gy)].append(index)

    result = []
    for listing in listings():
        x, y = listing["longitude"], listing["latitude"]
        codes = [
            features[index]["properties"]["code"]
            for index in grid.get((math.floor(x / cell), math.floor(y / cell)), [])
            if point_in_geometry(x, y, features[index]["geometry"])
        ]
        result.append(codes)
    return result


# ---------- 표 출력 ----------

_TABLES: list[tuple[str, list[str], list[list]]] = []


def record_table(title: str, header: list[str], rows: list[list]) -> None:
    """정보성 수치를 모아 둔다. conftest가 pytest 끝에 출력하고 파일로 남긴다."""
    _TABLES.append((title, header, rows))


def render_tables() -> str:
    lines = []
    for title, header, rows in _TABLES:
        lines.append(f"### {title}")
        lines.append("")
        lines.append("| " + " | ".join(header) + " |")
        lines.append("| " + " | ".join("---" for _ in header) + " |")
        for row in rows:
            lines.append("| " + " | ".join(str(cell) for cell in row) + " |")
        lines.append("")
    return "\n".join(lines)
