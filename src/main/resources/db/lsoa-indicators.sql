-- LSOA 주제도 지표 (london-lsoa-themes.json). safety_zones와 lsoa_code로 1:1 연결한다.
-- JPA 엔티티가 아니므로 ddl-auto(update/validate)와 무관하며, LsoaIndicatorDataLoader가 시작 시 실행한다.
-- 여러 번 실행해도 안전하다. layer-db 등 수동 관리 DB에도 그대로 적용할 수 있다.
CREATE TABLE IF NOT EXISTS lsoa_indicators (
    lsoa_code                  VARCHAR(10)   PRIMARY KEY,
    borough                    VARCHAR(50)   NOT NULL,
    area_km2                   NUMERIC(8, 3),
    accommodation_median_price NUMERIC(10, 2),
    accommodation_sample_count INTEGER       NOT NULL DEFAULT 0,
    accommodation_level        SMALLINT,
    population_density         NUMERIC(10, 2),
    population_level           SMALLINT,
    greenspace_percent         NUMERIC(5, 2),
    greenspace_level           SMALLINT,
    loaded_at                  TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS ix_lsoa_indicators_borough ON lsoa_indicators (borough);
