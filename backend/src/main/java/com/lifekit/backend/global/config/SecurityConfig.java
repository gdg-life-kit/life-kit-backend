
package com.lifekit.backend.global.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
public class SecurityConfig {

    @Bean
    public SecurityFilterChain securityFilterChain(
            HttpSecurity http) throws Exception {

        return http
                .csrf(csrf -> csrf.ignoringRequestMatchers(
                        "/api/v1/auth/challenges",
                        "/api/v1/auth/verifications",
                        "/api/v1/auth/signup",
                        "/api/v1/auth/delegate-sessions",
                        "/api/v1/auth/login"
                ))
                .sessionManagement(session -> session
                        .sessionCreationPolicy(
                                SessionCreationPolicy.STATELESS
                        ))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(
                                HttpMethod.POST,
                                "/api/v1/auth/challenges",
                                "/api/v1/auth/verifications",
                                "/api/v1/auth/signup",
                                "/api/v1/auth/delegate-sessions",
                                "/api/v1/auth/login"
                        ).permitAll()
                        .anyRequest().denyAll()
                )
                .build();
    }
}
