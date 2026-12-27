package com.lifekit.backend.auth.kakao.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.lifekit.backend.auth.entity.PhoneVerification;
import com.lifekit.backend.auth.entity.VerificationPurpose;
import com.lifekit.backend.auth.kakao.service.KakaoClient;
import com.lifekit.backend.auth.kakao.service.KakaoTokenUtil;
import com.lifekit.backend.auth.repository.PhoneVerificationRepository;
import com.lifekit.backend.user.entity.AccountType;
import com.lifekit.backend.user.entity.User;
import com.lifekit.backend.user.repository.UserRepository;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.sql.DataSource;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

@SpringBootTest(properties = {
        "spring.datasource.url=${TEST_DB_URL}",
        "spring.datasource.username=${TEST_DB_USERNAME}",
        "spring.datasource.password=${TEST_DB_PASSWORD}",
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.flyway.enabled=true",
        "spring.jpa.properties.hibernate.session_factory.statement_inspector="
                + "com.lifekit.backend.auth.kakao.controller.KakaoAuthControllerTest$LockInspector",
        "AUTH_OTP_SECRET=test-only-secret-for-phone-verification",
        "LIFE_KIT_JWT_SECRET=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
        "LIFE_KIT_DATA_KEY=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
        "LIFE_KIT_TERMS_VERSION=test-1",
        "LIFE_KIT_PRIVACY_VERSION=test-1"
})
@AutoConfigureMockMvc
@ActiveProfiles("local")
@EnabledIfEnvironmentVariable(
        named = "TEST_DB_URL",
        matches = "^jdbc:mysql://(?:localhost|127[.]0[.]0[.]1):[0-9]{1,5}/life_kit_test(?:\\?.*)?$")
class KakaoAuthControllerTest {

    private static final String FRONT = "https://life-kit-front.vercel.app";
    private static final String BASE_URL = "/api/v1/auth/kakao";

    private static final String OTP_SECRET =
            "test-only-secret-for-phone-verification";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PhoneVerificationRepository verificationRepository;

    @MockitoBean
    private KakaoClient kakaoClient;

    private Long kakaoUserId;
    private String phone;

    private final List<String> cookieHashes = new ArrayList<>();

    @BeforeEach
    void setUp() {
        kakaoUserId = ThreadLocalRandom.current()
                .nextLong(1000000000000L, Long.MAX_VALUE);

        String candidate;

        do {
            candidate = String.format(
                    Locale.ROOT,
                    "010%08d",
                    ThreadLocalRandom.current().nextInt(100000000));

        } while (userRepository.existsByPhoneNumber(candidate)
                || jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM phone_verifications WHERE phone_number = ?",
                Long.class,
                candidate) > 0);

        phone = candidate;

        when(kakaoClient.authorizationUrl(anyString()))
                .thenAnswer(invocation ->
                        "https://kauth.kakao.com/oauth/authorize?state="
                                + invocation.getArgument(0, String.class));

        when(kakaoClient.exchangeUserId(anyString()))
                .thenReturn(kakaoUserId);
    }

    @AfterEach
    void cleanUp() {
        jdbcTemplate.update(
                "DELETE FROM kakao_signup_tokens WHERE kakao_user_id = ?",
                kakaoUserId);

        jdbcTemplate.update(
                "DELETE FROM kakao_accounts WHERE kakao_user_id = ?",
                kakaoUserId);

        if (phone != null) {
            jdbcTemplate.update(
                    """
                    DELETE FROM user_consents
                    WHERE user_id IN (
                      SELECT id FROM users WHERE phone_number = ?
                    )
                    """,
                    phone);

            jdbcTemplate.update(
                    "DELETE FROM users WHERE phone_number = ?", phone);

            jdbcTemplate.update(
                    "DELETE FROM phone_verifications WHERE phone_number = ?",
                    phone);
        }

        for (String hash : cookieHashes) {
            jdbcTemplate.update(
                    "DELETE FROM kakao_auth_flows WHERE cookie_hash = ?", hash);
        }

        cookieHashes.clear();
    }

    @Test
    void missingCookieIsRejected() throws Exception {
        mockMvc.perform(post(BASE_URL + "/exchange")
                        .with(r -> { r.setRemoteAddr("test-" + kakaoUserId); return r; })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                {
                  "code": "test-code",
                  "state": "test-state"
                }
                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("KAKAO_INVALID_FLOW"));

        verify(kakaoClient, never()).exchangeUserId(anyString());
    }

    @Test
    void mismatchedStateIsRejected() throws Exception {
        StartedFlow flow = startFlow();

        mockMvc.perform(post(BASE_URL + "/exchange")
                        .with(r -> { r.setRemoteAddr("test-" + kakaoUserId); return r; })
                        .cookie(new Cookie("lk_kakao", flow.cookieToken()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                {
                  "code": "test-code",
                  "state": "%s"
                }
                """.formatted(KakaoTokenUtil.randomToken())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("KAKAO_INVALID_FLOW"));

        verify(kakaoClient, never()).exchangeUserId(anyString());
    }

    @Test
    void authenticationFlowCannotBeReused() throws Exception {
        StartedFlow flow = startFlow();

        exchange(flow)
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.signupToken").isNotEmpty());

        exchange(flow)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("KAKAO_INVALID_FLOW"));
    }

    @Test
    void kakaoSignupAndLoginSucceed() throws Exception {
        String signupToken = issueSignupToken();
        String proofToken = createProofToken();

        String body = signupBody(signupToken, proofToken);

        mockMvc.perform(post(BASE_URL + "/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.member.accountType").value("GENERAL"));

        User user = userRepository.findByPhoneNumber(phone)
                .orElseThrow();

        assertThat(user.getPasswordHash()).isNull();

        Long consentCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM user_consents WHERE user_id = ?",
                Long.class,
                user.getId());

        assertThat(consentCount).isEqualTo(2L);

        mockMvc.perform(post(BASE_URL + "/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isGone())
                .andExpect(jsonPath("$.code").value("KAKAO_SIGNUP_EXPIRED"));

        exchange(startFlow())
                .andExpect(status().isOk())
                .andExpect(result -> assertFlowCookie(result, 0))
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.member.userId").value(user.getPublicId()));
    }

    @Test
    void duplicatePhoneIsRejected() throws Exception {
        User existingUser = userRepository.saveAndFlush(
                new User(
                        "기존 회원",
                        phone,
                        "test-password-hash",
                        AccountType.GENERAL,
                        KakaoTokenUtil.now()));

        String signupToken = issueSignupToken();
        String proofToken = createProofToken();

        mockMvc.perform(post(BASE_URL + "/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(signupBody(signupToken, proofToken)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PHONE_IN_USE"));

        assertThat(userRepository.findByPhoneNumber(phone)
                .orElseThrow().getId())
                .isEqualTo(existingUser.getId());

        Long accountCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM kakao_accounts WHERE kakao_user_id = ?",
                Long.class,
                kakaoUserId);

        assertThat(accountCount).isZero();
    }

    @Test
    void missingStateDoesNotExchangeCode() throws Exception {
        rejectExchange(startFlow(), "{\"code\":\"test-code\"}");
    }

    @Test
    void missingCodeDoesNotExchangeCode() throws Exception {
        StartedFlow flow = startFlow();
        rejectExchange(flow, "{\"state\":\"" + flow.state() + "\"}");
    }

    @Test
    void invalidExchangeBodiesDoNotConsumeFlow() throws Exception {
        StartedFlow flow = startFlow();
        String valid = "{\"code\":\"test-code\",\"state\":\"" + flow.state() + "\"}";
        rejectExchange(flow, valid.replace("test-code", " "));
        rejectExchange(flow, valid.replace(flow.state(), " "));
        rejectExchange(flow, valid.replace("test-code", "a".repeat(2049)));
        rejectExchange(flow, valid.replace("\"test-code\"", "123"));
        rejectExchange(flow, "{");
        rejectExchange(flow, valid.replace("}", ",\"extra\":true}"));
        exchange(flow).andExpect(status().isAccepted());
        verify(kakaoClient).exchangeUserId("test-code");
    }

    private void rejectExchange(StartedFlow flow, String body) throws Exception {
        mockMvc.perform(post(BASE_URL + "/exchange")
                        .with(r -> { r.setRemoteAddr("test-" + kakaoUserId); return r; })
                        .cookie(new Cookie("lk_kakao", flow.cookieToken()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("KAKAO_INVALID_FLOW"));
        verify(kakaoClient, never()).exchangeUserId(anyString());
    }

    @Test
    void invalidSignupBodiesDoNotConsumeEitherToken() throws Exception {
        String body = signupBody(issueSignupToken(), createProofToken());
        for (String invalid : List.of(
                body.replace("카카오 테스트", " "),
                body.replace("}", ",\"extra\":true}"))) {
            signup(invalid).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
            assertThat(userRepository.existsByPhoneNumber(phone)).isFalse();
        }
        signup(body).andExpect(status().isCreated());
    }

    private ResultActions signup(String body) throws Exception {
        return mockMvc.perform(post(BASE_URL + "/signup")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    @Test
    void signupTokenExpiresWhileWaitingForLock() throws Exception {
        checkExpiryWhileLocked(true, 410, "KAKAO_SIGNUP_EXPIRED");
    }

    @Test
    void phoneProofExpiresWhileWaitingForLock() throws Exception {
        checkExpiryWhileLocked(false, 400, "INVALID_PROOF");
    }

    private void checkExpiryWhileLocked(boolean signupToken, int expectedStatus, String code)
            throws Exception {
        String body = signupBody(issueSignupToken(), createProofToken());
        String table = signupToken ? "kakao_signup_tokens" : "phone_verifications";
        String expiry = signupToken ? "expires_at" : "proof_expires_at";
        String key = signupToken ? "kakao_user_id" : "phone_number";
        Object id = signupToken ? (Object) kakaoUserId : phone;
        String where = " WHERE " + key + " = ?";
        CountDownLatch selecting = new CountDownLatch(1);
        Long consentsBefore = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM user_consents", Long.class);
        LocalDateTime deadline = KakaoTokenUtil.now().plusSeconds(4);
        assertThat(jdbcTemplate.update("UPDATE " + table + " SET " + expiry + " = ?" + where,
                deadline, id)).isOne();

        try (var pool = Executors.newSingleThreadExecutor()) {
            Future<ResultActions> waiting;
            try (var connection = dataSource.getConnection()) {
                connection.setAutoCommit(false);
                try (var lock = connection.prepareStatement(
                        "SELECT id FROM " + table + where + " FOR UPDATE")) {
                    lock.setObject(1, id);
                    try (var rows = lock.executeQuery()) {
                        assertThat(rows.next()).isTrue();
                    }
                    waiting = pool.submit(() -> {
                        LockInspector.watch.set(sql -> {
                            if (sql.contains(table) && sql.contains("for update")) {
                                selecting.countDown();
                            }
                        });
                        try {
                            return signup(body);
                        } finally {
                            LockInspector.watch.remove();
                        }
                    });
                    assertThat(selecting.await(8, TimeUnit.SECONDS)).isTrue();
                    assertThat(KakaoTokenUtil.now()).isBefore(deadline);
                    while (KakaoTokenUtil.now().isBefore(deadline)) {
                        Thread.sleep(25);
                    }
                    assertThat(waiting.isDone()).isFalse();
                } finally {
                    connection.rollback();
                }
            }
            waiting.get(10, TimeUnit.SECONDS)
                    .andExpect(status().is(expectedStatus))
                    .andExpect(jsonPath("$.code").value(code));
        }
        assertThat(userRepository.existsByPhoneNumber(phone)).isFalse();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM user_consents", Long.class)).isEqualTo(consentsBefore);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM phone_verifications WHERE phone_number = ? AND consumed_at IS NULL",
                Long.class, phone)).isOne();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM kakao_signup_tokens WHERE kakao_user_id = ? AND consumed_at IS NULL",
                Long.class, kakaoUserId)).isOne();
    }

    // Only signal SQL issued by the waiting request. No production clock or repository is mocked.
    public static class LockInspector implements StatementInspector {
        private static final ThreadLocal<Consumer<String>> watch = new ThreadLocal<>();

        @Override
        public String inspect(String sql) {
            Consumer<String> observer = watch.get();
            if (observer != null) {
                observer.accept(sql.toLowerCase(Locale.ROOT));
            }
            return sql;
        }
    }

    @Test
    void untrustedOriginCannotStartOrExchange() throws Exception {
        mockMvc.perform(post(BASE_URL + "/start").header("Origin", "https://other.example"))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist("Set-Cookie"));
        verify(kakaoClient, never()).authorizationUrl(anyString());

        StartedFlow flow = startFlow();
        mockMvc.perform(post(BASE_URL + "/exchange")
                        .with(r -> { r.setRemoteAddr("test-" + kakaoUserId); return r; })
                        .header("Origin", "https://other.example")
                        .cookie(new Cookie("lk_kakao", flow.cookieToken()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"code":"test-code","state":"%s"}
                                """.formatted(flow.state())))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
        verify(kakaoClient, never()).exchangeUserId(anyString());
        exchange(flow).andExpect(status().isAccepted());
    }

    private void assertFlowCookie(MvcResult result, int maxAge) {
        var response = result.getResponse();
        assertThat(response.getHeader("Access-Control-Allow-Origin")).isEqualTo(FRONT);
        assertThat(response.getHeader("Access-Control-Allow-Credentials")).isEqualTo("true");
        assertThat(response.getHeader("Set-Cookie"))
                .startsWith(maxAge == 0 ? "lk_kakao=;" : "lk_kakao=")
                .contains("Path=/api/v1/auth/kakao;", "HttpOnly", "Secure", "SameSite=None",
                        "Partitioned", "Max-Age=" + maxAge + ";")
                .doesNotContain("Domain=");
    }

    private StartedFlow startFlow() throws Exception {
        MvcResult result = mockMvc.perform(post(BASE_URL + "/start").header("Origin", FRONT)
                        .with(r -> { r.setRemoteAddr("test-" + kakaoUserId); return r; }))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authorizationUrl").isNotEmpty())
                .andReturn();

        String header = result.getResponse().getHeader("Set-Cookie");

        assertFlowCookie(result, 300);

        String cookieToken = header
                .split(";", 2)[0]
                .substring("lk_kakao=".length());

        cookieHashes.add(KakaoTokenUtil.hash(cookieToken));

        String url = JsonPath.read(
                result.getResponse().getContentAsString(),
                "$.authorizationUrl");

        String state = url.substring(url.indexOf("state=") + 6);

        return new StartedFlow(cookieToken, state);
    }

    private org.springframework.test.web.servlet.ResultActions exchange(
            StartedFlow flow) throws Exception {

        return mockMvc.perform(post(BASE_URL + "/exchange")
                        .with(r -> { r.setRemoteAddr("test-" + kakaoUserId); return r; })
                .header("Origin", FRONT)
                .cookie(new Cookie("lk_kakao", flow.cookieToken()))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
            {
              "code": "test-code",
              "state": "%s"
            }
            """.formatted(flow.state())));
    }

    private String issueSignupToken() throws Exception {
        MvcResult result = exchange(startFlow())
                .andExpect(status().isAccepted())
                .andExpect(response -> assertFlowCookie(response, 0))
                .andReturn();

        return JsonPath.read(
                result.getResponse().getContentAsString(),
                "$.signupToken");
    }

    @Test
    void phoneProofKeepsUtcFieldsAcrossJpaAndJdbc() throws Exception {
        createProofToken();
        Long id = jdbcTemplate.queryForObject(
                "SELECT id FROM phone_verifications WHERE phone_number = ?", Long.class, phone);
        var proof = verificationRepository.findById(id).orElseThrow();
        // MySQL DATETIME(6)은 시간대가 없다. JDBC로 읽은 값과 엔티티의 UTC 시각이 같아야 한다.
        LocalDateTime stored = jdbcTemplate.queryForObject(
                "SELECT proof_expires_at FROM phone_verifications WHERE id = ?",
                (rs, row) -> rs.getObject(1, LocalDateTime.class), id);
        assertThat(stored).isEqualTo(proof.getProofExpiresAt());

        LocalDateTime deadline = LocalDateTime.of(2026, 1, 1, 0, 0, 0, 123456000);
        jdbcTemplate.update("UPDATE phone_verifications SET proof_expires_at = ? WHERE id = ?",
                deadline, id);
        assertThat(verificationRepository.findById(id).orElseThrow().getProofExpiresAt())
                .isEqualTo(deadline);
    }

    private String createProofToken() throws Exception {
        String proofToken = KakaoTokenUtil.randomToken();
        LocalDateTime now = KakaoTokenUtil.now();

        PhoneVerification verification = new PhoneVerification(
                "ch_" + UUID.randomUUID(),
                phone,
                VerificationPurpose.SIGNUP,
                "test-code-hash",
                now,
                now.plusMinutes(3));

        Mac mac = Mac.getInstance("HmacSHA256");

        mac.init(new SecretKeySpec(
                OTP_SECRET.getBytes(StandardCharsets.UTF_8),
                "HmacSHA256"));

        String proofHash = HexFormat.of().formatHex(
                mac.doFinal(
                        ("proof:" + proofToken)
                                .getBytes(StandardCharsets.UTF_8)));

        verification.verify(proofHash, now.plusMinutes(5), now);

        verificationRepository.saveAndFlush(verification);

        return proofToken;
    }

    private String signupBody(String signupToken, String proofToken) {
        return """
        {
          "signupToken": "%s",
          "name": "카카오 테스트",
          "proofToken": "%s",
          "termsAccepted": true,
          "privacyAccepted": true
        }
        """.formatted(signupToken, proofToken);
    }

    @Autowired
    private org.springframework.security.crypto.password.PasswordEncoder encoder;
    @MockitoBean
    private com.lifekit.backend.auth.service.VerificationSmsSender sms;

    private final String password = UUID.randomUUID().toString();

    private User existing() {
        return userRepository.saveAndFlush(new User("기존 회원", phone, encoder.encode(password),
                AccountType.GENERAL, KakaoTokenUtil.now()));
    }

    private ResultActions send(String path, String body) throws Exception {
        return mockMvc.perform(post("/api/v1/auth/" + path).header("Origin", FRONT)
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private String linkProof() throws Exception {
        String response = send("challenges", """
                {"phone":"%s","purpose":"KAKAO_LINK"}
                """.formatted(phone)).andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        var code = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(sms).sendCode(org.mockito.ArgumentMatchers.eq(phone), code.capture());
        String proof = send("verifications", """
                {"challengeId":"%s","code":"%s"}
                """.formatted(JsonPath.<String>read(response, "$.challengeId"), code.getValue()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(proof, "$.proofToken");
    }

    private String linkBody(String signup, String proof) {
        return """
                {"signupToken":"%s","proofToken":"%s","password":"%s","consent":true}
                """.formatted(signup, proof, password);
    }

    @Test
    void linkPreservesOwnerAndAllowsBothLogins() throws Exception {
        User user = existing();
        String token = issueSignupToken();
        signup(signupBody(token, createProofToken())).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PHONE_IN_USE"));
        String body = linkBody(token, linkProof());
        var id = user.getId();
        String key = UUID.randomUUID().toString();
        User other = anotherMember();
        try {
            jdbcTemplate.update("""
                    INSERT INTO life_entries(public_id,owner_id,category,label_ciphertext,value_ciphertext,created_at,updated_at)
                    VALUES(?,?,'HOME',UUID(),UUID(),UTC_TIMESTAMP(),UTC_TIMESTAMP())
                    """, key, id);
            jdbcTemplate.update("INSERT INTO contacts(user_id,name,phone_number) VALUES(?,?,?)", id, key, phone);
            jdbcTemplate.update("""
                    INSERT INTO task_templates(public_id,user_id,contact_id,category,title)
                    SELECT ?,user_id,id,'HOME','task' FROM contacts WHERE user_id=? AND name=?
                    """, key, id, key);
            jdbcTemplate.update("""
                    INSERT INTO delegations(public_id,owner_id,delegate_id,status,delegate_name,created_at,updated_at)
                    VALUES(?,?,?,'ACTIVE','delegate',UTC_TIMESTAMP(),UTC_TIMESTAMP())
                    """, key, id, other.getId());
            String jwt = JsonPath.read(send("kakao/link", body).andExpect(status().isOk())
                    .andExpect(jsonPath("$.member.userId").value(user.getPublicId()))
                    .andReturn().getResponse().getContentAsString(), "$.accessToken");
            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/v1/me")
                    .header("Authorization", "Bearer " + jwt)).andExpect(status().isOk());
            send("login", """
                    {"phone":"%s","password":"%s"}
                    """.formatted(phone, password)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.member.userId").value(user.getPublicId()));
            exchange(startFlow()).andExpect(status().isOk())
                    .andExpect(jsonPath("$.member.userId").value(user.getPublicId()));
            send("kakao/link", body).andExpect(status().isGone());
            var saved = userRepository.findByPhoneNumber(phone).orElseThrow();
            assertThat(saved.getId()).isEqualTo(id);
            assertThat(saved.getPasswordHash()).isEqualTo(user.getPasswordHash());
            assertThat(saved.getName()).isEqualTo(user.getName());
            assertThat(jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM life_entries l JOIN task_templates t ON t.user_id=l.owner_id
                    JOIN delegations d ON d.owner_id=l.owner_id
                    WHERE l.owner_id=? AND l.public_id=? AND t.public_id=? AND d.public_id=?
                    AND d.delegate_id=? AND d.status='ACTIVE' AND t.deleted_at IS NULL
                    """, Long.class, id, key, key, key, other.getId())).isOne();
            assertThat(jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM phone_verifications
                    WHERE phone_number=? AND purpose='KAKAO_LINK' AND consumed_at IS NOT NULL
                    """, Long.class, phone)).isOne();
        } finally {
            jdbcTemplate.update("DELETE FROM delegations WHERE public_id=?", key);
            jdbcTemplate.update("DELETE FROM task_templates WHERE public_id=?", key);
            jdbcTemplate.update("DELETE FROM contacts WHERE user_id=? AND name=?", id, key);
            jdbcTemplate.update("DELETE FROM life_entries WHERE public_id=?", key);
            userRepository.deleteById(other.getId());
        }
    }

    private User anotherMember() {
        String number;
        do {
            number = String.format(Locale.ROOT, "010%08d", ThreadLocalRandom.current().nextInt(100000000));
        } while (userRepository.existsByPhoneNumber(number));
        return userRepository.saveAndFlush(new User("other", number, encoder.encode(password),
                AccountType.GENERAL, KakaoTokenUtil.now()));
    }

    @Test
    void linkRejectsBadInputAndPasswordWithoutBurningTokens() throws Exception {
        existing();
        String body = linkBody(issueSignupToken(), linkProof());
        for (String bad : List.of(body.replace("true", "false"), body.replace("true", "\"true\""),
                body.replace("}", ",\"userId\":1}"))) {
            send("kakao/link", bad).andExpect(status().isBadRequest());
        }
        send("kakao/link", body.replace(password, "incorrect-password"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("INVALID_PASSWORD"));
        send("kakao/link", body).andExpect(status().isOk());
    }

    @Test
    void linkRejectsWrongPurposeAccountAndExpiredProof() throws Exception {
        User user = existing();
        String signup = issueSignupToken();
        send("kakao/link", linkBody(signup, createProofToken())).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PROOF"));
        String body = linkBody(signup, linkProof());
        String where = " WHERE phone_number=? AND purpose='KAKAO_LINK'";
        jdbcTemplate.update("UPDATE phone_verifications SET account_user_id=NULL" + where, phone);
        send("kakao/link", body).andExpect(status().isBadRequest());
        jdbcTemplate.update("UPDATE phone_verifications SET account_user_id=?,proof_expires_at=UTC_TIMESTAMP()" + where,
                user.getId(), phone);
        send("kakao/link", body).andExpect(status().isBadRequest());
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM kakao_accounts WHERE user_id=?",
                Long.class, user.getId())).isZero();
    }

    @Test
    void linkRejectsBothDirectionsOfDuplicateOwnership() throws Exception {
        User user = existing();
        User other = anotherMember();
        String body = linkBody(issueSignupToken(), linkProof());
        try {
            jdbcTemplate.update("INSERT INTO kakao_accounts(user_id,kakao_user_id,created_at) VALUES(?,?,UTC_TIMESTAMP())",
                    other.getId(), kakaoUserId);
            send("kakao/link", body).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("KAKAO_LINK_CONFLICT"));
            jdbcTemplate.update("DELETE FROM kakao_accounts WHERE user_id=?", other.getId());
            jdbcTemplate.update("INSERT INTO kakao_accounts(user_id,kakao_user_id,created_at) VALUES(?,?,UTC_TIMESTAMP())",
                    user.getId(), kakaoUserId - 1);
            send("kakao/link", body).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("KAKAO_LINK_CONFLICT"));
            assertThat(jdbcTemplate.queryForObject("SELECT kakao_user_id FROM kakao_accounts WHERE user_id=?",
                    Long.class, user.getId())).isEqualTo(kakaoUserId - 1);
        } finally {
            jdbcTemplate.update("DELETE FROM kakao_accounts WHERE user_id IN (?,?)", user.getId(), other.getId());
            userRepository.deleteById(other.getId());
        }
    }

    @Test
    void linkSerializesCompetingExchanges() throws Exception {
        User user = existing();
        String proof = linkProof();
        String first = linkBody(issueSignupToken(), proof);
        String second = linkBody(issueSignupToken(), proof);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var ready = new java.util.concurrent.CyclicBarrier(2);
            var results = List.of(first, second).stream().map(body -> executor.submit(() -> {
                ready.await(10, TimeUnit.SECONDS);
                return send("kakao/link", body).andReturn().getResponse().getStatus();
            })).toList();
            assertThat(List.of(results.get(0).get(20, TimeUnit.SECONDS), results.get(1).get(20, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(200, 400);
        }
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM kakao_accounts WHERE user_id=?",
                Long.class, user.getId())).isOne();
    }

    @Test
    void linkChallengeDoesNotSendForUnknownPhone() throws Exception {
        send("challenges", """
                {"phone":"%s","purpose":"KAKAO_LINK"}
                """.formatted(phone)).andExpect(status().isAccepted());
        verify(sms, never()).sendCode(anyString(), anyString());
    }

    private record StartedFlow(String cookieToken, String state) {}
}
