package com.lifekit.backend.tasklink.web;

import static com.lifekit.backend.tasklink.service.TaskLinkAction.*;
import static com.lifekit.backend.tasklink.web.TaskLinkWebConfig.CREDENTIAL;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.http.HttpHeaders.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.lifekit.backend.decision.dto.Decision;
import com.lifekit.backend.decision.service.DecisionAuthorizer;
import com.lifekit.backend.preview.service.PreviewAuthorizer;
import com.lifekit.backend.progress.service.ProgressAuthorizer;
import com.lifekit.backend.tasklink.repository.TaskAccessTokenRepository;
import com.lifekit.backend.tasklink.repository.TaskAccessTokenRepository.Access;
import com.lifekit.backend.tasklink.repository.TaskAccessTokenRepository.CurrentAccess;
import com.lifekit.backend.tasklink.service.TaskAccessTokenService;
import com.lifekit.backend.tasklink.service.TaskLinkCredential;
import com.lifekit.backend.tasklink.service.TaskLinkException;
import com.lifekit.backend.work.service.WorkTokenResolver;
import jakarta.servlet.http.HttpServletRequest;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Collections;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(classes = {TaskLinkWebConfig.class, TaskLinkHttpTest.LinkTestConfig.class})
@Transactional
class TaskLinkHttpTest {

    // 실제 업무 컨트롤러와 Probe가 같은 경로를 사용하므로 애플리케이션 전체를 스캔하지 않는다.
    // MVC와 트랜잭션은 자동 구성하고, 문자 링크 인증에 필요한 실제 컴포넌트만 등록한다.
    @TestConfiguration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @Import({Probe.class, TaskLinkRequestAuthorization.class, TaskAccessTokenService.class, TaskLinkExceptionHandler.class})
    static class LinkTestConfig {}

    private static final String ROOT = "/api/v1/guest/request";
    private final LocalDateTime deadline = LocalDateTime.now(ZoneOffset.UTC).plusDays(1);
    private final String token = randomToken();
    private final String bearer = "Bearer " + token;

    @Autowired WebApplicationContext context;
    @Autowired TaskAccessTokenService service;
    @Autowired JsonMapper json;
    @Autowired HttpServletRequest currentRequest;
    @Autowired PreviewAuthorizer previews;
    @Autowired WorkTokenResolver work;
    @Autowired DecisionAuthorizer decisions;
    @Autowired ProgressAuthorizer progress;
    @MockitoBean TaskAccessTokenRepository repository;
    private MockMvc mvc;

    @BeforeEach
    void setup() {
        // MVC 설정과 실제 권한 서비스를 검증한다. #14의 회원 인증 필터 체인은 통합 후 별도로 검사한다.
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @Test
    void requestAttributeCannotReplaceAuthorizationHeader() throws Exception {
        error(get(ROOT).requestAttr(CREDENTIAL, credential()), 401, "INVALID_LINK");
        verifyNoInteractions(repository);
    }

    @Test
    void rejectsMissingDuplicateAndCombinedHeadersBeforeLookup() throws Exception {
        error(get(ROOT).param("token", token), 401, "INVALID_LINK");
        error(get(ROOT).header(AUTHORIZATION, bearer, bearer), 401, "INVALID_LINK");
        error(get(ROOT).header(AUTHORIZATION, bearer + ", " + bearer), 401, "INVALID_LINK");
        verifyNoInteractions(repository);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "Bearer", "Bearer ", "Basic ", "Bearer\t", " Bearer ", "Bearer a.b."})
    void rejectsMalformedHeadersAndMemberJwt(String prefix) throws Exception {
        error(get(ROOT).header(AUTHORIZATION, prefix), 401, "INVALID_LINK");
        if (!prefix.equals("Bearer ")) {
            error(get(ROOT).header(AUTHORIZATION, prefix + token), 401, "INVALID_LINK");
        }
        verifyNoInteractions(repository);
    }

    @Test
    void rejectsWrongLengthAndTrailingWhitespace() throws Exception {
        error(get(ROOT).header(AUTHORIZATION, bearer.substring(0, bearer.length() - 1)), 401, "INVALID_LINK");
        error(get(ROOT).header(AUTHORIZATION, bearer + "a"), 401, "INVALID_LINK");
        error(get(ROOT).header(AUTHORIZATION, bearer + " "), 401, "INVALID_LINK");
        verifyNoInteractions(repository);
    }

    @Test
    void checksEveryGuestRouteAndLeavesMemberRoutesAlone() throws Exception {
        error(post(ROOT + "/decision"), 401, "INVALID_LINK");
        error(get(ROOT + "/work"), 401, "INVALID_LINK");
        error(post(ROOT + "/records"), 401, "INVALID_LINK");
        mvc.perform(get("/api/v1/me").header(AUTHORIZATION, "Bearer a.b.c"))
                .andExpect(status().isOk()).andExpect(header().doesNotExist(CACHE_CONTROL));
        verifyNoInteractions(repository);
    }

    @Test
    void validFormatStillRequiresStoredTokenAndLiveAccess() throws Exception {
        error(get(ROOT).header(AUTHORIZATION, bearer), 401, "INVALID_LINK");
        when(repository.findByTokenHash(anyString())).thenReturn(Optional.of(new Access(11, 22, deadline, deadline.minusDays(2))));
        error(get(ROOT).header(AUTHORIZATION, bearer), 410, "ACCESS_ENDED");
        verify(repository, never()).lockCurrentAccess(anyLong(), anyLong());
    }

    @Test
    void acceptsCaseInsensitiveSchemeAndKeepsCredentialsOutOfResponse() throws Exception {
        active("PENDING");
        var result = mvc.perform(get(ROOT).header(AUTHORIZATION, "bEaReR   " + token))
                .andExpect(status().isOk()).andExpect(header().string(CACHE_CONTROL, "no-store"))
                .andExpect(content().string("ok")).andReturn();
        assertThat(result.getRequest().getAttribute(CREDENTIAL)).hasToString("[REDACTED]");
        verify(repository).lockCurrentAccess(11, 22);
        mvc.perform(post(ROOT + "/decision").header(AUTHORIZATION, bearer))
                .andExpect(status().isOk()).andExpect(header().string(CACHE_CONTROL, "no-store"));
        error(get(ROOT + "/work").header(AUTHORIZATION, bearer), 403, "REQUEST_FORBIDDEN");
    }

    @Test
    void mapsConflictsAndAllowsCompletedWorkRead() throws Exception {
        active("COMPLETED");
        error(post(ROOT + "/decision").header(AUTHORIZATION, bearer), 409, "REQUEST_DECIDED");
        error(post(ROOT + "/records").header(AUTHORIZATION, bearer), 409, "WORK_COMPLETED");
        mvc.perform(get(ROOT + "/work").header(AUTHORIZATION, bearer))
                .andExpect(status().isOk()).andExpect(header().string(CACHE_CONTROL, "no-store"));
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void refusesToReleaseLocksBeforeBusinessTransaction() {
        var credential = credential();
        assertThatThrownBy(() -> service.authorizeRequest(credential, PREVIEW))
                .isInstanceOf(IllegalTransactionStateException.class);
        verifyNoInteractions(repository);
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void identifiesOnlyTheStoredTokenForWorkAudit() {
        var credential = credential();
        assertThatThrownBy(() -> service.identifyForAccessLog(null))
                .isInstanceOf(TaskLinkException.class).hasMessage("INVALID_LINK");
        verifyNoInteractions(repository);

        when(repository.findIdForAccessLog(anyString())).thenReturn(Optional.empty()).thenReturn(Optional.of(11L));
        assertThatThrownBy(() -> service.identifyForAccessLog(credential))
                .isInstanceOf(TaskLinkException.class).hasMessage("INVALID_LINK");
        assertThat(service.identifyForAccessLog(credential)).isEqualTo(11L);
        verify(repository, times(2)).findIdForAccessLog(anyString());
        verifyNoMoreInteractions(repository);
    }

    @Test
    void refusesAccessLogIdentificationInsideBusinessTransaction() {
        var credential = credential();
        assertThatThrownBy(() -> service.identifyForAccessLog(credential))
                .isInstanceOf(IllegalTransactionStateException.class);
        verifyNoInteractions(repository);
    }

    @Test
    void workRouteRejectsMemberAndDuplicateCredentialsBeforeLookup() throws Exception {
        error(get(ROOT + "/work").header(AUTHORIZATION, "Bearer a.b.c"), 401, "INVALID_LINK");
        error(get(ROOT + "/work").header(AUTHORIZATION, bearer, bearer), 401, "INVALID_LINK");
        error(get(ROOT + "/work").param("tokenId", "11"), 401, "INVALID_LINK");
        verifyNoInteractions(repository);
    }

    @Test
    void previewUsesTokenIdInsteadOfTaskOrRequestId() {
        active("PENDING");
        currentRequest.setAttribute(CREDENTIAL, credential());
        currentRequest.setAttribute("tokenId", 99L);
        assertThat(previews.authorizePreview()).isEqualTo(11L);
        verify(repository).lockCurrentAccess(11, 22);
        verify(repository, never()).findIdForAccessLog(anyString());
    }

    @Test
    void previewRejectsMissingOrWrongAttributeEvenWhenAnIdIsPresent() {
        currentRequest.setAttribute("tokenId", 11L);
        assertThatThrownBy(previews::authorizePreview).isInstanceOf(TaskLinkException.class).hasMessage("INVALID_LINK");
        currentRequest.setAttribute(CREDENTIAL, bearer);
        assertThatThrownBy(previews::authorizePreview).isInstanceOf(TaskLinkException.class).hasMessage("INVALID_LINK");
        verifyNoInteractions(repository);
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void workIdentifiesWithoutGrantingAccessOrCachingThePreviousCredential() {
        currentRequest.setAttribute(CREDENTIAL, credential());
        when(repository.findIdForAccessLog(anyString())).thenReturn(Optional.of(11L));
        assertThat(work.resolveTokenId()).isEqualTo(11L);
        currentRequest.removeAttribute(CREDENTIAL);
        assertThatThrownBy(work::resolveTokenId).isInstanceOf(TaskLinkException.class).hasMessage("INVALID_LINK");
        verify(repository).findIdForAccessLog(anyString());
        verifyNoMoreInteractions(repository);
    }

    @Test
    void workIdentificationCannotRunInThePreviewTransaction() {
        currentRequest.setAttribute(CREDENTIAL, credential());
        assertThatThrownBy(work::resolveTokenId).isInstanceOf(IllegalTransactionStateException.class);
        verifyNoInteractions(repository);
    }

    @Test
    void decisionsReturnOnlyTheCredentialTokenIdAndRejectOppositeDecisions() {
        currentRequest.setAttribute(CREDENTIAL, credential());
        currentRequest.setAttribute("tokenId", 99L);
        active("ACCEPTED");
        assertThat(decisions.authorizeDecision(Decision.ACCEPT)).isEqualTo(11L);
        assertThatThrownBy(() -> decisions.authorizeDecision(Decision.REJECT))
                .isInstanceOf(TaskLinkException.class).hasMessage("REQUEST_DECIDED");
        active("REJECTED");
        assertThat(decisions.authorizeDecision(Decision.REJECT)).isEqualTo(11L);
        assertThatThrownBy(() -> decisions.authorizeDecision(Decision.ACCEPT))
                .isInstanceOf(TaskLinkException.class).hasMessage("REQUEST_DECIDED");
        verify(repository, never()).lockCurrentAccess(anyLong(), anyLong());
    }

    @Test
    void completedTaskCanReachIdempotencyButNotCreateAnotherRecord() {
        currentRequest.setAttribute(CREDENTIAL, credential());
        active("COMPLETED");
        assertThat(progress.authorizeProgress()).isEqualTo(11L);
        verify(repository).findAccessForWrite(11, 22);
        verify(repository, never()).lockCurrentAccess(anyLong(), anyLong());
        assertThatThrownBy(() -> service.authorizeRequest(credential(), WRITE_RECORD))
                .isInstanceOf(TaskLinkException.class).hasMessage("WORK_COMPLETED");
    }

    @Test
    void writeRequiresCurrentCredentialAndNeverUsesRequestIds() {
        currentRequest.setAttribute("tokenId", 11L);
        currentRequest.setAttribute(CREDENTIAL, bearer);
        assertThatThrownBy(progress::authorizeProgress).isInstanceOf(TaskLinkException.class).hasMessage("INVALID_LINK");
        currentRequest.removeAttribute(CREDENTIAL);
        assertThatThrownBy(() -> decisions.authorizeDecision(Decision.ACCEPT))
                .isInstanceOf(TaskLinkException.class).hasMessage("INVALID_LINK");
        verifyNoInteractions(repository);
    }

    @Test
    void bothWriteRoutesRejectUnknownAndClosedLinks() throws Exception {
        for (String path : new String[]{"/decision", "/records"}) {
            error(post(ROOT + path).header(AUTHORIZATION, bearer).param("tokenId", "11"), 401, "INVALID_LINK");
        }
        when(repository.findByTokenHash(anyString())).thenReturn(Optional.of(new Access(11, 22, deadline, null)));
        for (String path : new String[]{"/decision", "/records"}) {
            error(post(ROOT + path).header(AUTHORIZATION, bearer), 410, "ACCESS_ENDED");
        }
        verify(repository, times(2)).findAccessForWrite(11, 22);
        verify(repository, never()).lockCurrentAccess(anyLong(), anyLong());
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void writePrecheckRequiresBusinessTransaction() {
        currentRequest.setAttribute(CREDENTIAL, credential());
        assertThatThrownBy(progress::authorizeProgress).isInstanceOf(IllegalTransactionStateException.class);
        assertThatThrownBy(() -> decisions.authorizeDecision(Decision.REJECT))
                .isInstanceOf(IllegalTransactionStateException.class);
        verifyNoInteractions(repository);
    }

    private TaskLinkCredential credential() {
        return TaskLinkCredential.fromHeaders(Collections.enumeration(Collections.singletonList(bearer)));
    }

    private void active(String status) {
        var current = mock(CurrentAccess.class);
        when(current.getTaskStatus()).thenReturn(status);
        when(current.getShareUntil()).thenReturn(deadline);
        when(current.getExpiresAt()).thenReturn(deadline);
        when(repository.findByTokenHash(anyString())).thenReturn(Optional.of(new Access(11, 22, deadline, null)));
        when(repository.lockCurrentAccess(11, 22)).thenReturn(Optional.of(current));
        when(repository.findAccessForWrite(11, 22)).thenReturn(Optional.of(current));
    }

    private void error(RequestBuilder request, int expectedStatus, String code) throws Exception {
        var response = mvc.perform(request).andExpect(status().is(expectedStatus))
                .andExpect(header().string(CACHE_CONTROL, "no-store")).andReturn().getResponse();
        var body = json.readTree(response.getContentAsByteArray());
        assertThat(body.size()).isEqualTo(3);
        assertThat(body.path("code").asString()).isEqualTo(code);
        assertThat(body.path("message").asString()).isNotBlank();
        assertThat(body.path("traceId").asString()).matches("[A-Za-z0-9_-]{1,64}");
        assertThat(body.toString()).doesNotContain(token, "Bearer");
    }

    private static String randomToken() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    // 실제 업무 API를 노출하지 않고 각 경로의 인증 계약만 재현한다.
    @TestComponent
    @RestController
    static class Probe {
        private final TaskAccessTokenService service;

        private final PreviewAuthorizer previews;

        private final DecisionAuthorizer decisions;
        private final ProgressAuthorizer progress;

        Probe(TaskAccessTokenService service, PreviewAuthorizer previews,
              DecisionAuthorizer decisions, ProgressAuthorizer progress) {
            this.decisions = decisions;
            this.progress = progress;
            this.previews = previews;
            this.service = service;
        }

        @GetMapping(ROOT)
        String preview() {
            previews.authorizePreview();
            return "ok";
        }

        @PostMapping(ROOT + "/decision")
        void reject() {
            decisions.authorizeDecision(Decision.REJECT);
        }

        @GetMapping(ROOT + "/work")
        void read(@RequestAttribute(CREDENTIAL) TaskLinkCredential credential) {
            service.authorizeRequest(credential, READ_WORK);
        }

        @PostMapping(ROOT + "/records")
        void newRecord(@RequestAttribute(CREDENTIAL) TaskLinkCredential credential) {
            progress.authorizeProgress();
            service.authorizeRequest(credential, WRITE_RECORD);
        }

        @GetMapping("/api/v1/me")
        String member() {
            return "member";
        }
    }
}
