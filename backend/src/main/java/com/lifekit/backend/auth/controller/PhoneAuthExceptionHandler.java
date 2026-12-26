
package com.lifekit.backend.auth.controller;

import com.lifekit.backend.auth.kakao.controller.KakaoAuthController;
import com.lifekit.backend.auth.service.AuthException;
import com.lifekit.backend.delegation.controller.DelegationController;
import com.lifekit.backend.task.controller.TaskController;
import com.lifekit.backend.home.controller.HomeController;
import com.lifekit.backend.life.controller.LifeEntryController;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.HandlerMethod;

@RestControllerAdvice(
        assignableTypes = {
                KakaoAuthController.class,
                AccountController.class,
                PhoneVerificationController.class,
                SignupController.class,
                DelegateAuthController.class,
                DelegationController.class,
                TaskController.class,
                HomeController.class,
                LifeEntryController.class,
                MemberSessionController.class,
                LoginController.class
        })
public class PhoneAuthExceptionHandler {

    @ExceptionHandler(AuthException.class)
    public ResponseEntity<Map<String, Object>> handleAuth(
            AuthException e) {

        return error(e.getStatus(), e.getCode(), e.getMessage(), e.getRetryAfterSeconds());
    }

    @ExceptionHandler({
            MethodArgumentNotValidException.class,
            HttpMessageNotReadableException.class
    })
    public ResponseEntity<Map<String, Object>> handleValidation(
            Exception e, HandlerMethod handler) {
        if (handler.getBeanType() == KakaoAuthController.class
                && handler.getMethod().getName().equals("exchange")) {
            return error(400, "KAKAO_INVALID_FLOW", "유효하지 않은 카카오 인증 요청입니다.");
        }
        if (handler.getBeanType() == DelegationController.class
                && handler.getMethod().getName().equals("confirm")) {
            return error(400, "INVALID_DELEGATION_PROOF", "유효하지 않은 연결 인증 증표입니다.");
        }

        return error(
                400,
                "INVALID_INPUT",
                "입력값을 확인해 주세요.");
    }

    @ExceptionHandler(DataAccessException.class)
    public ResponseEntity<Map<String, Object>> handleStorageFailure(
            DataAccessException e) {

        return error(
                500,
                "INTERNAL_ERROR",
                "요청을 처리하지 못했습니다. 잠시 후 다시 시도해 주세요.");
    }

    private ResponseEntity<Map<String, Object>> error(
            int status, String code, String message) {

        return error(status, code, message, null);
    }

    private ResponseEntity<Map<String, Object>> error(
            int status, String code, String message, Long retryAfterSeconds) {
        var response = ResponseEntity.status(status).cacheControl(CacheControl.noStore());
        if (retryAfterSeconds != null) {
            response.header(HttpHeaders.RETRY_AFTER, retryAfterSeconds.toString());
        }
        return response.body(Map.of(
                "code", code,
                "message", message,
                "traceId", "tr_" + UUID.randomUUID()));
    }
}
