# 대리인 연결 해제와 비상 인계 자동 종료

DEL-04가 연결을 변경하고 발행하는 DelegationChangedEvent를 같은 트랜잭션에서 처리한다. PR #26의 a9d53da와 동일한 이벤트와 DelegationStatus 두 파일을 원래 패키지에 포함했다. 통합할 때 두 정의가 같은지 확인한다. 회원 JWT 인증은 main을 사용하며, 실제 연결 해제 이벤트 발행은 PR #26 통합 후 확인한다.

- DEL-04에서 회원 인증과 연결 참여 여부를 확인한 후 내부 회원 ID를 `actorId`로 전달한다. 리스너는 인증 컨텍스트를 다시 조회하지 않는다.
- `REVOKED`만 처리하며, 요청자 또는 연결 식별자가 누락되거나 요청자가 소유자와 대리인 중 어느 쪽도 아니면 403으로 거부해 해제도 롤백한다. `PENDING_VERIFICATION` 등 다른 상태에서는 인계를 변경하지 않는다.
- 해당 연결의 소유자와 실행 대리인이 일치하는 활성 인계만 종료한다. 이미 종료한 경우와 다른 인계는 그대로 둔다. 별도 HAND-05 요청 키는 만들지 않는다.
- DEL-04와 HAND-05는 연결, 인계, 업무 순서로 잠근다. LINK-03도 같은 순서를 적용한 #44와 함께 검증한다.
- HAND-05와 같은 시각으로 접근과 토큰을 회수하고 대기·재시도 예약을 중단한다. 외부 발송이 이미 시작된 건은 #32의 접수 확인 정책을 따른다. 변경을 DB에 반영하는 과정에서 실패하면 해제까지 롤백한다.

## 단독 테스트

`backend`에서 `./gradlew test --tests '*DelegationRevocationListenerTest'`로 두 참여자의 요청자 기록, 요청자 누락·제3자 차단, 해제 외 상태 무시를 검증한다.

## 통합 테스트

DEL-04가 구현된 환경에서 JDK 25와 Docker를 준비하고 backend에서 실행한다. 정식 Flyway 마이그레이션과 일회용 MySQL을 사용한다.

```powershell
.\gradlew.bat test -PwithDelegationTests --tests '*RevocationIntegrationTest' --max-workers=1
```

소유자와 대리인의 반복 해제, 수동 종료와 해제 경합, 무관한 본인 인계 보존, 문자 중단 실패 후 롤백과 재시도를 확인한다. 추가로 #44의 accessConcurrencyTest를 실행해 열람과 해제 경합을 확인한다.
