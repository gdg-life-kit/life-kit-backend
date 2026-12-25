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

## 통합 시 확인할 사항

- JWT의 `memberVersion`은 MySQL의 `users.updated_at` 기준이다. 배포 전 발급된 JWT나 다른 기능에서 수정한 계정의 기존 JWT도 만료된다. #39 카카오 회원 서비스 및 테스트의 발급 호출은 #78처럼 사용자 엔티티를 전달해야 한다.
- #26 대리인 인증용 V10의 열과 구분해 회원 관리 증표는 V18의 `account_user_id`에 귀속한다. 공유 DB에는 V5~V17을 먼저 적용한다. V18을 먼저 적용한 단독 테스트 DB는 이후 통합에 재사용하지 않는다. 기존 마이그레이션을 수정하지 않는다.
- 회원 테이블만 있는 main 단독 환경에서는 회원 정보와 인증 기록을 처리한다. 연관 스키마가 일부만 있으면 불완전한 정리를 막기 위해 탈퇴를 503 `WITHDRAWAL_UNAVAILABLE`로 차단한다. 연관 도메인을 함께 배포할 때는 전체 스키마가 필요하다.
- #26의 대리인 확인과 #34의 발송기·재요청 대기 정책, #74의 권한 규칙을 합칠 때 각각의 인증 목적 분기와 유효성 검사를 유지한다. 이 브랜치의 문자 인증에는 main의 local 프로필 제한이 적용된다.

## 검증

JDK 25와 Docker를 사용한다. 기존 CI의 일회용 MySQL과 테스트용 환경변수를 준비하고 backend에서 실행한다. 회원 관리 테스트는 별도의 MySQL Testcontainers와 모의 발송기를 사용한다.

```powershell
.\gradlew.bat build
$migrations = (Resolve-Path '../../life-kit-ab-pr-1225/backend/src/main/resources/db/migration').Path
.\gradlew.bat "-PaccountMigrations=$migrations" build --rerun-tasks
```

두 번째 명령의 경로는 #78 작업 공간에 맞춘다. V5~V17은 회원 관리 테스트 리소스에만 포함되며 애플리케이션 JAR에는 포함되지 않는다. 두 번째 실행에서는 진행 중인 인계의 양쪽 회원 탈퇴 차단, 종료 후 권한·대기 발송 차단과 이력 보존까지 확인한다.
