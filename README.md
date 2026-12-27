# Life Kit Backend

평소에 맡길 업무와 공개할 생활 정보를 정해 두고, 비상 상황이 생기면 대리인이 인계를 시작합니다. 담당자는 문자로 받은 링크에서 업무를 수락한 뒤 필요한 정보만 확인하고 진행 상황을 남깁니다.

[핵심 기능 평가 시나리오](#핵심-기능-평가-시나리오) · [시스템 아키텍처](docs/architecture.md) · [ERD](docs/erd/README.md) · [Swagger 사용법](backend/docs/swagger.md) · [API 명세](backend/src/main/resources/swagger/openapi.yaml) · [CI 실행 기록](https://github.com/gdg-life-kit/life-kit-backend/actions/workflows/ci.yml)

## AWS 개발 서버에서 시작하기

평소 프론트엔드 연동과 API 확인에는 **AWS 시드니 리전의 개발 서버**를 사용합니다. 로컬 백엔드나 Docker를 실행할 필요가 없습니다.

| 용도 | 주소 |
|---|---|
| API 기본 주소 | `https://life-kit-api.duckdns.org/api/v1` |
| Swagger UI | [API 조회 및 실행](https://life-kit-api.duckdns.org/swagger-ui/index.html) |
| 배포된 OpenAPI 명세 | [JSON 다운로드](https://life-kit-api.duckdns.org/v3/api-docs) |
| 애플리케이션 상태 | [GET /health](https://life-kit-api.duckdns.org/health) |

프론트에서 이미 요청 경로에 `/api/v1`을 붙인다면 서버 주소는 `https://life-kit-api.duckdns.org`까지만 지정하세요. 예를 들어 내 정보 조회의 전체 주소는 `https://life-kit-api.duckdns.org/api/v1/me`입니다.

### Swagger로 로그인 확인하기

1. 상태 확인 주소에서 `{"status":"UP"}`을 확인합니다. 이 응답은 앱이 요청을 받을 수 있다는 뜻입니다. DB 연결과 계정은 다음 단계에서 확인합니다.
2. Swagger UI에서 **AUTH-04**(`POST /auth/login`)를 열고 **Try it out**을 누릅니다. AWS 개발 DB에 등록된 테스트 계정의 전화번호와 비밀번호를 입력한 뒤 **Execute**를 누릅니다.
3. 200 응답의 `accessToken` 값만 **Authorize → Member**에 입력합니다. Swagger가 `Bearer`를 자동으로 붙입니다.
4. `GET /me`를 실행해 200 응답과 본인 정보를 확인합니다. 인증 없이 호출하면 401이 정상입니다.

> Swagger에서 실행한 요청은 AWS 개발 DB에 반영될 수 있습니다. 가상 데이터만 사용하고 계정 정보와 토큰은 저장소나 이슈에 올리지 마세요.

### 발표 시 로컬 서버로 전환하기

실제 인증번호와 업무 요청 문자를 확인하는 시연에서는 발송을 허용한 로컬 서버를 사용합니다. 프론트의 API 주소를 현재 Cloudflare Tunnel 주소로 바꾸고, 시연이 끝나면 위 AWS 주소로 복원합니다. 임시 터널을 다시 시작하면 주소가 바뀔 수 있습니다.

AWS와 로컬은 **별도 DB**를 사용합니다. 계정, 대리인 연결, 업무와 인계 이력은 자동으로 동기화되지 않습니다. 서버 전환 시 기존 토큰을 지우고 대상 서버에 등록된 계정으로 다시 로그인하세요.

## 한 사람이 두 업무를 맡으면 어떻게 될까요?

예를 들어 본인이 **반려동물 돌봄**과 **공과금 납부**를 같은 사람에게 맡겼다고 가정합니다. 돌봄에는 급식 방법을, 납부에는 납부 기한을 공개합니다.

| 사용자 | 할 수 있는 일 | 서버가 확인하는 조건 |
|---|---|---|
| 본인 | 생활 정보 등록, 업무별 공개 항목 설정, 열람 이력 확인 | 본인의 정보와 인계인지 확인 |
| 대리인 | 허용된 업무를 선택해 인계 시작, 진행 현황 확인 | 연결·인증 상태와 해당 연결에 부여한 업무 권한 확인 |
| 담당자 | 업무별 링크에서 요약 확인, 수락·거절, 진행 기록·완료 | 링크에 연결된 업무, 수락 상태, 공유 기한과 접근권 확인 |

인계를 시작하면 업무마다 발송을 한 건씩 예약합니다. 돌봄 링크로 수락해도 공과금 정보는 열리지 않습니다. 납부 문자 발송에 실패하면 그 건만 재시도할 수 있습니다. 본인은 문자 발송 상태와 업무 처리 상태를 따로 확인합니다.

## 핵심 기능 평가 시나리오

[Backend CI #166](https://github.com/gdg-life-kit/life-kit-backend/actions/runs/52108043335)에서 `main` 커밋 [`e4b20e5d`](https://github.com/gdg-life-kit/life-kit-backend/commit/e4b20e5dd2858b080f4aba8cfdbcbc9e955d4582)의 **테스트 1,241건이 통과했습니다. 실패와 건너뜀은 각각 0건입니다.**

### 가입부터 인계 종료까지

[전체 인계 시나리오 테스트](backend/src/test/java/com/lifekit/backend/DelegationHandoverFlowTest.java)는 가상 회원 두 명과 격리된 MySQL을 사용합니다. Spring Security 인증, 문자 발송 예약, 업무별 토큰 발급은 실제 서버 코드를 거칩니다. 외부 문자 전송은 모의 발송기로 대체하므로 AWS 계정이나 실제 수신 번호가 필요하지 않습니다.

| 순서 | 평가자가 확인할 동작 | 기대 결과 |
|---|---|---|
| 1. 대리인 연결 | 본인이 초대하고 대리인이 수락한 뒤, 휴대폰 인증 전에 인계 시작을 요청합니다. | `403`으로 거부하고 인계와 문자 예약을 생성하지 않습니다. 인증을 마치면 연결이 `ACTIVE`로 바뀝니다. |
| 2. 업무 선택 | 본인이 사료 위치를 등록하고 ‘사료 주기’ 업무에 공개합니다. 대리인이 허용된 업무를 선택해 인계를 시작합니다. | 업무 요청 문자가 한 건 예약되고 모의 발송기가 해당 업무의 링크를 받습니다. |
| 3. 수락 전후 비교 | 담당자가 같은 링크로 요청 요약과 상세 정보를 조회하고, 수락 후 상세 정보를 다시 조회합니다. | 요약에는 생활 정보가 없습니다. 상세 조회는 수락 전 `403`, 수락 후 `200`이며 공개한 사료 위치가 표시됩니다. |
| 4. 완료와 종료 구분 | 담당자가 업무를 완료하고 본인이 인계 상세를 확인한 뒤 인계를 종료합니다. | 상세에서 발송 상태 `SENT`와 업무 상태 `COMPLETED`를 따로 확인합니다. 인계 종료 후 기존 링크는 `410 ACCESS_ENDED`를 반환합니다. |

### 권한과 예외 상황

| 평가 항목 | 재현 방법과 기대 결과 | 검증 코드 |
|---|---|---|
| 회원 인증 | 비밀번호를 재설정하면 기존 세션이 무효화됩니다. 카카오 인증 요청의 `state`가 일치하지 않으면 인증을 거부합니다. | [회원 관리](backend/src/test/java/com/lifekit/backend/auth/controller/AccountManagementTest.java) · [카카오](backend/src/test/java/com/lifekit/backend/auth/kakao/controller/KakaoAuthControllerTest.java) |
| 생활 정보 보호 | 업무에 연결된 정보를 변경하면 설정 버전이 증가합니다. 공유 중인 정보의 수정과 업무에서 참조하는 정보의 삭제는 차단합니다. | [생활 정보와 업무 동기화](backend/src/test/java/com/lifekit/backend/life/service/LifeEntryTaskSyncTest.java) |
| 인계 중복 방지 | 같은 본인의 인계를 동시에 시작해도 활성 인계는 한 건만 남습니다. 사본 암호화에 실패하면 부분 저장하지 않습니다. | [인계 시작](backend/src/test/java/com/lifekit/backend/handover/start/service/HandoverStartIntegrationTest.java) |
| 열람 기록 | 담당자에게 해당 업무의 공유 사본만 반환하고 열람할 때마다 기록을 남깁니다. 기록 저장에 실패하면 원문도 반환하지 않습니다. | [공유 정보 조회](backend/src/test/java/com/lifekit/backend/work/service/TaskWorkHttpTest.java) |
| 중복 요청과 요청 제한 | 같은 `Idempotency-Key`로 진행 기록을 동시에 재요청하면 한 번만 저장합니다. 요청 한도를 넘으면 `429`와 `Retry-After` 헤더를 반환합니다. | [멱등성](backend/src/test/java/com/lifekit/backend/idempotency/ProgressIdempotencyIntegrationTest.java) · [요청 제한](backend/src/test/java/com/lifekit/backend/ratelimit/TaskLinkRateIntegrationTest.java) |
| 문자 재시도와 알림 | 일시적 발송 오류는 마지막 재시도까지 실패했을 때 알립니다. 같은 담당자의 두 업무 중 하나만 만료되면 해당 링크와 발송 예약만 중단합니다. | [최종 실패 알림](backend/src/test/java/com/lifekit/backend/notification/SmsFailureNotificationTest.java) · [만료 처리](backend/src/test/java/com/lifekit/backend/expiry/ExpiryDeliveryIntegrationTest.java) |
| 대리인 연결 해제 | 연결을 해제하면 관련 인계가 종료되고 다른 연결의 인계는 유지됩니다. | [연결 해제](backend/src/test/java/com/lifekit/backend/handover/end/RevocationIntegrationTest.java) |

[로컬에서 평가 시나리오 실행하기](#테스트와-배포)

## 시스템 구성

### AWS 개발 서버 배포 아키텍처

[![브라우저는 Vercel에서 화면을 불러오고 EC2의 Caddy를 통해 Spring Boot API를 호출합니다. MySQL 백업은 EC2에서 S3로 전송합니다.](docs/images/deployment.svg)](docs/images/deployment.svg)

- **API 요청** — 브라우저가 개발 서버에 직접 HTTPS로 요청합니다. EC2에서 Caddy가 TLS를 종료하고, Spring Boot와 MySQL은 Docker 내부 네트워크로 통신합니다.
- **외부 연동** — Spring Boot가 카카오 로그인 인가 코드를 교환합니다. SOLAPI 인증번호와 업무 요청 문자는 각각 발송 설정을 켰을 때만 전송됩니다.
- **백업** — EC2의 systemd 타이머가 매일 한국 시간 오전 4시에 백업 작업을 실행합니다. 이 작업이 MySQL 덤프를 압축해 Amazon S3에 업로드합니다.

[배포 구조와 인계 처리 순서](docs/architecture.md) · [EC2 배포 절차](deploy/dev/README.md) · [아이콘 출처 · AWS Architecture Icons](https://aws.amazon.com/architecture/icons/)

| 영역 | 기술과 역할 |
|---|---|
| 애플리케이션 | Java 25 · Spring Boot 4.1.3 · Spring MVC |
| 인증과 정보 보호 | Spring Security · 회원 JWT · 업무별 링크 토큰 · 생활 정보 AES-GCM 암호화 |
| 저장소 | Spring Data JPA · JDBC · MySQL 8.4 · Flyway |
| 검증과 운영 | JUnit · Testcontainers · Playwright · GitHub Actions · Docker Compose · EC2 |

## API 탐색

공통 접두사는 `/api/v1`입니다. [OpenAPI v0.4.0](backend/src/main/resources/swagger/openapi.yaml)에 37개 경로와 46개 작업이 정의되어 있습니다. 상태 확인용 `GET /health`는 별도입니다.

| 기능 | 작업 수 | 대표 경로 |
|---|---:|---|
| 회원·카카오·계정 관리 | 16 | `POST /auth/login`, `POST /auth/kakao/link`, `GET /me` |
| 홈·생활 정보 | 5 | `GET /me/home`, `POST /me/life-entries` |
| 대리인 연결·업무 관리 | 11 | `POST /delegations`, `PUT /me/tasks/{taskId}/delegate-permission` |
| 비상 인계 | 5 | `POST /delegations/{delegationId}/handovers`, `GET /handovers/{handoverId}` |
| 담당자 문자 링크 | 4 | `GET /guest/request`, `POST /guest/request/records` |
| 열람 기록·알림 | 5 | `GET /me/access-logs`, `GET /me/notifications` |

회원 JWT와 담당자 링크 토큰은 각 경로에 맞춰 사용합니다. 인계 시작·종료와 진행 기록 요청에는 `Idempotency-Key`가 필요합니다. 같은 요청을 재시도할 때는 기존 키를 유지합니다. [인증 경계](backend/docs/api-security.md) · [계정 유형별 제한](backend/docs/account-management.md) · [업무 권한 설정](backend/docs/task-permission-frontend.md)

## 백엔드 개발용 로컬 실행

Docker Compose v2 이상과 Linux 컨테이너를 사용합니다. 아래 명령은 저장소 루트에서 실행합니다. Docker 빌드에는 호스트 JDK가 필요하지 않습니다.

1. **처음 실행할 때만** [환경변수 예시](.env.example)를 `.env`로 복사합니다. 기존 파일과 DB를 사용하는 경우 기존 키를 보존하세요.

   ```powershell
   if (!(Test-Path .env)) { Copy-Item .env.example .env }
   ```

   macOS와 Linux에서는 `cp -n .env.example .env`를 사용합니다.

2. 아래 다섯 값을 각각 독립적으로 생성해 로컬 파일에만 저장합니다. [키 생성과 포트 설정](docs/docker/README.md)을 참고하세요.

   | 변수 | 필요한 값 |
   |---|---|
   | `DB_PASSWORD`, `MYSQL_ROOT_PASSWORD` | 서로 다른 개발용 비밀번호 |
   | `AUTH_OTP_SECRET` | 인증번호 검증용 임의 문자열 32자 이상 |
   | `LIFE_KIT_JWT_SECRET` | 32바이트 이상의 난수를 표준 Base64로 인코딩한 값 |
   | `LIFE_KIT_DATA_KEY` | 정확히 32바이트인 난수를 표준 Base64로 인코딩한 값. 기존 암호문 복구에 필요 |

3. 환경변수 값을 출력하지 않고 설정을 검사한 뒤 앱과 DB를 시작합니다.

   ```sh
   docker compose config --quiet
   docker compose up -d --build
   docker compose ps
   ```

4. 앱 초기화 후 [상태 확인](http://localhost:8080/health)에서 `{"status":"UP"}`을 확인하고 [로컬 Swagger UI](http://localhost:8080/swagger-ui/index.html)를 엽니다. 인증 없이 `GET /api/v1/me`를 호출하면 401이 정상입니다. 종료할 때는 `docker compose stop`으로 DB 볼륨을 유지합니다.

> 기본 `local` 프로필은 실제 문자를 보내지 않으며 인증번호도 출력하지 않습니다. 가입·로그인 재현은 [격리된 인증 테스트 절차](docs/docker/README.md)와 [테스트용 Compose 설정](compose.auth-test.yaml)을 사용하세요. 고정 인증번호 환경은 외부에 공개하지 마세요.

## 테스트와 배포

로컬에서는 [CI 실행 환경](docs/ci.md)에 따라 JDK 25, Docker, 테스트 전용 키와 DB를 준비합니다. Windows PowerShell에서 첫 번째 `test` 명령으로 전체 인계 흐름을, 두 번째 명령으로 열람 경합·중복 요청·만료 처리를 검증합니다. macOS와 Linux에서는 `./gradlew`를 사용합니다.

```powershell
cd backend
.\gradlew.bat --version
.\gradlew.bat test --tests "*DelegationHandoverFlowTest" --max-workers=1
.\gradlew.bat test --tests "*AccessConcurrencyIntegrationTest" --tests "*ProgressIdempotencyIntegrationTest" --tests "*ExpiryDeliveryIntegrationTest" --max-workers=1
```

전체 빌드는 `.\gradlew.bat build`로 실행합니다. CI의 브라우저 검사까지 재현하려면 [Swagger 테스트 환경](backend/docs/swagger.md)을 준비하고 `-PwithSwaggerBrowser`를 추가합니다.

- [스키마 변경 이력](backend/src/main/resources/db/migration) · [공유 정보 열람 경합 테스트](backend/docs/access-concurrency.md) · [대리인 연결 해제](backend/docs/delegation-revocation.md)
- [EC2 구성](deploy/dev/EC2.md) · [HTTPS 배포·검증·롤백](deploy/dev/README.md) · [CORS](docs/cors.md) · [문자 발송 정책](backend/docs/solapi.md)

GitHub Actions는 빌드와 테스트를 수행합니다. AWS 배포는 별도로 진행하므로 `main`과 개발 서버의 API가 다를 수 있습니다. 프론트 연동 시에는 상단의 배포된 OpenAPI 명세를 기준으로 확인하세요.
