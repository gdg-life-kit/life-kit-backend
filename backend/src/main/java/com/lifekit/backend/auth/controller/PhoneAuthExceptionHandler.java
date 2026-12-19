package com.lifekit.backend.auth.controller;

import com.lifekit.backend.auth.service.AuthException;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

@RestControllerAdvice(
        assignableTypes = PhoneVerificationController.class
)
public class PhoneAuthExceptionHandler {

    @ExceptionHandler(AuthException.class)
    public ResponseEntity<Map<String, Object>> handleAuth(
            AuthException e) {

        return error(
                e.getStatus(),
                e.getCode(),
                e.getMessage()
        );
    }

    @ExceptionHandler({
            MethodArgumentNotValidException.class,
            HttpMessageNotReadableException.class
    })
    public ResponseEntity<Map<String, Object>> handleValidation(
            Exception e) {

        return error(
                400,
                "INVALID_INPUT",
                "입력값을 확인해 주세요."
        );
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<Map<String, Object>> handleConflict(
            DataIntegrityViolationException e) {

        return error(
                429,
                "TOO_MANY_REQUESTS",
                "잠시 후 다시 시도해 주세요."
        );
    }

    private ResponseEntity<Map<String, Object>> error(
            int status, String code, String message) {

        return ResponseEntity.status(status)
                .cacheControl(CacheControl.noStore())
                .body(Map.of(
                        "code", code,
                        "message", message,
                        "traceId", "tr_" + UUID.randomUUID()
                ));
    }
}
