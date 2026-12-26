#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."

# 환경 파일은 셸에서 실행하지 않고 Compose에만 전달한다.
compose=(docker compose --env-file .env.dev -f compose.dev.yaml -f compose.https.yaml)
case "${1:-}" in
  deploy|rollback|check|verify) ;;
  *) echo "Usage: bash deploy/dev/deploy.sh check|deploy|rollback|verify" >&2; exit 2 ;;
esac

# 롤백은 이전 커밋의 설정과 해당 SHA의 기존 이미지를 함께 사용한다.
if [[ "$1" == deploy || "$1" == rollback ]]; then
  changes=$(git status --porcelain)
  if [[ -n "$changes" ]]; then
    echo "Use a clean checkout of a tested commit." >&2
    exit 1
  fi
  IMAGE_TAG=$(git rev-parse --verify HEAD)
  export IMAGE_TAG
fi

"${compose[@]}" config --quiet

# 현재 저장소의 V1__...sql부터 연속된 버전과 DB 이력을 비교한다.
# deploy만 미적용 버전을 허용한다. 실제 체크섬 검증은 앱 기동 시 Flyway가 수행한다.
verify_schema() {
  local mode=$1 dir=backend/src/main/resources/db/migration
  local tables history index=0 script
  local -a files=("$dir"/V*__*.sql)
  local -a mysql=("${compose[@]}" exec -T mysql sh -ec
    'MYSQL_PWD="$MYSQL_PASSWORD" mysql --protocol=TCP -h127.0.0.1 -u "$MYSQL_USER" -D "$MYSQL_DATABASE" -BN')

  if [[ ! -f "${files[0]}" ]]; then
    echo "No Flyway migrations in checkout." >&2
    return 1
  fi
  tables=$("${mysql[@]}" <<< 'SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE();')
  if [[ "$tables" == 0 && "$mode" == deploy ]]; then
    echo "Empty database. Flyway will initialize it."
    return
  fi

  # 이력 없는 기존 DB, 실패한 버전, 대상 이미지보다 앞선 DB는 자동 복구하지 않는다.
  history=$("${mysql[@]}" <<< 'SELECT version, script, success FROM flyway_schema_history ORDER BY installed_rank;')
  local version success
  while IFS=$'\t' read -r version script success; do
    ((index+=1))
    if [[ "$version" != "$index" || "$success" != 1 || "$script" != V"${index}"__*.sql ||
          "$script" == */* || ! -f "$dir/$script" ]]; then
      echo "Unexpected Flyway history at row $index. Check backup and target revision." >&2
      return 1
    fi
  done <<< "$history"
  if [[ "$mode" != deploy && "$index" != "${#files[@]}" ]]; then
    echo "Flyway migrations incomplete. Refusing $mode." >&2
    return 1
  fi
  echo "Flyway history checked: $index/${#files[@]}."
}

# 실행 중인 Caddy만 사용한다. verify는 컨테이너나 설정을 교체하지 않는다.
verify_https() {
  "${compose[@]}" exec -T caddy sh -eu < deploy/dev/verify-https.sh
}

if [[ "$1" == verify ]]; then
  verify_schema verify
  verify_https
  exit 0
fi

# localhost는 내부 CA를 사용한다. 공개 도메인은 DNS와 80/443 연결이 필요하다.
"${compose[@]}" run --rm --no-deps -T --entrypoint sh caddy-check -ec '
  printf "%s" "$API_DOMAIN" | grep -Eq "^(localhost|([A-Za-z0-9-]+[.])+[A-Za-z]{2,})$" || exit 1
  test "$(printf "%s" "$API_DOMAIN" | wc -l)" -eq 0
  caddy validate --config /etc/caddy/Caddyfile
'
if [[ "$1" == check ]]; then exit 0; fi

if [[ "$1" == deploy ]]; then
  "${compose[@]}" build app
else
  docker image inspect "life-kit-backend-dev:$IMAGE_TAG" >/dev/null
fi

# 배포 대상 이미지에서 검사한다. 키를 호스트 명령행이나 로그에 남기지 않는다.
# 유효하지 않은 설정으로 정상 실행 중인 앱을 교체하지 않도록 기동 전에 중단한다.
if ! "${compose[@]}" run --rm --no-deps --pull never -T --entrypoint bash app -ec '
  set -o pipefail
  # Java 기본 디코더와 같이 표준 Base64만 허용하고 생략된 패딩을 보완한다.
  normalize_key() {
    local key=$1
    [[ "$key" =~ ^[A-Za-z0-9+/]+={0,2}$ ]] || return 1
    if [[ "$key" != *= ]]; then
      case $((${#key} % 4)) in
        2) key+="==" ;;
        3) key+="=" ;;
      esac
    fi
    # 바이너리를 셸 변수에 담지 않고 패딩 차이까지 정규화해 비교한다.
    printf "%s" "$key" | base64 --decode | base64 -w 0
  }
  jwt=$(normalize_key "$LIFE_KIT_JWT_SECRET")
  data=$(normalize_key "$LIFE_KIT_DATA_KEY")
  [[ $(printf "%s" "$jwt" | base64 --decode | wc -c) -ge 32 ]]
  [[ $(printf "%s" "$data" | base64 --decode | wc -c) -eq 32 ]]
  [[ "$jwt" != "$data" ]]
'; then
  echo "Key preflight failed. Check the app image and distinct Base64 keys LIFE_KIT_JWT_SECRET (at least 32 bytes) and LIFE_KIT_DATA_KEY (exactly 32 bytes)." >&2
  exit 1
fi

# 파일 내용만 바뀌어도 Caddy와 앱이 새 설정을 읽도록 한다. DB 볼륨은 유지한다.
"${compose[@]}" up -d --wait --wait-timeout 180 mysql
verify_schema "$1"
"${compose[@]}" up -d --no-deps --no-build --pull never --force-recreate --wait --wait-timeout 180 app
verify_schema verify
"${compose[@]}" up -d --no-deps --no-build --pull never --force-recreate caddy

verify_https
echo "HTTPS checks passed for $IMAGE_TAG."
