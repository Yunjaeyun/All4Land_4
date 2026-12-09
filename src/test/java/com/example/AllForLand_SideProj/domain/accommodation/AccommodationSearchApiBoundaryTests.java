package com.example.AllForLand_SideProj.domain.accommodation;

import com.example.AllForLand_SideProj.domain.accommodation.controller.AccommodationController;
import com.example.AllForLand_SideProj.domain.accommodation.repository.AccommodationFavoriteRepository;
import com.example.AllForLand_SideProj.domain.accommodation.repository.AccommodationRepository;
import com.example.AllForLand_SideProj.domain.accommodation.service.AccommodationFavoriteService;
import com.example.AllForLand_SideProj.domain.accommodation.service.AccommodationService;
import com.example.AllForLand_SideProj.domain.user.repository.UserRepository;
import com.example.AllForLand_SideProj.global.config.SecurityConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.support.PageableUtils;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static com.example.AllForLand_SideProj.qa.QaWebSupport.session;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * [QA 1차] 경계값 분석(블랙박스) — 숙소 검색 API GET /api/accommodations/search 의 파라미터.
 *
 * 실제 SecurityConfig + AccommodationController + 실제 AccommodationService + GlobalExceptionHandler.
 * DB(AccommodationRepository)는 빈 결과를 돌려주는 가짜다. 그래서 여기서는 "어떤 입력이 400이고 어떤 입력이 DB까지 가는지"와
 * "DB에 넘기는 페이지·정렬"만 본다. 필터가 실제로 맞는 숙소를 고르는지는 DB가 있어야 확인할 수 있다(2차).
 * 필터가 만드는 조건식은 AccommodationSearchFilterTests에서 본다. docs/testing/qa-report-1209.md
 */
@WebMvcTest(controllers = AccommodationController.class)
@Import({SecurityConfig.class, AccommodationService.class, AccommodationFavoriteService.class})
class AccommodationSearchApiBoundaryTests {

    private static final String SEARCH = "/api/accommodations/search";

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private AccommodationRepository accommodationRepository;
    @MockitoBean
    private AccommodationFavoriteRepository favoriteRepository;
    @MockitoBean
    private UserRepository userRepository;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void emptyDb() {
        when(accommodationRepository.findAll(any(Specification.class), any(Pageable.class)))
                .thenAnswer(inv -> new PageImpl<>(List.of(), inv.getArgument(1), 0));
    }

    @SuppressWarnings("unchecked")
    private Pageable capturedPageable() {
        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(accommodationRepository).findAll(any(Specification.class), pageable.capture());
        return pageable.getValue();
    }

    private static List<String> orders(Pageable pageable) {
        return pageable.getSort().stream().map(o -> o.getProperty() + " " + o.getDirection()).toList();
    }

    @SuppressWarnings("unchecked")
    private void assertRepositoryNotCalled() {
        verify(accommodationRepository, never()).findAll(any(Specification.class), any(Pageable.class));
    }

    // ---- 공개 API ----------------------------------------------------------------

    @Test
    void searchIsPublicAndReturnsPagingEnvelope() throws Exception {
        mvc.perform(get(SEARCH).session(session(null)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0))
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(30))
                .andExpect(jsonPath("$.hasNext").value(false))
                .andExpect(jsonPath("$.items").isArray());
        Pageable pageable = capturedPageable();
        assertEquals(30, pageable.getPageSize(), "기본 페이지 크기 30");
        assertEquals(List.of("priceTotal ASC", "id ASC"), orders(pageable), "기본 정렬은 가격 낮은 순, 같은 값은 id 순");
    }

    @Test
    void searchRejectsWritesWithoutCsrf() throws Exception {
        mvc.perform(post(SEARCH).session(session(null))).andExpect(status().isForbidden());
    }

    // ---- 통과해야 하는 경계값 --------------------------------------------------------

    @ParameterizedTest(name = "통과: {0}={1}")
    @CsvSource(delimiter = '|', value = {
            "minPrice|0", "minPrice|0.00", "minPrice|0.01", "minPrice|99999999.99", "minPrice|1E+3",
            "maxPrice|0", "maxPrice|43955.62", "maxPrice|99999999999999999999",
            "guests|1", "guests|20",
            "minBedrooms|0", "minBedrooms|20",
            "maxSafetyLevel|1", "maxSafetyLevel|5",
            "minSatisfaction|0", "minSatisfaction|100", "minSatisfaction|99.9",
            "page|0", "page|1",
            "size|1", "size|100",
            "superhostOnly|true", "superhostOnly|false", "superhostOnly|on", "superhostOnly|1",
            "safestTop|true", "safestTop|false",
            "roomType|ENTIRE_HOME", "roomType|PRIVATE_ROOM", "roomType|SHARED_ROOM",
            "sort|PRICE_ASC", "sort|PRICE_DESC", "sort|SATISFACTION_DESC", "sort|CITY_CENTER_ASC", "sort|METRO_ASC",
            "lsoaCode|E01000001", "lsoaCode|e01000001",
            "borough|Camden", "borough|Kensington and Chelsea",
            "keyword|camden", "keyword|%", "keyword|_", "keyword|' OR 1=1 --", "keyword|<script>alert(1)</script>",
    })
    void acceptedValuesReachTheRepository(String name, String value) throws Exception {
        mvc.perform(get(SEARCH).param(name, value)).andExpect(status().isOk());
        capturedPageable();
    }

    @Test
    void lengthBoundariesThatPass() throws Exception {
        mvc.perform(get(SEARCH).param("keyword", "가".repeat(100))).andExpect(status().isOk());
        mvc.perform(get(SEARCH).param("borough", "a".repeat(50))).andExpect(status().isOk());
        // 빈 값은 "조건 없음"으로 본다 (화면은 빈 값을 아예 보내지 않는다: accommodation.js buildQuery)
        mvc.perform(get(SEARCH).param("keyword", "").param("minPrice", "").param("guests", "").param("roomType", "")
                .param("sort", "").param("superhostOnly", "").param("borough", "   ")).andExpect(status().isOk());
    }

    /** 현재 동작 기록(관찰): 빈 lsoaCode는 형식 검사에 걸려 400이다. 서비스의 "빈 값이면 무시" 분기는 실제로는 타지 않는다. */
    @Test
    void emptyLsoaCodeIsRejectedByPattern_currentBehavior() throws Exception {
        mvc.perform(get(SEARCH).param("lsoaCode", ""))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("LSOA 코드 형식이 아닙니다 (예: E01000001)."));
    }

    @Test
    void equalMinAndMaxPriceIsAllowed() throws Exception {
        mvc.perform(get(SEARCH).param("minPrice", "100").param("maxPrice", "100")).andExpect(status().isOk());
        mvc.perform(get(SEARCH).param("minPrice", "0").param("maxPrice", "0")).andExpect(status().isOk());
        mvc.perform(get(SEARCH).param("minPrice", "100.00").param("maxPrice", "100")).andExpect(status().isOk());
    }

    // ---- 거부해야 하는 경계값 (400 + 한글 문구, DB 호출 없음) ---------------------------------

    @ParameterizedTest(name = "거부: {0}={1} → {2}")
    @CsvSource(delimiter = '|', value = {
            "minPrice|-1|최소 가격은 0 이상이어야 합니다.",
            "minPrice|-0.01|최소 가격은 0 이상이어야 합니다.",
            "maxPrice|-1|최대 가격은 0 이상이어야 합니다.",
            "guests|0|인원은 1명 이상이어야 합니다.",
            "guests|-1|인원은 1명 이상이어야 합니다.",
            "guests|21|인원은 20명 이하로 입력해 주세요.",
            "minBedrooms|-1|침실 수는 0 이상이어야 합니다.",
            "minBedrooms|21|침실 수는 20 이하로 입력해 주세요.",
            "maxSafetyLevel|0|치안 등급은 1~5 사이로 입력해 주세요.",
            "maxSafetyLevel|6|치안 등급은 1~5 사이로 입력해 주세요.",
            "minSatisfaction|-0.1|만족도는 0~100 사이로 입력해 주세요.",
            "minSatisfaction|100.1|만족도는 0~100 사이로 입력해 주세요.",
            "page|-1|페이지는 0 이상이어야 합니다.",
            "size|0|페이지 크기는 1 이상이어야 합니다.",
            "size|-1|페이지 크기는 1 이상이어야 합니다.",
            "size|101|페이지 크기는 100 이하로 입력해 주세요.",
            "size|9999|페이지 크기는 100 이하로 입력해 주세요.",
            "lsoaCode|Camden 001A|LSOA 코드 형식이 아닙니다 (예: E01000001).",
            "lsoaCode|E0100000|LSOA 코드 형식이 아닙니다 (예: E01000001).",
            "lsoaCode|E010000011|LSOA 코드 형식이 아닙니다 (예: E01000001).",
            "lsoaCode|W01000001|LSOA 코드 형식이 아닙니다 (예: E01000001).",
            "lsoaCode|E01000001' OR '1'='1|LSOA 코드 형식이 아닙니다 (예: E01000001).",
    })
    void rejectedValuesAre400WithMessageAndNeverReachTheRepository(String name, String value, String message) throws Exception {
        mvc.perform(get(SEARCH).param(name, value))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(message));
        assertRepositoryNotCalled();
    }

    /** 숫자·enum·불리언으로 바꿀 수 없는 값은 400이고 DB까지 가지 않는다. (응답 문구는 결함 A-2 참고) */
    @ParameterizedTest(name = "형식 오류: {0}={1}")
    @CsvSource(delimiter = '|', value = {
            "minPrice|abc", "minPrice|1,000", "minPrice|NaN", "minPrice|Infinity", "maxPrice|£100",
            "guests|1.5", "guests|2147483648", "guests|two",
            "minBedrooms|1e1", "page|abc", "size|ten",
            "roomType|HOTEL", "roomType|entire_home",
            "sort|PRICE", "sort|priceTotal; DROP TABLE accommodations", "sort|price_asc",
            "superhostOnly|maybe", "safestTop|2",
    })
    void unconvertibleValuesAre400AndNeverReachTheRepository(String name, String value) throws Exception {
        mvc.perform(get(SEARCH).param(name, value)).andExpect(status().isBadRequest());
        assertRepositoryNotCalled();
    }

    /**
     * 결함 A-2(수정됨 12-09): 형식이 틀린 값의 400 응답 문구에 내부 클래스 이름이 영어로 그대로 나갔다
     * ("Failed to convert value of type 'java.lang.String' to required type '…AccommodationSort'…").
     * GlobalExceptionHandler.handleValidation(MethodArgumentNotValidException)이 변환 실패(isBindingFailure)를 구분하지 않아서다.
     * handleBind에는 이미 구분이 있다.
     */
    @ParameterizedTest(name = "A-2: {0}={1}")
    @CsvSource(delimiter = '|', value = {"minPrice|abc", "guests|1.5", "roomType|HOTEL", "sort|PRICE", "superhostOnly|maybe"})
    void a2_unconvertibleValueMessageIsKoreanAndHidesInternals(String name, String value) throws Exception {
        mvc.perform(get(SEARCH).param(name, value))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("입력값의 형식이 올바르지 않습니다."));
    }

    @Test
    void lengthBoundariesThatFail() throws Exception {
        mvc.perform(get(SEARCH).param("keyword", "가".repeat(101)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("검색어는 100자 이하로 입력해 주세요."));
        mvc.perform(get(SEARCH).param("borough", "a".repeat(51)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("자치구 이름은 50자 이하로 입력해 주세요."));
        mvc.perform(get(SEARCH).param("keyword", "x".repeat(100_000))).andExpect(status().isBadRequest());
        assertRepositoryNotCalled();
    }

    @Test
    void minPriceAboveMaxPriceIs400() throws Exception {
        mvc.perform(get(SEARCH).param("minPrice", "500").param("maxPrice", "100"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("최소 가격이 최대 가격보다 클 수 없습니다."));
        mvc.perform(get(SEARCH).param("minPrice", "100.01").param("maxPrice", "100"))
                .andExpect(status().isBadRequest());
        assertRepositoryNotCalled();
    }

    /** R-2와 같은 종류의 입력(아주 큰 지수)을 가격에 넣어도 검증·비교 단계에서 멈추지 않는다. DB 드라이버 단계는 2차에서 확인한다. */
    @Test
    void hugeExponentPricesDoNotHangValidation() {
        assertTimeoutPreemptively(java.time.Duration.ofSeconds(3), () -> {
            mvc.perform(get(SEARCH).param("minPrice", "1E-999999999")).andExpect(status().isOk());
            mvc.perform(get(SEARCH).param("minPrice", "1E-999999999").param("maxPrice", "1E+999999999")).andExpect(status().isOk());
            mvc.perform(get(SEARCH).param("minPrice", "1E+999999999").param("maxPrice", "1")).andExpect(status().isBadRequest());
            mvc.perform(get(SEARCH).param("minSatisfaction", "1E+999999999")).andExpect(status().isBadRequest());
        });
    }

    // ---- 페이지·정렬 --------------------------------------------------------------

    @Test
    void pageAndSizeAreHandedToTheRepositoryAsGiven() throws Exception {
        mvc.perform(get(SEARCH).param("page", "3").param("size", "100").param("sort", "METRO_ASC"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(3))
                .andExpect(jsonPath("$.size").value(100));
        Pageable pageable = capturedPageable();
        assertEquals(3, pageable.getPageNumber());
        assertEquals(100, pageable.getPageSize(), "한 번에 최대 100건");
        assertEquals(List.of("distanceMetroKm ASC", "id ASC"), orders(pageable));
    }

    @Test
    void safestTopIgnoresSortParameterAndUsesUnsortedPageable() throws Exception {
        mvc.perform(get(SEARCH).param("safestTop", "true").param("sort", "PRICE_DESC")).andExpect(status().isOk());
        assertTrue(capturedPageable().getSort().isUnsorted(), "가장 안전한 순은 조건식 안에서 직접 정렬한다");
    }

    // ---- 결함 재현 ----------------------------------------------------------------

    /**
     * 결함 A-1(수정됨 12-09): page에 상한이 없었다. page × size가 int 범위를 넘으면 Spring Data JPA가 쿼리를 만들 때
     * InvalidDataAccessApiUsageException("Page offset exceeds Integer.MAX_VALUE")을 던지고, 처리기가 없어 500이 된다.
     * 재현 값: page=21474837&size=100 (21474837 × 100 = 2,147,483,700 > 2,147,483,647).
     * 고친 뒤: page는 10,000까지만 받는다(10,000 × 100 = 오프셋 1,000,000, int 범위 안). 넘으면 DB에 가기 전에 400.
     */
    @Test
    void a1_pageOffsetBeyondIntRangeIsBadRequest() throws Exception {
        mvc.perform(get(SEARCH).param("page", "21474837").param("size", "100")).andExpect(status().isBadRequest());
        mvc.perform(get(SEARCH).param("page", "2147483647")).andExpect(status().isBadRequest());
        mvc.perform(get(SEARCH).param("page", "10001"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("페이지는 10,000 이하로 입력해 주세요."));
        assertRepositoryNotCalled();
    }

    /** A-1 경계: 가장 큰 page·size(10,000 × 100)는 통과하고, 그 오프셋은 Spring Data JPA가 받는 int 범위 안이다. */
    @Test
    void a1_largestAllowedPageStaysWithinIntOffset() throws Exception {
        mvc.perform(get(SEARCH).param("page", "10000").param("size", "100")).andExpect(status().isOk());
        Pageable pageable = capturedPageable();
        assertEquals(1_000_000L, pageable.getOffset());
        assertEquals(1_000_000, PageableUtils.getOffsetAsInteger(pageable), "SimpleJpaRepository가 setFirstResult에 쓰는 변환");
        assertEquals(PageRequest.of(10_000, 100).getOffset(), pageable.getOffset());
    }

}
