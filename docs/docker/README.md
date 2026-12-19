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
4. `docker compose config --quiet`로 설정을 검사합니다. 셸에 같은 이름의 환경변수가 있으면 파일보다 우선합니다. 실제 값이 들어 있는 `.env`와 설정 전체 출력은 공유하지 않습니다.

| 변수 | 기본값 | 용도 |
|---|---|---|
| DB_NAME | life_kit | 초기화할 개발 DB |
| DB_USERNAME | lifekit | 애플리케이션 계정 |
| DB_PORT | 3307 | 호스트 전용 MySQL 포트 |
| APP_PORT | 8080 | 호스트 전용 HTTP 포트 |

두 포트는 127.0.0.1에만 공개됩니다. 기존 로컬 MySQL의 3306 포트는 그대로 사용할 수 있습니다.

## 백엔드와 MySQL 함께 실행하기

```sh
docker compose up -d --build
docker compose ps
docker compose logs --tail 100 backend
```

MySQL 8.4에서 애플리케이션 계정의 쿼리가 성공하면 백엔드가 시작됩니다. Java 25 빌드 단계에서 Gradle Wrapper로 `bootJar`를 만들고 실행 이미지에는 JRE와 JAR만 넣습니다. 이미지 빌드와 테스트는 별도로 실행합니다.

백엔드는 컨테이너 내부에서 `mysql:3306`을 사용합니다. 로컬 DB 설정 유입을 막기 위해 리소스 루트의 `application*.yaml`, `application*.yml`, `application*.properties`는 기본적으로 이미지에서 제외합니다. 예외로 공통 기본값 전용 `application-common.yaml`은 포함하고 Compose에서 선택적으로 불러옵니다. 개인 환경값은 이 파일에 넣지 않습니다. DB 접속 정보 등은 Compose의 백엔드 환경변수로 전달합니다. 추후 인증·암호화 기능 병합 시 해당 기능의 필수 환경변수도 추가해야 합니다.

로그에서 `Started BackendApplication`과 Flyway 초기화 결과를 확인합니다. `docker compose ps`에서 백엔드가 실행 중이어도 Spring 초기화에는 시간이 걸립니다. 초기 프로젝트의 경우 `curl -i -H "Accept: application/json" http://127.0.0.1:8080/` 요청에 Spring Security가 401을 반환할 수 있습니다. Windows PowerShell에서는 `curl.exe`를 사용합니다.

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

DB_PORT 또는 DB_NAME을 변경했다면 JDBC URL에도 반영합니다. 전체 실행으로 돌아갈 때는 같은 포트의 IntelliJ 서버를 먼저 중지합니다.

### 로컬 휴대폰 인증 (#7 반영 후)

`docker compose up -d --wait mysql`로 DB만 시작합니다. IntelliJ에서는 local 프로필만 활성화하고 `SERVER_ADDRESS=127.0.0.1`로 바인딩합니다. 실행 구성에 `AUTH_OTP_SECRET`, `AUTH_LOCAL_TEST_ENABLED=true`, `AUTH_LOCAL_TEST_PHONE`, `AUTH_LOCAL_TEST_CODE`를 지정합니다. 테스트 전용 번호와 코드는 개인 실행 구성에서 관리하고 공유하지 않습니다. 컨테이너에 로컬 인증 설정을 전달하지 않습니다.

## 테스트 및 종료

개발 DB와 분리하려면 루트에서 `.env.example`을 `.env.test`로 복사한 뒤 DB_NAME을 life_kit_test, DB_PORT를 3308, DB_USERNAME을 lifekit_test로 바꾸고 두 암호를 테스트 전용으로 설정합니다. 새 PowerShell에서 실행합니다. 아래 예시는 영문·숫자 암호를 사용합니다. Compose 프로젝트 이름을 분리해 테스트용 볼륨만 사용합니다.

```powershell
$config = Get-Content .env.test -Raw | ConvertFrom-StringData
if ($config.DB_NAME -ne 'life_kit_test' -or $config.DB_PORT -ne '3308') { throw '테스트 DB 설정을 확인하세요.' }
docker compose -p life-kit-test --env-file .env.test up -d --wait mysql
if ($LASTEXITCODE) { throw '테스트 DB 시작 실패' }
$env:TEST_DB_URL = 'jdbc:mysql://127.0.0.1:3308/life_kit_test'
$env:TEST_DB_USERNAME = $config.DB_USERNAME
$env:TEST_DB_PASSWORD = $config.DB_PASSWORD
$env:SPRING_DATASOURCE_URL = $env:TEST_DB_URL
$env:SPRING_DATASOURCE_USERNAME = $env:TEST_DB_USERNAME
$env:SPRING_DATASOURCE_PASSWORD = $env:TEST_DB_PASSWORD
$env:SPRING_JPA_HIBERNATE_DDL_AUTO = 'none'
Set-Location backend
.\gradlew.bat build
Set-Location ..
docker compose -p life-kit-test --env-file .env.test down
```

macOS/Linux에서는 같은 환경변수를 설정하고 `backend`에서 `./gradlew build`를 실행합니다. Flyway SQL은 `backend/src/main/resources/db/migration`에 포함된 버전만 적용됩니다. 최초 브랜치에 SQL이 없다면 이력 테이블이 비어 있어도 정상입니다.

인증·생활 정보·카카오 기능을 병합할 때는 해당 브랜치의 필수 환경변수와 Flyway 버전을 대조합니다. `flyway_schema_history`에서 성공 여부를 확인하고 회원·인증 테스트가 건너뛰어지지 않았는지 Gradle 보고서를 확인합니다.

- 종료할 때는 `docker compose down`을 사용합니다. 다음 실행에서도 `mysql-data` 볼륨을 재사용합니다.
- `down -v`는 DB 볼륨까지 삭제하므로 일반 종료에 사용하지 않습니다.
- 기존 볼륨의 계정과 암호는 `.env` 수정만으로 바뀌지 않습니다. 인증 오류 시 최초 초기화에 사용한 설정과 셸 환경변수를 확인합니다.
- 포트가 사용 중이면 `.env`에서 호스트 포트를 바꾼 뒤 다시 실행합니다. 컨테이너 내부 포트는 변경하지 않습니다.
