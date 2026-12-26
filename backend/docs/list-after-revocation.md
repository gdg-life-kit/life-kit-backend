# HAND-03 연결 해제 후 인계 이력 검증

소유자와 대리인이 각각 DEL-04를 호출한다. 해제 전후 같은 회원 JWT로 HAND-03을 조회한다. 소유자 목록에는 자동 종료된 인계와 이전 본인 인계가 최신순으로 한 번씩 남아야 한다. 대리인 목록에서는 종료된 인계가 사라져야 한다. 같은 두 사람이 새 연결을 맺어도 이전 이력이 복원되면 안 된다.

## 실행

JDK 25와 Docker를 사용한다. #21 통합 스키마, PR #33 마이그레이션, PR #26의 대리인 서비스·회원 보안 설정·예외 매핑, #29·#32·#40·#56·#60·#73을 포함한 통합 사본의 backend에서 실행한다. #60은 자동 종료 이벤트 처리기가 포함된 버전을 사용한다.

```powershell
.\gradlew.bat -I '<#56 backend>/src/listHistoryTest/history.gradle' '-PhandoverMigrations=<#33 backend>/src/main/resources/db/migration' '-PbackendBPending=db/pending' historyTest --max-workers=2
```

#58 상세 조회를 같이 확인할 때는 통합 사본에 해당 서비스도 포함하고 `-PdetailHistory=<#58 backend>/src/detailHistoryTest/java`를 추가한다. 목록 2건과 상세 2건을 실행한다. 테스트 전용 MySQL에 초기 상태와 재연결을 SQL로 준비하고, 연결 해제·자동 종료와 조회는 실제 서비스 및 Spring Security가 적용된 MockMvc로 실행한다. 단독 빌드에는 이 테스트가 포함되지 않는다.
