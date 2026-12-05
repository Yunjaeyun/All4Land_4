package com.example.AllForLand_SideProj.domain.agent.dto;

import java.math.BigDecimal;

/**
 * 자치구 집계. crimeRate = 사건 수 합 / 인구 합 × 1000 (LSOA 사건률의 단순 평균이 아님).
 * populationDensity = 인구 합 / 면적 합, greenspacePercent = LSOA 면적 가중 평균,
 * medianPrice = 자치구 안 숙소 전체 가격의 중위값.
 */
public record BoroughSummary(
        String borough,
        int lsoaCount,
        long population,
        long crimeCount,
        BigDecimal crimeRate,
        Integer safetyLevel,
        BigDecimal populationDensity,
        BigDecimal greenspacePercent,
        long listingCount,
        BigDecimal medianPrice
) {
}
