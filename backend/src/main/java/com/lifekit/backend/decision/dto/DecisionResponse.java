package com.lifekit.backend.decision.dto;

// 진행 중·완료 상태에서 수락을 재요청해도 LINK-02는 최초 결정만 반환한다.
public record DecisionResponse(String requestId, Status status) {
    public enum Status { ACCEPTED, REJECTED }
}
