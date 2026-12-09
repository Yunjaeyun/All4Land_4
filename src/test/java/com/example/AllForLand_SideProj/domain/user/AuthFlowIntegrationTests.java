package com.example.AllForLand_SideProj.domain.user;

import com.example.AllForLand_SideProj.domain.user.controller.AuthController;
import com.example.AllForLand_SideProj.domain.user.entity.User;
import com.example.AllForLand_SideProj.domain.user.enums.UserRole;
import com.example.AllForLand_SideProj.domain.user.repository.UserRepository;
import com.example.AllForLand_SideProj.domain.user.service.UserDetailsServiceImpl;
import com.example.AllForLand_SideProj.domain.user.service.UserService;
import com.example.AllForLand_SideProj.global.config.SecurityConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import static com.example.AllForLand_SideProj.qa.QaWebSupport.session;
import static com.example.AllForLand_SideProj.qa.QaWebSupport.withCsrfParam;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * [QA 1차] 통합 테스트 — 회원가입·로그인·로그아웃.
 *
 * 실제 SecurityConfig(폼 로그인·CSRF·세션) + AuthController + 실제 UserService + 실제 UserDetailsServiceImpl
 * + 실제 BCryptPasswordEncoder + 실제 Thymeleaf 화면을 MockMvc로 묶는다. DB(UserRepository)만 메모리 Map으로 바꿨다.
 * 서버(포트)·Docker·DB 없이 돈다. docs/testing/qa-report-1209.md
 *
 * 기본 가입 데이터: loginId "tester_01", password "password1", nickname "테스터".
 */
@WebMvcTest(controllers = AuthController.class)
@Import({SecurityConfig.class, UserService.class, UserDetailsServiceImpl.class})
@TestPropertySource(properties = "google.maps.key=test-key")
class AuthFlowIntegrationTests {

    @Autowired
    private MockMvc mvc;
    @Autowired
    private PasswordEncoder passwordEncoder;

    @MockitoBean
    private UserRepository userRepository;

    private final Map<String, User> users = new ConcurrentHashMap<>();

    /** 메모리 가짜 DB. 아이디는 실제 DB(유니크 컬럼)처럼 대소문자를 구분한다. */
    @BeforeEach
    void fakeDb() {
        users.clear();
        when(userRepository.existsByLoginId(anyString())).thenAnswer(inv -> users.containsKey((String) inv.getArgument(0)));
        when(userRepository.findByLoginId(anyString())).thenAnswer(inv -> Optional.ofNullable(users.get((String) inv.getArgument(0))));
        when(userRepository.save(any())).thenAnswer(inv -> {
            User user = inv.getArgument(0);
            users.put(user.getLoginId(), user);
            return user;
        });
    }

    private MvcResult signup(String loginId, String password, String confirm, String nickname) throws Exception {
        return mvc.perform(withCsrfParam(post("/signup")).session(session(null))
                        .param("loginId", loginId).param("password", password)
                        .param("passwordConfirm", confirm).param("nickname", nickname))
                .andReturn();
    }

    private void signupOk(String loginId, String password, String nickname) throws Exception {
        MvcResult result = signup(loginId, password, password, nickname);
        assertEquals(302, result.getResponse().getStatus(), result.getResponse().getContentAsString());
        assertEquals("/login?signup", result.getResponse().getRedirectedUrl());
    }

    private MvcResult login(MockHttpSession session, String username, String password) throws Exception {
        return mvc.perform(withCsrfParam(post("/login")).session(session)
                .param("username", username).param("password", password)).andReturn();
    }

    private static boolean isLoggedIn(MockHttpSession session) {
        if (session.isInvalid()) return false;
        Object context = session.getAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY);
        return context instanceof SecurityContext sc && sc.getAuthentication() != null && sc.getAuthentication().isAuthenticated();
    }

    // ---- 화면 -------------------------------------------------------------------

    @Test
    void loginAndSignupPagesArePublicAndCarryCsrfField() throws Exception {
        mvc.perform(get("/login")).andExpect(status().isOk())
                .andExpect(content().string(containsString("name=\"_csrf\"")))
                .andExpect(content().string(containsString("name=\"username\"")));
        mvc.perform(get("/signup")).andExpect(status().isOk())
                .andExpect(content().string(containsString("name=\"_csrf\"")))
                .andExpect(content().string(containsString("name=\"loginId\"")));
        mvc.perform(get("/login").param("error", "")).andExpect(content().string(containsString("아이디 또는 비밀번호가 올바르지 않아요.")));
        mvc.perform(get("/login").param("signup", "")).andExpect(content().string(containsString("회원가입이 끝났어요.")));
    }

    // ---- 회원가입 -----------------------------------------------------------------

    @Test
    void signupStoresBcryptHashNotPlainPassword() throws Exception {
        signupOk("tester_01", "password1", "  테스터  ");

        User saved = users.get("tester_01");
        assertNotNull(saved);
        assertNotEquals("password1", saved.getPassword(), "비밀번호를 그대로 저장하면 안 된다");
        assertTrue(saved.getPassword().matches("^\\$2[aby]\\$10\\$.{53}$"), "BCrypt(강도 10) 형식: " + saved.getPassword());
        assertTrue(passwordEncoder.matches("password1", saved.getPassword()));
        assertFalse(passwordEncoder.matches("password2", saved.getPassword()));
        assertEquals("테스터", saved.getNickname(), "닉네임 앞뒤 공백 정리");
        assertEquals(UserRole.USER, saved.getRole(), "가입자는 항상 USER");
    }

    @Test
    void samePasswordProducesDifferentHashesPerUser() throws Exception {
        signupOk("tester_01", "password1", "하나");
        signupOk("tester_02", "password1", "둘");
        assertNotEquals(users.get("tester_01").getPassword(), users.get("tester_02").getPassword(), "솔트가 달라 해시도 달라야 한다");
    }

    @Test
    void signupCannotChooseRoleOrIdThroughExtraParameters() throws Exception {
        mvc.perform(withCsrfParam(post("/signup")).session(session(null))
                        .param("loginId", "tester_01").param("password", "password1").param("passwordConfirm", "password1")
                        .param("nickname", "테스터").param("role", "ADMIN").param("id", "1"))
                .andExpect(status().is3xxRedirection());
        assertEquals(UserRole.USER, users.get("tester_01").getRole(), "role=ADMIN 파라미터는 무시된다");
        assertNull(users.get("tester_01").getId());
    }

    @Test
    void duplicateLoginIdShowsMessageAndKeepsFirstAccount() throws Exception {
        signupOk("tester_01", "password1", "먼저");

        MvcResult second = signup("tester_01", "another-pass", "another-pass", "나중");

        assertEquals(200, second.getResponse().getStatus());
        assertTrue(second.getResponse().getContentAsString().contains("이미 사용 중인 아이디입니다."));
        assertEquals("먼저", users.get("tester_01").getNickname());
        assertTrue(passwordEncoder.matches("password1", users.get("tester_01").getPassword()));
        assertEquals(1, users.size());
    }

    @Test
    void passwordConfirmMismatchIsRejected() throws Exception {
        MvcResult result = signup("tester_01", "password1", "password2", "테스터");
        assertEquals(200, result.getResponse().getStatus());
        assertTrue(result.getResponse().getContentAsString().contains("비밀번호가 서로 달라요. 다시 확인해 주세요."));
        assertTrue(users.isEmpty());
    }

    @Test
    void invalidSignupInputsShowFieldMessagesAndSaveNothing() throws Exception {
        String[][] cases = {
                // loginId, password, confirm, nickname, 기대 문구
                {"abc", "password1", "password1", "테스터", "아이디는 4~50자로 입력해 주세요."},
                {"a".repeat(51), "password1", "password1", "테스터", "아이디는 4~50자로 입력해 주세요."},
                {"홍길동입니다", "password1", "password1", "테스터", "아이디는 영문, 숫자, 밑줄(_)만 사용할 수 있어요."},
                {"user name", "password1", "password1", "테스터", "아이디는 영문, 숫자, 밑줄(_)만 사용할 수 있어요."},
                {"", "password1", "password1", "테스터", "아이디를 입력해 주세요."},
                {"tester_01", "p".repeat(7), "p".repeat(7), "테스터", "비밀번호는 8~72자로 입력해 주세요."},
                {"tester_01", "", "", "테스터", "비밀번호를 입력해 주세요."},
                {"tester_01", "password1", "", "테스터", "비밀번호 확인을 입력해 주세요."},
                {"tester_01", "password1", "password1", "", "닉네임을 입력해 주세요."},
                {"tester_01", "password1", "password1", "   ", "닉네임을 입력해 주세요."},
                {"tester_01", "password1", "password1", "가".repeat(51), "닉네임은 50자 이하로 입력해 주세요."},
        };
        for (String[] c : cases) {
            MvcResult result = signup(c[0], c[1], c[2], c[3]);
            String html = result.getResponse().getContentAsString();
            assertEquals(200, result.getResponse().getStatus(), c[4]);
            assertTrue(html.contains(c[4]), "기대 문구 [" + c[4] + "]");
        }
        assertTrue(users.isEmpty(), "잘못된 입력은 아무것도 저장하지 않는다");
    }

    @Test
    void boundaryLengthsAreAcceptedEndToEnd() throws Exception {
        signupOk("a".repeat(4), "p".repeat(8), "가");
        signupOk("a".repeat(50), "p".repeat(72), "가".repeat(50));
        assertEquals(2, users.size());
        assertEquals(50, users.get("a".repeat(50)).getNickname().length());
    }

    @Test
    void failedSignupPageDoesNotEchoPasswordAndEscapesHtml() throws Exception {
        MvcResult result = signup("ab", "s3cret-PASSWORD", "s3cret-PASSWORD", "<script>alert(1)</script>");
        String html = result.getResponse().getContentAsString();
        assertFalse(html.contains("s3cret-PASSWORD"), "실패 화면에 비밀번호가 다시 실리면 안 된다");
        assertFalse(html.contains("<script>alert(1)</script>"), "닉네임은 이스케이프되어야 한다");
        assertTrue(html.contains("&lt;script&gt;alert(1)&lt;/script&gt;"));
    }

    @Test
    void signupWithoutCsrfTokenIsForbidden() throws Exception {
        mvc.perform(post("/signup").session(session(null))
                        .param("loginId", "tester_01").param("password", "password1")
                        .param("passwordConfirm", "password1").param("nickname", "테스터"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/signup").session(session(null)).param("_csrf", "wrong")
                        .param("loginId", "tester_01").param("password", "password1")
                        .param("passwordConfirm", "password1").param("nickname", "테스터"))
                .andExpect(status().isForbidden());
        assertTrue(users.isEmpty());
    }

    /** 현재 동작 기록: 아이디는 대소문자를 구분한다. "Tester_01"과 "tester_01"은 서로 다른 계정이 된다(관찰 U-5). */
    @Test
    void loginIdIsCaseSensitive_currentBehavior() throws Exception {
        signupOk("tester_01", "password1", "소문자");
        signupOk("Tester_01", "password1", "대문자");
        assertEquals(2, users.size());
    }

    // ---- 결함 재현 ----------------------------------------------------------------

    /**
     * 결함 U-2(수정됨 12-09): 한글·이모지 비밀번호는 72자 이하여도 UTF-8로 72바이트를 넘으면 BCrypt가 거부한다.
     * 고치기 전: "가" × 25(25자, 75바이트)가 검증을 통과한 뒤 BCrypt에서 IllegalArgumentException이 나고,
     * AuthController가 그것을 "아이디 중복"으로 보고 아이디 칸 아래에 'password cannot be more than 72 bytes'를 보여 줬다.
     * 고친 뒤: 검증에서 막고(BCrypt까지 가지 않음) 비밀번호 칸 아래에 한국어로 안내한다. 72바이트("가" × 24)까지는 가입된다.
     * 재현 테스트의 원래 기대는 "25자도 가입됨"이었지만, 수정 방침(72바이트에서 막고 안내)에 맞춰 기대를 바꿨다.
     */
    @Test
    void u2_multibytePasswordOver72BytesIsRejectedOnThePasswordFieldInKorean() throws Exception {
        signupOk("tester_24", "가".repeat(24), "테스터");
        assertTrue(passwordEncoder.matches("가".repeat(24), users.get("tester_24").getPassword()));

        MvcResult result = signup("tester_25", "가".repeat(25), "가".repeat(25), "테스터");

        String html = result.getResponse().getContentAsString();
        assertEquals(200, result.getResponse().getStatus());
        assertTrue(html.contains("비밀번호가 너무 깁니다. 영문·숫자는 72자, 한글은 24자까지 쓸 수 있어요."));
        assertFalse(html.contains("password cannot be more than 72 bytes"), "영어 예외 문구가 화면에 나가면 안 된다");
        assertFalse(html.contains("이미 사용 중인 아이디입니다."), "아이디 중복으로 잘못 안내하면 안 된다");
        // 오류는 비밀번호 칸에 붙는다: 비밀번호 입력란만 aria-invalid="true"
        assertTrue(html.matches("(?s).*<input id=\"password\"[^>]*aria-invalid=\"true\".*"), "비밀번호 칸에 오류 표시");
        assertTrue(html.matches("(?s).*<input id=\"loginId\"[^>]*aria-invalid=\"false\".*"), "아이디 칸에는 오류 없음");
        assertFalse(users.containsKey("tester_25"));
    }

    /** U-2: BCrypt가 던지는 IllegalArgumentException을 더는 "아이디 중복"으로 바꾸지 않는다(검증을 빠져나온 경우의 안전망 확인). */
    @Test
    void u2_onlyDuplicateLoginIdIsReportedAsDuplicate() {
        var service = new UserService(userRepository, passwordEncoder);
        var tooLong = new com.example.AllForLand_SideProj.domain.user.dto.SignupRequest("tester_26", "가".repeat(25), "가".repeat(25), "테스터");
        var error = assertThrows(IllegalArgumentException.class, () -> service.signup(tooLong));
        assertFalse(String.valueOf(error.getMessage()).contains("아이디"));
        users.put("tester_01", User.builder().loginId("tester_01").password("x").nickname("먼저").role(UserRole.USER).build());
        var duplicate = new com.example.AllForLand_SideProj.domain.user.dto.SignupRequest("tester_01", "password1", "password1", "테스터");
        assertThrows(com.example.AllForLand_SideProj.domain.user.service.DuplicateLoginIdException.class, () -> service.signup(duplicate));
    }

    /**
     * 결함 U-3(수정됨 12-09): 같은 아이디로 두 요청이 동시에 오면 둘 다 existsByLoginId=false를 보고 저장을 시도한다.
     * 늦은 쪽은 DB 유니크 제약에 걸려 DataIntegrityViolationException → 고치기 전에는 처리기가 없어 500이었다.
     * 고친 뒤에는 AuthController가 이 예외를 잡아 중복 아이디와 같은 화면(200 + 문구)으로 답한다.
     * 여기서는 "중복 확인은 통과했는데 저장에서 유니크 제약 오류"인 상황을 가짜 DB로 만든다.
     */
    @Test
    void u3_concurrentDuplicateSignupShowsDuplicateMessageInsteadOfServerError() throws Exception {
        doReturn(false).when(userRepository).existsByLoginId("tester_01");
        doThrow(new DataIntegrityViolationException("uk_users_login_id")).when(userRepository).save(any());

        MvcResult result = signup("tester_01", "password1", "password1", "테스터");

        assertEquals(200, result.getResponse().getStatus());
        assertTrue(result.getResponse().getContentAsString().contains("이미 사용 중인 아이디입니다."));
    }

    // ---- 로그인 -------------------------------------------------------------------

    @Test
    void loginSucceedsRedirectsToMapAndChangesSessionId() throws Exception {
        signupOk("tester_01", "password1", "테스터");
        MockHttpSession session = session(null);
        String before = session.getId();

        MvcResult result = login(session, "tester_01", "password1");

        assertEquals(302, result.getResponse().getStatus());
        assertEquals("/map", result.getResponse().getRedirectedUrl());
        assertTrue(isLoggedIn(session));
        assertNotEquals(before, session.getId(), "세션 고정 방지: 로그인하면 세션 ID가 바뀌어야 한다");
    }

    @Test
    void loginFailuresAllLookTheSame() throws Exception {
        signupOk("tester_01", "password1", "테스터");
        String[][] attempts = {
                {"tester_01", "password2"},          // 틀린 비밀번호
                {"tester_01", "PASSWORD1"},          // 대소문자만 다른 비밀번호
                {"tester_01", "password1 "},         // 뒤에 공백
                {"tester_01", ""},                   // 빈 비밀번호
                {"nobody", "password1"},             // 없는 아이디
                {"TESTER_01", "password1"},          // 대소문자만 다른 아이디
                {"", "password1"},                   // 빈 아이디
                {"tester_01' OR '1'='1", "x"},       // SQL 주입 시도
                {"tester_01", "' OR '1'='1"},
                {"a".repeat(10_000), "b".repeat(10_000)},  // 아주 긴 값
        };
        for (String[] attempt : attempts) {
            MockHttpSession session = session(null);
            MvcResult result = login(session, attempt[0], attempt[1]);
            assertEquals(302, result.getResponse().getStatus(), attempt[0]);
            assertEquals("/login?error", result.getResponse().getRedirectedUrl(),
                    "없는 아이디든 틀린 비밀번호든 같은 주소로 보낸다 (아이디 존재 여부를 알려 주지 않음)");
            assertFalse(isLoggedIn(session));
        }
    }

    @Test
    void loginWithoutCsrfTokenIsForbidden() throws Exception {
        signupOk("tester_01", "password1", "테스터");
        MockHttpSession session = session(null);
        mvc.perform(post("/login").session(session).param("username", "tester_01").param("password", "password1"))
                .andExpect(status().isForbidden());
        assertFalse(isLoggedIn(session));
    }

    @Test
    void loginIgnoresRedirectTargetsFromTheRequest() throws Exception {
        signupOk("tester_01", "password1", "테스터");
        MvcResult result = mvc.perform(withCsrfParam(post("/login")).session(session(null))
                .param("username", "tester_01").param("password", "password1")
                .param("continue", "https://evil.example").param("redirect", "https://evil.example")).andReturn();
        assertEquals("/map", result.getResponse().getRedirectedUrl(), "항상 /map으로만 보낸다(열린 리다이렉트 없음)");
    }

    // ---- 로그아웃 -----------------------------------------------------------------

    @Test
    void logoutInvalidatesSessionAndNeedsCsrf() throws Exception {
        signupOk("tester_01", "password1", "테스터");
        MockHttpSession session = session(null);
        login(session, "tester_01", "password1");
        assertTrue(isLoggedIn(session));

        // 로그인하면 CSRF 토큰이 새로 만들어지므로(세션 고정 방지) 세션에 테스트 토큰을 다시 넣는다
        MockHttpSession loggedIn = session("tester_01");

        mvc.perform(post("/logout").session(loggedIn)).andExpect(status().isForbidden());
        assertTrue(isLoggedIn(loggedIn), "CSRF 토큰 없는 로그아웃은 막힌다");

        mvc.perform(withCsrfParam(post("/logout")).session(loggedIn))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/"));
        assertTrue(loggedIn.isInvalid(), "로그아웃하면 세션이 무효가 된다");
    }

    @Test
    void getLogoutDoesNotLogOut() throws Exception {
        MockHttpSession loggedIn = session("tester_01");
        mvc.perform(get("/logout").session(loggedIn)).andExpect(status().is(not(302)));
        assertTrue(isLoggedIn(loggedIn), "GET /logout(링크·이미지 태그)으로는 로그아웃되지 않는다");
    }

    // ---- 로그인 뒤 보호 자원 --------------------------------------------------------

    @Test
    void protectedApisAnswer401ForAnonymousInsteadOfRedirect() throws Exception {
        for (String path : new String[]{"/api/accommodations/favorites", "/api/custom-layers", "/api/agent/usage", "/api/agent/conversations"}) {
            mvc.perform(get(path).session(session(null))).andExpect(status().isUnauthorized());
        }
    }
}
