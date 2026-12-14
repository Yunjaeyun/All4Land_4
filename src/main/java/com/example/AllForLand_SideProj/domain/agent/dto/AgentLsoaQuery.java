package com.example.AllForLand_SideProj.domain.agent.dto;

import java.math.BigDecimal;
import java.util.List;

/**
 * GET /api/agent/lsoas 쿼리 파라미터. 모두 선택이며 주어진 조건만 AND로 적용한다.
 * borough는 여러 번 주거나 쉼표로 이어 쓸 수 있다(OR).
 */
public record AgentLsoaQuery(
        List<String> borough,
        Integer maxSafetyLevel,
        BigDecimal maxCrimeRate,
        BigDecimal minMedianPrice,
        BigDecimal maxMedianPrice,
        BigDecimal minGreenspacePercent,
        BigDecimal minPopulationDensity,
        BigDecimal maxPopulationDensity,
        Boolean hasPrice,
        String sort,
        String order,
        Integer limit
) {
}
