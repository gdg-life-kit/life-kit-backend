package com.lifekit.backend.accesslog.web;

import org.springframework.jdbc.core.JdbcTemplate;

final class AccessHistoryFixture {
    private AccessHistoryFixture() {}

    static void seed(JdbcTemplate jdbc, long owner, long delegate) {
        jdbc.update("""
                INSERT INTO delegations(id, public_id, owner_id, delegate_id, delegate_name, status, created_at, updated_at)
                VALUES(1,'dg_history',?,?,'delegate','ACTIVE',NOW(),NOW())
                """, owner, delegate);
        jdbc.update("INSERT INTO contacts(id,user_id,name,phone_number) VALUES(1,?,'recipient','dummy')", owner);
        jdbc.update("""
                INSERT INTO task_templates(id,public_id,user_id,contact_id,category,title)
                VALUES(1,'tk_history',?,1,'HOME','화분 관리')
                """, owner);
        jdbc.update("""
                INSERT INTO handovers(id, public_id, owner_id, initiated_by, delegation_id, handover_type, situation)
                VALUES(1,'ho_history',?,?,1,'DELEGATE','EMERGENCY')
                """, owner, delegate);
        jdbc.update("""
                INSERT INTO handover_recipients(id,handover_id,contact_id,recipient_name,recipient_phone_number)
                VALUES(1,1,1,'지정 담당자','dummy')
                """);
        jdbc.update("""
                INSERT INTO handover_tasks(id,public_id,handover_recipient_id,task_template_id,title,status,share_until)
                VALUES(1,'req_history',1,1,'화분 관리','ACCEPTED','2026-12-26')
                """);
        jdbc.update("""
                INSERT INTO task_access_tokens(id,handover_task_id,token_hash,created_at,expires_at)
                VALUES(1,1,SHA2(UUID(),256),'2026-12-24','2026-12-26')
                """);
        // 같은 시각이면 나중에 기록된 요청이 먼저 나온다. 다른 종류의 이벤트는 노출하지 않는다.
        jdbc.update("""
                INSERT INTO access_logs(handover_task_id,access_token_id,action,success,accessed_at)
                VALUES(1,1,'READ_SHARED_INFO',TRUE,'2026-12-24 16:00:00'),
                      (1,1,'READ_SHARED_INFO',FALSE,'2026-12-24 16:00:00'),
                      (1,1,'OTHER',TRUE,'2026-12-25 16:00:00')
                """);
    }
}
