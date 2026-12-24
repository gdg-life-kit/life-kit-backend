# 비상 인계와 백엔드 B 스키마 검증

JDK 25와 Docker를 준비하고 `backend`에서 Gradle Wrapper를 실행한다.
두 옵션 모두 테스트 클래스 경로에만 SQL을 추가한다. 배포용 Flyway 버전은 선행 PR 병합 후 정한다.

## 입력

- `handoverMigrations`는 PR #33의 `backend/src/main/resources/db/migration` 디렉터리다. V1~V8이 각각 하나씩 있어야 한다. 현재 브랜치에 이미 있는 버전은 이름과 내용을 비교한다.
- `backendBPending`은 통합 사본의 `backend/db/pending` 디렉터리다. #21의 인계 SQL은 현재 소스에서 읽는다. 나머지 SQL은 아래 순서로 읽는다.

| 테스트 버전 | SQL 파일 | 이슈 |
|---|---|---|
| V1000 | create_handover_tables.sql | #21 |
| V1001 | create_task_access_tokens.sql | #29 |
| V1002 | create_sms_messages.sql | #32 |
| V1003 | create_idempotency_keys.sql | #40 |
| V1004 | create_notification_settings.sql | #27 |
| V1005 | create_notifications.sql | #27 |
| V1006 | create_access_logs.sql | #44 |

## 전체 검증

백엔드 B 소스와 테스트를 함께 구성한 사본에서 실행한다. 옵션은 SQL만 가져오므로 #21 브랜치에서 실행하면 그 브랜치에 있는 테스트만 실행된다.

1. 새 MySQL 8.4 컨테이너에 빈 `life_kit_test` DB를 만든다. 포트는 루프백에만 연결한다. 개발 서버나 기존 DB를 사용하지 않는다.
2. 현재 프로세스의 `TEST_DB_URL`을 `jdbc:mysql://127.0.0.1:<포트>/life_kit_test?serverTimezone=UTC` 형식으로 지정하고 전용 계정의 `TEST_DB_USERNAME`, `TEST_DB_PASSWORD`를 설정한다. 별도의 Spring 데이터소스나 Flyway 접속 설정이 없는 셸에서 실행한다.
3. 아래 예시의 `../pr33`을 실제 PR 사본의 상대 경로로 바꾼다. PowerShell에서는 각 Gradle 옵션 전체를 따옴표로 감싼다.

```powershell
.\gradlew.bat clean build '-PhandoverMigrations=../pr33/backend/src/main/resources/db/migration' '-PbackendBPending=db/pending' --max-workers=2
```

공용 테스트 DB와 인계 저장소 전용 컨테이너에만 전체 SQL을 적용한다.
기능별 MySQL 컨테이너는 기존 테스트의 참조 테이블과 SQL을 유지한다.
인계 저장소 테스트는 Flyway 성공 이력 15건과 Hibernate 매핑을 검증한다.
실행 후 `build/reports/tests/test/index.html`에서 실패와 건너뜀을 확인하고 일회용 컨테이너를 정리한다.

## 인계만 검증

#21 단독 검증에는 `backendBPending`을 생략한다. 이때 인계 테이블까지 Flyway 이력 9건을 확인한다.
두 옵션을 모두 생략하면 기존 최소 참조 테이블 방식으로 인계 저장소 테스트를 실행한다.
