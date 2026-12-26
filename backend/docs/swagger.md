# Life Kit Swagger UI

`local` 또는 `dev` 프로필 하나만 활성화하면 문서를 조회할 수 있다. 기본 프로필, 운영 프로필, 둘 이상의 프로필을 함께 쓰는 환경에서는 문서 라우트와 문서용 보안 체인을 등록하지 않는다.

| 용도 | GET 경로 |
|---|---|
| Swagger UI | `/swagger-ui.html` → `/swagger-ui/index.html` |
| OpenAPI JSON | `/v3/api-docs` |
| OpenAPI YAML | `/v3/api-docs.yaml` |

## 재요청 대기 시간

- AUTH-01의 429와 발송 실패 503에서 `Retry-After`는 남은 초를 나타낸다. 429는 최소 1초이며, 발송 결과를 기다리다 제한 시간이 이미 지난 503은 0초일 수 있다.
- HAND-02와 LINK-01·02·04의 429는 같은 단위로 최소 1초를 반환한다. 다른 429에 이 헤더가 있다고 가정하지 않는다.
- 대기 시간이 지나면 사용자가 다시 요청할 수 있게 한다. 문자 발송이나 쓰기 요청을 자동으로 재전송하지 않는다.

## 로컬 실행

JDK 25, Docker 및 프로젝트의 로컬 MySQL 환경을 준비한다. 개발용 DB 연결 설정과 JWT 키를 준비하고 `backend`에서 실행한다.

```powershell
# 로컬 일회용 세션에서만 생성한다. 키가 달라지면 이전 로그인 토큰은 사용할 수 없다.
$jwtBytes = New-Object byte[] 32
[System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($jwtBytes)
$env:LIFE_KIT_JWT_SECRET = [Convert]::ToBase64String($jwtBytes)
.\gradlew.bat bootRun '--args=--spring.profiles.active=local --server.address=127.0.0.1'
```

기본 주소는 [로컬 Swagger UI](http://127.0.0.1:8080/swagger-ui.html)다. 별도 프론트엔드나 CDN을 실행할 필요가 없다. 개발 서버는 이 변경이 포함된 이미지 배포 후 같은 경로로 확인한다. 문서는 로그인 없이 열리므로 공개된 개발 서버에서는 외부에서도 명세를 볼 수 있다.

## 요청 보내기

1. 화면에 접속한 서버의 `/api/v1`으로 요청한다. 실제 데이터 변경이 가능하므로 테스트 계정과 가상 데이터를 사용한다. **Try it out**을 누른 뒤 예시를 확인하고 **Execute**를 누른다.
2. **Authorize**에서 회원 JWT는 `Member`, 담당자 업무 토큰은 `TaskLink`에 입력한다. Bearer 접두어는 자동으로 붙는다. 문자 링크 전체 주소를 입력하지 않는다.
3. HAND-02, HAND-05, LINK-04는 새 작업마다 새로운 UUID를 Idempotency-Key에 넣는다. 같은 작업의 네트워크 재시도만 기존 키와 본문을 재사용한다.
4. 응답 및 생성된 curl 명령에는 인증 정보가 표시될 수 있다. 화면·로그를 공유하기 전에 가린다. 사용 후 인증을 해제하고 탭을 닫는다. Swagger UI는 입력한 토큰을 새로고침 후 유지하지 않는다.

## 대리인 수락 후 인증 (AUTH-01 → AUTH-02 → DEL-06)

- 일반 가입과 대리인 선인증은 Authorize에서 Member를 해제한 뒤 진행한다.
- 수락 결과가 PENDING_VERIFICATION이면 수신자 본인의 JWT를 Member에 등록한다. AUTH-01에서 수락 후 본인 인증 예시를 고르고 DELEGATION_CONFIRM, 등록 전화번호와 해당 delegationId를 보낸다.
- AUTH-02에서 받은 proofToken을 같은 연결의 DEL-06에 제출한다. 이미 ACTIVE이면 이 과정을 생략한다. 인증번호 발송이 비활성인 개발 서버에서는 기존 테스트 계정으로 조회부터 확인한다.

## 일반 회원 로그인 확인 (AUTH-04)

- 기존 테스트 계정이 없다면 격리된 local 환경에서 인증 설정을 준비하고 AUTH-01 → AUTH-02 → AUTH-03 순으로 가입한다. dev에서는 휴대폰 인증을 사용할 수 없다.
- 회원 인증 → AUTH-04 → Try it out에서 예시를 가입한 테스트 계정의 번호와 비밀번호로 바꿔 Execute를 누른다. 로그인 요청에는 Bearer가 필요 없다.
- 200 응답에는 `accessToken`, `expiresAt`, `member`가 포함된다. 마스킹된 번호와 회원 정보를 확인한 뒤 토큰 값만 Authorize → Member에 입력한다. 로그인만으로 Swagger UI에 자동 등록되지 않는다.
- 400은 입력 형식, 401은 계정 정보, 429는 요청 횟수를 확인한다. 같은 번호의 성공과 실패를 모두 집계하므로 429가 발생하면 재시도를 멈추고 제한 구간이 끝난 뒤 다시 시도한다.

## 명세와 배포 상태

`src/main/resources/swagger/openapi.yaml`이 JSON과 YAML의 공통 원본이다. API v0.4의 36개 작업과 알림 설정·열람 기록 3개, 일반 회원 관리 5개, 대리인 업무 권한 설정 1개를 합한 45개 작업을 제공하며, 컨트롤러에서 자동 생성하지 않는다. 새 API와 응답 형식 변경 시 명세와 테스트를 함께 갱신한다. #1의 기존 v0.2 문서를 별도 원본으로 병행 관리하지 않도록 병합 전 경로를 조율한다.

미병합 기능도 표시된다. 현재 main의 휴대폰 인증은 local에서만 동작한다. 회원 로그인과 JWT 발급은 #11에 포함됐다. AUTH-07과 AUTH-06은 #15의 실제 JWT 검증과 세션 회수를 사용한다. 인계·알림의 회원 인증은 #74, 문자 링크 인증은 #30과 #74 및 각 업무 API가 필요하다. 문서 접근 허용은 API 인증·권한 정책을 변경하지 않는다. 실제 호출 가능 여부는 배포된 서버에서 별도 확인한다.

## 검증

```powershell
.\gradlew.bat test --tests '*Swagger*Test'
.\gradlew.bat clean build --max-workers=2 --console=plain
```

로그인 통합 테스트와 전체 빌드는 [CI 가이드](../../docs/ci.md)의 일회용 MySQL 및 JWT 환경을 사용한다. TEST_DB_URL이 life_kit_test를 가리키지 않으면 로그인 통합 테스트가 건너뛰어질 수 있으므로 실행 건수를 확인한다. 배포 후 문서의 45개 작업, 두 인증 방식과 허용된 프로필을 확인한다. SwaggerLoginIntegrationTest는 로그인으로 두 세션을 발급한 뒤 내 정보 조회, 한 세션의 로그아웃, 해당 JWT 재사용 차단과 다른 세션 유지를 확인한다.

## Swagger UI에서 보호 API 검증

`Member`에는 로그인 응답의 `accessToken`만 입력한다. `TaskLink`는 문자 링크의 업무 토큰 전용이다.
화면의 **Authorize → Logout**은 브라우저에서 인증 값을 지우는 기능이다. 서버 세션을 회수하려면 먼저 **AUTH-06**을 실행한다.

| 순서 | Swagger UI 작업 | 기대 결과 |
|---|---|---|
| 1 | 인증 없이 AUTH-07 조회 후 TaskLink만 등록해 다시 조회 | 두 요청 모두 인증 헤더 없이 401 |
| 2 | AUTH-04 로그인 후 Authorize → Member에 JWT 입력 | 로그인 요청에는 인증 헤더가 없고 응답은 200 |
| 3 | AUTH-07 내 정보 조회, 선택적으로 NOTI-01 알림 조회 | 로그인한 회원의 프로필과 알림 목록 200 |
| 4 | AUTH-06 로그아웃 후 화면에 남은 JWT로 AUTH-07 조회 | 빈 응답 204 이후 401 AUTH_REQUIRED |
| 5 | 새로고침 후 AUTH-07 조회 | 인증 헤더 없이 401 |

### Chrome 자동 검증 (선택)

`scripts/swagger-auth.cjs`는 위 순서를 실제 Swagger UI에서 실행한다. 기본 Gradle 빌드와 분리돼 있다.
로컬 일회용 DB와 테스트 계정을 사용한다. #15의 세션 검증·내 정보·로그아웃이 제공되는 서버가 필요하다.
알림까지 확인하려면 #74의 회원 인증 체인과 #28의 알림 API 및 참조 테이블도 준비한다. #77 단독 서버에서는 SWAGGER_NOTIFICATIONS를 false로 설정한다.

Node.js 24와 Chrome을 설치한 Windows에서 `backend`를 기준으로 실행한다. 테스트 계정의 번호와 비밀번호는
현재 프로세스의 `SWAGGER_PHONE`, `SWAGGER_PASSWORD`에 비공개로 주입한다. 실제 계정이나 서버 비밀키는 사용하지 않는다.

```powershell
$tools = Join-Path $env:TEMP ("life-kit-swagger-" + [guid]::NewGuid())
npm.cmd install --prefix $tools --ignore-scripts --no-audit --no-fund playwright-core@1.56.1
$env:NODE_PATH = Join-Path $tools 'node_modules'
$env:CHROME_PATH = 'C:\Program Files\Google\Chrome\Application\chrome.exe'
$env:SWAGGER_PORT = '8080'
$env:SWAGGER_NOTIFICATIONS = 'true' # 알림 API 미연동 시 false
node .\scripts\swagger-auth.cjs
```

검증 대상은 `127.0.0.1`의 지정 포트로 제한한다. 스크립트는 응답 본문이나 토큰을 출력하지 않는다.
실행 후 계정 환경변수를 해제하고 일회용 DB를 정리한다.

## 담당자 문자 링크 브라우저 통합 검증 (LINK-01~04)

#76 단독 서버에는 업무 API가 없다. 아래 검증은 #76의 UI와 명세, 회원 로그인·세션·알림, Spring Security, 문자 토큰, 수락·요약·상세·진행·열람 기록·멱등성 및 사본 암복호화 구현이 함께 있는 **별도 통합 사본**에서 실행한다. #21의 `prepareHandoverSchema`와 #33의 V1~V8 마이그레이션, 백엔드 B의 대기 SQL이 필요하다.

위의 Node.js, Playwright Core, Chrome 설정에서 `NODE_PATH`와 `CHROME_PATH`만 준비한다. Docker를 실행하고 통합 사본의 `backend` 디렉터리에서 실제 경로로 바꿔 실행한다.

```powershell
$swaggerBackend = '<#76 작업 트리의 backend 경로>'
$migrations = '<#33의 src/main/resources/db/migration 경로>'
.\gradlew.bat -I "$swaggerBackend/src/swaggerGuestTest/guest.gradle" "-PhandoverMigrations=$migrations" "-PbackendBPending=db/pending" swaggerGuestTest
```

테스트가 일회용 MySQL 8.4와 루프백 임의 포트의 dev 서버를 시작한다. 계정과 업무 3건을 생성하고 서버가 발급한 토큰을 브라우저 검증 스크립트의 표준 입력으로 전달한다. 실제 문자, 별도 로그인 정보, 배포 서버는 사용하지 않는다. 기본 CI와 구분되는 선택 실행이며 운영 코드에 테스트용 발급 API를 추가하지 않는다.

| Swagger UI에서 확인할 내용 | 기대 결과 |
|---|---|
| Member와 TaskLink를 함께 등록 | 회원 요청은 JWT, 업무 요청은 문자 토큰만 전송 |
| LINK-01 요약 → LINK-03 상세 | 수락 전 요약에 공유 정보와 진행 기록 없음, 상세 403 |
| LINK-02 ACCEPT → LINK-03 상세 | 수락 후 해당 업무의 복호화된 공유 사본 조회 |
| LINK-04 NOTE 저장 및 재시도 | 같은 키·본문은 동일한 201, 같은 키·다른 본문은 409 |
| LINK-04 COMPLETE → 다시 NOTE 저장 | 완료 201, 추가 기록 409, 요약·상세 모두 COMPLETED |
| 새로고침 → 다른 업무 REJECT → 만료 업무 조회 | 인증 초기화 401, 거절 후 상세 403, 만료 410 |

410 응답을 받으면 프론트에서 이전 업무 정보를 지운다. 이 테스트는 Swagger UI와 서버의 동작만 확인한다.

## 일반 회원 계정 관리

기본 경로는 `/api/v1`이다. 비밀번호가 있는 일반 회원을 대상으로 한다. 카카오 전용 및 대리인 전용 계정의 별도 재인증은 지원하지 않는다.

| 화면 | 요청 | 본문 필드 |
| --- | --- | --- |
| 비밀번호 찾기 | POST /auth/password-reset | proofToken, newPassword |
| 내 이름 변경 | PUT /me | currentPassword, name |
| 휴대전화 번호 변경 | PUT /me/phone | currentPassword, proofToken |
| 비밀번호 변경 | PUT /me/password | currentPassword, newPassword |
| 회원 탈퇴 | DELETE /me | currentPassword |

- 비밀번호 찾기는 로그아웃 상태에서 등록 번호로 `POST /auth/challenges`를 호출한다. purpose는 `PASSWORD_RESET`이다. 가입 여부와 무관하게 202를 받을 수 있으므로 화면에는 “등록된 번호라면 인증번호가 발송됩니다”로 안내한다.
- 번호 변경은 Member JWT로 새 번호에 `PHONE_CHANGE` 인증을 요청한다. 변경할 번호는 서버가 증표에서 읽는다. 다른 회원의 증표를 사용하거나 이미 등록된 번호로 변경할 수 없다.
- 두 흐름 모두 `POST /auth/verifications`에 challengeId와 code를 보내고 받은 proofToken을 해당 화면에서 한 번만 사용한다. 증표와 비밀번호는 로그나 URL에 넣지 않는다.
- 내 정보는 `GET /me`로 조회한다. /me 변경 요청에는 Member JWT가 필요하다. 새 비밀번호는 10~128자이며 현재 비밀번호와 달라야 한다. 204 성공 시 모든 세션이 만료되므로 저장된 JWT와 회원 캐시를 지우고 로그인 화면으로 이동한다. 탈퇴 성공 시에는 시작 화면으로 이동한다.
- 400 INVALID_PROOF는 인증 다시 받기, 403 INVALID_PASSWORD는 현재 비밀번호 재입력, 409 PHONE_UNAVAILABLE은 다른 번호 입력으로 안내한다. 409 HANDOVER_ACTIVE이면 본인 소유 또는 대리인으로 시작한 진행 중 인계를 먼저 종료해야 한다.

### 적용 및 보존 범위

기존 회원 JWT에는 memberVersion이 없어 적용 시 재로그인이 필요하다. 회원 버전은 users.updated_at을 기준으로 하므로 다른 기능에서도 이 값을 변경하면 기존 세션이 만료된다.

탈퇴하면 계정 식별용 이름과 전화번호를 대체하고 비밀번호 및 카카오 연결, 인증 정보, 알림과 설정, 생활 정보 원본과 업무 공유 설정을 제거한다. 대리인 연결과 권한을 회수하고 본인 인계의 남은 토큰과 대기 발송을 중단한다. 연락처는 비식별화하고 업무 원본은 내용을 지우고 삭제 표시한다. 회원 내부 키와 공개 ID, 동의 기록, 종료 인계 당시의 담당자 정보와 암호화된 사본, 업무 및 열람 이력은 유지한다. 보존 기간과 파기 일정은 팀에서 별도 확정해야 한다.

## 프론트 연동 시 확인할 점

- 위 회원 관리 기능과 `PUT /me/tasks/{taskId}/delegate-permission`은 #78 확장 계약이다. 업무 권한 저장 후 목록을 다시 조회하고 설정 버전이 어긋나면 사용자에게 재확인을 요청한다.
- 카카오 인증 시작과 교환은 같은 HTTPS API 호스트로 요청한다. 두 요청에만 Fetch의 `credentials: "include"` 또는 Axios의 `withCredentials: true`를 적용한다. Swagger UI만으로는 교차 사이트 쿠키 전달을 검증할 수 없다.
