package com.example.AllForLand_SideProj.domain.agent.controller;

import com.example.AllForLand_SideProj.domain.agent.dto.*;
import com.example.AllForLand_SideProj.domain.agent.service.AgentQueryService;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * GeoAgent(Python AI 서버)의 도구가 HTTP로 호출하는 읽기 전용 공간 API.
 * 명세: docs/geoagent/agent-api.md. 모든 결과에 lsoaCode(또는 borough)를 넣어 지도 강조에 쓴다.
 */
@RestController
@RequestMapping("/api/agent")
@Profile("!map-only")
@RequiredArgsConstructor
public class AgentController {

    private final AgentQueryService agentQueryService;

    @GetMapping("/indicators")
    public List<IndicatorInfo> indicators() {
        return agentQueryService.indicators();
    }

    @GetMapping("/lsoas")
    public LsoaSearchResponse searchLsoas(AgentLsoaQuery query) {
        return agentQueryService.searchLsoas(query);
    }

    @GetMapping("/lsoas/{lsoaCode}")
    public LsoaDetail lsoa(@PathVariable String lsoaCode) {
        return agentQueryService.lsoaDetail(lsoaCode);
    }

    @GetMapping("/boroughs")
    public BoroughSummaryResponse boroughs(AgentBoroughQuery query) {
        return agentQueryService.boroughs(query);
    }
}
