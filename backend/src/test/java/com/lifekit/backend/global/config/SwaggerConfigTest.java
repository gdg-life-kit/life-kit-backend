package com.lifekit.backend.global.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.util.HashSet;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.ApplicationContext;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.dataformat.yaml.YAMLMapper;

@WebMvcTest
@MockitoBean(types = JwtDecoder.class)
@ContextConfiguration(classes = {SecurityConfig.class, SwaggerConfig.class})
@ActiveProfiles("dev")
class SwaggerConfigTest {

    @Autowired MockMvc mvc;

    @Test
    void servesOnlyTheDocumentedGetRoutes() throws Exception {
        mvc.perform(get("/swagger-ui.html")).andExpect(status().isTemporaryRedirect())
                .andExpect(redirectedUrl("/swagger-ui/index.html"));
        mvc.perform(get("/swagger-ui/index.html")).andExpect(status().isOk())
                .andExpect(header().string("Content-Security-Policy", containsString("connect-src 'self'")))
                .andExpect(content().string(containsString("swagger-ui-bundle.js")));
        for (String asset : List.of("init.js", "swagger-ui.css", "swagger-ui-bundle.js")) {
            mvc.perform(get("/swagger-ui/" + asset)).andExpect(status().isOk());
        }
        mvc.perform(get("/swagger-ui/unknown")).andExpect(status().isUnauthorized());
        mvc.perform(get("/v3/api-docs/internal")).andExpect(status().isUnauthorized());
        mvc.perform(post("/v3/api-docs")).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/handovers")).andExpect(status().isUnauthorized());
    }

    @Test
    void keepsMemberAuthorizationSeparateFromTaskLinks() throws Exception {
        var spec = new JsonMapper().readTree(mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
        assertThat(spec.at("/components/securitySchemes/Member/bearerFormat").asString()).isEqualTo("JWT");
        assertThat(spec.at("/components/securitySchemes/TaskLink/bearerFormat").asString()).isEqualTo("opaque");
        assertThat(spec.at("/paths/~1auth~1login/post/security").isEmpty()).isTrue();
        for (var pointer : List.of("/paths/~1me/get", "/paths/~1auth~1session/delete",
                "/paths/~1me~1access-logs/get", "/paths/~1me~1notifications/get")) {
            var operation = spec.at(pointer);
            assertThat(operation.at("/security/0").propertyNames()).as(pointer).containsExactly("Member");
            assertThat(operation.at("/responses/401/$ref").asString()).as(pointer)
                    .isEqualTo("#/components/responses/E401_AUTH_REQUIRED");
        }
        mvc.perform(get("/swagger-ui/init.js")).andExpect(status().isOk())
                .andExpect(content().string(containsString("persistAuthorization: false")))
                .andExpect(content().string(containsString("queryConfigEnabled: false")));
    }


    @Test
    void exposesTheSameContractForBothFormats() throws Exception {
        var json = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
                .andExpect(jsonPath("$.info.version").value("0.4.0"))
                .andExpect(jsonPath("$.servers[0].url").value("/api/v1"))
                .andExpect(jsonPath("$.components.securitySchemes.Member.scheme").value("bearer"))
                .andExpect(jsonPath("$.components.securitySchemes.TaskLink.scheme").value("bearer"))
                .andReturn().getResponse().getContentAsByteArray();
        var yaml = mvc.perform(get("/v3/api-docs.yaml")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        var spec = new JsonMapper().readTree(json);
        assertThat(spec).isEqualTo(new YAMLMapper().readTree(yaml));
        var ids = new HashSet<String>();
        var keyed = new HashSet<String>();
        int conditional = 0;
        int members = 0;
        int links = 0;
        for (var path : spec.get("paths")) {
            for (var operation : path) {
                String id = operation.get("operationId").asString();
                assertThat(ids.add(id)).as(id).isTrue();
                var security = operation.get("security");
                if ("sendCode".equals(id)) {
                    assertThat(security.size()).isEqualTo(2);
                    assertThat(security.get(0).propertyNames()).containsExactly("Member");
                    assertThat(security.get(1).isObject() && security.get(1).isEmpty()).isTrue();
                    assertThat(operation.at("/responses/401/$ref").asString())
                            .isEqualTo("#/components/responses/E401_AUTH_REQUIRED");
                    conditional++;
                } else if (security.isEmpty()) {
                    assertThat(operation.get("tags").get(0).asString()).isIn("회원 인증", "카카오 인증");
                } else if (operation.get("tags").get(0).asString().equals("문자 링크")) {
                    assertThat(security.size()).as(id).isOne();
                    assertThat(security.get(0).propertyNames()).as(id).containsExactly("TaskLink");
                    links++;
                } else {
                    assertThat(security.size()).as(id).isOne();
                    assertThat(security.get(0).propertyNames()).as(id).containsExactly("Member");
                    members++;
                }
                for (var parameter : operation.path("parameters")) {
                    if ("Idempotency-Key".equals(parameter.get("name").asString())) {
                        assertThat(parameter.get("required").asBoolean()).isTrue();
                        keyed.add(id);
                    }
                }
            }
        }
        assertThat(spec.at("/paths/~1me~1access-logs/get/description").asString())
                .contains("LINK-03", "LINK-04");
        String startCookie = spec.at("/paths/~1auth~1kakao~1start/post/responses/200/headers/Set-Cookie/schema/example").asString();
        assertThat(startCookie).contains("SameSite=None", "Secure", "HttpOnly", "Partitioned", "Max-Age=300");
        for (int status : new int[]{200, 202}) {
            assertThat(spec.at("/paths/~1auth~1kakao~1exchange/post/responses/" + status
                    + "/headers/Set-Cookie/schema/example").asString())
                    .contains("lk_kakao=;", "Path=/api/v1/auth/kakao;", "SameSite=None", "Partitioned", "Max-Age=0");
        }
        assertThat(spec.at("/paths/~1me/put/operationId").asString()).isEqualTo("changeMyName");
        assertThat(spec.at("/paths/~1me/delete/operationId").asString()).isEqualTo("withdrawMember");
        assertThat(spec.at("/paths/~1auth~1session/delete/operationId").asString()).isEqualTo("logout");
        assertThat(spec.at("/paths/~1me~1tasks~1{taskId}~1delegate-permission/put/operationId").asString())
                .isEqualTo("setTaskDelegatePermission");
        assertThat(spec.at("/components/schemas/Tasks/properties/activeDelegation/nullable").asBoolean()).isTrue();
        assertThat(spec.at("/paths/~1me~1tasks/get/responses/200/content/application~1json/example/activeDelegation/unallowedTaskCount")
                .asInt()).isOne();
        assertThat(spec.at("/paths/~1delegations~1{delegationId}~1tasks/get/responses/200/content/application~1json/example")
                .has("activeDelegation")).isFalse();
        var link = spec.at("/paths/~1auth~1kakao~1link/post");
        assertThat(link.get("security").isEmpty()).isTrue();
        assertThat(link.at("/requestBody/content/application~1json/schema/required").toString())
                .contains("signupToken", "proofToken", "password", "consent");
        assertThat(link.at("/responses/200/content/application~1json/schema/$ref").asString())
                .isEqualTo("#/components/schemas/Session");
        assertThat(ids).hasSize(46).contains("linkKakao", "changeMyName", "withdrawMember", "changeMyPassword",
                "changeMyPhone", "resetPassword", "myAccessHistory", "getNotificationSettings", "replaceNotificationSettings");
        assertThat(conditional).isOne();
        assertThat(members).isEqualTo(32);
        assertThat(links).isEqualTo(4);
        assertThat(keyed).containsExactlyInAnyOrder("startHandover", "endHandover", "writeProgress");
    }
}

@WebMvcTest
@MockitoBean(types = JwtDecoder.class)
@ContextConfiguration(classes = {SecurityConfig.class, SwaggerConfig.class})
@ActiveProfiles("local")
class SwaggerLocalTest {
    @Test
    void opensLocalDocs(@Autowired MockMvc mvc) throws Exception {
        mvc.perform(get("/swagger-ui/index.html")).andExpect(status().isOk());
        mvc.perform(get("/v3/api-docs")).andExpect(status().isOk());
    }
}

@WebMvcTest
@MockitoBean(types = JwtDecoder.class)
@ContextConfiguration(classes = {SecurityConfig.class, SwaggerConfig.class})
class SwaggerDisabledTest {
    @Test
    void blocksAllDocumentation(@Autowired MockMvc mvc, @Autowired ApplicationContext context) throws Exception {
        assertThat(context.getBeansOfType(SwaggerConfig.class)).isEmpty();
        for (String path : List.of("/swagger-ui.html", "/swagger-ui/index.html", "/swagger-ui/init.js",
                "/swagger-ui/swagger-ui.css", "/swagger-ui/swagger-ui-bundle.js", "/v3/api-docs", "/v3/api-docs.yaml")) {
            mvc.perform(get(path)).andExpect(status().isUnauthorized());
        }
    }
}

@ActiveProfiles("prod")
class SwaggerProductionTest extends SwaggerDisabledTest {}

@ActiveProfiles({"dev", "prod"})
class SwaggerMixedProfilesTest extends SwaggerDisabledTest {}
