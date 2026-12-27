# Life Kit 시스템 아키텍처

[README](../README.md) · [OpenAPI v0.4.0](../backend/src/main/resources/swagger/openapi.yaml) · [정식 스키마](../backend/src/main/resources/db/migration)

**인계 대상을 고르는 권한과 생활 정보를 읽는 권한을 분리합니다.** 대리인은 본인이 허용한 업무를 선택하고, 담당자는 링크로 받은 업무를 수락한 뒤 해당 업무의 공유 사본을 읽습니다. 서버는 클라이언트가 보낸 업무 ID를 기준으로 권한을 검사하고, 연락처와 공개 항목은 DB에서 결정합니다.

## 1. 배포 구조와 신뢰 경계

```mermaid
flowchart TB
    Client["웹 · 모바일 브라우저"] -->|화면 로드| Front["Vercel 프론트엔드"]
    Client -->|HTTPS API 요청| Caddy
    subgraph Host["AWS EC2 · 시드니"]
        subgraph Compose["Docker Compose"]
            Caddy["Caddy · 80 / 443"] -->|내부 8080| App["Spring Boot · API와 예약 작업"]
            App -->|내부 3306| DB[("MySQL 8.4")]
        end
        Timer["systemd 백업 타이머"] -->|덤프| DB
    end
    Timer -->|압축 백업 업로드| S3[("S3")]
    App -->|인가 코드 교환| Kakao["카카오 로그인"]
    App -.->|설정한 경우에만| Solapi["SOLAPI"]
```

- **웹 요청** — 브라우저가 API를 직접 호출합니다. Caddy가 TLS를 종료하고 HTTP를 HTTPS로 전환합니다. 앱과 DB 포트는 호스트에 공개하지 않습니다. 실제 요청 IP를 복원할 때는 지정한 Caddy의 전달 헤더만 신뢰합니다.
- **내부 구성** — 단일 Spring Boot 앱에 인증 필터, 기능별 컨트롤러·서비스, JPA·JDBC 저장소와 스케줄러를 둡니다. 발송 대기 상태를 MySQL에 저장하므로 별도의 메시지 브로커가 필요하지 않습니다.
- **백업** — EC2에서 일별 MySQL 덤프를 S3에 업로드합니다. 백업 타이머와 S3 권한은 호스트에서 관리합니다. 복원 검증은 별도 DB에서 진행하며, 암호화된 사본 복구에는 원래 데이터 키도 필요합니다.
- **시연** — 로컬 시연에서는 브라우저가 Cloudflare Tunnel의 HTTPS 주소를 통해 노트북 앱에 접근합니다. EC2와 로컬 DB는 서로 독립적입니다. 실제 문자 발송은 기본 비활성이며, 터널 주소와 API 요청을 보내는 서버의 발신 IP는 별개입니다.

[Compose 구성](../compose.dev.yaml) · [HTTPS 구성](../compose.https.yaml) · [Caddyfile](../deploy/dev/Caddyfile) · [배포 절차](../deploy/dev/README.md)

## 2. 업무 하나가 전달되는 과정

```mermaid
sequenceDiagram
    actor D as 대리인
    participant A as Spring Boot API
    participant DB as MySQL
    participant W as 앱 내부 발송 작업
    participant S as SOLAPI
    actor G as 담당자
    D->>A: 인계 시작 (회원 JWT, 요청 키, 업무 목록)
    A->>DB: 대리인 연결과 업무 권한 확인 및 잠금
    A->>DB: 인계, 암호화 사본, 업무별 발송 예약 저장
    DB-->>A: 트랜잭션 커밋
    A-->>D: 인계 식별자와 업무 상태
    opt 발송 기능 활성화
        W->>DB: 발송 대상 확인 및 업무 전용 토큰 해시 저장
        W->>S: 해당 업무의 링크 한 건 요청
        S-->>W: 접수 결과
        W->>DB: 발송 결과 또는 후속 확인 일정 기록
        S-->>G: 전달 성공 시 문자 수신
    end
    G->>A: 링크로 요청 요약 확인
    A-->>G: 수락 판단에 필요한 요약
    G->>A: 수락 후 공유 상세 요청
    A->>DB: 연결, 업무, 토큰, 기한 재검사 및 열람 기록
    A-->>G: 승인된 사본만 복호화하여 반환
    G->>A: 진행 기록 또는 완료 (요청 키)
    A->>DB: 진행 이력과 처리 상태 저장
```

**인계 생성과 외부 발송의 성공 시점은 다릅니다.** 인계 시작 API가 성공하면 발송 예약이 저장됩니다. 공급자가 요청을 접수해도 단말기 수신이나 담당자의 업무 수락을 보장하지 않습니다. 한 사람이 두 업무를 맡으면 두 개의 독립적인 발송 상태와 업무 상태가 생깁니다.

| 상황 | 서버의 처리 |
|---|---|
| 두 요청이 동시에 인계를 시작 | 연결과 업무를 잠그고 활성 인계의 본인 ID에 고유 제약을 적용합니다. 업무 잠금은 내부 ID 순서로 획득합니다. |
| 응답을 받지 못해 재시도 | 인계 시작·종료와 진행 기록은 동일한 요청에 같은 UUID 형식의 `Idempotency-Key`를 사용합니다. 종료 재요청은 종료 확인을 반환하고 `clearedTaskIds`는 비웁니다. |
| 업무 문자 접수가 불확실 | 접수 확인 일정과 발송 재시도 일정을 구분합니다. 인증번호는 업무 재시도 큐에 넣지 않습니다. |
| 열람 중 연결 해제 | 연결 → 인계 → 업무 순서로 잠급니다. 해당 연결의 활성 인계를 같은 트랜잭션에서 종료하고 토큰을 회수하며 대기 중인 발송을 중지합니다. |
| 공유 기한 도래 | 한국 시간으로 마지막 열람 가능일의 다음 날 0시를 UTC로 변환해 저장합니다. 요청 시 기한을 검사하고, 활성화된 스케줄러가 만료 처리와 예정 알림을 수행합니다. |

[인계 시작 서비스](../backend/src/main/java/com/lifekit/backend/handover/start/service/HandoverStartService.java) · [접근 경합 검증](../backend/docs/access-concurrency.md) · [연결 해제 처리](../backend/docs/delegation-revocation.md) · [발송 정책](../backend/docs/solapi.md)

## 3. 데이터와 권한

[전체 ERD](erd/README.md)의 25개 업무 테이블 중 인계 흐름을 설명하는 핵심 관계입니다. 전체 컬럼과 제약은 [Flyway V1~V18](../backend/src/main/resources/db/migration)을 기준으로 합니다.

```mermaid
erDiagram
    delegations o|--o{ handovers : authorizes
    handovers ||--o{ handover_recipients : groups
    handover_recipients ||--o{ handover_tasks : receives
    task_templates ||--o{ handover_tasks : defines
    handover_tasks ||--o{ handover_task_fields : snapshots
    life_entries o|--o{ handover_task_fields : sources
    handover_tasks ||--o{ task_access_tokens : scopes
    handover_tasks ||--o{ sms_messages : queues
    handover_tasks ||--o{ task_progress_logs : records
    handover_tasks ||--o{ access_logs : audits
```

| 보호 대상 | 구현 방식 | 검증 근거 |
|---|---|---|
| 회원 세션 | 요청 경로와 메서드에 따라 인증 방식을 선택하고 JWT와 세션 회수 상태를 검증합니다. | [보안 설정](../backend/src/main/java/com/lifekit/backend/global/config/HandoverSecurityConfig.java) |
| 업무 링크 | 프론트가 URL 프래그먼트에서 토큰을 읽어 Bearer 헤더로 보냅니다. DB에는 SHA-256 해시를 저장하고 업무별 범위를 확인합니다. | [토큰 서비스](../backend/src/main/java/com/lifekit/backend/tasklink/service/TaskAccessTokenService.java) |
| 생활 정보 | 인계 시 공개 대상으로 지정한 필드의 사본을 저장합니다. AES-GCM을 사용하며 복호화 키는 환경변수에서 받습니다. | [암호화 서비스](../backend/src/main/java/com/lifekit/backend/life/service/LifeEncryptionService.java) |
| 이력과 중복 처리 | 진행 기록과 열람 기록을 분리합니다. 정리 작업은 보관 기간이 지난 완료된 링크 요청 키에 한정합니다. | [멱등성 정리 조건](../backend/src/main/java/com/lifekit/backend/idempotency/service/IdempotencyCleanupService.java) |

## 4. 실제로 어떤 경계를 테스트하는가

| 확인할 질문 | 자동화 테스트 |
|---|---|
| 허용된 업무만 인계할 수 있는가? | [HandoverStartIntegrationTest](../backend/src/test/java/com/lifekit/backend/handover/start/service/HandoverStartIntegrationTest.java) |
| 인계 종료와 열람이 겹쳐도 접근권을 지키는가? | [AccessConcurrencyIntegrationTest](../backend/src/test/java/com/lifekit/backend/accesslog/AccessConcurrencyIntegrationTest.java) |
| 같은 진행 요청을 재시도해도 기록이 중복되지 않는가? | [ProgressIdempotencyIntegrationTest](../backend/src/test/java/com/lifekit/backend/idempotency/ProgressIdempotencyIntegrationTest.java) |
| 만료된 업무의 발송 예약이 중단되는가? | [ExpiryDeliveryIntegrationTest](../backend/src/test/java/com/lifekit/backend/expiry/ExpiryDeliveryIntegrationTest.java) |
| 인증번호 공급자 장애와 재요청 제한을 처리하는가? | [SolapiOtpIntegrationTest](../backend/src/test/java/com/lifekit/backend/sms/sender/SolapiOtpIntegrationTest.java) |

[Backend CI](../.github/workflows/ci.yml)는 전용 MySQL과 테스트별 컨테이너를 사용합니다. 테스트 DB 비밀번호는 매번 생성하고 시작 전에 마스킹합니다. 빌드 후에는 Flyway 적용 결과와 테스트 실행 건수를 검사합니다. 테스트 성공과 실제 외부 서비스의 수신·로그인 성공은 별도로 확인합니다.
