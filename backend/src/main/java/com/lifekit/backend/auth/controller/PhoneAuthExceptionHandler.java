package com.lifekit.backend.auth.controller;

import com.lifekit.backend.auth.service.AuthException;
import com.lifekit.backend.delegation.controller.DelegationController;
import com.lifekit.backend.life.controller.LifeEntryController;
import java.util.Map;
import java.util.UUID;

import com.lifekit.backend.task.controller.TaskController;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.HandlerMethod;

@RestControllerAdvice(
        assignableTypes = {
                PhoneVerificationController.class,
                SignupController.class,
                LoginController.class,
                DelegateAuthController.class,
                MemberSessionController.class,
                LifeEntryController.class,
                DelegationController.class,
                TaskController.class
        }
)
public class PhoneAuthExceptionHandler {

    @ExceptionHandler(AuthException.class)
    public ResponseEntity<Map<String, Object>> handleAuth(
            AuthException e) {

        return error(e.getStatus(), e.getCode(), e.getMessage());
    }

    @ExceptionHandler({
            MethodArgumentNotValidException.class,
            HttpMessageNotReadableException.class
    })
    public ResponseEntity<Map<String, Object>> handleValidation(
            Exception e, HandlerMethod handler) {
        if (handler.getBeanType() == DelegationController.class
                && handler.getMethod().getName().equals("confirm")) {
            return error(400, "INVALID_DELEGATION_PROOF", "유효하지 않은 연결 인증 증표입니다.");
        }

        return error(
                400,
                "INVALID_INPUT",
                "입력값을 확인해 주세요.");
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<Map<String, Object>> handleConflict(
            DataIntegrityViolationException e) {

        return error(
                409,
                "STATE_CONFLICT",
                "데이터 상태가 변경되었습니다. 다시 확인해 주세요.");
    }

    private ResponseEntity<Map<String, Object>> error(
            int status, String code, String message) {

        return ResponseEntity.status(status)
                .cacheControl(CacheControl.noStore())
                .body(Map.of(
                        "code", code,
                        "message", message,
                        "traceId", "tr_" + UUID.randomUUID()));
    }
}
