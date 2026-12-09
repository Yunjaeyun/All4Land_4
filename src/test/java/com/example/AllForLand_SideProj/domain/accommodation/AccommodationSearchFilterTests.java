package com.example.AllForLand_SideProj.domain.accommodation;

import com.example.AllForLand_SideProj.domain.accommodation.dto.AccommodationSearchRequest;
import com.example.AllForLand_SideProj.domain.accommodation.dto.AccommodationSort;
import com.example.AllForLand_SideProj.domain.accommodation.entity.Accommodation;
import com.example.AllForLand_SideProj.domain.accommodation.enums.RoomType;
import com.example.AllForLand_SideProj.domain.accommodation.repository.AccommodationRepository;
import com.example.AllForLand_SideProj.domain.accommodation.service.AccommodationService;
import com.example.AllForLand_SideProj.domain.safetyzone.entity.SafetyZone;
import jakarta.persistence.criteria.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * [QA 1차] 단위 테스트(화이트박스) — 숙소 검색 필터가 만드는 조건식과 정렬.
 * JPA Criteria API를 가짜로 바꿔 "어떤 컬럼에 어떤 비교(이상·이하·같음)를 거는지"를 기록해 확인한다.
 * 실제 SQL 결과는 DB가 있어야 확인할 수 있다(2차). docs/testing/qa-report-1209.md
 */
class AccommodationSearchFilterTests {

    /** 조건 하나만 채운 요청을 만든다. */
    private static AccommodationSearchRequest request(Map<String, Object> v) {
        return new AccommodationSearchRequest(
                (String) v.get("keyword"), (RoomType) v.get("roomType"),
                (BigDecimal) v.get("minPrice"), (BigDecimal) v.get("maxPrice"),
                (Integer) v.get("guests"), (Integer) v.get("minBedrooms"), (Boolean) v.get("superhostOnly"),
                (Integer) v.get("maxSafetyLevel"), (BigDecimal) v.get("minSatisfaction"),
                (AccommodationSort) v.get("sort"), (Integer) v.get("page"), (Integer) v.get("size"),
                (Boolean) v.get("safestTop"), (String) v.get("lsoaCode"), (String) v.get("borough"));
    }

    /** Criteria API 호출을 기록하는 가짜. root.get("x")는 컬럼마다 같은 가짜 Path를 돌려준다. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static final class Criteria {
        final Root<Accommodation> root = mock(Root.class);
        final CriteriaQuery<?> query = mock(CriteriaQuery.class);
        final CriteriaBuilder cb = mock(CriteriaBuilder.class);
        final Join<Accommodation, SafetyZone> zone = mock(Join.class);
        final Map<String, Path> rootPaths = new java.util.HashMap<>();
        final Map<String, Path> zonePaths = new java.util.HashMap<>();
        final Expression<String> lowered = mock(Expression.class);

        Criteria() {
            when(root.join("safetyZone", JoinType.LEFT)).thenReturn((Join) zone);
            when(root.get(anyString())).thenAnswer(inv -> rootPaths.computeIfAbsent(inv.getArgument(0), k -> mock(Path.class)));
            when(zone.get(anyString())).thenAnswer(inv -> zonePaths.computeIfAbsent(inv.getArgument(0), k -> mock(Path.class)));
            when(cb.lower(any())).thenReturn(lowered);
            when(query.getResultType()).thenReturn((Class) Accommodation.class);
        }

        Path col(String name) { return root.get(name); }
        Path zoneCol(String name) { return zone.get(name); }

        Criteria apply(Map<String, Object> values) {
            Specification<Accommodation> spec = (Specification<Accommodation>)
                    ReflectionTestUtils.invokeMethod(AccommodationService.class, "toSpecification", request(values));
            spec.toPredicate(root, query, cb);
            return this;
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void noConditionsAddNoComparisons() {
        var c = new Criteria().apply(Map.of());
        verify(c.cb, never()).greaterThanOrEqualTo(any(Expression.class), any(Comparable.class));
        verify(c.cb, never()).lessThanOrEqualTo(any(Expression.class), any(Comparable.class));
        verify(c.cb, never()).equal(any(), any(Object.class));
        verify(c.cb, never()).like(any(), anyString(), anyChar());
        verify(c.cb, never()).isTrue(any());
        verify(c.query, never()).orderBy(any(Order[].class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void priceRangeIsInclusiveOnBothEnds() {
        var c = new Criteria().apply(Map.of("minPrice", new BigDecimal("0"), "maxPrice", new BigDecimal("43955.62")));
        verify(c.cb).greaterThanOrEqualTo(c.col("priceTotal"), new BigDecimal("0"));
        verify(c.cb).lessThanOrEqualTo(c.col("priceTotal"), new BigDecimal("43955.62"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void guestsAndBedroomsAndSatisfactionAreMinimums() {
        var c = new Criteria().apply(Map.of("guests", 6, "minBedrooms", 0, "minSatisfaction", new BigDecimal("100")));
        verify(c.cb).greaterThanOrEqualTo(c.col("maxGuests"), (Comparable) 6);
        verify(c.cb).greaterThanOrEqualTo(c.col("bedrooms"), (Comparable) 0);
        verify(c.cb).greaterThanOrEqualTo(c.col("satisfactionScore"), new BigDecimal("100"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void maxSafetyLevelIsAnUpperBoundOnTheZone() {
        var c = new Criteria().apply(Map.of("maxSafetyLevel", 3));
        verify(c.cb).lessThanOrEqualTo(c.zoneCol("safetyLevel"), (Comparable) 3);
    }

    @Test
    @SuppressWarnings("unchecked")
    void superhostOnlyFalseOrNullAddsNoFilter() {
        verify(new Criteria().apply(Map.of("superhostOnly", false)).cb, never()).isTrue(any());
        verify(new Criteria().apply(Map.of()).cb, never()).isTrue(any());
        var c = new Criteria().apply(Map.of("superhostOnly", true));
        verify(c.cb).isTrue(c.col("isSuperhost"));
    }

    @Test
    void roomTypeIsAnExactMatch() {
        var c = new Criteria().apply(Map.of("roomType", RoomType.SHARED_ROOM));
        verify(c.cb).equal(c.col("roomType"), RoomType.SHARED_ROOM);
    }

    @Test
    void keywordIsLowercasedTrimmedAndLikeWildcardsAreEscaped() {
        String[][] cases = {
                // 검색어, 기대 LIKE 패턴 (이스케이프 문자는 역슬래시)
                {"Camden", "%camden%"},
                {"  CAMDEN  ", "%camden%"},
                {"100%", "%100\\%%"},
                {"a_b", "%a\\_b%"},
                {"a\\b", "%a\\\\b%"},
                {"' OR 1=1 --", "%' or 1=1 --%"},
                {"전체 집", "%전체 집%"},
        };
        for (String[] kv : cases) {
            var c = new Criteria().apply(Map.of("keyword", kv[0]));
            // 숙소 이름과 LSOA 이름 두 곳에서 찾는다
            verify(c.cb, times(2)).like(c.lowered, kv[1], '\\');
        }
    }

    @Test
    void blankKeywordIsIgnored() {
        var c = new Criteria().apply(Map.of("keyword", "   "));
        verify(c.cb, never()).like(any(), anyString(), anyChar());
    }

    @Test
    void safestTopExcludesListingsOutsideZonesAndOrdersBySafetyThenCrimeRateThenPrice() {
        var c = new Criteria().apply(Map.of("safestTop", true));
        verify(c.cb).isNotNull(c.zoneCol("id"));
        var order = inOrder(c.cb);
        order.verify(c.cb).asc(c.zoneCol("safetyLevel"));
        order.verify(c.cb).asc(c.zoneCol("crimeRate"));
        order.verify(c.cb).asc(c.col("priceTotal"));
        order.verify(c.cb).asc(c.col("id"));
        verify(c.query).orderBy(any(Order[].class));
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void safestTopCountQueryHasNoOrderBy() {
        var c = new Criteria();
        when(c.query.getResultType()).thenReturn((Class) Long.class);
        c.apply(Map.of("safestTop", true));
        verify(c.query, never()).orderBy(any(Order[].class));
    }

    // ---- 정렬 --------------------------------------------------------------------

    @ParameterizedTest(name = "{0} → {1} {2}")
    @CsvSource({
            "PRICE_ASC, priceTotal, ASC",
            "PRICE_DESC, priceTotal, DESC",
            "SATISFACTION_DESC, satisfactionScore, DESC",
            "CITY_CENTER_ASC, distanceCityCenterKm, ASC",
            "METRO_ASC, distanceMetroKm, ASC",
    })
    void everySortPutsNullsLastAndBreaksTiesById(AccommodationSort sort, String property, Sort.Direction direction) {
        List<Sort.Order> orders = sort.toSort().toList();
        assertEquals(2, orders.size());
        assertEquals(property, orders.get(0).getProperty());
        assertEquals(direction, orders.get(0).getDirection());
        assertEquals(Sort.NullHandling.NULLS_LAST, orders.get(0).getNullHandling(), "값이 없는 숙소는 항상 뒤로");
        assertEquals("id", orders.get(1).getProperty());
        assertEquals(Sort.Direction.ASC, orders.get(1).getDirection());
    }

    // ---- 자치구 목록 ----------------------------------------------------------------

    @Test
    void boroughsStripTheLsoaSuffixAndAreDistinctAndSorted() {
        AccommodationRepository repository = mock(AccommodationRepository.class);
        when(repository.findAllLsoaNames()).thenReturn(List.of(
                "Westminster 013B", "Camden 001A", "Camden 028C", "Kensington and Chelsea 021D", "City of London 001F"));
        assertEquals(List.of("Camden", "City of London", "Kensington and Chelsea", "Westminster"),
                new AccommodationService(repository).boroughs());
    }

    @Test
    void boroughCountsMapNamesToNumbers() {
        AccommodationRepository repository = mock(AccommodationRepository.class);
        when(repository.countUniqueByBorough()).thenReturn(List.of(
                new Object[]{"Camden", 12L}, new Object[]{"Westminster", java.math.BigInteger.valueOf(7)}));
        assertEquals(Map.of("Camden", 12L, "Westminster", 7L), new AccommodationService(repository).boroughCounts());
    }
}
