package com.example.AllForLand_SideProj.domain.agent.dto;

import java.math.BigDecimal;

/** LSOA 하나의 모든 지표. */
public record LsoaDetail(
        String lsoaCode,
        String lsoaName,
        String borough,
        BigDecimal areaKm2,
        Integer population,
        BigDecimal populationDensity,
        Integer populationLevel,
        Integer crimeCount,
        BigDecimal crimeRate,
        Integer safetyLevel,
        BigDecimal medianPrice,
        Integer priceSampleCount,
        Integer priceLevel,
        BigDecimal greenspacePercent,
        Integer greenspaceLevel,
        long listingCount
) {
}
