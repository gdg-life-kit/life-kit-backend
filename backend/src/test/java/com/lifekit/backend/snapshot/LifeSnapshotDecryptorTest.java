package com.lifekit.backend.snapshot;

import static org.assertj.core.api.Assertions.*;

import com.lifekit.backend.life.service.LifeEncryptionService;
import com.lifekit.backend.work.dto.WorkResponse.SharedField;
import com.lifekit.backend.work.repository.TaskWorkRepository.Snapshot;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class LifeSnapshotDecryptorTest {
    private final LifeEncryptionService encryption = service();
    private final LifeSnapshotDecryptor reader = new LifeSnapshotDecryptor(encryption);
    private final String uid = UUID.randomUUID().toString();
    private final String label = encryption.encrypt("항목", "handover:5:" + uid + ":label");
    private final String value = encryption.encrypt("내용", "handover:5:" + uid + ":value");

    private static LifeEncryptionService service() {
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        return new LifeEncryptionService(Base64.getEncoder().encodeToString(key));
    }

    @Test
    void readsOnlyTheBoundTaskSnapshotAndField() {
        var snapshot = new Snapshot(5, uid, label, value);
        assertThat(reader.decrypt(snapshot)).isEqualTo(new SharedField("항목", "내용"));
        assertThatIllegalStateException().isThrownBy(() -> reader.decrypt(new Snapshot(6, uid, label, value)));
        assertThatIllegalStateException().isThrownBy(() ->
                reader.decrypt(new Snapshot(5, UUID.randomUUID().toString(), label, value)));
        assertThatIllegalStateException().isThrownBy(() -> reader.decrypt(new Snapshot(5, uid, value, label)));
        assertThatIllegalStateException().isThrownBy(() -> new LifeSnapshotDecryptor(service()).decrypt(snapshot));
    }

    @Test
    void rejectsMissingAndMalformedEncryptedData() {
        assertThatIllegalStateException().isThrownBy(() -> reader.decrypt(new Snapshot(5, uid, label, "")));
        assertThatIllegalStateException().isThrownBy(() -> reader.decrypt(new Snapshot(5, uid, label, "v1:!")));
    }
}
