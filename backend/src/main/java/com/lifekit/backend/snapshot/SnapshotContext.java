package com.lifekit.backend.snapshot;

import java.util.UUID;

// 원본이 삭제돼도 유지되는 값만 사용한다. 업무 간 사본 이동과 label/value 교체를 구분한다.
public record SnapshotContext(long taskId, String uid) {
    public SnapshotContext {
        if (taskId <= 0 || !UUID.fromString(uid).toString().equals(uid)) {
            throw new IllegalArgumentException("Invalid snapshot identity");
        }
    }

    public String label() {
        return "handover:" + taskId + ":" + uid + ":label";
    }

    public String value() {
        return "handover:" + taskId + ":" + uid + ":value";
    }
}
