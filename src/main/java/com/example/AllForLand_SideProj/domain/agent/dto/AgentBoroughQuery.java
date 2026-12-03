package com.example.AllForLand_SideProj.domain.agent.dto;

import java.util.List;

/** GET /api/agent/boroughs 쿼리 파라미터. 모두 선택. */
public record AgentBoroughQuery(
        List<String> borough,
        String sort,
        String order,
        Integer limit
) {
}
