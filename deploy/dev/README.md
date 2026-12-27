# 개발 서버 실행 가이드 (#71)

API v0.4 연동을 준비하는 개발 서버 구성이다. 저장소 루트에서 Docker Compose v2 이상(기동 대기 옵션 `up --wait` 지원)으로 실행한다. 기본 구성은 포트를 열지 않는다. HTTPS 구성은 Caddy만 노출한다. 두 구성 모두 AWS 리소스를 직접 생성하지 않는다.

시드니 서버의 접속 방법, 기동·중지·재배포 명령과 외부 검증 결과는 [EC2 운영 가이드](EC2.md)를 참고한다. 이미 배포된 서버에서는 초기 설정을 반복하지 않는다.

## 1. 설정 준비

Linux에서 새 환경을 처음 만들 때만 실행한다.

```sh
umask 077
cp -n .env.dev.example .env.dev
chmod 600 .env.dev
```

Windows에서는 파일이 없을 때만 `Copy-Item .env.dev.example .env.dev`를 실행한다.

- 앱 DB 계정은 root와 분리한다. DB_PASSWORD, MYSQL_ROOT_PASSWORD, AUTH_OTP_SECRET은 각각 별도의 난수로 채운다(각 32바이트 이상을 16진수로 인코딩). 실제 키, 개인정보, 운영 데이터는 사용하지 않는다.
- #11·#15의 JWT 서명과 검증에 사용할 `LIFE_KIT_JWT_SECRET`은 별도의 난수 32바이트 이상을 표준 Base64로 인코딩해 한 줄로 저장한다. 기존 서버도 Compose 실행 전에 설정한다. 재배포 시 값을 바꾸면 기존 JWT가 무효화된다.
- 기존 서버도 첫 업데이트 전에 `LIFE_KIT_DATA_KEY`를 설정한다. 생활 정보 암호화에는 OTP·JWT와 별개인 정확히 32바이트의 난수를 표준 Base64로 인코딩해 사용한다. 새 DB라면 비공개 터미널에서 `openssl rand -base64 32`로 한 번만 생성한다. 이미 암호화한 데이터가 있다면 기존 키를 사용한다.
- 키는 DB 백업과 분리해 접근이 제한된 비밀 저장소에 보관한다. 재배포·롤백·DB 복구 시 같은 키를 유지한다. 키가 없으면 기존 암호문을 복구할 수 없다. 키 교체에는 별도 재암호화 절차가 필요하다.
- LIFE_KIT_TERMS_VERSION과 LIFE_KIT_PRIVACY_VERSION에 팀이 확정한 문서 버전을 넣는다. 빈 필수값은 Compose가 거부한다.
- 셸에 같은 이름의 환경변수가 있으면 파일보다 우선하므로 분리된 세션을 사용한다. 실제 환경 파일, 전체 `docker compose config` 출력, 컨테이너 환경변수를 공유하지 않는다.
- 이미지에는 로컬 application.yaml을 포함하지 않는다. #22의 빌드 파일을 사용하고 dev 설정만 읽기 전용으로 연결한다. 앱 실행 사용자(UID 10001)가 deploy/dev/application-dev.yaml을 읽을 수 있어야 한다.

### 카카오 로그인 설정

카카오 인증을 사용하려면 서버의 `.env.dev`에 같은 카카오 앱의 아래 네 값을 모두 설정한다. 설정을 비워도 기존 서비스는 기동하지만 카카오 인증은 사용할 수 없다.

| 환경변수 | 값 |
| --- | --- |
| `LIFE_KIT_KAKAO_CLIENT_ID` | REST API 키 |
| `LIFE_KIT_KAKAO_CLIENT_SECRET` | 해당 REST API 키의 카카오 로그인 Client Secret |
| `LIFE_KIT_KAKAO_APP_ID` | 숫자 앱 ID |
| `LIFE_KIT_KAKAO_REDIRECT_URI` | 카카오에 등록한 프론트 콜백 주소. 배포 프론트는 `https://life-kit-front.vercel.app/auth/kakao/callback` 사용 |

- 앱 컨테이너에만 전달한다. 키와 시크릿은 서버의 권한 600 환경 파일에 보관한다. 예시 파일이나 Git에 실제 값을 넣지 않는다.
- 콜백 주소는 CORS 허용 목록과 별개다. 현재 서버는 한 번에 하나의 콜백 주소를 사용한다.
- 저장소 루트에서 `sudo bash deploy/dev/deploy.sh check`로 구성을 검사한다. 이 명령은 카카오 설정의 유효성을 검사하지 않는다.
- 기존 서버에서 Compose 설정만 바뀌었다면 실행 중인 이미지 태그를 유지하고 앱만 재생성한다. 기존 컨테이너를 재시작해도 새 환경변수는 적용되지 않는다.

```bash
(
  set -eu
  image=$(sudo docker inspect --format '{{.Config.Image}}' life-kit-dev-app-1)
  [[ "$image" =~ ^life-kit-backend-dev:([0-9a-f]{40})$ ]]
  sudo env IMAGE_TAG="${BASH_REMATCH[1]}" docker compose --env-file .env.dev \
    -f compose.dev.yaml -f compose.https.yaml up -d --no-deps --no-build --pull never \
    --force-recreate --wait --wait-timeout 180 app
  sudo bash deploy/dev/deploy.sh verify
)
```

프론트에서 인증 시작 시 쿠키를 허용하고 동일한 브라우저에서 교환 요청까지 확인한다. 시작 응답만으로 Client Secret과 앱 ID의 일치 여부는 확인할 수 없다.

## 2. 프록시 없이 내부 기동

로컬 확인용 태그는 local이다. 서버 배포 시에는 전체 테스트를 통과한 커밋 SHA를 IMAGE_TAG로 지정한다.

```sh
docker compose --env-file .env.dev -f compose.dev.yaml config --quiet
docker compose --env-file .env.dev -f compose.dev.yaml build app
docker compose --env-file .env.dev -f compose.dev.yaml up -d --no-build --wait --wait-timeout 180
docker compose --env-file .env.dev -f compose.dev.yaml ps
```

MySQL은 앱 계정으로 SELECT 1이 성공해야 준비된 것으로 본다. 앱은 Flyway 실행과 JPA 스키마 검증 후 `GET /health`의 HTTP 200 응답을 검사한다. 인증 없이 조회할 수 있으며 응답은 `{"status":"UP"}`으로 제한한다. 이 경로는 DB 상태를 보장하지 않는다. 두 컨테이너에 호스트 포트 매핑이 없어야 한다.

Linux에서 DB 적용 이력을 확인한다.

```sh
docker compose --env-file .env.dev -f compose.dev.yaml exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" mysql -h127.0.0.1 -u "$MYSQL_USER" -D "$MYSQL_DATABASE" -e "SELECT version, success FROM flyway_schema_history ORDER BY installed_rank"'
```

## 3. Caddy와 HTTPS 배포

Git, Bash, Docker Compose가 설치된 Linux에서 사용한다. 배포 전 별도 테스트 DB로 전체 빌드를 통과한 커밋을 체크아웃한다. 작업 트리에 변경 사항이 있으면 배포와 롤백이 중단된다. 실행 중에는 같은 작업 트리에서 다른 배포를 시작하지 않는다.

- 로컬 검증은 API_DOMAIN=localhost, CADDY_BIND_IP=127.0.0.1을 유지한다. Caddy 내부 CA는 컨테이너에서만 신뢰한다. 호스트에 루트 인증서를 설치할 필요가 없다.
- EC2에서는 소유한 개발용 DNS 이름을 API_DOMAIN에 입력한다. 스킴, 포트와 경로는 제외한다. DNS를 연결하고 보안 그룹을 확인한 후 CADDY_BIND_IP=0.0.0.0, HTTP_PORT=80, HTTPS_PORT=443을 사용한다. 외부에서 앱 8080과 MySQL 3306은 열지 않는다.
- Caddy가 TLS를 종료하고 HTTP를 HTTPS로 전환한다. 공개 도메인의 자동 인증서 발급과 갱신에는 외부 연결이 필요하다. 인증서와 키를 저장하는 caddy-data 볼륨은 삭제하거나 공유하지 않는다.
- `deploy.sh check`는 `caddy-check`로 설정을 검사한다. 실행 중인 Caddy의 고정 IP와 인증서 볼륨을 사용하지 않는다.

<a id="proxy"></a>

### Caddy와 요청 제한

Caddy가 외부 TLS 연결을 직접 받는 구성이다. Caddy는 외부 `Forwarded`, `X-Real-IP`, `X-Forwarded-Prefix`를 제거하고 `X-Forwarded-For`를 직접 연결한 상대의 주소 하나로 교체한다. Spring의 전달 헤더 자동 처리는 끈다. HTTPS 구성에서만 #46의 `lifekit.rate-limit.proxy.trusted-addresses[0]`에 Caddy의 내부 IPv4 한 개를 등록한다. 앱에 직접 연결한 요청은 전달 헤더를 신뢰하지 않는다.

- `proxy` 네트워크의 기본 대역은 `172.30.71.0/28`이다. Caddy는 `.2`에 고정하며 동적 IP는 `.8/29` 범위에서 할당한다. 배포 전에 호스트 라우팅, VPC, VPN, 기존 Docker 서브넷과의 중복을 확인한다. 겹치면 최초 기동 전 `.env.dev`의 `CADDY_IPV4_PREFIX`를 비어 있는 사설 주소의 앞 세 옥텟으로 변경한다. 예를 들어 `172.30.72`로 지정하면 Caddy와 앱의 신뢰 주소가 함께 `172.30.72.2`가 된다.
- 이전 edge 구성에서 전환할 때 앱과 Caddy를 함께 재생성한다. 이미 사용 중인 proxy 대역 변경은 점검 시간을 확보한 뒤 두 Compose 파일로 `down`하고 재배포한다. 볼륨 삭제 옵션은 사용하지 않는다. 앞단에 별도 로드 밸런서나 CDN을 추가하면 신뢰 경계를 다시 검토한다.
- #46은 잘못된 문자 링크 요청을 IP별로 집계한다. 유효한 링크는 토큰별, 인계 시작은 회원별로 제한한다. 같은 공인 IP를 공유하는 사용자는 잘못된 링크에 대한 한도도 공유한다.

### 로컬 통합 확인

#46·#29·#52·#69·#73 및 필요한 스키마를 포함한 앱으로 일회용 HTTPS 환경을 준비한다. #71 단독 이미지에는 문자 링크 API가 없다. `API_DOMAIN=localhost`, 기본 Vercel 출처와 기본 요청 제한을 사용한다. 루트에서 `bash deploy/dev/verify-proxy.sh`를 실행한다. 기본 파일 외의 설정을 쓰면 `--env-file`, `-p`, `-f` 등 Compose 옵션을 스크립트에 모두 전달한다.

테스트는 사전 요청 후 헤더를 바꿔 가며 인증 없는 LINK-01 요청을 보낸다. 첫 클라이언트는 30회 401 이후 429, 두 번째 컨테이너는 401이어야 한다. 두 번째 컨테이너에서 앱으로 직접 요청해도 전달 헤더를 무시하고 앞선 1회와 합산해 29회 401 이후 429가 나와야 한다. 재실행은 마지막 요청에서 1분 이후에 한다. 실서버에서는 실행하지 않는다.

### 배포 명령

```sh
# Compose와 Caddy 설정 검사. 임시 검증 컨테이너가 실행된다.
bash deploy/dev/deploy.sh check
# 현재 커밋 SHA로 이미지를 빌드한 뒤 MySQL, 앱, Caddy 순서로 기동한다.
bash deploy/dev/deploy.sh deploy
docker compose --env-file .env.dev -f compose.dev.yaml -f compose.https.yaml ps
```

스크립트는 .env.dev의 IMAGE_TAG보다 현재 커밋 SHA를 우선한다. 앱과 Caddy를 재생성하므로 짧은 중단이 발생한다. Caddy 내부에서 인증서와 HTTPS 상태 응답을 확인하며 실패하면 0이 아닌 종료 코드로 끝난다. 공개 DNS, 보안 그룹, 외부 HTTP 리다이렉트 및 HTTPS 응답은 배포 후 외부에서도 확인한다.

### Flyway 이력 확인과 복구

- 현재 대상은 V1~V17이다. 최초 배포본의 V1~V3 이력이 정상이면 같은 볼륨에서 V4부터 적용한다. 빈 DB는 V1부터 시작한다. 임시 DDL을 실행하거나 이력을 수동으로 채우지 않는다.
- `deploy`는 앱 교체 전에 DB에 기록된 버전 순서, 파일명 및 성공 여부를 확인한다. 이력 없는 비어 있지 않은 DB, 실패한 이력, 대상보다 앞선 버전은 중단 사유다. 이 검사는 파일 내용까지 비교하지 않는다. 체크섬은 새 앱의 Flyway가 기동 시 검증한다.
- 앱 기동 후와 `verify` 실행 시에는 모든 버전의 적용이 필요하다. `rollback`도 교체 전에 전체 이력이 일치해야 한다. 이 검사를 지원하지 않는 과거 스크립트로 V17 DB에 V3 이미지를 바로 연결하지 않는다.
- MySQL DDL은 일부만 적용될 수 있다. 실패하면 쓰기를 중지하고 변경 전 백업을 별도 DB에 복원한 다음 이전 이미지와 원래 키로 확인한다. 복구 시점 이후의 변경 유실 여부를 확인하고 전환한다. 원본 볼륨과 실패 이력을 보존하며 자동으로 clean, repair, baseline을 수행하지 않는다.

### 로그인 API 포함 배포 검증

- `check`는 Compose 필수값과 Caddy 설정을 검사한다. `deploy`와 `rollback`은 앱 교체 전에 대상 이미지의 임시 컨테이너에서 JWT 키와 데이터 키를 추가 검사한다. 표준 Base64 디코딩이 실패하거나 JWT 키가 32바이트 미만이거나 데이터 키가 정확히 32바이트가 아니면 기존 앱을 교체하지 않는다. 두 키가 동일한 경우에도 중단한다. 이 검사는 키의 무작위성이나 이전 키와의 일치 여부를 보장하지 않는다.
- 배포와 롤백이 끝나면 `verify-https.sh`가 실행된다. 아래 명령으로 컨테이너를 교체하지 않고 재검사할 수 있다. 현재 실행 중인 Caddy에 적용된 도메인을 사용한다.

```sh
bash deploy/dev/deploy.sh verify
```

1. Caddy 내부에서 인증서를 검증하고 `GET /health`의 200 및 `{"status":"UP"}` 응답을 확인한다. 인증서 준비를 기다리는 동안 이 GET만 재시도한다.
2. `POST /api/v1/auth/login`에 빈 JSON 객체를 한 번 보내 400과 `INVALID_INPUT`을 확인한다. #11의 입력 검증은 로그인 횟수 집계 전에 실행된다. 계정 정보, 인증번호, JWT를 입력하지 않는다.
3. 이 검사는 프록시에서 로그인 컨트롤러의 입력 검증까지 확인한다. 실제 로그인 성공과 JWT 발급은 별도 테스트 계정이 필요하다. #11 이전 이미지에서는 로그인 검사가 실패할 수 있으므로 롤백 대상 커밋의 스크립트를 사용한다.

## 4. 중지와 복구

```sh
docker compose --env-file .env.dev -f compose.dev.yaml -f compose.https.yaml down
```

- DB는 life-kit-dev 프로젝트의 mysql-data 볼륨에 남는다. 같은 프로젝트명으로 다시 기동한다. 볼륨 삭제 옵션을 사용하지 않는다. MySQL 초기화 변수 변경만으로 기존 계정의 암호가 바뀌지 않는다.
- 배포 전 개발 DB를 별도 저장소에 백업하고 복원 가능 여부를 확인한다. 볼륨 자체는 백업이 아니다.
- 장애 시 스키마와 설정 호환성을 먼저 확인한다. 호환되면 같은 디렉터리에서 이전 정상 커밋으로 전환 후 `bash deploy/dev/deploy.sh rollback`을 실행한다. 해당 스크립트와 상태 API가 포함된 커밋 및 서버에 보관된 동일 SHA 이미지가 필요하다. 이미지를 다시 빌드하거나 DB를 되돌리지 않는다. 호환되지 않으면 배포를 중단하고 DB 복구 계획을 검토한다.
- Docker 재시작 정책은 unless-stopped이며 로그는 서비스당 10MB씩 최대 3개를 보관한다. 로그 공유 전 비밀값과 사용자 정보가 없는지 확인한다.

## 후속 연동

- 시드니 EC2의 DNS 연결과 최초 공개 HTTPS 응답은 확인했다. 비용 알림, 인증서 갱신, 서버 재부팅과 DB 복구는 별도로 확인한다.
- #70 통합 후 기본 허용 출처는 https://life-kit-front.vercel.app 이다. API 경로에 /api/v1을 한 번만 붙인다.
- `local` 단독 프로필은 기본으로 http://localhost:5173 도 허용한다. `dev` 단독 프로필에서 로컬 프론트와 함께 검증할 때만 `.env.dev`에 `CORS_ALLOWED_ORIGINS=https://life-kit-front.vercel.app,http://localhost:5173`을 명시한다. 운영 및 혼합 프로필에서는 이 HTTP 출처를 사용할 수 없다.
- #32 통합 시 문자 링크 경로는 /guest/request를 사용한다. 자동 발송과 확인 발송은 꺼 둔다.
- 현재 main의 PhoneVerificationService는 local에서만 인증을 허용한다. dev에서 인증을 우회하거나 local을 함께 활성화하지 않는다. 실제 가입 흐름은 인증 담당자와 개발 서버용 인증 방식을 합의한 뒤 검증한다.
