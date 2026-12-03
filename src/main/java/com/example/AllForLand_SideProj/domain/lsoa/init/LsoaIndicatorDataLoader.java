package com.example.AllForLand_SideProj.domain.lsoa.init;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * lsoa_indicators 테이블을 만들고(없을 때만), 비어 있으면 주제도 GeoJSON의 LSOA 지표로 채운다.
 * 테이블은 JPA 엔티티가 아니라서 ddl-auto: update / validate 어느 쪽에서도 스키마 검증에 걸리지 않는다.
 */
@Slf4j
@Component
@Profile("!map-only")
@Order(1)
@RequiredArgsConstructor
public class LsoaIndicatorDataLoader implements ApplicationRunner {

    public static final String SCHEMA = "db/lsoa-indicators.sql";
    private static final String SOURCE = "static/data/london-lsoa-themes.json";
    private static final String INSERT_SQL = """
            INSERT INTO lsoa_indicators
                (lsoa_code, borough, area_km2, accommodation_median_price, accommodation_sample_count,
                 accommodation_level, population_density, population_level, greenspace_percent, greenspace_level)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (lsoa_code) DO NOTHING
            """;

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    @Override
    @Transactional
    public void run(ApplicationArguments args) throws IOException {
        createSchema();
        Integer count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM lsoa_indicators", Integer.class);
        if (count != null && count > 0) return;
        try (InputStream in = new ClassPathResource(SOURCE).getInputStream()) {
            int loaded = load(in);
            log.info("lsoa_indicators {}건 적재 완료", loaded);
        }
    }

    public void createSchema() throws IOException {
        try (InputStream in = new ClassPathResource(SCHEMA).getInputStream()) {
            jdbcTemplate.execute(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    /** GeoJSON FeatureCollection을 읽어 적재한다. 이미 있는 lsoa_code는 건너뛴다. */
    public int load(InputStream geoJson) {
        JsonNode features = objectMapper.readTree(geoJson).path("features");
        List<Object[]> rows = new ArrayList<>();
        for (JsonNode feature : features) {
            JsonNode p = feature.path("properties");
            String code = p.path("code").asString("");
            String borough = p.path("borough").asString("");
            if (code.isBlank() || borough.isBlank()) continue;
            rows.add(new Object[]{
                    code,
                    borough,
                    decimal(p, "areaKm2"),
                    decimal(p, "accommodationMedianPrice"),
                    p.path("accommodationSampleCount").asInt(0),
                    integer(p, "accommodationLevel"),
                    decimal(p, "populationDensity"),
                    integer(p, "populationLevel"),
                    decimal(p, "greenspacePercent"),
                    integer(p, "greenspaceLevel")
            });
        }
        jdbcTemplate.batchUpdate(INSERT_SQL, rows);
        return rows.size();
    }

    private static Object decimal(JsonNode properties, String field) {
        JsonNode value = properties.path(field);
        return value.isNumber() ? value.decimalValue() : null;
    }

    private static Integer integer(JsonNode properties, String field) {
        JsonNode value = properties.path(field);
        return value.isNumber() ? value.asInt() : null;
    }
}
