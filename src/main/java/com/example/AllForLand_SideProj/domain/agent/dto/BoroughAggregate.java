package com.example.AllForLand_SideProj.domain.agent.dto;

import java.math.BigDecimal;

/** DB에서 읽은 자치구별 합계. 비율 계산과 등급 부여는 서비스에서 한다. */
public record BoroughAggregate(
        String borough,
        int lsoaCount,
        long population,
        long crimeCount,
        BigDecimal areaKm2,
        BigDecimal greenspaceAreaWeighted,
        long listingCount,
        BigDecimal medianPrice
) {
}
