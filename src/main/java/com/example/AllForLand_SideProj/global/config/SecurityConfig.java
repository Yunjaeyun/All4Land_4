package com.example.AllForLand_SideProj.global.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;

@Configuration
@EnableWebSecurity
public class SecurityConfig {

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/", "/login", "/signup", "/entry.html", "/map", "/custom-layers", "/error",
                                "/css/**", "/js/**", "/data/**", "/favicon.ico").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/custom-layers/ranking").permitAll()
                        // GeoAgent 공간 API: 지금은 읽기 전용 공개 데이터라 GET만 허용하고 나머지 메서드는 막는다.
                        // TODO(GeoAgent): AI 서버 전용으로 좁힐 때 여기서 내부 토큰 필터(예: X-Agent-Token 헤더 검사)를 붙인다.
                        .requestMatchers(HttpMethod.GET, "/api/agent/**").permitAll()
                        .requestMatchers("/api/agent/**").denyAll()
                        .requestMatchers(HttpMethod.POST, "/api/restaurants/**").authenticated()
                        .requestMatchers(HttpMethod.DELETE, "/api/restaurants/**").authenticated()
                        .requestMatchers("/api/custom-layers/**").authenticated()
                        .requestMatchers("/api/accommodations/favorites", "/api/accommodations/*/favorite").authenticated()
                        .anyRequest().permitAll())
                .formLogin(form -> form
                        .loginPage("/login")
                        .defaultSuccessUrl("/map", true)
                        .permitAll())
                .logout(logout -> logout.logoutSuccessUrl("/"))
                .exceptionHandling(ex -> ex.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)));
        return http.build();
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}