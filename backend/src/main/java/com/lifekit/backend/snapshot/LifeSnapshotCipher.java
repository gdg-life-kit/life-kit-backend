package com.lifekit.backend.snapshot;

import com.lifekit.backend.handover.start.repository.StartSourceRepository.SourceField;
import com.lifekit.backend.handover.start.service.SnapshotCipher;
import com.lifekit.backend.life.service.LifeEncryptionService;
import com.lifekit.backend.user.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class LifeSnapshotCipher implements SnapshotCipher {

    private final UserRepository users;
    private final LifeEncryptionService encryption;

    @Override
    public Encrypted reencrypt(long taskId, SourceField field, String snapshotUid) {
        // LifeEntryService는 PK가 아닌 소유자와 항목의 공개 ID를 인증 문맥으로 사용한다.
        var owner = users.findById(field.ownerId()).orElseThrow();
        String source = owner.getPublicId() + ":" + field.publicId() + ":";
        var target = new SnapshotContext(taskId, snapshotUid);
        return new Encrypted(
                encryption.encrypt(encryption.decrypt(field.labelCiphertext(), source + "label"), target.label()),
                encryption.encrypt(encryption.decrypt(field.valueCiphertext(), source + "value"), target.value()));
    }
}
