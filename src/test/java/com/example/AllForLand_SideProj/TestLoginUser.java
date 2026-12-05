package com.example.AllForLand_SideProj;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;

/**
 * map-only 프로필에는 DB 사용자(UserDetailsServiceImpl)가 없으므로, 로그인이 필요한 API를 검증할 때
 * 앱의 PasswordEncoder로 인코딩한 테스트 전용 사용자를 등록한다. SecurityConfig 규칙은 그대로 쓴다.
 */
@TestConfiguration
class TestLoginUser {
    static final String USERNAME = "integration-tester";
    static final String PASSWORD = "integration-test-password";

    @Bean
    UserDetailsService testUsers(PasswordEncoder passwordEncoder) {
        return new InMemoryUserDetailsManager(User.withUsername(USERNAME)
                .password(passwordEncoder.encode(PASSWORD))
                .roles("USER")
                .build());
    }
}
