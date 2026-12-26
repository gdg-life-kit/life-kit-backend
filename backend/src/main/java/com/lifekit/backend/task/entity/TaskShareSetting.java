package com.lifekit.backend.task.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "task_share_settings")
public class TaskShareSetting {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "task_template_id", nullable = false, unique = true)
    private TaskTemplate taskTemplate;

    @Column(name = "share_until")
    private LocalDateTime shareUntil;

    @Column(name = "expiry_notified_at")
    private LocalDateTime expiryNotifiedAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    public TaskShareSetting(
            TaskTemplate taskTemplate, LocalDateTime shareUntil) {

        this.taskTemplate = taskTemplate;
        this.shareUntil = shareUntil;
        this.updatedAt = now();
    }

    public void updateShareUntil(LocalDateTime shareUntil) {
        if (!Objects.equals(this.shareUntil, shareUntil)) {
            this.shareUntil = shareUntil;
            this.expiryNotifiedAt = null;
        }
        this.updatedAt = now();
    }

    public void clearShareUntil() {
        this.shareUntil = null;
        this.expiryNotifiedAt = null;
        this.updatedAt = now();
    }

    private static LocalDateTime now() {
        return LocalDateTime.now(ZoneOffset.UTC)
                .truncatedTo(ChronoUnit.MICROS);
    }
}
