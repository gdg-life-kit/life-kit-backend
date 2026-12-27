# Life Kit DB 마이그레이션

서버와 통합 테스트는 [Flyway V1~V18](../src/main/resources/db/migration)을 적용한다.
[현재 ERD와 재현 방법](../../docs/erd/README.md)에서 25개 업무 테이블과 관계를 확인할 수 있다.
ERD용 SQL은 비교 자료로만 사용한다. 앱 DB에는 별도로 실행하지 않는다.

| 버전 | 대상 | 원본 |
| --- | --- | --- |
| V1~V4 | 회원, 전화 인증, 동의, 세션 회수 | main |
| V5 | 생활 정보 | #19 |
| V6~V7 | 대리인 연결 및 권한 | #26 |
| V8 | 연락처, 업무, 공유 설정 | #33 |
| V9 | 카카오 인증 | #39 |
| V10 | 대리인 확인 및 인증번호 바인딩 | #26 |
| V11 | 비상 인계, 담당자, 업무, 공유 항목 사본, 진행 기록 | #21 |
| V12~V14 | 문자 링크 토큰, 문자 발송, 멱등성 | #29, #32, #40 |
| V15~V17 | 알림 설정, 알림, 열람 기록 | #27, #44 |
| V18 | 인증 증표의 대상 계정 식별자와 인덱스 | [SQL](../src/main/resources/db/migration/V18__bind_account_verification.sql) |

같은 변경을 다른 버전으로 중복 등록하지 않는다.
이미 적용된 SQL을 수정하지 않고 후속 변경은 팀과 새 버전을 합의한다.
각 기능 브랜치를 합칠 때는 기존 대기 SQL과 테스트용 DDL이 같은 테이블을 다시 만들지 않는지 확인한다.

## 기능별 테스트 SQL 이관

여러 기능 PR의 테스트 소스가 한 곳에 모인 뒤, 변경을 검토할 수 있는 별도 작업 공간에서 실행한다.
Node.js 22 이상을 사용하며 추가 패키지나 DB 접속은 필요 없다. 일반 Gradle 빌드와 서버 기동은 이 도구를 실행하지 않는다.
기존 테스트 DDL을 추가로 이관할 때만 사용한다.

```powershell
# backend 디렉터리에서 실행한다.
node --test db/migrate-test-sql.test.cjs
node db/migrate-test-sql.cjs
# 대상 목록을 확인한 다음 통합 작업 공간에서만 적용한다.
node db/migrate-test-sql.cjs --write
git diff -- src
node db/migrate-test-sql.cjs
```

기본 검사는 파일을 쓰지 않는다. 이관할 테스트가 있으면 목록과 함께 종료 코드 1을 반환한다.
참조 SQL 누락이나 동일한 클래스패스의 SQL 중복 오류가 표시되면 필요한 기능 PR과 리소스를 먼저 확인한다.
적용 후 다시 검사하면 `Pending: 0`이 출력된다. 적용 결과는 해당 테스트 소스와 함께 검토한다.

- 전체 스키마와 업그레이드 검증은 V1부터 최신 버전까지 실행한다. 공용 DB나 애플리케이션에 전역 target을 설정하지 않는다.
- 일회용 `jdbc:tc:mysql:` 컨테이너에서 `@Sql`로 대리인·인계 테이블을 직접 만드는 테스트는 회원·세션 스키마 V4까지 자동 적용한다.
  이후 각 테스트에 필요한 참조 테이블과 V12~V17의 정식 SQL만 클래스패스에서 읽는다. 기존 데이터 초기화와 제약 조건은 유지한다.
- 이전 Gradle 복사 경로 대신 `start`, `handover-end`, `link-rate`, `accesslog`, `notification`의 원본 리소스를 재사용한다.
  교차 테스트를 실행할 때는 일반 테스트 리소스와 각 기능의 테스트 리소스를 함께 클래스패스에 포함한다.
- 이 도구는 기존 Java 테스트의 선언 형식을 대상으로 한다. 형식이 바뀌면 이관 결과와 실제 MySQL 실행을 함께 확인한다.
  `Pending: 0`만으로 통합 테스트 통과를 판단할 수 없다.

## 검증 방법

JDK 25와 Docker를 준비하고 `backend`에서 실행한다. 공용 테스트에는 비어 있는 일회용
MySQL 8.4의 `life_kit_test`를 사용한다. `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`와
각각의 `TEST_DB_*`에 같은 테스트 접속 정보를 설정한다. 개발 서버 DB를 사용하지 않는다.
main의 회원가입 동시성 테스트에는 CI와 같은 잠금 조회 권한과 테스트 JWT 키 및 데이터 키도 필요하다.

```powershell
.\gradlew.bat test --tests '*BackendBSharedSchemaTest' --tests '*HandoverRepositoryTest'
.\gradlew.bat build
```

- 공용 DB에서 정식 버전 순서와 B 테이블 11개를 확인한다.
- 별도 일회용 MySQL에서 V10까지 적용하고 회원을 저장한다. 최신 버전으로 올린 뒤 회원 보존, Flyway 검증 및 재실행 시 추가 적용 0건을 확인한다.
- 인계 저장소 테스트는 독립 MySQL에서 실제 외래 키와 Hibernate 매핑을 검증한다.

이전 테스트 전용 V1000~V1006 이력이 있는 DB는 업그레이드 대상이 아니다.
일회용 테스트 DB를 새로 준비한다. 공유 DB에 임시 이력이나 체크섬 차이가 있으면
자동 복구나 이력 삭제를 하지 않고 먼저 팀과 데이터 보존 방안을 정한다.
