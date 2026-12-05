package com.example.AllForLand_SideProj.domain.agent.service;

import org.springframework.context.annotation.Profile;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * 주제도 GeoJSON의 metadata(지표 설명·등급 구간)만 보관한다. 경계는 버린다.
 * 자치구 치안 등급은 지도·여행지 순위(RegionCatalog)와 같은 safety breaks로 매긴다.
 */
@Component
@Profile("!map-only")
public class ThemeIndicatorMetadata {

    private final JsonNode indicators;

    @org.springframework.beans.factory.annotation.Autowired
    public ThemeIndicatorMetadata(ObjectMapper mapper) throws IOException {
        this(mapper, new ClassPathResource("static/data/london-lsoa-themes.json").getInputStream());
    }

    public ThemeIndicatorMetadata(ObjectMapper mapper, InputStream input) throws IOException {
        try (input) {
            indicators = mapper.readTree(input).path("metadata").path("indicators");
        }
    }

    /** 지표(accommodation, safety, population, greenspace)의 등급 경계값. 없으면 빈 목록. */
    public List<Double> breaks(String indicator) {
        List<Double> result = new ArrayList<>();
        for (JsonNode value : indicators.path(indicator).path("breaks")) result.add(value.asDouble());
        return result;
    }

    /** 경계값 4개로 1~5 등급을 매긴다 (값이 경계를 넘을 때마다 +1, RegionCatalog와 같은 규칙). */
    public Integer safetyLevel(Double crimeRate) {
        List<Double> breaks = breaks("safety");
        if (crimeRate == null || breaks.size() != 4) return null;
        int level = 1;
        for (double limit : breaks) if (crimeRate > limit) level++;
        return level;
    }
}
