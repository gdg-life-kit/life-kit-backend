# 일반 회원 관리

비밀번호가 있는 일반 회원에게 적용한다. 카카오 전용·대리인 전용 계정은 별도 재인증이 필요하다. 경로의 공통 접두사는 `/api/v1`이다.

| 화면 | 요청 | 본문 |
| --- | --- | --- |
| 비밀번호 찾기 | POST /auth/password-reset | proofToken, newPassword |
| 이름 변경 | PUT /me | currentPassword, name |
| 전화번호 변경 | PUT /me/phone | currentPassword, proofToken |
| 비밀번호 변경 | PUT /me/password | currentPassword, newPassword |
| 탈퇴 | DELETE /me | currentPassword |

- 비밀번호 찾기는 로그인 없이 기존 전화번호로 `POST /auth/challenges`에 `PASSWORD_RESET`을 요청한다. 가입 여부에 관계없이 202를 반환할 수 있으므로 화면에서는 등록된 번호라면 발송된다고 안내한다.
- 전화번호 변경은 본인 JWT와 새 번호로 `PHONE_CHANGE`를 요청한다. 두 경우 모두 `POST /auth/verifications`에서 얻은 증표를 용도와 회원에 맞춰 한 번만 사용한다.
- 회원 정보 변경과 탈퇴에는 본인 JWT와 현재 비밀번호가 필요하다. 성공 시 204가 반환된다. 기존 세션을 지우고 재로그인을 안내한다. 새 비밀번호는 10~128자이고 현재 비밀번호와 달라야 한다.
- 잘못된 증표는 400, 재인증 실패는 403, 중복 번호와 진행 중 인계는 409로 처리한다. 본인 소유 또는 본인이 시작한 활성 인계는 먼저 종료한다.
- 회원의 원본 생활 정보와 업무 공유 설정을 지우고 대리인 연결과 잔여 접근권을 회수한다. 종료 인계 당시의 사본, 인계·열람 이력과 동의 기록은 보존한다. 보존 기간과 파기 일정은 별도 결정이 필요하다.

## JWT 발급과 세션 회수

- 일반 로그인과 대리인 로그인은 인증한 회원 객체를 `issue(User)`에 전달한다. 공개 ID로 호출하는 기존 코드는 `issue(String)`에서 활성 회원을 조회한다. 두 경로 모두 MySQL의 `users.updated_at`을 기준으로 `memberVersion`을 발급한다.
- 버전이 없거나 현재 회원 버전과 다른 JWT는 거절한다. 정보 변경 후에는 기존 세션을 정리하고 다시 로그인한다.
- 정식 Flyway V1~V17에 이어 V18이 회원 인증 증표의 `account_user_id`를 추가한다. V10의 대리인 인증과 분리한다. 탈퇴 시 필수 연관 테이블이 누락되면 503 `WITHDRAWAL_UNAVAILABLE`로 차단한다.

## 검증

JDK 25와 Docker를 사용한다. CI와 동일하게 격리된 MySQL과 테스트용 환경변수를 준비하고 backend에서 실행한다. 회원 관리 테스트는 전용 MySQL Testcontainers와 모의 발송기를 사용한다.

```powershell
.\gradlew.bat test --tests "*AccountManagementTest" --tests "*MemberSessionServiceTest" --tests "*LifeEntrySessionTest"
.\gradlew.bat clean build
```

기본 빌드에서 정식 V1~V18을 적용하고, 회원 변경 후 기존 JWT 거절, 진행 중인 인계의 양쪽 회원 탈퇴 차단, 종료 후 권한·대기 발송 회수와 이력 보존을 확인한다.
