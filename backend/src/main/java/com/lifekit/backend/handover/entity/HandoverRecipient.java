package com.lifekit.backend.handover.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "handover_recipients")
public class HandoverRecipient {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "handover_id", nullable = false)
    private Handover handover;

    @Column(name = "contact_id", nullable = false)
    private Long contactId;

    @Column(name = "recipient_name", nullable = false, length = 50)
    private String recipientName;

    @Column(name = "recipient_phone_number", nullable = false, length = 20)
    private String recipientPhoneNumber;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Getter(AccessLevel.NONE)
    @OneToMany(mappedBy = "recipient")
    private List<HandoverTask> tasks = new ArrayList<>();

    HandoverRecipient(Handover handover, long contactId, String name, String phone, LocalDateTime now) {
        this.handover = handover;
        this.contactId = contactId;
        this.recipientName = Objects.requireNonNull(name);
        this.recipientPhoneNumber = Objects.requireNonNull(phone);
        this.createdAt = Objects.requireNonNull(now);
    }

    // shareEndDate 당일까지 열람할 수 있으므로 다음 날 한국 자정을 UTC로 저장한다.
    public HandoverTask assignThrough(long templateId, String title, String description,
                                      LocalDate shareEndDate, LocalDateTime nowUtc) {
        LocalDateTime expiresAt = shareEndDate.plusDays(1).atStartOfDay(ZoneId.of("Asia/Seoul"))
                .withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
        return assign(templateId, title, description, expiresAt, nowUtc);
    }

    public HandoverTask assign(long templateId, String title, String description,
                               LocalDateTime shareUntil, LocalDateTime now) {
        handover.requireAssignable(templateId);
        HandoverTask task = new HandoverTask(this, templateId, title, description, shareUntil, now);
        tasks.add(task);
        return task;
    }

    void revokeAccess(LocalDateTime now) {
        tasks.forEach(task -> task.revokeAccess(now));
    }

    Stream<Long> taskTemplateIds() {
        return tasks.stream().map(HandoverTask::getTaskTemplateId);
    }
}
