package com.lifekit.backend.handover.entity;

import static org.junit.jupiter.api.Assertions.*;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Set;
import org.junit.jupiter.api.Test;

class HandoverTaskTest {

    private final LocalDateTime now = LocalDateTime.of(2026, 12, 18, 1, 0);
    private final LocalDateTime until = now.plusDays(1);
    private final Handover handover = new Handover(1, 2, 3L, "DELEGATE", "EMERGENCY", now);
    private final HandoverRecipient recipient = handover.addRecipient(4, "테스트 담당자", "dummy", now);
    private final HandoverTask task = recipient.assign(5, "업무", null, until, now);

    @Test
    void assignmentIsUniqueAcrossRecipientsButScopedToOneHandover() {
        var other = handover.addRecipient(8, "다른 담당자", "dummy-other", now);
        assertThrows(IllegalArgumentException.class, () -> other.assign(5, "중복", null, until, now));
        recipient.assign(6, "다른 업무", null, until, now);
        assertEquals(Set.of(5L, 6L), handover.end(1, null, now));

        var next = new Handover(1, 2, 3L, "DELEGATE", "EMERGENCY", now);
        next.addRecipient(8, "다른 담당자", "dummy-other", now).assign(5, "재배정", null, until, now);
    }

    @Test
    void endingAtDeadlinePreservesExpiryRegardlessOfSchedulerOrder() {
        var second = recipient.assign(6, "두 번째 업무", null, until, now);
        task.expire(until);
        handover.end(1, null, until);
        second.expire(until.plusSeconds(1));
        for (var expired : Set.of(task, second)) {
            assertEquals(HandoverTaskStatus.EXPIRED, expired.getStatus());
            assertEquals(until, expired.getAccessRevokedAt());
        }
    }

    @Test
    void pendingAndRejectedTasksDoNotExposeSharedInfo() {
        assertFalse(task.canReadSharedInfo(now));
        assertThrows(IllegalStateException.class, () -> task.record(ProgressRecordType.NOTE, "메모", now));
        assertTrue(task.reject("거절", now));
        assertFalse(task.reject("재시도", now.plusMinutes(1)));
        assertEquals(now, task.getRejectedAt());
        assertEquals("거절", task.getRejectionReason());
        assertThrows(IllegalStateException.class, () -> task.accept(now));
        assertFalse(task.canReadSharedInfo(now));
        handover.end(1, null, now);
        assertEquals(HandoverTaskStatus.REJECTED, task.getStatus());
    }

    @Test
    void completedTaskRemainsReadOnlyUntilEnd() {
        assertTrue(task.accept(now));
        assertTrue(task.canReadSharedInfo(now));
        assertThrows(IllegalStateException.class, () -> task.reject(null, now));
        TaskProgressLog log = task.record(ProgressRecordType.NOTE, "진행", now);
        assertEquals(HandoverTaskStatus.ACCEPTED, log.getPreviousStatus());
        assertEquals(HandoverTaskStatus.IN_PROGRESS, log.getChangedStatus());
        assertFalse(task.accept(now));
        assertEquals(HandoverTaskStatus.IN_PROGRESS, task.getStatus());
        task.record(ProgressRecordType.COMPLETE, null, now);
        assertTrue(task.canReadSharedInfo(now));
        assertThrows(IllegalStateException.class, () -> task.record(ProgressRecordType.NOTE, "메모", now));
        handover.end(2, 3L, now);
        assertFalse(task.canReadSharedInfo(now));
        assertEquals(HandoverTaskStatus.COMPLETED, task.getStatus());
        assertEquals(now, task.getAccessRevokedAt());
    }

    @Test
    void invalidNoteDoesNotChangeStatus() {
        task.accept(now);
        for (String note : new String[]{null, "  ", "가".repeat(501)}) {
            assertThrows(IllegalArgumentException.class, () -> task.record(ProgressRecordType.NOTE, note, now));
        }
        assertEquals(HandoverTaskStatus.ACCEPTED, task.getStatus());
        task.record(ProgressRecordType.NOTE, "가".repeat(500), now);
    }

    @Test
    void deadlineAppliesEvenBeforeExpiryJobRuns() {
        assertThrows(IllegalArgumentException.class, () -> recipient.assign(6, "업무", null, now, now));
        task.accept(now);
        assertTrue(task.canReadSharedInfo(until.minusNanos(1000)));
        assertFalse(task.canReadSharedInfo(until));
        assertThrows(IllegalStateException.class, () -> task.accept(until));
        assertThrows(IllegalStateException.class, () -> task.record(ProgressRecordType.COMPLETE, null, until));
        task.expire(until);
        handover.end(1, null, until.plusHours(1));
        assertEquals(HandoverTaskStatus.EXPIRED, task.getStatus());
        assertEquals(until, task.getAccessRevokedAt());
    }

    @Test
    void endRevokesAllOutstandingTasksAndRejectsFurtherChanges() {
        HandoverTask other = handover.addRecipient(7, "테스트", "dummy", now)
                .assign(8, "다른 업무", null, until, now);
        task.accept(now);
        assertThrows(IllegalArgumentException.class, () -> handover.end(99, 3L, now));
        assertTrue(task.canReadSharedInfo(now));
        assertEquals(Set.of(5L, 8L), handover.end(1, null, now));
        assertEquals(HandoverTaskStatus.REVOKED, task.getStatus());
        assertEquals(HandoverTaskStatus.REVOKED, other.getStatus());
        assertThrows(IllegalStateException.class, () -> task.record(ProgressRecordType.COMPLETE, null, now));
        assertThrows(IllegalStateException.class, () -> other.accept(now));
        assertThrows(IllegalStateException.class, () -> recipient.assign(9, "업무", null, until, now));
        assertThrows(IllegalStateException.class, () -> handover.end(1, null, now));
    }

    @Test
    void delegateMustHaveTheSameActiveConnection() {
        assertTrue(handover.canView(1, null));
        assertTrue(handover.canView(2, 3L));
        assertFalse(handover.canView(2, null));
        assertFalse(handover.canView(2, 4L));
        assertFalse(handover.canView(99, 3L));
        assertThrows(IllegalArgumentException.class, () -> handover.end(2, null, now));
        assertThrows(IllegalArgumentException.class, () -> handover.end(2, 4L, now));
        handover.end(2, 3L, now);
        assertFalse(handover.canView(2, 3L));
        assertTrue(handover.canView(1, null));
    }

    @Test
    void shareEndDateIncludesTheWholeLastDayInKorea() {
        var lastDay = LocalDate.of(2027, 1, 31);
        var midnightUtc = LocalDateTime.of(2027, 1, 31, 15, 0);
        var assigned = recipient.assignThrough(6, "업무", null, lastDay, now);
        assigned.accept(now);
        assertEquals(midnightUtc, assigned.getShareUntil());
        assertTrue(assigned.canReadSharedInfo(midnightUtc.minusNanos(1000)));
        assertFalse(assigned.canReadSharedInfo(midnightUtc));
        assertThrows(IllegalArgumentException.class,
                () -> recipient.assignThrough(7, "업무", null, lastDay, midnightUtc));
    }
}
