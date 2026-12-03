package com.example.AllForLand_SideProj.domain.agent.dto;

import java.math.BigDecimal;

/** 순위/필터 결과 한 행. 등급은 모두 1(낮음)~5(높음), 치안은 1=매우 안전 … 5=위험. */
public record LsoaSummary(
        String lsoaCode,
        String lsoaName,
        String borough,
        BigDecimal medianPrice,
        Integer priceLevel,
        BigDecimal crimeRate,
        Integer safetyLevel,
        BigDecimal populationDensity,
        Integer populationLevel,
        BigDecimal greenspacePercent,
        Integer greenspaceLevel
) {
}
