package com.lifekit.backend.snapshot;

import com.lifekit.backend.life.service.LifeEncryptionService;
import com.lifekit.backend.work.dto.WorkResponse.SharedField;
import com.lifekit.backend.work.repository.TaskWorkRepository.Snapshot;
import com.lifekit.backend.work.service.SnapshotDecryptor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class LifeSnapshotDecryptor implements SnapshotDecryptor {

    private final LifeEncryptionService encryption;

    @Override
    public SharedField decrypt(Snapshot snapshot) {
        var context = new SnapshotContext(snapshot.taskId(), snapshot.uid());
        return new SharedField(
                encryption.decrypt(snapshot.labelCiphertext(), context.label()),
                encryption.decrypt(snapshot.valueCiphertext(), context.value()));
    }
}
