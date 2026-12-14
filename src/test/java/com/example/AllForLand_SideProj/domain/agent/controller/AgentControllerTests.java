package com.example.AllForLand_SideProj.domain.agent.controller;

import com.example.AllForLand_SideProj.domain.agent.dto.*;
import com.example.AllForLand_SideProj.domain.agent.service.AgentQueryService;
import com.example.AllForLand_SideProj.global.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.util.List;
import java.util.NoSuchElementException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AgentControllerTests {

    private final AgentQueryService service = mock(AgentQueryService.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new AgentController(service))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

    private static LsoaSummary row() {
        return new LsoaSummary("E01000001", "City of London 001A", "City of London", null, null,
                new BigDecimal("80.57"), 3, new BigDecimal("16714.38"), 5, new BigDecimal("3.69"), 3);
    }

    @Test
    void searchBindsQueryParametersAndReturnsCompactJson() throws Exception {
        when(service.searchLsoas(any())).thenReturn(new LsoaSearchResponse(1, 1, "crimeRate", "asc", List.of(row())));

        mvc.perform(get("/api/agent/lsoas")
                        .param("borough", "Camden,Islington")
                        .param("maxSafetyLevel", "2")
                        .param("maxMedianPrice", "200")
                        .param("minGreenspacePercent", "10.5")
                        .param("hasPrice", "true")
                        .param("sort", "greenspacePercent")
                        .param("order", "desc")
                        .param("limit", "5"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].lsoaCode").value("E01000001"))
                .andExpect(jsonPath("$.items[0].crimeRate").value(80.57))
                .andExpect(jsonPath("$.items[0].medianPrice").doesNotExist());

        var captor = ArgumentCaptor.forClass(AgentLsoaQuery.class);
        verify(service).searchLsoas(captor.capture());
        var query = captor.getValue();
        assertEquals(List.of("Camden", "Islington"), query.borough());
        assertEquals(2, query.maxSafetyLevel());
        assertEquals(new BigDecimal("200"), query.maxMedianPrice());
        assertEquals(new BigDecimal("10.5"), query.minGreenspacePercent());
        assertEquals(Boolean.TRUE, query.hasPrice());
        assertEquals("greenspacePercent", query.sort());
        assertEquals("desc", query.order());
        assertEquals(5, query.limit());
    }

    @Test
    void invalidInputBecomesBadRequestWithMessage() throws Exception {
        when(service.searchLsoas(any())).thenThrow(new IllegalArgumentException("limit은 1~50 사이여야 합니다."));

        mvc.perform(get("/api/agent/lsoas").param("limit", "99"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("limit은 1~50 사이여야 합니다."));

        mvc.perform(get("/api/agent/lsoas").param("maxMedianPrice", "cheap"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").exists());
    }

    @Test
    void detailReturnsAllIndicatorsOrNotFound() throws Exception {
        when(service.lsoaDetail("E01000001")).thenReturn(new LsoaDetail("E01000001", "City of London 001A",
                "City of London", new BigDecimal("0.130"), 2172, new BigDecimal("16714.38"), 5, 175,
                new BigDecimal("80.57"), 3, null, 3, null, new BigDecimal("3.69"), 3, 2));
        when(service.lsoaDetail("E01999999")).thenThrow(new NoSuchElementException("LSOA를 찾을 수 없습니다: E01999999"));

        mvc.perform(get("/api/agent/lsoas/E01000001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lsoaCode").value("E01000001"))
                .andExpect(jsonPath("$.borough").value("City of London"))
                .andExpect(jsonPath("$.population").value(2172))
                .andExpect(jsonPath("$.listingCount").value(2));
        mvc.perform(get("/api/agent/lsoas/E01999999"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("LSOA를 찾을 수 없습니다: E01999999"));
    }

    @Test
    void boroughsAndIndicators() throws Exception {
        when(service.boroughs(any())).thenReturn(new BoroughSummaryResponse(1, 1, "crimeRate", "asc", List.of(
                new BoroughSummary("Camden", 133, 218000, 30000, new BigDecimal("137.61"), 4,
                        new BigDecimal("10000.00"), new BigDecimal("12.30"), 600, new BigDecimal("180.00")))));
        when(service.indicators()).thenReturn(List.of(new IndicatorInfo("crimeRate", "crimeRate", "safetyLevel",
                "desc", "unit", "src", List.of(1.0, 2.0, 3.0, 4.0), "1=매우 안전 … 5=위험")));

        mvc.perform(get("/api/agent/boroughs").param("borough", "Camden").param("sort", "crimeRate"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].borough").value("Camden"))
                .andExpect(jsonPath("$.items[0].crimeRate").value(137.61));
        var captor = ArgumentCaptor.forClass(AgentBoroughQuery.class);
        verify(service).boroughs(captor.capture());
        assertEquals(List.of("Camden"), captor.getValue().borough());

        mvc.perform(get("/api/agent/indicators"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].breaks[3]").value(4.0));
    }
}
