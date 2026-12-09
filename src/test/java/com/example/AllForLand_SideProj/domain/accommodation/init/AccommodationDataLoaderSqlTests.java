package com.example.AllForLand_SideProj.domain.accommodation.init;

import org.junit.jupiter.api.Test;

import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * [QA 1차 수정] 데이터 문제 D-2·D-3 — 숙소 적재 SQL의 문자열만 확인한다.
 * 이 SQL은 PostGIS가 있어야 실행되므로 여기서는 "정렬이 들어갔는지, 가까운 구역 찾기가 들어갔는지, 파라미터 수가 맞는지"만 본다.
 * 실제 적재 결과(겹치는 38건이 고정되는지, 34건이 붙는지)는 2차(DB 필요)에서 확인한다. docs/testing/defect-fix-log.md
 */
class AccommodationDataLoaderSqlTests {

    private static final String SQL = AccommodationDataLoader.INSERT_SQL.replaceAll("\\s+", " ");

    private static int count(String text, String part) {
        return text.split(Pattern.quote(part), -1).length - 1;
    }

    /** D-2: 정렬 없는 LIMIT 1이 없어야 한다. 모든 LIMIT 1 앞에 lsoa_code 정렬이 있다. */
    @Test
    void d2_everyLimitOneIsOrderedByLsoaCode() {
        assertEquals(2, count(SQL, "LIMIT 1"));
        assertEquals(2, count(SQL, "z.lsoa_code LIMIT 1"), SQL);
        assertTrue(SQL.contains("WHERE ST_Covers(z.geometry, p.point) ORDER BY z.lsoa_code LIMIT 1"), SQL);
    }

    /** D-3: 덮는 구역이 없으면 200m 안에서 가장 가까운 구역. 거리가 같으면 lsoa_code 순으로 고정. */
    @Test
    void d3_fallsBackToTheNearestZoneWithin200Meters() {
        assertEquals(200, AccommodationDataLoader.NEAREST_ZONE_LIMIT_METERS);
        assertTrue(SQL.contains("SELECT COALESCE( (SELECT z.safety_zone_id FROM safety_zones z WHERE ST_Covers"), SQL);
        assertTrue(SQL.contains("ST_DWithin(z.geometry::geography, p.point::geography, 200)"), SQL);
        assertTrue(SQL.contains("ORDER BY ST_Distance(z.geometry::geography, p.point::geography), z.lsoa_code LIMIT 1"), SQL);
        assertTrue(SQL.indexOf("ST_Covers") < SQL.indexOf("ST_DWithin"), "덮는 구역을 먼저 찾는다");
        // 사전 조건(공간 인덱스용)은 200m보다 넓어야 한다: 0.005도 = 위도 약 556m, 런던(북위 51.5도) 경도 약 346m
        assertTrue(SQL.contains("z.geometry && ST_Expand(p.point, 0.005)"), SQL);
        assertTrue(0.005 * 111_320 * Math.cos(Math.toRadians(51.7)) > 200);
    }

    /** 파라미터 수와 순서는 전과 같다: (경도, 위도) + 열 12개. run()이 만드는 행 배열과 맞아야 한다. */
    @Test
    void parameterCountAndOrderAreUnchanged() {
        assertEquals(14, count(SQL, "?"));
        int point = SQL.indexOf("ST_SetSRID(ST_MakePoint(?, ?), 4326)");
        assertTrue(point > 0, SQL);
        assertEquals(point + "ST_SetSRID(ST_MakePoint(".length(), SQL.indexOf('?'), "첫 두 파라미터가 경도·위도");
        assertEquals(1, count(SQL, "ST_MakePoint"), "좌표는 한 번만 받는다");
        assertTrue(SQL.endsWith("?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, now(), now()) "), SQL);
        assertEquals(15, count(SQL.substring(SQL.indexOf('('), SQL.indexOf("VALUES")), ",") + 1, "열 15개");
    }

    @Test
    void parenthesesAreBalanced() {
        assertEquals(count(SQL, "("), count(SQL, ")"));
    }
}
