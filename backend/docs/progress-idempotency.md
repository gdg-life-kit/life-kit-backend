# LINK-04 진행 기록 멱등성 통합 테스트

API v0.4에서 진행 메모와 완료는 `POST /api/v1/guest/request/records`로 저장한다. 일반 #40 빌드는 멱등성 구성 요소를 검사한다. 여기서는 별도 통합 사본에서 실제 Spring Security 필터, 업무 토큰, 요청 제한, 진행 기록과 공유 사본 복호화를 함께 검사한다.

## 실행 조건

- JDK 25, Docker, 통합 사본의 Gradle Wrapper를 사용한다. #21의 `prepareHandoverSchema`와 백엔드 B 대기 SQL, #33의 V1~V8 마이그레이션이 필요하다.
- 통합 사본에 검증 대상 #40 소스와 #29·#46·#50·#54·#73 및 생활 정보 암복호화 구현을 준비한다. 실행 스크립트는 #40의 테스트만 추가하므로 변경한 서비스 코드가 통합 사본에도 반영됐는지 확인한다.
- 별도 Flyway URL을 해제한다. 테스트는 임시 키와 Testcontainers MySQL 8.4를 사용한다. 문자 발송 없이 업무별 토큰을 발급하고 수락 상태를 준비한다.

통합 사본의 `backend`에서 두 경로를 실제 경로로 바꿔 실행한다.

```powershell
$idempotencyBackend = '<#40 작업 트리의 backend 경로>'
$migrations = '<#33의 src/main/resources/db/migration 경로>'
.\gradlew.bat -I "$idempotencyBackend/src/progressIdempotencyTest/progress.gradle" "-PhandoverMigrations=$migrations" "-PbackendBPending=db/pending" progressIdempotencyTest
```

## 확인할 결과

| 상황 | 기대 결과 |
|---|---|
| 같은 키와 같은 NOTE 또는 COMPLETE를 두 요청이 동시에 저장 | 두 응답은 같은 201이며 진행 기록과 키는 한 건씩만 남는다. 다른 본문으로 같은 키를 쓰면 409가 반환된다. |
| 진행 기록 생성 뒤 응답용 사본 복호화 실패 | 500 응답과 함께 업무 상태, 진행 기록, 키가 롤백된다. 사본 복구 후 같은 키로 저장할 수 있다. |
| 완료 후 이전 NOTE 재요청 | 현재 완료 상태와 전체 기록을 반환한다. 토큰 회수 후에는 본문 충돌이나 요청 한도보다 410이 우선한다. |
| 같은 담당자의 두 업무가 같은 키를 사용 | 한 업무의 요청이 429로 차단되어도 다른 업무는 독립적으로 저장하고 재시도할 수 있다. |

실패와 재시도도 요청 횟수에 포함되는지 확인하기 위해 테스트에서만 LINK-04 한도를 토큰별 10분에 3회로 설정한다. 기본 정책은 바꾸지 않는다.
