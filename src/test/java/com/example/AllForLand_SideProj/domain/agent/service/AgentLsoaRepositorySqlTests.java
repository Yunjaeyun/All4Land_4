package com.example.AllForLand_SideProj.domain.agent.service;

import com.example.AllForLand_SideProj.domain.agent.dto.AgentLsoaQuery;
import com.example.AllForLand_SideProj.domain.agent.dto.AgentLsoaSort;
import com.example.AllForLand_SideProj.domain.agent.dto.LsoaSearchCriteria;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * [테스트 보고서] 보안 테스트(코드 수준, 화이트박스) — 공간 API의 SQL 조립(SQL 인젝션).
 * AgentLsoaRepository가 만드는 SQL 문자열을 가짜 NamedParameterJdbcTemplate으로 가로채,
 * 사용자 값은 항상 :이름 파라미터로만 가고 SQL 본문에는 고정된 정렬 컬럼만 들어가는지 확인한다. DB 없이 돈다.
 * docs/testing/test-report.md
 */
class AgentLsoaRepositorySqlTests {

    private static final String EVIL = "Camden') OR 1=1; DROP TABLE safety_zones; --";

    private final NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
    private final AgentLsoaRepository repository = new AgentLsoaRepository(jdbc);

    @SuppressWarnings("unchecked")
    private String capturedSql(ArgumentCaptor<SqlParameterSource> params) {
        var sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(sql.capture(), params.capture(), any(RowMapper.class));
        return sql.getValue();
    }

    @Test
    @SuppressWarnings("unchecked")
    void userValuesAreBoundAsParametersNeverConcatenated() {
        when(jdbc.query(anyString(), any(SqlParameterSource.class), any(RowMapper.class))).thenReturn(List.of());
        // 서비스 검증을 건너뛰고 저장소에 바로 악성 값을 넣어도
        repository.search(new LsoaSearchCriteria(List.of(EVIL), 2, new BigDecimal("1"), null, null, null, null, null,
                true, AgentLsoaSort.GREENSPACE_PERCENT, false, 10));

        var params = ArgumentCaptor.forClass(SqlParameterSource.class);
        String sql = capturedSql(params);
        assertFalse(sql.contains("DROP") || sql.contains("OR 1=1") || sql.contains("Camden"), sql);
        assertTrue(sql.contains("i.borough IN (:boroughs)"));
        assertTrue(sql.contains("ORDER BY i.greenspace_percent DESC NULLS LAST, z.lsoa_code"));
        assertTrue(sql.contains("LIMIT :limit"));
        var bound = (MapSqlParameterSource) params.getValue();
        assertEquals(List.of(EVIL), bound.getValue("boroughs"), "값은 파라미터로만 전달된다");
        assertEquals(10, bound.getValue("limit"));
    }

    @Test
    void everySortColumnIsAFixedIdentifier() {
        for (AgentLsoaSort sort : AgentLsoaSort.values()) {
            assertTrue(sort.column().matches("^[a-z]\\.[a-z_]+$"), sort.column());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"crimeRate; DROP TABLE x", "z.crime_rate", "1", "(SELECT 1)", "crime rate desc"})
    void sortNamesOutsideTheWhitelistAreRejected(String sort) {
        assertThrows(IllegalArgumentException.class, () -> AgentLsoaSort.parse(sort));
    }

    @Test
    void looseNormalizationStillMapsOnlyToFixedColumns() {
        // '_'·'-'를 지우고 비교하므로 "crimeRate--"도 CRIME_RATE로 받아들인다. SQL에는 enum의 고정 컬럼만 들어가 안전하다.
        assertEquals("z.crime_rate", AgentLsoaSort.parse("crimeRate--").column());
        assertEquals("z.crime_rate", AgentLsoaSort.parse("-crime_rate-").column());
    }

    @Test
    void serviceRejectsInjectionInOrderBoroughAndDetailCodeBeforeTheDatabase() {
        AgentLsoaRepository repo = mock(AgentLsoaRepository.class);
        when(repo.boroughNames()).thenReturn(List.of("Camden", "Islington"));
        var service = new AgentQueryService(repo, mock(ThemeIndicatorMetadata.class));

        assertThrows(IllegalArgumentException.class, () -> service.searchLsoas(new AgentLsoaQuery(
                null, null, null, null, null, null, null, null, null, null, "asc; DROP TABLE x", null)));
        assertThrows(IllegalArgumentException.class, () -> service.searchLsoas(new AgentLsoaQuery(
                List.of(EVIL), null, null, null, null, null, null, null, null, null, null, null)));
        assertThrows(IllegalArgumentException.class, () -> service.lsoaDetail("E01000001' OR '1'='1"));
        assertThrows(IllegalArgumentException.class, () -> service.lsoaDetail("../boroughs"));
        verify(repo, never()).search(any());
        verify(repo, never()).findDetail(anyString());
    }
}
