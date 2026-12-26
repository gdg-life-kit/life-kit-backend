package com.lifekit.backend.work.web;

import com.lifekit.backend.work.dto.WorkResponse;
import com.lifekit.backend.work.service.TaskWorkService;
import com.lifekit.backend.work.service.WorkTokenResolver;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class TaskWorkController {

    private final ObjectProvider<WorkTokenResolver> tokens;
    private final TaskWorkService work;

    @GetMapping("/api/v1/guest/request/work")
    public ResponseEntity<WorkResponse> read() {
        // 회원 인증이나 외부 ID로 대체하지 않는다. 열람 기록 커밋 후에만 응답을 구성한다.
        long tokenId = tokens.getObject().resolveTokenId();
        var result = work.read(tokenId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
    }
}
