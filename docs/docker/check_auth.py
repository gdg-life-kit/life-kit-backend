"""API v0.3 로컬 가입 검증. 응답 본문과 인증 정보는 출력하지 않는다."""

import json
import os
import secrets
import socket
import time
from http.client import HTTPConnection


def post(path, payload, expected, error=None):
    client = HTTPConnection("127.0.0.1", 8080, timeout=90)
    try:
        client.request("POST", "/api/v1/auth/" + path, json.dumps(payload),
                       {"Content-Type": "application/json"})
        response = client.getresponse()
        if response.status != expected:
            raise SystemExit(f"{path}: expected {expected}, got {response.status}")
        body = json.load(response)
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
    post("signup", signup, 201)
    post("signup", signup, 400, "INVALID_PROOF")

    # 동일 번호의 재발급 제한이 끝난 뒤 새 증표로 중복 가입을 확인한다.
    time.sleep(61)
    signup["proofToken"] = issue_proof()
    post("signup", signup, 409, "PHONE_IN_USE")


if __name__ == "__main__":
    main()
