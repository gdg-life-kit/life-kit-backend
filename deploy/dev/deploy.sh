#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."

# 환경 파일은 셸에서 실행하지 않고 Compose에만 전달한다.
compose=(docker compose --env-file .env.dev -f compose.dev.yaml -f compose.https.yaml)
case "${1:-}" in
  deploy|rollback|check) ;;
  *) echo "Usage: bash deploy/dev/deploy.sh check|deploy|rollback" >&2; exit 2 ;;
esac

# 롤백은 이전 커밋의 설정과 해당 SHA의 기존 이미지를 함께 사용한다.
if [[ "$1" != check ]]; then
  changes=$(git status --porcelain)
  if [[ -n "$changes" ]]; then
    echo "Use a clean checkout of a tested commit." >&2
    exit 1
  fi
  IMAGE_TAG=$(git rev-parse --verify HEAD)
  export IMAGE_TAG
fi

"${compose[@]}" config --quiet
# localhost는 내부 CA를 사용한다. 공개 도메인은 DNS와 80/443 연결이 필요하다.
"${compose[@]}" run --rm --no-deps -T --entrypoint sh caddy -ec '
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

# 파일 내용만 바뀌어도 Caddy와 앱이 새 설정을 읽도록 한다. DB 볼륨은 유지한다.
"${compose[@]}" up -d --wait --wait-timeout 180 mysql
"${compose[@]}" up -d --no-deps --no-build --pull never --force-recreate --wait --wait-timeout 180 app
"${compose[@]}" up -d --no-deps --no-build --pull never --force-recreate caddy

# 인증서 검증을 끄지 않는다. 프록시 내부에서 도메인과 인증서, 앱 응답을 함께 검사한다.
"${compose[@]}" exec -T caddy sh -ec '
  set --
  if [ "$API_DOMAIN" = localhost ]; then
    set -- --cacert /data/caddy/pki/authorities/local/root.crt
  fi
  for attempt in $(seq 1 30); do
    if response=$(curl --silent --fail --max-time 4 "$@" \
        --resolve "$API_DOMAIN:443:127.0.0.1" "https://$API_DOMAIN/health") &&
        [ "$response" = "{\"status\":\"UP\"}" ]; then
      exit 0
    fi
    sleep 3
  done
  echo "HTTPS health check failed." >&2
  exit 1
'
echo "HTTPS health check passed for $IMAGE_TAG."
