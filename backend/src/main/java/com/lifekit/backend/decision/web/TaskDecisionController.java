package com.lifekit.backend.decision.web;

import com.lifekit.backend.decision.dto.DecisionRequest;
import com.lifekit.backend.decision.dto.DecisionResponse;
import com.lifekit.backend.decision.service.DecisionRequestService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class TaskDecisionController {

    private final DecisionRequestService requests;

    @PostMapping("/api/v1/guest/request/decision")
    public ResponseEntity<DecisionResponse> decide(@RequestBody DecisionRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(requests.decide(request));
    }
}
