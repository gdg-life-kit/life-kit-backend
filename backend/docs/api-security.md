# 비상 인계·알림·문자 링크 인증 (API v0.4)

같은 Authorization Bearer 헤더를 사용해도 인증 방식은 요청 메서드와 경로로 결정한다.
아래 경로의 공통 접두사는 `/api/v1`이다.

| 인증 | 메서드 | 경로 |
|---|---|---|
| 문자 링크 | GET | `/guest/request`, `/guest/request/work` |
| 문자 링크 | POST | `/guest/request/decision`, `/guest/request/records` |
| 회원 JWT | GET | `/delegations/{delegationId}/tasks`, `/handovers`, `/handovers/{handoverId}`, `/me/notifications`, `/me/notifications/settings`, `/me/access-logs` |
| 회원 JWT | POST | `/delegations/{delegationId}/handovers`, `/handovers/{handoverId}/end` |
| 회원 JWT | PUT | `/me/tasks/{taskId}/delegate-permission`, `/me/notifications/{notificationId}/read`, `/me/notifications/settings` |

알림 설정 조회·변경(#27)과 본인 열람 기록 조회(#44)는 v0.4 확장이다. 회원 인증 이후에도 각 API가 JWT의 회원을 기준으로 접근 범위를 확인한다. 대리인 자격으로 다른 회원의 열람 기록을 조회할 수 없다.

## 병합 시 확인 사항

- `HandoverSecurityConfig`의 두 체인은 기본 `SecurityConfig`보다 먼저 실행된다. 위 경로와 메서드만 세션 없이 처리하고 CSRF 검사에서 제외한다. 다른 요청의 기존 접근 정책을 유지한다.
- 로그인으로 발급된 JWT는 기본 체인과 회원 전용 체인에서 같은 `JwtConfig.jwtDecoder`(#15)로 검증한다. 서명·만료·발급자·대상과 세션 회수 여부, 회원 상태를 매 요청마다 확인한다. 검증기는 필수 의존성이므로 누락되면 애플리케이션이 시작되지 않는다. 인계별 접근 권한은 각 업무 서비스에서 추가로 확인한다.
- 문자 링크 체인은 #29의 `taskLinkWebConfig` 빈이 있을 때만 MVC로 전달한다. 해당 인터셉터가 단일 헤더를 파싱한 뒤 각 업무의 서비스가 실제 토큰과 공유 기한, 접근 권한을 검증한다. 회원 인증 객체를 만들지 않는다. 새 경로를 추가할 때는 인터셉터 등록과 서비스의 권한 검사까지 함께 확인한다.
- OAuth2 Resource Server와 JOSE는 main의 선언을 사용한다. 기본 체인에 #69의 CORS 설정과 #71의 `GET /health` 허용을 함께 유지한다. OPTIONS 사전 요청은 기본 체인에서, 실제 요청은 해당 API 체인에서 같은 CORS 정책을 사용한다. 모든 OPTIONS 요청을 일괄 허용하지 않는다.
- 두 인증 빈과 각 API가 있는 통합 환경에서만 실제 업무 흐름을 검증할 수 있다. 배포 전 회원 세션 회수 테이블과 B 스키마, JWT 키 및 생활 정보 암호화 키를 준비한다. 키와 인증 헤더는 코드나 로그에 기록하지 않는다.

## 검증

`backend`에서 JDK 25로 실행한다.

```powershell
.\gradlew.bat test --tests '*HandoverSecurityTest' --tests '*MissingApiAuthenticationTest' --tests '*LoginControllerTest' --tests '*LoginJwtSecurityTest' --tests '*MemberSessionServiceTest'
```

다음 두 종류의 테스트를 구분한다.

- 필터 단위 테스트에서만 검증기 대역을 사용한다. 15개 메서드·경로 조합의 분리, 중복 헤더 거절, 문자 링크 인증 미연동 시 차단을 확인한다.
- 로그인 통합 테스트는 격리 MySQL의 `life_kit_test`를 가리키는 `TEST_DB_URL`, `TEST_DB_USERNAME`, `TEST_DB_PASSWORD`가 필요하다. URL 조건이 맞지 않으면 건너뛰므로 결과에서 실행 여부를 확인한다.
- `LoginJwtSecurityTest`는 격리된 DB에서 가상 회원으로 실제 로그인한 뒤 인계·알림 등 11개와 기본 회원 변경 4개 경로에서 인증 주체를 확인한다. 업무 컨트롤러만 테스트용으로 대체한다. 잘못된 발급자·대상, 만료, 인증 헤더 누락은 401이어야 한다.
- 같은 회원이 두 번 로그인한 뒤 `DELETE /api/v1/auth/session`으로 한 세션을 회수하면 해당 JWT만 401로 차단되고 다른 세션은 유지된다. 회원 상태가 `WITHDRAWN`이면 기존 JWT도 거절한다. 문자 링크에 회원 JWT를 보내면 #29 미연동 시 403, 실제 링크 인증과 업무 API를 연결하면 401이어야 한다.

실제 연동 시에는 격리 DB, 임시 키와 대체 발송기를 사용한다. 모의 회원 주체를 직접 주입하지 않고 전체 Spring Security 필터를 거쳐 다음을 확인한다.

1. 회원 JWT로 인계 시작·목록·상세·종료와 알림 조회·읽음 처리를 수행한다. 로그아웃 후 같은 JWT의 재요청은 401이어야 한다.
2. 발급한 업무 토큰으로 요약 조회·수락·상세 열람·기록을 실행한다. 종료 후 링크 접근은 차단돼야 한다.
3. JWT를 문자 링크에 보내면 401 INVALID_LINK, 문자 토큰을 회원 API에 보내면 401 AUTH_REQUIRED가 반환돼야 한다. #46 요청 제한을 초과한 경우에는 429가 우선할 수 있다.
4. 허용 출처의 사전 요청과 실제 요청, 비허용 출처 차단, 상태 확인 API를 함께 검사한다.

## #79 회원 관리와 회원 세션 회수

#73과 #79를 함께 반영한 격리 사본의 `backend`에서 실행한다. 두 브랜치의 공통 회원 관리 경로는 한 번만 등록하며 기본 체인의 중복 인증 헤더 검사도 유지한다.

```powershell
.\gradlew.bat -I src/sessionBoundaryTest/session.gradle -PaccountBoundary sessionBoundaryTest
```

- 이 모드는 #29의 링크 구현 없이 MySQL Testcontainers와 정식 Flyway V1~V18을 사용한다. 문자 발송을 호출하지 않는다.
- 실제 로그인·비밀번호 변경·로그아웃·탈퇴 API를 사용한다. 인증 결과만 확인하는 내 정보·인계·알림·열람 기록 조회는 테스트 전용 컨트롤러로 처리한다.
- 비밀번호를 변경하면 이전 두 세션이 모두 401로 거절된다. 다시 로그인한 두 세션 중 하나를 로그아웃하면 나머지 세션은 유효하며 탈퇴 직후 거절된다.
- 회원 버전 발급 및 검증은 #79가 제공한다. #73 단독 빌드에서는 로그인과 개별 세션 회수, 회원 상태 및 중복 헤더 거절을 검증한다.

## 회원 세션과 문자 링크 회수 통합 테스트

### #29 문자 링크 인증과 필터 체인

Docker와 JDK 25를 준비하고 #73의 `backend`에서 아래 명령을 실행한다. #29의 `backend` 경로를 지정한다.

```powershell
$taskLinkBackend = '<#29 작업 트리의 backend 경로>'
.\gradlew.bat -I src/sessionBoundaryTest/session.gradle "-PtaskLinkBackend=$taskLinkBackend" sessionBoundaryTest
```

#29 작업 트리에서 문자 링크 구현과 연동 인터페이스, `tasklink/tasks.sql`만 테스트 범위로 가져온다. #29 소스가 이미 포함된 작업 폴더와 중복되지 않도록 별도 #73 브랜치에서 실행한다. 실제 로그인 JWT, Spring Security 필터, MVC 인터셉터, 토큰 저장소와 권한 서비스를 사용한다. 업무 컨트롤러는 테스트용이며, 수락 이후 상태는 SQL로 준비한다. 이 테스트에서는 실제 업무 처리 결과를 검증하지 않는다.

- 두 인증 수단의 교차 사용, 존재하지 않는 토큰, 두 순서의 중복 헤더를 거부한다.
- 수락 전 상세 조회를 차단하고, 수락 후 상세 조회와 기록 권한을 확인한다.
- 회원 로그아웃 후에도 해당 업무 링크는 유효하다. 업무 토큰을 회수하면 네 링크 경로는 410을 반환하고 회원 세션은 유지된다.

### 실제 업무 API가 모두 포함된 통합 사본

#29와 인계·알림·열람 기록·담당자 업무 컨트롤러가 모두 들어 있는 통합 사본의 `backend`에서 실행한다. `taskLinkBackend`를 생략하면 실제 컨트롤러를 사용하는 `SessionBoundaryIntegrationTest`를 선택한다.

```powershell
$securityBackend = '<#73 작업 트리의 backend 경로>'
.\gradlew.bat -I "$securityBackend/src/sessionBoundaryTest/session.gradle" sessionBoundaryTest
```

두 모드 모두 일회용 MySQL 8.4와 임시 키를 사용한다. 정식 Flyway 마이그레이션을 그대로 적용하므로 별도의 SQL 또는 외부 Flyway URL을 지정하지 않는다. 문자 발송 없이 테스트용 토큰을 발급한다.

| 조건 | 확인할 결과 |
|---|---|
| 같은 회원의 두 세션 중 하나만 로그아웃 | 해당 JWT로 HAND-01~05·NOTI-01~02·알림 설정·열람 기록 및 내 정보 조회 시 401. 다른 세션은 인계 목록·알림 조회 가능. 문자 링크는 요약 조회·수락 가능 |
| 설정 변경에 회수한 JWT 또는 문자 토큰 사용 | 설정이 유지되고 401 반환. 다른 정상 세션은 설정 변경과 열람 기록 조회 가능 |
| 로그인 후 회원 상태를 WITHDRAWN으로 변경 | 이전 JWT를 회원 전용 10개 메서드·경로 조합에서 거절 |
| JWT와 업무 토큰을 서로 바꿔 전송 | 회원 경로는 401 AUTH_REQUIRED, LINK-01~04는 401 INVALID_LINK |
| 두 종류의 Authorization 헤더를 함께 전송 | 순서와 관계없이 양쪽에서 401. 업무 상태·진행 기록 유지 |
| 같은 담당자의 업무 중 한 건만 링크 회수 | 해당 LINK-01~04만 410 ACCESS_ENDED. 다른 업무의 요약 조회와 회원 세션 유지 |

실행 범위는 API 인증 경계다. 프론트엔드의 로그아웃 시 저장소 삭제, 실제 문자 수신과 배포 프록시 동작은 별도 검증한다.
