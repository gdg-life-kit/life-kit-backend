# LINK-04 진행 기록 멱등성 통합 테스트

API v0.4에서 진행 메모와 완료는 `POST /api/v1/guest/request/records`로 저장한다. 일반 #40 빌드는 멱등성 구성 요소를 검사한다. 여기서는 별도 통합 테스트에서 실제 Spring Security 필터, 업무 토큰, 요청 제한, 진행 기록과 공유 사본 복호화를 함께 검사한다.

## 실행 조건

JDK 25, Docker, Gradle Wrapper를 사용한다. 정식 Flyway V14가 멱등성 테이블을 생성한다. 기존 개발 DB와 분리된 Testcontainers MySQL 8.4에서만 실행하며 별도 Flyway URL을 설정하지 않는다.

- #50의 진행 기록과 공유 정보 복호화 코드, #46의 요청 제한 구현을 테스트 범위에만 연결한다. 인증, 문자 토큰, 생활 정보 암호화와 멱등성은 현재 브랜치의 코드를 사용한다.
- 실제 문자 발송 없이 업무별 토큰을 발급하고 수락 상태를 준비한다. 테스트 키는 실행할 때마다 생성한다.

#40의 `backend`에서 두 작업 트리 경로를 환경에 맞게 바꿔 실행한다.

```powershell
.\gradlew.bat -I src/progressIdempotencyTest/progress.gradle '-PprogressBackend=../../life-kit-backend-task-progress-50/backend' '-PrateBackend=../../life-kit-backend-rate-limit-46/backend' progressIdempotencyTest --max-workers=1
```

## 확인할 결과

| 상황 | 기대 결과 |
|---|---|
| 같은 키와 같은 NOTE 또는 COMPLETE를 두 요청이 동시에 저장 | 두 응답은 같은 201이며 진행 기록과 키는 한 건씩만 남는다. 다른 본문으로 같은 키를 쓰면 409가 반환된다. |
| 진행 기록 생성 뒤 응답용 사본 복호화 실패 | 500 응답과 함께 업무 상태, 진행 기록, 키가 롤백된다. 사본 복구 후 같은 키로 저장할 수 있다. |
| 완료 후 이전 NOTE 재요청 | 현재 완료 상태와 전체 기록을 반환한다. 토큰 회수 후에는 본문 충돌이나 요청 한도보다 410이 우선한다. |
| 같은 담당자의 두 업무가 같은 키를 사용 | 한 업무의 요청이 429로 차단되어도 다른 업무는 독립적으로 저장하고 재시도할 수 있다. |

실패와 재시도도 요청 횟수에 포함되는지 확인하기 위해 테스트에서만 LINK-04 한도를 토큰별 10분에 3회로 설정한다. 기본 정책은 바꾸지 않는다.
