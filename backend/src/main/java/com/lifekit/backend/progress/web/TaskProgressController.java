package com.lifekit.backend.progress.web;

import com.lifekit.backend.progress.dto.ProgressRequest;
import com.lifekit.backend.progress.dto.WorkResponse;
import com.lifekit.backend.progress.service.ProgressException;
import com.lifekit.backend.progress.service.ProgressRequestService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class TaskProgressController {

    private final ProgressRequestService requests;

    @PostMapping("/api/v1/guest/request/records")
    public ResponseEntity<WorkResponse> write(@RequestBody ProgressRequest input, HttpServletRequest request) {
        // #40의 공통 헤더 처리와 통합하기 전에도 키 누락과 중복을 허용하지 않는다.
        var keys = request.getHeaders("Idempotency-Key");
        String key = keys.hasMoreElements() ? keys.nextElement() : null;
        if (key == null || keys.hasMoreElements()) {
            throw new ProgressException(ProgressException.Code.INVALID_INPUT);
        }
        var result = requests.write(key, input);
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(result);
    }
}
