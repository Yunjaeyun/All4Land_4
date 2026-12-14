package com.example.AllForLand_SideProj.domain.agent.dto;

import java.util.List;

/** total은 조건에 맞는 전체 LSOA 수, items는 정렬 후 limit개. */
public record LsoaSearchResponse(
        int total,
        int returned,
        String sort,
        String order,
        List<LsoaSummary> items
) {
}
