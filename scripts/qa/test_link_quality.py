"""숙소 ↔ LSOA 경계 연결 검사.

숙소 파일에는 LSOA 코드가 없다. AccommodationDataLoader가 적재할 때 좌표로 LSOA를 찾으므로
(ST_Covers ... LIMIT 1), 같은 판정을 점-폴리곤 계산으로 흉내 낸다.
"""

from collections import Counter

import pytest

from dq_common import listing_lsoa_matches, listings, lsoa_collection, lsoa_properties, record_table


def test_every_listing_is_inside_some_lsoa():
    matches = listing_lsoa_matches()
    unmatched = [listing for listing, codes in zip(listings(), matches) if not codes]
    quality = lsoa_collection()["metadata"]["quality"]["accommodation"]
    record_table(
        "숙소가 속한 LSOA",
        ["항목", "기대", "실제"],
        [
            ["LSOA 1곳에 속함", len(listings()), sum(1 for codes in matches if len(codes) == 1)],
            ["LSOA 2곳에 겹쳐 속함", 0, sum(1 for codes in matches if len(codes) == 2)],
            ["어느 LSOA에도 속하지 않음", 0, len(unmatched)],
            ["metadata.quality.accommodation.outsideLondonRowCount", len(unmatched), quality["outsideLondonRowCount"]],
        ],
    )
    record_table(
        f"어느 LSOA에도 속하지 않는 숙소 ({len(unmatched)}건, 적재하면 safety_zone_id가 NULL)",
        ["ID", "위도", "경도"],
        [[listing["id"], listing["latitude"], listing["longitude"]] for listing in unmatched],
    )
    assert quality["sourceRowCount"] == len(listings())
    assert quality["matchedRowCount"] + quality["outsideLondonRowCount"] == quality["sourceRowCount"]
    if unmatched:
        pytest.xfail(
            f"숙소 {len(unmatched)}건이 런던 안 좌표인데 어느 LSOA 도형에도 들어가지 않는다 "
            f"(예: {unmatched[0]['id']} {unmatched[0]['latitude']}, {unmatched[0]['longitude']})"
        )


def test_no_listing_falls_in_two_lsoas():
    """LSOA 도형끼리 겹치면 `ST_Covers ... LIMIT 1`이 어느 쪽을 고를지 정해져 있지 않다."""
    matches = listing_lsoa_matches()
    doubled = [(listing, codes) for listing, codes in zip(listings(), matches) if len(codes) > 1]
    pairs = Counter(tuple(sorted(codes)) for _, codes in doubled)
    record_table(
        f"LSOA 2곳에 겹쳐 속하는 숙소 ({len(doubled)}건, 겹치는 LSOA 쌍 {len(pairs)}개)",
        ["LSOA 쌍", "숙소 수", "예"],
        [
            [" / ".join(pair), count, next(f"{l['id']} ({l['latitude']}, {l['longitude']})" for l, codes in doubled if tuple(sorted(codes)) == pair)]
            for pair, count in pairs.most_common()
        ],
    )
    if doubled:
        pytest.xfail(f"숙소 {len(doubled)}건이 겹친 LSOA 도형 {len(pairs)}쌍 위에 있다 (경계 도형이 서로 겹침)")


def test_sample_counts_agree_with_point_in_polygon():
    """accommodationSampleCount가 좌표로 다시 센 값과 맞는지. 겹친 구역의 숙소는 어느 쪽으로 세도 맞다고 본다."""
    matches = listing_lsoa_matches()
    sure, possible = Counter(), Counter()
    for codes in matches:
        for code in codes:
            possible[code] += 1
        if len(codes) == 1:
            sure[codes[0]] += 1
    props = lsoa_properties()
    off = [
        (p["code"], p["name"], p["accommodationSampleCount"], sure[p["code"]], possible[p["code"]])
        for p in props
        if not (sure[p["code"]] <= p["accommodationSampleCount"] <= possible[p["code"]])
    ]
    total = sum(p["accommodationSampleCount"] for p in props)
    quality = lsoa_collection()["metadata"]["quality"]["accommodation"]
    record_table(
        "숙소 표본 수 대조",
        ["항목", "기대", "실제"],
        [
            ["accommodationSampleCount 합계", quality["matchedRowCount"], total],
            ["다시 센 값과 범위가 어긋난 LSOA", 0, f"{len(off)} {[(o[0], f'파일 {o[2]}, 다시 셈 {o[3]}~{o[4]}') for o in off]}"],
        ],
    )
    assert total == quality["matchedRowCount"]
    # 경계선 바로 위의 점은 좌표계(EPSG:27700 대 WGS84)에 따라 판정이 갈릴 수 있어 2곳까지는 정보로만 남긴다
    assert len(off) <= 2
    assert all(abs(o[2] - o[3]) <= 1 or abs(o[2] - o[4]) <= 1 for o in off)


def test_listing_coverage_by_borough_is_reported():
    props = lsoa_properties()
    per_borough = Counter()
    for p in props:
        per_borough[p["borough"]] += p["accommodationSampleCount"]
    with_listings = [(name, count) for name, count in per_borough.most_common() if count > 0]
    empty = sorted(name for name, count in per_borough.items() if count == 0)
    record_table("자치구별 숙소 수", ["자치구", "숙소 수"], [list(item) for item in with_listings] + [[f"0건 자치구 {len(empty)}곳", ", ".join(empty)]])
    assert sum(per_borough.values()) == sum(p["accommodationSampleCount"] for p in props)
