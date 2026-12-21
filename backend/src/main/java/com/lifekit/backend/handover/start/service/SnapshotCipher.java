package com.lifekit.backend.handover.start.service;

import com.lifekit.backend.handover.start.repository.StartSourceRepository.SourceField;

@FunctionalInterface
public interface SnapshotCipher {

    record Encrypted(String label, String value) {
        public Encrypted {
            if (label == null || label.isBlank() || value == null || value.isBlank()) {
                throw new IllegalArgumentException("Missing encrypted field");
            }
        }

        @Override
        public String toString() {
            return "Encrypted[redacted]";
        }
    }

    // #16의 원본 문맥을 검증하고 #54가 읽을 사본 UID와 필드 종류에 맞춰 재암호화한다.
    Encrypted reencrypt(long ownerId, SourceField field, String snapshotUid);
}
