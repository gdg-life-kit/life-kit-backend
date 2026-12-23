# 프론트엔드 CORS 연동

API v0.4.0 기준으로 Spring Security에서 `/api/v1/**`의 교차 출처 요청을 처리한다. API 접근 권한과 CSRF 검사는 기존 보안 설정을 따른다. 사전 요청이 성공해도 해당 API의 구현이나 인증이 완료됐다는 의미는 아니다.

## 호출 방식

- 직접 호출 시 프론트의 API 기본 주소를 HTTPS 백엔드 주소에 `/api/v1`을 한 번 붙여 구성한다. 로컬 백엔드 예시는 `http://localhost:8080/api/v1`이다.
- 동일 출처 프록시를 쓸 때는 프론트의 `/api/v1/**` 요청이 백엔드로 전달되도록 Vercel rewrite를 구성한 뒤 상대 경로를 사용한다. 이 저장소에서는 Vercel 설정을 변경하지 않는다.
- 일반 회원 JWT 및 문자 링크 토큰은 각 API의 `Authorization` 헤더로 전달한다. 교차 출처에서 쿠키를 포함하는 옵션은 일반 API에 사용하지 않는다.
- 카카오 로그인은 동일 출처 프록시를 권장한다. 직접 호출하는 경우 인증 시작과 코드 교환 모두 브라우저에서 `credentials: "include"`를 사용한다. 임시 쿠키 속성과 브라우저 정책은 인증 API 통합 후 별도로 확인한다.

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

브라우저 Origin과 동일하게 스킴, 호스트, 필요한 경우 포트만 사용한다. 끝의 슬래시, 경로, 쿼리, 프래그먼트, 사용자 정보와 와일드카드를 포함하지 않는다. HTTP는 단독 local 프로필의 localhost, 127.0.0.1, [::1]에만 허용한다. 새 배포 주소는 소유권을 확인한 후 개별 등록한다. 이 설정은 문자 링크 생성용 `lifekit.sms.frontend-origin`과 독립적이다.

## 허용 범위

| API 경로 | 사전 요청의 대상 메서드 | 교차 출처 쿠키 허용 |
|---|---|---|
| `/api/v1/auth/kakao/start`, `/api/v1/auth/kakao/exchange` | POST | 허용 |
| 나머지 `/api/v1/**` | GET, POST, PUT, DELETE | 미허용 |

요청 헤더는 Authorization, Content-Type, Idempotency-Key, Accept를 허용한다. 브라우저의 OPTIONS 사전 요청은 CORS 필터가 처리한다. 일반 OPTIONS 요청에 대한 인가 예외는 없다.

## 검증

`backend`에서 JDK 25로 다음 명령을 실행한다.

```powershell
.\gradlew.bat test --tests '*Cors*Test'
```

실제 배포 후에는 브라우저 개발자 도구에서 허용 출처 응답이 페이지 Origin과 일치하는지, 사전 요청에 이어 실제 요청이 전송되는지 확인한다. 카카오 로그인은 두 요청 사이에 임시 쿠키가 전달되는지도 확인한다. 인증값은 기록하지 않는다.
