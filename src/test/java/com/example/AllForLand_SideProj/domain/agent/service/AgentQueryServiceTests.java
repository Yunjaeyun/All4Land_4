package com.example.AllForLand_SideProj.domain.agent.service;

import com.example.AllForLand_SideProj.domain.agent.dto.*;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class AgentQueryServiceTests {

    private final AgentLsoaRepository repository = mock(AgentLsoaRepository.class);
    private final AgentQueryService service = new AgentQueryService(repository, metadata());

    private static ThemeIndicatorMetadata metadata() {
        String json = """
                {"metadata":{"indicators":{
                  "safety":{"breaks":[50.84,73.57,100.38,147.06]},
                  "accommodation":{"breaks":[105.05,165.45,261.42,421.44]},
                  "population":{"breaks":[1,2,3,4]},
                  "greenspace":{"breaks":[1.48,5.69,16.66]}}}}
                """;
        try {
            return new ThemeIndicatorMetadata(new JsonMapper(), new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static AgentLsoaQuery query(List<String> borough, String sort, String order, Integer limit) {
        return new AgentLsoaQuery(borough, null, null, null, null, null, null, null, null, sort, order, limit);
    }

    private LsoaSearchCriteria captureSearch(AgentLsoaQuery query) {
        when(repository.search(any())).thenReturn(new AgentLsoaRepository.SearchResult(0, List.of()));
        service.searchLsoas(query);
        var captor = ArgumentCaptor.forClass(LsoaSearchCriteria.class);
        verify(repository).search(captor.capture());
        return captor.getValue();
    }

    @Test
    void searchDefaultsToSafestFirstWithTenResults() {
        var criteria = captureSearch(query(null, null, null, null));

        assertEquals(AgentLsoaSort.CRIME_RATE, criteria.sort());
        assertTrue(criteria.ascending());
        assertEquals(10, criteria.limit());
        assertEquals(List.of(), criteria.boroughs());
        assertFalse(criteria.requirePrice());
    }

    @Test
    void searchAcceptsLooseSortNamesAndPerSortDefaultDirection() {
        assertEquals(AgentLsoaSort.GREENSPACE_PERCENT, AgentLsoaSort.parse("greenspace_percent"));
        assertEquals(AgentLsoaSort.MEDIAN_PRICE, AgentLsoaSort.parse("MEDIAN_PRICE"));
        assertEquals(AgentLsoaSort.POPULATION_DENSITY, AgentLsoaSort.parse("populationDensity"));

        var criteria = captureSearch(query(null, "greenspacePercent", null, 50));
        assertFalse(criteria.ascending(), "greenspace defaults to most green first");
        assertEquals(50, criteria.limit());
    }

    @Test
    void searchResolvesBoroughsCaseInsensitivelyIncludingCommaLists() {
        when(repository.boroughNames()).thenReturn(List.of("Camden", "City of London", "Islington"));

        var criteria = captureSearch(query(List.of("camden, ISLINGTON", "Camden"), "medianPrice", "desc", 5));

        assertEquals(List.of("Camden", "Islington"), criteria.boroughs());
        assertFalse(criteria.ascending());
    }

    @Test
    void searchRejectsInvalidInputWithReadableMessage() {
        when(repository.boroughNames()).thenReturn(List.of("Camden"));

        var unknownBorough = assertThrows(IllegalArgumentException.class,
                () -> service.searchLsoas(query(List.of("Gotham"), null, null, null)));
        assertTrue(unknownBorough.getMessage().contains("Camden"), "lists the valid boroughs");

        var unknownSort = assertThrows(IllegalArgumentException.class,
                () -> service.searchLsoas(query(null, "price", null, null)));
        assertTrue(unknownSort.getMessage().contains("medianPrice"));

        assertThrows(IllegalArgumentException.class, () -> service.searchLsoas(query(null, null, "up", null)));
        assertThrows(IllegalArgumentException.class, () -> service.searchLsoas(query(null, null, null, 51)));
        assertThrows(IllegalArgumentException.class, () -> service.searchLsoas(query(null, null, null, 0)));
        assertThrows(IllegalArgumentException.class, () -> service.searchLsoas(new AgentLsoaQuery(
                null, 6, null, null, null, null, null, null, null, null, null, null)));
        assertThrows(IllegalArgumentException.class, () -> service.searchLsoas(new AgentLsoaQuery(
                null, null, null, new BigDecimal("300"), new BigDecimal("100"), null, null, null, null, null, null, null)));
        verify(repository, never()).search(any());
    }

    @Test
    void searchPassesFiltersAndReportsTotals() {
        var row = new LsoaSummary("E01000001", "City of London 001A", "City of London", null, null,
                new BigDecimal("80.57"), 3, new BigDecimal("16714.38"), 5, new BigDecimal("3.69"), 3);
        when(repository.search(any())).thenReturn(new AgentLsoaRepository.SearchResult(42, List.of(row)));

        var response = service.searchLsoas(new AgentLsoaQuery(null, 2, null, null, new BigDecimal("200"),
                new BigDecimal("10"), null, null, true, "medianPrice", null, 1));

        assertEquals(42, response.total());
        assertEquals(1, response.returned());
        assertEquals("medianPrice", response.sort());
        assertEquals("asc", response.order());
        assertEquals("E01000001", response.items().getFirst().lsoaCode());
        var captor = ArgumentCaptor.forClass(LsoaSearchCriteria.class);
        verify(repository).search(captor.capture());
        assertEquals(2, captor.getValue().maxSafetyLevel());
        assertEquals(new BigDecimal("200"), captor.getValue().maxMedianPrice());
        assertEquals(new BigDecimal("10"), captor.getValue().minGreenspacePercent());
        assertTrue(captor.getValue().requirePrice());
    }

    @Test
    void detailNormalizesCodeAndReportsMissing() {
        var detail = new LsoaDetail("E01000001", "City of London 001A", "City of London", new BigDecimal("0.130"),
                2172, new BigDecimal("16714.38"), 5, 175, new BigDecimal("80.57"), 3, null, 3, null,
                new BigDecimal("3.69"), 3, 4);
        when(repository.findDetail("E01000001")).thenReturn(Optional.of(detail));
        when(repository.findDetail("E01999999")).thenReturn(Optional.empty());

        assertEquals(detail, service.lsoaDetail(" e01000001 "));
        assertThrows(NoSuchElementException.class, () -> service.lsoaDetail("E01999999"));
        assertThrows(IllegalArgumentException.class, () -> service.lsoaDetail("Camden"));
    }

    @Test
    void boroughCrimeRateIsTotalIncidentsOverTotalPopulationNotAverageOfLsoaRates() {
        // LSOA A: 10건/100명 (100.0), LSOA B: 10건/1,000명 (10.0) → 단순 평균 55.0, 올바른 값 20/1,100×1000 = 18.18
        var aggregate = new BoroughAggregate("Camden", 2, 1100, 20,
                new BigDecimal("2.000"), new BigDecimal("30.000"), 7, new BigDecimal("150.5"));

        var summary = service.summarize(aggregate);

        assertEquals(new BigDecimal("18.18"), summary.crimeRate());
        assertEquals(1, summary.safetyLevel(), "18.18 is below the first safety break 50.84");
        assertEquals(new BigDecimal("550.00"), summary.populationDensity());
        assertEquals(new BigDecimal("15.00"), summary.greenspacePercent(), "area weighted");
        assertEquals(new BigDecimal("150.50"), summary.medianPrice());
        assertEquals(7, summary.listingCount());
    }

    @Test
    void boroughSafetyLevelUsesThemeBreaksAndMissingPopulationIsNull() {
        assertEquals(3, service.summarize(new BoroughAggregate("A", 1, 1000, 80, BigDecimal.ONE, BigDecimal.ZERO, 0, null)).safetyLevel());
        assertEquals(5, service.summarize(new BoroughAggregate("B", 1, 1000, 200, BigDecimal.ONE, BigDecimal.ZERO, 0, null)).safetyLevel());
        var empty = service.summarize(new BoroughAggregate("C", 1, 0, 0, BigDecimal.ZERO, null, 0, null));
        assertNull(empty.crimeRate());
        assertNull(empty.safetyLevel());
        assertNull(empty.populationDensity());
        assertNull(empty.medianPrice());
    }

    @Test
    void boroughsSortFilterAndLimit() {
        when(repository.boroughNames()).thenReturn(List.of("Camden", "Hackney", "Westminster"));
        when(repository.boroughAggregates()).thenReturn(List.of(
                new BoroughAggregate("Camden", 1, 1000, 100, BigDecimal.ONE, BigDecimal.TEN, 3, new BigDecimal("200")),
                new BoroughAggregate("Hackney", 1, 1000, 50, BigDecimal.ONE, BigDecimal.ONE, 0, null),
                new BoroughAggregate("Westminster", 1, 1000, 300, BigDecimal.ONE, BigDecimal.ZERO, 9, new BigDecimal("400"))));

        var safest = service.boroughs(new AgentBoroughQuery(null, null, null, null));
        assertEquals(3, safest.total());
        assertEquals(List.of("Hackney", "Camden", "Westminster"),
                safest.items().stream().map(BoroughSummary::borough).toList());
        assertEquals("crimeRate", safest.sort());

        var cheapest = service.boroughs(new AgentBoroughQuery(null, "median_price", "desc", 2));
        assertEquals(List.of("Westminster", "Camden"), cheapest.items().stream().map(BoroughSummary::borough).toList(),
                "null prices go last even in descending order");

        var filtered = service.boroughs(new AgentBoroughQuery(List.of("camden,westminster"), "borough", null, null));
        assertEquals(2, filtered.total());
        assertEquals(List.of("Camden", "Westminster"), filtered.items().stream().map(BoroughSummary::borough).toList());

        assertThrows(IllegalArgumentException.class, () -> service.boroughs(new AgentBoroughQuery(null, "safety", null, null)));
    }

    @Test
    void indicatorsExposeBreaksFromThemeMetadata() {
        var indicators = service.indicators();

        assertEquals(List.of("medianPrice", "crimeRate", "populationDensity", "greenspacePercent"),
                indicators.stream().map(IndicatorInfo::key).toList());
        assertEquals(List.of(50.84, 73.57, 100.38, 147.06), indicators.get(1).breaks());
        assertEquals("safetyLevel", indicators.get(1).levelField());
    }
}
