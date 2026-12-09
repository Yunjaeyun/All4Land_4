package com.example.AllForLand_SideProj.domain.lsoa;

import com.example.AllForLand_SideProj.domain.agent.controller.AgentController;
import com.example.AllForLand_SideProj.domain.agent.dto.LsoaDetail;
import com.example.AllForLand_SideProj.domain.agent.service.AgentLsoaRepository;
import com.example.AllForLand_SideProj.domain.agent.service.AgentQueryService;
import com.example.AllForLand_SideProj.domain.agent.service.ThemeIndicatorMetadata;
import com.example.AllForLand_SideProj.domain.user.repository.UserRepository;
import com.example.AllForLand_SideProj.global.config.SecurityConfig;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static com.example.AllForLand_SideProj.qa.QaWebSupport.session;
import static com.example.AllForLand_SideProj.qa.QaWebSupport.withCsrf;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * [QA 1차] 통합 테스트 — LSOA 지표 API(/api/agent/lsoas, /lsoas/{code}, /indicators)의 응답 형식·등급 범위·없는 코드.
 *
 * 실제 SecurityConfig + AgentController + 실제 AgentQueryService + 실제 ThemeIndicatorMetadata(주제도 파일의 등급 구간)
 * + GlobalExceptionHandler를 MockMvc로 묶었다. DB 질의(AgentLsoaRepository)만 가짜다.
 * 기존 AgentControllerTests는 서비스까지 가짜였고 보안 설정이 빠져 있었다. docs/testing/qa-report-1209.md
 */
@WebMvcTest(controllers = AgentController.class)
@Import({SecurityConfig.class, AgentQueryService.class, ThemeIndicatorMetadata.class})
class LsoaAgentApiSecurityTests {

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private AgentLsoaRepository repository;
    @MockitoBean
    private UserRepository userRepository;

    @BeforeEach
    void fakeDb() {
        when(repository.boroughNames()).thenReturn(List.of("Camden", "Newham", "Westminster"));
        when(repository.search(any())).thenReturn(new AgentLsoaRepository.SearchResult(0, List.of()));
        when(repository.findDetail(anyString())).thenReturn(Optional.empty());
        // 사건률 0.0인 실제 LSOA (주제도 파일 값 그대로: 사건 0건, 인구 1,835명)
        when(repository.findDetail("E01034214")).thenReturn(Optional.of(new LsoaDetail("E01034214", "Newham 038B", "Newham",
                new BigDecimal("0.100"), 1835, new BigDecimal("18350.00"), 5, 0, new BigDecimal("0.00"), 1,
                null, 0, null, new BigDecimal("0.00"), 1, 0)));
    }

    // ---- 없는 코드·형식 --------------------------------------------------------------

    @Test
    void unknownButWellFormedCodeIs404WithMessage() throws Exception {
        mvc.perform(get("/api/agent/lsoas/E01999999"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("LSOA를 찾을 수 없습니다: E01999999"));
    }

    @ParameterizedTest(name = "형식이 틀린 코드 [{0}] → 400")
    @ValueSource(strings = {"E0100000", "E010000011", "W01000001", "abc", "E01ABCDEF", "E01000001'--", "E01 00001", "Ｅ01000001"})
    void malformedCodesAre400AndNeverReachTheRepository(String code) throws Exception {
        mvc.perform(get("/api/agent/lsoas/{code}", code))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(Matchers.startsWith("LSOA 코드 형식이 아닙니다")));
        verify(repository, never()).findDetail(anyString());
    }

    @Test
    void codeIsTrimmedAndUppercasedBeforeLookup() throws Exception {
        mvc.perform(get("/api/agent/lsoas/{code}", " e01034214 ")).andExpect(status().isOk())
                .andExpect(jsonPath("$.lsoaCode").value("E01034214"));
        verify(repository).findDetail("E01034214");
    }

    // ---- 응답 형식 ------------------------------------------------------------------

    @Test
    void detailCarriesEveryIndicatorFieldAndZeroCrimeStaysZeroNotNull() throws Exception {
        mvc.perform(get("/api/agent/lsoas/E01034214"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.*", Matchers.hasSize(16)))
                .andExpect(jsonPath("$.lsoaName").value("Newham 038B"))
                .andExpect(jsonPath("$.borough").value("Newham"))
                .andExpect(jsonPath("$.population").value(1835))
                .andExpect(jsonPath("$.crimeCount").value(0))
                // 사건 0건 구역은 지금 "가장 안전(1등급), 사건률 0.0"으로 나간다. "자료 없음"으로 바꿀지는 오너 결정 대기
                .andExpect(jsonPath("$.crimeRate").value(0.0))
                .andExpect(jsonPath("$.safetyLevel").value(1))
                .andExpect(jsonPath("$.medianPrice").value(Matchers.nullValue()))
                .andExpect(jsonPath("$.priceLevel").value(Matchers.nullValue()))
                .andExpect(jsonPath("$.listingCount").value(0));
    }

    @Test
    void indicatorsExposeRealBreaksFromTheThemeFile() throws Exception {
        mvc.perform(get("/api/agent/indicators"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.key=='crimeRate')].breaks[*]", Matchers.contains(50.84, 73.57, 100.38, 147.06)))
                .andExpect(jsonPath("$[?(@.key=='greenspacePercent')].breaks[*]", Matchers.contains(1.48, 5.69, 16.66)))
                .andExpect(jsonPath("$[*].levelField", Matchers.everyItem(Matchers.not(Matchers.emptyOrNullString()))));
    }

    // ---- 등급·개수 범위 --------------------------------------------------------------

    @Test
    void safetyLevelAndLimitBoundaries() throws Exception {
        for (String ok : new String[]{"1", "5"}) {
            mvc.perform(get("/api/agent/lsoas").param("maxSafetyLevel", ok)).andExpect(status().isOk());
        }
        for (String bad : new String[]{"0", "6", "-1"}) {
            mvc.perform(get("/api/agent/lsoas").param("maxSafetyLevel", bad))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").value("maxSafetyLevel은 1~5 사이여야 합니다."));
        }
        for (String ok : new String[]{"1", "50"}) {
            mvc.perform(get("/api/agent/lsoas").param("limit", ok)).andExpect(status().isOk());
        }
        for (String bad : new String[]{"0", "51", "-1", "9999"}) {
            mvc.perform(get("/api/agent/lsoas").param("limit", bad))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").value("limit은 1~50 사이여야 합니다."));
        }
        mvc.perform(get("/api/agent/lsoas").param("maxCrimeRate", "-0.01")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/agent/lsoas").param("maxCrimeRate", "0")).andExpect(status().isOk());
        mvc.perform(get("/api/agent/lsoas").param("minMedianPrice", "200").param("maxMedianPrice", "100")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/agent/lsoas").param("borough", "Atlantis")).andExpect(status().isBadRequest());
    }

    @Test
    void searchEnvelopeShape() throws Exception {
        mvc.perform(get("/api/agent/lsoas"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0))
                .andExpect(jsonPath("$.returned").value(0))
                .andExpect(jsonPath("$.sort").value("crimeRate"))
                .andExpect(jsonPath("$.order").value("asc"))
                .andExpect(jsonPath("$.items").isArray());
    }

    // ---- 보안: 읽기 전용 공개 API -----------------------------------------------------

    @Test
    void readsArePublicButWritesAreDeniedEvenForLoggedInUsersWithCsrf() throws Exception {
        mvc.perform(get("/api/agent/lsoas").session(session(null))).andExpect(status().isOk());
        mvc.perform(get("/api/agent/indicators").session(session(null))).andExpect(status().isOk());

        for (var request : List.of(post("/api/agent/lsoas"), put("/api/agent/lsoas/E01034214"),
                delete("/api/agent/lsoas/E01034214"), patch("/api/agent/boroughs"))) {
            mvc.perform(withCsrf(request).session(session("alice"))).andExpect(status().isForbidden());
        }
        mvc.perform(withCsrf(post("/api/agent/lsoas")).session(session(null))).andExpect(status().isUnauthorized());
        verify(repository, never()).findDetail("E01034214");
    }

    // ---- 결함 재현 ------------------------------------------------------------------

    /** 결함 A-2(수정됨 12-09): 숫자가 아닌 값의 400 문구에 내부 자료형 이름(java.lang.Integer 등)이 영어로 나갔다. */
    @Test
    void a2_nonNumericLimitMessageIsKorean() throws Exception {
        mvc.perform(get("/api/agent/lsoas").param("limit", "abc"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("입력값의 형식이 올바르지 않습니다."));
        mvc.perform(get("/api/agent/lsoas").param("maxCrimeRate", "ten"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("입력값의 형식이 올바르지 않습니다."));
        // 범위를 벗어난 값의 문구(검증 문구)는 그대로 나간다
        mvc.perform(get("/api/agent/lsoas").param("limit", "51"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(Matchers.not("입력값의 형식이 올바르지 않습니다.")));
    }

}
