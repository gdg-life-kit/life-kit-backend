# LINK-03 열람과 인계 종료·공유 만료·대리인 연결 해제 경합 검증

인계 종료와 만료는 인계를 잠근 후 업무와 토큰을 갱신한다. 열람은 같은 순서로 인계에 공유 잠금을 잡고 해당 인계와 토큰의 연결 및 권한을 다시 확인한다. 첫 조회에서 얻은 인계 ID만으로 접근을 허용하지 않는다.

## 실행 환경

JDK 25와 Docker가 필요하다. #44 단독 빌드에는 다른 기능의 구현이 없으므로 별도 통합 사본의 backend에서 실행한다. #21의 prepareHandoverSchema, #33의 마이그레이션, 백엔드 B 대기 SQL과 #19 암호화, PR #26의 delegation 패키지(검증 커밋 `215731d`), #29 토큰, #42 만료, #44 열람 기록, #54 상세 조회, #60 종료, #73 보안 필터 및 관련 의존 기능을 포함한다. 아래 두 경로를 실제 위치로 바꾼다.

```powershell
.\gradlew.bat -I '<#44 backend>/src/accessConcurrencyTest/access.gradle' '-PhandoverMigrations=<#33 backend>/src/main/resources/db/migration' '-PbackendBPending=db/pending' accessConcurrencyTest --max-workers=2
```

테스트는 일회용 MySQL 8.4에서 잠금 대기와 오류 1213을 관측한다. 외부 Flyway 연결 설정은 해제한다. 단독 빌드에서 사용하는 로컬 life_kit_test는 비워 둔 전용 DB여야 한다. TEST_DB_URL과 DB_URL이 같은 로컬 테스트 주소일 때 회원 테스트용 참조 스키마와 열람 기록 SQL을 테스트 리소스로 준비한다.

## 검증 범위

- 종료 또는 만료가 먼저 인계를 잠그면 열람이 대기한다. 교착 상태가 증가하지 않고 대기한 요청은 410 ACCESS_ENDED를 받는다.
- 열람이 먼저 잠그면 사본 조회를 잠시 멈춰 종료 또는 기한 변경의 대기를 확인한다. 최초 열람은 성공하고 후속 요청은 거부된다. 만료 시나리오는 기한을 과거로 갱신한 뒤 실제 처리기를 호출하며, 조회 도중 자연스럽게 기한을 넘기는 경우는 서비스 테스트에서 다룬다.
- 종료·만료 네 경우 모두 토큰 회수와 성공·실패 이력 각 한 건, no-store 헤더 및 거부 응답의 공유 정보·진행 기록 미노출을 확인한다.

## 대리인 연결 해제와 열람

대리인이 시작한 인계에서 소유자와 대리인이 각각 연결을 해제한다. 해제는 DEL-04의 DelegationService.revoke를 직접 호출하고, 열람은 Spring Security를 거쳐 LINK-03으로 요청한다. 잠금 순서를 고정하는 이 네 경우와 별도로 아래 세 경우에서 HTTP 인증을 검증한다.

- 해제 선점 시 외부 트랜잭션으로 커밋을 늦추고 열람이 delegations에서 대기하는지 확인한다. 해제가 커밋되면 해당 요청은 410 ACCESS_ENDED로 거부된다.
- 열람 선점 시 사본 조회를 잠시 멈추고 해제가 delegations에서 대기하는지 확인한다. 최초 열람은 200으로 끝나고 해제 커밋 후 재조회는 410으로 거부된다.
- 네 경우 모두 연결 상태 REVOKED, 성공·실패 기록 각 한 건, MySQL 교착 오류 증가 없음, no-store 헤더와 거부 응답의 공유 정보·진행 기록 미노출을 확인한다. 이 검증은 연결 상태로 접근이 차단되는지 확인한다. 인계 종료 및 토큰 회수는 별도 확인이 필요하다.

## API v0.4 DEL-04에서 LINK-03까지

위 명령으로 총 11건을 실행한다. 통합 사본에는 PR #26의 SecurityConfig에서 DELETE /api/v1/delegations/*를 처리하는 회원 JWT 설정과 PhoneAuthExceptionHandler의 DelegationController 매핑도 필요하다. #73의 문자 링크 필터 체인을 함께 유지한다. 이번 사본에서는 포함되지 않은 DelegateAuthController와 LifeEntryController의 예외 처리 대상 선언만 제외했다.

- 소유자와 대리인에게 각각 JwtTokenService로 회원 JWT를 발급한다. 기존 링크로 열람한 뒤 회원 JWT로 연결을 해제하면 본문 없는 204와 no-store를 받는다. 동일 링크 재조회는 410 ACCESS_ENDED이며 성공과 실패가 한 건씩 기록된다.
- 인증 누락과 문자 링크로 해제하면 401, 연결에 참여하지 않은 회원의 JWT로 해제하면 404 NOT_FOUND를 받는다. 연결은 ACTIVE로 유지되고 이후 정상 열람 한 건만 기록된다.

### 통합 시 남은 확인 사항

PR #26의 215731d와 조합한 사본에서 해제 직후 두 참여자 모두 공유 정보 접근이 차단됐지만 인계는 ACTIVE이고 토큰의 revoked_at은 비어 있었다. DEL-04의 진행 중 인계 종료 및 링크 회수 요건은 충족되지 않았다. DelegationChangedEvent는 연결 당사자 두 명의 ID를 제공하지만 실제 해제 요청자를 구분하지 않는다. 종료자 기록 정책과 잠금 순서를 정한 뒤 #60 종료 처리, #29 토큰 회수, #32 발송 중단을 연동하고 DB 상태까지 검증해야 한다.
