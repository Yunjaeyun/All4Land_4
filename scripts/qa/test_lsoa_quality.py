"""london-lsoa-themes.json (LSOA 경계 + 주제도 지표) 품질 검사.

safety_zones, lsoa_indicators 테이블은 둘 다 이 파일에서 적재된다
(SafetyZoneDataLoader, LsoaIndicatorDataLoader).
"""

import re
import statistics
from collections import Counter

import pytest

from dq_common import (
    EXPECTED_BOROUGH_COUNT,
    EXPECTED_LSOA_COUNT,
    LONDON_BBOX,
    LSOA_CODE_PATTERN,
    LSOA_NUMERIC_FIELDS,
    geometry_area_km2,
    is_bad_number,
    level_for,
    lsoa_collection,
    lsoa_properties,
    polygons_of,
    quantile,
    record_table,
)

LEVEL_FIELDS = ("accommodationLevel", "safetyLevel", "populationLevel", "greenspaceLevel")
# 값이 없어도 되는 필드: 숙소 표본이 5건 미만이면 중앙값·등급을 비운다
NULLABLE_FIELDS = ("accommodationMedianPrice", "accommodationLevel")


def test_lsoa_count_matches_expected_and_metadata():
    props = lsoa_properties()
    metadata = lsoa_collection()["metadata"]
    record_table(
        "LSOA 개수",
        ["항목", "기대", "실제"],
        [["features 개수", EXPECTED_LSOA_COUNT, len(props)], ["metadata.featureCount", len(props), metadata["featureCount"]]],
    )
    assert len(props) == EXPECTED_LSOA_COUNT
    assert metadata["featureCount"] == len(props)


def test_lsoa_codes_have_valid_format_and_no_duplicates():
    codes = [p["code"] for p in lsoa_properties()]
    bad = [code for code in codes if not isinstance(code, str) or not re.match(LSOA_CODE_PATTERN, code)]
    duplicates = [code for code, count in Counter(codes).items() if count > 1]
    record_table(
        "LSOA 코드",
        ["항목", "기대", "실제"],
        [
            [f"형식 `{LSOA_CODE_PATTERN}` 위반", 0, len(bad)],
            ["중복 코드", 0, len(duplicates)],
            ["코드 접두어 분포", "E01만", dict(Counter(code[:3] for code in codes))],
        ],
    )
    assert bad == []
    assert duplicates == []


def test_every_feature_has_the_same_15_properties():
    key_sets = Counter(tuple(sorted(p)) for p in lsoa_properties())
    assert len(key_sets) == 1
    assert len(next(iter(key_sets))) == 15


def test_borough_count_and_name_consistency():
    props = lsoa_properties()
    boroughs = Counter(p["borough"] for p in props)
    # LSOA 이름 "Camden 016C"에서 끝 코드를 뗀 값이 자치구와 같아야 한다 (AccommodationDataLoader의 이름 규칙)
    mismatched = [(p["code"], p["name"], p["borough"]) for p in props if re.sub(r"\s+\S+$", "", p["name"]) != p["borough"]]
    ordered = sorted(boroughs.items(), key=lambda item: item[1])
    record_table(
        "자치구",
        ["항목", "기대", "실제"],
        [
            ["자치구 수", EXPECTED_BOROUGH_COUNT, len(boroughs)],
            ["LSOA가 가장 적은 자치구", "-", f"{ordered[0][0]} {ordered[0][1]}곳"],
            ["LSOA가 가장 많은 자치구", "-", f"{ordered[-1][0]} {ordered[-1][1]}곳"],
            ["LSOA 이름과 자치구가 다른 곳", 0, len(mismatched)],
            ["빈 자치구·이름", 0, sum(1 for p in props if not p["borough"].strip() or not p["name"].strip())],
        ],
    )
    assert len(boroughs) == EXPECTED_BOROUGH_COUNT
    assert mismatched == []
    assert all(p["borough"].strip() and p["name"].strip() for p in props)


def test_indicators_have_no_nan_negative_or_unexpected_null():
    props = lsoa_properties()
    rows = []
    problems = []
    for field in LSOA_NUMERIC_FIELDS:
        values = [p[field] for p in props]
        present = [value for value in values if value is not None]
        nulls = len(values) - len(present)
        bad = sum(1 for value in present if is_bad_number(value))
        numbers = [value for value in present if not is_bad_number(value)]
        negative = sum(1 for value in numbers if value < 0)
        rows.append([
            field, nulls, bad, negative, sum(1 for value in numbers if value == 0),
            min(numbers), statistics.median(numbers), max(numbers),
        ])
        if bad or negative or (nulls and field not in NULLABLE_FIELDS):
            problems.append(field)
    record_table("LSOA 지표 범위 (4,994곳)", ["필드", "null", "숫자 아님·NaN", "음수", "0", "최소", "중앙값", "최대"], rows)
    assert problems == []


def test_population_and_area_are_positive():
    """인구 0·넓이 0이면 사건률·인구 밀도를 계산할 수 없다."""
    props = lsoa_properties()
    record_table(
        "인구·넓이 합계",
        ["항목", "값"],
        [
            ["인구 0 이하 LSOA", sum(1 for p in props if p["population"] <= 0)],
            ["넓이 0 이하 LSOA", sum(1 for p in props if p["areaKm2"] <= 0)],
            ["인구 합계", f"{sum(p['population'] for p in props):,}"],
            ["넓이 합계 (km²)", round(sum(p["areaKm2"] for p in props), 1)],
            ["사건 수 합계", f"{sum(p['crimeCount'] for p in props):,}"],
        ],
    )
    assert all(p["population"] > 0 for p in props)
    assert all(p["areaKm2"] > 0 for p in props)


def test_levels_are_within_1_to_5():
    props = lsoa_properties()
    rows = []
    for field in LEVEL_FIELDS:
        counts = Counter(p[field] for p in props)
        rows.append([field] + [counts.get(level, 0) for level in (1, 2, 3, 4, 5)] + [counts.get(None, 0)])
        assert set(counts) <= {1, 2, 3, 4, 5, None}
    record_table("등급 분포", ["필드", "1", "2", "3", "4", "5", "null"], rows)
    assert all(p[field] is not None for p in props for field in LEVEL_FIELDS if field != "accommodationLevel")


def test_levels_match_metadata_breaks():
    """등급 = 값이 처음으로 경계값 이하가 되는 칸 (build_thematic_geojson.py의 level())."""
    props = lsoa_properties()
    indicators = lsoa_collection()["metadata"]["indicators"]
    pairs = (
        ("accommodationLevel", "accommodationMedianPrice", "accommodation"),
        ("safetyLevel", "safetyIncidentRate", "safety"),
        ("populationLevel", "populationDensity", "population"),
    )
    rows = []
    for level_field, value_field, key in pairs:
        wrong = sum(1 for p in props if level_for(p[value_field], indicators[key]["breaks"]) != p[level_field])
        rows.append([level_field, indicators[key]["breaks"], wrong])
    green_breaks = indicators["greenspace"]["breaks"]
    wrong_green = sum(
        1 for p in props
        if (1 if p["greenspacePercent"] == 0 else level_for(p["greenspacePercent"], green_breaks, offset=2)) != p["greenspaceLevel"]
    )
    rows.append(["greenspaceLevel (0%는 1등급)", green_breaks, wrong_green])
    record_table("등급과 경계값 일치", ["필드", "metadata 경계값", "어긋난 LSOA 수 (기대 0)"], rows)
    assert all(row[2] == 0 for row in rows)


def test_metadata_breaks_are_quantiles_of_the_values():
    props = lsoa_properties()
    indicators = lsoa_collection()["metadata"]["indicators"]
    fifths = (0.2, 0.4, 0.6, 0.8)
    for value_field, key in (
        ("accommodationMedianPrice", "accommodation"),
        ("safetyIncidentRate", "safety"),
        ("populationDensity", "population"),
    ):
        values = sorted(p[value_field] for p in props if p[value_field] is not None)
        assert [round(quantile(values, f), 2) for f in fifths] == indicators[key]["breaks"]
    green = sorted(p["greenspacePercent"] for p in props if p["greenspacePercent"] > 0)
    assert [round(quantile(green, f), 2) for f in (0.25, 0.5, 0.75)] == indicators["greenspace"]["breaks"]


def test_incident_rate_equals_crime_count_per_1000_residents():
    """사건률 = 사건 수 ÷ 인구 × 1,000 (소수 둘째 자리 반올림)."""
    props = lsoa_properties()
    wrong = [
        (p["code"], p["crimeCount"], p["population"], p["safetyIncidentRate"])
        for p in props
        if abs(p["crimeCount"] * 1000 / p["population"] - p["safetyIncidentRate"]) > 0.00501
    ]
    sample = props[0]
    record_table(
        "사건률 계산",
        ["항목", "기대", "실제"],
        [
            ["계산이 어긋난 LSOA", 0, len(wrong)],
            [
                f"예: {sample['code']} 사건 {sample['crimeCount']} ÷ 인구 {sample['population']} × 1,000",
                round(sample["crimeCount"] * 1000 / sample["population"], 2),
                sample["safetyIncidentRate"],
            ],
        ],
    )
    assert wrong == []


def test_crime_total_matches_source_quality_counts():
    metadata = lsoa_collection()["metadata"]["quality"]["crime"]
    total = sum(p["crimeCount"] for p in lsoa_properties())
    assert total == metadata["matchedLondonRowCount"]
    assert metadata["sourceRowCount"] == (
        metadata["matchedLondonRowCount"] + metadata["missingLsoaRowCount"] + metadata["outsideLondonRowCount"]
    )


def test_zero_incident_rate_lsoas_are_listed():
    """사건률 0.0인 LSOA 목록. 1년 사건 0건은 드문 일이라 원본 연결 누락일 수 있어 목록으로 남긴다."""
    zero = [p for p in lsoa_properties() if p["safetyIncidentRate"] == 0]
    record_table(
        f"사건률 0.0 LSOA ({len(zero)}곳)",
        ["코드", "이름", "사건 수", "인구", "치안 등급", "숙소 표본"],
        [[p["code"], p["name"], p["crimeCount"], p["population"], p["safetyLevel"], p["accommodationSampleCount"]] for p in zero],
    )
    assert all(p["crimeCount"] == 0 for p in zero)
    assert "E01034214" in {p["code"] for p in zero}  # 계획서의 예: Newham 038B


def test_incident_rate_outliers_are_listed():
    props = lsoa_properties()
    top = sorted(props, key=lambda p: -p["safetyIncidentRate"])[:8]
    record_table(
        "사건률 상위 8곳 (주민 1,000명당)",
        ["코드", "이름", "사건 수", "인구", "사건률"],
        [[p["code"], p["name"], f"{p['crimeCount']:,}", f"{p['population']:,}", p["safetyIncidentRate"]] for p in top],
    )
    record_table(
        "사건률 이상치 개수",
        ["조건", "LSOA 수"],
        [
            ["1,000 초과 (주민보다 사건이 많음)", sum(1 for p in props if p["safetyIncidentRate"] > 1000)],
            ["500 초과", sum(1 for p in props if p["safetyIncidentRate"] > 500)],
            ["5등급 경계값(147.06) 초과", sum(1 for p in props if p["safetyLevel"] == 5)],
        ],
    )
    # safety_zones.crime_rate는 NUMERIC(6,2)라 9,999.99까지만 들어간다
    assert max(p["safetyIncidentRate"] for p in props) < 10000


def test_population_density_equals_population_per_area():
    """인구 밀도 = 인구 ÷ 넓이. areaKm2가 소수 셋째 자리로 반올림돼 있어 그 범위 안에서 비교한다."""
    wrong = []
    for p in lsoa_properties():
        low = p["population"] / (p["areaKm2"] + 0.0005)
        high = p["population"] / max(p["areaKm2"] - 0.0005, 1e-9)
        if not (low - 0.01 <= p["populationDensity"] <= high + 0.01):
            wrong.append(p["code"])
    assert wrong == []


def test_accommodation_median_only_when_sample_is_5_or_more():
    props = lsoa_properties()
    minimum = lsoa_collection()["metadata"]["indicators"]["accommodation"]["minimumSampleCount"]
    with_median = [p for p in props if p["accommodationMedianPrice"] is not None]
    record_table(
        "숙소 지표가 있는 LSOA",
        ["항목", "값"],
        [
            ["숙소 표본 0건 LSOA", sum(1 for p in props if p["accommodationSampleCount"] == 0)],
            [f"표본 1~{minimum - 1}건 (중앙값 없음)", sum(1 for p in props if 0 < p["accommodationSampleCount"] < minimum)],
            [f"표본 {minimum}건 이상 (중앙값·등급 있음)", len(with_median)],
            ["중앙값 없는 비율", f"{(len(props) - len(with_median)) / len(props):.1%}"],
            ["숙소가 1건이라도 있는 자치구", len({p['borough'] for p in props if p['accommodationSampleCount'] > 0})],
        ],
    )
    assert minimum == 5
    assert all(p["accommodationSampleCount"] >= minimum for p in with_median)
    assert all(p["accommodationMedianPrice"] is not None for p in props if p["accommodationSampleCount"] >= minimum)
    assert all((p["accommodationLevel"] is None) == (p["accommodationMedianPrice"] is None) for p in props)


def test_greenspace_percent_is_between_0_and_100():
    assert all(0 <= p["greenspacePercent"] <= 100 for p in lsoa_properties())


def test_geometry_rings_are_closed_and_inside_london_bbox():
    west, south, east, north = LONDON_BBOX
    features = lsoa_collection()["features"]
    types = Counter(feature["geometry"]["type"] for feature in features)
    open_rings, outside, points, holes = [], [], 0, 0
    bounds = [180.0, 90.0, -180.0, -90.0]
    for feature in features:
        code = feature["properties"]["code"]
        for polygon in polygons_of(feature["geometry"]):
            holes += len(polygon) - 1
            for ring in polygon:
                points += len(ring)
                if len(ring) < 4 or ring[0] != ring[-1]:
                    open_rings.append(code)
                for x, y in ring:
                    bounds = [min(bounds[0], x), min(bounds[1], y), max(bounds[2], x), max(bounds[3], y)]
                    if not (west <= x <= east and south <= y <= north):
                        outside.append(code)
    record_table(
        "도형",
        ["항목", "기대", "실제"],
        [
            ["도형 종류", "Polygon·MultiPolygon만", dict(types)],
            ["닫히지 않았거나 점 4개 미만인 링", 0, len(open_rings)],
            ["런던 경계 상자 밖의 점이 있는 LSOA", 0, len(set(outside))],
            ["전체 경계 상자 (서, 남, 동, 북)", list(LONDON_BBOX), bounds],
            ["좌표 점 개수", "-", f"{points:,}"],
            ["구멍(안쪽 링) 개수", "-", holes],
        ],
    )
    assert set(types) <= {"Polygon", "MultiPolygon"}
    assert open_rings == []
    assert outside == []


def test_area_property_matches_geometry_area():
    """areaKm2가 도형에서 다시 잰 넓이와 5% 안에서 같은지 (투영법이 달라 근사 비교)."""
    wrong = []
    for feature in lsoa_collection()["features"]:
        stated = feature["properties"]["areaKm2"]
        measured = geometry_area_km2(feature["geometry"])
        # areaKm2는 소수 셋째 자리 반올림이라 아주 작은 구역은 절대 오차 0.001도 허용
        if abs(measured - stated) > max(stated * 0.05, 0.001):
            wrong.append((feature["properties"]["code"], stated, round(measured, 3)))
    assert wrong == []


def test_values_fit_database_columns():
    """lsoa-indicators.sql, SafetyZone 엔티티의 열 크기 안에 값이 들어가는지."""
    props = lsoa_properties()
    limits = [
        ["lsoa_code 길이 (VARCHAR 10)", 10, max(len(p["code"]) for p in props)],
        ["borough 길이 (VARCHAR 50)", 50, max(len(p["borough"]) for p in props)],
        ["lsoa_name 길이 (VARCHAR 100)", 100, max(len(p["name"]) for p in props)],
        ["area_km2 (NUMERIC 8,3 → 99,999.999)", 99999.999, max(p["areaKm2"] for p in props)],
        ["population_density (NUMERIC 10,2)", 99999999.99, max(p["populationDensity"] for p in props)],
        ["greenspace_percent (NUMERIC 5,2 → 999.99)", 999.99, max(p["greenspacePercent"] for p in props)],
        ["crime_rate (NUMERIC 6,2 → 9,999.99)", 9999.99, max(p["safetyIncidentRate"] for p in props)],
        [
            "accommodation_median_price (NUMERIC 10,2)", 99999999.99,
            max(p["accommodationMedianPrice"] for p in props if p["accommodationMedianPrice"] is not None),
        ],
    ]
    record_table("DB 열 크기 대비 최댓값", ["열", "한도", "데이터 최댓값"], limits)
    assert all(row[2] <= row[1] for row in limits)


def test_safety_zone_and_indicator_loaders_see_the_same_codes():
    """lsoa_indicators ↔ safety_zones 1:1.

    두 테이블은 같은 파일에서 적재된다. LsoaIndicatorDataLoader는 code·borough가 비면 건너뛰고
    SafetyZoneDataLoader는 건너뛰지 않으므로, 건너뛸 행이 없고 코드가 겹치지 않으면 1:1이다.
    """
    props = lsoa_properties()
    safety_codes = [p["code"] for p in props]
    indicator_codes = [p["code"] for p in props if str(p["code"]).strip() and str(p["borough"]).strip()]
    record_table(
        "지표 ↔ 경계 1:1",
        ["항목", "기대", "실제"],
        [
            ["safety_zones에 들어갈 코드 수", EXPECTED_LSOA_COUNT, len(set(safety_codes))],
            ["lsoa_indicators에 들어갈 코드 수", EXPECTED_LSOA_COUNT, len(set(indicator_codes))],
            ["한쪽에만 있는 코드", 0, len(set(safety_codes) ^ set(indicator_codes))],
        ],
    )
    assert len(safety_codes) == len(set(safety_codes))
    assert set(safety_codes) == set(indicator_codes)
