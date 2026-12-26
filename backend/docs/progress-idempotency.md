# LINK-04 진행 기록 멱등성 통합 테스트

API v0.4에서 진행 메모와 완료는 `POST /api/v1/guest/request/records`로 저장한다. 기본 빌드에서 실제 인증 필터, 요청 제한, 진행 기록, 암호화 사본과 열람 기록을 검증한다.

## 실행 조건

JDK 25와 Docker, 테스트용 키를 준비하고 backend에서 실행한다. 정식 Flyway가 스키마를 생성하며 외부 Flyway URL은 설정하지 않는다.

```powershell
.\gradlew.bat test --tests '*ProgressIdempotencyIntegrationTest' --tests '*PreviewStatusIntegrationTest' --tests '*ProgressWorkIntegrationTest'
```

#64 원본 재암호화까지 추가로 검증하려면 startBackend에 해당 작업 트리의 backend 경로를 지정한다.

```powershell
.\gradlew.bat -I gradle/progress-work-integration.gradle '-PstartBackend=<#64 backend>' test --tests '*StartSnapshotIntegrationTest'
```

## 확인할 결과

| 상황 | 기대 결과 |
|---|---|
| 같은 키와 같은 NOTE 또는 COMPLETE를 두 요청이 동시에 저장 | 두 응답은 같은 201이며 진행 기록과 키는 한 건씩만 남는다. 다른 본문으로 같은 키를 쓰면 409가 반환된다. |
| 진행 기록 생성 뒤 응답용 사본 복호화 실패 | 500 응답과 함께 업무 상태, 진행 기록, 키가 롤백된다. 사본 복구 후 같은 키로 저장할 수 있다. |
| 완료 후 이전 NOTE 재요청 | 현재 완료 상태와 전체 기록을 반환한다. 토큰 회수 후에는 본문 충돌이나 요청 한도보다 410이 우선한다. |
| 같은 담당자의 두 업무가 같은 키를 사용 | 한 업무의 요청이 429로 차단되어도 다른 업무는 독립적으로 저장하고 재시도할 수 있다. |

실패와 재시도도 요청 횟수에 포함되는지 확인하기 위해 테스트에서만 LINK-04 한도를 토큰별 10분에 3회로 설정한다. 기본 정책은 바꾸지 않는다.
