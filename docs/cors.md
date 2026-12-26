# 프론트엔드 CORS 연동

API v0.4.0 기준으로 Spring Security에서 `/api/v1/**`의 교차 출처 요청을 처리한다. API 접근 권한과 CSRF 검사는 기존 보안 설정을 따른다. 사전 요청이 성공해도 해당 API의 구현이나 인증이 완료됐다는 의미는 아니다.

## 호출 방식

- 직접 호출 시 프론트의 API 기본 주소를 HTTPS 백엔드 주소에 `/api/v1`을 한 번 붙여 구성한다. 로컬 백엔드 예시는 `http://localhost:8080/api/v1`이다.
- 동일 출처 프록시를 쓸 때는 프론트의 `/api/v1/**` 요청이 백엔드로 전달되도록 Vercel rewrite를 구성한 뒤 상대 경로를 사용한다. 이 저장소에서는 Vercel 설정을 변경하지 않는다.
- 일반 회원 JWT 및 문자 링크 토큰은 각 API의 `Authorization` 헤더로 전달한다. 교차 출처에서 쿠키를 포함하는 옵션은 일반 API에 사용하지 않는다.
- 카카오 로그인은 동일 출처 프록시를 권장한다. 직접 호출하는 경우 인증 시작과 코드 교환 모두 브라우저에서 `credentials: "include"`를 사용한다. Axios는 두 요청에만 `withCredentials: true`를 사용한다. 인증 시작과 콜백은 같은 프론트 사이트에서 처리하고, 시작과 교환 요청은 같은 HTTPS API 호스트로 보낸다.

## 재요청 대기 시간

허용된 출처에서는 `/api/v1/**` 응답에 서버가 보낸 `Retry-After`를 읽을 수 있다. Fetch는 `response.headers.get("Retry-After")`, Axios는 `error.response?.headers?.["retry-after"]`로 확인한다.

AUTH-01의 429·발송 실패 503, HAND-02와 LINK-01·02·04의 429에서는 남은 초를 사용한다. 0초도 유효하며, 헤더가 없는 응답에 CORS 설정이 대기 시간을 생성하지 않는다. 쓰기 요청은 자동 재전송하지 않는다.

## 백엔드 환경변수

| 변수 | 기본값 | 설정 방법 |
|---|---|---|
| `CORS_ALLOWED_ORIGINS` | `https://life-kit-front.vercel.app` | 허용할 프론트 출처 전체를 쉼표로 구분한다. 직접 지정하면 기본값을 대체한다. |
| `CORS_MAX_AGE` | `3600` | 사전 요청 결과를 캐시할 초 단위 정수다. 0 이상으로 지정한다. |

`local` 프로필만 활성화하면 기본 목록에 `http://localhost:5173`이 추가된다. 프론트와 합의한 로컬 포트는 5173이다. 환경변수로 허용 목록을 직접 지정하는 경우 다음과 같이 설정한다.

```dotenv
CORS_ALLOWED_ORIGINS=https://life-kit-front.vercel.app,http://localhost:5173
CORS_MAX_AGE=3600
```

브라우저 Origin과 동일하게 스킴, 호스트, 필요한 경우 포트만 사용한다. 끝의 슬래시, 경로, 쿼리, 프래그먼트, 사용자 정보와 와일드카드를 포함하지 않는다. local 단독 프로필에서는 HTTP로 localhost, 127.0.0.1, [::1]을 지정할 수 있다. dev 예외는 아래 표를 따른다. 새 배포 주소는 소유권을 확인한 후 개별 등록한다. 이 설정은 문자 링크 생성용 `lifekit.sms.frontend-origin`과 독립적이다.

## AWS 개발 서버 직접 호출

시드니 개발 서버의 API 기본 주소는 `https://life-kit-api.duckdns.org/api/v1`이다. 허용 목록에는 브라우저가 실행되는 프론트 주소를 넣는다. 로컬 프론트도 HTTPS 백엔드로 직접 요청한다.

| 활성 프로필 | 기본 허용 | 환경변수로 HTTP 출처 지정 |
|---|---|---|
| local 단독 | Vercel 및 http://localhost:5173 | 기존 루프백 개발 주소 허용 |
| dev 단독 | Vercel | http://localhost:5173 만 추가 가능 |
| 미지정, 운영, 혼합 | Vercel | 불가 |

#71 기본 설정은 Vercel만 허용한다. 로컬 프론트에서 개발 서버를 호출할 기간에는 **두 변경이 모두 포함된 버전**을 배포하고 서버의 `.env.dev`에서 아래 두 항목을 설정한다. #69 단독 브랜치에는 Caddy 및 상태 확인 API가 없다. dev에 local 프로필을 추가하지 않는다.

```dotenv
CORS_ALLOWED_ORIGINS=https://life-kit-front.vercel.app,http://localhost:5173
CORS_MAX_AGE=600
```

- 앱 컨테이너를 새 환경변수로 재생성한다. 로컬 연동 종료 시 목록에서 localhost를 제거하고 앱을 다시 생성한다. 기존 환경 파일의 나머지 값은 유지한다.
- 개발 서버에서 8081, 127.0.0.1, 다른 HTTP 호스트 등 허용하지 않는 설정을 입력하면 앱 기동이 실패한다. 목록에 없는 출처의 교차 출처 API 요청은 403으로 거부한다.
- CORS 허용으로 인증 권한이 생기지 않는다. 카카오 임시 쿠키는 5분 동안 유효하며 `HttpOnly`, `Secure`, `SameSite=None`, `Partitioned`를 적용한다. 코드 교환 성공 시 같은 경로에서 삭제한다. 브라우저가 교차 사이트 쿠키를 차단하면 두 요청 모두 동일 출처 프록시를 사용해 검증한다.

배포 후 외부 PowerShell에서 다음 명령으로 사전 요청을 확인한다. 상태 확인 경로 `/health`는 API CORS 범위 밖이므로 이 검사에 사용하지 않는다.

```powershell
$api = 'https://life-kit-api.duckdns.org/api/v1'
foreach ($origin in 'http://localhost:5173', 'https://life-kit-front.vercel.app', 'http://localhost:8081') {
    curl.exe -i -X OPTIONS "$api/auth/signup" -H "Origin: $origin" -H "Access-Control-Request-Method: POST" -H "Access-Control-Request-Headers: content-type,authorization,idempotency-key"
}
```

앞의 두 요청은 200과 각각의 Origin에 일치하는 Access-Control-Allow-Origin, Max-Age 600을 기대한다. 마지막 요청은 403이며 허용 헤더가 없어야 한다. 실제 프론트에서도 응답을 읽을 수 있는지 확인한다.

## 일반 회원 로그인 직접 호출 (AUTH-04)

`POST /api/v1/auth/login`은 회원 JWT 발급 경로다. 기존 테스트 계정의 `phone`과 `password`를 JSON으로 전달하고 Bearer 헤더나 교차 출처 쿠키를 추가하지 않는다. 브라우저가 Origin과 OPTIONS 사전 요청을 처리한다.

```javascript
// apiBase는 /api/v1까지 포함하며 끝에 슬래시를 붙이지 않는다.
const response = await fetch(`${apiBase}/auth/login`, {
  method: "POST",
  credentials: "omit",
  headers: { "Content-Type": "application/json" },
  body: JSON.stringify({ phone, password })
});
```

- 허용된 출처는 200 응답에서 `accessToken`, `expiresAt`, `member`를 읽을 수 있다. 응답 본문이나 인증 정보를 로그에 남기지 않는다.
- 400(입력 오류), 401(계정 정보 불일치), 429(요청 제한) 응답에도 요청 출처와 일치하는 허용 헤더가 있어 프론트에서 오류 코드를 읽을 수 있다. 동일 번호의 요청 제한은 출처를 바꿔도 유지된다.
- 허용 목록 밖의 출처는 사전 요청과 직접 보낸 POST 모두 403이며 허용 헤더가 없다. 브라우저에서는 CORS 오류로 표시될 수 있다.
- 위 PowerShell 예제에서 경로를 `/auth/login`으로, 요청 헤더 목록을 `content-type`으로 바꾸면 로그인 사전 요청도 확인할 수 있다.

## 허용 범위

| API 경로 | 사전 요청의 대상 메서드 | 교차 출처 쿠키 허용 |
|---|---|---|
| `/api/v1/auth/kakao/start`, `/api/v1/auth/kakao/exchange` | POST | 허용 |
| 나머지 `/api/v1/**` | GET, POST, PUT, DELETE | 미허용 |

요청 헤더는 Authorization, Content-Type, Idempotency-Key, Accept를 허용한다. 브라우저의 OPTIONS 사전 요청은 CORS 필터가 처리한다. 일반 OPTIONS 요청에 대한 인가 예외는 없다.

## 검증

[CI 가이드](ci.md)에 따라 일회용 MySQL, JWT 키 및 테스트 환경변수를 준비하고 `backend`에서 JDK 25로 다음 명령을 실행한다. `LoginCorsIntegrationTest`는 `TEST_DB_URL`이 MySQL의 `life_kit_test`를 가리킬 때만 실행된다. dev 단독 프로필로 루프백 임의 포트에 서버를 띄우고 두 프론트 출처를 Origin 헤더로 지정한다. AWS나 실제 프론트에는 연결하지 않는다.

```powershell
.\gradlew.bat test --tests '*Cors*Test'
```

실제 배포 후에는 브라우저 개발자 도구에서 허용 출처 응답이 페이지 Origin과 일치하는지, 사전 요청에 이어 실제 요청이 전송되는지 확인한다. 카카오 로그인은 두 요청 사이에 임시 쿠키가 전달되는지도 확인한다. 인증값은 기록하지 않는다.

## 회원 JWT와 문자 링크 통합 검증 (API v0.4)

기본 CI는 두 허용 출처에서 NOTI-01과 LINK-01의 Authorization 사전 요청을 확인한다.
기본 LoginCorsIntegrationTest는 실제 HTTP에서 동일 회원의 두 세션을 발급한다. 비허용 출처의 로그아웃은 403이며 세션을 유지한다. 허용 출처의 로그아웃은 204이고 회수된 JWT의 재사용은 401이다. 다른 세션은 계속 조회할 수 있다.

회원 인증, 알림, 문자 토큰과 요청 제한은 현재 브랜치의 구현을 사용한다. 아직 병합되지 않은 업무 API와 멱등성 코드는 아래 테스트 실행 시에만 지정한다.
JDK 25와 Docker가 필요하다. 각 경로를 해당 브랜치의 backend 폴더로 바꾸고, 기본 빌드와 같은 디렉터리에서는 한 번에 하나씩 실행한다.

| 검증 범위 | 추가로 필요한 작업 트리 |
|---|---|
| HAND-02 회원 제한 및 CORS 사전 요청 | #64 시작, #40 멱등성 |
| LINK-01·02·04 토큰별 제한 및 유효하지 않은 링크의 IP별 제한 | #40 멱등성, #52 요약, #48 결정, #50 진행 |
| 실제 HTTP에서 JWT·문자 링크 교차 사용과 CORS 응답 | #52 요약 |

```powershell
.\gradlew.bat test -I gradle/start-rate-integration.gradle '-PstartBackend=../../life-kit-backend-handover-start-64/backend' '-PkeysBackend=../../life-kit-backend-idempotency-40/backend' --tests '*HandoverStartRateIntegrationTest' --max-workers=1 --console=plain
.\gradlew.bat test -I gradle/link-rate-integration.gradle '-PkeysBackend=../../life-kit-backend-idempotency-40/backend' '-PpreviewBackend=../../life-kit-backend-task-preview-52/backend' '-PdecisionBackend=../../life-kit-backend-task-decision-48/backend' '-PprogressBackend=../../life-kit-backend-task-progress-50/backend' --tests '*TaskLinkRateIntegrationTest' --max-workers=1 --console=plain
.\gradlew.bat test -I gradle/cors-auth-integration.gradle '-PpreviewBackend=../../life-kit-backend-task-preview-52/backend' --tests '*CorsAuthIntegrationTest' --max-workers=1 --console=plain
```

앞의 두 테스트는 MockMvc와 실제 보안 필터를 사용한다. 인계 시작 테스트는 문자 예약을 DB에서 확인하며 발송기는 실행하지 않는다.
마지막 HTTP 테스트는 dev 단독 프로필과 127.0.0.1의 임의 포트, MySQL Testcontainers를 사용한다. 정식 Flyway 마이그레이션이 테이블을 만들고 테스트는 가상 회원과 인계 데이터만 추가한다.
실제 로그인 JWT를 #15의 검증기로 확인한다. 로그아웃 후 같은 JWT로 알림을 조회하면 401이며, 업무용 문자 링크는 별도로 유효하다. 실제 문자 발송이나 배포 서버 호출은 없다.

- 허용된 출처에는 인증 성공(200), 토큰 교차 사용(401), 회수된 링크(410), 요청 제한(429) 응답 모두 해당 출처 하나만 반환한다. 쿠키와 자격 증명 허용 헤더는 없다.
- 비허용 출처의 사전 요청과 실제 요청은 403이며 허용 출처 헤더가 없다. 정상 토큰을 보내도 마찬가지다.
- LINK-01 한도는 테스트에서만 토큰당 2회로 줄였다. 사전 요청과 비허용 출처 요청 후에도 두 번 조회할 수 있어야 한다. 세 번째 응답에서 429와 함께 Retry-After 값(1~60초) 및 노출 설정을 검사한다.
- HTTP 테스트는 두 프론트 주소를 Origin 헤더로 전달한다. 배포 후 실제 브라우저와 프록시를 거치는 확인은 별도다.

### #71 로컬 HTTPS 통합 확인

1. CORS와 상태 확인 경로를 모두 포함한 사본에서 개발 서버 실행 가이드(`deploy/dev/README.md`)를 따른다. Caddy는 localhost에만 바인딩하고 앞서 안내한 두 출처를 명시한다. API와 브라우저는 같은 PC에서 실행한다.
2. 각 출처의 사전 요청에서 허용 출처가 하나만 반환되는지 확인한다. 가상 회원으로 로그인한 후 JWT로 본인 정보를 조회하면 200, 로그아웃 후 재사용하면 401이다. 허용 목록 밖의 출처는 사전 요청과 JWT를 포함한 실제 요청 모두 403이며 허용 출처 헤더가 없어야 한다.
3. #46과 문자 링크 인증·요약 조회가 포함된 일회용 환경에서만 요청 제한을 검증한다. 브라우저에서 `http://localhost:5173`을 열고 신뢰하는 테스트용 HTTPS API를 호출한다. 유효하지 않은 링크의 기본 제한은 IP당 1분에 30회다. 같은 IP의 기존 기록이 없는 상태에서 인증 없이 LINK-01을 30회 호출하면 401, 다음 요청은 429가 된다.
4. 429 응답에서 `response.headers.get("Retry-After")`가 초 단위 정수 문자열을 반환해야 한다. 개발자 도구에 헤더가 보이는 것만으로는 브라우저 스크립트의 읽기 권한을 확인할 수 없다. 이 검증은 문자 발송 API를 사용하지 않는다.
