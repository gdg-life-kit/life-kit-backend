# HAND-03 연결 해제 후 인계 이력 검증

소유자와 대리인이 각각 DEL-04를 호출한다. 해제 전후 같은 회원 JWT로 HAND-03을 조회한다. 소유자 목록에는 자동 종료된 인계와 이전 본인 인계가 최신순으로 한 번씩 남아야 한다. 대리인 목록에서는 종료된 인계가 사라져야 한다. 같은 두 사람이 새 연결을 맺어도 이전 이력이 복원되면 안 된다.

## 실행

DEL-04가 구현된 환경에서 JDK 25와 Docker를 준비하고 backend에서 실행한다. 정식 Flyway 마이그레이션과 일회용 MySQL을 사용한다.

```powershell
.\gradlew.bat test -PwithDelegationTests --tests '*ListHistoryTest' --tests '*DetailHistoryTest' --max-workers=1
```

목록과 상세 각 2건을 검증한다. 초기 상태와 재연결은 SQL로 준비하고, 연결 해제·자동 종료와 조회는 실제 서비스 및 Spring Security가 적용된 MockMvc로 실행한다.
