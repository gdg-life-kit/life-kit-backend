# 시드니 개발 서버 운영 가이드

2026-12-24 KST 기준으로 `chore/#71-aws-dev`의 `f7749f6`을 배포했다. 아래 최초 배포 기록과 별개로 로그인 검증 명령은 #11이 포함된 이미지와 갱신된 스크립트가 필요하다.

| 항목 | 적용 내용 |
|---|---|
| EC2 | 시드니(ap-southeast-2), Ubuntu 24.04 LTS x86_64, t3.small, CPU 크레딧 Standard |
| 저장소와 메모리 | EBS 20 GiB, RAM 2 GiB, 스왑 2 GiB, swappiness 10 |
| 런타임 | UTC, Docker Compose, Java 25, Spring Boot dev, MySQL 8.4, Caddy 2.11.9 |
| 공개 주소 | https://life-kit-api.duckdns.org |
| API 기본 주소 | https://life-kit-api.duckdns.org/api/v1 |
| 상태 확인 | https://life-kit-api.duckdns.org/health |

## 접속과 상태 점검

시드니 리전의 **Systems Manager → Session Manager → 세션 시작**에서 개발 서버를 선택한다. EC2 연결 메뉴에서도 Session Manager를 사용할 수 있다. 목록에 없다면 인스턴스의 SSM 권한(`AmazonSSMManagedInstanceCore`), SSM Agent와 아웃바운드 HTTPS 연결을 확인한다. SSH 인바운드는 열지 않는다.

SSM 사용자로 저장소 루트에서 실행한다. 아래 함수는 세션마다 다시 정의한다. Git은 저장소 소유자로 실행하고 Docker 명령에만 sudo를 사용한다.

```bash
cd /opt/life-kit/backend
lifekit_https() {
  sudo docker compose --env-file .env.dev -f compose.dev.yaml -f compose.https.yaml "$@"
}
git status -sb
git rev-parse HEAD
lifekit_https ps
sudo docker stats --no-stream
free -h
df -h /
```

`ps`의 앱 이미지 태그가 실제 배포 SHA다. 체크아웃한 HEAD와 다를 수 있다. 앱과 MySQL은 healthy, Caddy는 실행 상태인지 확인한다. Caddy에는 별도 상태 검사가 없으므로 외부 HTTPS도 확인한다.

## 도메인과 HTTPS

1. 시드니의 탄력적 IP를 인스턴스의 기본 프라이빗 IPv4에 연결한다. DuckDNS에서 `life-kit-api`의 IPv4에 **탄력적 IP**를 지정한다. 등록한 PC의 자동 감지 주소가 들어가지 않도록 주의한다.
2. 외부에서 `nslookup life-kit-api.duckdns.org` 결과와 탄력적 IP를 비교한다. IP를 유지하는 동안 서버에 DuckDNS 토큰을 저장할 필요가 없다.
3. 보안 그룹은 인바운드 TCP 80과 443만 공개한다. 앱 8080과 MySQL 3306은 호스트에 매핑하지 않는다.
4. [기본 설정](README.md)의 비공개 `.env.dev`에 아래 네 값을 적용한다. 파일 권한은 600으로 유지한다. 기존 DB 암호, OTP 키와 볼륨을 보존한다. 기존 서버에도 최초 업데이트 전에 `LIFE_KIT_JWT_SECRET`을 추가한다(별도 난수 32바이트 이상, 표준 Base64). 생활 정보용 `LIFE_KIT_DATA_KEY`도 필요하다. 기존 데이터가 있으면 원래 키를 유지하고, 최초 생성 시 JWT와 별개인 정확히 32바이트의 난수를 표준 Base64로 저장한다.

```dotenv
API_DOMAIN=life-kit-api.duckdns.org
CADDY_BIND_IP=0.0.0.0
HTTP_PORT=80
HTTPS_PORT=443
```

기존 edge 네트워크에서 처음 전환하거나 Caddy 주소를 변경할 때는 아래 배포 절차로 앱과 Caddy를 모두 다시 생성한다. 기존 VPC와 Docker 네트워크가 기본 대역 172.30.71.0/28과 겹치면 먼저 [프록시 설정](README.md#proxy)을 확인한다. 아래 명령은 이미 HTTPS 구성으로 앱을 배포한 뒤 도메인만 변경할 때 사용한다. 인증서와 키는 caddy-data 볼륨에 저장된다.

```bash
lifekit_https config --quiet &&
lifekit_https pull caddy &&
lifekit_https run --rm --no-deps -T caddy-check caddy validate --config /etc/caddy/Caddyfile &&
lifekit_https up -d --no-deps caddy
```

## 중지와 다시 시작

기존 컨테이너를 그대로 유지할 때만 사용한다. 전체 서버 중지는 API 중단을 동반한다. 각 명령은 필요한 동작만 선택해 실행한다.

```bash
# 서비스 중지
lifekit_https stop
```

```bash
# 기존 컨테이너 다시 시작
lifekit_https start
lifekit_https ps
```

`start`는 환경변수 변경이나 새 이미지를 적용하지 않는다. 컨테이너가 없는 경우 아래 배포 절차를 사용한다. 볼륨 삭제 옵션은 사용하지 않는다.

## 새 버전 배포와 복구

최초 배포 이력이 V3이면 [Flyway 이력 확인과 복구](README.md#flyway-이력-확인과-복구)를 먼저 읽는다. 현재 DB의 성공 이력과 백업 복원 결과를 확인하고, 사용 중인 MySQL 볼륨과 Compose 프로젝트명을 유지한다. V17 적용 후에는 V3 이미지로 단순 전환하지 않는다.

- 전체 테스트가 통과한 배포 대상 SHA와 이전 정상 이미지 태그를 기록한다. DB를 별도로 백업하고 Flyway 변경의 하위 호환성을 확인한다.
- 현재 저장소는 단일 브랜치로 복제했다. 아래 명령은 #71 브랜치만 갱신한다. 인증이 필요하면 읽기 전용 자격 증명을 Git의 암호 프롬프트에만 입력한다. URL이나 파일에 저장하지 않는다.
- 먼저 변경 파일이 없는지 확인한다. 로컬 변경이 있으면 중단하고 보존한다. 배포 대상이 바뀌면 브랜치와 SHA를 다시 확인한다.

```bash
git status --porcelain
git branch --show-current
git -c credential.helper= fetch origin 'chore/#71-aws-dev'
git log -1 --oneline FETCH_HEAD
```

현재 브랜치가 #71이고 fetch가 성공했으며 FETCH_HEAD가 승인된 커밋일 때만 실행한다. 스크립트는 Docker 권한이 필요하므로 실행 전 변경 내용을 검토한다. 앱 이미지 빌드 중에는 메모리와 디스크 여유를 확인한다.

```bash
git merge --ff-only FETCH_HEAD &&
sudo bash deploy/dev/deploy.sh check &&
sudo bash deploy/dev/deploy.sh deploy
```

#11 포함 버전에서는 배포 전 JWT 키와 데이터 키 검사에 실패하면 앱 교체를 중단한다. 기존 서버의 `.env.dev`에 두 키가 각각 설정됐는지 확인한다. 데이터 키는 롤백과 DB 복구 때도 동일해야 한다. 키 원문과 전체 Compose 설정을 출력하지 않는다. 앱 기동 후에는 상태 API와 빈 로그인 요청의 입력 검증까지 자동 확인한다.

```bash
# 현재 체크아웃의 Flyway 이력과 실행 중인 Caddy의 내부 HTTPS 경로를 다시 검사한다.
sudo bash deploy/dev/deploy.sh verify
```

배포 시 앱과 Caddy 재생성으로 잠시 연결이 끊길 수 있다. 실패하면 `lifekit_https ps -a`로 상태를 확인한다. 필요 시 `lifekit_https logs --tail=50 app caddy`를 서버에서 확인하고 민감한 값이 포함된 원문은 공유하지 않는다.

DB 호환성과 이전 SHA의 로컬 이미지가 확인된 경우에만 이전 정상 커밋을 체크아웃하고 `sudo bash deploy/dev/deploy.sh rollback`을 실행한다. DB는 자동 복원되지 않는다. 스키마가 호환되지 않으면 앱 롤백을 중단하고 복구 계획을 검토한다.

## 외부 검증과 남은 작업

EC2 외부의 Windows PowerShell에서 인증서 검증을 켠 채 실행한다.

```powershell
curl.exe -i http://life-kit-api.duckdns.org/health
curl.exe -i https://life-kit-api.duckdns.org/health
curl.exe -i https://life-kit-api.duckdns.org/api/v1/me
```

#11 포함 버전을 배포한 뒤에는 다음 명령으로 외부에서도 로그인 경로를 확인한다. 400과 `INVALID_INPUT`이 정상이며, 403·404가 오면 배포 SHA와 보안 설정, 프록시 경로를 확인한다. 회원 로그인 성공이나 브라우저 CORS를 검증하는 요청은 아니다.

```powershell
curl.exe -i -H "Content-Type: application/json" --data "{}" https://life-kit-api.duckdns.org/api/v1/auth/login
```

| 첫 배포에서 확인한 항목 | 결과 |
|---|---|
| DNS | DuckDNS 조회 결과와 탄력적 IP 일치 |
| HTTP 상태 확인 | 308, 동일 경로의 HTTPS 주소로 전환 |
| HTTPS 상태 확인 | 200, `{"status":"UP"}`, 브라우저에서도 인증서 경고 없이 접속 |
| 인증 없는 GET /api/v1/me | 403, 해당 커밋의 접근 제한 확인 |
| 컨테이너 | 앱과 DB healthy, Caddy 실행, 호스트 포트는 Caddy만 사용 |

첫 배포는 Compose로 앱과 DB를 순차 기동한 후 Caddy를 추가했다. 이 결과는 EC2에서 배포 스크립트 전체나 버전 간 롤백을 검증했다는 뜻은 아니다. 로컬에서의 스크립트 검증과 구분한다.

- #70 통합 후 Vercel 프론트의 실제 호출과 CORS 사전 요청을 검증한다. 로컬 프론트에서도 호출하려면 `dev` 단독 프로필에서만 `.env.dev`에 `CORS_ALLOWED_ORIGINS=https://life-kit-front.vercel.app,http://localhost:5173`을 명시하고 앱을 재생성한다. 운영 및 혼합 프로필에는 로컬 출처를 추가하지 않는다.
- #46 통합 후 프록시를 거친 요청 IP 처리를 확인한다. 회원가입 검증 전 실제 약관 버전과 dev 인증 방식을 확정한다.
- 인증서 자동 갱신, EC2 재부팅 후 복구, DB 백업·복원, 서로 다른 SHA 간 롤백과 비용 알림을 확인한다. 서버를 폐기할 때는 DNS 연결을 먼저 제거하고 미사용 탄력적 IP와 EBS를 정리한다.
