package com.lifekit.backend.global.config;

import static org.springframework.http.HttpMethod.GET;
import static org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher.withDefaults;
import static org.springframework.web.servlet.function.ServerResponse.ok;

import java.io.IOException;
import java.net.URI;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerResponse;
import tools.jackson.dataformat.yaml.YAMLMapper;

@Configuration(proxyBeanMethods = false)
@Conditional(SwaggerConfig.DocumentationProfile.class)
public class SwaggerConfig {

    private static final String ENTRY = "/swagger-ui.html";
    private static final String INDEX = "/swagger-ui/index.html";
    private static final String CSS = "/swagger-ui/swagger-ui.css";
    private static final String BUNDLE = "/swagger-ui/swagger-ui-bundle.js";
    private static final String INIT = "/swagger-ui/init.js";
    private static final String JSON = "/v3/api-docs";
    private static final String YAML = "/v3/api-docs.yaml";

    static class DocumentationProfile implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            // 운영 프로필에 dev가 함께 지정된 경우에도 문서와 보안 예외를 등록하지 않는다.
            String[] active = context.getEnvironment().getActiveProfiles();
            return active.length == 1 && ("local".equals(active[0]) || "dev".equals(active[0]));
        }
    }

    @Bean
    @Order(0)
    SecurityFilterChain documentationChain(HttpSecurity http) throws Exception {
        var routes = List.of(ENTRY, INDEX, CSS, BUNDLE, INIT, JSON, YAML).stream()
                .<RequestMatcher>map(path -> withDefaults().matcher(GET, path)).toList();
        return http.securityMatcher(new OrRequestMatcher(routes))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .headers(headers -> headers.contentSecurityPolicy(csp -> csp.policyDirectives(
                        "default-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline'; "
                                + "img-src 'self' data:; font-src 'self' data:; connect-src 'self'; "
                                + "frame-ancestors 'none'; base-uri 'none'; form-action 'none'")))
                .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
                .build();
    }

    @Bean
    RouterFunction<ServerResponse> documentationRoutes() throws IOException {
        // 미병합 API도 포함한 단일 계약을 사용한다. JSON과 YAML 응답의 출처를 일치시킨다.
        var yaml = new ClassPathResource("swagger/openapi.yaml").getContentAsByteArray();
        var spec = new YAMLMapper().readTree(yaml);
        return RouterFunctions.route()
                .GET(ENTRY, request -> ServerResponse.temporaryRedirect(URI.create(INDEX)).build())
                .GET(INDEX, request -> asset("index.html", "text/html;charset=UTF-8"))
                .GET(CSS, request -> asset("swagger-ui.css", "text/css"))
                .GET(BUNDLE, request -> asset("swagger-ui-bundle.js", "text/javascript"))
                .GET(INIT, request -> asset("init.js", "text/javascript"))
                .GET(JSON, request -> ok().contentType(MediaType.APPLICATION_JSON).body(spec))
                .GET(YAML, request -> ok().contentType(MediaType.parseMediaType("application/yaml")).body(yaml))
                .build();
    }

    private ServerResponse asset(String name, String type) {
        return ok().contentType(MediaType.parseMediaType(type)).body(new ClassPathResource("swagger/" + name));
    }
}
