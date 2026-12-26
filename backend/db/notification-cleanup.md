# 알림을 포함한 대리인·업무 통합 테스트

`notifications`가 회원, 대리인 연결, 인계, 업무를 참조한다. 테스트가 만든 연결을 먼저 지우면
알림 외래 키 때문에 `@AfterEach`가 실패하고 다음 테스트에도 데이터가 남는다.
`NotificationTestCleanup.deleteFor`에는 그 테스트에서 새로 만든 회원만 전달한다.
다른 테스트와 공유하는 기존 계정에는 사용하지 않는다.

## 적용 시점

#27에는 아래 네 클래스의 소스가 없어서 호출부만 `notification-cleanup.patch`에 보관한다.
네 클래스와 #26 대리인 인증, #27 알림, V16 알림 스키마가 모두 있는 통합 작업 공간에서
저장소 루트를 기준으로 적용한다. 일반 빌드가 패치를 자동 적용하지 않는다.

| 테스트 | 정리할 테스트 회원 | 추가 준비 |
| --- | --- | --- |
| DelegationControllerTest (#26) | owner, delegate, outsider | 기존 인증 시나리오 유지 |
| TaskControllerTest (#33) | owner, delegate, outsider | 기존 인증 시나리오 유지 |
| LifeEntryTaskSyncTest (#35) | owner, delegate | 초대 수락 후 모의 인증번호로 연결 확인 |
| HomeControllerTest (#68) | owner, delegate | 초대 수락 후 모의 인증번호로 연결 확인 |

```powershell
git apply --check backend/db/notification-cleanup.patch
git apply backend/db/notification-cleanup.patch
git diff -- backend/src/test/java
```

이미 반영됐는지는 `git apply --reverse --check backend/db/notification-cleanup.patch`로 확인한다.
원본이 바뀌어 검사에 실패하면 각 클래스의 `cleanUp()`에서 연결·업무·회원 삭제 전 호출 순서를 확인한다.
#35와 #68은 `DELEGATION_CONFIRM` 인증 기록도 해당 대리인 ID로 한정해 정리한다.
실제 문자 발송기는 사용하지 않는다. 호출부가 정식 소스에 반영되면 패치는 제거한다.

## 검증

#21의 테스트 SQL 이관을 적용한 사본에서 일회용 MySQL과 테스트 전용 환경변수를 준비한다.
`backend`에서 아래 테스트를 실행한다. 저장소 테스트는 별도 Testcontainers MySQL에서
같은 정리를 두 번 실행해도 다른 회원의 알림이 남고 대상 연결은 삭제할 수 있는지 확인한다.

```powershell
.\gradlew.bat test --tests '*NotificationRepositoryTest' --tests '*DelegationControllerTest' --tests '*TaskControllerTest' --tests '*LifeEntryTaskSyncTest' --tests '*HomeControllerTest'
```
