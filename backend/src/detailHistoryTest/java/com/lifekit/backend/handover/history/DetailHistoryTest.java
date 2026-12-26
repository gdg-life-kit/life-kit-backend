package com.lifekit.backend.handover.history;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class DetailHistoryTest extends HistoryScenario {

    @ParameterizedTest
    @CsvSource({"3,true", "4,false"})
    void onlyOwnerKeepsTaskAndRecordDetails(long id, boolean byOwner) throws Exception {
        prepare(id);
        db.update("INSERT INTO contacts(id, user_id, name, phone_number) VALUES (?, ?, 'recipient', 'dummy')", id, id);
        db.update("""
                INSERT INTO handover_recipients(id, handover_id, contact_id, recipient_name, recipient_phone_number)
                VALUES (?, ?, ?, 'recipient', 'dummy')
                """, id, id, id);
        task(id, id, true);
        task(id, id + 100, false);
        String path = "/api/v1/handovers/ho_" + id;
        for (String member : new String[]{owner, delegate}) {
            query(path, member).andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("ACTIVE"))
                    .andExpect(jsonPath("$.requests.length()").value(2))
                    .andExpect(jsonPath("$.requests[1].status").value("PENDING"))
                    .andExpect(jsonPath("$.requests[1].deliveryStatus").value("QUEUED"));
        }

        revoke(byOwner);
        assertHistory(path, id);
        reconnect();
        assertHistory(path, id);
    }

    private void assertHistory(String path, long id) throws Exception {
        query(path, owner).andExpect(status().isOk())
                .andExpect(jsonPath("$.handoverId").value("ho_" + id))
                .andExpect(jsonPath("$.status").value("ENDED"))
                .andExpect(jsonPath("$.requests.length()").value(2))
                .andExpect(jsonPath("$.requests[0].requestId").value("rq_" + id))
                .andExpect(jsonPath("$.requests[0].status").value("COMPLETED"))
                .andExpect(jsonPath("$.requests[0].deliveryStatus").value("SENT"))
                .andExpect(jsonPath("$.requests[0].records.length()").value(1))
                .andExpect(jsonPath("$.requests[0].records[0].type").value("COMPLETE"))
                .andExpect(jsonPath("$.requests[0].records[0].note").value("done"))
                .andExpect(jsonPath("$.requests[1].requestId").value("rq_" + (id + 100)))
                .andExpect(jsonPath("$.requests[1].status").value("REVOKED"))
                .andExpect(jsonPath("$.requests[1].deliveryStatus").value("FAILED"));
        query(path, delegate).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"))
                .andExpect(jsonPath("$.ownerName").doesNotExist())
                .andExpect(jsonPath("$.handoverId").doesNotExist())
                .andExpect(jsonPath("$.requests").doesNotExist());
    }

    // 완료된 업무와 발송 대기 중인 업무를 함께 두고 자동 종료의 영향을 구분한다.
    private void task(long id, long taskId, boolean done) {
        db.update("""
                INSERT INTO task_templates(id, public_id, user_id, contact_id, category, title)
                VALUES (?, ?, ?, ?, 'HOME', '업무')
                """, taskId, "tk_" + taskId, id, id);
        db.update("""
                INSERT INTO handover_tasks(id, public_id, handover_recipient_id, task_template_id, title, status,
                                           share_until, accepted_at, completed_at)
                VALUES (?, ?, ?, ?, '업무', ?, UTC_TIMESTAMP() + INTERVAL 1 DAY,
                        IF(?, UTC_TIMESTAMP(), NULL), IF(?, UTC_TIMESTAMP(), NULL))
                """, taskId, "rq_" + taskId, id, taskId, done ? "COMPLETED" : "PENDING", done, done);
        db.update("""
                INSERT INTO sms_messages(handover_task_id, message_type, recipient_phone_number, status, sent_at, next_retry_at)
                VALUES (?, 'TASK_REQUEST', 'dummy', ?, IF(?, UTC_TIMESTAMP(), NULL), IF(?, NULL, UTC_TIMESTAMP()))
                """, taskId, done ? "SENT" : "QUEUED", done, done);
        if (done) {
            db.update("""
                    INSERT INTO task_progress_logs(handover_task_id, record_type, content, previous_status, changed_status)
                    VALUES (?, 'COMPLETE', 'done', 'ACCEPTED', 'COMPLETED')
                    """, taskId);
        }
    }
}
