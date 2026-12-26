"""API v0.4 로컬 가입·로그인 검증. 응답 본문과 인증 정보는 출력하지 않는다."""

import json
import os
import secrets
import socket
import time
from datetime import datetime, timezone
from http.client import HTTPConnection


def post(path, payload, expected, error=None):
    client = HTTPConnection("127.0.0.1", 8080, timeout=90)
    try:
        client.request("POST", "/api/v1/auth/" + path, json.dumps(payload),
                       {"Content-Type": "application/json"})
        response = client.getresponse()
        if response.status != expected:
            raise SystemExit(f"{path}: expected {expected}, got {response.status}")
        if "no-store" not in response.getheader("Cache-Control", ""):
            raise SystemExit(f"{path}: missing no-store")
        body = json.load(response)
        if error and "accessToken" in body:
            raise SystemExit(f"{path}: unexpected token in error response")
        if error and body.get("code") != error:
            raise SystemExit(f"{path}: expected {error}")
        print(f"{path}: {expected} {error or 'OK'}", flush=True)
        return body
    finally:
        client.close()


def issue_proof():
    challenge = post("challenges", {
        "phone": os.environ["AUTH_LOCAL_TEST_PHONE"], "purpose": "SIGNUP"
    }, 202)
    verified = post("verifications", {
        "challengeId": challenge["challengeId"],
        "code": os.environ["AUTH_LOCAL_TEST_CODE"]
    }, 200)
    return verified["proofToken"]


def check_login(member, password):
    phone = os.environ["AUTH_LOCAL_TEST_PHONE"]
    credentials = {"phone": phone, "password": password}
    session = post("login", credentials, 200)
    if set(session) != {"accessToken", "expiresAt", "member"} or session["member"] != member:
        raise SystemExit("login: unexpected session or member")
    if member["phoneMasked"] != "010-****-" + phone[-4:] or member["accountType"] != "GENERAL":
        raise SystemExit("login: unexpected member profile")

    # 서명 검증은 LoginControllerTest에서 수행한다. 이 컨테이너에는 서명 키를 전달하지 않는다.
    parts = session["accessToken"].split(".")
    if len(parts) != 3 or not all(parts):
        raise SystemExit("login: invalid JWT format")
    if datetime.fromisoformat(session["expiresAt"]) <= datetime.now(timezone.utc):
        raise SystemExit("login: expired session")

    post("login", {}, 400, "INVALID_INPUT")
    # 첫 성공을 포함해 같은 번호로 다섯 번 요청하면 여섯 번째는 올바른 암호로도 제한된다.
    wrong = {"phone": phone, "password": password + "!"}
    for _ in range(4):
        post("login", wrong, 401, "INVALID_CREDENTIALS")
    post("login", credentials, 429, "TOO_MANY_REQUESTS")


def main():
    # 신규 DB 초기화가 끝날 때까지 포트만 확인하고 실제 POST는 자동 재시도하지 않는다.
    for _ in range(180):
        try:
            with socket.create_connection(("127.0.0.1", 8080), timeout=2):
                break
        except (ConnectionRefusedError, TimeoutError):
            time.sleep(1)
    else:
        raise SystemExit("Backend startup timed out")

    proof = issue_proof()
    signup = dict(name="DockerTest", proofToken=proof, password=secrets.token_hex(16),
                  termsAccepted=True, privacyAccepted=True)
    member = post("signup", signup, 201)
    post("signup", signup, 400, "INVALID_PROOF")
    check_login(member, signup["password"])

    # 동일 번호의 재발급 제한이 끝난 뒤 새 증표로 중복 가입을 확인한다.
    time.sleep(61)
    signup["proofToken"] = issue_proof()
    post("signup", signup, 409, "PHONE_IN_USE")


if __name__ == "__main__":
    main()
