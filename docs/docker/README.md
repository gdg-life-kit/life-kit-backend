# Life Kit 로컬 Docker 환경

Docker Desktop을 Linux 컨테이너 모드로 실행합니다. 아래 명령은 Git 루트에서 실행합니다.
전체 실행에는 Docker Compose v2 이상이 필요합니다. IntelliJ에서 서버를 직접 실행하거나 Gradle 테스트를 돌릴 때는 JDK 25도 필요합니다.

## 처음 설정하기

1. `docker version`에서 Server 정보를 확인하고 `docker compose version`으로 Compose 설치를 확인합니다.
2. 루트에 `.env`가 없을 때만 `.env.example`을 복사합니다. PowerShell에서는 다음 명령을 사용합니다.

   ```powershell
   if (!(Test-Path .env)) { Copy-Item .env.example .env }
   ```

3. `.env`의 `DB_PASSWORD`와 `MYSQL_ROOT_PASSWORD`에 서로 다른 개발용 임의 암호를 넣습니다. 비밀번호 관리자로 생성한 영문·숫자 조합을 권장합니다. root 계정은 초기화에만 사용하며 백엔드에는 전달하지 않습니다.
4. `AUTH_OTP_SECRET`에 32자 이상의 독립적인 무작위 문자열을 설정합니다. 기존 `.env` 사용자도 이 항목을 추가하세요. Compose는 빈 값, 인증 서비스는 32자 미만을 거부합니다. MySQL만 실행할 때도 Compose가 전체 파일을 해석하므로 값이 필요합니다.
5. 기존 `.env`와 테스트용 파일에도 `LIFE_KIT_JWT_SECRET`을 추가합니다. OTP와 별도로 생성한 32바이트 이상의 난수를 표준 Base64로 인코딩해 한 줄로 저장합니다. 예를 들어 비공개 로컬 터미널에서 `openssl rand -base64 32`로 생성할 수 있습니다. 키를 바꾸면 이전 JWT를 검증할 수 없습니다. 개발 서버의 키를 재사용하지 마세요.
6. 기존 파일을 포함해 로컬 환경마다 `LIFE_KIT_DATA_KEY`를 설정합니다. 생활 정보 암호화용으로 `openssl rand -base64 32`를 별도로 한 번 실행해 정확히 32바이트의 난수를 표준 Base64 한 줄로 저장합니다. OTP·JWT 키와 분리하고 같은 DB를 사용하는 Docker와 IntelliJ는 같은 데이터 키를 사용합니다. 기존 암호문이 있다면 최초 암호화에 사용한 키를 복원하세요. 키를 잃으면 DB 백업만으로는 복호화할 수 없습니다.
7. JWT 키 또는 데이터 키가 비어 있으면 Compose 설정 검사가 실패합니다. Compose는 형식과 길이를 검사하지 않습니다. JWT는 앱 기동 시, 데이터 키는 #19의 LifeEncryptionService가 포함된 앱에서 초기화할 때 검사합니다. `docker compose config --quiet`로 설정을 검사합니다. 셸에 같은 이름의 환경변수가 있으면 파일보다 우선합니다. 실제 값이 들어 있는 `.env`와 설정 전체 출력은 공유하지 않습니다.

| 변수 | 기본값 | 용도 |
|---|---|---|
| DB_NAME | life_kit | 초기화할 개발 DB |
| DB_USERNAME | lifekit | 애플리케이션 계정 |
| DB_PORT | 3307 | 호스트 전용 MySQL 포트 |
| APP_PORT | 8080 | 호스트 전용 HTTP 포트 |
| LIFE_KIT_TERMS_VERSION | local-terms-v1 | 가입 시 저장하는 개발용 이용약관 버전 |
| LIFE_KIT_PRIVACY_VERSION | local-privacy-v1 | 가입 시 저장하는 개발용 개인정보 처리방침 버전 |

두 포트는 127.0.0.1에만 공개됩니다. 기존 로컬 MySQL의 3306 포트는 그대로 사용할 수 있습니다.

## 백엔드와 MySQL 함께 실행하기

```sh
docker compose up -d --build
docker compose ps
docker compose logs --tail 100 backend
```

MySQL 8.4에서 애플리케이션 계정의 쿼리가 성공하면 백엔드가 시작됩니다. 새 볼륨을 초기화할 때는 처음 3분간의 실패를 재시도 횟수에 포함하지 않습니다. Java 25 빌드 단계에서 Gradle Wrapper로 `bootJar`를 만들고 실행 이미지에는 JRE와 JAR만 넣습니다. 이미지 빌드와 테스트는 별도로 실행합니다.

백엔드는 컨테이너 내부에서 `mysql:3306`을 사용합니다. 로컬 DB 설정 유입을 막기 위해 리소스 루트의 `application*.yaml`, `application*.yml`, `application*.properties`는 기본적으로 이미지에서 제외합니다. 예외로 공통 기본값 전용 `application-common.yaml`은 포함하고 Compose에서 선택적으로 불러옵니다. 개인 환경값은 이 파일에 넣지 않습니다. DB 접속 정보 등은 Compose의 백엔드 환경변수로 전달합니다. 약관 버전은 각각 30자 이내로 지정합니다. 기본값은 로컬 테스트 전용입니다.

로그에서 `Started BackendApplication`과 Flyway 초기화 결과를 확인합니다. `docker compose ps`에서 백엔드가 실행 중이어도 Spring 초기화에는 시간이 걸립니다. 빈 DB에는 [Flyway V1~V18](../erd/README.md)이 적용됩니다. 일반 실행은 local 프로필에서 고정 인증번호를 끄며 대체 발송기는 문자를 보내거나 인증번호를 출력하지 않습니다.

## IntelliJ에서 서버 실행하기

```sh
docker compose stop backend
docker compose up -d --wait mysql
```

IntelliJ의 BackendApplication 실행 구성에 아래 환경변수를 지정합니다. Compose의 `.env`는 IntelliJ에 자동 적용되지 않습니다. 기존 로컬 DB를 계속 사용하려면 별도 실행 구성을 복사해 사용합니다.

| 환경변수 | 지정할 값 |
|---|---|
| SPRING_DATASOURCE_URL | 기본값 기준 `jdbc:mysql://127.0.0.1:3307/life_kit` |
| SPRING_DATASOURCE_USERNAME | DB_USERNAME 값 |
| SPRING_DATASOURCE_PASSWORD | DB_PASSWORD 값 |
| SPRING_JPA_HIBERNATE_DDL_AUTO | `none` |
| LIFE_KIT_JWT_SECRET | 로컬 `.env`의 JWT 키 |
| LIFE_KIT_DATA_KEY | 로컬 `.env`의 생활 정보 암호화 키 |

DB_PORT 또는 DB_NAME을 변경했다면 JDBC URL에도 반영합니다. 전체 실행으로 돌아갈 때는 같은 포트의 IntelliJ 서버를 먼저 중지합니다.

### IntelliJ에서 가입 검증

`local` 프로필만 활성화하고 `SERVER_ADDRESS=127.0.0.1`로 바인딩합니다. 위 표의 두 약관 버전과 `AUTH_OTP_SECRET`을 실행 구성에도 지정합니다. 고정 인증번호가 필요할 때만 `AUTH_LOCAL_TEST_ENABLED=true`, `AUTH_LOCAL_TEST_PHONE`, `AUTH_LOCAL_TEST_CODE`를 추가합니다.

## Docker에서 인증·가입·로그인 검증하기 (API v0.4)

Compose의 `!reset`을 지원하는 버전(2.24.4 이상 권장)을 사용합니다. 테스트 구성은 백엔드의 호스트 포트를 제거하고 서버를 컨테이너의 127.0.0.1에 바인딩합니다. Python 3.13 테스트 컨테이너가 백엔드와 네트워크를 공유해 이 주소에 접근합니다. 실제 문자는 발송되지 않습니다.

새 PowerShell에서 루트의 `.env.example`을 별도의 `.env.auth`로 복사한 뒤 테스트 전용 암호 두 개와 OTP 비밀값, JWT 키와 데이터 키를 각각 채웁니다. `DB_PORT`는 사용하지 않는 포트로 바꾸고 `AUTH_LOCAL_TEST_PHONE`에는 010으로 시작하는 11자리 가상 번호, `AUTH_LOCAL_TEST_CODE`에는 6자리 숫자를 지정합니다. 실제 연락처는 사용하지 않습니다.

```powershell
$project = 'lk-auth-' + [guid]::NewGuid().ToString('N')
$dc = @('compose', '-p', $project, '--env-file', '.env.auth', '-f', 'compose.yaml', '-f', 'compose.auth-test.yaml')
docker @dc config --quiet
if ($LASTEXITCODE) { throw '테스트 설정을 확인하세요.' }
try {
    docker @dc up -d --build --wait backend
    if ($LASTEXITCODE) { throw '백엔드 시작 실패' }
    docker @dc run --rm --no-deps auth-check
    if ($LASTEXITCODE) { throw '가입·로그인 검증 실패' }
} finally {
    # 이번 검증을 위해 만든 임시 프로젝트와 볼륨만 삭제합니다.
    docker @dc down -v
}
```

매번 빈 DB로 시작하세요. 검증 결과에는 경로와 상태 코드, 오류 코드만 표시하고 응답 본문과 인증 정보는 출력하지 않습니다.

1. AUTH-01~03에서 인증 요청(202), 확인(200), 가입(201)과 증표 재사용 거부(400 INVALID_PROOF)를 확인합니다.
2. AUTH-04에서 가입한 회원으로 로그인(200)하고 회원 정보, 마스킹된 번호, JWT 형식, 만료 시각을 확인합니다. JWT 서명 키는 백엔드에만 전달하고 서명 검증은 Gradle의 LoginControllerTest에서 수행합니다.
3. 입력 누락(400), 잘못된 암호(401)와 같은 번호의 여섯 번째 유효 형식 요청 제한(429)을 확인합니다. 로그인 성공도 횟수에 포함됩니다.
4. 재발급 제한이 끝나도록 61초 기다린 뒤 새 증표로 같은 번호의 중복 가입 거부(409 PHONE_IN_USE)를 확인합니다.

## 테스트 및 종료

루트의 `.env.example`을 `.env.test`로 복사해 DB_NAME은 life_kit_test, DB_PORT는 3308, DB_USERNAME은 lifekit_test로 지정합니다. 두 암호와 AUTH_OTP_SECRET, LIFE_KIT_JWT_SECRET, LIFE_KIT_DATA_KEY는 테스트 전용 값을 채웁니다. 아래 예시는 영문·숫자 암호를 사용합니다.

#75의 회원가입 동시성 검증에는 MySQL 잠금 대기 정보가 필요합니다. 아래 명령은 다른 DB 설정이나 SPRING_DATASOURCE 환경변수가 없는 새 PowerShell에서 일회용 프로젝트를 만들고 테스트 계정에 두 테이블의 조회 권한만 추가합니다. 기존 개발 DB에는 적용하지 않습니다.

```powershell
# 인증용 컨테이너의 고정 인증번호 설정은 Gradle 테스트에 전달하지 않습니다.
if ($env:AUTH_LOCAL_TEST_ENABLED -eq 'true') { throw '고정 인증 모드가 없는 새 PowerShell을 사용하세요.' }
$config = Get-Content .env.test -Raw | ConvertFrom-StringData
if ($config.DB_NAME -ne 'life_kit_test' -or $config.DB_PORT -ne '3308' -or $config.DB_USERNAME -ne 'lifekit_test') { throw '테스트 DB 설정을 확인하세요.' }
$project = 'lk-test-' + [guid]::NewGuid().ToString('N')
$dc = @('compose', '-p', $project, '--env-file', '.env.test', '-f', 'compose.yaml')
try {
    docker @dc up -d --wait mysql
    if ($LASTEXITCODE) { throw '테스트 DB 시작 실패' }
@'
GRANT SELECT ON performance_schema.data_locks TO 'lifekit_test'@'%';
GRANT SELECT ON performance_schema.data_lock_waits TO 'lifekit_test'@'%';
'@ | docker @dc exec -T mysql sh -ec 'MYSQL_PWD=$MYSQL_ROOT_PASSWORD mysql --protocol=socket -uroot'
if ($LASTEXITCODE) { throw '잠금 조회 권한 설정 실패' }
    $env:TEST_DB_URL = 'jdbc:mysql://127.0.0.1:3308/life_kit_test?serverTimezone=UTC&allowPublicKeyRetrieval=true&useSSL=false'
    $env:TEST_DB_USERNAME = $config.DB_USERNAME
    $env:TEST_DB_PASSWORD = $config.DB_PASSWORD
    $env:DB_URL = $env:TEST_DB_URL
    $env:DB_USERNAME = $config.DB_USERNAME
    $env:DB_PASSWORD = $config.DB_PASSWORD
    $env:LIFE_KIT_JWT_SECRET = $config.LIFE_KIT_JWT_SECRET
    $env:LIFE_KIT_DATA_KEY = $config.LIFE_KIT_DATA_KEY
    $env:JAVA_TOOL_OPTIONS = '-Duser.timezone=UTC'
    Push-Location backend
    try {
        .\gradlew.bat clean build --max-workers=2 --console=plain
        if ($LASTEXITCODE) { throw '빌드 실패' }
    } finally { Pop-Location }
} finally {
    docker @dc down -v
}
```

macOS/Linux에서는 같은 테스트 계정 권한과 환경변수를 설정하고 `backend`에서 `./gradlew build`를 실행합니다. Flyway SQL은 `backend/src/main/resources/db/migration`에 포함된 버전만 적용됩니다. 현재 기준은 V1 회원, V2 인증, V3 약관 동의입니다. 인증과 가입 통합 테스트는 `TEST_DB_URL`의 DB 이름이 `life_kit_test`일 때만 실행됩니다.

생활 정보·카카오 기능을 병합할 때는 해당 브랜치의 필수 환경변수와 Flyway 버전을 대조합니다. `flyway_schema_history`에서 성공 여부를 확인하고 회원·인증 테스트가 건너뛰어지지 않았는지 Gradle 보고서를 확인합니다.

- 종료할 때는 `docker compose down`을 사용합니다. 다음 실행에서도 `mysql-data` 볼륨을 재사용합니다.
- `down -v`는 DB 볼륨까지 삭제하므로 일반 종료에 사용하지 않습니다.
- 기존 볼륨의 계정과 암호는 `.env` 수정만으로 바뀌지 않습니다. 인증 오류 시 최초 초기화에 사용한 설정과 셸 환경변수를 확인합니다.
- 포트가 사용 중이면 `.env`에서 호스트 포트를 바꾼 뒤 다시 실행합니다. 컨테이너 내부 포트는 변경하지 않습니다.
