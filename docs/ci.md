# 백엔드 CI

[Backend CI 워크플로](../.github/workflows/ci.yml)는 `main` 대상 PR을 열거나 다시 열 때, PR에 커밋을 추가할 때, `main`에 푸시할 때 실행됩니다. 같은 PR에서 새 실행을 시작하면 이전 실행은 취소됩니다. 일반 작업 브랜치에 푸시만 한 경우에는 실행되지 않습니다.

워크플로가 기본 브랜치에 반영된 뒤에는 GitHub의 **Actions → Backend CI → Run workflow**에서도 브랜치를 선택해 수동 실행할 수 있습니다. 이 작업은 빌드와 테스트만 수행합니다. 배포와 필수 상태 검사 설정은 별도로 관리합니다.

## 실행 환경

- Ubuntu 24.04, Temurin JDK 25, 저장소의 Gradle Wrapper, MySQL 8.4를 사용합니다. 작업 제한 시간은 35분입니다.
- 매 실행마다 빈 `life_kit_test` 데이터베이스를 만들고 임시 사용자로 연결합니다. 저장소 시크릿, 로컬 환경 파일, 운영 DB가 필요하지 않습니다.
- MySQL 시작 전에 관리자와 테스트 계정 비밀번호를 각각 32바이트 난수로 생성하고 즉시 마스킹합니다. Docker에는 환경 변수 이름만 전달합니다. 포크 PR에도 같은 절차를 사용하며, 비밀번호를 로그에 표시하거나 컨테이너 환경 전체를 출력하지 않습니다.
- MySQL 8.4는 러너의 루프백 임시 포트에만 연결합니다. 테스트 계정의 TCP 쿼리가 성공하면 잠금 조회 권한을 부여합니다. 단계 간 출력은 컨테이너 ID와 포트뿐입니다. 빌드 종료 또는 실패 시 해당 컨테이너와 익명 볼륨을 정리합니다.
- `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`는 앱 기동에 사용합니다. 빌드 단계에서 같은 값을 각각 `TEST_DB_URL`, `TEST_DB_USERNAME`, `TEST_DB_PASSWORD`로 전달합니다. 휴대폰 인증 및 회원가입 테스트는 JDBC URL의 DB 이름이 `life_kit_test`일 때만 실행됩니다.
- #75의 잠금 대기 확인을 위해 일회용 MySQL 내부에서만 관리자로 접속해 `lk_ci`에 `performance_schema.data_locks`와 `performance_schema.data_lock_waits`의 SELECT 권한을 추가합니다. 로컬에서 같은 테스트를 실행할 때도 격리된 테스트 계정에만 두 권한을 부여합니다. 조회가 거부되면 워크플로의 GRANT 단계와 실제 테스트 계정을 확인하세요.
- #11의 JWT 설정에 필요한 `LIFE_KIT_JWT_SECRET`은 빌드 단계에서 매번 32바이트 난수로 생성하고 Base64로 인코딩해 로그에서 마스킹합니다. 로컬 재현 시에도 별도 테스트 셸에서 `export LIFE_KIT_JWT_SECRET="$(openssl rand -base64 32)"`로 생성합니다. 배포 키를 재사용하지 않습니다.
- CI 빌드 프로세스와 JDBC 연결 시간대는 UTC입니다. 회원가입 테스트에서 JDBC로 저장한 증표 만료 시각을 JPA가 같은 기준으로 조회해야 합니다. UTC JVM과 `serverTimezone=Asia/Seoul` 조합에서는 첫 가입 요청부터 증표가 거절되는 현상을 확인했습니다.
- Flyway가 `backend/src/main/resources/db/migration`의 정식 스키마를 적용합니다. 빌드가 끝나면 V1~V3 성공과 실패 이력 유무를 확인합니다. `backend/db/pending`의 SQL은 자동 실행하지 않습니다.
- Testcontainers를 사용하는 테스트는 자체 컨테이너에서 참조 테이블을 준비합니다. 공통 워크플로는 Docker 사용 가능 여부를 확인합니다. 실제 문자 발송기나 외부 API 대신 테스트 대역을 사용하세요.
- Gradle 캐시는 `main`에서 갱신하고 PR에서는 읽기만 합니다. Action을 교체할 때는 공식 릴리스의 커밋 SHA와 버전 주석을 함께 갱신하세요.

## 백엔드 B 통합 테스트

- 기본 빌드에서 인계 시작·종료, 멱등성, 문자 예약·재시도, 링크·회원 인증, CORS, 요청 제한, 만료 및 열람 경합 등 19개 클래스 86건을 실행합니다. 이전 브랜치의 소스나 추가 SQL은 필요하지 않습니다.
- Gradle 테스트 JVM을 하나만 실행하고 Spring 컨텍스트를 최대 두 개 캐시합니다. 캐시에서 제거된 컨텍스트가 연결 풀을 닫으면 JDBC Testcontainers가 사용하던 DB를 반환할 수 있습니다. 명시적으로 시작한 컨테이너와 CI 공용 DB는 별도입니다. 메모리가 적은 환경에서는 여러 빌드를 동시에 실행하지 마세요.
- CI는 [Swagger 브라우저 설정](../backend/docs/swagger.md)을 준비하고 아래 빌드에 `-PwithSwaggerBrowser`를 추가합니다. 로컬에서도 같은 옵션을 사용해야 검사 스크립트가 요구하는 브라우저 테스트 1건까지 실행됩니다.
- DEL-04 연결 해제 시 열람 경합 7건, 인계 자동 종료 5건, 목록·상세 이력 각 2건이 기본 빌드에 포함됩니다. CI는 네 클래스의 최소 실행 건수를 각각 검사합니다. 이 16건만 확인하려면 `backend`에서 다음 명령을 실행하세요.

```sh
./gradlew test --tests '*DelegationAccessConcurrencyTest' --tests '*RevocationIntegrationTest' --tests '*ListHistoryTest' --tests '*DetailHistoryTest' --max-workers=1
```

## 회원가입부터 인계 종료까지

[DelegationHandoverFlowTest](../backend/src/test/java/com/lifekit/backend/DelegationHandoverFlowTest.java)는 #78의 시나리오를 기본 테스트로 실행합니다. 별도 브랜치나 `AB_ISOLATED` 설정이 필요하지 않습니다. JDK 25, Docker, 위의 테스트용 JWT 키와 데이터 키를 준비하고 `backend`에서 실행하세요.

```sh
./gradlew test --tests '*DelegationHandoverFlowTest' --max-workers=1
```

1. 두 회원이 가입·로그인한 뒤 대리인 초대 알림과 인증 전 인계 차단을 확인합니다.
2. 대리인 인증 후 업무를 등록하고 인계를 시작합니다. 실제 발송 예약과 토큰 발급을 거치되, 인증번호와 업무 문자는 테스트 코드 안에서만 전달합니다.
3. 담당자가 수락하기 전에는 공유 정보 열람이 차단됩니다. 수락 후에는 공개 항목을 확인하고 업무를 완료합니다.
4. 본인이 발송 상태와 완료 상태를 각각 조회한 뒤 인계를 종료합니다. 같은 링크의 재조회는 `410 ACCESS_ENDED`로 거부되어야 합니다.

MockMvc 요청에는 프론트 출처를 포함해 CORS 응답을 확인합니다. MySQL 8.4는 Testcontainers로 격리합니다. 이 검사는 실제 웹 브라우저나 이동통신망에 연결하지 않습니다.

## 결과 확인

1. PR의 **Checks → Backend build and test**에서 실패한 단계를 확인합니다.
2. **Build and test**에서 실패하면 컴파일 오류와 DB 연결 상태를 먼저 확인합니다. Hibernate가 테이블 누락을 보고하면 해당 기능의 정식 마이그레이션과 테스트 전용 참조 스키마를 확인합니다. 현재 CI는 미병합 기능의 대기 SQL을 대신 적용하지 않습니다.
3. **Verify Flyway migrations**에서 실패하면 해당 DB의 `flyway_schema_history`에서 V1~V3 적용 상태와 실패 이력을 확인합니다.
4. **Verify test execution and summarize results**는 Gradle XML을 집계합니다. 테스트 실패·오류·건너뜀, 보고서 손상, 필수 테스트 누락은 CI 실패로 처리합니다. 클래스별 최소 실행 건수와 함께 회원가입 잠금 경합 및 전체 인계 시나리오가 각각 지정한 클래스에서 성공했는지 확인합니다. 다른 테스트가 실행돼도 해당 시나리오를 대체할 수 없습니다. 클래스를 이동하거나 테스트를 통합할 때는 [검사 스크립트](../.github/scripts/check_tests.py)의 `REQUIRED`와 `REQUIRED_CASES`를 함께 검토하세요.
5. 실행 요약에는 클래스별 건수와 회원가입 잠금 경합 테스트 통과 여부를 표시합니다. 빌드 단계 이후 실패 시 생성된 `backend-test-summary-*` 아티팩트는 7일간 보관합니다. 준비 단계에서 실패하면 요약이 없을 수 있습니다. 예외 원문·표준 출력이 담긴 XML과 HTML은 업로드하지 않습니다.

## 회원가입 잠금 경합 확인

`SignupServiceTest.rejectsProofExpiredDuringSignupLockWait()`는 첫 트랜잭션이 증표를 잠근 동안 두 번째 가입 요청이 대기하도록 합니다. 만료 후 첫 트랜잭션이 롤백되면 두 번째 요청은 400 INVALID_PROOF로 거절돼야 합니다. CI는 다른 가입 테스트로 최소 건수를 채워도 이 메서드가 빠지거나 통과하지 못하면 실패합니다. 메서드명이나 표시 이름을 바꿀 때는 검사 스크립트와 회귀 테스트도 갱신하세요.

요약에서 `Signup lock wait`를 확인하세요. #75 적용 후에는 MySQL에서 잠금 대기를 확인한 뒤 테스트 시계를 변경합니다. 다음 5초 제한 설명은 #75 적용 전 브랜치에 해당합니다. `isBefore(expiry)`에서 실패하면 두 번째 요청이 잠금 쿼리에 도달하기 전에 준비 시간 5초가 지났는지 확인합니다. 이 경우 만료 후 응답 검증까지 도달하지 못합니다. 아래 전체 빌드와 동일한 DB 환경에서 `./gradlew test --tests '*SignupServiceTest.rejectsProofExpiredDuringSignupLockWait' --rerun-tasks`로 개별 재현할 수 있습니다.

## 로컬 재현

JDK 25와 Docker를 준비하고 위 6개 환경변수를 격리된 테스트용 MySQL에 맞춰 설정합니다. 두 JDBC URL에 `serverTimezone=UTC`를 지정하고 아래 명령은 새 터미널에서 실행합니다. 테스트가 데이터를 변경하므로 운영 DB를 사용하지 마세요. 저장소 루트에서 다음 명령을 실행합니다.

**Windows PowerShell**

```powershell
$env:JAVA_TOOL_OPTIONS = "$env:JAVA_TOOL_OPTIONS -Duser.timezone=UTC"
Set-Location backend
.\gradlew.bat --version
.\gradlew.bat build --no-daemon --max-workers=2 --console=plain
```

**Linux 및 macOS**

```bash
export TZ=UTC
cd backend
chmod +x ./gradlew
./gradlew --version
./gradlew build --no-daemon --max-workers=2 --console=plain
```

Python 3.10 이상이 있다면 `backend`에서 `python3 ../.github/scripts/check_tests.py build/test-results/test`로 CI의 집계 기준을 확인할 수 있습니다. 상세 결과는 로컬의 `backend/build/reports/tests/test/index.html`에서 확인하세요.
