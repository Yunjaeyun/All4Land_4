package com.example.AllForLand_SideProj.domain.restaurant;

import com.example.AllForLand_SideProj.domain.restaurant.controller.RestaurantController;
import com.example.AllForLand_SideProj.domain.restaurant.entity.Restaurant;
import com.example.AllForLand_SideProj.domain.restaurant.repository.RestaurantRepository;
import com.example.AllForLand_SideProj.domain.restaurant.service.RestaurantService;
import com.example.AllForLand_SideProj.domain.safetyzone.entity.SafetyZone;
import com.example.AllForLand_SideProj.domain.safetyzone.repository.SafetyZoneRepository;
import com.example.AllForLand_SideProj.domain.user.entity.User;
import com.example.AllForLand_SideProj.domain.user.repository.UserRepository;
import com.example.AllForLand_SideProj.global.config.SecurityConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.DefaultCsrfToken;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.atomic.AtomicLong;

import org.hamcrest.Matchers;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * [테스트 보고서] 통합 테스트(블랙박스 위주) + 보안 테스트(코드 수준) — 맛집 API.
 *
 * 실제 SecurityConfig(로그인·CSRF 규칙) + RestaurantController + 실제 RestaurantService + GlobalExceptionHandler를
 * MockMvc로 묶는다. DB만 메모리 가짜 저장소(아래 FakeDb)로 바꿨다. 서버(포트)·Docker·DB 없이 돈다.
 * spring-security-test가 의존성에 없어서 로그인은 세션에 SecurityContext를 넣고, CSRF는 세션에 토큰을 넣은 뒤
 * 브라우저(csrf.js)처럼 X-CSRF-TOKEN 헤더로 보낸다(Spring Security의 XOR 마스킹 형식).
 * docs/testing/test-report.md
 */
@WebMvcTest(controllers = RestaurantController.class)
@Import({SecurityConfig.class, RestaurantService.class})
class RestaurantApiIntegrationTests {

    private static final String API = "/api/restaurants";
    private static final String CSRF_VALUE = "test-csrf-token-value";

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private RestaurantRepository restaurantRepository;
    @MockitoBean
    private SafetyZoneRepository safetyZoneRepository;
    @MockitoBean
    private UserRepository userRepository;

    private final Map<Long, Restaurant> db = new ConcurrentSkipListMap<>();
    private final AtomicLong ids = new AtomicLong();
    private final SafetyZone zone = SafetyZone.builder().lsoaCode("E01000001").lsoaName("City of London 001A").safetyLevel(2).build();

    /** 메모리 가짜 DB: save/findById/delete/목록을 Map으로 흉내 낸다. 사용자는 아무 로그인 ID나 있는 것으로 본다. */
    @BeforeEach
    void fakeDb() {
        when(userRepository.findByLoginId(anyString())).thenAnswer(inv -> {
            String loginId = inv.getArgument(0);
            return Optional.of(User.builder().loginId(loginId).nickname("닉-" + loginId).build());
        });
        // 런던 범위(대략 위도 51.2~51.8, 경도 -0.6~0.4)만 LSOA가 있다고 본다
        when(safetyZoneRepository.findCovering(anyDouble(), anyDouble())).thenAnswer(inv -> {
            double lng = inv.getArgument(0);
            double lat = inv.getArgument(1);
            return lat > 51.2 && lat < 51.8 && lng > -0.6 && lng < 0.4 ? Optional.of(zone) : Optional.empty();
        });
        when(restaurantRepository.save(any())).thenAnswer(inv -> {
            Restaurant r = inv.getArgument(0);
            ReflectionTestUtils.setField(r, "id", ids.incrementAndGet());
            db.put(r.getId(), r);
            return r;
        });
        when(restaurantRepository.findById(anyLong())).thenAnswer(inv -> Optional.ofNullable(db.get((Long) inv.getArgument(0))));
        doAnswer(inv -> db.remove(((Restaurant) inv.getArgument(0)).getId())).when(restaurantRepository).delete(any());
        when(restaurantRepository.findAllByOrderByIdDesc()).thenAnswer(inv ->
                db.values().stream().sorted((a, b) -> Long.compare(b.getId(), a.getId())).toList());
        when(restaurantRepository.findAllByUserLoginIdOrderByIdDesc(anyString())).thenAnswer(inv ->
                db.values().stream().filter(r -> r.isOwnedBy(inv.getArgument(0)))
                        .sorted((a, b) -> Long.compare(b.getId(), a.getId())).toList());
    }

    // ---- 도우미 ---------------------------------------------------------------

    /** 브라우저 세션 하나. loginId가 null이면 비로그인. 세션에는 CSRF 토큰이 이미 있다(지도 페이지를 연 상태). */
    private static MockHttpSession session(String loginId) {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(HttpSessionCsrfTokenRepository.class.getName() + ".CSRF_TOKEN",
                new DefaultCsrfToken("X-CSRF-TOKEN", "_csrf", CSRF_VALUE));
        if (loginId != null) {
            var auth = UsernamePasswordAuthenticationToken.authenticated(loginId, null, List.of(new SimpleGrantedAuthority("ROLE_USER")));
            session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, new SecurityContextImpl(auth));
        }
        return session;
    }

    /** Spring Security 기본 XorCsrfTokenRequestAttributeHandler가 받는 형식: base64url(랜덤 || 랜덤 XOR 토큰). 랜덤=0. */
    private static String maskedCsrf() {
        byte[] token = CSRF_VALUE.getBytes(StandardCharsets.UTF_8);
        byte[] combined = new byte[token.length * 2];
        System.arraycopy(token, 0, combined, token.length, token.length);
        return Base64.getUrlEncoder().encodeToString(combined);
    }

    private static MockHttpServletRequestBuilder withCsrf(MockHttpServletRequestBuilder request) {
        return request.header("X-CSRF-TOKEN", maskedCsrf());
    }

    private static String body(String name, double lat, double lng) {
        return """
                {"name":"%s","address":"7 Boundary St","latitude":%s,"longitude":%s,"cuisineType":"Indian","rating":4.5}
                """.formatted(name, lat, lng);
    }

    private long create(MockHttpSession session, String name) throws Exception {
        String json = mvc.perform(withCsrf(post(API)).session(session).contentType(MediaType.APPLICATION_JSON)
                        .content(body(name, 51.52, -0.07)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return Long.parseLong(json.replaceAll(".*\"id\":(\\d+).*", "$1"));
    }

    // ---- 로그인·CSRF ------------------------------------------------------------

    @Test
    void anonymousCanReadListButNotMineScope() throws Exception {
        mvc.perform(get(API).session(session(null))).andExpect(status().isOk()).andExpect(jsonPath("$").isArray());
        mvc.perform(get(API).param("scope", "mine").session(session(null))).andExpect(status().isUnauthorized());
    }

    @Test
    void anonymousCannotCreateOrDeleteEvenWithCsrfToken() throws Exception {
        long id = create(session("owner"), "Dishoom");

        mvc.perform(withCsrf(post(API)).session(session(null)).contentType(MediaType.APPLICATION_JSON)
                .content(body("Hack", 51.5, -0.1))).andExpect(status().isUnauthorized());
        mvc.perform(withCsrf(delete(API + "/" + id)).session(session(null))).andExpect(status().isUnauthorized());
        assertEquals(1, db.size(), "비로그인 요청은 아무것도 바꾸지 못한다");
    }

    @Test
    void loggedInWritesWithoutCsrfTokenAreRejected() throws Exception {
        MockHttpSession owner = session("owner");
        long id = create(owner, "Dishoom");

        mvc.perform(post(API).session(owner).contentType(MediaType.APPLICATION_JSON).content(body("NoCsrf", 51.5, -0.1)))
                .andExpect(status().isForbidden());
        mvc.perform(delete(API + "/" + id).session(owner)).andExpect(status().isForbidden());
        // 틀린 토큰도 같다
        mvc.perform(delete(API + "/" + id).session(owner).header("X-CSRF-TOKEN", "wrong")).andExpect(status().isForbidden());
        assertEquals(1, db.size());
    }

    // ---- 기능 흐름 ---------------------------------------------------------------

    @Test
    void createListAndDeleteFlowWithOwnershipRules() throws Exception {
        MockHttpSession owner = session("owner");
        MockHttpSession other = session("other");

        mvc.perform(withCsrf(post(API)).session(owner).contentType(MediaType.APPLICATION_JSON)
                        .content(body("  Dishoom  ", 51.5241234567, -0.0771234567)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("Dishoom"))
                .andExpect(jsonPath("$.mine").value(true))
                .andExpect(jsonPath("$.authorNickname").value("닉-owner"))
                .andExpect(jsonPath("$.lsoaName").value("City of London 001A"))
                .andExpect(jsonPath("$.safetyLevel").value(2))
                .andExpect(jsonPath("$.latitude").value(51.52412346));
        long otherId = create(other, "Flat Iron");

        // 전체 목록은 최신순, mine은 보는 사람 기준
        mvc.perform(get(API).session(owner))
                .andExpect(jsonPath("$[*].name", Matchers.contains("Flat Iron", "Dishoom")))
                .andExpect(jsonPath("$[*].mine", Matchers.contains(false, true)));
        mvc.perform(get(API).param("scope", "mine").session(owner))
                .andExpect(jsonPath("$[*].name", Matchers.contains("Dishoom")));
        // 알 수 없는 scope는 전체로 본다
        mvc.perform(get(API).param("scope", "anything").session(owner)).andExpect(jsonPath("$", Matchers.hasSize(2)));

        // 남의 맛집 삭제 → 403, 그대로 남는다
        mvc.perform(withCsrf(delete(API + "/" + otherId)).session(owner)).andExpect(status().isForbidden());
        assertTrue(db.containsKey(otherId));

        // 내 맛집 삭제 → 204, 다시 지우면 404(메시지 포함)
        mvc.perform(withCsrf(delete(API + "/" + otherId)).session(other)).andExpect(status().isNoContent());
        mvc.perform(withCsrf(delete(API + "/" + otherId)).session(other))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value(Matchers.containsString("존재하지 않는")));
    }

    // ---- 잘못된 입력 → 400 -----------------------------------------------------------

    @Test
    void invalidInputsAreBadRequestsWithKoreanMessages() throws Exception {
        MockHttpSession owner = session("owner");
        String[][] cases = {
                {"{\"name\":\"  \",\"address\":\"a\",\"latitude\":51.5,\"longitude\":-0.1}", "상호명을 입력해 주세요."},
                // 결함 N-5(수정됨): 범위 밖 좌표도 한국어 문구 (전에는 영어 "must be less than or equal to 90")
                {"{\"name\":\"a\",\"address\":\"a\",\"latitude\":91,\"longitude\":-0.1}", "위도는 -90~90 사이로 입력해 주세요."},
                {"{\"name\":\"a\",\"address\":\"a\",\"latitude\":90.00000001,\"longitude\":-0.1}", "위도는 -90~90 사이로 입력해 주세요."},
                {"{\"name\":\"a\",\"address\":\"a\",\"latitude\":-90.00000001,\"longitude\":-0.1}", "위도는 -90~90 사이로 입력해 주세요."},
                {"{\"name\":\"a\",\"address\":\"a\",\"latitude\":51.5,\"longitude\":180.00000001}", "경도는 -180~180 사이로 입력해 주세요."},
                {"{\"name\":\"a\",\"address\":\"a\",\"latitude\":51.5,\"longitude\":-180.00000001}", "경도는 -180~180 사이로 입력해 주세요."},
                {"{\"name\":\"a\",\"address\":\"a\",\"longitude\":-0.1}", "위도가 필요합니다."},
                {"{\"name\":\"a\",\"address\":\"a\",\"latitude\":51.5,\"longitude\":-0.1,\"rating\":5.5}", "평점은 0~5 사이로 입력해 주세요."},
                {"{\"name\":\"a\",\"address\":\"a\",\"latitude\":51.5,\"longitude\":-0.1,\"rating\":\"abc\"}", "요청 형식이 올바르지 않습니다."},
                {"{\"name\":\"a\",", "요청 형식이 올바르지 않습니다."},
                {"{\"name\":\"" + "가".repeat(151) + "\",\"address\":\"a\",\"latitude\":51.5,\"longitude\":-0.1}", "상호명은 150자 이하로 입력해 주세요."},
                {"{\"name\":\"" + "x".repeat(100_000) + "\",\"address\":\"a\",\"latitude\":51.5,\"longitude\":-0.1}", "상호명은 150자 이하로 입력해 주세요."},
                // 런던 LSOA 밖(파리)
                {"{\"name\":\"a\",\"address\":\"Paris\",\"latitude\":48.85,\"longitude\":2.35}", "런던 LSOA 구역 밖의 위치는 등록할 수 없습니다."},
        };
        for (String[] c : cases) {
            var result = mvc.perform(withCsrf(post(API)).session(owner).contentType(MediaType.APPLICATION_JSON).content(c[0]))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").isString());
            if (c[1] != null) {
                result.andExpect(jsonPath("$.message").value(c[1]));
            }
        }
        // JSON이 아닌 본문, 숫자가 아닌 ID
        mvc.perform(withCsrf(post(API)).session(owner).contentType(MediaType.TEXT_PLAIN).content("name=a"))
                .andExpect(status().is4xxClientError());
        mvc.perform(withCsrf(delete(API + "/abc")).session(owner)).andExpect(status().isBadRequest());
        assertTrue(db.isEmpty(), "잘못된 요청은 하나도 저장되지 않는다");
    }

    // ---- 보안: XSS 문자열, 결함 재현 ---------------------------------------------------

    @Test
    void scriptInNameIsStoredAndReturnedAsPlainJsonText() throws Exception {
        MockHttpSession owner = session("owner");
        String payload = "<img src=x onerror=alert(1)>";
        mvc.perform(withCsrf(post(API)).session(owner).contentType(MediaType.APPLICATION_JSON)
                        .content(body(payload.replace("\"", "\\\""), 51.5, -0.1)))
                .andExpect(status().isCreated());
        // 서버는 거르지 않는다(JSON 응답, text/html 아님). 화면이 textContent로 그리는지는 restaurant-xss.test.cjs가 확인
        mvc.perform(get(API).session(owner))
                .andExpect(header().string("Content-Type", Matchers.startsWith("application/json")))
                .andExpect(jsonPath("$[0].name").value(payload));
    }

    /** 결함 R-1 회귀(수정됨): 보이지 않는 글자(U+200B, U+00A0)만 있는 이름·주소도 전각 공백(U+3000)처럼 400으로 막힌다. */
    @Test
    void r1_invisibleCharacterOnlyNameIsRejected() throws Exception {
        MockHttpSession owner = session("owner");
        mvc.perform(withCsrf(post(API)).session(owner).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"\u3000\u3000\",\"address\":\"a\",\"latitude\":51.5,\"longitude\":-0.1}"))
                .andExpect(status().isBadRequest());
        mvc.perform(withCsrf(post(API)).session(owner).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"\u200B\",\"address\":\"a\",\"latitude\":51.5,\"longitude\":-0.1}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("상호명을 입력해 주세요."));
        mvc.perform(withCsrf(post(API)).session(owner).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"a\",\"address\":\"\u00A0\",\"latitude\":51.5,\"longitude\":-0.1}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("주소를 입력해 주세요."));
        assertTrue(db.isEmpty());
        // 이모지 이름은 그대로 통과
        mvc.perform(withCsrf(post(API)).session(owner).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"🍜\",\"address\":\"a\",\"latitude\":51.5,\"longitude\":-0.1}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("🍜"));
    }

    /**
     * 결함 R-2 회귀(수정됨): 지수가 아주 큰 위도·경도·평점은 @Digits 검사에서 400으로 끝난다(서비스 setScale까지 가지 않는다).
     * 지도 클릭 좌표처럼 소수 자리가 긴 JS double은 계속 201.
     */
    @Test
    void r2_hugeExponentNumbersAreBadRequests() throws Exception {
        MockHttpSession owner = session("owner");
        String[] bodies = {
                "{\"name\":\"a\",\"address\":\"a\",\"latitude\":1E-999999999,\"longitude\":-0.1}",
                "{\"name\":\"a\",\"address\":\"a\",\"latitude\":51.5,\"longitude\":-1E-300000000}",
                "{\"name\":\"a\",\"address\":\"a\",\"latitude\":51.5,\"longitude\":-0.1,\"rating\":1E-999999999}",
        };
        for (String body : bodies) {
            long start = System.nanoTime();
            mvc.perform(withCsrf(post(API)).session(owner).contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").isString());
            assertTrue((System.nanoTime() - start) / 1_000_000 < 2_000, "거부는 즉시 끝난다: " + body);
        }
        assertTrue(db.isEmpty());
        mvc.perform(withCsrf(post(API)).session(owner).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"a\",\"address\":\"a\",\"latitude\":51.50735091234567,\"longitude\":-0.0000012345678901234567}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.latitude").value(51.50735091));
    }

    @Test
    void sessionWithoutLoginButRandomLoginIdCannotSpoofOwnership() throws Exception {
        long id = create(session("owner"), "Dishoom");
        // 요청 본문·파라미터로 소유자를 바꿀 수 없다: 서버는 세션의 로그인 ID만 본다
        mvc.perform(withCsrf(delete(API + "/" + id)).param("loginId", "owner").session(session("attacker-" + UUID.randomUUID())))
                .andExpect(status().isForbidden());
        assertTrue(db.containsKey(id));
    }
}
