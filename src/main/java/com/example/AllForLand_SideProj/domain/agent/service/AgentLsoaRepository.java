package com.example.AllForLand_SideProj.domain.agent.service;

import com.example.AllForLand_SideProj.domain.agent.dto.BoroughAggregate;
import com.example.AllForLand_SideProj.domain.agent.dto.LsoaDetail;
import com.example.AllForLand_SideProj.domain.agent.dto.LsoaSearchCriteria;
import com.example.AllForLand_SideProj.domain.agent.dto.LsoaSummary;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * safety_zones(경계·인구·치안)와 lsoa_indicators(가격·인구밀도·녹지·자치구)를 lsoa_code로 묶어 읽는다.
 * 읽기 전용이며 geometry는 읽지 않는다.
 */
@Repository
@Profile("!map-only")
@RequiredArgsConstructor
public class AgentLsoaRepository {

    private static final String FROM = """
            FROM safety_zones z
            JOIN lsoa_indicators i ON i.lsoa_code = z.lsoa_code
            """;

    private final NamedParameterJdbcTemplate jdbc;

    public record SearchResult(int total, List<LsoaSummary> items) {}

    public SearchResult search(LsoaSearchCriteria c) {
        List<String> where = new ArrayList<>();
        MapSqlParameterSource params = new MapSqlParameterSource();
        if (c.boroughs() != null && !c.boroughs().isEmpty()) {
            where.add("i.borough IN (:boroughs)");
            params.addValue("boroughs", c.boroughs());
        }
        condition(where, params, "z.safety_level <= :maxSafetyLevel", "maxSafetyLevel", c.maxSafetyLevel());
        condition(where, params, "z.crime_rate <= :maxCrimeRate", "maxCrimeRate", c.maxCrimeRate());
        condition(where, params, "i.accommodation_median_price >= :minMedianPrice", "minMedianPrice", c.minMedianPrice());
        condition(where, params, "i.accommodation_median_price <= :maxMedianPrice", "maxMedianPrice", c.maxMedianPrice());
        condition(where, params, "i.greenspace_percent >= :minGreenspacePercent", "minGreenspacePercent", c.minGreenspacePercent());
        condition(where, params, "i.population_density >= :minPopulationDensity", "minPopulationDensity", c.minPopulationDensity());
        condition(where, params, "i.population_density <= :maxPopulationDensity", "maxPopulationDensity", c.maxPopulationDensity());
        if (c.requirePrice()) where.add("i.accommodation_median_price IS NOT NULL");
        params.addValue("limit", c.limit());

        // 정렬 컬럼은 AgentLsoaSort에 고정된 값만 들어간다 (사용자 입력 문자열을 SQL에 넣지 않는다)
        String sql = """
                SELECT z.lsoa_code, z.lsoa_name, i.borough,
                       i.accommodation_median_price, i.accommodation_level,
                       z.crime_rate, z.safety_level,
                       i.population_density, i.population_level,
                       i.greenspace_percent, i.greenspace_level,
                       COUNT(*) OVER () AS total_matched
                """ + FROM
                + (where.isEmpty() ? "" : "WHERE " + String.join(" AND ", where) + "\n")
                + "ORDER BY " + c.sort().column() + (c.ascending() ? " ASC" : " DESC") + " NULLS LAST, z.lsoa_code\n"
                + "LIMIT :limit";

        int[] total = {0};
        List<LsoaSummary> items = jdbc.query(sql, params, (rs, rowNum) -> {
            total[0] = rs.getInt("total_matched");
            return new LsoaSummary(
                    rs.getString("lsoa_code"),
                    rs.getString("lsoa_name"),
                    rs.getString("borough"),
                    rs.getBigDecimal("accommodation_median_price"),
                    integer(rs, "accommodation_level"),
                    rs.getBigDecimal("crime_rate"),
                    integer(rs, "safety_level"),
                    rs.getBigDecimal("population_density"),
                    integer(rs, "population_level"),
                    rs.getBigDecimal("greenspace_percent"),
                    integer(rs, "greenspace_level"));
        });
        // limit >= 1이므로 결과가 비면 조건에 맞는 LSOA도 0건이다
        return new SearchResult(total[0], items);
    }

    public Optional<LsoaDetail> findDetail(String lsoaCode) {
        String sql = """
                SELECT z.lsoa_code, z.lsoa_name, i.borough, i.area_km2,
                       z.population, i.population_density, i.population_level,
                       z.crime_count, z.crime_rate, z.safety_level,
                       i.accommodation_median_price, i.accommodation_sample_count, i.accommodation_level,
                       i.greenspace_percent, i.greenspace_level,
                       (SELECT COUNT(*) FROM accommodations a WHERE a.safety_zone_id = z.safety_zone_id) AS listing_count
                """ + FROM + "WHERE z.lsoa_code = :code";
        return jdbc.query(sql, new MapSqlParameterSource("code", lsoaCode), (rs, rowNum) -> new LsoaDetail(
                rs.getString("lsoa_code"),
                rs.getString("lsoa_name"),
                rs.getString("borough"),
                rs.getBigDecimal("area_km2"),
                integer(rs, "population"),
                rs.getBigDecimal("population_density"),
                integer(rs, "population_level"),
                integer(rs, "crime_count"),
                rs.getBigDecimal("crime_rate"),
                integer(rs, "safety_level"),
                rs.getBigDecimal("accommodation_median_price"),
                integer(rs, "accommodation_sample_count"),
                integer(rs, "accommodation_level"),
                rs.getBigDecimal("greenspace_percent"),
                integer(rs, "greenspace_level"),
                rs.getLong("listing_count"))).stream().findFirst();
    }

    /** 자치구별 합계. 인구가 0 이하인 LSOA는 사건률 분자·분모에서 함께 뺀다. */
    public List<BoroughAggregate> boroughAggregates() {
        String sql = """
                WITH zone AS (
                    SELECT i.borough,
                           COUNT(*) AS lsoa_count,
                           COALESCE(SUM(z.population) FILTER (WHERE z.population > 0), 0) AS population,
                           COALESCE(SUM(z.crime_count) FILTER (WHERE z.population > 0), 0) AS crime_count,
                           SUM(i.area_km2) AS area_km2,
                           SUM(i.greenspace_percent * i.area_km2) AS greenspace_weighted
                """ + FROM + """
                    GROUP BY i.borough
                ), listing AS (
                    SELECT i.borough,
                           COUNT(*) AS listing_count,
                           percentile_cont(0.5) WITHIN GROUP (ORDER BY a.price_total) AS median_price
                    FROM accommodations a
                    JOIN safety_zones z ON z.safety_zone_id = a.safety_zone_id
                    JOIN lsoa_indicators i ON i.lsoa_code = z.lsoa_code
                    GROUP BY i.borough
                )
                SELECT zone.*, COALESCE(listing.listing_count, 0) AS listing_count, listing.median_price
                FROM zone LEFT JOIN listing ON listing.borough = zone.borough
                ORDER BY zone.borough
                """;
        return jdbc.query(sql, (rs, rowNum) -> new BoroughAggregate(
                rs.getString("borough"),
                rs.getInt("lsoa_count"),
                rs.getLong("population"),
                rs.getLong("crime_count"),
                rs.getBigDecimal("area_km2"),
                rs.getBigDecimal("greenspace_weighted"),
                rs.getLong("listing_count"),
                rs.getBigDecimal("median_price")));
    }

    public List<String> boroughNames() {
        return jdbc.getJdbcTemplate().queryForList(
                "SELECT DISTINCT borough FROM lsoa_indicators ORDER BY borough", String.class);
    }

    private static void condition(List<String> where, MapSqlParameterSource params,
                                  String clause, String name, Object value) {
        if (value == null) return;
        where.add(clause);
        params.addValue(name, value);
    }

    private static Integer integer(ResultSet rs, String column) throws SQLException {
        int value = rs.getInt(column);
        return rs.wasNull() ? null : value;
    }
}
