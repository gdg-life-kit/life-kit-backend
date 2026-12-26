#!/usr/bin/env bash
# #46·#29·#52·#69·#73을 포함한 일회용 로컬 HTTPS 구성에서만 실행한다.
set -euo pipefail
cd "$(dirname "$0")/../.."
export MSYS_NO_PATHCONV=1
if (( $# == 0 )); then
  set -- --env-file .env.dev -f compose.dev.yaml -f compose.https.yaml
fi
caddy=$(docker compose "$@" ps -q caddy)
[[ -n "$caddy" ]] || { echo 'Start local Caddy first.' >&2; exit 1; }
docker exec "$caddy" sh -ec 'test "$API_DOMAIN" = localhost' || {
  echo 'Only API_DOMAIN=localhost is supported.' >&2
  exit 1
}

# 첫 클라이언트는 Caddy의 루프백에서 접근한다. 실제 토큰이나 회원 정보는 사용하지 않는다.
docker exec -i "$caddy" sh -eu <<'SH'
export CURL_CA_BUNDLE=/data/caddy/pki/authorities/local/root.crt
api=https://localhost/api/v1/guest/request
request() {
  curl -sS --max-time 5 --resolve localhost:443:127.0.0.1 "$@" "$api"
}
origin=https://life-kit-front.vercel.app
request -f -X OPTIONS -H "Origin: $origin" -H 'Access-Control-Request-Method: GET' \
  -H 'Access-Control-Request-Headers: authorization' -D - -o /dev/null |
  tr -d '\r' | grep -Fix "Access-Control-Allow-Origin: $origin" >/dev/null

# 기본 제한은 1분에 30회다. 위조 헤더를 매번 바꿔도 같은 IP의 31번째 요청은 거부한다.
for i in $(seq 1 31); do
  result=$(request -H "X-Forwarded-For: 192.0.2.$i" -H "Forwarded: for=192.0.2.$i" \
    -H "X-Real-IP: 192.0.2.$i" -H "Origin: $origin" -w ' HTTP%{http_code}')
  case "$i:$result" in
    31:*'"code":"TOO_MANY_REQUESTS"'*' HTTP429') ;;
    31:*) echo 'Expected HTTP 429 for client A.' >&2; exit 1 ;;
    *:*'"code":"INVALID_LINK"'*' HTTP401') ;;
    *) echo "Unexpected invalid link response at request $i." >&2; exit 1 ;;
  esac
done
SH

# 별도 클라이언트에는 로컬 CA 공개 인증서만 전달한다. Caddy의 데이터 볼륨은 공유하지 않는다.
network=$(docker inspect -f '{{range $name, $_ := .NetworkSettings.Networks}}{{$name}}{{end}}' "$caddy")
image=$(docker inspect -f '{{.Image}}' "$caddy")
docker exec "$caddy" cat /data/caddy/pki/authorities/local/root.crt |
  docker run --rm -i --network "$network" --entrypoint sh "$image" -ec '
    cat > /tmp/ca.crt
    response=$(curl -sS --max-time 5 --cacert /tmp/ca.crt --connect-to localhost:443:caddy:443 \
      -H "X-Forwarded-For: 127.0.0.1" -w " HTTP%{http_code}" https://localhost/api/v1/guest/request)
    case "$response" in
      *"\"code\":\"INVALID_LINK\""*" HTTP401") ;;
      *) echo "Expected HTTP 401 for client B." >&2; exit 1 ;;
    esac

    # B의 프록시 경유 1회와 직접 요청 30회가 같은 IP 한도를 사용해야 한다.
    for i in $(seq 1 30); do
      code=$(curl -sS --max-time 5 -H "X-Forwarded-For: 198.51.100.$i" \
        -H "Forwarded: for=198.51.100.$i" -o /dev/null -w "%{http_code}" http://app:8080/api/v1/guest/request)
      expected=401
      if [ "$i" = 30 ]; then expected=429; fi
      if [ "$code" != "$expected" ]; then
        echo "Unexpected direct response HTTP $code at request $i." >&2
        exit 1
      fi
    done
  '
echo 'CORS, forwarded headers and per-client rate limits passed.'
