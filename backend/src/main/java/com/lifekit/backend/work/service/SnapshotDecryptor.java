package com.lifekit.backend.work.service;

import com.lifekit.backend.work.dto.WorkResponse.SharedField;
import com.lifekit.backend.work.repository.TaskWorkRepository.Snapshot;

@FunctionalInterface
public interface SnapshotDecryptor {
    // #16 연동 시 사본 UID와 필드 종류를 검증하고, 실패한 항목을 건너뛰지 않는다.
    SharedField decrypt(Snapshot snapshot);
}
