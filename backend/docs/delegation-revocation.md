# 대리인 연결 해제와 비상 인계 자동 종료

DEL-04가 연결을 변경하고 발행하는 DelegationChangedEvent를 같은 트랜잭션에서 처리한다. PR #26의 215731d와 동일한 이벤트와 DelegationStatus 두 파일을 원래 패키지에 포함했다. 통합할 때 두 정의가 같은지 확인한다. 이벤트를 발행하는 서비스와 회원 JWT 인증은 PR #26 쪽 구현을 사용한다.

- REVOKED인 경우에만 인증된 회원의 공개 ID로 실제 요청자를 찾고 연결 참여자인지 확인한다. JWT가 없는 비동기 이벤트나 시스템 해제는 지원하지 않는다.
- 해당 연결의 소유자와 실행 대리인이 일치하는 활성 인계만 종료한다. 이미 종료한 경우와 다른 인계는 그대로 둔다. 별도 HAND-05 요청 키는 만들지 않는다.
- DEL-04와 HAND-05는 연결, 인계, 업무 순서로 잠근다. LINK-03도 같은 순서를 적용한 #44와 함께 검증한다.
- HAND-05와 같은 시각으로 접근과 토큰을 회수하고 대기·재시도 예약을 중단한다. 외부 발송이 이미 시작된 건은 #32의 접수 확인 정책을 따른다. 변경을 DB에 반영하는 과정에서 실패하면 해제까지 롤백한다.

## 통합 테스트

JDK 25와 Docker를 사용한다. #21의 통합 스키마와 #33 마이그레이션, #26 대리인 서비스와 보안 설정 및 예외 매핑, #29·#32·#40·#60·#73을 포함한 별도 통합 사본의 backend에서 실행한다. 테스트는 일회용 MySQL에만 제약 조건을 추가해 문자 갱신 실패를 재현한다. 실제 문자 발송과 외부 DB 연결은 사용하지 않는다.

```powershell
.\gradlew.bat -I '<#60 backend>/src/revocationTest/revocation.gradle' '-PhandoverMigrations=<#33 backend>/src/main/resources/db/migration' '-PbackendBPending=db/pending' revocationTest --max-workers=2
```

소유자와 대리인의 반복 해제, 수동 종료와 해제 경합, 무관한 본인 인계 보존, 문자 중단 실패 후 롤백과 재시도를 확인한다. 추가로 #44의 accessConcurrencyTest를 실행해 열람과 해제 경합을 확인한다.
