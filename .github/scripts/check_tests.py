"""Gradle JUnit XML에서 테스트 실행 여부만 확인하고 로그·예외·입력값은 출력하지 않는다."""

from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET


# TEST_DB_URL 조건 때문에 클래스 전체가 빠져도 Gradle 빌드는 성공할 수 있다.
# 테스트를 이동하거나 통합하면 해당 클래스의 최소 실행 건수도 함께 갱신한다.
SIGNUP_SUITE = "com.lifekit.backend.auth.service.SignupServiceTest"
LOCK_TEST = "rejectsProofExpiredDuringSignupLockWait()"
REQUIRED = {
    SIGNUP_SUITE: 6,
    "com.lifekit.backend.BackendApplicationTests": 1,
    "com.lifekit.backend.auth.service.LocalVerificationModeTest": 6,
    "com.lifekit.backend.auth.service.PhoneVerificationServiceTest": 2,
    "com.lifekit.backend.user.repository.UserRepositoryTest": 2,
    "com.lifekit.backend.accesslog.AccessConcurrencyIntegrationTest": 4,
    "com.lifekit.backend.accesslog.DelegationAccessConcurrencyTest": 7,
    "com.lifekit.backend.expiry.ExpiryLinkIntegrationTest": 1,
    "com.lifekit.backend.global.config.AccountBoundaryTest": 1,
    "com.lifekit.backend.global.config.CorsAuthIntegrationTest": 2,
    "com.lifekit.backend.handover.end.RevocationIntegrationTest": 5,
    "com.lifekit.backend.handover.history.DetailHistoryTest": 2,
    "com.lifekit.backend.handover.history.ListHistoryTest": 2,
    "com.lifekit.backend.idempotency.HandoverIdempotencyIntegrationTest": 8,
    "com.lifekit.backend.progress.StartSnapshotIntegrationTest": 4,
    "com.lifekit.backend.ratelimit.HandoverStartRateIntegrationTest": 7,
    "com.lifekit.backend.ratelimit.TaskLinkRateIntegrationTest": 5,
    "com.lifekit.backend.security.LinkBoundaryTest": 5,
    "com.lifekit.backend.security.SessionBoundaryIntegrationTest": 6,
    "com.lifekit.backend.sms.HandoverEndSmsIntegrationTest": 4,
    "com.lifekit.backend.sms.HandoverSmsIntegrationTest": 4,
    "com.lifekit.backend.sms.SmsConcurrencyIntegrationTest": 10,
    "com.lifekit.backend.sms.SmsPreviewIntegrationTest": 5,
    "com.lifekit.backend.swagger.SwaggerGuestIntegrationTest": 1,
    "com.lifekit.backend.tasklink.HandoverEndLinkIntegrationTest": 4,
}


def check(directory: Path) -> bool:
    executed = dict.fromkeys(REQUIRED, 0)
    passed = True
    lock_test_passed = False
    total = failures = skipped = 0
    print("## Backend test results\n")
    print("| Suite | Tests | Failures and errors | Skipped |")
    print("| --- | ---: | ---: | ---: |")
    for path in sorted(directory.glob("TEST-*.xml")):
        try:
            suite = ET.parse(path).getroot()
            name = suite.attrib["name"]
            tests = int(suite.attrib["tests"])
            failed = int(suite.attrib["failures"]) + int(suite.attrib["errors"])
            ignored = int(suite.attrib["skipped"])
            if suite.tag != "testsuite" or len(suite.findall("testcase")) != tests:
                raise ValueError
        except (ET.ParseError, OSError, KeyError, ValueError):
            print("| Invalid test report | - | - | - |")
            passed = False
            continue

        # 같은 클래스에 다른 테스트가 추가돼도 잠금 경합 검증이 빠지면 안 된다.
        if name == SIGNUP_SUITE:
            for case in suite.findall("testcase"):
                if case.get("name") == LOCK_TEST:
                    if any(case.find(tag) is not None for tag in ("skipped", "failure", "error")):
                        passed = False
                    else:
                        lock_test_passed = True

        # 표시 이름에 파라미터가 포함되는 경우를 고려해 클래스 식별자만 노출한다.
        label = name if re.fullmatch(r"[A-Za-z0-9_.$]+", name) else "Other suite"
        print(f"| {label} | {tests} | {failed} | {ignored} |")
        total += tests
        failures += failed
        skipped += ignored
        if failed or ignored:
            passed = False
        # 같은 클래스의 결과가 여러 XML로 나뉠 수 있으므로 모든 파일을 읽고 최소 건수를 검사한다.
        if name in executed:
            executed[name] += tests - ignored

    print(f"| **Total** | {total} | {failures} | {skipped} |")
    missing = {name: count for name, count in REQUIRED.items() if executed[name] < count}
    if missing:
        print("\nMissing or incomplete required suites:")
        for name, count in missing.items():
            print(f"- {name} (minimum {count})")
    if SIGNUP_SUITE in REQUIRED:
        print(f"\nSignup lock wait: {'passed' if lock_test_passed else 'missing or unsuccessful'}")
        passed = passed and lock_test_passed
    return passed and not missing


if __name__ == "__main__":
    sys.exit(0 if check(Path(sys.argv[1])) else 1)
