# LINK-03 열람과 인계 종료·공유 만료 경합 검증

인계 종료와 만료는 인계를 잠근 후 업무와 토큰을 갱신한다. 열람은 같은 순서로 인계에 공유 잠금을 잡고 해당 인계와 토큰의 연결 및 권한을 다시 확인한다. 첫 조회에서 얻은 인계 ID만으로 접근을 허용하지 않는다.

## 실행 환경

JDK 25와 Docker가 필요하다. #44 단독 빌드에는 다른 기능의 구현이 없으므로 별도 통합 사본의 backend에서 실행한다. #21의 prepareHandoverSchema, #33의 마이그레이션, 백엔드 B 대기 SQL과 #19 암호화, #29 토큰, #42 만료, #44 열람 기록, #54 상세 조회, #60 종료, #73 보안 필터 및 관련 의존 기능을 포함한다. 아래 두 경로를 실제 위치로 바꾼다.

```powershell
.\gradlew.bat -I '<#44 backend>/src/accessConcurrencyTest/access.gradle' '-PhandoverMigrations=<#33 backend>/src/main/resources/db/migration' '-PbackendBPending=db/pending' accessConcurrencyTest --max-workers=2
```

테스트는 일회용 MySQL 8.4에서 잠금 대기와 오류 1213을 관측한다. 외부 Flyway 연결 설정은 해제한다. 단독 빌드에서 사용하는 로컬 life_kit_test는 비워 둔 전용 DB여야 한다. TEST_DB_URL과 DB_URL이 같은 로컬 테스트 주소일 때 회원 테스트용 참조 스키마와 열람 기록 SQL을 테스트 리소스로 준비한다.

## 검증 범위

- 종료 또는 만료가 먼저 인계를 잠그면 열람이 대기한다. 교착 상태가 증가하지 않고 대기한 요청은 410 ACCESS_ENDED를 받는다.
- 열람이 먼저 잠그면 사본 조회를 잠시 멈춰 종료 또는 기한 변경의 대기를 확인한다. 최초 열람은 성공하고 후속 요청은 거부된다. 만료 시나리오는 기한을 과거로 갱신한 뒤 실제 처리기를 호출하며, 조회 도중 자연스럽게 기한을 넘기는 경우는 서비스 테스트에서 다룬다.
- 네 경우 모두 토큰 회수와 성공·실패 이력 각 한 건, no-store 헤더 및 거부 응답의 공유 정보·진행 기록 미노출을 확인한다.
