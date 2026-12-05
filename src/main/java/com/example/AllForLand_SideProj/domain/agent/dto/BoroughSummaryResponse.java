package com.example.AllForLand_SideProj.domain.agent.dto;

import java.util.List;

public record BoroughSummaryResponse(
        int total,
        int returned,
        String sort,
        String order,
        List<BoroughSummary> items
) {
}
