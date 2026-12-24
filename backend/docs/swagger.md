# Life Kit Swagger UI

`local` 또는 `dev` 프로필 하나만 활성화하면 문서를 조회할 수 있다. 기본 프로필, 운영 프로필, 둘 이상의 프로필을 함께 쓰는 환경에서는 문서 라우트와 문서용 보안 체인을 등록하지 않는다.

| 용도 | GET 경로 |
|---|---|
| Swagger UI | `/swagger-ui.html` → `/swagger-ui/index.html` |
| OpenAPI JSON | `/v3/api-docs` |
| OpenAPI YAML | `/v3/api-docs.yaml` |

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

## 일반 회원 로그인 확인 (AUTH-04)

- 기존 테스트 계정이 없다면 격리된 local 환경에서 인증 설정을 준비하고 AUTH-01 → AUTH-02 → AUTH-03 순으로 가입한다. dev에서는 휴대폰 인증을 사용할 수 없다.
- 회원 인증 → AUTH-04 → Try it out에서 예시를 가입한 테스트 계정의 번호와 비밀번호로 바꿔 Execute를 누른다. 로그인 요청에는 Bearer가 필요 없다.
- 200 응답에는 `accessToken`, `expiresAt`, `member`가 포함된다. 마스킹된 번호와 회원 정보를 확인한 뒤 토큰 값만 Authorize → Member에 입력한다. 로그인만으로 Swagger UI에 자동 등록되지 않는다.
- 400은 입력 형식, 401은 계정 정보, 429는 요청 횟수를 확인한다. 같은 번호의 성공과 실패를 모두 집계하므로 429가 발생하면 재시도를 멈추고 제한 구간이 끝난 뒤 다시 시도한다.

## 명세와 배포 상태

`src/main/resources/swagger/openapi.yaml`이 JSON과 YAML의 공통 원본이다. API v0.4 계약에 맞춰 36개 작업을 제공하며, 컨트롤러에서 자동 생성하지 않는다. 새 API와 응답 형식 변경 시 명세와 테스트를 함께 갱신한다. #1의 기존 v0.2 문서를 별도 원본으로 병행 관리하지 않도록 병합 전 경로를 조율한다.

미병합 기능도 표시된다. 현재 main의 휴대폰 인증은 local에서만 동작한다. 회원 로그인과 JWT 발급은 #11에 포함됐다. 보호 API의 회원 JWT 검증은 #15와 #74, 문자 링크 인증은 #30과 #74 및 각 업무 API가 필요하다. 문서 접근 허용은 API 인증·권한 정책을 변경하지 않는다. 실제 호출 가능 여부는 배포된 서버에서 별도 확인한다.

## 검증

```powershell
.\gradlew.bat test --tests '*Swagger*Test'
.\gradlew.bat clean build --max-workers=2 --console=plain
```

로그인 통합 테스트와 전체 빌드는 [CI 가이드](../../docs/ci.md)의 일회용 MySQL 및 JWT 환경을 사용한다. TEST_DB_URL이 life_kit_test를 가리키지 않으면 로그인 통합 테스트가 건너뛰어질 수 있으므로 실행 건수를 확인한다. 배포 후 문서의 36개 작업, 두 인증 방식과 허용된 프로필을 확인한다. 실제 JWT·문자 링크의 유효성은 선행 PR을 포함한 환경에서 확인한다.
