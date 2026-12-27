# Life Kit 데이터 모델 · Flyway V18

[시스템 구성](../architecture.md) · [마이그레이션 순서](../../backend/db/README.md) · [전체 컬럼과 제약 조건](schema-v18.sql)

MySQL 8.4에 [V1~V18](../../backend/src/main/resources/db/migration)을 적용한 결과입니다. Flyway 이력 테이블을 제외하면 업무 테이블 25개, 컬럼 209개, 외래 키 37개가 있습니다.

각 선의 왼쪽은 참조 대상, 오른쪽은 외래 키를 가진 테이블입니다. 선에는 오른쪽 컬럼을 표시했습니다. 원은 생략 가능, 막대는 하나, 갈래는 여러 개를 뜻합니다. 다른 그림에 다시 나오는 테이블은 같은 테이블입니다.

## 1. 회원과 인증

```mermaid
erDiagram
    phone_verifications {
        bigint id PK
    }
    users ||..o{ user_consents : "user_id"
    revoked_member_sessions {
        varchar token_id PK
    }
    users ||..o| kakao_accounts : "user_id"
    kakao_auth_flows {
        bigint id PK
    }
    kakao_signup_tokens {
        bigint id PK
    }
```

- 한 회원에 연결할 수 있는 카카오 계정은 최대 하나입니다. 카카오 사용자 ID에도 고유 제약이 있습니다.
- 별도로 표시한 네 테이블에는 외래 키가 없습니다. 인증 요청과 증표, 회수된 세션은 회원 관계와 별도로 관리합니다.
- V10의 `bound_user_id`와 `bound_delegation_id`는 대리인 인증에 쓰입니다. V18은 `phone_verifications`에 선택 컬럼 `account_user_id`와 조회 인덱스를 추가합니다. 인증 대상 계정과의 일치 여부는 애플리케이션에서 확인합니다.

## 2. 대리인 권한과 공유 대상

```mermaid
erDiagram
    users ||..o{ life_entries : "owner_id"
    users ||..o{ delegations : "delegate_id"
    users ||..o{ delegations : "owner_id"
    users ||..o{ contacts : "user_id"
    contacts ||..o{ task_templates : "contact_id"
    users ||..o{ task_templates : "user_id"
    task_templates ||..o| task_share_settings : "task_template_id"
    life_entries ||..o{ task_share_fields : "life_entry_id"
    task_share_settings ||..o{ task_share_fields : "share_setting_id"
    delegations ||..o{ delegation_permissions : "delegation_id"
    task_templates ||..o{ delegation_permissions : "task_template_id"
```

본인은 담당자 연락처와 업무를 등록하고 공개할 생활 정보 항목을 고릅니다. 대리인이 인계를 시작할 수 있는 업무는 `delegation_permissions`로 따로 관리합니다. 연결 상태가 `PENDING`, `PENDING_VERIFICATION`, `ACTIVE` 중 하나이면 생성 컬럼 `active_owner_id`에 본인 ID가 들어갑니다. 고유 제약으로 본인별 연결이 중복되는 것을 막습니다.

## 3. 인계 시작부터 완료까지

```mermaid
erDiagram
    users ||..o{ handovers : "owner_id"
    users ||..o{ handovers : "initiated_by"
    delegations o|..o{ handovers : "delegation_id"
    users o|..o{ handovers : "ended_by"
    handovers ||..o{ handover_recipients : "handover_id"
    contacts ||..o{ handover_recipients : "contact_id"
    handover_recipients ||..o{ handover_tasks : "handover_recipient_id"
    task_templates ||..o{ handover_tasks : "task_template_id"
    handover_tasks ||..o{ handover_task_fields : "handover_task_id"
    life_entries o|..o{ handover_task_fields : "life_entry_id"
    handover_tasks ||..o{ task_progress_logs : "handover_task_id"
```

본인과 시작자는 서로 다를 수 있습니다. 본인별로 진행 중인 인계는 최대 한 건입니다. 한 담당자에게 업무 두 건을 맡기면 각각 별도 `handover_tasks` 행으로 처리합니다. 공유 정보는 인계 시점에 복사합니다. 원본 생활 정보 삭제 시 사본의 `life_entry_id`는 NULL로 바뀝니다.

## 4. 업무별 문자와 열람 기록

```mermaid
erDiagram
    handover_tasks ||..o{ task_access_tokens : "handover_task_id"
    task_access_tokens o|..o{ sms_messages : "access_token_id, handover_task_id"
    handover_tasks ||..o{ sms_messages : "handover_task_id"
    task_access_tokens o|..o{ access_logs : "access_token_id, handover_task_id"
    handover_tasks ||..o{ access_logs : "handover_task_id"
    users o|..o{ access_logs : "actor_user_id"
```

`sms_messages`와 `access_logs`는 토큰을 참조할 때 업무 ID까지 함께 검사합니다. 복합 외래 키가 다른 업무의 토큰 연결을 막습니다. 공유 정보 열람 기록(`READ_SHARED_INFO`)에는 토큰 ID가 필요하며 회원 ID는 비워 둡니다.

## 5. 중복 요청과 알림

```mermaid
erDiagram
    handovers o|..o{ idempotency_keys : "result_handover_id"
    task_progress_logs o|..o{ idempotency_keys : "result_progress_log_id"
    users ||..o| notification_settings : "user_id"
    users ||..o{ notifications : "user_id"
    handovers o|..o{ notifications : "handover_id"
    delegations o|..o{ notifications : "delegation_id"
    task_templates o|..o{ notifications : "task_template_id"
```

- 요청 주체 유형·ID, 경로, 멱등성 키 조합을 고유하게 유지합니다. 인계 결과와 진행 기록을 선택적으로 참조합니다.
- 회원별 알림 설정은 최대 한 행입니다. 같은 회원·알림 유형·이벤트 키 조합으로 알림이 두 번 저장되지 않습니다.

## 검증 방법

빈 테스트 DB에 앱의 Flyway 마이그레이션을 실행한 뒤 아래 쿼리로 적용 순서와 제약 수를 확인합니다. V1부터 V18까지 각 버전의 성공 값은 1이어야 합니다.

```sql
SELECT version, script, success
FROM flyway_schema_history ORDER BY installed_rank;

SELECT constraint_type, COUNT(*) AS total
FROM information_schema.table_constraints
WHERE table_schema = DATABASE() AND table_name <> 'flyway_schema_history'
GROUP BY constraint_type;
```

기본 키 25개, 외래 키 37개, UNIQUE 30개, CHECK 20개입니다. [참조용 SQL](schema-v18.sql)은 테이블 생성 순서대로 `SHOW CREATE TABLE` 결과에서 자동 증가 현재값을 제외해 작성했습니다. 데이터를 포함하지 않습니다. 재현하려면 **별도의 빈 스키마**에서만 실행하세요. 앱 DB 초기화와 변경은 Flyway가 담당합니다.

[ERD v1.1 검토안](ERD-v1.1.md)은 설계 논의 기록입니다.
