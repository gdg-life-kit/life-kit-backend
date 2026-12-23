# 개발 서버 실행 가이드 (#71)

API v0.4 연동을 준비하는 1차 구성이다. 저장소 루트에서 Docker Compose v2 이상(기동 대기 옵션 `up --wait` 지원)으로 실행한다. 현재 단계에서는 AWS 리소스를 생성하지 않으며 호스트에 포트를 열지 않는다.

## 1. 설정 준비

Linux에서 새 환경을 처음 만들 때만 실행한다.

```sh
umask 077
cp -n .env.dev.example .env.dev
chmod 600 .env.dev
```

Windows에서는 파일이 없을 때만 `Copy-Item .env.dev.example .env.dev`를 실행한다.

- 앱 DB 계정은 root와 분리한다. DB_PASSWORD, MYSQL_ROOT_PASSWORD, AUTH_OTP_SECRET은 각각 별도의 난수로 채운다(각 32바이트 이상을 16진수로 인코딩). 실제 키, 개인정보, 운영 데이터는 사용하지 않는다.
- LIFE_KIT_TERMS_VERSION과 LIFE_KIT_PRIVACY_VERSION에 팀이 확정한 문서 버전을 넣는다. 빈 필수값은 Compose가 거부한다.
- 셸에 같은 이름의 환경변수가 있으면 파일보다 우선하므로 분리된 세션을 사용한다. 실제 환경 파일, 전체 `docker compose config` 출력, 컨테이너 환경변수를 공유하지 않는다.
- 이미지에는 로컬 application.yaml을 포함하지 않는다. #22의 빌드 파일을 사용하고 dev 설정만 읽기 전용으로 연결한다. 앱 실행 사용자(UID 10001)가 deploy/dev/application-dev.yaml을 읽을 수 있어야 한다.

## 2. 빌드 및 기동

로컬 확인용 태그는 local이다. 서버 배포 시에는 전체 테스트를 통과한 커밋 SHA를 IMAGE_TAG로 지정한다.

```sh
docker compose --env-file .env.dev -f compose.dev.yaml config --quiet
docker compose --env-file .env.dev -f compose.dev.yaml build app
docker compose --env-file .env.dev -f compose.dev.yaml up -d --no-build --wait --wait-timeout 180
docker compose --env-file .env.dev -f compose.dev.yaml ps
```

MySQL은 앱 계정으로 SELECT 1이 성공해야 준비된 것으로 본다. 앱은 Flyway 실행과 JPA 스키마 검증 후 8080 TCP 연결을 확인한다. TCP 검사만으로 API 동작이나 기동 이후의 DB 가용성을 보장하지 않는다. 두 컨테이너에 호스트 포트 매핑이 없어야 한다.

Linux에서 DB 적용 이력을 확인한다.

```sh
docker compose --env-file .env.dev -f compose.dev.yaml exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" mysql -h127.0.0.1 -u "$MYSQL_USER" -D "$MYSQL_DATABASE" -e "SELECT version, success FROM flyway_schema_history ORDER BY installed_rank"'
```

## 3. 중지와 복구

```sh
docker compose --env-file .env.dev -f compose.dev.yaml down
```

- DB는 life-kit-dev 프로젝트의 mysql-data 볼륨에 남는다. 같은 프로젝트명으로 다시 기동한다. 볼륨 삭제 옵션을 사용하지 않는다. MySQL 초기화 변수 변경만으로 기존 계정의 암호가 바뀌지 않는다.
- 배포 전 개발 DB를 별도 저장소에 백업하고 복원 가능 여부를 확인한다. 볼륨 자체는 백업이 아니다.
- 장애 시 이전 이미지와 현재 스키마의 호환성을 먼저 확인한다. 호환되면 서버에 남아 있는 이전 태그로 IMAGE_TAG를 변경하고 해당 버전의 설정과 함께 `up -d --no-build --pull never --wait`로 기동한다. 호환되지 않으면 변경을 중단하고 DB 복구 계획을 검토한다.
- Docker 재시작 정책은 unless-stopped이며 로그는 서비스당 10MB씩 최대 3개를 보관한다. 로그 공유 전 비밀값과 사용자 정보가 없는지 확인한다.

## 후속 연동

- Caddy는 edge 네트워크에서 app:8080으로만 전달하도록 구성할 예정이다. DB는 내부망에만 둔다. 도메인, HTTPS, HTTP 상태 API, AWS 비용 및 접근 권한 확인은 후속 작업이다.
- #69 통합 후 배포 출처 https://life-kit-front.vercel.app 에서 HTTPS 직접 호출을 검증한다. 로컬 출처 http://localhost:5173 은 local 프로필만 활성화한 경우에 허용한다. API 경로에 /api/v1을 한 번만 붙인다.
- #32 통합 시 문자 링크 경로는 /guest/request를 사용한다. 자동 발송과 확인 발송은 꺼 둔다.
- 현재 main의 PhoneVerificationService는 local에서만 인증을 허용한다. dev에서 인증을 우회하거나 local을 함께 활성화하지 않는다. 실제 가입 흐름은 인증 담당자와 개발 서버용 인증 방식을 합의한 뒤 검증한다.
