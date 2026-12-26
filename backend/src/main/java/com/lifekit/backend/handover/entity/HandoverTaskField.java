package com.lifekit.backend.handover.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.util.Objects;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "handover_task_fields")
public class HandoverTaskField {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "handover_task_id", nullable = false)
    private HandoverTask handoverTask;

    @Column(name = "life_entry_id")
    private Long lifeEntryId;

    @Column(name = "snapshot_uid", nullable = false, unique = true, length = 36, columnDefinition = "CHAR(36)")
    private String snapshotUid;

    @Column(name = "label_ciphertext", nullable = false, length = 512)
    private String labelCiphertext;

    @Column(name = "value_ciphertext", nullable = false, columnDefinition = "TEXT")
    private String valueCiphertext;

    // 원본이 삭제되어 lifeEntryId가 NULL이 되어도 복호화 문맥은 유지되어야 한다.
    public HandoverTaskField(HandoverTask task, long lifeEntryId, UUID snapshotUid,
                             String labelCiphertext, String valueCiphertext) {
        this.handoverTask = Objects.requireNonNull(task);
        this.lifeEntryId = lifeEntryId;
        this.snapshotUid = snapshotUid.toString();
        this.labelCiphertext = Objects.requireNonNull(labelCiphertext);
        this.valueCiphertext = Objects.requireNonNull(valueCiphertext);
    }
}
