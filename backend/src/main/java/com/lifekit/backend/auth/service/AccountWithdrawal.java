package com.lifekit.backend.auth.service;

import com.lifekit.backend.user.entity.User;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
class AccountWithdrawal {
    private final JdbcTemplate jdbc;

    // 회원 행 잠금을 획득한 재인증 트랜잭션에서만 실행한다.
    @Transactional(propagation = Propagation.MANDATORY)
    public void remove(User user) {
        long id = user.getId();
        // main 단독 DB에는 회원 테이블만 있다. 관련 스키마가 일부만 배포됐다면
        // 중간 데이터를 남기지 않도록 전체 탈퇴 트랜잭션을 실패시킨다.
        var tables = jdbc.queryForList("""
                SELECT table_name FROM information_schema.tables WHERE table_schema=DATABASE()
                AND table_name IN ('handovers','delegations','life_entries','task_templates',
                                   'notifications','notification_settings','kakao_accounts',
                                   'delegation_permissions','handover_tasks','handover_recipients',
                                   'task_access_tokens','sms_messages','contacts','task_share_settings','task_share_fields')
                """, String.class);
        if (!tables.isEmpty()) {
            if (tables.size() != 15) {
                throw new AuthException(503, "WITHDRAWAL_UNAVAILABLE", "연관 서비스 준비 후 다시 시도해 주세요.");
            }
            removeRelatedData(id);
        }
        jdbc.update("DELETE FROM phone_verifications WHERE account_user_id=? OR phone_number=?", id, user.getPhoneNumber());
        jdbc.update("""
                UPDATE users SET status='WITHDRAWN', name='탈퇴 회원', phone_number=CONCAT('x',id),
                    phone_verified_at=NULL, password_hash=NULL, updated_at=UTC_TIMESTAMP(6) WHERE id=?
                """, id);
    }

    private void removeRelatedData(long id) {
        if (!jdbc.queryForList("""
                SELECT id FROM handovers WHERE (owner_id=? OR initiated_by=?) AND status='ACTIVE' FOR UPDATE
                """, Long.class, id, id).isEmpty()) {
            throw new AuthException(409, "HANDOVER_ACTIVE", "진행 중인 비상 인계를 종료한 후 탈퇴해 주세요.");
        }

        jdbc.update("""
                UPDATE delegation_permissions p JOIN delegations d ON d.id=p.delegation_id
                SET p.revoked_at=UTC_TIMESTAMP(6)
                WHERE (d.owner_id=? OR d.delegate_id=?) AND p.revoked_at IS NULL
                """, id, id);
        jdbc.update("""
                UPDATE delegations SET status='REVOKED', settings_version=settings_version+1, updated_at=UTC_TIMESTAMP(6)
                WHERE (owner_id=? OR delegate_id=?) AND status IN ('PENDING','PENDING_VERIFICATION','ACTIVE')
                """, id, id);
        jdbc.update("UPDATE delegations SET delegate_name='탈퇴 회원', relationship=NULL WHERE delegate_id=?", id);

        // 다른 회원의 인계는 건드리지 않고 본인 인계의 잔여 접근권과 대기 발송만 회수한다.
        jdbc.update("""
                UPDATE task_access_tokens a JOIN handover_tasks t ON t.id=a.handover_task_id
                JOIN handover_recipients r ON r.id=t.handover_recipient_id JOIN handovers h ON h.id=r.handover_id
                SET a.revoked_at=UTC_TIMESTAMP(6) WHERE h.owner_id=? AND a.revoked_at IS NULL
                """, id);
        jdbc.update("""
                UPDATE sms_messages s JOIN handover_tasks t ON t.id=s.handover_task_id
                JOIN handover_recipients r ON r.id=t.handover_recipient_id JOIN handovers h ON h.id=r.handover_id
                SET s.status='FAILED', s.failure_code=NULL, s.stop_reason='HANDOVER_ENDED',
                    s.next_retry_at=NULL, s.next_confirmation_at=NULL, s.version=s.version+1
                WHERE h.owner_id=? AND s.status='QUEUED'
                """, id);

        // 인계 당시 사본과 열람 이력은 보존하고, 생활 정보 원본과 재사용 가능한 설정을 제거한다.
        jdbc.update("""
                DELETE f FROM task_share_fields f JOIN task_share_settings s ON s.id=f.share_setting_id
                JOIN task_templates t ON t.id=s.task_template_id WHERE t.user_id=?
                """, id);
        jdbc.update("""
                DELETE s FROM task_share_settings s JOIN task_templates t ON t.id=s.task_template_id WHERE t.user_id=?
                """, id);
        jdbc.update("DELETE FROM life_entries WHERE owner_id=?", id);
        jdbc.update("""
                UPDATE task_templates SET deleted_at=COALESCE(deleted_at,UTC_TIMESTAMP(6)),
                    title='삭제된 업무', description=NULL WHERE user_id=?
                """, id);
        jdbc.update("UPDATE contacts SET name='삭제된 연락처', phone_number='x', relationship=NULL WHERE user_id=?", id);
        jdbc.update("DELETE FROM notifications WHERE user_id=?", id);
        jdbc.update("DELETE FROM notification_settings WHERE user_id=?", id);
        jdbc.update("DELETE FROM kakao_accounts WHERE user_id=?", id);
        jdbc.update("DELETE FROM phone_verifications WHERE bound_user_id=?", id);
    }
}
