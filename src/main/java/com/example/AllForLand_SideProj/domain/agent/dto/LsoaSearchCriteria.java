package com.example.AllForLand_SideProj.domain.agent.dto;

import java.math.BigDecimal;
import java.util.List;

/** 검증·정규화가 끝난 LSOA 검색 조건. null인 조건은 적용하지 않는다. */
public record LsoaSearchCriteria(
        List<String> boroughs,
        Integer maxSafetyLevel,
        BigDecimal maxCrimeRate,
        BigDecimal minMedianPrice,
        BigDecimal maxMedianPrice,
        BigDecimal minGreenspacePercent,
        BigDecimal minPopulationDensity,
        BigDecimal maxPopulationDensity,
        boolean requirePrice,
        AgentLsoaSort sort,
        boolean ascending,
        int limit
) {
}
