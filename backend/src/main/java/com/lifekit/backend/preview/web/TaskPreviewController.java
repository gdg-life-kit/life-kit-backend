package com.lifekit.backend.preview.web;

import com.lifekit.backend.preview.dto.PreviewResponse;
import com.lifekit.backend.preview.service.PreviewRequestService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class TaskPreviewController {

    private final PreviewRequestService requests;

    @GetMapping("/api/v1/guest/request")
    public ResponseEntity<PreviewResponse> preview() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(requests.preview());
    }
}
