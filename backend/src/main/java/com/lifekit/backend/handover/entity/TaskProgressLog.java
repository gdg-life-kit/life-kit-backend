package com.lifekit.backend.handover.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "task_progress_logs")
public class TaskProgressLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "handover_task_id", nullable = false)
    private HandoverTask handoverTask;

    @Enumerated(EnumType.STRING)
    @Column(name = "record_type", nullable = false, length = 16)
    private ProgressRecordType recordType;

    @Column(name = "content", columnDefinition = "TEXT")
    private String content;

    @Enumerated(EnumType.STRING)
    @Column(name = "previous_status", nullable = false, length = 20)
    private HandoverTaskStatus previousStatus;

    @Enumerated(EnumType.STRING)
    @Column(name = "changed_status", nullable = false, length = 20)
    private HandoverTaskStatus changedStatus;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    TaskProgressLog(HandoverTask task, ProgressRecordType type, String note,
                    HandoverTaskStatus previous, HandoverTaskStatus changed, LocalDateTime now) {
        if (type == ProgressRecordType.NOTE && note == null) {
            throw new IllegalArgumentException("진행 메모가 필요합니다.");
        }
        if (note != null && (note.isBlank() || note.codePointCount(0, note.length()) > 500)) {
            throw new IllegalArgumentException("메모는 공백이 아닌 1~500자여야 합니다.");
        }
        this.handoverTask = task;
        this.recordType = type;
        this.content = note;
        this.previousStatus = previous;
        this.changedStatus = changed;
        this.createdAt = now;
    }
}
