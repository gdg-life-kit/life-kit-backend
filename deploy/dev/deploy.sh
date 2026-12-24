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
# 실행 중인 Caddy만 사용한다. verify는 컨테이너나 설정을 교체하지 않는다.
verify_https() {
  "${compose[@]}" exec -T caddy sh -eu < deploy/dev/verify-https.sh
}

if [[ "$1" == verify ]]; then
  verify_https
  exit 0
fi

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

# 배포 대상 이미지에서 검사한다. 키를 호스트 명령행이나 로그에 남기지 않는다.
# 유효하지 않은 설정으로 정상 실행 중인 앱을 교체하지 않도록 기동 전에 중단한다.
if ! "${compose[@]}" run --rm --no-deps --pull never -T --entrypoint bash app -ec '
  set -o pipefail
  [[ "$LIFE_KIT_JWT_SECRET" =~ ^[A-Za-z0-9+/]+={0,2}$ ]] || exit 1
  # Java Base64 디코더처럼 패딩이 생략된 키도 지원한다.
  key=$LIFE_KIT_JWT_SECRET
  if [[ "$key" != *= ]]; then
    case $((${#key} % 4)) in
      2) key+="==" ;;
      3) key+="=" ;;
    esac
  fi
  bytes=$(printf "%s" "$key" | base64 --decode | wc -c)
  [[ "$bytes" -ge 32 ]]
'; then
  echo "JWT preflight failed. Check the app image and LIFE_KIT_JWT_SECRET (Base64, at least 32 bytes)." >&2
  exit 1
fi

# 파일 내용만 바뀌어도 Caddy와 앱이 새 설정을 읽도록 한다. DB 볼륨은 유지한다.
"${compose[@]}" up -d --wait --wait-timeout 180 mysql
"${compose[@]}" up -d --no-deps --no-build --pull never --force-recreate --wait --wait-timeout 180 app
"${compose[@]}" up -d --no-deps --no-build --pull never --force-recreate caddy

verify_https
echo "HTTPS checks passed for $IMAGE_TAG."
