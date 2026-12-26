# HAND-04 연결 해제 후 인계 상세 검증

소유자와 대리인의 해제 요청을 각각 검증한다. 소유자는 종료된 인계에서 완료 업무의 메모와 발송 성공 이력을 계속 볼 수 있다. 미완료 업무의 접근 회수와 예약 문자 중단은 각각 REVOKED와 FAILED로 구분한다. 기존 대리인의 상세 요청은 403 FORBIDDEN이며 인계 ID, 소유자 이름, 업무 목록을 반환하지 않아야 한다. 재연결 후에도 이전 인계의 접근 권한은 복구되지 않는다.

## 실행

#56의 HistoryScenario와 history.gradle을 재사용하는 별도 통합 테스트다. #56의 목록 검증 문서에 명시한 JDK 25, Docker 및 통합 사본에 #58 상세 조회 구현을 포함하고 backend에서 실행한다.

```powershell
.\gradlew.bat -I '<#56 backend>/src/listHistoryTest/history.gradle' '-PdetailHistory=<#58 backend>/src/detailHistoryTest/java' '-PhandoverMigrations=<#33 backend>/src/main/resources/db/migration' '-PbackendBPending=db/pending' historyTest --max-workers=2
```

초기 업무·진행 기록·문자 상태 및 재연결은 일회용 MySQL에 SQL로 준비한다. 해제는 회원 JWT로 DEL-04를 호출하며 #60의 실제 자동 종료와 #32 발송 중단이 실행된다. 외부 문자 발송은 수행하지 않는다.
