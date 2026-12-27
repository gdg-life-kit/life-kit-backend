# Life Kit Backend

평소에 맡길 업무와 공개할 생활 정보를 정해 두고, 비상 상황이 생기면 대리인이 인계를 시작합니다. 담당자는 문자로 받은 링크에서 업무를 수락한 뒤 필요한 정보만 확인하고 진행 상황을 남깁니다.

[시스템 아키텍처](docs/architecture.md) · [ERD](docs/erd/README.md) · [Swagger 사용법](backend/docs/swagger.md) · [API 명세](backend/src/main/resources/swagger/openapi.yaml) · [개발 서버 Swagger UI](https://life-kit-api.duckdns.org/swagger-ui/index.html) · [CI 실행 기록](https://github.com/gdg-life-kit/life-kit-backend/actions/workflows/ci.yml)

## 한 사람이 두 업무를 맡으면 어떻게 될까요?

예를 들어 본인이 **반려동물 돌봄**과 **공과금 납부**를 같은 사람에게 맡겼다고 가정합니다. 돌봄에는 급식 방법을, 납부에는 납부 기한을 공개합니다.

| 사용자 | 할 수 있는 일 | 서버가 확인하는 조건 |
|---|---|---|
| 본인 | 생활 정보 등록, 업무별 공개 항목 설정, 열람 이력 확인 | 본인의 정보와 인계인지 확인 |
| 대리인 | 허용된 업무를 선택해 인계 시작, 진행 현황 확인 | 연결·인증 상태와 해당 연결에 부여한 업무 권한 확인 |
| 담당자 | 업무별 링크에서 요약 확인, 수락·거절, 진행 기록·완료 | 링크에 연결된 업무, 수락 상태, 공유 기한과 접근권 확인 |

인계를 시작하면 업무마다 발송을 한 건씩 예약합니다. 돌봄 링크로 수락해도 공과금 정보는 열리지 않습니다. 납부 문자 발송에 실패하면 그 건만 재시도할 수 있습니다. 본인은 문자 발송 상태와 업무 처리 상태를 따로 확인합니다.

## 시스템 구성

```mermaid
flowchart LR
    Web["본인 · 대리인 웹"] -->|HTTPS| Proxy["Caddy"]
    Guest["담당자 모바일 웹"] -->|HTTPS| Proxy
    Proxy --> App["Spring Boot API"]
    App --> DB[("MySQL 8.4")]
    App -->|인가 코드 교환| Kakao["카카오"]
    App -->|발송 활성화 시| SMS["SOLAPI"]
    SMS -.->|업무별 문자 링크| Guest
```

AWS 개발 서버에서 Caddy가 HTTPS 요청을 받아 앱으로 전달합니다. API와 예약 작업은 같은 Spring Boot 프로세스에서 실행됩니다. 문자 발송은 별도 설정이 필요합니다. [배포 구조와 인계 처리 순서](docs/architecture.md)에서 요청별 인증, DB 트랜잭션, 실패 처리를 확인할 수 있습니다.

| 영역 | 기술과 역할 |
|---|---|
| 애플리케이션 | Java 25 · Spring Boot 4.1.3 · Spring MVC |
| 인증과 정보 보호 | Spring Security · 회원 JWT · 업무별 링크 토큰 · 생활 정보 AES-GCM 암호화 |
| 저장소 | Spring Data JPA · JDBC · MySQL 8.4 · Flyway |
| 검증과 운영 | JUnit · Testcontainers · Playwright · GitHub Actions · Docker Compose · EC2 |

## 로컬 실행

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

## 테스트와 배포

[Backend CI #154](https://github.com/gdg-life-kit/life-kit-backend/actions/runs/52065978354)에서 `45df31e6` 기준 **1,240건 통과, 실패 0건, 건너뜀 0건**을 확인했습니다. 자동 테스트에서는 가상 데이터와 모의 발송기를 사용합니다.

로컬에서는 [CI 실행 환경](docs/ci.md)에 따라 JDK 25, Docker, 테스트 전용 키와 DB를 준비합니다. 아래는 Windows PowerShell에서 핵심 통합 테스트를 선택해 실행하는 예입니다. macOS와 Linux에서는 `./gradlew`를 사용합니다.

```powershell
cd backend
.\gradlew.bat --version
.\gradlew.bat test --tests "*AccessConcurrencyIntegrationTest" --tests "*ProgressIdempotencyIntegrationTest" --tests "*ExpiryDeliveryIntegrationTest" --max-workers=1
```

전체 빌드는 `.\gradlew.bat build`로 실행합니다. CI의 브라우저 검사까지 재현하려면 [Swagger 테스트 환경](backend/docs/swagger.md)을 준비하고 `-PwithSwaggerBrowser`를 추가합니다.

- [스키마 변경 이력](backend/src/main/resources/db/migration) · [공유 정보 열람 경합 테스트](backend/docs/access-concurrency.md) · [대리인 연결 해제](backend/docs/delegation-revocation.md)
- [EC2 구성](deploy/dev/EC2.md) · [HTTPS 배포·검증·롤백](deploy/dev/README.md) · [CORS](docs/cors.md) · [문자 발송 정책](backend/docs/solapi.md)

GitHub Actions는 빌드와 테스트를 수행합니다. 개발 서버 배포는 별도 절차이며, 배포 환경의 문자 발송과 만료 스케줄러 활성화 여부는 실행 설정에 따라 달라집니다.
