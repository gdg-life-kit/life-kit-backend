package com.lifekit.backend.global.health;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class HealthController {

    // 앱의 HTTP 응답 여부만 공개한다. DB 상태는 Compose가 별도로 검사한다.
    @GetMapping("/health")
    public ResponseEntity<HealthResponse> health() {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(new HealthResponse("UP"));
    }

    public record HealthResponse(String status) {}
}
