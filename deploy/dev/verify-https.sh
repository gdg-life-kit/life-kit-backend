#!/bin/sh
# deploy.sh가 실행 중인 Caddy 안에서 실행한다. 응답 본문과 인증 정보는 출력하지 않는다.
set -eu

request() {
  curl --silent --max-time 4 --resolve "$API_DOMAIN:443:127.0.0.1" "$@"
}

if [ "$API_DOMAIN" = localhost ]; then
  export CURL_CA_BUNDLE=/data/caddy/pki/authorities/local/root.crt
fi

# 인증서 발급 대기는 읽기 요청에만 적용한다.
for attempt in $(seq 1 30); do
  if body=$(request --write-out ' HTTP%{http_code}' "https://$API_DOMAIN/health") && [ "$body" = '{"status":"UP"} HTTP200' ]; then
    break
  fi
  if [ "$attempt" = 30 ]; then
    echo "HTTPS health check failed." >&2
    exit 1
  fi
  sleep 3
done
echo "HTTPS health check passed."

# AUTH-04의 입력 검증은 로그인 시도 집계 전에 실행된다. 실제 계정이나 토큰이 필요 없다.
login=$(request -H 'Content-Type: application/json' --data '{}' --write-out ' HTTP%{http_code}' \
  "https://$API_DOMAIN/api/v1/auth/login")
case "$login" in
  *'"code":"INVALID_INPUT"'*' HTTP400') echo "HTTPS login validation passed." ;;
  *) echo "Expected HTTP 400 INVALID_INPUT from the login API." >&2; exit 1 ;;
esac
