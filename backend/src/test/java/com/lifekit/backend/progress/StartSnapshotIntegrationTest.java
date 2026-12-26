package com.lifekit.backend.progress;

import com.lifekit.backend.handover.start.repository.StartSourceRepository.SourceField;
import com.lifekit.backend.handover.start.service.SnapshotCipher;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(properties = "spring.datasource.url=jdbc:tc:mysql:8.4:///progress_start")
class StartSnapshotIntegrationTest extends ProgressWorkIntegrationTest {
    @Autowired SnapshotCipher cipher;

    @Override
    EncryptedField encryptSnapshot(long id, String uid) {
        var source = new SourceField(id, 7, 11, "le_A",
                encryption.encrypt("field-" + id, "u_owner:le_A:label"),
                encryption.encrypt("value-field-" + id, "u_owner:le_A:value"));
        var snapshot = cipher.reencrypt(id, source, uid);
        return new EncryptedField(snapshot.label(), snapshot.value());
    }
}
