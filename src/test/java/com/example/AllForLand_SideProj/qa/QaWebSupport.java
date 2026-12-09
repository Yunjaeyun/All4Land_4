package com.example.AllForLand_SideProj.qa;

import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.DefaultCsrfToken;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

/**
 * [QA 1차] MockMvc 테스트 공용 도우미. spring-security-test가 의존성에 없어서
 * 로그인은 세션에 SecurityContext를 넣고, CSRF는 세션에 토큰을 넣은 뒤 화면(csrf.js, 폼의 _csrf)처럼 보낸다.
 * RestaurantApiIntegrationTests와 같은 방식이다. docs/testing/qa-report-1209.md
 */
public final class QaWebSupport {

    public static final String CSRF_VALUE = "qa-csrf-token-value";

    private QaWebSupport() {
    }

    /** 브라우저 세션 하나. loginId가 null이면 비로그인. 세션에는 CSRF 토큰이 이미 있다(페이지를 한 번 연 상태). */
    public static MockHttpSession session(String loginId) {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(HttpSessionCsrfTokenRepository.class.getName() + ".CSRF_TOKEN",
                new DefaultCsrfToken("X-CSRF-TOKEN", "_csrf", CSRF_VALUE));
        if (loginId != null) {
            var auth = UsernamePasswordAuthenticationToken.authenticated(loginId, null,
                    List.of(new SimpleGrantedAuthority("ROLE_USER")));
            session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, new SecurityContextImpl(auth));
        }
        return session;
    }

    /** Spring Security 기본 XorCsrfTokenRequestAttributeHandler 형식: base64url(랜덤 || 랜덤 XOR 토큰). 랜덤=0. */
    public static String maskedCsrf() {
        byte[] token = CSRF_VALUE.getBytes(StandardCharsets.UTF_8);
        byte[] combined = new byte[token.length * 2];
        System.arraycopy(token, 0, combined, token.length, token.length);
        return Base64.getUrlEncoder().encodeToString(combined);
    }

    /** fetch 요청처럼 헤더로 CSRF 토큰을 보낸다. */
    public static MockHttpServletRequestBuilder withCsrf(MockHttpServletRequestBuilder request) {
        return request.header("X-CSRF-TOKEN", maskedCsrf());
    }

    /** HTML 폼처럼 _csrf 파라미터로 CSRF 토큰을 보낸다. */
    public static MockHttpServletRequestBuilder withCsrfParam(MockHttpServletRequestBuilder request) {
        return request.param("_csrf", maskedCsrf());
    }
}
