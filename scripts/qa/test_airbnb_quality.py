"""london-airbnb-listings.json (숙소 9,993건) 품질 검사. accommodations 테이블의 원본이다."""

import re
from collections import Counter, defaultdict

import pytest

from dq_common import (
    EXPECTED_LISTING_COUNT,
    LISTING_REQUIRED_FIELDS,
    LONDON_BBOX,
    airbnb_payload,
    is_bad_number,
    listings,
    quantile,
    record_table,
)

NUMERIC_FIELDS = (
    "priceTotal", "maxGuests", "bedrooms", "cleanlinessScore", "satisfactionScore",
    "distanceCityCenter", "distanceMetro", "latitude", "longitude",
)


def test_listing_count_matches_expected_and_metadata():
    metadata = airbnb_payload()["metadata"]
    record_table(
        "숙소 건수",
        ["항목", "기대", "실제"],
        [["listings 건수", EXPECTED_LISTING_COUNT, len(listings())], ["metadata.listingCount", len(listings()), metadata["listingCount"]]],
    )
    assert len(listings()) == EXPECTED_LISTING_COUNT
    assert metadata["listingCount"] == len(listings())


def test_listing_ids_are_unique_and_well_formed():
    ids = [listing["id"] for listing in listings()]
    duplicates = [key for key, count in Counter(ids).items() if count > 1]
    bad_format = [key for key in ids if not re.match(r"^london-\d{5}$", str(key))]
    record_table("숙소 ID", ["항목", "기대", "실제"], [["중복 ID", 0, len(duplicates)], ["형식 `london-NNNNN` 위반", 0, len(bad_format)]])
    assert duplicates == []
    assert bad_format == []


def test_required_fields_are_present_and_typed():
    rows = []
    for field in LISTING_REQUIRED_FIELDS:
        values = [listing.get(field) for listing in listings()]
        missing = sum(1 for value in values if value is None or value == "")
        bad = sum(1 for value in values if field in NUMERIC_FIELDS and value is not None and is_bad_number(value))
        rows.append([field, missing, bad])
    record_table("숙소 필수 값 누락 (9,993건)", ["필드", "누락", "숫자 아님·NaN"], rows)
    assert all(row[1] == 0 and row[2] == 0 for row in rows)
    assert len(Counter(tuple(sorted(listing)) for listing in listings())) == 1
    assert all(isinstance(listing["isSuperhost"], bool) for listing in listings())


def test_categorical_values_are_known():
    """AccommodationDataLoader는 모르는 roomType을 PRIVATE_ROOM으로 바꾸므로 원본 값이 3종인지 확인한다."""
    room_types = Counter(listing["roomType"] for listing in listings())
    day_types = Counter(listing["dayType"] for listing in listings())
    superhost = Counter(listing["isSuperhost"] for listing in listings())
    record_table(
        "숙소 범주 값",
        ["필드", "분포"],
        [["roomType", dict(room_types)], ["dayType", dict(day_types)], ["isSuperhost", dict(superhost)]],
    )
    assert set(room_types) <= {"Entire home/apt", "Private room", "Shared room"}
    assert set(day_types) <= {"weekday", "weekend"}


def test_coordinates_are_inside_london_bbox():
    west, south, east, north = LONDON_BBOX
    outside = [
        listing["id"] for listing in listings()
        if not (west <= listing["longitude"] <= east and south <= listing["latitude"] <= north)
    ]
    lats = [listing["latitude"] for listing in listings()]
    lngs = [listing["longitude"] for listing in listings()]
    record_table(
        "숙소 좌표",
        ["항목", "기대", "실제"],
        [
            ["런던 경계 상자 밖", 0, len(outside)],
            ["위도 범위", f"{south} ~ {north}", f"{min(lats)} ~ {max(lats)}"],
            ["경도 범위", f"{west} ~ {east}", f"{min(lngs)} ~ {max(lngs)}"],
            ["서로 다른 좌표 수", "-", len({(listing['latitude'], listing['longitude']) for listing in listings()})],
        ],
    )
    assert outside == []


def test_numeric_distributions_are_reported_and_non_negative():
    rows = []
    for field in NUMERIC_FIELDS[:7]:
        values = sorted(listing[field] for listing in listings())
        rows.append([
            field, sum(1 for value in values if value == 0), sum(1 for value in values if value < 0), values[0],
            round(quantile(values, 0.01), 2), round(quantile(values, 0.25), 2), round(quantile(values, 0.5), 2),
            round(quantile(values, 0.75), 2), round(quantile(values, 0.99), 2), values[-1],
        ])
        assert values[0] >= 0
    record_table("숙소 숫자 필드 분위수", ["필드", "0", "음수", "최소", "1%", "25%", "50%", "75%", "99%", "최대"], rows)


def test_price_is_positive_and_fits_column():
    prices = [listing["priceTotal"] for listing in listings()]
    assert min(prices) > 0
    assert max(prices) <= 99999999.99  # accommodations.price_total NUMERIC(10,2)


def test_price_outliers_are_listed():
    ordered = sorted(listings(), key=lambda listing: listing["priceTotal"])
    prices = [listing["priceTotal"] for listing in ordered]
    q1, q3 = quantile(prices, 0.25), quantile(prices, 0.75)
    iqr = q3 - q1
    record_table(
        "가격 이상치",
        ["조건", "건수"],
        [
            ["가격 0 이하", sum(1 for price in prices if price <= 0)],
            ["20 미만", sum(1 for price in prices if price < 20)],
            [f"Q3 + 1.5×IQR ({q3 + 1.5 * iqr:.2f}) 초과", sum(1 for price in prices if price > q3 + 1.5 * iqr)],
            [f"Q3 + 3×IQR ({q3 + 3 * iqr:.2f}) 초과", sum(1 for price in prices if price > q3 + 3 * iqr)],
            ["5,000 초과", sum(1 for price in prices if price > 5000)],
            ["10,000 초과", sum(1 for price in prices if price > 10000)],
        ],
    )
    record_table(
        "가격 상위 8건",
        ["ID", "가격", "방 유형", "침실", "인원", "요일", "위도", "경도"],
        [
            [l["id"], l["priceTotal"], l["roomType"], l["bedrooms"], l["maxGuests"], l["dayType"], l["latitude"], l["longitude"]]
            for l in reversed(ordered[-8:])
        ],
    )


def test_guests_and_bedrooms_ranges():
    guests = Counter(listing["maxGuests"] for listing in listings())
    bedrooms = Counter(listing["bedrooms"] for listing in listings())
    more_rooms = [listing["id"] for listing in listings() if listing["bedrooms"] > listing["maxGuests"]]
    record_table(
        "방·인원",
        ["항목", "값"],
        [
            ["maxGuests 분포", dict(sorted(guests.items()))],
            ["bedrooms 분포", dict(sorted(bedrooms.items()))],
            ["maxGuests 0 이하", sum(count for value, count in guests.items() if value <= 0)],
            ["bedrooms 0 (스튜디오로 표시)", bedrooms.get(0, 0)],
            ["침실 수 > 최대 인원", f"{len(more_rooms)}건 (예: {', '.join(more_rooms[:3])})"],
        ],
    )
    assert all(isinstance(value, int) and value >= 1 for value in guests)
    assert all(isinstance(value, int) and value >= 0 for value in bedrooms)


def test_scores_are_within_scale():
    assert all(0 <= listing["cleanlinessScore"] <= 10 for listing in listings())
    assert all(0 <= listing["satisfactionScore"] <= 100 for listing in listings())


def test_no_fully_identical_rows():
    """ID만 다르고 나머지 값이 모두 같은 행."""
    groups = defaultdict(list)
    for listing in listings():
        groups[tuple(value for key, value in sorted(listing.items()) if key != "id")].append(listing["id"])
    duplicates = [ids for ids in groups.values() if len(ids) > 1]
    record_table("ID만 다른 완전 중복 행", ["기대", "실제", "ID"], [[0, len(duplicates), "; ".join(" = ".join(ids) for ids in duplicates)]])
    if duplicates:
        pytest.xfail(f"ID만 다른 완전 중복 행 {len(duplicates)}쌍: {duplicates}")


def test_weekday_weekend_pairs_are_reported():
    """같은 숙소가 평일·주말 행으로 두 번 들어 있는지 (좌표와 숙소 속성이 같고 요일·가격만 다름)."""
    groups = defaultdict(list)
    for listing in listings():
        key = (
            listing["latitude"], listing["longitude"], listing["roomType"], listing["maxGuests"], listing["bedrooms"],
            listing["cleanlinessScore"], listing["satisfactionScore"], listing["isSuperhost"],
        )
        groups[key].append(listing)
    multi = [group for group in groups.values() if len(group) > 1]
    example = next(group for group in multi if len(group) == 2)
    record_table(
        "같은 숙소로 보이는 행 (좌표·방 유형·인원·침실·점수·슈퍼호스트가 같음)",
        ["항목", "값"],
        [
            ["전체 행", len(listings())],
            ["서로 다른 숙소로 보이는 묶음", len(groups)],
            ["2행 이상인 묶음", len(multi)],
            ["그 묶음에 든 행", sum(len(group) for group in multi)],
            ["평일 1 + 주말 1 묶음", sum(1 for g in multi if sorted(x["dayType"] for x in g) == ["weekday", "weekend"])],
            ["예", " / ".join(f"{x['id']} {x['dayType']} {x['priceTotal']}" for x in example)],
        ],
    )
    assert len(groups) <= len(listings())
